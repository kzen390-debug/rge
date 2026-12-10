//! `rge-physics`: Deterministic 2D physics powered by `rapier2d` (`enhanced-determinism`).

use rapier2d::crossbeam;
use rapier2d::prelude::*;
use rge_format::model::{BodyType, ColliderShape, ProjectConfig, Scene};
use serde::Serialize;
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, HashMap};

/// Deterministic collision/sensor event emitted during a physics step.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub enum PhysicsEvent {
    CollisionStarted {
        entity_a: String,
        entity_b: String,
        is_sensor: bool,
    },
    CollisionEnded {
        entity_a: String,
        entity_b: String,
        is_sensor: bool,
    },
}

/// Result of a 2D raycast query in pixel world-space coordinates.
#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct RaycastHit {
    pub entity_id: String,
    pub point_px: [f32; 2],
    pub normal: [f32; 2],
    pub toi_px: f32,
}

/// Collider geometry projected into pixel world-space for debug wireframe rendering.
#[derive(Debug, Clone, PartialEq, Serialize)]
pub enum DebugShapeKind {
    Box { half_extents_px: [f32; 2] },
    Circle { radius_px: f32 },
    Capsule { half_height_px: f32, radius_px: f32 },
}

/// Renderable debug collider descriptor for a physics entity.
#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct DebugCollider {
    pub entity_id: String,
    pub position_px: [f32; 2],
    pub rotation_rad: f32,
    pub body_type: BodyType,
    pub is_sensor: bool,
    pub shape: DebugShapeKind,
}

/// Deterministic 2D physics simulation wrapping `rapier2d`.
pub struct PhysicsWorld {
    gravity: Vector<Real>,
    pixels_per_meter: f32,
    integration_parameters: IntegrationParameters,
    physics_pipeline: PhysicsPipeline,
    island_manager: IslandManager,
    broad_phase: DefaultBroadPhase,
    narrow_phase: NarrowPhase,
    rigid_body_set: RigidBodySet,
    collider_set: ColliderSet,
    impulse_joint_set: ImpulseJointSet,
    multibody_joint_set: MultibodyJointSet,
    ccd_solver: CCDSolver,
    query_pipeline: QueryPipeline,
    entity_to_body: BTreeMap<String, RigidBodyHandle>,
    entity_to_collider: BTreeMap<String, ColliderHandle>,
    collider_to_entity: HashMap<ColliderHandle, String>,
    entity_body_types: HashMap<String, BodyType>,
    entity_offsets_px: HashMap<String, [f32; 2]>,
}

impl std::fmt::Debug for PhysicsWorld {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("PhysicsWorld")
            .field("gravity", &[self.gravity.x, self.gravity.y])
            .field("pixels_per_meter", &self.pixels_per_meter)
            .field("body_count", &self.entity_to_body.len())
            .finish()
    }
}

