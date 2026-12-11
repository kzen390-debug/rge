use crate::world::WorldState;
use rge_format::archive::validate_entry_path;
use rge_format::model::{
    BodyType, Collider, ColliderShape, Entity, Physics, Scene, ScriptAttachment, Sprite, Transform,
};
use rge_format::{RgeArchive, RgeProject};
use rge_physics::PhysicsWorld;
use rge_scripting::{SandboxLimits, ScriptEngine};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

/// Maximum number of undo steps retained in memory for the mobile visual editor.
pub const MAX_UNDO_HISTORY: usize = 100;

/// One recorded editor snapshot for undo/redo.
#[derive(Debug, Clone)]
struct HistoryEntry {
    label: String,
    scene: Scene,
}

/// Bounded undo/redo stack for scene authoring mutations.
#[derive(Debug, Default)]
pub struct EditorHistory {
    undo_stack: Vec<HistoryEntry>,
    redo_stack: Vec<HistoryEntry>,
}

impl EditorHistory {
    pub fn push_before(&mut self, label: impl Into<String>, scene_before: Scene) {
        if self.undo_stack.len() >= MAX_UNDO_HISTORY {
            self.undo_stack.remove(0);
        }
        self.undo_stack.push(HistoryEntry {
            label: label.into(),
            scene: scene_before,
        });
        self.redo_stack.clear();
    }

    pub fn undo(&mut self, current_scene: &Scene) -> Option<(String, Scene)> {
        let prev = self.undo_stack.pop()?;
        let label = prev.label.clone();
        self.redo_stack.push(HistoryEntry {
            label: label.clone(),
            scene: current_scene.clone(),
        });
        Some((label, prev.scene))
    }

    pub fn redo(&mut self, current_scene: &Scene) -> Option<(String, Scene)> {
        let next = self.redo_stack.pop()?;
        let label = next.label.clone();
        self.undo_stack.push(HistoryEntry {
            label: label.clone(),
            scene: current_scene.clone(),
        });
        Some((label, next.scene))
    }

    pub fn can_undo(&self) -> bool {
        !self.undo_stack.is_empty()
    }

    pub fn can_redo(&self) -> bool {
        !self.redo_stack.is_empty()
    }

    pub fn last_undo_label(&self) -> Option<&str> {
        self.undo_stack.last().map(|e| e.label.as_str())
    }

    pub fn last_redo_label(&self) -> Option<&str> {
        self.redo_stack.last().map(|e| e.label.as_str())
    }

    pub fn clear(&mut self) {
        self.undo_stack.clear();
        self.redo_stack.clear();
    }
}

/// Partial inspector patch applied to a single entity.
#[derive(Debug, Clone, Default, Deserialize)]
pub struct EntityPatch {
    pub name: Option<String>,
    pub parent_id: Option<String>,
    pub active: Option<bool>,
    pub tags: Option<Vec<String>>,
    pub position: Option<[f32; 2]>,
    pub rotation_deg: Option<f32>,
    pub scale: Option<[f32; 2]>,
    pub sprite_asset_path: Option<String>,
    pub sprite_size: Option<[f32; 2]>,
    pub sprite_tint: Option<[f32; 4]>,
    pub sprite_z_index: Option<i32>,
    pub sprite_flip_x: Option<bool>,
    pub sprite_flip_y: Option<bool>,
    pub sprite_animation: Option<serde_json::Value>,
    pub clear_sprite_animation: Option<bool>,
    pub remove_sprite: Option<bool>,
    pub physics_body_type: Option<BodyType>,
    pub physics_fixed_rotation: Option<bool>,
    pub physics_gravity_scale: Option<f32>,
    pub physics_is_sensor: Option<bool>,
    pub remove_physics: Option<bool>,
    pub attach_script_path: Option<String>,
    pub detach_script_path: Option<String>,
}

/// Lightweight entity summary sent to the Android Scene Hierarchy panel.
#[derive(Debug, Clone, Serialize)]
pub struct EntitySummary {
    pub id: String,
    pub name: String,
    pub parent_id: Option<String>,
    pub active: bool,
    pub position: [f32; 2],
    pub z_index: i32,
    pub has_sprite: bool,
    pub has_physics: bool,
    pub script_count: usize,
}

