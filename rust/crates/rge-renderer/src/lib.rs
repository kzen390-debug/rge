//! `rge-renderer`: `wgpu` 2D sprite renderer (Vulkan primary, GLES3 fallback) and
//! deterministic headless offscreen PNG capture.

pub mod batch;
pub mod gpu;
pub mod offscreen;

pub use batch::{BuiltFrame, DrawBatch, SpriteBatcher, SpriteVertex, DEBUG_WHITE_ASSET};
pub use gpu::{RenderMetrics, RendererBackend, WgpuRenderer};
pub use offscreen::{decode_png_rgba, encode_png_rgba, OffscreenRenderer};

use thiserror::Error;

/// Errors returned by GPU and offscreen rendering operations.
#[derive(Debug, Error)]
pub enum RendererError {
    #[error("no compatible graphics backend available: {0}")]
    BackendUnavailable(String),

    #[error("surface error: {0}")]
    Surface(String),

    #[error("PNG decode error: {0}")]
    ImageDecode(String),

    #[error("PNG encode error: {0}")]
    ImageEncode(String),
}

#[cfg(test)]
mod tests {
    use super::*;
    use rge_core::WorldState;
    use rge_format::{ArchiveLimits, RgeArchive};
    use std::path::PathBuf;

    fn minimal_rge_path() -> PathBuf {
        PathBuf::from(env!("CARGO_MANIFEST_DIR"))
            .join("../../../fixtures/valid/minimal.rge")
            .canonicalize()
            .expect("minimal.rge fixture should exist")
    }

    #[test]
    fn sprite_batcher_builds_sorted_quads_from_minimal_rge() {
        let project =
            RgeArchive::open_and_validate(minimal_rge_path(), &ArchiveLimits::default()).unwrap();
        let world = WorldState::from_project(project).unwrap();
        let frame = SpriteBatcher::build(&world);

        assert_eq!(frame.sprite_count, 1);
        assert_eq!(frame.debug_quad_count, 0);
        assert_eq!(frame.vertices.len(), 4);
        assert_eq!(frame.indices.len(), 6);
        assert_eq!(frame.batches.len(), 1);
        assert_eq!(frame.batches[0].asset_path, "assets/sprites/hero.png");
    }

    #[test]
    fn physics_debug_overlay_emits_wireframe_quads_when_enabled() {
        let project =
            RgeArchive::open_and_validate(minimal_rge_path(), &ArchiveLimits::default()).unwrap();
        let mut world = WorldState::from_project(project).unwrap();
        world.show_physics_debug = true;

        let frame = SpriteBatcher::build(&world);
        assert_eq!(frame.sprite_count, 1);
        assert_eq!(frame.debug_quad_count, 4);
        assert_eq!(frame.batches.len(), 2);
        assert_eq!(frame.batches[1].asset_path, DEBUG_WHITE_ASSET);
    }

    #[test]
    fn offscreen_png_capture_is_valid_and_deterministic() {
        let project =
            RgeArchive::open_and_validate(minimal_rge_path(), &ArchiveLimits::default()).unwrap();
        let world = WorldState::from_project(project).unwrap();

        let png_a = OffscreenRenderer::render_png(&world, 320, 180).unwrap();
        let png_b = OffscreenRenderer::render_png(&world, 320, 180).unwrap();

        assert_eq!(&png_a[0..8], b"\x89PNG\r\n\x1a\n");
        assert_eq!(png_a, png_b, "offscreen render must be byte-deterministic");
    }
}