impl PhysicsWorld {
    /// Builds a fresh deterministic `PhysicsWorld` from a project configuration and scene.
    pub fn from_scene(project: &ProjectConfig, scene: &Scene) -> Self {
        let ppm = project.pixels_per_meter.max(1.0);
        let grav = scene.gravity_override.unwrap_or(project.default_gravity);
        let hz = project.fixed_timestep_hz.clamp(30, 240) as f32;

        let integration_parameters = IntegrationParameters {
            dt: 1.0 / hz,
            ..Default::default()
        };

        let mut world = Self {
            gravity: vector![grav[0], grav[1]],
            pixels_per_meter: ppm,
            integration_parameters,
            physics_pipeline: PhysicsPipeline::new(),
            island_manager: IslandManager::new(),
            broad_phase: DefaultBroadPhase::new(),
            narrow_phase: NarrowPhase::new(),
            rigid_body_set: RigidBodySet::new(),
            collider_set: ColliderSet::new(),
            impulse_joint_set: ImpulseJointSet::new(),
            multibody_joint_set: MultibodyJointSet::new(),
            ccd_solver: CCDSolver::new(),
            query_pipeline: QueryPipeline::new(),
            entity_to_body: BTreeMap::new(),
            entity_to_collider: BTreeMap::new(),
            collider_to_entity: HashMap::new(),
            entity_body_types: HashMap::new(),
            entity_offsets_px: HashMap::new(),
        };

        // Insert entities in deterministic scene order.
        for entity in &scene.entities {
            if !entity.active {
                continue;
            }
            let Some(phys) = &entity.physics else {
                continue;
            };

            let pos_m = vector![
                entity.transform.position[0] / ppm,
                entity.transform.position[1] / ppm
            ];
            let rot_rad = entity.transform.rotation_deg.to_radians();

            let mut rb_builder = match phys.body_type {
                BodyType::Static => RigidBodyBuilder::fixed(),
                BodyType::Dynamic => RigidBodyBuilder::dynamic(),
                BodyType::Kinematic => RigidBodyBuilder::kinematic_position_based(),
            }
            .translation(pos_m)
            .rotation(rot_rad)
            .gravity_scale(phys.gravity_scale.unwrap_or(1.0))
            .linear_damping(phys.linear_damping.unwrap_or(0.0));

            if phys.fixed_rotation {
                rb_builder = rb_builder.lock_rotations();
            }

            let body_handle = world.rigid_body_set.insert(rb_builder.build());

            let sx = entity.transform.scale[0].abs().max(0.001);
            let sy = entity.transform.scale[1].abs().max(0.001);

            let mut col_builder = match phys.collider.shape {
                ColliderShape::Box { half_extents } => ColliderBuilder::cuboid(
                    (half_extents[0] * sx / ppm).max(0.001),
                    (half_extents[1] * sy / ppm).max(0.001),
                ),
                ColliderShape::Circle { radius } => {
                    ColliderBuilder::ball((radius * sx.max(sy) / ppm).max(0.001))
                }
                ColliderShape::Capsule {
                    half_height,
                    radius,
                } => ColliderBuilder::capsule_y(
                    (half_height * sy / ppm).max(0.001),
                    (radius * sx / ppm).max(0.001),
                ),
            };

            let offset_px = phys.collider.offset.unwrap_or([0.0, 0.0]);
            if offset_px[0] != 0.0 || offset_px[1] != 0.0 {
                col_builder =
                    col_builder.translation(vector![offset_px[0] / ppm, offset_px[1] / ppm]);
            }

            let membership = Group::from_bits_truncate(phys.collider.layer_bit as u32);
            let filter = Group::from_bits_truncate(phys.collider.mask_bits as u32);

            col_builder = col_builder
                .sensor(phys.collider.is_sensor)
                .friction(phys.collider.friction.unwrap_or(0.5))
                .restitution(phys.collider.restitution.unwrap_or(0.0))
                .density(phys.collider.density.unwrap_or(1.0))
                .collision_groups(InteractionGroups::new(membership, filter))
                .active_events(ActiveEvents::COLLISION_EVENTS);

            let col_handle = world.collider_set.insert_with_parent(
                col_builder.build(),
                body_handle,
                &mut world.rigid_body_set,
            );

            world.entity_to_body.insert(entity.id.clone(), body_handle);
            world
                .entity_to_collider
                .insert(entity.id.clone(), col_handle);
            world
                .collider_to_entity
                .insert(col_handle, entity.id.clone());
            world
                .entity_body_types
                .insert(entity.id.clone(), phys.body_type);
            world.entity_offsets_px.insert(entity.id.clone(), offset_px);
        }

        world.query_pipeline.update(&world.collider_set);

        world
    }

    pub fn body_count(&self) -> usize {
        self.entity_to_body.len()
    }

    pub fn pixels_per_meter(&self) -> f32 {
        self.pixels_per_meter
    }

    pub fn gravity(&self) -> [f32; 2] {
        [self.gravity.x, self.gravity.y]
    }

    /// Steps the Rapier2D simulation by one deterministic fixed timestep `dt_secs`.
    pub fn step(&mut self, dt_secs: f32) -> Vec<PhysicsEvent> {
        self.integration_parameters.dt = dt_secs;

        let (collision_send, collision_recv) = crossbeam::channel::unbounded();
        let (contact_force_send, _contact_force_recv) = crossbeam::channel::unbounded();
        let event_handler = ChannelEventCollector::new(collision_send, contact_force_send);

        self.physics_pipeline.step(
            &self.gravity,
            &self.integration_parameters,
            &mut self.island_manager,
            &mut self.broad_phase,
            &mut self.narrow_phase,
            &mut self.rigid_body_set,
            &mut self.collider_set,
            &mut self.impulse_joint_set,
            &mut self.multibody_joint_set,
            &mut self.ccd_solver,
            Some(&mut self.query_pipeline),
            &(),
            &event_handler,
        );

        let mut events = Vec::new();
        while let Ok(ev) = collision_recv.try_recv() {
            match ev {
                CollisionEvent::Started(c1, c2, flags) => {
                    if let (Some(a), Some(b)) = (
                        self.collider_to_entity.get(&c1),
                        self.collider_to_entity.get(&c2),
                    ) {
                        let (entity_a, entity_b) = canonical_pair(a, b);
                        events.push(PhysicsEvent::CollisionStarted {
                            entity_a,
                            entity_b,
                            is_sensor: flags.contains(CollisionEventFlags::SENSOR),
                        });
                    }
                }
                CollisionEvent::Stopped(c1, c2, flags) => {
                    if let (Some(a), Some(b)) = (
                        self.collider_to_entity.get(&c1),
                        self.collider_to_entity.get(&c2),
                    ) {
                        let (entity_a, entity_b) = canonical_pair(a, b);
                        events.push(PhysicsEvent::CollisionEnded {
                            entity_a,
                            entity_b,
                            is_sensor: flags.contains(CollisionEventFlags::SENSOR),
                        });
                    }
                }
            }
        }

        // Canonical sort for strict cross-platform event ordering.
        events.sort_by(|a, b| format!("{a:?}").cmp(&format!("{b:?}")));
        events
    }