/// Complete editor state snapshot sent to the Compose visual editor UI.
#[derive(Debug, Clone, Serialize)]
pub struct EditorStateSnapshot {
    pub project_name: String,
    pub active_scene_path: String,
    pub active_scene_name: String,
    pub play_mode: bool,
    pub selected_entity_id: Option<String>,
    pub grid_snap_px: f32,
    pub dirty: bool,
    pub can_undo: bool,
    pub can_redo: bool,
    pub undo_label: Option<String>,
    pub redo_label: Option<String>,
    pub entities: Vec<EntitySummary>,
}

/// Authoring session layered over `WorldState` providing Edit/Play mode isolation,
/// touch picking, grid-snapped dragging, undo/redo, asset import, and script editing.
#[derive(Debug, Default)]
pub struct EditorSession {
    pub play_mode: bool,
    pub selected_entity_id: Option<String>,
    pub grid_snap_px: f32,
    pub dirty: bool,
    pub history: EditorHistory,
    authored_snapshot: Option<RgeProject>,
    drag_start_scene: Option<Scene>,
    drag_raw_world_pos: Option<[f32; 2]>,
}

impl EditorSession {
    pub fn new() -> Self {
        Self {
            play_mode: false,
            selected_entity_id: None,
            grid_snap_px: 0.0,
            dirty: false,
            history: EditorHistory::default(),
            authored_snapshot: None,
            drag_start_scene: None,
            drag_raw_world_pos: None,
        }
    }

    pub fn reset_for_loaded_project(&mut self, world: &mut WorldState) {
        self.play_mode = false;
        self.authored_snapshot = None;
        self.drag_start_scene = None;
        self.drag_raw_world_pos = None;
        self.dirty = false;
        self.history.clear();
        self.selected_entity_id = world
            .active_scene()
            .and_then(|s| s.entities.first())
            .map(|e| e.id.clone());
        self.sync_world_flags(world);
    }

    fn sync_world_flags(&self, world: &mut WorldState) {
        world.play_mode = self.play_mode;
        world.selected_entity_id = if self.play_mode {
            None
        } else {
            self.selected_entity_id.clone()
        };
    }

    /// Rebuilds the physics world so debug colliders and Play mode match authored edits.
    fn rebuild_physics_from_active_scene(world: &mut WorldState) {
        if let Some(scene) = world.project.scenes.get(&world.active_scene_path) {
            world.physics = PhysicsWorld::from_scene(&world.project.project, scene);
        }
    }

    /// Selects an entity by ID (empty string clears selection).
    pub fn select_entity(&mut self, world: &mut WorldState, entity_id: Option<String>) {
        self.selected_entity_id = entity_id.filter(|id| {
            !id.is_empty()
                && world
                    .active_scene()
                    .map(|s| s.entities.iter().any(|e| e.id == *id))
                    .unwrap_or(false)
        });
        self.drag_start_scene = None;
        self.drag_raw_world_pos = None;
        self.sync_world_flags(world);
    }

    /// Picks the topmost entity whose visual/collider bounds contain `(screen_x, screen_y)`.
    pub fn pick_entity_at_screen(
        &mut self,
        world: &mut WorldState,
        screen_x: f32,
        screen_y: f32,
    ) -> Option<String> {
        if self.play_mode {
            return None;
        }
        let world_pt = world.camera.screen_to_world([screen_x, screen_y]);
        let transforms = world.resolve_world_transforms();
        let scene = world.active_scene()?;

        // Pick highest z_index (and later in entity list as tie-breaker).
        let mut best: Option<(i32, usize, String)> = None;
        let min_pick_half = (18.0 / world.camera.zoom.max(0.25)).max(12.0);

        for (idx, entity) in scene.entities.iter().enumerate() {
            let Some(wt) = transforms.get(&entity.id) else {
                continue;
            };
            let (half_w, half_h) = entity_half_extents(entity, wt.scale);
            let hw = half_w.max(min_pick_half);
            let hh = half_h.max(min_pick_half);

            let dx = world_pt[0] - wt.position[0];
            let dy = world_pt[1] - wt.position[1];
            let (sin, cos) = (-wt.rotation_rad).sin_cos();
            let local_x = dx * cos - dy * sin;
            let local_y = dx * sin + dy * cos;

            if local_x.abs() <= hw && local_y.abs() <= hh {
                let z = entity.sprite.as_ref().map(|s| s.z_index).unwrap_or(0);
                let replace = match &best {
                    None => true,
                    Some((bz, bidx, _)) => (z, idx) >= (*bz, *bidx),
                };
                if replace {
                    best = Some((z, idx, entity.id.clone()));
                }
            }
        }

        let picked = best.map(|(_, _, id)| id);
        self.selected_entity_id = picked.clone();
        self.drag_start_scene = None;
        self.drag_raw_world_pos = None;
        self.sync_world_flags(world);
        picked
    }

