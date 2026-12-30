mod pool;

pub use pool::ModelPool;
use crate::protocol::{Channel, Frame};
use std::{sync::Arc, time::Instant};
use tinyasr::{Event, Options, Session, VadState, Word};
use tokio::sync::mpsc::{Receiver, Sender};

pub enum Notice {
    Detected(String, f32),
    Caption {
        segment: u64,
        pts: u64,
        text: String,
        elapsed: u128,
        committed: bool,
    },
    Failed(&'static str),
}

pub struct Stream {
    pub channel: Arc<Channel>,
    pub input: Receiver<Frame>,
    pub output: Sender<Notice>,
}

impl Stream {
    // Both switching and disconnecting close the old pipe. Never drain queued old audio.
    fn next(&mut self) -> Result<Frame, &'static str> {
        if self.input.is_closed() || self.output.is_closed() {
            return Err("cancelled");
        }
        self.input.blocking_recv().ok_or("cancelled")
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
        let mut session = Session::new(&model, &lang, Options { beam: pool.beam, ..Default::default() })
            .map_err(|_| "language_unavailable")?;
        session.set_context(&[
            (self.channel.channel_name.as_str(), 1.0),
            (self.channel.epg_title.as_str(), 1.0),
        ], tinyasr::DEFAULT_CONTEXT_SCORE);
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
                for event in session.push(chunk) {
                    let (words, committed) = match event {
                        Event::Partial { mut open, tail } => {
                            open.extend(tail);
                            (open, false)
                        }
                        Event::Commit(words) => (words, true),
                        _ => continue,
                    };
                    let text = join(words);
                    if text.is_empty() {
                        continue;
                    }
                    self.emit(Notice::Caption {
                        segment, pts, text, committed, elapsed: start.elapsed().as_millis(),
                    })?;
                    if committed {
                        segment += 1;
                    }
                }
            }
            audio.clear();
        }
    }
}

fn join(words: Vec<Word>) -> String {
    let mut text = String::new();
    for word in words {
        if !word.join && !text.is_empty() {
            text.push(' ');
        }
        text.push_str(&word.text);
    }
    text
}
