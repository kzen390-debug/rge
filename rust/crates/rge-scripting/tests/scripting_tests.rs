use rge_physics::DebugShapeKind;
use rge_scripting::{
    ColliderSnapshot, EntitySnapshot, InputSnapshot, SandboxLimits, ScriptCommand, ScriptContext,
    ScriptEngine, ScriptFrameState,
};
use std::collections::BTreeMap;

fn sample_state() -> ScriptFrameState {
    let mut entities = BTreeMap::new();
    entities.insert(
        "ent_player".to_string(),
        EntitySnapshot {
            id: "ent_player".to_string(),
            name: "Player".to_string(),
            active: true,
            tags: vec!["player".to_string()],
            position: [100.0, 200.0],
            rotation_deg: 0.0,
            velocity: [0.0, 0.0],
            grounded: true,
        },
    );
    entities.insert(
        "ent_coin".to_string(),
        EntitySnapshot {
            id: "ent_coin".to_string(),
            name: "Coin".to_string(),
            active: true,
            tags: vec!["collectible".to_string()],
            position: [180.0, 200.0],
            rotation_deg: 0.0,
            velocity: [0.0, 0.0],
            grounded: false,
        },
    );

    let mut input = InputSnapshot::default();
    input.pressed.insert("move_right".to_string());
    input.just_pressed.insert("jump".to_string());
    input.pointer_world_pos = [320.0, 180.0];

    ScriptFrameState {
        entities,
        colliders: vec![ColliderSnapshot {
            entity_id: "ent_floor".to_string(),
            position_px: [100.0, 100.0],
            layer_bit: 0b0001,
            is_sensor: false,
            shape: DebugShapeKind::Box {
                half_extents_px: [200.0, 16.0],
            },
        }],
        input,
        commands: Vec::new(),
        logs: Vec::new(),
    }
}

#[test]
fn gameplay_script_reads_input_applies_velocity_and_raycasts() {
    let mut scripts = BTreeMap::new();
    scripts.insert(
        "scripts/player.rhai".to_string(),
        r#"
        fn on_fixed_update(ctx, self_id, props, dt) {
            let speed = props.speed;
            let vx = 0.0;
            if ctx.is_pressed("move_right") {
                vx = speed;
                ctx.set_flip_x(self_id, false);
            }
            let vy = 0.0;
            if ctx.just_pressed("jump") && ctx.is_grounded(self_id) {
                vy = props.jump_speed;
                ctx.play_sound(self_id, "assets/audio/jump.wav");
            }
            ctx.set_velocity(self_id, vx, vy);

            let hit = ctx.raycast(100.0, 200.0, 0.0, -1.0, 200.0, 1);
            if hit != () {
                ctx.log("floor=" + hit.entity_id);
            }
        }
        "#
        .to_string(),
    );

    let mut engine = ScriptEngine::new(SandboxLimits::runtime());
    engine.load_scripts(&scripts);
    assert_eq!(engine.compiled_script_count(), 1);
    assert!(engine.diagnostics().is_empty());

    let mut props = BTreeMap::new();
    props.insert("speed".to_string(), serde_json::json!(240.0));
    props.insert("jump_speed".to_string(), serde_json::json!(420.0));
    engine.ensure_instance("ent_player", "scripts/player.rhai", &props);

    let ctx = ScriptContext::new(sample_state());
    engine.call_on_fixed_update("ent_player", "scripts/player.rhai", ctx.clone(), 1.0 / 60.0);
    assert!(
        engine.diagnostics().is_empty(),
        "{:?}",
        engine.diagnostics()
    );

    let out = ctx.into_state();
    assert!(out.commands.contains(&ScriptCommand::SetVelocity {
        entity_id: "ent_player".to_string(),
        velocity: [240.0, 420.0],
    }));
    assert!(out.commands.contains(&ScriptCommand::PlaySound {
        entity_id: "ent_player".to_string(),
        audio_id: "assets/audio/jump.wav".to_string(),
    }));
    assert_eq!(out.logs, vec!["floor=ent_floor".to_string()]);
}

#[test]
fn sandbox_blocks_infinite_loop_without_crashing_engine() {
    let mut scripts = BTreeMap::new();
    scripts.insert(
        "scripts/hang.rhai".to_string(),
        r#"
        fn on_update(ctx, self_id, props, dt) {
            loop {
                let x = 1 + 1;
            }
        }
        "#
        .to_string(),
    );

    let mut engine = ScriptEngine::new(SandboxLimits::runtime());
    engine.load_scripts(&scripts);
    engine.ensure_instance("ent_player", "scripts/hang.rhai", &BTreeMap::new());

    let ctx = ScriptContext::new(sample_state());
    engine.call_on_update("ent_player", "scripts/hang.rhai", ctx, 1.0 / 60.0);

    assert_eq!(engine.diagnostics().len(), 1);
    assert_eq!(engine.diagnostics()[0].hook, "on_update");
    assert!(
        engine.diagnostics()[0]
            .message
            .to_lowercase()
            .contains("operations"),
        "expected max_operations error, got: {}",
        engine.diagnostics()[0].message
    );
}

#[test]
fn trigger_hook_destroys_collectible_and_logs() {
    let mut scripts = BTreeMap::new();
    scripts.insert(
        "scripts/coin_collector.rhai".to_string(),
        r#"
        fn on_trigger_enter(ctx, self_id, props, other_id, other_tags) {
            if other_tags.contains("collectible") {
                ctx.destroy(other_id);
                ctx.log("collected:" + other_id);
            }
        }
        "#
        .to_string(),
    );

    let mut engine = ScriptEngine::new(SandboxLimits::runtime());
    engine.load_scripts(&scripts);
    engine.ensure_instance(
        "ent_player",
        "scripts/coin_collector.rhai",
        &BTreeMap::new(),
    );

    let ctx = ScriptContext::new(sample_state());
    engine.call_collision_hook(
        "on_trigger_enter",
        "ent_player",
        "scripts/coin_collector.rhai",
        ctx.clone(),
        "ent_coin",
        &["collectible".to_string()],
    );

    assert!(engine.diagnostics().is_empty());
    let out = ctx.into_state();
    assert!(out.commands.contains(&ScriptCommand::DestroyEntity {
        entity_id: "ent_coin".to_string(),
    }));
    assert_eq!(out.logs, vec!["collected:ent_coin".to_string()]);
}
