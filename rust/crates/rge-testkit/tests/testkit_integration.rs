use rge_format::model::{
    BodyType, Camera, Collider, ColliderShape, Entity, InputActionConfig, InputState, Manifest,
    Physics, ProjectConfig, RgeTest, Scene, ScriptAttachment, Sprite, TestAssertion, TestInput,
    TestStep, Transform, VirtualResolution,
};
use rge_format::RgeProject;
use rge_renderer::encode_png_rgba;
use rge_testkit::{
    compare_png_bytes, compare_rgba, generate_diff_heatmap_png, run_project_suite, run_test,
    RunStatus, TestRunConfig, VisualDiffThreshold,
};
use std::collections::BTreeMap;

fn make_solid_png(w: u32, h: u32, rgba: [u8; 4]) -> Vec<u8> {
    let mut buf = Vec::with_capacity((w * h * 4) as usize);
    for _ in 0..(w * h) {
        buf.extend_from_slice(&rgba);
    }
    encode_png_rgba(w, h, &buf).expect("encode solid png")
}

fn build_playable_platformer_project() -> RgeProject {
    let mut collision_layers = BTreeMap::new();
    collision_layers.insert("0".to_string(), "world".to_string());
    collision_layers.insert("1".to_string(), "player".to_string());
    collision_layers.insert("2".to_string(), "coin".to_string());

    let mut input_actions = BTreeMap::new();
    input_actions.insert(
        "move_right".to_string(),
        InputActionConfig {
            virtual_control: "dpad_right".to_string(),
        },
    );
    input_actions.insert(
        "jump".to_string(),
        InputActionConfig {
            virtual_control: "button_a".to_string(),
        },
    );

    let project = ProjectConfig {
        schema_version: 1,
        name: "Testkit Platformer".to_string(),
        starting_scene: "scenes/level_1.json".to_string(),
        orientation: rge_format::model::Orientation::Landscape,
        virtual_resolution: VirtualResolution {
            width: 320,
            height: 180,
        },
        coordinate_system: "y_up_right_handed".to_string(),
        pixels_per_meter: 64.0,
        default_gravity: [0.0, -9.81],
        fixed_timestep_hz: 60,
        collision_layers,
        input_actions,
    };

    let player = Entity {
        id: "ent_player".to_string(),
        name: "Player".to_string(),
        parent_id: None,
        active: true,
        tags: vec!["player".to_string()],
        transform: Transform {
            position: [80.0, 90.0],
            rotation_deg: 0.0,
            scale: [1.0, 1.0],
        },
        sprite: Some(Sprite {
            asset_path: "assets/sprites/hero.png".to_string(),
            size: [32.0, 32.0],
            tint: Some([1.0, 1.0, 1.0, 1.0]),
            layer: "actors".to_string(),
            z_index: 10,
            flip_x: false,
            flip_y: false,
            animation: None,
        }),
        physics: Some(Physics {
            body_type: BodyType::Dynamic,
            fixed_rotation: true,
            gravity_scale: Some(1.0),
            linear_damping: Some(0.05),
            collider: Collider {
                shape: ColliderShape::Box {
                    half_extents: [16.0, 16.0],
                },
                offset: Some([0.0, 0.0]),
                is_sensor: false,
                friction: Some(0.2),
                restitution: Some(0.0),
                density: Some(1.0),
                layer_bit: 1,
                mask_bits: 7,
            },
        }),
        audio_sources: Vec::new(),
        scripts: vec![ScriptAttachment {
            path: "scripts/player.rhai".to_string(),
            enabled: true,
            properties: BTreeMap::new(),
        }],
    };

    let ground = Entity {
        id: "ent_ground".to_string(),
        name: "Ground".to_string(),
        parent_id: None,
        active: true,
        tags: vec!["world".to_string()],
        transform: Transform {
            position: [200.0, 40.0],
            rotation_deg: 0.0,
            scale: [1.0, 1.0],
        },
        sprite: Some(Sprite {
            asset_path: "assets/sprites/ground.png".to_string(),
            size: [400.0, 32.0],
            tint: Some([1.0, 1.0, 1.0, 1.0]),
            layer: "world".to_string(),
            z_index: 0,
            flip_x: false,
            flip_y: false,
            animation: None,
        }),
        physics: Some(Physics {
            body_type: BodyType::Static,
            fixed_rotation: true,
            gravity_scale: Some(0.0),
            linear_damping: Some(0.0),
            collider: Collider {
                shape: ColliderShape::Box {
                    half_extents: [200.0, 16.0],
                },
                offset: Some([0.0, 0.0]),
                is_sensor: false,
                friction: Some(0.4),
                restitution: Some(0.0),
                density: Some(1.0),
                layer_bit: 1,
                mask_bits: 7,
            },
        }),
        audio_sources: Vec::new(),
        scripts: Vec::new(),
    };

    let coin = Entity {
        id: "ent_coin".to_string(),
        name: "Coin".to_string(),
        parent_id: None,
        active: true,
        tags: vec!["coin".to_string()],
        transform: Transform {
            position: [180.0, 72.0],
            rotation_deg: 0.0,
            scale: [1.0, 1.0],
        },
        sprite: Some(Sprite {
            asset_path: "assets/sprites/coin.png".to_string(),
            size: [20.0, 20.0],
            tint: Some([1.0, 1.0, 1.0, 1.0]),
            layer: "actors".to_string(),
            z_index: 5,
            flip_x: false,
            flip_y: false,
            animation: None,
        }),
        physics: Some(Physics {
            body_type: BodyType::Static,
            fixed_rotation: true,
            gravity_scale: Some(0.0),
            linear_damping: Some(0.0),
            collider: Collider {
                shape: ColliderShape::Circle { radius: 14.0 },
                offset: Some([0.0, 0.0]),
                is_sensor: true,
                friction: Some(0.0),
                restitution: Some(0.0),
                density: Some(1.0),
                layer_bit: 2,
                mask_bits: 7,
            },
        }),
        audio_sources: Vec::new(),
        scripts: Vec::new(),
    };

    let goal = Entity {
        id: "ent_goal".to_string(),
        name: "Goal".to_string(),
        parent_id: None,
        active: true,
        tags: vec!["goal".to_string()],
        transform: Transform {
            position: [280.0, 72.0],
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
                    half_extents: [16.0, 24.0],
                },
                offset: Some([0.0, 0.0]),
                is_sensor: true,
                friction: Some(0.0),
                restitution: Some(0.0),
                density: Some(1.0),
                layer_bit: 2,
                mask_bits: 7,
            },
        }),
        audio_sources: Vec::new(),
        scripts: Vec::new(),
    };

    let level_1 = Scene {
        schema_version: 1,
        scene_id: "level_1".to_string(),
        name: "Level 1".to_string(),
        gravity_override: None,
        background_color: [0.08, 0.1, 0.14, 1.0],
        camera: Camera {
            position: [160.0, 90.0],
            zoom: 1.0,
            follow_entity_id: None,
            follow_smoothing: Some(0.0),
            bounds: None,
        },
        render_layers: vec![
            "background".to_string(),
            "world".to_string(),
            "actors".to_string(),
            "ui".to_string(),
        ],
        entities: vec![ground, coin, goal, player],
    };

    let level_2 = Scene {
        schema_version: 1,
        scene_id: "level_2".to_string(),
        name: "Level 2".to_string(),
        gravity_override: None,
        background_color: [0.1, 0.16, 0.12, 1.0],
        camera: Camera {
            position: [160.0, 90.0],
            zoom: 1.0,
            follow_entity_id: None,
            follow_smoothing: Some(0.0),
            bounds: None,
        },
        render_layers: vec!["world".to_string(), "actors".to_string()],
        entities: Vec::new(),
    };

    let script_source = r#"