    /// Translates the selected entity by screen-pixel delta `(dx_px, dy_px)` in Edit Mode.
    pub fn drag_selected_screen(&mut self, world: &mut WorldState, dx_px: f32, dy_px: f32) -> bool {
        if self.play_mode || !dx_px.is_finite() || !dy_px.is_finite() {
            return false;
        }
        let Some(selected_id) = self.selected_entity_id.clone() else {
            return false;
        };

        let zoom = world.camera.zoom.max(0.1);
        let dx_world = dx_px / zoom;
        // Screen Y points down; world Y points up.
        let dy_world = -dy_px / zoom;

        if self.drag_start_scene.is_none() {
            if let Some(scene) = world.active_scene() {
                self.drag_start_scene = Some(scene.clone());
                self.drag_raw_world_pos = scene
                    .entities
                    .iter()
                    .find(|e| e.id == selected_id)
                    .map(|e| e.transform.position);
            }
        }

        let Some(raw_pos) = self.drag_raw_world_pos.as_mut() else {
            return false;
        };
        raw_pos[0] += dx_world;
        raw_pos[1] += dy_world;

        let snapped = if self.grid_snap_px > 0.0 {
            [
                (raw_pos[0] / self.grid_snap_px).round() * self.grid_snap_px,
                (raw_pos[1] / self.grid_snap_px).round() * self.grid_snap_px,
            ]
        } else {
            *raw_pos
        };

        let mut moved = false;
        if let Some(scene) = world.active_scene_mut() {
            if let Some(entity) = scene.entities.iter_mut().find(|e| e.id == selected_id) {
                entity.transform.position = snapped;
                moved = true;
            }
        }
        if moved {
            self.dirty = true;
            Self::rebuild_physics_from_active_scene(world);
        }
        moved
    }

    /// Commits an in-progress drag gesture as a single undoable history entry.
    pub fn commit_drag(&mut self) {
        if let Some(before) = self.drag_start_scene.take() {
            let label = self
                .selected_entity_id
                .as_deref()
                .map(|id| format!("Move {id}"))
                .unwrap_or_else(|| "Move Entity".to_string());
            self.history.push_before(label, before);
        }
        self.drag_raw_world_pos = None;
    }

