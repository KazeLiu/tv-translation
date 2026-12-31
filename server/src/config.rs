use std::{env, path::PathBuf, time::Duration};

pub struct Config {
    pub bind: String,
    pub token: String,
    pub dir: PathBuf,
    pub preload: Vec<String>,
    pub max_models: usize,
    pub threads: usize,
    pub beam: usize,
    pub workers: usize,
    pub provider: String,
    pub translation_threads: usize,
    pub base_url: String,
    pub api_key: String,
    pub model: String,
    pub timeout: Duration,
}

fn setting(key: &str, default: &str) -> String {
    env::var(key).unwrap_or_else(|_| default.to_owned())
}

fn number(key: &str, default: usize, max: usize) -> Result<usize, String> {
    setting(key, &default.to_string()).parse().ok()
        .filter(|value| (1..=max).contains(value))
        .ok_or_else(|| format!("{key} must be in 1..={max}"))
}

impl Config {
    pub fn read() -> Result<Self, String> {
        let token = setting("AUTH_TOKEN", "");
        if token.trim().is_empty() || token == "change-me-to-secret" {
            return Err("Set AUTH_TOKEN to a private nonempty value".into());
        }
        let provider = setting("TRANSLATOR_PROVIDER", "local");
        if !matches!(provider.as_str(), "local" | "openai_compat") {
            return Err("TRANSLATOR_PROVIDER must be local or openai_compat".into());
        }
        Ok(Self {
            bind: setting("BIND_ADDR", "0.0.0.0:18080"),
            token,
            dir: setting("MODELS_DIR", "/models").into(),
            preload: setting("PRELOAD_LANGS", "").split(',')
                .map(str::trim).filter(|s| !s.is_empty()).map(str::to_owned).collect(),
            max_models: number("MAX_LOADED_MODELS", 4, 128)?,
            threads: number("ASR_THREADS_PER_MODEL", 2, 128)?,
            beam: number("ASR_BEAM_SIZE", 4, 32)?,
            workers: number("MAX_SESSIONS", 4, 128)?,
            provider,
            translation_threads: number("TRANSLATOR_THREADS", 2, 128)?,
            base_url: setting("TRANSLATOR_BASE_URL", "http://host.docker.internal:11434/v1"),
            api_key: setting("TRANSLATOR_API_KEY", ""),
            model: setting("TRANSLATOR_MODEL", "qwen2.5:7b-instruct"),
            timeout: Duration::from_millis(number("TRANSLATOR_TIMEOUT_MS", 4000, 120000)? as u64),
        })
    }
}
