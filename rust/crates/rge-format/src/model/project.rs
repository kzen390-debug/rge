use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

/// Screen orientation matching `schemas/project.v1.schema.json`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Orientation {
    Landscape,
    Portrait,
}

/// Virtual viewport resolution in logical pixels.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct VirtualResolution {
    pub width: u32,
    pub height: u32,
}

/// Mapping from an input action name to a virtual control identifier.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct InputActionConfig {
    pub virtual_control: String,
}

/// Project configuration matching `schemas/project.v1.schema.json`.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ProjectConfig {
    pub schema_version: u32,
    pub name: String,
    pub starting_scene: String,
    pub orientation: Orientation,
    pub virtual_resolution: VirtualResolution,
    pub coordinate_system: String,
    pub pixels_per_meter: f32,
    pub default_gravity: [f32; 2],
    pub fixed_timestep_hz: u32,
    pub collision_layers: BTreeMap<String, String>,
    pub input_actions: BTreeMap<String, InputActionConfig>,
}
