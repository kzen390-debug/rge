use rge_scripting::InputSnapshot;
use std::collections::BTreeSet;

/// Tracks virtual action states and pointer world position across fixed ticks.
#[derive(Debug, Default, Clone)]
pub struct InputManager {
    pressed: BTreeSet<String>,
    just_pressed: BTreeSet<String>,
    just_released: BTreeSet<String>,
    pointer_world_pos: [f32; 2],
}

impl InputManager {
    pub fn new() -> Self {
        Self::default()
    }

    /// Updates an action's pressed state, recording edge transitions for the current tick.
    pub fn set_action_pressed(&mut self, action: impl Into<String>, is_pressed: bool) {
        let name = action.into();
        if is_pressed {
            if self.pressed.insert(name.clone()) {
                self.just_pressed.insert(name);
            }
        } else if self.pressed.remove(&name) {
            self.just_released.insert(name);
        }
    }

    pub fn set_pointer_world_pos(&mut self, pos: [f32; 2]) {
        self.pointer_world_pos = pos;
    }

    pub fn is_pressed(&self, action: &str) -> bool {
        self.pressed.contains(action)
    }

    pub fn just_pressed(&self, action: &str) -> bool {
        self.just_pressed.contains(action)
    }

    pub fn just_released(&self, action: &str) -> bool {
        self.just_released.contains(action)
    }

    pub fn snapshot(&self) -> InputSnapshot {
        InputSnapshot {
            pressed: self.pressed.clone(),
            just_pressed: self.just_pressed.clone(),
            just_released: self.just_released.clone(),
            pointer_world_pos: self.pointer_world_pos,
        }
    }

    /// Clears single-tick edge states (`just_pressed`, `just_released`) at the end of a fixed tick.
    pub fn end_tick(&mut self) {
        self.just_pressed.clear();
        self.just_released.clear();
    }

    /// Resets all input state (e.g., when switching scenes or pausing).
    pub fn clear(&mut self) {
        self.pressed.clear();
        self.just_pressed.clear();
        self.just_released.clear();
    }
}
