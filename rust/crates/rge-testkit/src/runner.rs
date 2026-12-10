use rge_core::WorldState;
use rge_format::model::{InputState, RgeTest, TestAssertion, TestStep};
use rge_format::RgeProject;
use rge_physics::PhysicsEvent;
use rge_renderer::OffscreenRenderer;
use rge_scripting::SandboxLimits;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, BTreeSet, HashMap};
use std::time::Instant;

/// Execution options for headless deterministic test runs.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct TestRunConfig {
    /// When true, renders the final tick frame via `OffscreenRenderer` and attaches PNG bytes.
    pub capture_final_frame: bool,
    /// Optional override for captured frame width (defaults to project virtual resolution width).
    pub frame_width: Option<u32>,
    /// Optional override for captured frame height (defaults to project virtual resolution height).
    pub frame_height: Option<u32>,
}

/// Overall pass/fail/error status of a test case or suite.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum RunStatus {
    Passed,
    Failed,
    Error,
}

/// Outcome of evaluating a single `TestAssertion`.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct AssertionOutcome {
    pub assertion_type: String,
    pub passed: bool,
    pub detail: String,
}

/// Structured report for a single deterministic `.rgetest.json` execution.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TestCaseReport {
    pub test_id: String,
    pub test_path: String,
    pub scene: String,
    pub status: RunStatus,
    pub ticks_executed: u32,
    pub fixed_dt_hz: u32,
    pub duration_ms: u64,
    /// Deterministic SHA-256 fingerprint of final scene + sorted entity transforms.
    pub state_hash: String,
    pub final_scene: String,
    pub script_errors: Vec<String>,
    pub script_logs: Vec<String>,
    pub collision_count: usize,
    pub trigger_count: usize,
    pub assertions: Vec<AssertionOutcome>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
    /// Optional captured offscreen PNG bytes (omitted from JSON serialization).
    #[serde(skip)]
    pub final_frame_png: Option<Vec<u8>>,
}

/// Aggregated report for running all (or filtered) tests in a `.rge` project.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TestSuiteReport {
    pub project_name: String,
    pub status: RunStatus,
    pub total: usize,
    pub passed: usize,
    pub failed: usize,
    pub errored: usize,
    pub duration_ms: u64,
    pub results: Vec<TestCaseReport>,
}

/// Executes all `.rgetest.json` tests inside `project` (optionally filtered by substring match on
/// `test_id` or archive path) in deterministic sorted order.
pub fn run_project_suite(
    project: &RgeProject,
    filter: Option<&str>,
    config: &TestRunConfig,
) -> TestSuiteReport {
    let suite_start = Instant::now();
    let mut results = Vec::new();

    for (test_path, test_spec) in &project.tests {
        if let Some(pat) = filter {
            if !pat.is_empty() && !test_spec.test_id.contains(pat) && !test_path.contains(pat) {
                continue;
            }
        }
        results.push(run_test(project, test_path, test_spec, config));
    }

    let passed = results
        .iter()
        .filter(|r| r.status == RunStatus::Passed)
        .count();
    let failed = results
        .iter()
        .filter(|r| r.status == RunStatus::Failed)
        .count();
    let errored = results
        .iter()
        .filter(|r| r.status == RunStatus::Error)
        .count();
    let total = results.len();

    let status = if errored > 0 {
        RunStatus::Error
    } else if failed > 0 {
        RunStatus::Failed
    } else {
        RunStatus::Passed
    };

    TestSuiteReport {
        project_name: project.project.name.clone(),
        status,
        total,
        passed,
        failed,
        errored,
        duration_ms: suite_start.elapsed().as_millis() as u64,
        results,
    }
}