    /// Creates a new entity in the active scene and selects it.
    pub fn create_entity(
        &mut self,
        world: &mut WorldState,
        name: &str,
        world_pos: [f32; 2],
        sprite_asset: Option<&str>,
    ) -> Option<String> {
        if self.play_mode {
            return None;
        }
        let scene_before = world.active_scene()?.clone();

        let next_id = generate_unique_entity_id(&scene_before, name);
        let default_asset = sprite_asset
            .filter(|p| !p.is_empty())
            .map(str::to_string)
            .or_else(|| {
                world
                    .project
                    .assets
                    .keys()
                    .find(|k| {
                        let low = k.to_ascii_lowercase();
                        low.ends_with(".png") || low.ends_with(".jpg") || low.ends_with(".webp")
                    })
                    .cloned()
            });

        let default_layer = scene_before
            .render_layers
            .first()
            .cloned()
            .unwrap_or_else(|| "main".to_string());

        let pos = if self.grid_snap_px > 0.0 {
            [
                (world_pos[0] / self.grid_snap_px).round() * self.grid_snap_px,
                (world_pos[1] / self.grid_snap_px).round() * self.grid_snap_px,
            ]
        } else {
            world_pos
        };

        let sprite = default_asset.map(|asset_path| Sprite {
            asset_path,
            size: [48.0, 48.0],
            tint: Some([1.0, 1.0, 1.0, 1.0]),
            layer: default_layer,
            z_index: 0,
            flip_x: false,
            flip_y: false,
            animation: None,
        });

        let entity = Entity {
            id: next_id.clone(),
            name: if name.trim().is_empty() {
                next_id.clone()
            } else {
                name.trim().to_string()
            },
            parent_id: None,
            active: true,
            tags: Vec::new(),
            transform: Transform {
                position: pos,
                rotation_deg: 0.0,
                scale: [1.0, 1.0],
            },
            sprite,
            physics: None,
            audio_sources: Vec::new(),
            scripts: Vec::new(),
        };

        self.history
            .push_before(format!("Create {}", entity.name), scene_before);
        world.active_scene_mut()?.entities.push(entity);
        self.selected_entity_id = Some(next_id.clone());
        self.dirty = true;
        Self::rebuild_physics_from_active_scene(world);
        self.sync_world_flags(world);
        Some(next_id)
    }

    /// Duplicates an existing entity with a slight world-space offset.
    pub fn duplicate_entity(&mut self, world: &mut WorldState, entity_id: &str) -> Option<String> {
        if self.play_mode {
            return None;
        }
        let scene_before = world.active_scene()?.clone();
        let source = scene_before
            .entities
            .iter()
            .find(|e| e.id == entity_id)?
            .clone();

        let new_id = generate_unique_entity_id(&scene_before, &source.name);
        let mut copy = source;
        copy.id = new_id.clone();
        copy.name = format!("{} Copy", copy.name);
        copy.transform.position[0] += 32.0;
        copy.transform.position[1] += 32.0;

        self.history
            .push_before(format!("Duplicate {entity_id}"), scene_before);
        world.active_scene_mut()?.entities.push(copy);
        self.selected_entity_id = Some(new_id.clone());
        self.dirty = true;
        Self::rebuild_physics_from_active_scene(world);
        self.sync_world_flags(world);
        Some(new_id)
    }

    /// Deletes an entity by ID and clears any child `parent_id` references pointing to it.
    pub fn delete_entity(&mut self, world: &mut WorldState, entity_id: &str) -> bool {
        if self.play_mode {
            return false;
        }
        let Some(scene_before) = world.active_scene().cloned() else {
            return false;
        };
        if !scene_before.entities.iter().any(|e| e.id == entity_id) {
            return false;
        }

        self.history
            .push_before(format!("Delete {entity_id}"), scene_before);
        if let Some(scene) = world.active_scene_mut() {
            scene.entities.retain(|e| e.id != entity_id);
            for child in &mut scene.entities {
                if child.parent_id.as_deref() == Some(entity_id) {
                    child.parent_id = None;
                }
            }
        }
        if self.selected_entity_id.as_deref() == Some(entity_id) {
            self.selected_entity_id = world
                .active_scene()
                .and_then(|s| s.entities.first())
                .map(|e| e.id.clone());
        }
        self.dirty = true;
        Self::rebuild_physics_from_active_scene(world);
        self.sync_world_flags(world);
        true
    }

