use crate::{config::Config, protocol::TranslationModel};
use ct2rs_sys::{ComputeType, Device, TranslationOptions, Translator};
use opencc_fmmseg::{DictionaryMaxlength, OpenCC};
use sentencepiece::SentencePieceProcessor;
use serde::Deserialize;
use serde_json::{json, Value};
use std::collections::BTreeMap;
use std::{sync::atomic::{AtomicU64, Ordering::Relaxed}, time::Instant};
use std::{fs, path::{Path, PathBuf}, sync::{Arc, OnceLock}};
use tokio::sync::{Semaphore, oneshot};

const MULTI: &str = "m2m100-418m-int8";
const OPUS: &str = "opus-en-zh";

type Failure = &'static str;
type LoadError = Box<dyn std::error::Error>;

#[derive(Default, Deserialize)]
#[serde(deny_unknown_fields)]
struct Glossary {
    #[serde(default)]
    sentences: BTreeMap<String, String>,
    #[serde(default)]
    terms: Vec<Term>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Term {
    source: String,
    from: String,
    to: String,
}

impl Glossary {
    fn load(dir: &Path) -> Result<Self, LoadError> {
        let path = dir.join("en-zh.json");
        if !path.try_exists()? { return Ok(Self::default()); }
        let g: Self = serde_json::from_slice(&fs::read(path)?)?;
        if g.sentences.iter().any(|(k, v)| k.trim().is_empty() || v.trim().is_empty())
            || g.terms.iter().any(|t| [t.source.as_str(), &t.from, &t.to].iter().any(|s| s.trim().is_empty())) {
            return Err("empty glossary entry".into());
        }
        Ok(g)
    }
}

struct Package {
    path: PathBuf,
    model: OnceLock<Result<Model, Failure>>,
}

impl Package {
    fn at(root: &Path, name: &str) -> Option<Self> {
        let path = root.join(name);
        path.is_dir().then(|| Self { path, model: OnceLock::new() })
    }

    fn status(&self) -> Value {
        match self.model.get() {
            None => json!("installed"),
            Some(Ok(_)) => json!("loaded"),
            Some(Err(code)) => json!(code),
        }
    }
}

pub struct Catalog {
    opus: Option<Package>,
    multi: Option<Package>,
    pub languages: Vec<String>,
    slot: Arc<Semaphore>,
    threads: usize,
    glossary: Result<Glossary, Failure>,
    pub wait_us: AtomicU64,
    pub load_us: AtomicU64,
}

fn read_languages(path: &Path) -> Result<Vec<String>, LoadError> {
    let vocab: Vec<String> = serde_json::from_slice(&fs::read(path.join("shared_vocabulary.json"))?)?;
    let languages: Vec<_> = vocab.iter()
        .filter_map(|s| s.strip_prefix("__")?.strip_suffix("__"))
        .filter(|s| (2..=3).contains(&s.len()) && s.bytes().all(|b| b.is_ascii_lowercase()))
        .map(str::to_owned)
        .collect();
    if !languages.iter().any(|lang| lang == "zh") {
        return Err("missing M2M100 Chinese language token".into());
    }
    Ok(languages)
}

impl Catalog {
    pub fn new(config: &Config) -> Self {
        let opus = Package::at(&config.dir, OPUS);
        let multi = Package::at(&config.dir, MULTI);
        let mut languages = Vec::new();
        if let Some(pkg) = &multi {
            match read_languages(&pkg.path) {
                Ok(langs) => languages = langs,
                Err(error) => {
                    eprintln!("Cannot read {MULTI}: {error}");
                    let _ = pkg.model.set(Err("translation_model_load_failed"));
                }
            }
        }
        if opus.is_some() {
            languages.extend(["en".to_owned(), "zh".to_owned()]);
            languages.sort();
            languages.dedup();
        }
        let glossary = Glossary::load(&config.dir).map_err(|error| {
            eprintln!("Cannot read en-zh.json: {error}");
            "translation_glossary_invalid"
        });
        Self {
            opus, multi, languages, slot: Arc::new(Semaphore::new(1)),
            threads: config.translation_threads, glossary,
            wait_us: AtomicU64::default(), load_us: AtomicU64::default(),
        }
    }

    pub fn health(&self) -> Value {
        let loaded = [&self.opus, &self.multi].into_iter().flatten()
            .any(|pkg| matches!(pkg.model.get(), Some(Ok(_))));
        json!({
            "provider": "local", "loaded": loaded, "threads": self.threads,
            "glossary_error": self.glossary.as_ref().err(),
            "glossary_entries": self.glossary.as_ref().ok().map(|g| g.sentences.len() + g.terms.len()),
            "models": {"opus":self.opus.as_ref().map(Package::status),
                       "m2m100":self.multi.as_ref().map(Package::status)},
        })
    }

    pub fn supports(&self, preference: TranslationModel, source: &str, dest: &str) -> bool {
        self.select(preference, source, dest).is_ok()
    }

    fn select(&self, preference: TranslationModel, source: &str, dest: &str)
        -> Result<(&Package, bool), Failure>
    {
        let pair = source == "en" && dest == "zh";
        let opus = match preference {
            TranslationModel::Auto => pair && self.opus.is_some(),
            TranslationModel::Opus if !pair => return Err("translation_language_unsupported"),
            TranslationModel::Opus => true,
            TranslationModel::M2m100 => false,
        };
        let package = if opus { &self.opus } else { &self.multi };
        let package = package.as_ref().ok_or("translation_model_missing")?;
        if let Some(Err(code)) = package.model.get() {
            return Err(*code);
        }
        if !self.languages.iter().any(|s| s == source) || !self.languages.iter().any(|s| s == dest) {
            return Err("translation_language_unsupported");
        }
        Ok((package, opus))
    }

