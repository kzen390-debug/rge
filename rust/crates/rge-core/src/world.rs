use crate::camera::ViewportCamera;
use rge_format::model::Scene;
use rge_format::RgeProject;
use rge_physics::{PhysicsEvent, PhysicsWorld};
use serde::Serialize;
use std::collections::HashMap;
use thiserror::Error;

/// Errors returned by `WorldState` operations.
#[derive(Debug, Error)]
pub enum CoreError {
    #[error("scene `{0}` not found in project")]
    SceneNotFound(String),
}

/// Resolved world-space 2D transform for an entity after applying parent hierarchy.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct WorldTransform {
    pub position: [f32; 2],
    pub rotation_rad: f32,
    pub scale: [f32; 2],
}

/// Snapshot of runtime metrics exposed to Android HUD and test harnesses.
#[derive(Debug, Clone, Serialize)]
pub struct EngineStats {
    pub project_name: String,
    pub active_scene: String,
    pub tick_count: u64,
    pub entity_count: usize,
    pub active_sprite_count: usize,
    pub physics_body_count: usize,
    pub collision_event_count: usize,
    pub show_physics_debug: bool,
    pub camera_position: [f32; 2],
    pub camera_zoom: f32,
    pub backend: String,
}

/// Deterministic runtime state for a loaded `.rge` project.
#[derive(Debug)]
pub struct WorldState {
    pub project: RgeProject,
    pub active_scene_path: String,
    pub camera: ViewportCamera,
    pub physics: PhysicsWorld,
    pub last_physics_events: Vec<PhysicsEvent>,
    pub show_physics_debug: bool,
    pub tick_count: u64,
    pub elapsed_secs: f64,
    accumulator_secs: f64,
    fixed_dt_secs: f64,
}

impl WorldState {
    /// Creates a new `WorldState` booted into the project's `starting_scene`.
    pub fn from_project(project: RgeProject) -> Result<Self, CoreError> {
        let starting = project.project.starting_scene.clone();
        let scene = project
            .scenes
            .get(&starting)
            .ok_or_else(|| CoreError::SceneNotFound(starting.clone()))?;

        let viewport = [
            project.project.virtual_resolution.width,
            project.project.virtual_resolution.height,
        ];
        let mut camera = ViewportCamera::new(scene.camera.position, scene.camera.zoom, viewport);
        camera.bounds = scene.camera.bounds.clone();
        camera.clamp_to_bounds();

        let physics = PhysicsWorld::from_scene(&project.project, scene);
        let hz = project.project.fixed_timestep_hz.clamp(30, 240) as f64;

        Ok(Self {
            project,
            active_scene_path: starting,
            camera,
            physics,
            last_physics_events: Vec::new(),
            show_physics_debug: false,
            tick_count: 0,
            elapsed_secs: 0.0,
            accumulator_secs: 0.0,
            fixed_dt_secs: 1.0 / hz,
        })
    }

    pub fn active_scene(&self) -> Option<&Scene> {
        self.project.scenes.get(&self.active_scene_path)
    }

    pub fn active_scene_mut(&mut self) -> Option<&mut Scene> {
        self.project.scenes.get_mut(&self.active_scene_path)
    }

    /// Resets the viewport camera to the active scene's initial camera configuration.
    pub fn reset_camera(&mut self) {
        if let Some(scene) = self.project.scenes.get(&self.active_scene_path) {
            self.camera.position = scene.camera.position;
            self.camera.zoom = scene
                .camera
                .zoom
                .clamp(ViewportCamera::MIN_ZOOM, ViewportCamera::MAX_ZOOM);
            self.camera.bounds = scene.camera.bounds.clone();
            self.camera.clamp_to_bounds();
        }
    }

