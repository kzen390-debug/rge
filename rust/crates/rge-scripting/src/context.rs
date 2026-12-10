use rge_physics::DebugShapeKind;
use rhai::{Array, Dynamic, Engine, Map};
use serde::Serialize;
use std::collections::{BTreeMap, BTreeSet};
use std::sync::{Arc, Mutex};

/// Per-tick input snapshot exposed to Rhai scripts.
#[derive(Debug, Clone, Default)]
pub struct InputSnapshot {
    pub pressed: BTreeSet<String>,
    pub just_pressed: BTreeSet<String>,
    pub just_released: BTreeSet<String>,
    pub pointer_world_pos: [f32; 2],
}

/// Read-only snapshot of an entity's state during a script hook invocation.
#[derive(Debug, Clone)]
pub struct EntitySnapshot {
    pub id: String,
    pub name: String,
    pub active: bool,
    pub tags: Vec<String>,
    pub position: [f32; 2],
    pub rotation_deg: f32,
    pub velocity: [f32; 2],
    pub grounded: bool,
}

/// Snapshot of a collider used for deterministic raycasting inside scripts.
#[derive(Debug, Clone)]
pub struct ColliderSnapshot {
    pub entity_id: String,
    pub position_px: [f32; 2],
    pub layer_bit: u16,
    pub is_sensor: bool,
    pub shape: DebugShapeKind,
}

/// Mutating command emitted by a Rhai script to be flushed into `WorldState`.
#[derive(Debug, Clone, PartialEq, Serialize)]
pub enum ScriptCommand {
    SetPosition {
        entity_id: String,
        position: [f32; 2],
    },
    SetRotation {
        entity_id: String,
        rotation_deg: f32,
    },
    SetVelocity {
        entity_id: String,
        velocity: [f32; 2],
    },
    ApplyImpulse {
        entity_id: String,
        impulse: [f32; 2],
    },
    SetFlipX {
        entity_id: String,
        flip_x: bool,
    },
    PlayAnim {
        entity_id: String,
        clip: String,
    },
    PlaySound {
        entity_id: String,
        audio_id: String,
    },
    StopSound {
        entity_id: String,
        audio_id: String,
    },
    SpawnPrefab {
        prefab_id: String,
        position: [f32; 2],
    },
    DestroyEntity {
        entity_id: String,
    },
    LoadScene {
        scene_path: String,
    },
    Log {
        message: String,
    },
}

/// Shared mutable frame state backing `ScriptContext` during hook execution.
#[derive(Debug, Default)]
pub struct ScriptFrameState {
    pub entities: BTreeMap<String, EntitySnapshot>,
    pub colliders: Vec<ColliderSnapshot>,
    pub input: InputSnapshot,
    pub commands: Vec<ScriptCommand>,
    pub logs: Vec<String>,
}

/// Thread-safe handle passed as `ctx` to every Rhai lifecycle hook.
#[derive(Clone, Debug)]
pub struct ScriptContext {
    inner: Arc<Mutex<ScriptFrameState>>,
}

impl ScriptContext {
    pub fn new(state: ScriptFrameState) -> Self {
        Self {
            inner: Arc::new(Mutex::new(state)),
        }
    }

    pub fn into_state(self) -> ScriptFrameState {
        match Arc::try_unwrap(self.inner) {
            Ok(mutex) => mutex.into_inner().unwrap_or_default(),
            Err(arc) => {
                let mut guard = arc.lock().unwrap_or_else(|e| e.into_inner());
                std::mem::take(&mut *guard)
            }
        }
    }

    fn with_state<F, R>(&self, default: R, f: F) -> R
    where
        F: FnOnce(&mut ScriptFrameState) -> R,
    {
        match self.inner.lock() {
            Ok(mut guard) => f(&mut guard),
            Err(_) => default,
        }
    }