/// Executes a single deterministic gameplay test against an isolated clone of `project`.
pub fn run_test(
    project: &RgeProject,
    test_path: &str,
    test: &RgeTest,
    config: &TestRunConfig,
) -> TestCaseReport {
    let started = Instant::now();

    let mut world =
        match WorldState::from_project_with_limits(project.clone(), SandboxLimits::headless_test())
        {
            Ok(w) => w,
            Err(err) => {
                return error_report(test_path, test, started, err.to_string());
            }
        };

    if let Err(err) = world.switch_scene(&test.scene) {
        return error_report(test_path, test, started, err.to_string());
    }
    world.set_fixed_dt_hz(test.fixed_dt_hz);
    world.play_mode = true;

    // Group input steps by tick for O(1) lookup during simulation.
    let mut steps_by_tick: BTreeMap<u32, Vec<&TestStep>> = BTreeMap::new();
    for step in &test.steps {
        steps_by_tick.entry(step.at_tick).or_default().push(step);
    }

    let mut loaded_scenes: BTreeSet<String> = BTreeSet::new();
    loaded_scenes.insert(world.active_scene_path.clone());

    let mut collisions: Vec<(String, String)> = Vec::new();
    let mut triggers: Vec<(String, String)> = Vec::new();
    let mut destroyed_entities: BTreeSet<String> = BTreeSet::new();
    let mut entity_peaks: HashMap<String, [f32; 2]> = HashMap::new();
    let mut entity_finals: HashMap<String, [f32; 2]> = HashMap::new();

    // Track known entities per active scene to detect removals accurately across scene switches.
    let mut current_scene = world.active_scene_path.clone();
    let mut seen_in_scene: BTreeSet<String> = snapshot_entity_ids(&world);
    record_entity_positions(&world, &mut entity_peaks, &mut entity_finals);

    for tick in 0..test.max_ticks {
        if let Some(tick_steps) = steps_by_tick.get(&tick) {
            for step in tick_steps {
                match step.input.state {
                    InputState::Press | InputState::Hold => {
                        world.input.set_action_pressed(&step.input.action, true);
                    }
                    InputState::Release => {
                        world.input.set_action_pressed(&step.input.action, false);
                    }
                }
            }
        }

        world.step_one_fixed_tick();

        for event in &world.last_physics_events {
            if let PhysicsEvent::CollisionStarted {
                entity_a,
                entity_b,
                is_sensor,
            } = event
            {
                if *is_sensor {
                    triggers.push((entity_a.clone(), entity_b.clone()));
                } else {
                    collisions.push((entity_a.clone(), entity_b.clone()));
                }
            }
        }

        if world.active_scene_path != current_scene {
            current_scene = world.active_scene_path.clone();
            loaded_scenes.insert(current_scene.clone());
            seen_in_scene = snapshot_entity_ids(&world);
        } else {
            let now_ids = snapshot_entity_ids(&world);
            for prev_id in &seen_in_scene {
                if !now_ids.contains(prev_id) {
                    destroyed_entities.insert(prev_id.clone());
                }
            }
            seen_in_scene.extend(now_ids);
        }

        record_entity_positions(&world, &mut entity_peaks, &mut entity_finals);
    }

    let script_errors: Vec<String> = world
        .script_diagnostics()
        .iter()
        .map(|d| format!("[{}] {}: {}", d.script_path, d.hook, d.message))
        .collect();

    let assertions: Vec<AssertionOutcome> = test
        .assertions
        .iter()
        .map(|assertion| {
            evaluate_assertion(
                assertion,
                &script_errors,
                &entity_peaks,
                &entity_finals,
                &triggers,
                &collisions,
                &destroyed_entities,
                &loaded_scenes,
            )
        })
        .collect();

    let all_passed = assertions.iter().all(|a| a.passed);
    let state_hash = compute_world_state_hash(&world);

    let final_frame_png = if config.capture_final_frame {
        let w = config
            .frame_width
            .unwrap_or(world.project.project.virtual_resolution.width)
            .max(1);
        let h = config
            .frame_height
            .unwrap_or(world.project.project.virtual_resolution.height)
            .max(1);
        OffscreenRenderer::render_png(&world, w, h).ok()
    } else {
        None
    };

    TestCaseReport {
        test_id: test.test_id.clone(),
        test_path: test_path.to_string(),
        scene: test.scene.clone(),
        status: if all_passed {
            RunStatus::Passed
        } else {
            RunStatus::Failed
        },
        ticks_executed: test.max_ticks,
        fixed_dt_hz: test.fixed_dt_hz,
        duration_ms: started.elapsed().as_millis() as u64,
        state_hash,
        final_scene: world.active_scene_path.clone(),
        script_errors,
        script_logs: world.script_logs.clone(),
        collision_count: collisions.len(),
        trigger_count: triggers.len(),
        assertions,
        error: None,
        final_frame_png,
    }
}