    /// Applies an Inspector `EntityPatch` with undo recording and physics sync.
    pub fn update_entity(
        &mut self,
        world: &mut WorldState,
        entity_id: &str,
        patch: EntityPatch,
    ) -> Result<(), String> {
        if self.play_mode {
            return Err("Stop Play mode before editing entities".to_string());
        }
        let scene_before = world
            .active_scene()
            .cloned()
            .ok_or_else(|| "no active scene".to_string())?;
        if !scene_before.entities.iter().any(|e| e.id == entity_id) {
            return Err(format!("entity `{entity_id}` not found"));
        }

        let default_layer = scene_before
            .render_layers
            .first()
            .cloned()
            .unwrap_or_else(|| "main".to_string());
        let first_sprite_asset = world
            .project
            .assets
            .keys()
            .find(|k| {
                let low = k.to_ascii_lowercase();
                low.ends_with(".png") || low.ends_with(".jpg") || low.ends_with(".webp")
            })
            .cloned();

        let scene = world
            .active_scene_mut()
            .ok_or_else(|| "no active scene".to_string())?;
        let entity = scene
            .entities
            .iter_mut()
            .find(|e| e.id == entity_id)
            .ok_or_else(|| format!("entity `{entity_id}` not found"))?;

        if let Some(name) = patch.name {
            let trimmed = name.trim();
            if !trimmed.is_empty() {
                entity.name = trimmed.to_string();
            }
        }
        if let Some(parent_id) = patch.parent_id {
            let trimmed = parent_id.trim();
            if trimmed.is_empty() {
                entity.parent_id = None;
            } else if trimmed != entity_id && scene_before.entities.iter().any(|e| e.id == trimmed)
            {
                entity.parent_id = Some(trimmed.to_string());
            }
        }
        if let Some(active) = patch.active {
            entity.active = active;
        }
        if let Some(tags) = patch.tags {
            entity.tags = tags;
        }
        if let Some(pos) = patch.position {
            if pos[0].is_finite() && pos[1].is_finite() {
                entity.transform.position = pos;
            }
        }
        if let Some(rot) = patch.rotation_deg {
            if rot.is_finite() {
                entity.transform.rotation_deg = rot;
            }
        }
        if let Some(scale) = patch.scale {
            if scale[0].is_finite() && scale[1].is_finite() {
                entity.transform.scale = [scale[0].max(0.05), scale[1].max(0.05)];
            }
        }

        if patch.remove_sprite == Some(true) {
            entity.sprite = None;
        } else if patch.sprite_asset_path.is_some()
            || patch.sprite_size.is_some()
            || patch.sprite_tint.is_some()
            || patch.sprite_z_index.is_some()
            || patch.sprite_flip_x.is_some()
            || patch.sprite_flip_y.is_some()
            || patch.sprite_animation.is_some()
            || patch.clear_sprite_animation == Some(true)
        {
            let sprite = entity.sprite.get_or_insert_with(|| Sprite {
                asset_path: patch
                    .sprite_asset_path
                    .clone()
                    .or(first_sprite_asset)
                    .unwrap_or_else(|| "assets/sprites/placeholder.png".to_string()),
                size: [48.0, 48.0],
                tint: Some([1.0, 1.0, 1.0, 1.0]),
                layer: default_layer,
                z_index: 0,
                flip_x: false,
                flip_y: false,
                animation: None,
            });
            if let Some(asset_path) = patch.sprite_asset_path {
                sprite.asset_path = asset_path;
            }
            if let Some(size) = patch.sprite_size {
                if size[0].is_finite() && size[1].is_finite() {
                    sprite.size = [size[0].max(1.0), size[1].max(1.0)];
                }
            }
            if let Some(tint) = patch.sprite_tint {
                sprite.tint = Some(tint);
            }
            if let Some(z) = patch.sprite_z_index {
                sprite.z_index = z;
            }
            if let Some(fx) = patch.sprite_flip_x {
                sprite.flip_x = fx;
            }
            if let Some(fy) = patch.sprite_flip_y {
                sprite.flip_y = fy;
            }
            if patch.clear_sprite_animation == Some(true) {
                sprite.animation = None;
            } else if let Some(anim) = patch.sprite_animation {
                sprite.animation = Some(anim);
            }
        }

        if patch.remove_physics == Some(true) {
            entity.physics = None;
        } else if patch.physics_body_type.is_some()
            || patch.physics_fixed_rotation.is_some()
            || patch.physics_gravity_scale.is_some()
            || patch.physics_is_sensor.is_some()
        {
            let default_half = entity
                .sprite
                .as_ref()
                .map(|s| [s.size[0] * 0.5, s.size[1] * 0.5])
                .unwrap_or([24.0, 24.0]);
            let phys = entity.physics.get_or_insert_with(|| Physics {
                body_type: patch.physics_body_type.unwrap_or(BodyType::Dynamic),
                fixed_rotation: true,
                gravity_scale: Some(1.0),
                linear_damping: Some(0.0),
                collider: Collider {
                    shape: ColliderShape::Box {
                        half_extents: default_half,
                    },
                    offset: None,
                    is_sensor: false,
                    friction: Some(0.5),
                    restitution: Some(0.0),
                    density: Some(1.0),
                    layer_bit: 1,
                    mask_bits: 0xFFFF,
                },
            });
            if let Some(bt) = patch.physics_body_type {
                phys.body_type = bt;
            }
            if let Some(fr) = patch.physics_fixed_rotation {
                phys.fixed_rotation = fr;
            }
            if let Some(gs) = patch.physics_gravity_scale {
                if gs.is_finite() {
                    phys.gravity_scale = Some(gs);
                }
            }
            if let Some(is_sensor) = patch.physics_is_sensor {
                phys.collider.is_sensor = is_sensor;
            }
        }

        if let Some(script_path) = patch.attach_script_path {
            if !entity.scripts.iter().any(|s| s.path == script_path) {
                entity.scripts.push(ScriptAttachment {
                    path: script_path,
                    enabled: true,
                    properties: BTreeMap::new(),
                });
            }
        }
        if let Some(script_path) = patch.detach_script_path {
            entity.scripts.retain(|s| s.path != script_path);
        }

        self.history
            .push_before(format!("Edit {}", entity.name), scene_before);
        self.dirty = true;
        Self::rebuild_physics_from_active_scene(world);
        Ok(())
    }