fn on_fixed_update(ctx, id, props, dt) {
    let vel = ctx.get_velocity(id);
    let vx = 0.0;
    if ctx.is_pressed("move_right") {
        vx = 220.0;
    }
    let vy = vel.y;
    if ctx.just_pressed("jump") {
        vy = 260.0;
    }
    ctx.set_velocity(id, vx, vy);
}

fn on_trigger_enter(ctx, id, props, other_id, other_tags) {
    if other_id == "ent_coin" {
        ctx.log("collected coin");
        ctx.destroy("ent_coin");
    }
    if other_id == "ent_goal" {
        ctx.log("reached goal");
        ctx.load_scene("scenes/level_2.json");
    }
}
"#;

    let test_spec = RgeTest {
        test_id: "full_platformer_flow".to_string(),
        scene: "scenes/level_1.json".to_string(),
        fixed_dt_hz: 60,
        max_ticks: 140,
        steps: vec![
            TestStep {
                at_tick: 0,
                input: TestInput {
                    action: "move_right".to_string(),
                    state: InputState::Press,
                },
            },
            TestStep {
                at_tick: 15,
                input: TestInput {
                    action: "jump".to_string(),
                    state: InputState::Press,
                },
            },
            TestStep {
                at_tick: 17,
                input: TestInput {
                    action: "jump".to_string(),
                    state: InputState::Release,
                },
            },
        ],
        assertions: vec![
            TestAssertion::NoScriptErrors,
            TestAssertion::EntityMovedBeyond {
                entity_id: "ent_player".to_string(),
                axis: "x".to_string(),
                min_value: 200.0,
            },
            TestAssertion::CollisionOccurred {
                entity_a: Some("ent_player".to_string()),
                entity_b: Some("ent_ground".to_string()),
            },
            TestAssertion::TriggerOccurred {
                entity_id: Some("ent_player".to_string()),
                other_entity_id: Some("ent_coin".to_string()),
            },
            TestAssertion::EntityDestroyed {
                entity_id: "ent_coin".to_string(),
            },
            TestAssertion::SceneLoaded {
                scene: "scenes/level_2.json".to_string(),
            },
        ],
    };

    let mut scenes = BTreeMap::new();
    scenes.insert("scenes/level_1.json".to_string(), level_1);
    scenes.insert("scenes/level_2.json".to_string(), level_2);

    let mut scripts = BTreeMap::new();
    scripts.insert("scripts/player.rhai".to_string(), script_source.to_string());

    let mut assets = BTreeMap::new();
    assets.insert(
        "assets/sprites/hero.png".to_string(),
        make_solid_png(16, 16, [64, 196, 255, 255]),
    );
    assets.insert(
        "assets/sprites/ground.png".to_string(),
        make_solid_png(16, 16, [80, 120, 90, 255]),
    );
    assets.insert(
        "assets/sprites/coin.png".to_string(),
        make_solid_png(16, 16, [255, 210, 48, 255]),
    );

    let mut tests = BTreeMap::new();
    tests.insert(
        "tests/full_platformer_flow.rgetest.json".to_string(),
        test_spec,
    );

    RgeProject {
        manifest: Manifest {
            magic: "RGE_ARCHIVE_V1".to_string(),
            format_version: 1,
            min_engine_version: "0.1.0".to_string(),
            project_id: "550e8400-e29b-41d4-a716-446655440001".to_string(),
            created_utc: "2026-12-10T06:00:00Z".to_string(),
            modified_utc: "2026-12-10T06:00:00Z".to_string(),
            entry_project_file: "project.json".to_string(),
            sha256_entries: BTreeMap::new(),
        },
        project,
        scenes,
        scripts,
        assets,
        tests,
        metadata: BTreeMap::new(),
    }
}