    /// Writes simulated body positions and rotations back into `scene.entities` (in pixels & degrees).
    pub fn sync_to_scene(&self, scene: &mut Scene) {
        let ppm = self.pixels_per_meter;
        for entity in &mut scene.entities {
            let Some(&handle) = self.entity_to_body.get(&entity.id) else {
                continue;
            };
            let Some(rb) = self.rigid_body_set.get(handle) else {
                continue;
            };
            let t = rb.translation();
            entity.transform.position = [t.x * ppm, t.y * ppm];
            entity.transform.rotation_deg = rb.rotation().angle().to_degrees();
        }
    }

    /// Sets linear velocity in pixels/sec for a dynamic or kinematic body.
    pub fn set_linear_velocity(&mut self, entity_id: &str, vel_px: [f32; 2]) -> bool {
        let Some(&handle) = self.entity_to_body.get(entity_id) else {
            return false;
        };
        let Some(rb) = self.rigid_body_set.get_mut(handle) else {
            return false;
        };
        rb.set_linvel(
            vector![
                vel_px[0] / self.pixels_per_meter,
                vel_px[1] / self.pixels_per_meter
            ],
            true,
        );
        true
    }

    /// Reads linear velocity in pixels/sec for an entity.
    pub fn linear_velocity(&self, entity_id: &str) -> Option<[f32; 2]> {
        let &handle = self.entity_to_body.get(entity_id)?;
        let rb = self.rigid_body_set.get(handle)?;
        let v = rb.linvel();
        Some([v.x * self.pixels_per_meter, v.y * self.pixels_per_meter])
    }

    /// Applies an instantaneous impulse (scaled by `pixels_per_meter`) to a dynamic body.
    pub fn apply_impulse(&mut self, entity_id: &str, impulse_px: [f32; 2]) -> bool {
        let Some(&handle) = self.entity_to_body.get(entity_id) else {
            return false;
        };
        let Some(rb) = self.rigid_body_set.get_mut(handle) else {
            return false;
        };
        rb.apply_impulse(
            vector![
                impulse_px[0] / self.pixels_per_meter,
                impulse_px[1] / self.pixels_per_meter
            ],
            true,
        );
        true
    }

    /// Moves a kinematic position-based body to a target pixel position on the next step.
    pub fn set_kinematic_position(&mut self, entity_id: &str, pos_px: [f32; 2]) -> bool {
        let Some(&handle) = self.entity_to_body.get(entity_id) else {
            return false;
        };
        let Some(rb) = self.rigid_body_set.get_mut(handle) else {
            return false;
        };
        rb.set_next_kinematic_translation(vector![
            pos_px[0] / self.pixels_per_meter,
            pos_px[1] / self.pixels_per_meter
        ]);
        true
    }

    /// Returns an entity's simulated world position in pixels.
    pub fn body_position_px(&self, entity_id: &str) -> Option<[f32; 2]> {
        let &handle = self.entity_to_body.get(entity_id)?;
        let rb = self.rigid_body_set.get(handle)?;
        let t = rb.translation();
        Some([t.x * self.pixels_per_meter, t.y * self.pixels_per_meter])
    }

