use crate::camera::ViewportCamera;
use crate::input::InputManager;
use rge_audio::AudioEngine;
use rge_format::model::Scene;
use rge_format::RgeProject;
use rge_physics::{PhysicsEvent, PhysicsWorld};
use rge_scripting::{
    ColliderSnapshot, EntitySnapshot, SandboxLimits, ScriptCommand, ScriptContext,
    ScriptDiagnostic, ScriptEngine, ScriptFrameState,
};
use serde::Serialize;
use std::collections::{BTreeMap, HashMap};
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
    pub script_count: usize,
    pub script_error_count: usize,
    pub active_audio_voices: usize,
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
    pub input: InputManager,
    pub scripts: ScriptEngine,
    pub audio: AudioEngine,
    pub last_physics_events: Vec<PhysicsEvent>,
    pub script_logs: Vec<String>,
    pub show_physics_debug: bool,
    pub play_mode: bool,
    pub selected_entity_id: Option<String>,
    pub tick_count: u64,
    pub elapsed_secs: f64,
    scripts_started: bool,
    pending_scene_load: Option<String>,
    accumulator_secs: f64,
    fixed_dt_secs: f64,
}

impl WorldState {
    /// Creates a new `WorldState` booted into the project's `starting_scene` using runtime script limits.
    pub fn from_project(project: RgeProject) -> Result<Self, CoreError> {
        Self::from_project_with_limits(project, SandboxLimits::runtime())
    }

    /// Creates a new `WorldState` with explicit Rhai sandbox limits (e.g. `SandboxLimits::headless_test()`).
    pub fn from_project_with_limits(
        project: RgeProject,
        limits: SandboxLimits,
    ) -> Result<Self, CoreError> {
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

        let mut scripts = ScriptEngine::new(limits);
        scripts.load_scripts(&project.scripts);

        let mut audio = AudioEngine::new();
        for (asset_path, bytes) in &project.assets {
            if asset_path.to_ascii_lowercase().ends_with(".wav") {
                let _ = audio.register_wav_bytes(asset_path, bytes);
            }
        }

        let mut world = Self {
            project,
            active_scene_path: starting,
            camera,
            physics,
            input: InputManager::new(),
            scripts,
            audio,
            last_physics_events: Vec::new(),
            script_logs: Vec::new(),
            show_physics_debug: false,
            play_mode: true,
            selected_entity_id: None,
            tick_count: 0,
            elapsed_secs: 0.0,
            scripts_started: false,
            pending_scene_load: None,
            accumulator_secs: 0.0,
            fixed_dt_secs: 1.0 / hz,
        };
        world.init_scene_scripts();
        Ok(world)
    }

    pub fn active_scene(&self) -> Option<&Scene> {
        self.project.scenes.get(&self.active_scene_path)
    }

    pub fn active_scene_mut(&mut self) -> Option<&mut Scene> {
        self.project.scenes.get_mut(&self.active_scene_path)
    }