    /// Advances the fixed-timestep simulation accumulator and Rapier2D physics world.
    /// Returns the number of fixed ticks executed.
    pub fn step(&mut self, dt_secs: f32) -> u32 {
        if !dt_secs.is_finite() || dt_secs <= 0.0 {
            return 0;
        }
        // Clamp frame delta to 100ms to avoid spiral-of-death stalls after backgrounding.
        let clamped_dt = (dt_secs as f64).min(0.1);
        self.accumulator_secs += clamped_dt;

        self.last_physics_events.clear();
        let mut ticks = 0u32;
        const MAX_TICKS_PER_FRAME: u32 = 8;
        while self.accumulator_secs >= self.fixed_dt_secs && ticks < MAX_TICKS_PER_FRAME {
            self.accumulator_secs -= self.fixed_dt_secs;
            let events = self.physics.step(self.fixed_dt_secs as f32);
            self.last_physics_events.extend(events);
            self.tick_count = self.tick_count.saturating_add(1);
            self.elapsed_secs += self.fixed_dt_secs;
            ticks += 1;
        }

        if ticks > 0 {
            if let Some(scene) = self.project.scenes.get_mut(&self.active_scene_path) {
                self.physics.sync_to_scene(scene);
            }
        }

        ticks
    }

    /// Resolves world-space transforms for all entities in the active scene, applying parent hierarchies.
    pub fn resolve_world_transforms(&self) -> HashMap<String, WorldTransform> {
        let Some(scene) = self.active_scene() else {
            return HashMap::new();
        };

        let by_id: HashMap<&str, usize> = scene
            .entities
            .iter()
            .enumerate()
            .map(|(i, e)| (e.id.as_str(), i))
            .collect();

        let mut resolved: HashMap<String, WorldTransform> =
            HashMap::with_capacity(scene.entities.len());

        for entity in &scene.entities {
            let wt = resolve_entity_recursive(entity.id.as_str(), scene, &by_id, &mut resolved, 0);
            resolved.insert(entity.id.clone(), wt);
        }

        resolved
    }

    pub fn stats(&self, backend: impl Into<String>) -> EngineStats {
        let (entity_count, active_sprite_count) = match self.active_scene() {
            Some(scene) => (
                scene.entities.len(),
                scene
                    .entities
                    .iter()
                    .filter(|e| e.active && e.sprite.is_some())
                    .count(),
            ),
            None => (0, 0),
        };
        EngineStats {
            project_name: self.project.project.name.clone(),
            active_scene: self.active_scene_path.clone(),
            tick_count: self.tick_count,
            entity_count,
            active_sprite_count,
            physics_body_count: self.physics.body_count(),
            collision_event_count: self.last_physics_events.len(),
            show_physics_debug: self.show_physics_debug,
            camera_position: self.camera.position,
            camera_zoom: self.camera.zoom,
            backend: backend.into(),
        }
    }
}

fn resolve_entity_recursive(
    id: &str,
    scene: &Scene,
    by_id: &HashMap<&str, usize>,
    cache: &mut HashMap<String, WorldTransform>,
    depth: usize,
) -> WorldTransform {
    if let Some(&wt) = cache.get(id) {
        return wt;
    }
    let Some(&idx) = by_id.get(id) else {
        return WorldTransform {
            position: [0.0, 0.0],
            rotation_rad: 0.0,
            scale: [1.0, 1.0],
        };
    };
    let entity = &scene.entities[idx];
    let local = WorldTransform {
        position: entity.transform.position,
        rotation_rad: entity.transform.rotation_deg.to_radians(),
        scale: entity.transform.scale,
    };

    let wt = match &entity.parent_id {
        Some(pid) if depth < 64 && by_id.contains_key(pid.as_str()) => {
            let parent = resolve_entity_recursive(pid.as_str(), scene, by_id, cache, depth + 1);
            let (sin, cos) = parent.rotation_rad.sin_cos();
            let sx = local.position[0] * parent.scale[0];
            let sy = local.position[1] * parent.scale[1];
            WorldTransform {
                position: [
                    parent.position[0] + sx * cos - sy * sin,
                    parent.position[1] + sx * sin + sy * cos,
                ],
                rotation_rad: parent.rotation_rad + local.rotation_rad,
                scale: [
                    parent.scale[0] * local.scale[0],
                    parent.scale[1] * local.scale[1],
                ],
            }
        }
        _ => local,
    };

    cache.insert(id.to_string(), wt);
    wt
}