    pub async fn translate(self: &Arc<Self>, preference: TranslationModel, source: &str, target: &str, text: &str)
        -> Result<String, Failure>
    {
        let source = source.split('-').next().unwrap_or_default().to_owned();
        let dest = target.split('-').next().unwrap_or_default().to_owned();
        let traditional = matches!(target, "zh-TW" | "zh-Hant" | "zh-HK");
        let text = text.to_owned();
        let catalog = self.clone();
        let queued = Instant::now();
        let slot = self.slot.clone().acquire_owned().await.map_err(|_| "translation_unavailable")?;
        self.wait_us.fetch_add(queued.elapsed().as_micros() as u64, Relaxed);
        let (tx, rx) = oneshot::channel::<Result<String, Failure>>();
        tokio::task::spawn_blocking(move || {
            // Keep the slot until native inference exits, even if the channel switches.
            let _slot = slot;
            if tx.is_closed() { return; }
            let result = catalog.select(preference, &source, &dest).and_then(|(pkg, opus)| {
                let model = pkg.model.get_or_init(|| {
                    let start = Instant::now();
                    let result = Model::load(&pkg.path, catalog.threads, opus);
                    catalog.load_us.fetch_add(start.elapsed().as_micros() as u64, Relaxed);
                    result.map_err(|error| {
                        eprintln!("Cannot load {}: {error}", pkg.path.display());
                        "translation_model_load_failed"
                    })
                }).as_ref().map_err(|code| *code)?;
                if tx.is_closed() { return Err("cancelled"); }
                let glossary = catalog.glossary.as_ref().ok()
                    .filter(|_| source == "en" && dest == "zh");
                let translated = if source == dest {
                    text
                } else if let Some(fixed) = glossary.and_then(|g| g.sentences.get(text.trim())) {
                    fixed.clone()
                } else {
                    let mut output = model.decode(&source, &dest, &text, || tx.is_closed())?;
                    if let Some(g) = glossary {
                        for term in &g.terms {
                            if text.contains(&term.source) && output.contains(&term.from) {
                                output = output.replace(&term.from, &term.to);
                            }
                        }
                    }
                    output
                };
                Ok(match dest.as_str() {
                    "zh" if traditional => model.chinese.s2tw(&translated, false),
                    "zh" => model.chinese.tw2s(&translated, false),
                    _ => translated,
                })
            });
            let _ = tx.send(result);
        });
        rx.await.map_err(|_| "translation_worker_failed")?
    }
}

struct Model {
    translator: Translator,
    tokenizer: SentencePieceProcessor,
    target: Option<SentencePieceProcessor>,
    chinese: OpenCC,
}

impl Model {
    fn load(path: &Path, threads: usize, opus: bool) -> Result<Self, LoadError> {
        let tokenizer = SentencePieceProcessor::open(path.join(if opus { "source.spm" } else { "sentencepiece.bpe.model" }))?;
        let target = if opus { Some(SentencePieceProcessor::open(path.join("target.spm"))?) } else { None };
        let translator = Translator::new(path, &ct2rs_sys::Config {
            device: Device::CPU,
            compute_type: ComputeType::INT8,
            num_threads_per_replica: threads,
            ..Default::default()
        })?;
        let mut chinese = OpenCC::from_dictionary(DictionaryMaxlength::new()?);
        chinese.set_parallel(false);
        Ok(Self { translator, tokenizer, target, chinese })
    }

    fn decode(&self, source: &str, dest: &str, text: &str, cancelled: impl Fn() -> bool + Send)
        -> Result<String, Failure>
    {
        let pieces = self.tokenizer.encode(text).map_err(|_| "translation_encode_failed")?;
        let opus = self.target.is_some();
        let limit = if opus { 512 } else { 1024 };
        if pieces.len() + 2 > limit { return Err("translation_input_too_long"); }
        let mut input = vec![if opus { ">>cmn_Hans<<".to_owned() } else { format!("__{source}__") }];
        input.extend(pieces.into_iter().map(|p| p.piece));
        input.push("</s>".to_owned());
        let prefix = if opus { vec![] } else { vec![format!("__{dest}__")] };
        let options = TranslationOptions {
            beam_size: 1, disable_unk: true, ..TranslationOptions::default()
        };
        let results = self.translator.translate_batch_with_target_prefix(
            &[input], std::slice::from_ref(&prefix), &options, Some(&mut move |_| cancelled()),
        ).map_err(|_| "translation_inference_failed")?;
        let output = results.first().and_then(|r| r.output()).ok_or("empty_translation")?;
        if output.len() >= options.max_decoding_length { return Err("translation_output_too_long"); }
        let tokens = output.strip_prefix(prefix.as_slice()).ok_or("invalid_translation_response")?;
        if tokens.is_empty() { return Err("empty_translation"); }
        let translated = self.target.as_ref().unwrap_or(&self.tokenizer).decode_pieces(tokens)
            .map_err(|_| "translation_decode_failed")?;
        let translated = translated.trim();
        if translated.is_empty() { return Err("empty_translation"); }
        Ok(translated.to_owned())
    }
}
