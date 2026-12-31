use crate::{
    App,
    asr::{Notice, Stream},
    protocol::{Channel, Control, Frame},
    translator::{self, Line},
};
use axum::{
    extract::{Query, State, ws::{Message, WebSocket, WebSocketUpgrade}},
    http::StatusCode,
    response::Response,
};
use serde::Deserialize;
use serde_json::{Value, json};
use std::{future::pending, sync::{Arc, atomic::Ordering::Relaxed}, time::Duration};
use tokio::{sync::{broadcast, mpsc}, task::JoinHandle, time::{Instant, sleep_until, timeout}};

#[derive(Deserialize)]
pub struct Auth {
    token: String,
}

pub async fn upgrade(
    State(app): State<Arc<App>>, Query(auth): Query<Auth>, ws: WebSocketUpgrade,
) -> Result<Response, StatusCode> {
    if auth.token != app.token {
        return Err(StatusCode::UNAUTHORIZED);
    }
    let permit = app.workers.clone().try_acquire_owned().map_err(|_| StatusCode::SERVICE_UNAVAILABLE)?;
    Ok(ws.max_message_size(8192).max_frame_size(8192).on_upgrade(move |socket| async move {
        let (jobs, mut jobs_rx) = mpsc::channel::<Stream>(2);
        let shared = app.clone();
        // TinyASR borrows its model and owns thread-local inference state for the entire stream.
        tokio::task::spawn_blocking(move || {
            let _permit = permit;
            while let Some(mut stream) = jobs_rx.blocking_recv() {
                if stream.output.is_closed() {
                    continue;
                }
                if let Err(code) = stream.run(&shared.models) {
                    if code != "cancelled" {
                        let _ = stream.output.blocking_send(Notice::Failed(code));
                    }
                }
            }
        });
        serve(socket, app, jobs).await;
    }))
}

struct Active {
    channel: Arc<Channel>,
    input: broadcast::Sender<Frame>,
    notices: mpsc::Receiver<Notice>,
    lines: mpsc::Sender<Line>,
    results: mpsc::Receiver<Value>,
    task: JoinHandle<()>,
    source: String,
    segment: u64,
    draft_after: u64,
    last_draft: String,
    latest_pts: u64,
    latest: String,
}

impl Drop for Active {
    fn drop(&mut self) {
        self.task.abort();
    }
}

impl Active {
    fn start(channel: Channel, app: Arc<App>, jobs: &mpsc::Sender<Stream>) -> Option<Self> {
        let channel = Arc::new(channel);
        // A single reader keeps the most recent 2.56 s through decode stalls, evicting oldest first.
        let (input, audio) = broadcast::channel(64);
        let (output, notices) = mpsc::channel(32);
        jobs.try_send(Stream {
            translation_sources: app.translator.sources(Some(&channel)),
            channel: channel.clone(), metrics: app.metrics.clone(), input: audio, output,
        }).ok()?;
        let (lines, queue) = mpsc::channel(8);
        let (tx, results) = mpsc::channel(8);
        let task = tokio::spawn(translator::run(app, channel.clone(), queue, tx));
        Some(Self {
            source: channel.source_lang.clone(), channel, input, notices, lines, results, task,
            segment: 0, draft_after: 0, latest: String::new(),
            last_draft: String::new(), latest_pts: 0,
        })
    }