    pub fn undo(&mut self, world: &mut WorldState) -> bool {
        if self.play_mode {
            return false;
        }
        let Some(current) = world.active_scene().cloned() else {
            return false;
        };
        let Some((_label, prev_scene)) = self.history.undo(&current) else {
            return false;
        };
        if let Some(scene) = world.active_scene_mut() {
            *scene = prev_scene;
        }
        self.dirty = true;
        Self::rebuild_physics_from_active_scene(world);
        // Ensure selection still exists after undo.
        if let Some(sel) = self.selected_entity_id.clone() {
            self.select_entity(world, Some(sel));
        }
        true
    }

    pub fn redo(&mut self, world: &mut WorldState) -> bool {
        if self.play_mode {
            return false;
        }
        let Some(current) = world.active_scene().cloned() else {
            return false;
        };
        let Some((_label, next_scene)) = self.history.redo(&current) else {
            return false;
        };
        if let Some(scene) = world.active_scene_mut() {
            *scene = next_scene;
        }
        self.dirty = true;
        Self::rebuild_physics_from_active_scene(world);
        if let Some(sel) = self.selected_entity_id.clone() {
            self.select_entity(world, Some(sel));
        }
        true
    }

    /// Snapshots the authored project and starts live physics + Rhai script simulation.
    pub fn enter_play_mode(&mut self, world: &mut WorldState) -> bool {
        if self.play_mode {
            return true;
        }
        self.commit_drag();
        self.authored_snapshot = Some(world.project.clone());
        let camera_viewport = world.camera.viewport_size;
        let show_debug = world.show_physics_debug;

        if let Ok(mut fresh) = WorldState::from_project(world.project.clone()) {
            fresh
                .camera
                .set_viewport_size(camera_viewport[0], camera_viewport[1]);
            fresh.show_physics_debug = show_debug;
            fresh.play_mode = true;
            fresh.selected_entity_id = None;
            *world = fresh;
            self.play_mode = true;
            true
        } else {
            self.authored_snapshot = None;
            false
        }
    }

    /// Restores the pre-Play authored project snapshot and returns to paused Edit Mode.
    pub fn exit_play_mode(&mut self, world: &mut WorldState) -> bool {
        if !self.play_mode {
            return true;
        }
        let camera_viewport = world.camera.viewport_size;
        let show_debug = world.show_physics_debug;
        if let Some(snapshot) = self.authored_snapshot.take() {
            if let Ok(mut restored) = WorldState::from_project(snapshot) {
                restored
                    .camera
                    .set_viewport_size(camera_viewport[0], camera_viewport[1]);
                restored.show_physics_debug = show_debug;
                restored.play_mode = false;
                *world = restored;
            }
        }
        self.play_mode = false;
        self.sync_world_flags(world);
        true
    }