    pub fn script_diagnostics(&self) -> &[ScriptDiagnostic] {
        self.scripts.diagnostics()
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

    /// Returns the configured fixed timestep duration in seconds.
    pub fn fixed_dt_secs(&self) -> f64 {
        self.fixed_dt_secs
    }

    /// Overrides the fixed timestep frequency in Hz (clamped to 30..=240 Hz).
    pub fn set_fixed_dt_hz(&mut self, hz: u32) {
        let clamped = hz.clamp(30, 240) as f64;
        self.fixed_dt_secs = 1.0 / clamped;
    }

    /// Immediately switches to the specified scene path, reinitializing physics, camera, input, audio, and scripts.
    pub fn switch_scene(&mut self, scene_path: &str) -> Result<(), CoreError> {
        let scene = self
            .project
            .scenes
            .get(scene_path)
            .ok_or_else(|| CoreError::SceneNotFound(scene_path.to_string()))?;
        self.active_scene_path = scene_path.to_string();
        self.physics = PhysicsWorld::from_scene(&self.project.project, scene);
        self.reset_camera();
        self.input.clear();
        self.audio.stop_all();
        self.last_physics_events.clear();
        self.pending_scene_load = None;
        self.accumulator_secs = 0.0;
        self.scripts_started = false;
        self.init_scene_scripts();
        Ok(())
    }

    /// Executes exactly one deterministic fixed-timestep simulation tick with zero accumulator drift.
    /// Used by `rge-testkit` for bit-for-bit reproducible headless gameplay testing.
    pub fn step_one_fixed_tick(&mut self) {
        if !self.play_mode {
            return;
        }
        let fixed_dt = self.fixed_dt_secs as f32;

        if !self.scripts_started {
            self.scripts_started = true;
            self.run_on_start_hooks();
            self.apply_pending_scene_load();
        }

        self.last_physics_events.clear();

        self.run_on_update_hooks(fixed_dt);
        if self.pending_scene_load.is_some() {
            self.apply_pending_scene_load();
            self.input.end_tick();
            self.tick_count = self.tick_count.saturating_add(1);
            self.elapsed_secs += self.fixed_dt_secs;
            return;
        }

        self.run_on_fixed_update_hooks(fixed_dt);
        let events = self.physics.step(fixed_dt);
        if let Some(scene) = self.project.scenes.get_mut(&self.active_scene_path) {
            self.physics.sync_to_scene(scene);
        }
        if !events.is_empty() {
            self.dispatch_physics_events(&events);
            self.last_physics_events.extend(events);
        }

        self.input.end_tick();
        self.tick_count = self.tick_count.saturating_add(1);
        self.elapsed_secs += self.fixed_dt_secs;

        if self.pending_scene_load.is_some() {
            self.apply_pending_scene_load();
        }
    }

    /// Advances scripts, fixed-timestep Rapier2D physics, collision hooks, and scene transitions.
    /// Returns the number of fixed ticks executed.
    pub fn step(&mut self, dt_secs: f32) -> u32 {
        if !self.play_mode || !dt_secs.is_finite() || dt_secs <= 0.0 {
            return 0;
        }
        // Clamp frame delta to 100ms to avoid spiral-of-death stalls after backgrounding.
        let clamped_dt = (dt_secs as f64).min(0.1);

        if !self.scripts_started {
            self.scripts_started = true;
            self.run_on_start_hooks();
            self.apply_pending_scene_load();
        }

        // Per-frame variable-dt script hook (`on_update`).
        self.run_on_update_hooks(clamped_dt as f32);
        self.apply_pending_scene_load();

        self.accumulator_secs += clamped_dt;
        self.last_physics_events.clear();

        let mut ticks = 0u32;
        const MAX_TICKS_PER_FRAME: u32 = 8;
        let fixed_dt = self.fixed_dt_secs as f32;

        while self.accumulator_secs >= self.fixed_dt_secs && ticks < MAX_TICKS_PER_FRAME {
            self.accumulator_secs -= self.fixed_dt_secs;

            // 1. Deterministic script fixed-update hook.
            self.run_on_fixed_update_hooks(fixed_dt);

            // 2. Deterministic Rapier2D physics step + transform write-back.
            let events = self.physics.step(fixed_dt);
            if let Some(scene) = self.project.scenes.get_mut(&self.active_scene_path) {
                self.physics.sync_to_scene(scene);
            }

            // 3. Dispatch collision / sensor trigger script hooks.
            if !events.is_empty() {
                self.dispatch_physics_events(&events);
                self.last_physics_events.extend(events);
            }

            // 4. Advance single-tick input edge flags and tick counter.
            self.input.end_tick();
            self.tick_count = self.tick_count.saturating_add(1);
            self.elapsed_secs += self.fixed_dt_secs;
            ticks += 1;

            if self.pending_scene_load.is_some() {
                self.apply_pending_scene_load();
                break;
            }
        }

        ticks
    }

    fn init_scene_scripts(&mut self) {
        let Some(scene) = self.project.scenes.get(&self.active_scene_path) else {
            return;
        };
        let attachments: Vec<(String, String, BTreeMap<String, serde_json::Value>)> = scene
            .entities
            .iter()
            .filter(|e| e.active)
            .flat_map(|e| {
                e.scripts
                    .iter()
                    .filter(|s| s.enabled)
                    .map(|s| (e.id.clone(), s.path.clone(), s.properties.clone()))
            })
            .collect();

        for (entity_id, script_path, props) in attachments {
            self.scripts
                .ensure_instance(&entity_id, &script_path, &props);
        }
    }

    fn active_script_pairs(&self) -> Vec<(String, String)> {
        let Some(scene) = self.active_scene() else {
            return Vec::new();
        };
        scene
            .entities
            .iter()
            .filter(|e| e.active)
            .flat_map(|e| {
                e.scripts
                    .iter()
                    .filter(|s| s.enabled)
                    .map(|s| (e.id.clone(), s.path.clone()))
            })
            .collect()
    }

    fn build_script_frame_state(&self) -> ScriptFrameState {
        let mut entities = BTreeMap::new();
        let mut colliders = Vec::new();

        if let Some(scene) = self.active_scene() {
            let debug_map: HashMap<String, rge_physics::DebugCollider> = self
                .physics
                .debug_colliders()
                .into_iter()
                .map(|c| (c.entity_id.clone(), c))
                .collect();

            for e in &scene.entities {
                let vel = self.physics.linear_velocity(&e.id).unwrap_or([0.0, 0.0]);
                let grounded = e
                    .physics
                    .as_ref()
                    .is_some_and(|p| self.physics.is_grounded(&e.id, 4.0, p.collider.mask_bits));

                entities.insert(
                    e.id.clone(),
                    EntitySnapshot {
                        id: e.id.clone(),
                        name: e.name.clone(),
                        active: e.active,
                        tags: e.tags.clone(),
                        position: e.transform.position,
                        rotation_deg: e.transform.rotation_deg,
                        velocity: vel,
                        grounded,
                    },
                );

                if let (Some(phys), Some(dbg)) = (&e.physics, debug_map.get(&e.id)) {
                    if e.active {
                        colliders.push(ColliderSnapshot {
                            entity_id: e.id.clone(),
                            position_px: dbg.position_px,
                            layer_bit: phys.collider.layer_bit,
                            is_sensor: dbg.is_sensor,
                            shape: dbg.shape.clone(),
                        });
                    }
                }
            }
        }

        ScriptFrameState {
            entities,
            colliders,
            input: self.input.snapshot(),
            commands: Vec::new(),
            logs: Vec::new(),
        }
    }

    fn run_on_start_hooks(&mut self) {
        let pairs = self.active_script_pairs();
        if pairs.is_empty() {
            return;
        }
        let ctx = ScriptContext::new(self.build_script_frame_state());
        for (entity_id, script_path) in pairs {
            self.scripts
                .call_on_start(&entity_id, &script_path, ctx.clone());
        }
        let out = ctx.into_state();
        self.flush_script_commands(out.commands);
    }

    fn run_on_update_hooks(&mut self, dt: f32) {
        let pairs = self.active_script_pairs();
        if pairs.is_empty() {
            return;
        }
        let ctx = ScriptContext::new(self.build_script_frame_state());
        for (entity_id, script_path) in pairs {
            self.scripts
                .call_on_update(&entity_id, &script_path, ctx.clone(), dt);
        }
        let out = ctx.into_state();
        self.flush_script_commands(out.commands);
    }

    fn run_on_fixed_update_hooks(&mut self, fixed_dt: f32) {
        let pairs = self.active_script_pairs();
        if pairs.is_empty() {
            return;
        }
        let ctx = ScriptContext::new(self.build_script_frame_state());
        for (entity_id, script_path) in pairs {
            self.scripts
                .call_on_fixed_update(&entity_id, &script_path, ctx.clone(), fixed_dt);
        }
        let out = ctx.into_state();
        self.flush_script_commands(out.commands);
    }

    fn dispatch_physics_events(&mut self, events: &[PhysicsEvent]) {
        let Some(scene) = self.active_scene() else {
            return;
        };
        let entity_meta: HashMap<String, (Vec<String>, Vec<String>)> = scene
            .entities
            .iter()
            .filter(|e| e.active)
            .map(|e| {
                let scripts = e
                    .scripts
                    .iter()
                    .filter(|s| s.enabled)
                    .map(|s| s.path.clone())
                    .collect();
                (e.id.clone(), (e.tags.clone(), scripts))
            })
            .collect();

        let ctx = ScriptContext::new(self.build_script_frame_state());
        for ev in events {
            let (hook, a, b) = match ev {
                PhysicsEvent::CollisionStarted {
                    entity_a,
                    entity_b,
                    is_sensor: false,
                } => ("on_collision", entity_a.as_str(), entity_b.as_str()),
                PhysicsEvent::CollisionStarted {
                    entity_a,
                    entity_b,
                    is_sensor: true,
                } => ("on_trigger_enter", entity_a.as_str(), entity_b.as_str()),
                PhysicsEvent::CollisionEnded {
                    entity_a,
                    entity_b,
                    is_sensor: true,
                } => ("on_trigger_exit", entity_a.as_str(), entity_b.as_str()),
                PhysicsEvent::CollisionEnded {
                    is_sensor: false, ..
                } => continue,
            };

            let tags_a = entity_meta.get(a).map(|(t, _)| t.as_slice()).unwrap_or(&[]);
            let tags_b = entity_meta.get(b).map(|(t, _)| t.as_slice()).unwrap_or(&[]);

            if let Some((_, scripts_a)) = entity_meta.get(a) {
                for sp in scripts_a {
                    self.scripts
                        .call_collision_hook(hook, a, sp, ctx.clone(), b, tags_b);
                }
            }
            if let Some((_, scripts_b)) = entity_meta.get(b) {
                for sp in scripts_b {
                    self.scripts
                        .call_collision_hook(hook, b, sp, ctx.clone(), a, tags_a);
                }
            }
        }
        let out = ctx.into_state();
        self.flush_script_commands(out.commands);
    }

    fn flush_script_commands(&mut self, commands: Vec<ScriptCommand>) {
        const MAX_LOG_HISTORY: usize = 128;

        for cmd in commands {
            match cmd {
                ScriptCommand::SetPosition {
                    entity_id,
                    position,
                } => {
                    self.physics.set_kinematic_position(&entity_id, position);
                    if let Some(scene) = self.project.scenes.get_mut(&self.active_scene_path) {
                        if let Some(e) = scene.entities.iter_mut().find(|e| e.id == entity_id) {
                            e.transform.position = position;
                        }
                    }
                }
                ScriptCommand::SetRotation {
                    entity_id,
                    rotation_deg,
                } => {
                    if let Some(scene) = self.project.scenes.get_mut(&self.active_scene_path) {
                        if let Some(e) = scene.entities.iter_mut().find(|e| e.id == entity_id) {
                            e.transform.rotation_deg = rotation_deg;
                        }
                    }
                }
                ScriptCommand::SetVelocity {
                    entity_id,
                    velocity,
                } => {
                    self.physics.set_linear_velocity(&entity_id, velocity);
                }
                ScriptCommand::ApplyImpulse { entity_id, impulse } => {
                    self.physics.apply_impulse(&entity_id, impulse);
                }
                ScriptCommand::SetFlipX { entity_id, flip_x } => {
                    if let Some(scene) = self.project.scenes.get_mut(&self.active_scene_path) {
                        if let Some(e) = scene.entities.iter_mut().find(|e| e.id == entity_id) {
                            if let Some(sprite) = &mut e.sprite {
                                sprite.flip_x = flip_x;
                            }
                        }
                    }
                }
                ScriptCommand::PlayAnim { entity_id, clip } => {
                    if let Some(scene) = self.project.scenes.get_mut(&self.active_scene_path) {
                        if let Some(e) = scene.entities.iter_mut().find(|e| e.id == entity_id) {
                            if let Some(sprite) = &mut e.sprite {
                                sprite.animation = Some(serde_json::json!({ "clip": clip }));
                            }
                        }
                    }
                }
                ScriptCommand::PlaySound {
                    entity_id,
                    audio_id,
                } => {
                    let (volume, looping) = self
                        .active_scene()
                        .and_then(|s| s.entities.iter().find(|e| e.id == entity_id))
                        .and_then(|e| e.audio_sources.iter().find(|a| a.asset_path == audio_id))
                        .map(|a| (a.volume.unwrap_or(1.0), a.looping))
                        .unwrap_or((1.0, false));
                    self.audio.play(entity_id, audio_id, volume, looping);
                }
                ScriptCommand::StopSound {
                    entity_id,
                    audio_id,
                } => {
                    self.audio.stop(&entity_id, &audio_id);
                }
                ScriptCommand::SpawnPrefab {
                    prefab_id,
                    position,
                } => {
                    if let Some(scene) = self.project.scenes.get_mut(&self.active_scene_path) {
                        if let Some(template) =
                            scene.entities.iter().find(|e| e.id == prefab_id).cloned()
                        {
                            let mut spawned = template;
                            spawned.id = format!("{prefab_id}_{}", scene.entities.len());
                            spawned.active = true;
                            spawned.transform.position = position;
                            scene.entities.push(spawned);
                        }
                    }
                }
                ScriptCommand::DestroyEntity { entity_id } => {
                    let scripts_to_notify: Vec<String> = self
                        .active_scene()
                        .and_then(|s| s.entities.iter().find(|e| e.id == entity_id))
                        .map(|e| {
                            e.scripts
                                .iter()
                                .filter(|s| s.enabled)
                                .map(|s| s.path.clone())
                                .collect()
                        })
                        .unwrap_or_default();

                    if !scripts_to_notify.is_empty() {
                        let ctx = ScriptContext::new(self.build_script_frame_state());
                        for sp in scripts_to_notify {
                            self.scripts.call_on_destroy(&entity_id, &sp, ctx.clone());
                        }
                    }

                    if let Some(scene) = self.project.scenes.get_mut(&self.active_scene_path) {
                        if let Some(e) = scene.entities.iter_mut().find(|e| e.id == entity_id) {
                            e.active = false;
                        }
                    }
                }
                ScriptCommand::LoadScene { scene_path } => {
                    if self.project.scenes.contains_key(&scene_path) {
                        self.pending_scene_load = Some(scene_path);
                    }
                }
                ScriptCommand::Log { message } => {
                    if self.script_logs.len() >= MAX_LOG_HISTORY {
                        self.script_logs.remove(0);
                    }
                    self.script_logs.push(message);
                }
            }
        }
    }

    fn apply_pending_scene_load(&mut self) {
        let Some(next_path) = self.pending_scene_load.take() else {
            return;
        };
        let Some(scene) = self.project.scenes.get(&next_path) else {
            return;
        };
        self.active_scene_path = next_path;
        self.physics = PhysicsWorld::from_scene(&self.project.project, scene);
        self.reset_camera();
        self.input.clear();
        self.audio.stop_all();
        self.scripts_started = false;
        self.init_scene_scripts();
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
            script_count: self.scripts.compiled_script_count(),
            script_error_count: self.scripts.diagnostics().len(),
            active_audio_voices: self.audio.active_voice_count(),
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
