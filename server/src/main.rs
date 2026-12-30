mod asr;
mod config;
mod protocol;
mod translator;
mod ws;

use std::{sync::{Arc, atomic::{AtomicU64, Ordering::Relaxed}}, time::Duration};
use axum::{Json, Router, extract::State, routing::get};
use serde_json::{Value, json};
use tokio::sync::Semaphore;

struct App {
    token: String,
    models: asr::ModelPool,
    translator: translator::OpenAi,
    workers: Arc<Semaphore>,
    capacity: usize,
    dropped: AtomicU64,
    failures: AtomicU64,
}

async fn health(State(app): State<Arc<App>>) -> Json<Value> {
    Json(json!({
        "status": "ok",
        "languages": app.models.languages(),
        "loaded_models": app.models.loaded(),
    }))
}

async fn metrics(State(app): State<Arc<App>>) -> String {
    format!(
        "tv_asr_active_workers {}\ntv_asr_loaded_models {}\ntv_asr_dropped_frames_total {}\ntv_translation_errors_total {}\n",
        app.capacity - app.workers.available_permits(),
        app.models.loaded().len(),
        app.dropped.load(Relaxed),
        app.failures.load(Relaxed),
    )
}

#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    let config = config::Config::read()?;
    let app = Arc::new(App {
        models: asr::ModelPool::new(&config)?,
        translator: translator::OpenAi::new(&config)?,
        token: config.token,
        capacity: config.workers,
        workers: Arc::new(Semaphore::new(config.workers)),
        dropped: AtomicU64::new(0),
        failures: AtomicU64::new(0),
    });
    let listener = tokio::net::TcpListener::bind(&config.bind).await?;
    eprintln!("Listening on {}", listener.local_addr()?);
    let state = app.clone();
    tokio::spawn(async move {
        loop {
            tokio::time::sleep(Duration::from_secs(60)).await;
            state.models.release_idle();
        }
    });
    let router = Router::new()
        .route("/healthz", get(health))
        .route("/metrics", get(metrics))
        .route("/ws/translate", get(ws::upgrade))
        .with_state(app);
    axum::serve(listener, router).await?;
    Ok(())
}
