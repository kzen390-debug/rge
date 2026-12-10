use rge_core::WorldState;
use rge_format::model::{
    BodyType, Camera, Collider, ColliderShape, Entity, Manifest, Orientation, Physics,
    ProjectConfig, Scene, ScriptAttachment, Sprite, Transform, VirtualResolution,
};
use rge_format::{ArchiveLimits, RgeArchive, RgeProject};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;
use std::io::Cursor;
use std::time::Instant;

use crate::TestKitError;

/// Configuration for the headless performance stress benchmark (`docs/PERFORMANCE_TARGETS.md`).
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BenchConfig {
    /// Total sprite entities in the synthetic stress scene (target baseline: 200).
    pub sprite_count: usize,
    /// Total physics bodies in the synthetic stress scene (target baseline: 100).
    pub body_count: usize,
    /// Number of fixed-timestep ticks to simulate (default: 300 = 5 seconds at 60 Hz).
    pub ticks: u32,
    /// Fixed simulation frequency in Hz (default: 60).
    pub fixed_dt_hz: u32,
}

impl Default for BenchConfig {
    fn default() -> Self {
        Self {
            sprite_count: 200,
            body_count: 100,
            ticks: 300,
            fixed_dt_hz: 60,
        }
    }
}

/// Structured percentile benchmark report aligned with `docs/PERFORMANCE_TARGETS.md`.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BenchReport {
    pub project_name: String,
    pub sprite_count: usize,
    pub body_count: usize,
    pub ticks: u32,
    pub fixed_dt_hz: u32,
    pub project_load_ms: f64,
    pub tick_mean_ms: f64,
    pub tick_p50_ms: f64,
    pub tick_p95_ms: f64,
    pub tick_p99_ms: f64,
    pub tick_max_ms: f64,
    pub target_p95_ms: f64,
    pub target_p99_ms: f64,
    pub target_load_ms: f64,
    pub meets_p95_target: bool,
    pub meets_p99_target: bool,
    pub meets_load_target: bool,
    pub overall_passed: bool,
    pub state_hash: String,
}

/// Minimal valid 1x1 RGBA PNG used by synthetic stress-scene sprites.
const SYNTHETIC_PNG_1X1: &[u8] = &[
    0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
    0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4,
    0x89, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x44, 0x41, 0x54, 0x78, 0x9C, 0x63, 0xF8, 0xCF, 0xC0, 0xF0,
    0x1F, 0x00, 0x05, 0x00, 0x01, 0xFF, 0x89, 0x99, 0x3D, 0x1D, 0x00, 0x00, 0x00, 0x00, 0x49, 0x45,
    0x4E, 0x44, 0xAE, 0x42, 0x60, 0x82,
];

