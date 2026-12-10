//! `rge-audio`: Deterministic, headless-safe audio playback queue and PCM mixer for RGE.
//!
//! Designed to run cleanly in host tests and feed Android's native audio output without
//! requiring platform-specific C++ build dependencies.

use serde::Serialize;
use std::collections::BTreeMap;
use thiserror::Error;

/// Errors returned when decoding or registering audio assets.
#[derive(Debug, Error)]
pub enum AudioError {
    #[error("unsupported or invalid WAV asset: {0}")]
    InvalidWav(String),
}

/// Decoded mono f32 PCM clip cached in memory.
#[derive(Debug, Clone)]
pub struct AudioClip {
    pub sample_rate: u32,
    pub samples: Vec<f32>,
}

/// High-level audio event recorded for Android native playback or test inspection.
#[derive(Debug, Clone, PartialEq, Serialize)]
pub enum AudioEvent {
    Played {
        entity_id: String,
        asset_path: String,
        volume: f32,
        looping: bool,
    },
    Stopped {
        entity_id: String,
        asset_path: String,
    },
    StoppedAll,
}

#[derive(Debug, Clone)]
struct ActiveVoice {
    entity_id: String,
    asset_path: String,
    volume: f32,
    looping: bool,
    cursor: usize,
}

/// Deterministic software mixer and audio event tracker.
#[derive(Debug, Default)]
pub struct AudioEngine {
    clips: BTreeMap<String, AudioClip>,
    voices: Vec<ActiveVoice>,
    pending_events: Vec<AudioEvent>,
    master_volume: f32,
}

impl AudioEngine {
    pub fn new() -> Self {
        Self {
            clips: BTreeMap::new(),
            voices: Vec::new(),
            pending_events: Vec::new(),
            master_volume: 1.0,
        }
    }

    pub fn set_master_volume(&mut self, volume: f32) {
        self.master_volume = volume.clamp(0.0, 1.0);
    }

    pub fn master_volume(&self) -> f32 {
        self.master_volume
    }

    /// Registers a raw PCM clip directly (useful for procedural SFX and tests).
    pub fn register_clip(&mut self, asset_path: impl Into<String>, clip: AudioClip) {
        self.clips.insert(asset_path.into(), clip);
    }

    /// Decodes a standard 16-bit PCM WAV byte slice into a mono f32 `AudioClip`.
    pub fn register_wav_bytes(
        &mut self,
        asset_path: impl Into<String>,
        bytes: &[u8],
    ) -> Result<(), AudioError> {
        let clip = decode_wav_pcm16(bytes)?;
        self.clips.insert(asset_path.into(), clip);
        Ok(())
    }

    /// Starts playing `asset_path` for `entity_id`.
    pub fn play(
        &mut self,
        entity_id: impl Into<String>,
        asset_path: impl Into<String>,
        volume: f32,
        looping: bool,
    ) {
        let entity_id = entity_id.into();
        let asset_path = asset_path.into();
        let clamped_vol = volume.clamp(0.0, 1.0);

        // Cap simultaneous voices to prevent runaway memory/CPU on mobile.
        const MAX_VOICES: usize = 32;
        if self.voices.len() >= MAX_VOICES {
            self.voices.remove(0);
        }

        self.voices.push(ActiveVoice {
            entity_id: entity_id.clone(),
            asset_path: asset_path.clone(),
            volume: clamped_vol,
            looping,
            cursor: 0,
        });

        self.pending_events.push(AudioEvent::Played {
            entity_id,
            asset_path,
            volume: clamped_vol,
            looping,
        });
    }

    /// Stops all active voices matching `(entity_id, asset_path)`.
    pub fn stop(&mut self, entity_id: &str, asset_path: &str) {
        let before = self.voices.len();
        self.voices
            .retain(|v| !(v.entity_id == entity_id && v.asset_path == asset_path));
        if self.voices.len() < before {
            self.pending_events.push(AudioEvent::Stopped {
                entity_id: entity_id.to_string(),
                asset_path: asset_path.to_string(),
            });
        }
    }

    /// Stops all active voices immediately.
    pub fn stop_all(&mut self) {
        if !self.voices.is_empty() {
            self.voices.clear();
            self.pending_events.push(AudioEvent::StoppedAll);
        }
    }

    pub fn active_voice_count(&self) -> usize {
        self.voices.len()
    }

    pub fn drain_events(&mut self) -> Vec<AudioEvent> {
        std::mem::take(&mut self.pending_events)
    }

    /// Mixes active voices into `out_mono` (clamped to `[-1.0, 1.0]`) and retires finished voices.
    pub fn mix_frames(&mut self, out_mono: &mut [f32]) {
        out_mono.fill(0.0);
        let master = self.master_volume;

        let mut finished = Vec::new();
        for (idx, voice) in self.voices.iter_mut().enumerate() {
            let Some(clip) = self.clips.get(&voice.asset_path) else {
                // Keep voice alive only if looping; one-shots without decoded PCM retire.
                if !voice.looping {
                    finished.push(idx);
                }
                continue;
            };
            if clip.samples.is_empty() {
                finished.push(idx);
                continue;
            }

            let gain = voice.volume * master;
            for sample_out in out_mono.iter_mut() {
                if voice.cursor >= clip.samples.len() {
                    if voice.looping {
                        voice.cursor = 0;
                    } else {
                        finished.push(idx);
                        break;
                    }
                }
                *sample_out += clip.samples[voice.cursor] * gain;
                voice.cursor += 1;
            }
        }

        for idx in finished.into_iter().rev() {
            self.voices.remove(idx);
        }

        for s in out_mono.iter_mut() {
            *s = s.clamp(-1.0, 1.0);
        }
    }
}

