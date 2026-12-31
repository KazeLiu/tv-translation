use crate::config::Config;
use ct2rs_sys::{ComputeType, Device, TranslationOptions, Translator};
use opencc_fmmseg::{DictionaryMaxlength, OpenCC};
use sentencepiece::SentencePieceProcessor;
use std::{fs, path::Path, sync::Arc};
use tokio::sync::{Semaphore, oneshot};

pub const NAME: &str = "m2m100-418m-int8";

pub struct Model {
    translator: Translator,
    tokenizer: SentencePieceProcessor,
    chinese: OpenCC,
    pub languages: Vec<String>,
    slot: Arc<Semaphore>,
}

fn load(path: &Path, threads: usize) -> Result<Model, Box<dyn std::error::Error>> {
    let vocab: Vec<String> = serde_json::from_slice(&fs::read(path.join("shared_vocabulary.json"))?)?;
    let languages: Vec<_> = vocab.iter()
        .filter_map(|s| s.strip_prefix("__")?.strip_suffix("__"))
        .filter(|s| (2..=3).contains(&s.len()) && s.bytes().all(|b| b.is_ascii_lowercase()))
        .map(str::to_owned)
        .collect();
    if !languages.iter().any(|lang| lang == "zh") {
        return Err("missing M2M100 Chinese language token".into());
    }
    drop(vocab);
    let tokenizer = SentencePieceProcessor::open(path.join("sentencepiece.bpe.model"))?;
    let translator = Translator::new(path, &ct2rs_sys::Config {
        device: Device::CPU,
        compute_type: ComputeType::INT8,
        num_threads_per_replica: threads,
        ..Default::default()
    })?;
    let mut chinese = OpenCC::from_dictionary(DictionaryMaxlength::new()?);
    chinese.set_parallel(false);
    Ok(Model {
        translator, tokenizer, languages, chinese,
        slot: Arc::new(Semaphore::new(1)),
    })
}

pub fn init(config: &Config) -> Result<Arc<Model>, &'static str> {
    let path = config.dir.join(NAME);
    if !path.exists() {
        return Err("translation_model_missing");
    }
    load(&path, config.translation_threads).map(Arc::new).map_err(|error| {
        eprintln!("Cannot load {}: {error}", path.display());
        "translation_model_load_failed"
    })
}

impl Model {
    fn language<'a>(&self, locale: &'a str) -> Result<&'a str, &'static str> {
        let base = locale.split_once('-').map_or(locale, |(lang, _)| lang);
        if self.languages.iter().any(|lang| lang == base) {
            Ok(base)
        } else {
            Err("translation_language_unsupported")
        }
    }

    pub async fn translate(self: &Arc<Self>, source: &str, target: &str, text: &str)
        -> Result<String, &'static str>
    {
        let source = self.language(source)?.to_owned();
        let dest = self.language(target)?.to_owned();
        let traditional = matches!(target, "zh-TW" | "zh-Hant" | "zh-HK");
        let text = text.to_owned();
        let model = self.clone();
        // Keep the slot until native inference exits, even if the client has switched channels.
        let slot = self.slot.clone().acquire_owned().await.map_err(|_| "translation_unavailable")?;
        let (tx, rx) = oneshot::channel::<Result<String, &'static str>>();
        tokio::task::spawn_blocking(move || {
            let _slot = slot;
            if tx.is_closed() {
                return;
            }
            let result = if source == dest {
                Ok(text)
            } else {
                model.decode(&source, &dest, &text, || tx.is_closed())
            };
            let _ = tx.send(result.map(|s| match dest.as_str() {
                "zh" if traditional => model.chinese.s2tw(&s, false),
                "zh" => model.chinese.tw2s(&s, false),
                _ => s,
            }));
        });
        rx.await.map_err(|_| "translation_worker_failed")?
    }

    fn decode(&self, source: &str, dest: &str, text: &str, cancelled: impl Fn() -> bool + Send)
        -> Result<String, &'static str>
    {
        let pieces = self.tokenizer.encode(text).map_err(|_| "translation_encode_failed")?;
        if pieces.len() > 1022 {
            return Err("translation_input_too_long");
        }
        let mut input = vec![format!("__{source}__")];
        input.extend(pieces.into_iter().map(|p| p.piece));
        input.push("</s>".to_owned());
        let prefix = format!("__{dest}__");
        // Greedy decoding allows the per-token callback to stop obsolete subtitles.
        let options = TranslationOptions {
            beam_size: 1,
            disable_unk: true,
            ..TranslationOptions::default()
        };
        let results = self.translator.translate_batch_with_target_prefix(
            &[input], &[vec![&prefix]], &options, Some(&mut move |_| cancelled()),
        ).map_err(|_| "translation_inference_failed")?;
        let output = results.first().and_then(|r| r.output()).ok_or("empty_translation")?;
        let tokens = output.strip_prefix(&[prefix]).ok_or("invalid_translation_response")?;
        if output.len() >= options.max_decoding_length {
            return Err("translation_output_too_long");
        }
        if tokens.is_empty() {
            return Err("empty_translation");
        }
        let translated = self.tokenizer.decode_pieces(tokens).map_err(|_| "translation_decode_failed")?;
        let translated = translated.trim();
        if translated.is_empty() {
            return Err("empty_translation");
        }
        Ok(translated.to_owned())
    }
}