/// Builds a synthetic stress-test `RgeProject` matching the baseline target
/// (200 sprites, 100 physics bodies, Rhai actor scripts, and a static arena floor).
pub fn build_stress_project(config: &BenchConfig) -> RgeProject {
    let mut entities = Vec::with_capacity(config.sprite_count.max(config.body_count) + 1);

    // Static arena floor so dynamic bodies collide and settle realistically.
    entities.push(Entity {
        id: "ent_floor".to_string(),
        name: "Arena Floor".to_string(),
        parent_id: None,
        active: true,
        tags: vec!["world".to_string()],
        transform: Transform {
            position: [640.0, 24.0],
            rotation_deg: 0.0,
            scale: [1.0, 1.0],
        },
        sprite: Some(Sprite {
            asset_path: "assets/sprites/block.png".to_string(),
            size: [1280.0, 48.0],
            tint: Some([0.25, 0.3, 0.4, 1.0]),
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
                    half_extents: [640.0, 24.0],
                },
                offset: Some([0.0, 0.0]),
                is_sensor: false,
                friction: Some(0.5),
                restitution: Some(0.2),
                density: Some(1.0),
                layer_bit: 1,
                mask_bits: 0xFFFF,
            },
        }),
        audio_sources: Vec::new(),
        scripts: Vec::new(),
    });

    let total_entities = config.sprite_count.max(config.body_count);
    let dynamic_bodies = config.body_count.saturating_sub(1);

    for i in 0..total_entities {
        let col = (i % 20) as f32;
        let row = (i / 20) as f32;
        let x = 80.0 + col * 56.0;
        let y = 120.0 + row * 56.0;

        let sprite = if i < config.sprite_count {
            Some(Sprite {
                asset_path: "assets/sprites/block.png".to_string(),
                size: [32.0, 32.0],
                tint: Some([0.3 + (col * 0.03), 0.6, 0.9, 1.0]),
                layer: "actors".to_string(),
                z_index: i as i32,
                flip_x: false,
                flip_y: false,
                animation: None,
            })
        } else {
            None
        };

        let physics = if i < dynamic_bodies {
            Some(Physics {
                body_type: BodyType::Dynamic,
                fixed_rotation: false,
                gravity_scale: Some(1.0),
                linear_damping: Some(0.05),
                collider: Collider {
                    shape: ColliderShape::Box {
                        half_extents: [14.0, 14.0],
                    },
                    offset: Some([0.0, 0.0]),
                    is_sensor: false,
                    friction: Some(0.4),
                    restitution: Some(0.15),
                    density: Some(1.0),
                    layer_bit: 2,
                    mask_bits: 3,
                },
            })
        } else {
            None
        };

        // Attach a lightweight Rhai script to the first 16 entities to exercise the script VM.
        let scripts = if i < 16 && physics.is_some() {
            let mut props = BTreeMap::new();
            props.insert("drift".to_string(), serde_json::json!(20.0));
            vec![ScriptAttachment {
                path: "scripts/bench_actor.rhai".to_string(),
                enabled: true,
                properties: props,
            }]
        } else {
            Vec::new()
        };

        entities.push(Entity {
            id: format!("ent_{i:03}"),
            name: format!("BenchEntity_{i:03}"),
            parent_id: None,
            active: true,
            tags: vec!["bench".to_string()],
            transform: Transform {
                position: [x, y],
                rotation_deg: 0.0,
                scale: [1.0, 1.0],
            },
            sprite,
            physics,
            audio_sources: Vec::new(),
            scripts,
        });
    }

    let scene = Scene {
        schema_version: 1,
        scene_id: "bench_arena".to_string(),
        name: "Performance Stress Arena".to_string(),
        gravity_override: None,
        background_color: [0.06, 0.08, 0.12, 1.0],
        camera: Camera {
            position: [640.0, 360.0],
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
        entities,
    };

    let mut scenes = BTreeMap::new();
    scenes.insert("scenes/bench_arena.json".to_string(), scene);

    let mut scripts = BTreeMap::new();
    scripts.insert(
        "scripts/bench_actor.rhai".to_string(),
        r#"
fn on_fixed_update(ctx, self_id, props, dt) {
    let v = ctx.get_velocity(self_id);
    if v.x < props.drift {
        ctx.apply_impulse(self_id, 0.25, 0.0);
    }
}
"#
        .to_string(),
    );

    let mut assets = BTreeMap::new();
    assets.insert(
        "assets/sprites/block.png".to_string(),
        SYNTHETIC_PNG_1X1.to_vec(),
    );

    RgeProject {
        manifest: Manifest {
            magic: "RGE_ARCHIVE_V1".to_string(),
            format_version: 1,
            min_engine_version: "1.0.0".to_string(),
            project_id: "00000000-0000-4000-8000-000000000b12".to_string(),
            created_utc: "2026-12-10T12:00:00Z".to_string(),
            modified_utc: "2026-12-10T12:00:00Z".to_string(),
            entry_project_file: "project.json".to_string(),
            sha256_entries: BTreeMap::new(),
        },
        project: ProjectConfig {
            schema_version: 1,
            name: format!(
                "StressBench ({}s/{}b)",
                config.sprite_count, config.body_count
            ),
            starting_scene: "scenes/bench_arena.json".to_string(),
            orientation: Orientation::Landscape,
            virtual_resolution: VirtualResolution {
                width: 1280,
                height: 720,
            },
            coordinate_system: "y_up_right_handed".to_string(),
            pixels_per_meter: 64.0,
            default_gravity: [0.0, -9.81],
            fixed_timestep_hz: config.fixed_dt_hz,
            collision_layers: BTreeMap::new(),
            input_actions: BTreeMap::new(),
        },
        scenes,
        scripts,
        assets,
        tests: BTreeMap::new(),
        metadata: BTreeMap::new(),
    }
}