fn error_report(test_path: &str, test: &RgeTest, started: Instant, err: String) -> TestCaseReport {
    TestCaseReport {
        test_id: test.test_id.clone(),
        test_path: test_path.to_string(),
        scene: test.scene.clone(),
        status: RunStatus::Error,
        ticks_executed: 0,
        fixed_dt_hz: test.fixed_dt_hz,
        duration_ms: started.elapsed().as_millis() as u64,
        state_hash: String::new(),
        final_scene: String::new(),
        script_errors: Vec::new(),
        script_logs: Vec::new(),
        collision_count: 0,
        trigger_count: 0,
        assertions: Vec::new(),
        error: Some(err),
        final_frame_png: None,
    }
}

fn snapshot_entity_ids(world: &WorldState) -> BTreeSet<String> {
    world
        .active_scene()
        .map(|s| {
            s.entities
                .iter()
                .filter(|e| e.active)
                .map(|e| e.id.clone())
                .collect()
        })
        .unwrap_or_default()
}

fn record_entity_positions(
    world: &WorldState,
    peaks: &mut HashMap<String, [f32; 2]>,
    finals: &mut HashMap<String, [f32; 2]>,
) {
    let Some(scene) = world.active_scene() else {
        return;
    };
    for ent in &scene.entities {
        let pos = ent.transform.position;
        finals.insert(ent.id.clone(), pos);
        peaks
            .entry(ent.id.clone())
            .and_modify(|p| {
                if pos[0] > p[0] {
                    p[0] = pos[0];
                }
                if pos[1] > p[1] {
                    p[1] = pos[1];
                }
            })
            .or_insert(pos);
    }
}

