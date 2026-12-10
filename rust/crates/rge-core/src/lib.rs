//! `rge-core`: Runtime scene world state, 2D camera, physics integration, transform hierarchy,
//! and fixed-timestep clock.

pub mod camera;
pub mod world;

pub use camera::ViewportCamera;
pub use world::{CoreError, EngineStats, WorldState, WorldTransform};

#[cfg(test)]
mod tests {
    use super::*;
    use rge_format::{ArchiveLimits, RgeArchive};
    use std::path::PathBuf;

    fn minimal_rge_path() -> PathBuf {
        PathBuf::from(env!("CARGO_MANIFEST_DIR"))
            .join("../../../fixtures/valid/minimal.rge")
            .canonicalize()
            .expect("minimal.rge fixture should exist")
    }

    #[test]
    fn camera_screen_world_round_trip_and_pan_zoom() {
        let mut cam = ViewportCamera::new([10.0, 20.0], 2.0, [1280, 720]);
        let world_pt = [128.0, 256.0];
        let screen_pt = cam.world_to_screen(world_pt);
        let back = cam.screen_to_world(screen_pt);
        assert!((back[0] - world_pt[0]).abs() < 1e-4);
        assert!((back[1] - world_pt[1]).abs() < 1e-4);

        cam.pan_screen(40.0, 20.0);
        assert!((cam.position[0] - -10.0).abs() < 1e-4);
        assert!((cam.position[1] - 30.0).abs() < 1e-4);

        cam.zoom_by(1000.0);
        assert_eq!(cam.zoom, ViewportCamera::MAX_ZOOM);
    }

    #[test]
    fn world_state_loads_minimal_project_and_steps_physics_deterministically() {
        let project =
            RgeArchive::open_and_validate(minimal_rge_path(), &ArchiveLimits::default()).unwrap();
        let mut world = WorldState::from_project(project).unwrap();
        assert_eq!(world.physics.body_count(), 1);

        let ticks = world.step(0.05); // 50ms at 60Hz -> 3 ticks
        assert_eq!(ticks, 3);
        assert_eq!(world.tick_count, 3);

        let transforms = world.resolve_world_transforms();
        let player = transforms.get("ent_player").expect("player transform");
        assert!((player.position[0] - 128.0).abs() < 1e-3);
        // Dynamic body under -9.81 m/s^2 gravity falls below initial y=256.0.
        assert!(
            player.position[1] < 256.0,
            "expected gravity to pull player down, got y={}",
            player.position[1]
        );
    }
}