/// Runs the synthetic stress benchmark (archive load + fixed-step simulation loop).
pub fn run_stress_benchmark(config: &BenchConfig) -> Result<BenchReport, TestKitError> {
    let mut synthetic = build_stress_project(config);
    let archive_bytes = RgeArchive::write_to_bytes(&mut synthetic)?;

    let load_start = Instant::now();
    let loaded = RgeArchive::read_and_validate(
        Cursor::new(&archive_bytes),
        archive_bytes.len() as u64,
        &ArchiveLimits::default(),
    )?;
    let project_load_ms = load_start.elapsed().as_secs_f64() * 1000.0;

    run_project_benchmark_internal(loaded, config.ticks, project_load_ms)
}

/// Benchmarks an already-loaded `.rge` project for `ticks` fixed steps.
pub fn run_project_benchmark(
    project: RgeProject,
    ticks: u32,
    project_load_ms: f64,
) -> Result<BenchReport, TestKitError> {
    run_project_benchmark_internal(project, ticks, project_load_ms)
}

fn run_project_benchmark_internal(
    project: RgeProject,
    ticks: u32,
    project_load_ms: f64,
) -> Result<BenchReport, TestKitError> {
    let project_name = project.project.name.clone();
    let fixed_dt_hz = project.project.fixed_timestep_hz.max(1);
    let dt = 1.0_f32 / (fixed_dt_hz as f32);

    let mut world = WorldState::from_project(project)?;
    let sprite_count = world
        .active_scene()
        .map(|s| s.entities.iter().filter(|e| e.sprite.is_some()).count())
        .unwrap_or(0);
    let body_count = world.physics.body_count();

    let mut tick_samples_ms = Vec::with_capacity(ticks as usize);
    for _ in 0..ticks {
        let t0 = Instant::now();
        world.step(dt);
        tick_samples_ms.push(t0.elapsed().as_secs_f64() * 1000.0);
    }

    let state_hash = hash_world(&world);
    tick_samples_ms.sort_by(|a, b| a.total_cmp(b));

    let tick_mean_ms = if tick_samples_ms.is_empty() {
        0.0
    } else {
        tick_samples_ms.iter().sum::<f64>() / (tick_samples_ms.len() as f64)
    };
    let tick_p50_ms = percentile(&tick_samples_ms, 0.50);
    let tick_p95_ms = percentile(&tick_samples_ms, 0.95);
    let tick_p99_ms = percentile(&tick_samples_ms, 0.99);
    let tick_max_ms = tick_samples_ms.last().copied().unwrap_or(0.0);

    let target_p95_ms = 16.6;
    let target_p99_ms = 20.0;
    let target_load_ms = 500.0;

    let meets_p95_target = tick_p95_ms <= target_p95_ms;
    let meets_p99_target = tick_p99_ms <= target_p99_ms;
    let meets_load_target = project_load_ms <= target_load_ms;
    let overall_passed = meets_p95_target && meets_p99_target && meets_load_target;

    Ok(BenchReport {
        project_name,
        sprite_count,
        body_count,
        ticks,
        fixed_dt_hz,
        project_load_ms,
        tick_mean_ms,
        tick_p50_ms,
        tick_p95_ms,
        tick_p99_ms,
        tick_max_ms,
        target_p95_ms,
        target_p99_ms,
        target_load_ms,
        meets_p95_target,
        meets_p99_target,
        meets_load_target,
        overall_passed,
        state_hash,
    })
}

fn percentile(sorted: &[f64], p: f64) -> f64 {
    if sorted.is_empty() {
        return 0.0;
    }
    let idx = ((sorted.len() as f64 - 1.0) * p).round() as usize;
    sorted[idx.min(sorted.len() - 1)]
}

fn hash_world(world: &WorldState) -> String {
    let mut hasher = Sha256::new();
    hasher.update(world.active_scene_path.as_bytes());
    let transforms = world.resolve_world_transforms();
    let mut keys: Vec<&String> = transforms.keys().collect();
    keys.sort();
    for id in keys {
        if let Some(t) = transforms.get(id) {
            hasher.update(id.as_bytes());
            hasher.update(((t.position[0] * 100.0).round() as i64).to_le_bytes());
            hasher.update(((t.position[1] * 100.0).round() as i64).to_le_bytes());
        }
    }
    format!("{:x}", hasher.finalize())
}