#[test]
fn all_six_assertion_types_pass_and_are_bit_for_bit_deterministic() {
    let project = build_playable_platformer_project();
    let cfg = TestRunConfig {
        capture_final_frame: true,
        frame_width: Some(160),
        frame_height: Some(90),
    };

    let run_a = run_project_suite(&project, None, &cfg);
    let run_b = run_project_suite(&project, None, &cfg);

    assert_eq!(run_a.status, RunStatus::Passed, "report: {run_a:#?}");
    assert_eq!(run_a.total, 1);
    assert_eq!(run_a.passed, 1);
    assert_eq!(run_a.failed, 0);

    let case_a = &run_a.results[0];
    let case_b = &run_b.results[0];
    assert_eq!(case_a.assertions.len(), 6);
    assert!(case_a.assertions.iter().all(|a| a.passed));
    assert_eq!(
        case_a.state_hash, case_b.state_hash,
        "deterministic simulation must produce identical SHA-256 state hash"
    );

    let png_a = case_a.final_frame_png.as_ref().expect("captured png A");
    let png_b = case_b.final_frame_png.as_ref().expect("captured png B");
    assert_eq!(png_a, png_b, "deterministic offscreen frames must match");

    let diff = compare_png_bytes(png_a, png_b).expect("compare identical frames");
    assert!((diff.ssim - 1.0).abs() < 1e-9);
    assert!(diff.rmse < 1e-9);
    assert_eq!(diff.max_channel_diff, 0);
}

#[test]
fn script_errors_and_unmet_assertions_fail_cleanly() {
    let mut project = build_playable_platformer_project();
    project.scripts.insert(
        "scripts/player.rhai".to_string(),
        "fn on_fixed_update(ctx, id, props, dt) { let x = 1 / 0; }".to_string(),
    );

    let spec = project
        .tests
        .get("tests/full_platformer_flow.rgetest.json")
        .unwrap()
        .clone();
    let report = run_test(
        &project,
        "tests/full_platformer_flow.rgetest.json",
        &spec,
        &TestRunConfig::default(),
    );

    assert_eq!(report.status, RunStatus::Failed);
    assert!(!report.script_errors.is_empty());
    assert!(!report.assertions[0].passed);
}

#[test]
fn visual_diff_metrics_and_heatmap_detect_regressions() {
    let w = 32u32;
    let h = 32u32;
    let base = vec![40u8; (w * h * 4) as usize];
    let mut shifted = base.clone();
    // Paint a bright 16x16 block in the top-left corner to simulate a visual regression.
    for y in 0..16 {
        for x in 0..16 {
            let idx = ((y * w + x) * 4) as usize;
            shifted[idx] = 240;
            shifted[idx + 1] = 220;
            shifted[idx + 2] = 60;
            shifted[idx + 3] = 255;
        }
    }

    let metrics = compare_rgba(w, h, &base, &shifted).expect("compare rgba");
    assert!(metrics.rmse > 50.0);
    assert!(metrics.ssim < 0.85);
    assert!(metrics.changed_pixel_ratio > 0.24);
    assert_eq!(metrics.max_channel_diff, 215);

    let verdict = VisualDiffThreshold::default().evaluate(metrics);
    assert!(!verdict.passed);

    let png_base = encode_png_rgba(w, h, &base).unwrap();
    let png_shifted = encode_png_rgba(w, h, &shifted).unwrap();
    let heatmap_png = generate_diff_heatmap_png(&png_base, &png_shifted).expect("heatmap png");
    assert!(heatmap_png.starts_with(b"\x89PNG\r\n\x1a\n"));
}