/// Minimal RIFF/WAVE 16-bit PCM decoder (mono or stereo downmixed to mono).
pub fn decode_wav_pcm16(bytes: &[u8]) -> Result<AudioClip, AudioError> {
    if bytes.len() < 44 || &bytes[0..4] != b"RIFF" || &bytes[8..12] != b"WAVE" {
        return Err(AudioError::InvalidWav(
            "missing RIFF/WAVE header".to_string(),
        ));
    }

    let mut offset = 12usize;
    let mut channels = 0u16;
    let mut sample_rate = 0u32;
    let mut bits_per_sample = 0u16;
    let mut data_slice: Option<&[u8]> = None;

    while offset + 8 <= bytes.len() {
        let chunk_id = &bytes[offset..offset + 4];
        let chunk_size = u32::from_le_bytes([
            bytes[offset + 4],
            bytes[offset + 5],
            bytes[offset + 6],
            bytes[offset + 7],
        ]) as usize;
        let payload_start = offset + 8;
        let payload_end = payload_start.saturating_add(chunk_size).min(bytes.len());

        if chunk_id == b"fmt " && payload_end - payload_start >= 16 {
            let fmt = &bytes[payload_start..payload_end];
            let audio_format = u16::from_le_bytes([fmt[0], fmt[1]]);
            if audio_format != 1 {
                return Err(AudioError::InvalidWav(format!(
                    "only uncompressed PCM (format 1) supported, got {audio_format}"
                )));
            }
            channels = u16::from_le_bytes([fmt[2], fmt[3]]);
            sample_rate = u32::from_le_bytes([fmt[4], fmt[5], fmt[6], fmt[7]]);
            bits_per_sample = u16::from_le_bytes([fmt[14], fmt[15]]);
        } else if chunk_id == b"data" {
            data_slice = Some(&bytes[payload_start..payload_end]);
        }

        // Chunks are word-aligned (padded to even byte count).
        offset = payload_end + (chunk_size % 2);
    }

    if bits_per_sample != 16 || channels == 0 || sample_rate == 0 {
        return Err(AudioError::InvalidWav(
            "invalid fmt chunk (requires 16-bit PCM)".to_string(),
        ));
    }
    let data =
        data_slice.ok_or_else(|| AudioError::InvalidWav("missing data chunk".to_string()))?;

    let frame_bytes = (channels as usize) * 2;
    let frame_count = data.len() / frame_bytes;
    let mut samples = Vec::with_capacity(frame_count);

    for f in 0..frame_count {
        let mut acc = 0.0f32;
        for c in 0..(channels as usize) {
            let idx = f * frame_bytes + c * 2;
            let raw = i16::from_le_bytes([data[idx], data[idx + 1]]);
            acc += (raw as f32) / 32768.0;
        }
        samples.push(acc / (channels as f32));
    }

    Ok(AudioClip {
        sample_rate,
        samples,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn make_test_wav(samples: &[i16], sample_rate: u32) -> Vec<u8> {
        let data_bytes = (samples.len() * 2) as u32;
        let riff_size = 36 + data_bytes;
        let mut out = Vec::with_capacity(44 + data_bytes as usize);
        out.extend_from_slice(b"RIFF");
        out.extend_from_slice(&riff_size.to_le_bytes());
        out.extend_from_slice(b"WAVE");
        out.extend_from_slice(b"fmt ");
        out.extend_from_slice(&16u32.to_le_bytes());
        out.extend_from_slice(&1u16.to_le_bytes()); // PCM
        out.extend_from_slice(&1u16.to_le_bytes()); // Mono
        out.extend_from_slice(&sample_rate.to_le_bytes());
        out.extend_from_slice(&(sample_rate * 2).to_le_bytes());
        out.extend_from_slice(&2u16.to_le_bytes());
        out.extend_from_slice(&16u16.to_le_bytes());
        out.extend_from_slice(b"data");
        out.extend_from_slice(&data_bytes.to_le_bytes());
        for &s in samples {
            out.extend_from_slice(&s.to_le_bytes());
        }
        out
    }

    #[test]
    fn decodes_wav_and_mixes_one_shot_and_looping_voices() {
        let mut engine = AudioEngine::new();
        let wav = make_test_wav(&[16384, -16384, 8192, 0], 44100);
        engine
            .register_wav_bytes("assets/audio/jump.wav", &wav)
            .unwrap();

        engine.play("ent_player", "assets/audio/jump.wav", 0.5, false);
        assert_eq!(engine.active_voice_count(), 1);

        let mut buf = [0.0f32; 4];
        engine.mix_frames(&mut buf);
        assert!((buf[0] - 0.25).abs() < 1e-3);
        assert!((buf[1] + 0.25).abs() < 1e-3);

        // Next mix should retire the finished one-shot voice.
        engine.mix_frames(&mut buf);
        assert_eq!(engine.active_voice_count(), 0);

        engine.play("ent_bgm", "assets/audio/jump.wav", 0.5, true);
        engine.mix_frames(&mut buf);
        assert_eq!(engine.active_voice_count(), 1);
        engine.stop("ent_bgm", "assets/audio/jump.wav");
        assert_eq!(engine.active_voice_count(), 0);
    }
}
