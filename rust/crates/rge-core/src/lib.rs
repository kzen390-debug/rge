//! `rge-core`: Runtime scene world state, 2D camera, physics, scripting, input, audio,
//! transform hierarchy, and fixed-timestep clock.

pub mod camera;
pub mod editor;
pub mod input;
pub mod world;

pub use camera::ViewportCamera;
pub use editor::{EditorHistory, EditorSession, EditorStateSnapshot, EntityPatch, EntitySummary};
pub use input::InputManager;
pub use world::{CoreError, EngineStats, WorldState, WorldTransform};

#[cfg(test)]
mod tests {
    use super::*;
    use rge_format::model::{
        BodyType, Collider, ColliderShape, Entity, Physics, ScriptAttachment, Transform,
    };
    use rge_format::{ArchiveLimits, RgeArchive};
    use std::collections::BTreeMap;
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

    #[test]
    fn rhai_script_drives_player_movement_and_collects_sensor_coin() {
        let mut project =
            RgeArchive::open_and_validate(minimal_rge_path(), &ArchiveLimits::default()).unwrap();
        project.project.default_gravity = [0.0, 0.0];

        let script_src = r#"
        fn on_start(ctx, self_id, props) {
            ctx.log("started:" + self_id);
        }

        fn on_fixed_update(ctx, self_id, props, dt) {
            if ctx.is_pressed("move_right") {
                ctx.set_velocity(self_id, props.speed, 0.0);
            }
        }

        fn on_trigger_enter(ctx, self_id, props, other_id, other_tags) {
            if other_tags.contains("coin") {
                ctx.destroy(other_id);
                ctx.play_sound(self_id, "assets/audio/coin.wav");
                ctx.log("collected:" + other_id);
            }
        }
        "#
        .to_string();
        project
            .scripts
            .insert("scripts/runner.rhai".to_string(), script_src);

        let starting = project.project.starting_scene.clone();
        let scene = project.scenes.get_mut(&starting).unwrap();
        let mut props = BTreeMap::new();
        props.insert("speed".to_string(), serde_json::json!(240.0));
        scene.entities[0].scripts = vec![ScriptAttachment {
            path: "scripts/runner.rhai".to_string(),
            enabled: true,
            properties: props,
        }];
        scene.entities[0].transform.position = [0.0, 0.0];
        if let Some(p) = &mut scene.entities[0].physics {
            p.collider.layer_bit = 0b0010;
            p.collider.mask_bits = 0b0111;
        }

        scene.entities.push(Entity {
            id: "ent_coin".to_string(),
            name: "Coin".to_string(),
            parent_id: None,
            active: true,
            tags: vec!["coin".to_string()],
            transform: Transform {
                position: [72.0, 0.0],
                rotation_deg: 0.0,
                scale: [1.0, 1.0],
            },
            sprite: None,
            physics: Some(Physics {
                body_type: BodyType::Static,
                fixed_rotation: true,
                gravity_scale: Some(0.0),
                linear_damping: Some(0.0),
                collider: Collider {
                    shape: ColliderShape::Box {
                        half_extents: [16.0, 16.0],
                    },
                    offset: Some([0.0, 0.0]),
                    is_sensor: true,
                    friction: Some(0.0),
                    restitution: Some(0.0),
                    density: Some(1.0),
                    layer_bit: 0b0100,
                    mask_bits: 0b0010,
                },
            }),
            audio_sources: vec![],
            scripts: vec![],
        });

        let mut world = WorldState::from_project(project).unwrap();
        world.input.set_action_pressed("move_right", true);

        // Simulate 0.5s (30 ticks at 60Hz)
        for _ in 0..30 {
            world.step(1.0 / 60.0);
        }

        assert!(
            world.script_diagnostics().is_empty(),
            "unexpected script errors: {:?}",
            world.script_diagnostics()
        );
        assert!(world
            .script_logs
            .contains(&"started:ent_player".to_string()));
        assert!(world
            .script_logs
            .contains(&"collected:ent_coin".to_string()));

        let coin = world
            .active_scene()
            .unwrap()
            .entities
            .iter()
            .find(|e| e.id == "ent_coin")
            .unwrap();
        assert!(!coin.active, "coin should be destroyed on trigger enter");
        assert!(!world.audio.drain_events().is_empty());
    }

