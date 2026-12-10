use serde::{Deserialize, Serialize};

/// Deterministic headless test fixture matching `schemas/rgetest.v1.schema.json`.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct RgeTest {
    pub test_id: String,
    pub scene: String,
    pub fixed_dt_hz: u32,
    pub max_ticks: u32,
    pub steps: Vec<TestStep>,
    pub assertions: Vec<TestAssertion>,
}

/// Scheduled virtual input step at a deterministic simulation tick.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct TestStep {
    pub at_tick: u32,
    pub input: TestInput,
}

/// Input action and state transition.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct TestInput {
    pub action: String,
    pub state: InputState,
}

/// Virtual input button state.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum InputState {
    Press,
    Release,
    Hold,
}

/// Deterministic test assertion.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum TestAssertion {
    NoScriptErrors,
    EntityMovedBeyond {
        entity_id: String,
        axis: String,
        min_value: f32,
    },
    TriggerOccurred {
        #[serde(default)]
        entity_id: Option<String>,
        #[serde(default)]
        other_entity_id: Option<String>,
    },
    CollisionOccurred {
        #[serde(default)]
        entity_a: Option<String>,
        #[serde(default)]
        entity_b: Option<String>,
    },
    EntityDestroyed {
        entity_id: String,
    },
    SceneLoaded {
        scene: String,
    },
}