    /// Imports an asset (PNG/WAV/etc.) or Rhai script into the in-memory project archive.
    pub fn import_asset_bytes(
        &mut self,
        world: &mut WorldState,
        path: &str,
        bytes: Vec<u8>,
    ) -> Result<String, String> {
        if self.play_mode {
            return Err("Stop Play mode before importing assets".to_string());
        }
        validate_entry_path(path).map_err(|e| e.to_string())?;
        if path.starts_with("scripts/") && path.ends_with(".rhai") {
            let source =
                String::from_utf8(bytes).map_err(|_| "script must be valid UTF-8".to_string())?;
            world.project.scripts.insert(path.to_string(), source);
            let mut engine = ScriptEngine::new(SandboxLimits::runtime());
            engine.load_scripts(&world.project.scripts);
            world.scripts = engine;
        } else if path.starts_with("assets/") {
            if path.to_ascii_lowercase().ends_with(".wav") {
                let _ = world.audio.register_wav_bytes(path, &bytes);
            }
            world.project.assets.insert(path.to_string(), bytes);
        } else {
            return Err("imported path must start with `assets/` or `scripts/`".to_string());
        }
        self.dirty = true;
        Ok(path.to_string())
    }

    /// Removes an imported asset from the in-memory project archive and clears dangling sprite refs.
    pub fn remove_asset(&mut self, world: &mut WorldState, path: &str) -> Result<(), String> {
        if self.play_mode {
            return Err("Stop Play mode before removing assets".to_string());
        }
        validate_entry_path(path).map_err(|e| e.to_string())?;
        if !path.starts_with("assets/") {
            return Err("only paths under `assets/` can be removed".to_string());
        }
        if world.project.assets.remove(path).is_none() {
            return Err(format!("asset `{path}` not found"));
        }
        for scene in world.project.scenes.values_mut() {
            for entity in &mut scene.entities {
                if let Some(sprite) = &entity.sprite {
                    if sprite.asset_path == path {
                        entity.sprite = None;
                    }
                }
            }
        }
        self.dirty = true;
        Ok(())
    }