    #[test]
    fn editor_session_pick_drag_snap_undo_redo_and_play_restore() {
        let project =
            RgeArchive::open_and_validate(minimal_rge_path(), &ArchiveLimits::default()).unwrap();
        let mut world = WorldState::from_project(project).unwrap();
        world.camera.set_viewport_size(1280, 720);

        let mut editor = EditorSession::new();
        editor.reset_for_loaded_project(&mut world);
        assert!(!editor.play_mode);
        assert!(!world.play_mode);
        // Edit mode pauses simulation ticks.
        assert_eq!(world.step(0.05), 0);

        // Pick player entity at its projected screen coordinates.
        let player_world_pos = world
            .active_scene()
            .unwrap()
            .entities
            .iter()
            .find(|e| e.id == "ent_player")
            .unwrap()
            .transform
            .position;
        let screen_pt = world.camera.world_to_screen(player_world_pos);
        let picked = editor.pick_entity_at_screen(&mut world, screen_pt[0], screen_pt[1]);
        assert_eq!(picked.as_deref(), Some("ent_player"));

        // Drag with 16px grid snap and commit as one undo step.
        editor.grid_snap_px = 16.0;
        assert!(editor.drag_selected_screen(&mut world, 25.0, -18.0));
        editor.commit_drag();
        let moved_pos = world
            .active_scene()
            .unwrap()
            .entities
            .iter()
            .find(|e| e.id == "ent_player")
            .unwrap()
            .transform
            .position;
        assert_eq!(moved_pos[0] % 16.0, 0.0);
        assert_eq!(moved_pos[1] % 16.0, 0.0);
        assert!(editor.history.can_undo());

        // Undo restores original position; Redo reapplies snapped position.
        assert!(editor.undo(&mut world));
        let undone_pos = world
            .active_scene()
            .unwrap()
            .entities
            .iter()
            .find(|e| e.id == "ent_player")
            .unwrap()
            .transform
            .position;
        assert!((undone_pos[0] - player_world_pos[0]).abs() < 1e-4);
        assert!(editor.redo(&mut world));

        // Create, patch, duplicate, and delete an entity.
        let new_id = editor
            .create_entity(&mut world, "Coin", [300.0, 200.0], None)
            .expect("create entity");
        editor
            .update_entity(
                &mut world,
                &new_id,
                EntityPatch {
                    parent_id: Some("ent_player".to_string()),
                    rotation_deg: Some(45.0),
                    sprite_z_index: Some(3),
                    sprite_animation: Some(
                        serde_json::json!({"clip": "run", "fps": 12, "frames": 4, "loop": true}),
                    ),
                    physics_body_type: Some(BodyType::Static),
                    ..Default::default()
                },
            )
            .expect("patch entity");
        let patched = world
            .active_scene()
            .unwrap()
            .entities
            .iter()
            .find(|e| e.id == new_id)
            .unwrap();
        assert_eq!(patched.parent_id.as_deref(), Some("ent_player"));
        assert!(patched
            .sprite
            .as_ref()
            .and_then(|s| s.animation.as_ref())
            .is_some());
        let dup_id = editor
            .duplicate_entity(&mut world, &new_id)
            .expect("duplicate entity");
        assert!(editor.delete_entity(&mut world, &dup_id));

        // Enter Play mode: physics moves dynamic player; Exit Play mode restores authored snapshot.
        let authored_y = world
            .active_scene()
            .unwrap()
            .entities
            .iter()
            .find(|e| e.id == "ent_player")
            .unwrap()
            .transform
            .position[1];
        assert!(editor.enter_play_mode(&mut world));
        assert!(world.play_mode);
        assert!(world.step(0.1) > 0);
        let falling_y = world
            .active_scene()
            .unwrap()
            .entities
            .iter()
            .find(|e| e.id == "ent_player")
            .unwrap()
            .transform
            .position[1];
        assert!(
            falling_y < authored_y,
            "dynamic player should fall in Play mode"
        );

        assert!(editor.exit_play_mode(&mut world));
        assert!(!world.play_mode);
        let restored_y = world
            .active_scene()
            .unwrap()
            .entities
            .iter()
            .find(|e| e.id == "ent_player")
            .unwrap()
            .transform
            .position[1];
        assert!((restored_y - authored_y).abs() < 1e-4);

        // Export authored project bytes and re-validate cleanly.
        let exported = editor
            .export_project_bytes(&mut world)
            .expect("export .rge bytes");
        let reloaded = RgeArchive::read_and_validate(
            std::io::Cursor::new(&exported),
            exported.len() as u64,
            &ArchiveLimits::default(),
        )
        .expect("exported .rge should pass validation");
        assert_eq!(reloaded.project.name, "Starter Platformer");
    }
}
