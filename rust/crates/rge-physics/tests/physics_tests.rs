use rge_format::model::{
    BodyType, Camera, Collider, ColliderShape, Entity, Orientation, Physics, ProjectConfig, Scene,
    Transform, VirtualResolution,
};
use rge_physics::{DebugShapeKind, PhysicsEvent, PhysicsWorld};
use std::collections::BTreeMap;

fn test_project() -> ProjectConfig {
    let mut layers = BTreeMap::new();
    layers.insert("0".to_string(), "world".to_string());
    layers.insert("1".to_string(), "player".to_string());
    layers.insert("2".to_string(), "coin".to_string());
    layers.insert("3".to_string(), "ghost".to_string());

    ProjectConfig {
        schema_version: 1,
        name: "Physics Test".to_string(),
        starting_scene: "scenes/test.json".to_string(),
        orientation: Orientation::Landscape,
        virtual_resolution: VirtualResolution {
            width: 1280,
            height: 720,
        },
        coordinate_system: "y_up_right_handed".to_string(),
        pixels_per_meter: 64.0,
        default_gravity: [0.0, -9.81],
        fixed_timestep_hz: 60,
        collision_layers: layers,
        input_actions: BTreeMap::new(),
    }
}

fn empty_scene(entities: Vec<Entity>) -> Scene {
    Scene {
        schema_version: 1,
        scene_id: "test".to_string(),
        name: "Test Scene".to_string(),
        gravity_override: None,
        background_color: [0.0, 0.0, 0.0, 1.0],
        camera: Camera {
            position: [0.0, 0.0],
            zoom: 1.0,
            follow_entity_id: None,
            follow_smoothing: None,
            bounds: None,
        },
        render_layers: vec!["world".to_string()],
        entities,
    }
}

fn make_box_entity(
    id: &str,
    pos: [f32; 2],
    half_extents: [f32; 2],
    body_type: BodyType,
    is_sensor: bool,
    layer_bit: u16,
    mask_bits: u16,
) -> Entity {
    Entity {
        id: id.to_string(),
        name: id.to_string(),
        parent_id: None,
        active: true,
        tags: vec![],
        transform: Transform {
            position: pos,
            rotation_deg: 0.0,
            scale: [1.0, 1.0],
        },
        sprite: None,
        physics: Some(Physics {
            body_type,
            fixed_rotation: true,
            gravity_scale: Some(1.0),
            linear_damping: Some(0.0),
            collider: Collider {
                shape: ColliderShape::Box { half_extents },
                offset: Some([0.0, 0.0]),
                is_sensor,
                friction: Some(0.4),
                restitution: Some(0.0),
                density: Some(1.0),
                layer_bit,
                mask_bits,
            },
        }),
        audio_sources: vec![],
        scripts: vec![],
    }
}

#[test]
fn gravity_free_fall_matches_kinematics() {
    let project = test_project();
    let player = make_box_entity(
        "player",
        [0.0, 640.0],
        [16.0, 16.0],
        BodyType::Dynamic,
        false,
        0b0010,
        0b0001,
    );
    let scene = empty_scene(vec![player]);
    let mut phys = PhysicsWorld::from_scene(&project, &scene);

    // Simulate 1.0 second (60 ticks at 60Hz)
    let dt = 1.0 / 60.0;
    for _ in 0..60 {
        phys.step(dt);
    }

    let pos = phys.body_position_px("player").unwrap();
    // Analytical displacement: 0.5 * (-9.81 m/s^2) * (1.0 s)^2 * 64 px/m = -313.92 px
    // Semi-implicit Euler shifts by ~0.5*g*dt, so allow ~10 px tolerance.
    let expected_y = 640.0 - 0.5 * 9.81 * 64.0;
    assert!(
        (pos[1] - expected_y).abs() < 12.0,
        "expected y near {expected_y}, got {}",
        pos[1]
    );
    assert!((pos[0]).abs() < 1e-4);
}