    async fn next(&mut self) -> Option<Value> {
        let generation = self.channel.generation;
        loop {
            tokio::select! {
                result = self.results.recv() => {
                    let mut result = result?;
                    // Late drafts must never roll back a newer partial or a final line.
                    if result["type"] == "subtitle.partial" {
                        if result["segment_id"] != self.segment || result["text"] != self.last_draft
                            || !self.latest.starts_with(&self.last_draft) {
                            continue;
                        }
                        result["text"] = json!(self.latest);
                        result["pts_ms"] = json!(self.latest_pts);
                    }
                    return Some(result);
                }
                notice = self.notices.recv() => match notice? {
                    Notice::Failed(code) => return Some(json!({"type":"error","generation":generation,"code":code})),
                    Notice::Detected(lang, confidence) => {
                        self.source = lang.clone();
                        return Some(json!({"type":"lang.detected","generation":generation,"lang":lang,"confidence":confidence}));
                    }
                    Notice::Caption { segment, pts, text, draft, elapsed, committed } => {
                        if segment != self.segment {
                            self.segment = segment;
                            self.last_draft.clear();
                            self.draft_after = pts.saturating_add(2500);
                        }
                        self.latest_pts = pts;
                        self.latest = if committed { String::new() } else { text.clone() };
                        let mut event = json!({
                            "type": if committed { "subtitle.commit" } else { "subtitle.partial" },
                            "generation":generation, "segment_id":segment, "text":text,
                            "asr_ms":elapsed, "pts_ms":pts,
                        });
                        let candidate = if committed {
                            Some(text)
                        } else {
                            draft.filter(|prefix| pts >= self.draft_after && self.lines.capacity() > 1
                                && !prefix.is_empty() && *prefix != self.last_draft)
                        };
                        if let Some(text) = candidate.filter(|_| !self.channel.transcribe_only) {
                            if !committed {
                                self.last_draft.clone_from(&text);
                                self.draft_after = pts.saturating_add(1000);
                            }
                            let line = Line { segment, source:self.source.clone(), text, committed, elapsed };
                            if self.lines.try_send(line).is_err() && committed {
                                event["translation_error"] = json!("translation_queue_full");
                            }
                        }
                        return Some(event);
                    }
                }
            }
        }
    }
}

async fn serve(mut socket: WebSocket, app: Arc<App>, jobs: mpsc::Sender<Stream>) {
    let mut active: Option<Active> = None;
    let mut generation: Option<u32> = None;
    let mut ping = Instant::now() + Duration::from_secs(15);
    let mut deadline = ping;
    let mut waiting = false;
    loop {
        let outgoing = tokio::select! {
            _ = sleep_until(deadline) => {
                if waiting { return; }
                waiting = true;
                deadline = Instant::now() + Duration::from_secs(10);
                ping = Instant::now() + Duration::from_secs(15);
                Message::Ping(Default::default())
            }
            result = async {
                match &mut active {
                    Some(stream) => stream.next().await,
                    None => pending().await,
                }
            } => {
                let Some(event) = result else {
                    active = None;
                    continue;
                };
                Message::Text(event.to_string().into())
            }
            incoming = socket.recv() => match incoming {
                Some(Ok(Message::Text(text))) => {
                    let Ok(Control::Switch(channel)) = serde_json::from_str(&text) else {
                        return;
                    };
                    if !channel.valid() { return; }
                    if let Some(old) = generation {
                        let distance = channel.generation.wrapping_sub(old);
                        if distance == 0 || distance >= (1 << 31) { continue; }
                    }
                    generation = Some(channel.generation);
                    // Drop both old receivers before starting the next generation.
                    drop(active.take());
                    active = Active::start(channel, app.clone(), &jobs);
                    if active.is_none() { return; }
                    continue;
                }
                Some(Ok(Message::Binary(bytes))) => {
                    let Some(frame) = Frame::parse(bytes) else { return };
                    if let Some(stream) = &active {
                        if Some(frame.generation) == generation && stream.input.send(frame).is_ok() {
                            app.metrics.received.fetch_add(1, Relaxed);
                        }
                    }
                    continue;
                }
                Some(Ok(Message::Pong(_))) => {
                    if waiting {
                        waiting = false;
                        deadline = ping;
                    }
                    continue;
                }
                Some(Ok(Message::Ping(_))) => continue, // Axum automatically sends the pong.
                _ => return,
            },
        };
        if !matches!(timeout(Duration::from_secs(10), socket.send(outgoing)).await, Ok(Ok(()))) {
            return;
        }
    }
}
