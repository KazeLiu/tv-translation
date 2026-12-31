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
    metrics: Arc<asr::Metrics>,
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
        concat!(
            "tv_asr_active_workers {}\ntv_asr_loaded_models {}\n",
            "tv_asr_received_frames_total {}\ntv_asr_dropped_frames_total {}\n",
            "tv_asr_processed_frames_total {}\ntv_asr_busy_seconds_total {}\n",
            "tv_asr_captions_total {}\ntv_translation_errors_total {}\n",
        ),
        app.capacity - app.workers.available_permits(),
        app.models.loaded().len(),
        app.metrics.received.load(Relaxed),
        app.metrics.dropped.load(Relaxed),
        app.metrics.processed.load(Relaxed),
        app.metrics.busy_us.load(Relaxed) as f64 / 1_000_000.0,
        app.metrics.captions.load(Relaxed),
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
        metrics: Arc::default(),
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
