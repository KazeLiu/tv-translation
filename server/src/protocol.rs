use axum::body::Bytes;
use serde::Deserialize;

#[derive(Deserialize)]
#[serde(tag = "type")]
pub enum Control {
    #[serde(rename = "channel.switch")]
    Switch(Channel),
}

#[derive(Clone, Copy, Default, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum TranslationModel {
    #[default]
    Auto,
    Opus,
    M2m100,
}

#[derive(Deserialize)]
pub struct Channel {
    pub generation: u32,
    pub channel_name: String,
    #[serde(default)]
    pub epg_title: String,
    pub source_lang: String,
    pub target_lang: String,
    #[serde(default)]
    pub translation_model: TranslationModel,
    #[serde(default)]
    pub transcribe_only: bool,
    #[serde(default)]
    pub translate_partial: bool,
}

impl Channel {
    pub fn valid(&self) -> bool {
        let lang = |s: &str| (2..=24).contains(&s.len())
            && s.split('-').all(|part| !part.is_empty() && part.bytes().all(|b| b.is_ascii_alphanumeric()));
        self.channel_name.len() <= 256 && self.epg_title.len() <= 1024
            && lang(&self.source_lang) && lang(&self.target_lang) && self.target_lang != "auto"
    }
}

#[derive(Clone)]
pub struct Frame {
    pub generation: u32,
    pub pts_ms: u64,
    pcm: Bytes,
}

impl Frame {
    pub fn parse(bytes: Bytes) -> Option<Self> {
        if bytes.len() != 16 + 640 * 2 || &bytes[..4] != b"TV\x01\x01" {
            return None;
        }
        Some(Self {
            generation: u32::from_be_bytes(bytes[4..8].try_into().ok()?),
            pts_ms: u64::from_be_bytes(bytes[8..16].try_into().ok()?),
            pcm: bytes.slice(16..),
        })
    }

    pub fn samples(&self) -> impl Iterator<Item = f32> + '_ {
        self.pcm.chunks_exact(2).map(|b| i16::from_le_bytes([b[0], b[1]]) as f32 / 32768.0)
    }
}
