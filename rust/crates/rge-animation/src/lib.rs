//! `rge-animation`: Deterministic sprite-sheet frame animation clips and UV calculation.

use serde::{Deserialize, Serialize};

/// Uniform grid layout for a sprite sheet texture.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct SpriteSheetGrid {
    pub columns: u32,
    pub rows: u32,
}

/// Normalized `[0, 1]` UV rectangle for a single sprite frame.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct UvRect {
    pub u0: f32,
    pub v0: f32,
    pub u1: f32,
    pub v1: f32,
}

impl Default for UvRect {
    fn default() -> Self {
        Self {
            u0: 0.0,
            v0: 0.0,
            u1: 1.0,
            v1: 1.0,
        }
    }
}

/// Sequence of frame indices played at a fixed frame rate.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct AnimationClip {
    pub name: String,
    pub frames: Vec<u32>,
    pub fps: f32,
    pub looping: bool,
}

/// Deterministic playback cursor for an `AnimationClip`.
#[derive(Debug, Clone, PartialEq)]
pub struct AnimationPlayer {
    pub clip: AnimationClip,
    elapsed_secs: f32,
}

impl AnimationPlayer {
    pub fn new(clip: AnimationClip) -> Self {
        Self {
            clip,
            elapsed_secs: 0.0,
        }
    }

    pub fn reset(&mut self) {
        self.elapsed_secs = 0.0;
    }

    pub fn advance(&mut self, dt_secs: f32) {
        if dt_secs.is_finite() && dt_secs > 0.0 {
            self.elapsed_secs += dt_secs;
        }
    }

    pub fn is_finished(&self) -> bool {
        if self.clip.looping || self.clip.frames.is_empty() || self.clip.fps <= 0.0 {
            return false;
        }
        let duration = self.clip.frames.len() as f32 / self.clip.fps;
        self.elapsed_secs >= duration
    }

    pub fn current_frame_index(&self) -> u32 {
        if self.clip.frames.is_empty() {
            return 0;
        }
        if self.clip.fps <= 0.0 || !self.clip.fps.is_finite() {
            return self.clip.frames[0];
        }
        let raw_step = (self.elapsed_secs * self.clip.fps).floor() as usize;
        let idx = if self.clip.looping {
            raw_step % self.clip.frames.len()
        } else {
            raw_step.min(self.clip.frames.len() - 1)
        };
        self.clip.frames[idx]
    }

    pub fn current_uv(&self, grid: SpriteSheetGrid) -> UvRect {
        uv_for_frame(self.current_frame_index(), grid)
    }
}

/// Computes normalized UV bounds for a 0-based row-major frame index on a sprite sheet grid.
pub fn uv_for_frame(frame_index: u32, grid: SpriteSheetGrid) -> UvRect {
    let cols = grid.columns.max(1);
    let rows = grid.rows.max(1);
    let total = cols.saturating_mul(rows).max(1);
    let clamped = frame_index % total;
    let col = clamped % cols;
    let row = clamped / cols;

    let du = 1.0 / cols as f32;
    let dv = 1.0 / rows as f32;

    UvRect {
        u0: col as f32 * du,
        v0: row as f32 * dv,
        u1: (col + 1) as f32 * du,
        v1: (row + 1) as f32 * dv,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn looping_clip_wraps_deterministically() {
        let clip = AnimationClip {
            name: "run".to_string(),
            frames: vec![0, 1, 2, 3],
            fps: 10.0,
            looping: true,
        };
        let mut player = AnimationPlayer::new(clip);
        assert_eq!(player.current_frame_index(), 0);
        player.advance(0.15);
        assert_eq!(player.current_frame_index(), 1);
        player.advance(0.30); // total 0.45s -> step 4 % 4 = 0
        assert_eq!(player.current_frame_index(), 0);
        assert!(!player.is_finished());
    }

    #[test]
    fn oneshot_clip_clamps_and_computes_uv() {
        let clip = AnimationClip {
            name: "jump".to_string(),
            frames: vec![2, 3],
            fps: 4.0,
            looping: false,
        };
        let mut player = AnimationPlayer::new(clip);
        player.advance(1.0);
        assert!(player.is_finished());
        assert_eq!(player.current_frame_index(), 3);

        let uv = player.current_uv(SpriteSheetGrid {
            columns: 2,
            rows: 2,
        });
        assert_eq!(
            uv,
            UvRect {
                u0: 0.5,
                v0: 0.5,
                u1: 1.0,
                v1: 1.0
            }
        );
    }
}
