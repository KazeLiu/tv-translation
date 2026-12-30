use crate::config::Config;
use std::{
    collections::{BTreeMap, VecDeque},
    fs,
    path::PathBuf,
    sync::{Arc, Mutex},
    time::{Duration, Instant},
};
use tinyasr::{Models, Vad, lid};

struct Entry {
    name: String,
    model: Arc<Models>,
    last_used: Instant,
}

pub struct ModelPool {
    routes: BTreeMap<String, String>,
    dir: PathBuf,
    entries: Mutex<VecDeque<Entry>>,
    loading: Mutex<()>,
    limit: usize,
    threads: usize,
    pub(super) beam: usize,
    pub(super) lid: lid::Model,
    pub(super) vad: Vad,
}

impl ModelPool {
    pub fn new(config: &Config) -> Result<Self, String> {
        let dir = &config.dir;
        let mut names = Vec::new();
        for file in fs::read_dir(dir).map_err(|e| format!("{}: {e}", dir.display()))? {
            let path = file.map_err(|e| e.to_string())?.path();
            if path.extension().is_some_and(|e| e == "tzf") && path.is_file() {
                if let Some(stem) = path.file_stem().and_then(|s| s.to_str()) {
                    names.push(stem.to_owned());
                }
            }
        }
        // Prefer a dedicated recognizer when several bundles contain a language.
        names.sort_by_key(|s| (s.matches('-').count(), s.clone()));
        let mut routes = BTreeMap::new();
        for name in names {
            for lang in name.split('-').filter(|s| !s.is_empty()) {
                routes.entry(lang.to_owned()).or_insert_with(|| name.clone());
            }
        }
        if routes.is_empty() {
            return Err(format!("No .tzf models in {}", dir.display()));
        }
        let vad = fs::read(dir.join("silero_vad.onnx")).map_err(|e| format!("silero_vad.onnx: {e}"))?;
        let mut lid = lid::Model::from_file(dir.join("tinylid.bin"))?;
        lid.set_threads(config.threads);
        let pool = Self {
            dir: dir.clone(),
            routes,
            entries: Mutex::new(VecDeque::new()),
            loading: Mutex::new(()),
            limit: config.max_models,
            threads: config.threads,
            beam: config.beam,
            lid,
            vad: Vad::from_onnx(&vad)?,
        };
        let mut warm = Vec::new();
        for lang in &config.preload {
            warm.push(pool.acquire(lang).map_err(|e| format!("PRELOAD_LANGS {lang}: {e}"))?);
        }
        Ok(pool)
    }

    pub fn languages(&self) -> Vec<&str> {
        self.routes.keys().map(String::as_str).collect()
    }

    pub fn loaded(&self) -> Vec<String> {
        self.entries.lock().unwrap().iter().map(|e| e.name.clone()).collect()
    }

    pub fn release_idle(&self) {
        self.entries.lock().unwrap().retain_mut(|entry| {
            if Arc::strong_count(&entry.model) > 1 {
                entry.last_used = Instant::now();
            }
            entry.last_used.elapsed() < Duration::from_secs(900)
        });
    }

    pub(super) fn acquire(&self, lang: &str) -> Result<Arc<Models>, &'static str> {
        let base = lang.split('-').next().unwrap_or(lang);
        let name = self.routes.get(base).ok_or("language_unavailable")?;
        // Serialize cold loads without holding the health endpoint's lock during disk I/O.
        let _loading = self.loading.lock().unwrap();
        {
            let mut queue = self.entries.lock().unwrap();
            if let Some(i) = queue.iter().position(|e| e.name == *name) {
                let mut entry = queue.remove(i).unwrap();
                entry.last_used = Instant::now();
                let model = entry.model.clone();
                queue.push_back(entry);
                return Ok(model);
            }
            if queue.len() >= self.limit {
                let i = queue.iter().position(|e| Arc::strong_count(&e.model) == 1)
                    .ok_or("model_pool_busy")?;
                queue.remove(i);
            }
        }
        let mut model = Models::load_file(
            self.dir.join(format!("{name}.tzf")), self.dir.join("silero_vad.onnx")
        ).map_err(|e| {
            eprintln!("Cannot load {name}: {e}");
            "model_load_failed"
        })?;
        model.set_threads(self.threads);
        let model = Arc::new(model);
        self.entries.lock().unwrap().push_back(Entry {
            name: name.clone(), model: model.clone(), last_used: Instant::now(),
        });
        Ok(model)
    }
}
