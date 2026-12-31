mod asr;
mod config;
mod protocol;
mod translator;
mod ws;

use std::{sync::{Arc, atomic::Ordering::Relaxed}, time::{Duration, Instant}};
use axum::{Json, Router, extract::{DefaultBodyLimit, State}, http::{HeaderMap, StatusCode}, routing::{get, post}};
use serde::Deserialize;
use serde_json::{Value, json};
use tokio::sync::Semaphore;

struct App {
    token: String,
    models: asr::ModelPool,
    translator: translator::Engine,
    workers: Arc<Semaphore>,
    capacity: usize,
    metrics: Arc<asr::Metrics>,
    preview: Semaphore,
}

async fn health(State(app): State<Arc<App>>) -> Json<Value> {
    Json(json!({
        "status": "ok",
        "languages": app.models.languages(),
        "loaded_models": app.models.loaded(),
        "translation": app.translator.health(),
    }))
}

fn authorize(app: &App, headers: &HeaderMap) -> Result<(), StatusCode> {
    let token = headers.get("authorization").and_then(|v| v.to_str().ok())
        .and_then(|v| v.strip_prefix("Bearer "));
    if token == Some(app.token.as_str()) { Ok(()) } else { Err(StatusCode::UNAUTHORIZED) }
}

async fn translation_status(State(app): State<Arc<App>>, headers: HeaderMap)
    -> Result<Json<Value>, StatusCode>
{
    authorize(&app, &headers)?;
    Ok(Json(app.translator.status()))
}

async fn translation_languages(State(app): State<Arc<App>>, headers: HeaderMap)
    -> Result<Json<Value>, StatusCode>
{
    authorize(&app, &headers)?;
    let languages = app.translator.languages();
    let installed = app.models.languages();
    let sources: Vec<_> = app.translator.sources(None).into_iter()
        .filter(|source| installed.contains(&source.as_str()))
        .collect();
    Ok(Json(json!({"live_sources": sources, "model_languages": languages})))
}

#[derive(Deserialize)]
struct Preview {
    source_lang: String,
    target_lang: String,
    #[serde(default)]
    translation_model: protocol::TranslationModel,
    text: String,
    #[serde(default)]
    channel_name: String,
    #[serde(default)]
    epg_title: String,
}

async fn preview(State(app): State<Arc<App>>, headers: HeaderMap, Json(input): Json<Preview>)
    -> Result<Json<Value>, (StatusCode, Json<Value>)>
{
    authorize(&app, &headers).map_err(|status| (status, Json(json!({"error":"unauthorized"}))))?;
    let channel = protocol::Channel {
        generation: 0, source_lang: input.source_lang, target_lang: input.target_lang,
        translation_model: input.translation_model,
        channel_name: input.channel_name, epg_title: input.epg_title,
        transcribe_only: false, translate_partial: false,
    };
    if !channel.valid() || channel.source_lang == "auto" || input.text.trim().is_empty()
        || input.text.len() > 4096 {
        return Err((StatusCode::BAD_REQUEST, Json(json!({"error":"invalid_translation_input"}))));
    }
    let _permit = app.preview.try_acquire().map_err(|_|
        (StatusCode::TOO_MANY_REQUESTS, Json(json!({"error":"translation_preview_busy"}))))?;
    let start = Instant::now();
    let translated = app.translator.preview(&channel, input.text).await.map_err(|code| {
        let status = match code {
            "translation_language_unsupported" | "translation_input_too_long" => StatusCode::UNPROCESSABLE_ENTITY,
            "translation_timeout" => StatusCode::GATEWAY_TIMEOUT,
            _ => StatusCode::SERVICE_UNAVAILABLE,
        };
        (status, Json(json!({"error":code})))
    })?;
    Ok(Json(json!({"translated":translated, "translate_ms":start.elapsed().as_millis()})))
}

async fn metrics(State(app): State<Arc<App>>) -> String {
    format!(
        concat!(
            "tv_asr_active_workers {}\ntv_asr_loaded_models {}\n",
            "tv_asr_received_frames_total {}\ntv_asr_dropped_frames_total {}\n",
            "tv_asr_processed_frames_total {}\ntv_asr_busy_seconds_total {}\n",
            "tv_asr_captions_total {}\ntv_translation_errors_total {}\n",
            "tv_translation_completed_total {}\ntv_translation_duration_ms_total {}\n",
            "tv_translation_cache_hits_total {}\ntv_translation_superseded_total {}\n",
            "tv_translation_timeouts_total {}\n",
        ),
        app.capacity - app.workers.available_permits(),
        app.models.loaded().len(),
        app.metrics.received.load(Relaxed),
        app.metrics.dropped.load(Relaxed),
        app.metrics.processed.load(Relaxed),
        app.metrics.busy_us.load(Relaxed) as f64 / 1_000_000.0,
        app.metrics.captions.load(Relaxed),
        app.translator.failures.load(Relaxed),
        app.translator.completed.load(Relaxed),
        app.translator.total_ms.load(Relaxed),
        app.translator.hits.load(Relaxed),
        app.translator.superseded.load(Relaxed),
        app.translator.timeouts.load(Relaxed),
    ) + &app.translator.latency_metrics()
}

#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    let config = config::Config::read()?;
    let app = Arc::new(App {
        models: asr::ModelPool::new(&config)?,
        translator: translator::Engine::new(&config)?,
        token: config.token,
        capacity: config.workers,
        workers: Arc::new(Semaphore::new(config.workers)),
        metrics: Arc::default(),
        preview: Semaphore::new(1),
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
        .route("/api/translation/status", get(translation_status))
        .route("/api/translation/languages", get(translation_languages))
        .route("/api/translation/test", post(preview).layer(DefaultBodyLimit::max(8192)))
        .route("/ws/translate", get(ws::upgrade))
        .with_state(app);
    axum::serve(listener, router).await?;
    Ok(())
}