#[test]
fn dynamic_body_lands_on_static_floor_and_reports_grounded() {
    let project = test_project();
    let floor = make_box_entity(
        "floor",
        [0.0, 0.0],
        [200.0, 16.0],
        BodyType::Static,
        false,
        0b0001,
        0b0111,
    );
    let player = make_box_entity(
        "player",
        [0.0, 100.0],
        [16.0, 24.0],
        BodyType::Dynamic,
        false,
        0b0010,
        0b0111,
    );
    let mut scene = empty_scene(vec![floor, player]);
    let mut phys = PhysicsWorld::from_scene(&project, &scene);

    assert!(!phys.is_grounded("player", 4.0, 0b0001));

    let mut saw_floor_hit = false;
    let dt = 1.0 / 60.0;
    for _ in 0..90 {
        let events = phys.step(dt);
        for ev in events {
            if ev
                == (PhysicsEvent::CollisionStarted {
                    entity_a: "floor".to_string(),
                    entity_b: "player".to_string(),
                    is_sensor: false,
                })
            {
                saw_floor_hit = true;
            }
        }
    }

    assert!(saw_floor_hit, "expected CollisionStarted(floor, player)");
    assert!(
        phys.is_grounded("player", 6.0, 0b0001),
        "player should be grounded after landing on floor"
    );

    phys.sync_to_scene(&mut scene);
    let player_y = scene.entities[1].transform.position[1];
    // Floor top is at y=16, player half-height is 24 -> resting center near y=40.
    assert!(
        (player_y - 40.0).abs() < 2.5,
        "expected player resting near y=40, got {player_y}"
    );
}

#[test]
fn sensor_triggers_started_and_ended_without_blocking() {
    let mut project = test_project();
    project.default_gravity = [0.0, 0.0];

    let coin = make_box_entity(
        "coin",
        [80.0, 0.0],
        [16.0, 16.0],
        BodyType::Static,
        true,
        0b0100,
        0b0010,
    );
    let player = make_box_entity(
        "player",
        [0.0, 0.0],
        [16.0, 16.0],
        BodyType::Dynamic,
        false,
        0b0010,
        0b0111,
    );
    let scene = empty_scene(vec![coin, player]);
    let mut phys = PhysicsWorld::from_scene(&project, &scene);
    phys.set_linear_velocity("player", [240.0, 0.0]);

    let mut started = false;
    let mut ended = false;
    for _ in 0..60 {
        for ev in phys.step(1.0 / 60.0) {
            match ev {
                PhysicsEvent::CollisionStarted {
                    entity_a,
                    entity_b,
                    is_sensor,
                } if entity_a == "coin" && entity_b == "player" && is_sensor => {
                    started = true;
                }
                PhysicsEvent::CollisionEnded {
                    entity_a,
                    entity_b,
                    is_sensor,
                } if entity_a == "coin" && entity_b == "player" && is_sensor => {
                    ended = true;
                }
                _ => {}
            }
        }
    }

    assert!(started, "expected sensor CollisionStarted");
    assert!(
        ended,
        "expected sensor CollisionEnded after passing through"
    );
    let final_x = phys.body_position_px("player").unwrap()[0];
    assert!(
        final_x > 200.0,
        "sensor must not block movement; final x = {final_x}"
    );
}

#[test]
fn collision_layer_mask_filters_out_incompatible_layers() {
    let project = test_project();
    // Floor is layer 0 (0b0001), ghost only collides with layer 3 (0b1000).
    let floor = make_box_entity(
        "floor",
        [0.0, 0.0],
        [200.0, 16.0],
        BodyType::Static,
        false,
        0b0001,
        0b0001,
    );
    let ghost = make_box_entity(
        "ghost",
        [0.0, 60.0],
        [16.0, 16.0],
        BodyType::Dynamic,
        false,
        0b1000,
        0b1000,
    );
    let scene = empty_scene(vec![floor, ghost]);
    let mut phys = PhysicsWorld::from_scene(&project, &scene);

    let mut total_events = 0usize;
    for _ in 0..60 {
        total_events += phys.step(1.0 / 60.0).len();
    }

    assert_eq!(total_events, 0, "mismatched layers must not collide");
    let ghost_y = phys.body_position_px("ghost").unwrap()[1];
    assert!(
        ghost_y < -50.0,
        "ghost should fall straight through floor, got y={ghost_y}"
    );
}