    /// Returns raw bytes for an asset stored in the in-memory project archive.
    pub fn asset_bytes<'a>(&self, world: &'a WorldState, path: &str) -> Option<&'a [u8]> {
        world.project.assets.get(path).map(|b| b.as_slice())
    }

    /// Updates a `.rhai` script's source, recompiles immediately, and returns any diagnostics.
    pub fn update_script_source(
        &mut self,
        world: &mut WorldState,
        path: &str,
        source: String,
    ) -> Result<Vec<String>, String> {
        if self.play_mode {
            return Err("Stop Play mode before editing scripts".to_string());
        }
        validate_entry_path(path).map_err(|e| e.to_string())?;
        if !path.starts_with("scripts/") || !path.ends_with(".rhai") {
            return Err("script path must be `scripts/*.rhai`".to_string());
        }
        world.project.scripts.insert(path.to_string(), source);
        let mut engine = ScriptEngine::new(SandboxLimits::runtime());
        engine.load_scripts(&world.project.scripts);
        let errors: Vec<String> = engine
            .diagnostics()
            .iter()
            .filter(|d| d.script_path == path)
            .map(|d| d.message.clone())
            .collect();
        world.scripts = engine;
        self.dirty = true;
        Ok(errors)
    }

    /// Serializes the authored project (never mid-Play transient physics state) to valid `.rge` bytes.
    pub fn export_project_bytes(&mut self, world: &mut WorldState) -> Result<Vec<u8>, String> {
        let mut to_save = if let Some(snapshot) = &self.authored_snapshot {
            snapshot.clone()
        } else {
            world.project.clone()
        };
        let bytes = RgeArchive::write_to_bytes(&mut to_save).map_err(|e| e.to_string())?;
        self.dirty = false;
        Ok(bytes)
    }

    pub fn state_summary_json(&self, world: &WorldState) -> String {
        let (scene_name, entities) = match world.active_scene() {
            Some(scene) => (
                scene.name.clone(),
                scene
                    .entities
                    .iter()
                    .map(|e| EntitySummary {
                        id: e.id.clone(),
                        name: e.name.clone(),
                        parent_id: e.parent_id.clone(),
                        active: e.active,
                        position: e.transform.position,
                        z_index: e.sprite.as_ref().map(|s| s.z_index).unwrap_or(0),
                        has_sprite: e.sprite.is_some(),
                        has_physics: e.physics.is_some(),
                        script_count: e.scripts.len(),
                    })
                    .collect(),
            ),
            None => (String::new(), Vec::new()),
        };

        let snapshot = EditorStateSnapshot {
            project_name: world.project.project.name.clone(),
            active_scene_path: world.active_scene_path.clone(),
            active_scene_name: scene_name,
            play_mode: self.play_mode,
            selected_entity_id: self.selected_entity_id.clone(),
            grid_snap_px: self.grid_snap_px,
            dirty: self.dirty,
            can_undo: self.history.can_undo(),
            can_redo: self.history.can_redo(),
            undo_label: self.history.last_undo_label().map(str::to_string),
            redo_label: self.history.last_redo_label().map(str::to_string),
            entities,
        };
        serde_json::to_string(&snapshot).unwrap_or_else(|_| "{}".to_string())
    }

    pub fn entity_detail_json(&self, world: &WorldState, entity_id: &str) -> String {
        let Some(entity) = world
            .active_scene()
            .and_then(|s| s.entities.iter().find(|e| e.id == entity_id))
        else {
            return "null".to_string();
        };
        serde_json::to_string(entity).unwrap_or_else(|_| "null".to_string())
    }

    pub fn assets_summary_json(&self, world: &WorldState) -> String {
        let assets: Vec<serde_json::Value> = world
            .project
            .assets
            .iter()
            .map(|(path, bytes)| {
                let kind = if path.to_ascii_lowercase().ends_with(".wav")
                    || path.to_ascii_lowercase().ends_with(".ogg")
                {
                    "audio"
                } else {
                    "sprite"
                };
                serde_json::json!({
                    "path": path,
                    "kind": kind,
                    "size_bytes": bytes.len(),
                })
            })
            .collect();
        let scripts: Vec<serde_json::Value> = world
            .project
            .scripts
            .iter()
            .map(|(path, source)| {
                serde_json::json!({
                    "path": path,
                    "source": source,
                })
            })
            .collect();
        let scenes: Vec<&String> = world.project.scenes.keys().collect();
        serde_json::json!({
            "assets": assets,
            "scripts": scripts,
            "scenes": scenes,
        })
        .to_string()
    }
}

fn entity_half_extents(entity: &Entity, world_scale: [f32; 2]) -> (f32, f32) {
    if let Some(sprite) = &entity.sprite {
        return (
            sprite.size[0] * 0.5 * world_scale[0].abs(),
            sprite.size[1] * 0.5 * world_scale[1].abs(),
        );
    }
    if let Some(phys) = &entity.physics {
        return match phys.collider.shape {
            ColliderShape::Box { half_extents } => (half_extents[0], half_extents[1]),
            ColliderShape::Circle { radius } => (radius, radius),
            ColliderShape::Capsule {
                half_height,
                radius,
            } => (radius, half_height + radius),
        };
    }
    (24.0, 24.0)
}

fn generate_unique_entity_id(scene: &Scene, base_name: &str) -> String {
    let slug: String = base_name
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() {
                c.to_ascii_lowercase()
            } else {
                '_'
            }
        })
        .collect();
    let trimmed = slug.trim_matches('_');
    let prefix = if trimmed.is_empty() {
        "ent".to_string()
    } else if trimmed.starts_with("ent_") {
        trimmed.to_string()
    } else {
        format!("ent_{trimmed}")
    };

    let mut counter = 1u32;
    loop {
        let candidate = if counter == 1 && !scene.entities.iter().any(|e| e.id == prefix) {
            prefix.clone()
        } else {
            format!("{prefix}_{counter}")
        };
        if !scene.entities.iter().any(|e| e.id == candidate) {
            return candidate;
        }
        counter += 1;
    }
}