    /// Registers the complete `ctx` Engine API on a Rhai `Engine`.
    pub fn register_api(engine: &mut Engine) {
        engine.register_type_with_name::<ScriptContext>("ScriptContext");

        // --- Entities ---
        engine.register_fn(
            "find_by_tag",
            |ctx: &mut ScriptContext, tag: &str| -> Array {
                ctx.with_state(Array::new(), |s| {
                    s.entities
                        .values()
                        .filter(|e| e.active && e.tags.iter().any(|t| t == tag))
                        .map(|e| Dynamic::from(e.id.clone()))
                        .collect()
                })
            },
        );

        engine.register_fn("exists", |ctx: &mut ScriptContext, id: &str| -> bool {
            ctx.with_state(false, |s| s.entities.get(id).is_some_and(|e| e.active))
        });

        engine.register_fn("get_tags", |ctx: &mut ScriptContext, id: &str| -> Array {
            ctx.with_state(Array::new(), |s| {
                s.entities
                    .get(id)
                    .map(|e| e.tags.iter().cloned().map(Dynamic::from).collect())
                    .unwrap_or_default()
            })
        });

        engine.register_fn(
            "spawn_prefab",
            |ctx: &mut ScriptContext, prefab_id: &str, x: Dynamic, y: Dynamic| {
                let pos = [dyn_to_f32(x), dyn_to_f32(y)];
                ctx.with_state((), |s| {
                    s.commands.push(ScriptCommand::SpawnPrefab {
                        prefab_id: prefab_id.to_string(),
                        position: pos,
                    });
                });
            },
        );

        engine.register_fn("destroy", |ctx: &mut ScriptContext, id: &str| {
            ctx.with_state((), |s| {
                if let Some(e) = s.entities.get_mut(id) {
                    e.active = false;
                }
                s.commands.push(ScriptCommand::DestroyEntity {
                    entity_id: id.to_string(),
                });
            });
        });

        // --- Transform ---
        engine.register_fn("get_position", |ctx: &mut ScriptContext, id: &str| -> Map {
            ctx.with_state(Map::new(), |s| {
                let mut m = Map::new();
                if let Some(e) = s.entities.get(id) {
                    m.insert("x".into(), Dynamic::from(e.position[0] as f64));
                    m.insert("y".into(), Dynamic::from(e.position[1] as f64));
                }
                m
            })
        });

        engine.register_fn(
            "set_position",
            |ctx: &mut ScriptContext, id: &str, x: Dynamic, y: Dynamic| {
                let pos = [dyn_to_f32(x), dyn_to_f32(y)];
                ctx.with_state((), |s| {
                    if let Some(e) = s.entities.get_mut(id) {
                        e.position = pos;
                    }
                    s.commands.push(ScriptCommand::SetPosition {
                        entity_id: id.to_string(),
                        position: pos,
                    });
                });
            },
        );

        engine.register_fn("get_rotation", |ctx: &mut ScriptContext, id: &str| -> f64 {
            ctx.with_state(0.0, |s| {
                s.entities
                    .get(id)
                    .map(|e| e.rotation_deg as f64)
                    .unwrap_or(0.0)
            })
        });

        engine.register_fn(
            "set_rotation",
            |ctx: &mut ScriptContext, id: &str, deg: Dynamic| {
                let d = dyn_to_f32(deg);
                ctx.with_state((), |s| {
                    if let Some(e) = s.entities.get_mut(id) {
                        e.rotation_deg = d;
                    }
                    s.commands.push(ScriptCommand::SetRotation {
                        entity_id: id.to_string(),
                        rotation_deg: d,
                    });
                });
            },
        );

        // --- Physics ---
        engine.register_fn("get_velocity", |ctx: &mut ScriptContext, id: &str| -> Map {
            ctx.with_state(Map::new(), |s| {
                let mut m = Map::new();
                if let Some(e) = s.entities.get(id) {
                    m.insert("x".into(), Dynamic::from(e.velocity[0] as f64));
                    m.insert("y".into(), Dynamic::from(e.velocity[1] as f64));
                }
                m
            })
        });

        engine.register_fn(
            "set_velocity",
            |ctx: &mut ScriptContext, id: &str, vx: Dynamic, vy: Dynamic| {
                let vel = [dyn_to_f32(vx), dyn_to_f32(vy)];
                ctx.with_state((), |s| {
                    if let Some(e) = s.entities.get_mut(id) {
                        e.velocity = vel;
                    }
                    s.commands.push(ScriptCommand::SetVelocity {
                        entity_id: id.to_string(),
                        velocity: vel,
                    });
                });
            },
        );

        engine.register_fn(
            "apply_impulse",
            |ctx: &mut ScriptContext, id: &str, ix: Dynamic, iy: Dynamic| {
                let imp = [dyn_to_f32(ix), dyn_to_f32(iy)];
                ctx.with_state((), |s| {
                    s.commands.push(ScriptCommand::ApplyImpulse {
                        entity_id: id.to_string(),
                        impulse: imp,
                    });
                });
            },
        );

        engine.register_fn("is_grounded", |ctx: &mut ScriptContext, id: &str| -> bool {
            ctx.with_state(false, |s| s.entities.get(id).is_some_and(|e| e.grounded))
        });

        engine.register_fn(
            "raycast",
            |ctx: &mut ScriptContext,
             ox: Dynamic,
             oy: Dynamic,
             dx: Dynamic,
             dy: Dynamic,
             dist: Dynamic,
             mask: Dynamic|
             -> Dynamic {
                let origin = [dyn_to_f32(ox), dyn_to_f32(oy)];
                let dir = [dyn_to_f32(dx), dyn_to_f32(dy)];
                let max_dist = dyn_to_f32(dist).max(0.0);
                let mask_bits = dyn_to_u16(mask);

                ctx.with_state(Dynamic::UNIT, |s| {
                    let Some(hit) =
                        raycast_colliders(&s.colliders, origin, dir, max_dist, mask_bits)
                    else {
                        return Dynamic::UNIT;
                    };
                    let mut m = Map::new();
                    m.insert("entity_id".into(), Dynamic::from(hit.entity_id));
                    m.insert("x".into(), Dynamic::from(hit.point[0] as f64));
                    m.insert("y".into(), Dynamic::from(hit.point[1] as f64));
                    m.insert("distance".into(), Dynamic::from(hit.distance as f64));
                    Dynamic::from(m)
                })
            },
        );

        // --- Input ---
        engine.register_fn(
            "is_pressed",
            |ctx: &mut ScriptContext, action: &str| -> bool {
                ctx.with_state(false, |s| s.input.pressed.contains(action))
            },
        );

        engine.register_fn(
            "just_pressed",
            |ctx: &mut ScriptContext, action: &str| -> bool {
                ctx.with_state(false, |s| s.input.just_pressed.contains(action))
            },
        );

        engine.register_fn(
            "just_released",
            |ctx: &mut ScriptContext, action: &str| -> bool {
                ctx.with_state(false, |s| s.input.just_released.contains(action))
            },
        );

        engine.register_fn("pointer_world_pos", |ctx: &mut ScriptContext| -> Map {
            ctx.with_state(Map::new(), |s| {
                let mut m = Map::new();
                m.insert(
                    "x".into(),
                    Dynamic::from(s.input.pointer_world_pos[0] as f64),
                );
                m.insert(
                    "y".into(),
                    Dynamic::from(s.input.pointer_world_pos[1] as f64),
                );
                m
            })
        });

        // --- Animation & Audio ---
        engine.register_fn(
            "play_anim",
            |ctx: &mut ScriptContext, id: &str, clip: &str| {
                ctx.with_state((), |s| {
                    s.commands.push(ScriptCommand::PlayAnim {
                        entity_id: id.to_string(),
                        clip: clip.to_string(),
                    });
                });
            },
        );

        engine.register_fn(
            "set_flip_x",
            |ctx: &mut ScriptContext, id: &str, flip: bool| {
                ctx.with_state((), |s| {
                    s.commands.push(ScriptCommand::SetFlipX {
                        entity_id: id.to_string(),
                        flip_x: flip,
                    });
                });
            },
        );

        engine.register_fn(
            "play_sound",
            |ctx: &mut ScriptContext, id: &str, audio_id: &str| {
                ctx.with_state((), |s| {
                    s.commands.push(ScriptCommand::PlaySound {
                        entity_id: id.to_string(),
                        audio_id: audio_id.to_string(),
                    });
                });
            },
        );

        engine.register_fn(
            "stop_sound",
            |ctx: &mut ScriptContext, id: &str, audio_id: &str| {
                ctx.with_state((), |s| {
                    s.commands.push(ScriptCommand::StopSound {
                        entity_id: id.to_string(),
                        audio_id: audio_id.to_string(),
                    });
                });
            },
        );

        // --- Scenes & Logs ---
        engine.register_fn("load_scene", |ctx: &mut ScriptContext, scene_path: &str| {
            ctx.with_state((), |s| {
                s.commands.push(ScriptCommand::LoadScene {
                    scene_path: scene_path.to_string(),
                });
            });
        });

        engine.register_fn("log", |ctx: &mut ScriptContext, message: &str| {
            ctx.with_state((), |s| {
                s.logs.push(message.to_string());
                s.commands.push(ScriptCommand::Log {
                    message: message.to_string(),
                });
            });
        });
    }
}