#[test]
fn raycast_and_debug_colliders_work_across_all_shapes() {
    let project = test_project();
    let floor = make_box_entity(
        "floor",
        [0.0, 0.0],
        [200.0, 16.0],
        BodyType::Static,
        false,
        0b0001,
        0b0111,
    );
    let mut ball = make_box_entity(
        "ball",
        [100.0, 100.0],
        [10.0, 10.0],
        BodyType::Dynamic,
        false,
        0b0010,
        0b0111,
    );
    ball.physics.as_mut().unwrap().collider.shape = ColliderShape::Circle { radius: 20.0 };

    let mut capsule = make_box_entity(
        "capsule",
        [-100.0, 100.0],
        [10.0, 10.0],
        BodyType::Kinematic,
        false,
        0b0010,
        0b0111,
    );
    capsule.physics.as_mut().unwrap().collider.shape = ColliderShape::Capsule {
        half_height: 24.0,
        radius: 12.0,
    };

    let scene = empty_scene(vec![floor, ball, capsule]);
    let phys = PhysicsWorld::from_scene(&project, &scene);

    let hit = phys
        .raycast([0.0, 100.0], [0.0, -1.0], 200.0, 0b0001, None)
        .expect("raycast should hit floor");
    assert_eq!(hit.entity_id, "floor");
    assert!((hit.point_px[1] - 16.0).abs() < 0.5);
    assert!((hit.normal[1] - 1.0).abs() < 0.01);

    let shapes = phys.debug_colliders();
    assert_eq!(shapes.len(), 3);
    assert!(shapes
        .iter()
        .any(|s| matches!(s.shape, DebugShapeKind::Box { .. })));
    assert!(shapes
        .iter()
        .any(|s| matches!(s.shape, DebugShapeKind::Circle { .. })));
    assert!(shapes
        .iter()
        .any(|s| matches!(s.shape, DebugShapeKind::Capsule { .. })));
}

#[test]
fn enhanced_determinism_produces_identical_state_hashes() {
    let project = test_project();
    let floor = make_box_entity(
        "floor",
        [0.0, 0.0],
        [400.0, 16.0],
        BodyType::Static,
        false,
        0b0001,
        0b0111,
    );
    let box_a = make_box_entity(
        "box_a",
        [-20.0, 140.0],
        [18.0, 18.0],
        BodyType::Dynamic,
        false,
        0b0010,
        0b0111,
    );
    let box_b = make_box_entity(
        "box_b",
        [10.0, 220.0],
        [18.0, 18.0],
        BodyType::Dynamic,
        false,
        0b0010,
        0b0111,
    );
    let scene = empty_scene(vec![floor, box_a, box_b]);

    let mut world_1 = PhysicsWorld::from_scene(&project, &scene);
    let mut world_2 = PhysicsWorld::from_scene(&project, &scene);

    world_1.apply_impulse("box_a", [120.0, 40.0]);
    world_2.apply_impulse("box_a", [120.0, 40.0]);

    for _ in 0..180 {
        let ev1 = world_1.step(1.0 / 60.0);
        let ev2 = world_2.step(1.0 / 60.0);
        assert_eq!(ev1, ev2);
    }

    assert_eq!(
        world_1.state_hash(),
        world_2.state_hash(),
        "physics state hash must be bit-for-bit identical across runs"
    );
}
