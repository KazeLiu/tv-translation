mod pool;

pub use pool::ModelPool;
use crate::protocol::{Channel, Frame};
use std::{sync::{Arc, atomic::{AtomicU64, Ordering::Relaxed}}, time::Instant};
use tinyasr::{Event, Options, Session, VadState, Word};
use tokio::sync::{broadcast::{Receiver, error::RecvError}, mpsc::Sender};

#[derive(Default)]
pub struct Metrics {
    pub received: AtomicU64,
    pub dropped: AtomicU64,
    pub processed: AtomicU64,
    pub busy_us: AtomicU64,
    pub captions: AtomicU64,
}

pub enum Notice {
    Detected(String, f32),
    Caption {
        segment: u64,
        pts: u64,
        text: String,
        draft: Option<String>,
        elapsed: u128,
        committed: bool,
    },
    Failed(&'static str),
}

pub struct Stream {
    pub channel: Arc<Channel>,
    pub translation_languages: Vec<String>,
    pub metrics: Arc<Metrics>,
    pub input: Receiver<Frame>,
    pub output: Sender<Notice>,
}

// A newsreader can speak for minutes without TinyASR confirming a sentence boundary.
// Prefer a short pause over re-decoding the whole report on every refresh.
struct SpeechWindow {
    vad: VadState,
    samples: Vec<f32>,
    frames: usize,
    quiet: usize,
}

impl SpeechWindow {
    fn new() -> Self {
        Self { vad: VadState::new(), samples: Vec::with_capacity(1152), frames: 0, quiet: 0 }
    }

    fn should_finish(&mut self, pool: &ModelPool, chunk: &[f32], translating: bool) -> bool {
        self.frames += 1;
        self.samples.extend_from_slice(chunk);
        for block in self.samples.chunks_exact(512) {
            self.quiet = if pool.vad.chunk(&mut self.vad, block) < 0.5 { self.quiet + 1 } else { 0 };
        }
        self.samples.drain(..self.samples.len() / 512 * 512);
        // 40 ms per packet, 32 ms per VAD block. Allow shorter pauses as the sentence grows.
        let (first, second, limit) = if translating { (100, 150, 225) } else { (150, 225, 300) };
        (self.frames >= first && self.quiet >= 5)
            || (self.frames >= second && self.quiet >= 2)
            || self.frames >= limit
    }
}

impl Stream {
    // Both switching and disconnecting close the old pipe. Never drain queued old audio.
    fn next(&mut self) -> Result<Frame, &'static str> {
        while !self.input.is_closed() && !self.output.is_closed() {
            match self.input.blocking_recv() {
                Ok(frame) => return Ok(frame),
                Err(RecvError::Lagged(n)) => { self.metrics.dropped.fetch_add(n, Relaxed); }
                Err(RecvError::Closed) => break,
            }
        }
        Err("cancelled")
    }

    fn emit(&self, event: Notice) -> Result<(), &'static str> {
        self.output.blocking_send(event).map_err(|_| "cancelled")
    }

    fn detect(&mut self, pool: &ModelPool, audio: &mut Vec<f32>) -> Result<(String, u64), &'static str> {
        let mut vad = VadState::new();
        let mut speech = Vec::new();
        let mut cursor = 0;
        loop {
            let frame = self.next()?;
            audio.extend(frame.samples());
            // Silero consumes 512 samples at a time, independent of our 640-sample packets.
            while cursor + 512 <= audio.len() {
                let chunk = &audio[cursor..cursor + 512];
                if pool.vad.chunk(&mut vad, chunk) >= 0.5 {
                    speech.extend_from_slice(chunk);
                }
                cursor += 512;
            }
            if speech.len() >= 32000 {
                let (lang, confidence) = pool.lid.detect(&speech, &pool.languages())
                    .ok_or("language_detection_failed")?;
                self.emit(Notice::Detected(lang.clone(), confidence))?;
                return Ok((lang, frame.pts_ms));
            }
            // Bound replay memory even on a silent channel. Drop old silence in blocks.
            if audio.len() >= 16_000 * 15 {
                audio.drain(..16_000 * 5);
                cursor -= 16_000 * 5;
            }
        }
    }

    pub fn run(&mut self, pool: &ModelPool) -> Result<(), &'static str> {
        let mut audio = Vec::new();
        let (lang, mut pts) = if self.channel.source_lang == "auto" {
            self.detect(pool, &mut audio)?
        } else {
            (self.channel.source_lang.clone(), 0)
        };
        let model = pool.acquire(&lang)?;
        if self.output.is_closed() {
            return Err("cancelled");
        }
        let channel = self.channel.clone();
        let chinese = lang.split('-').next() == Some("zh");
        let new_session = || {
            let options = Options { beam: pool.beam, low_cpu: chinese, ..Default::default() };
            let mut session = Session::new(&model, &lang, options)
                .map_err(|_| "language_unavailable")?;
            session.set_context(&[
                (channel.channel_name.as_str(), 1.0),
                (channel.epg_title.as_str(), 1.0),
            ], tinyasr::DEFAULT_CONTEXT_SCORE);
            Ok::<_, &'static str>(session)
        };
        let mut session = new_session()?;
        let source = lang.split('-').next().unwrap_or_default();
        let target = channel.target_lang.split('-').next().unwrap_or_default();
        let translating = !channel.transcribe_only && source != target
            && self.translation_languages.iter().any(|s| s == source)
            && self.translation_languages.iter().any(|s| s == target);
        let mut window = (chinese || translating).then(SpeechWindow::new);
        let mut segment = 1;
        loop {
            if audio.is_empty() {
                let frame = self.next()?;
                pts = frame.pts_ms;
                audio.extend(frame.samples());
            }
            for chunk in audio.chunks(640) {
                if self.output.is_closed() {
                    return Err("cancelled");
                }
                let start = Instant::now();
                let mut events = session.push(chunk);
                if let Some(window) = &mut window {
                    let due = window.should_finish(pool, chunk, translating);
                    if events.iter().any(|event| matches!(event, Event::Commit(_))) {
                        window.frames = 0;
                    } else if due {
                        events.extend(session.finish());
                        session = new_session()?;
                        window.frames = 0;
                    }
                }
                let elapsed = start.elapsed();
                self.metrics.busy_us.fetch_add(elapsed.as_micros() as u64, Relaxed);
                self.metrics.processed.fetch_add(1, Relaxed);
                for event in events {
                    let (words, committed, draft) = match event {
                        Event::Partial { mut open, tail } => {
                            // TinyASR has re-decoded the open words. The streaming tail can still change.
                            let draft = (channel.translate_partial && !open.is_empty())
                                .then(|| join(&open, chinese));
                            open.extend(tail);
                            (open, false, draft)
                        }
                        Event::Commit(words) => (words, true, None),
                        _ => continue,
                    };
                    let text = join(&words, chinese);
                    if text.is_empty() {
                        continue;
                    }
                    self.emit(Notice::Caption {
                        segment, pts, text, draft, committed, elapsed: elapsed.as_millis(),
                    })?;
                    self.metrics.captions.fetch_add(1, Relaxed);
                    if committed {
                        segment += 1;
                    }
                }
            }
            audio.clear();
        }
    }
}

fn join(words: &[Word], chinese: bool) -> String {
    let mut text = String::new();
    for word in words {
        if !word.join && !text.is_empty() {
            text.push(' ');
        }
        text.push_str(&word.text);
    }
    if chinese && text.contains("个100分点") {
        text = text.replace("个100分点", "个百分点");
    }
    text
}