#[allow(clippy::too_many_arguments)]
fn evaluate_assertion(
    assertion: &TestAssertion,
    script_errors: &[String],
    entity_peaks: &HashMap<String, [f32; 2]>,
    entity_finals: &HashMap<String, [f32; 2]>,
    triggers: &[(String, String)],
    collisions: &[(String, String)],
    destroyed_entities: &BTreeSet<String>,
    loaded_scenes: &BTreeSet<String>,
) -> AssertionOutcome {
    match assertion {
        TestAssertion::NoScriptErrors => {
            let passed = script_errors.is_empty();
            let detail = if passed {
                "0 script errors recorded".to_string()
            } else {
                format!(
                    "{} script error(s): {}",
                    script_errors.len(),
                    script_errors.join("; ")
                )
            };
            AssertionOutcome {
                assertion_type: "no_script_errors".to_string(),
                passed,
                detail,
            }
        }
        TestAssertion::EntityMovedBeyond {
            entity_id,
            axis,
            min_value,
        } => {
            let axis_idx = match axis.to_ascii_lowercase().as_str() {
                "x" => Some(0usize),
                "y" => Some(1usize),
                _ => None,
            };
            let Some(idx) = axis_idx else {
                return AssertionOutcome {
                    assertion_type: "entity_moved_beyond".to_string(),
                    passed: false,
                    detail: format!("invalid axis `{axis}` (expected `x` or `y`)"),
                };
            };
            match (entity_peaks.get(entity_id), entity_finals.get(entity_id)) {
                (Some(peak), Some(final_pos)) => {
                    let peak_val = peak[idx];
                    let final_val = final_pos[idx];
                    let passed = peak_val >= *min_value;
                    AssertionOutcome {
                        assertion_type: "entity_moved_beyond".to_string(),
                        passed,
                        detail: format!(
                            "entity `{entity_id}` {axis} peak={peak_val:.2}, final={final_val:.2} (required >= {min_value:.2})"
                        ),
                    }
                }
                _ => AssertionOutcome {
                    assertion_type: "entity_moved_beyond".to_string(),
                    passed: false,
                    detail: format!("entity `{entity_id}` was never present during simulation"),
                },
            }
        }
        TestAssertion::TriggerOccurred {
            entity_id,
            other_entity_id,
        } => {
            let matched =
                match_pair_events(triggers, entity_id.as_deref(), other_entity_id.as_deref());
            AssertionOutcome {
                assertion_type: "trigger_occurred".to_string(),
                passed: matched,
                detail: format!(
                    "sensor trigger match ({:?}, {:?}) -> {} (total triggers={})",
                    entity_id,
                    other_entity_id,
                    if matched { "matched" } else { "not observed" },
                    triggers.len()
                ),
            }
        }
        TestAssertion::CollisionOccurred { entity_a, entity_b } => {
            let matched = match_pair_events(collisions, entity_a.as_deref(), entity_b.as_deref());
            AssertionOutcome {
                assertion_type: "collision_occurred".to_string(),
                passed: matched,
                detail: format!(
                    "solid collision match ({:?}, {:?}) -> {} (total collisions={})",
                    entity_a,
                    entity_b,
                    if matched { "matched" } else { "not observed" },
                    collisions.len()
                ),
            }
        }
        TestAssertion::EntityDestroyed { entity_id } => {
            let passed = destroyed_entities.contains(entity_id);
            AssertionOutcome {
                assertion_type: "entity_destroyed".to_string(),
                passed,
                detail: if passed {
                    format!("entity `{entity_id}` was destroyed during simulation")
                } else {
                    format!("entity `{entity_id}` was NOT destroyed during simulation")
                },
            }
        }
        TestAssertion::SceneLoaded { scene } => {
            let passed = loaded_scenes.contains(scene);
            AssertionOutcome {
                assertion_type: "scene_loaded".to_string(),
                passed,
                detail: if passed {
                    format!("scene `{scene}` was loaded")
                } else {
                    format!(
                        "scene `{scene}` was never loaded (visited: {:?})",
                        loaded_scenes
                    )
                },
            }
        }
    }
}

fn match_pair_events(
    events: &[(String, String)],
    filter_a: Option<&str>,
    filter_b: Option<&str>,
) -> bool {
    match (filter_a, filter_b) {
        (None, None) => !events.is_empty(),
        (Some(a), None) | (None, Some(a)) => events.iter().any(|(x, y)| x == a || y == a),
        (Some(a), Some(b)) => events
            .iter()
            .any(|(x, y)| (x == a && y == b) || (x == b && y == a)),
    }
}

/// Computes a deterministic SHA-256 fingerprint of the final tick count, active scene,
/// and sorted entity transforms to verify bit-for-bit cross-run determinism.
fn compute_world_state_hash(world: &WorldState) -> String {
    let mut hasher = Sha256::new();
    hasher.update(world.tick_count.to_le_bytes());
    hasher.update(world.active_scene_path.as_bytes());
    hasher.update(b"\n");

    if let Some(scene) = world.active_scene() {
        let mut ents: Vec<_> = scene.entities.iter().collect();
        ents.sort_by(|a, b| a.id.cmp(&b.id));
        for e in ents {
            hasher.update(e.id.as_bytes());
            hasher.update(e.transform.position[0].to_bits().to_le_bytes());
            hasher.update(e.transform.position[1].to_bits().to_le_bytes());
            hasher.update(e.transform.rotation_deg.to_bits().to_le_bytes());
            hasher.update(e.transform.scale[0].to_bits().to_le_bytes());
            hasher.update(e.transform.scale[1].to_bits().to_le_bytes());
        }
    }

    let digest = hasher.finalize();
    let mut hex = String::with_capacity(64);
    for b in digest {
        use std::fmt::Write;
        let _ = write!(&mut hex, "{b:02x}");
    }
    hex
}