fn dyn_to_f32(v: Dynamic) -> f32 {
    if let Ok(f) = v.as_float() {
        f as f32
    } else if let Ok(i) = v.as_int() {
        i as f32
    } else {
        0.0
    }
}

fn dyn_to_u16(v: Dynamic) -> u16 {
    if let Ok(i) = v.as_int() {
        i.clamp(0, u16::MAX as i64) as u16
    } else if let Ok(f) = v.as_float() {
        f.clamp(0.0, u16::MAX as f64) as u16
    } else {
        u16::MAX
    }
}

struct SnapRayHit {
    entity_id: String,
    point: [f32; 2],
    distance: f32,
}

fn raycast_colliders(
    colliders: &[ColliderSnapshot],
    origin: [f32; 2],
    dir: [f32; 2],
    max_dist: f32,
    mask_bits: u16,
) -> Option<SnapRayHit> {
    let len = (dir[0] * dir[0] + dir[1] * dir[1]).sqrt();
    if !len.is_finite() || len <= f32::EPSILON {
        return None;
    }
    let dx = dir[0] / len;
    let dy = dir[1] / len;

    let mut best: Option<SnapRayHit> = None;

    for col in colliders {
        if col.is_sensor || (col.layer_bit & mask_bits) == 0 {
            continue;
        }
        let (hw, hh) = match col.shape {
            DebugShapeKind::Box { half_extents_px } => (half_extents_px[0], half_extents_px[1]),
            DebugShapeKind::Circle { radius_px } => (radius_px, radius_px),
            DebugShapeKind::Capsule {
                half_height_px,
                radius_px,
            } => (radius_px, half_height_px + radius_px),
        };
        let min_x = col.position_px[0] - hw;
        let max_x = col.position_px[0] + hw;
        let min_y = col.position_px[1] - hh;
        let max_y = col.position_px[1] + hh;

        if let Some(t) = ray_aabb(origin, [dx, dy], [min_x, min_y], [max_x, max_y], max_dist) {
            if best.as_ref().is_none_or(|b| t < b.distance) {
                best = Some(SnapRayHit {
                    entity_id: col.entity_id.clone(),
                    point: [origin[0] + dx * t, origin[1] + dy * t],
                    distance: t,
                });
            }
        }
    }

    best
}

fn ray_aabb(
    origin: [f32; 2],
    dir: [f32; 2],
    min: [f32; 2],
    max: [f32; 2],
    max_t: f32,
) -> Option<f32> {
    let mut tmin = 0.0f32;
    let mut tmax = max_t;

    for axis in 0..2 {
        if dir[axis].abs() <= f32::EPSILON {
            if origin[axis] < min[axis] || origin[axis] > max[axis] {
                return None;
            }
        } else {
            let inv = 1.0 / dir[axis];
            let mut t1 = (min[axis] - origin[axis]) * inv;
            let mut t2 = (max[axis] - origin[axis]) * inv;
            if t1 > t2 {
                std::mem::swap(&mut t1, &mut t2);
            }
            tmin = tmin.max(t1);
            tmax = tmax.min(t2);
            if tmin > tmax {
                return None;
            }
        }
    }

    if tmin >= 0.0 && tmin <= max_t {
        Some(tmin)
    } else {
        None
    }
}