    /// Casts a 2D ray in pixel world-space and returns the closest hit matching `mask_bits`.
    pub fn raycast(
        &self,
        origin_px: [f32; 2],
        dir: [f32; 2],
        max_toi_px: f32,
        mask_bits: u16,
        exclude_entity: Option<&str>,
    ) -> Option<RaycastHit> {
        let len = (dir[0] * dir[0] + dir[1] * dir[1]).sqrt();
        if !len.is_finite() || len <= f32::EPSILON {
            return None;
        }
        let ppm = self.pixels_per_meter;
        let ray = Ray::new(
            point![origin_px[0] / ppm, origin_px[1] / ppm],
            vector![dir[0] / len, dir[1] / len],
        );

        let mut filter = QueryFilter::default().groups(InteractionGroups::new(
            Group::ALL,
            Group::from_bits_truncate(mask_bits as u32),
        ));
        if let Some(ex) = exclude_entity {
            if let Some(&rb_h) = self.entity_to_body.get(ex) {
                filter = filter.exclude_rigid_body(rb_h);
            }
        }

        let (col_h, hit) = self.query_pipeline.cast_ray_and_get_normal(
            &self.rigid_body_set,
            &self.collider_set,
            &ray,
            max_toi_px / ppm,
            true,
            filter,
        )?;

        let entity_id = self.collider_to_entity.get(&col_h)?.clone();
        let pt = ray.point_at(hit.time_of_impact);
        Some(RaycastHit {
            entity_id,
            point_px: [pt.x * ppm, pt.y * ppm],
            normal: [hit.normal.x, hit.normal.y],
            toi_px: hit.time_of_impact * ppm,
        })
    }

    /// Convenience platformer check: casts a downward ray from the bottom of `entity_id`'s collider.
    pub fn is_grounded(
        &self,
        entity_id: &str,
        probe_distance_px: f32,
        world_mask_bits: u16,
    ) -> bool {
        let Some(&col_h) = self.entity_to_collider.get(entity_id) else {
            return false;
        };
        let Some(col) = self.collider_set.get(col_h) else {
            return false;
        };
        let aabb = col.compute_aabb();
        let center_x = ((aabb.mins.x + aabb.maxs.x) * 0.5) * self.pixels_per_meter;
        let bottom_y = aabb.mins.y * self.pixels_per_meter;

        self.raycast(
            [center_x, bottom_y + 1.0],
            [0.0, -1.0],
            probe_distance_px + 1.0,
            world_mask_bits,
            Some(entity_id),
        )
        .is_some()
    }

    /// Extracts world-space pixel collider descriptors for debug wireframe rendering.
    pub fn debug_colliders(&self) -> Vec<DebugCollider> {
        let ppm = self.pixels_per_meter;
        let mut out = Vec::with_capacity(self.entity_to_collider.len());

        for (entity_id, &col_h) in &self.entity_to_collider {
            let Some(col) = self.collider_set.get(col_h) else {
                continue;
            };
            let pos = col.translation();
            let rot = col.rotation().angle();
            let body_type = self
                .entity_body_types
                .get(entity_id)
                .copied()
                .unwrap_or(BodyType::Static);

            let shape = if let Some(cuboid) = col.shape().as_cuboid() {
                DebugShapeKind::Box {
                    half_extents_px: [cuboid.half_extents.x * ppm, cuboid.half_extents.y * ppm],
                }
            } else if let Some(ball) = col.shape().as_ball() {
                DebugShapeKind::Circle {
                    radius_px: ball.radius * ppm,
                }
            } else if let Some(cap) = col.shape().as_capsule() {
                DebugShapeKind::Capsule {
                    half_height_px: cap.half_height() * ppm,
                    radius_px: cap.radius * ppm,
                }
            } else {
                continue;
            };

            out.push(DebugCollider {
                entity_id: entity_id.clone(),
                position_px: [pos.x * ppm, pos.y * ppm],
                rotation_rad: rot,
                body_type,
                is_sensor: col.is_sensor(),
                shape,
            });
        }

        out
    }

    /// Computes a deterministic SHA-256 hex digest of all physics body transforms & velocities.
    pub fn state_hash(&self) -> String {
        let mut hasher = Sha256::new();
        for (entity_id, &handle) in &self.entity_to_body {
            if let Some(rb) = self.rigid_body_set.get(handle) {
                hasher.update(entity_id.as_bytes());
                let t = rb.translation();
                let v = rb.linvel();
                hasher.update(t.x.to_le_bytes());
                hasher.update(t.y.to_le_bytes());
                hasher.update(rb.rotation().angle().to_le_bytes());
                hasher.update(v.x.to_le_bytes());
                hasher.update(v.y.to_le_bytes());
            }
        }
        let digest = hasher.finalize();
        let mut hex = String::with_capacity(64);
        for b in digest {
            hex.push_str(&format!("{b:02x}"));
        }
        hex
    }
}

fn canonical_pair(a: &str, b: &str) -> (String, String) {
    if a <= b {
        (a.to_string(), b.to_string())
    } else {
        (b.to_string(), a.to_string())
    }
}
