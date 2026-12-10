use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

/// Scene document matching `schemas/scene.v1.schema.json`.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Scene {
    pub schema_version: u32,
    pub scene_id: String,
    pub name: String,
    #[serde(default)]
    pub gravity_override: Option<[f32; 2]>,
    pub background_color: [f32; 4],
    pub camera: Camera,
    pub render_layers: Vec<String>,
    pub entities: Vec<Entity>,
}

/// 2D camera configuration.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Camera {
    pub position: [f32; 2],
    pub zoom: f32,
    #[serde(default)]
    pub follow_entity_id: Option<String>,
    #[serde(default)]
    pub follow_smoothing: Option<f32>,
    #[serde(default)]
    pub bounds: Option<CameraBounds>,
}

/// Optional world-space camera clamping bounds.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct CameraBounds {
    pub min: [f32; 2],
    pub max: [f32; 2],
}

/// Scene entity with component attachments.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Entity {
    pub id: String,
    pub name: String,
    #[serde(default)]
    pub parent_id: Option<String>,
    pub active: bool,
    pub tags: Vec<String>,
    pub transform: Transform,
    #[serde(default)]
    pub sprite: Option<Sprite>,
    #[serde(default)]
    pub physics: Option<Physics>,
    #[serde(default)]
    pub audio_sources: Vec<AudioSource>,
    #[serde(default)]
    pub scripts: Vec<ScriptAttachment>,
}

/// 2D transform component in world/local space.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Transform {
    pub position: [f32; 2],
    pub rotation_deg: f32,
    pub scale: [f32; 2],
}

/// Sprite rendering component.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Sprite {
    pub asset_path: String,
    pub size: [f32; 2],
    #[serde(default)]
    pub tint: Option<[f32; 4]>,
    pub layer: String,
    pub z_index: i32,
    #[serde(default)]
    pub flip_x: bool,
    #[serde(default)]
    pub flip_y: bool,
    #[serde(default)]
    pub animation: Option<serde_json::Value>,
}

/// Rapier2D rigid body type.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum BodyType {
    Static,
    Dynamic,
    Kinematic,
}

/// Physics body and collider configuration.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Physics {
    pub body_type: BodyType,
    #[serde(default)]
    pub fixed_rotation: bool,
    #[serde(default)]
    pub gravity_scale: Option<f32>,
    #[serde(default)]
    pub linear_damping: Option<f32>,
    pub collider: Collider,
}

/// Collider geometry and collision filtering.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Collider {
    pub shape: ColliderShape,
    #[serde(default)]
    pub offset: Option<[f32; 2]>,
    pub is_sensor: bool,
    #[serde(default)]
    pub friction: Option<f32>,
    #[serde(default)]
    pub restitution: Option<f32>,
    #[serde(default)]
    pub density: Option<f32>,
    pub layer_bit: u16,
    pub mask_bits: u16,
}

/// Supported 2D collider shapes.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum ColliderShape {
    Box { half_extents: [f32; 2] },
    Circle { radius: f32 },
    Capsule { half_height: f32, radius: f32 },
}

/// Entity audio source attachment.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct AudioSource {
    pub asset_path: String,
    #[serde(default)]
    pub volume: Option<f32>,
    #[serde(default)]
    pub looping: bool,
    #[serde(default)]
    pub autoplay: bool,
}

/// Rhai script attachment on an entity.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ScriptAttachment {
    pub path: String,
    pub enabled: bool,
    #[serde(default)]
    pub properties: BTreeMap<String, serde_json::Value>,
}
