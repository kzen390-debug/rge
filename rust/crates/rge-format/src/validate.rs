use crate::archive::RgeProject;
use crate::model::{ColliderShape, Scene};
use crate::{RGE_ARCHIVE_MAGIC_V1, RGE_FORMAT_VERSION};
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use std::fmt;

/// Diagnostic severity level.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Severity {
    Error,
    Warning,
}

/// Structured validation finding referencing an archive path or entity.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ValidationDiagnostic {
    pub code: String,
    pub severity: Severity,
    pub path: String,
    pub message: String,
}

/// Collection of validation diagnostics returned by `validate_project`.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct ValidationReport {
    pub diagnostics: Vec<ValidationDiagnostic>,
}

impl ValidationReport {
    pub fn push_error(
        &mut self,
        code: impl Into<String>,
        path: impl Into<String>,
        message: impl Into<String>,
    ) {
        self.diagnostics.push(ValidationDiagnostic {
            code: code.into(),
            severity: Severity::Error,
            path: path.into(),
            message: message.into(),
        });
    }

    pub fn push_warning(
        &mut self,
        code: impl Into<String>,
        path: impl Into<String>,
        message: impl Into<String>,
    ) {
        self.diagnostics.push(ValidationDiagnostic {
            code: code.into(),
            severity: Severity::Warning,
            path: path.into(),
            message: message.into(),
        });
    }

    /// Returns `true` when there are zero error-level diagnostics.
    pub fn is_ok(&self) -> bool {
        !self
            .diagnostics
            .iter()
            .any(|d| d.severity == Severity::Error)
    }

    pub fn error_count(&self) -> usize {
        self.diagnostics
            .iter()
            .filter(|d| d.severity == Severity::Error)
            .count()
    }

    pub fn warning_count(&self) -> usize {
        self.diagnostics
            .iter()
            .filter(|d| d.severity == Severity::Warning)
            .count()
    }
}

impl fmt::Display for ValidationReport {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        for diag in &self.diagnostics {
            let sev = match diag.severity {
                Severity::Error => "ERROR",
                Severity::Warning => "WARN",
            };
            writeln!(f, "[{sev}] {} ({}): {}", diag.code, diag.path, diag.message)?;
        }
        Ok(())
    }
}

fn is_valid_id(id: &str) -> bool {
    !id.is_empty()
        && id
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
}

fn is_valid_semver(s: &str) -> bool {
    let mut parts = s.split('.');
    let Some(major) = parts.next() else {
        return false;
    };
    let Some(minor) = parts.next() else {
        return false;
    };
    let Some(patch) = parts.next() else {
        return false;
    };
    if parts.next().is_some() {
        return false;
    }
    [major, minor, patch]
        .iter()
        .all(|p| !p.is_empty() && p.bytes().all(|b| b.is_ascii_digit()))
}

fn is_finite_vec2(v: [f32; 2]) -> bool {
    v[0].is_finite() && v[1].is_finite()
}

fn is_valid_rgba(c: [f32; 4]) -> bool {
    c.iter().all(|v| v.is_finite() && (0.0..=1.0).contains(v))
}

/// Validates schema constraints, finite numeric invariants, and cross-file referential integrity.
pub fn validate_project(project: &RgeProject) -> ValidationReport {
    let mut report = ValidationReport::default();

    validate_manifest(project, &mut report);
    validate_project_config(project, &mut report);

    for (scene_path, scene) in &project.scenes {
        validate_scene(project, scene_path, scene, &mut report);
    }

    for (test_path, test) in &project.tests {
        if !is_valid_id(&test.test_id) {
            report.push_error(
                "E_TEST_ID",
                test_path,
                format!("invalid test_id `{}`", test.test_id),
            );
        }
        if !project.scenes.contains_key(&test.scene) {
            report.push_error(
                "E_TEST_MISSING_SCENE",
                test_path,
                format!("test references missing scene `{}`", test.scene),
            );
        }
        if !(30..=240).contains(&test.fixed_dt_hz) {
            report.push_error(
                "E_TEST_DT_RANGE",
                test_path,
                format!("fixed_dt_hz {} must be within 30..=240", test.fixed_dt_hz),
            );
        }
        if !(1..=36_000).contains(&test.max_ticks) {
            report.push_error(
                "E_TEST_MAX_TICKS",
                test_path,
                format!("max_ticks {} must be within 1..=36000", test.max_ticks),
            );
        }
        if test.assertions.is_empty() {
            report.push_error(
                "E_TEST_NO_ASSERTIONS",
                test_path,
                "test fixture must define at least one assertion",
            );
        }
        for step in &test.steps {
            if !project
                .project
                .input_actions
                .contains_key(&step.input.action)
            {
                report.push_error(
                    "E_TEST_UNKNOWN_ACTION",
                    test_path,
                    format!(
                        "step at tick {} references undefined input action `{}`",
                        step.at_tick, step.input.action
                    ),
                );
            }
        }
    }

    report
}

fn validate_manifest(project: &RgeProject, report: &mut ValidationReport) {
    let m = &project.manifest;
    if m.magic != RGE_ARCHIVE_MAGIC_V1 {
        report.push_error(
            "E_MANIFEST_MAGIC",
            "manifest.json",
            format!(
                "magic must be `{RGE_ARCHIVE_MAGIC_V1}`, found `{}`",
                m.magic
            ),
        );
    }
    if m.format_version != RGE_FORMAT_VERSION {
        report.push_error(
            "E_MANIFEST_VERSION",
            "manifest.json",
            format!(
                "format_version must be {RGE_FORMAT_VERSION}, found {}",
                m.format_version
            ),
        );
    }
    if !is_valid_semver(&m.min_engine_version) {
        report.push_error(
            "E_MANIFEST_SEMVER",
            "manifest.json",
            format!(
                "min_engine_version `{}` is not valid X.Y.Z semver",
                m.min_engine_version
            ),
        );
    }
    if m.project_id.is_empty() || m.project_id.len() > 128 {
        report.push_error(
            "E_MANIFEST_PROJECT_ID",
            "manifest.json",
            "project_id must be 1..=128 characters",
        );
    }
    if m.entry_project_file != "project.json" {
        report.push_error(
            "E_MANIFEST_ENTRY_FILE",
            "manifest.json",
            format!(
                "entry_project_file must be `project.json`, found `{}`",
                m.entry_project_file
            ),
        );
    }
}

fn validate_project_config(project: &RgeProject, report: &mut ValidationReport) {
    let cfg = &project.project;
    if cfg.schema_version != 1 {
        report.push_error(
            "E_PROJECT_SCHEMA_VERSION",
            "project.json",
            format!("schema_version must be 1, found {}", cfg.schema_version),
        );
    }
    if cfg.name.is_empty() || cfg.name.len() > 120 {
        report.push_error(
            "E_PROJECT_NAME",
            "project.json",
            "name must be 1..=120 characters",
        );
    }
    if cfg.coordinate_system != "y_up_right_handed" {
        report.push_error(
            "E_PROJECT_COORD_SYS",
            "project.json",
            format!(
                "coordinate_system must be `y_up_right_handed`, found `{}`",
                cfg.coordinate_system
            ),
        );
    }
    if !cfg.pixels_per_meter.is_finite() || cfg.pixels_per_meter <= 0.0 {
        report.push_error(
            "E_PROJECT_PPM",
            "project.json",
            format!(
                "pixels_per_meter must be finite and > 0, found {}",
                cfg.pixels_per_meter
            ),
        );
    }
    if !is_finite_vec2(cfg.default_gravity) {
        report.push_error(
            "E_PROJECT_GRAVITY",
            "project.json",
            "default_gravity must contain finite floats",
        );
    }
    if !(30..=240).contains(&cfg.fixed_timestep_hz) {
        report.push_error(
            "E_PROJECT_TIMESTEP",
            "project.json",
            format!(
                "fixed_timestep_hz {} must be within 30..=240",
                cfg.fixed_timestep_hz
            ),
        );
    }
    let vr = cfg.virtual_resolution;
    if !(160..=3840).contains(&vr.width) || !(160..=3840).contains(&vr.height) {
        report.push_error(
            "E_PROJECT_RESOLUTION",
            "project.json",
            format!(
                "virtual_resolution {}x{} must be within 160..=3840",
                vr.width, vr.height
            ),
        );
    }
    if !project.scenes.contains_key(&cfg.starting_scene) {
        report.push_error(
            "E_PROJECT_STARTING_SCENE",
            "project.json",
            format!(
                "starting_scene `{}` does not exist in archive",
                cfg.starting_scene
            ),
        );
    }
}

fn validate_scene(
    project: &RgeProject,
    scene_path: &str,
    scene: &Scene,
    report: &mut ValidationReport,
) {
    if scene.schema_version != 1 {
        report.push_error(
            "E_SCENE_SCHEMA_VERSION",
            scene_path,
            format!("schema_version must be 1, found {}", scene.schema_version),
        );
    }
    if !is_valid_id(&scene.scene_id) {
        report.push_error(
            "E_SCENE_ID",
            scene_path,
            format!("invalid scene_id `{}`", scene.scene_id),
        );
    }
    if scene.name.is_empty() {
        report.push_error("E_SCENE_NAME", scene_path, "scene name must not be empty");
    }
    if let Some(grav) = scene.gravity_override {
        if !is_finite_vec2(grav) {
            report.push_error(
                "E_SCENE_GRAVITY",
                scene_path,
                "gravity_override must contain finite floats",
            );
        }
    }
    if !is_valid_rgba(scene.background_color) {
        report.push_error(
            "E_SCENE_BG_COLOR",
            scene_path,
            "background_color components must be finite and within 0.0..=1.0",
        );
    }
    if scene.render_layers.is_empty() {
        report.push_error(
            "E_SCENE_RENDER_LAYERS",
            scene_path,
            "render_layers must contain at least one layer",
        );
    }

    // Camera validation
    if !is_finite_vec2(scene.camera.position) {
        report.push_error(
            "E_CAMERA_POSITION",
            scene_path,
            "camera.position must contain finite floats",
        );
    }
    if !scene.camera.zoom.is_finite() || scene.camera.zoom <= 0.0 {
        report.push_error(
            "E_CAMERA_ZOOM",
            scene_path,
            format!(
                "camera.zoom must be finite and > 0, found {}",
                scene.camera.zoom
            ),
        );
    }
    if let Some(smooth) = scene.camera.follow_smoothing {
        if !smooth.is_finite() || !(0.0..=1.0).contains(&smooth) {
            report.push_error(
                "E_CAMERA_SMOOTHING",
                scene_path,
                format!("camera.follow_smoothing must be in 0.0..=1.0, found {smooth}"),
            );
        }
    }
    if let Some(bounds) = &scene.camera.bounds {
        if !is_finite_vec2(bounds.min) || !is_finite_vec2(bounds.max) {
            report.push_error(
                "E_CAMERA_BOUNDS",
                scene_path,
                "camera.bounds min/max must contain finite floats",
            );
        } else if bounds.min[0] > bounds.max[0] || bounds.min[1] > bounds.max[1] {
            report.push_error(
                "E_CAMERA_BOUNDS_ORDER",
                scene_path,
                "camera.bounds min must be <= max on both axes",
            );
        }
    }

    let render_layers: HashSet<&str> = scene.render_layers.iter().map(String::as_str).collect();
    let mut entity_ids: HashSet<&str> = HashSet::with_capacity(scene.entities.len());
    let mut parent_map: HashMap<&str, Option<&str>> = HashMap::with_capacity(scene.entities.len());

    for entity in &scene.entities {
        let ent_path = format!("{scene_path}#{}", entity.id);
        if !is_valid_id(&entity.id) {
            report.push_error(
                "E_ENTITY_ID",
                &ent_path,
                format!("invalid entity id `{}`", entity.id),
            );
        }
        if !entity_ids.insert(entity.id.as_str()) {
            report.push_error(
                "E_DUPLICATE_ENTITY_ID",
                &ent_path,
                format!("duplicate entity id `{}` in scene", entity.id),
            );
        }
        parent_map.insert(entity.id.as_str(), entity.parent_id.as_deref());

        if entity.name.is_empty() {
            report.push_error("E_ENTITY_NAME", &ent_path, "entity name must not be empty");
        }

        // Transform finite checks
        if !is_finite_vec2(entity.transform.position)
            || !entity.transform.rotation_deg.is_finite()
            || !is_finite_vec2(entity.transform.scale)
        {
            report.push_error(
                "E_NON_FINITE_TRANSFORM",
                &ent_path,
                "entity transform contains NaN or infinite float values",
            );
        }

        // Sprite checks
        if let Some(sprite) = &entity.sprite {
            if !is_finite_vec2(sprite.size) || sprite.size[0] <= 0.0 || sprite.size[1] <= 0.0 {
                report.push_error(
                    "E_SPRITE_SIZE",
                    &ent_path,
                    "sprite.size must be finite and > 0",
                );
            }
            if let Some(tint) = sprite.tint {
                if !is_valid_rgba(tint) {
                    report.push_error(
                        "E_SPRITE_TINT",
                        &ent_path,
                        "sprite.tint components must be finite and within 0.0..=1.0",
                    );
                }
            }
            if !render_layers.contains(sprite.layer.as_str()) {
                report.push_error(
                    "E_SPRITE_LAYER",
                    &ent_path,
                    format!(
                        "sprite layer `{}` is not listed in scene.render_layers",
                        sprite.layer
                    ),
                );
            }
            if !sprite.asset_path.starts_with("assets/sprites/")
                || !project.assets.contains_key(&sprite.asset_path)
            {
                report.push_error(
                    "E_MISSING_ASSET",
                    &ent_path,
                    format!("sprite references missing asset `{}`", sprite.asset_path),
                );
            }
        }

        // Physics checks
        if let Some(physics) = &entity.physics {
            if let Some(gs) = physics.gravity_scale {
                if !gs.is_finite() {
                    report.push_error(
                        "E_PHYSICS_GRAVITY_SCALE",
                        &ent_path,
                        "physics.gravity_scale must be finite",
                    );
                }
            }
            if let Some(ld) = physics.linear_damping {
                if !ld.is_finite() || ld < 0.0 {
                    report.push_error(
                        "E_PHYSICS_DAMPING",
                        &ent_path,
                        "physics.linear_damping must be finite and >= 0",
                    );
                }
            }
            let col = &physics.collider;
            if let Some(offset) = col.offset {
                if !is_finite_vec2(offset) {
                    report.push_error(
                        "E_COLLIDER_OFFSET",
                        &ent_path,
                        "collider.offset must contain finite floats",
                    );
                }
            }
            if let Some(f) = col.friction {
                if !f.is_finite() || f < 0.0 {
                    report.push_error(
                        "E_COLLIDER_FRICTION",
                        &ent_path,
                        "collider.friction must be finite and >= 0",
                    );
                }
            }
            if let Some(r) = col.restitution {
                if !r.is_finite() || r < 0.0 {
                    report.push_error(
                        "E_COLLIDER_RESTITUTION",
                        &ent_path,
                        "collider.restitution must be finite and >= 0",
                    );
                }
            }
            if let Some(d) = col.density {
                if !d.is_finite() || d <= 0.0 {
                    report.push_error(
                        "E_COLLIDER_DENSITY",
                        &ent_path,
                        "collider.density must be finite and > 0",
                    );
                }
            }
            match &col.shape {
                ColliderShape::Box { half_extents } => {
                    if !is_finite_vec2(*half_extents)
                        || half_extents[0] <= 0.0
                        || half_extents[1] <= 0.0
                    {
                        report.push_error(
                            "E_COLLIDER_SHAPE",
                            &ent_path,
                            "box collider half_extents must be finite and > 0",
                        );
                    }
                }
                ColliderShape::Circle { radius } => {
                    if !radius.is_finite() || *radius <= 0.0 {
                        report.push_error(
                            "E_COLLIDER_SHAPE",
                            &ent_path,
                            "circle collider radius must be finite and > 0",
                        );
                    }
                }
                ColliderShape::Capsule {
                    half_height,
                    radius,
                } => {
                    if !half_height.is_finite()
                        || *half_height <= 0.0
                        || !radius.is_finite()
                        || *radius <= 0.0
                    {
                        report.push_error(
                            "E_COLLIDER_SHAPE",
                            &ent_path,
                            "capsule collider half_height and radius must be finite and > 0",
                        );
                    }
                }
            }
        }

        // Audio sources
        for audio in &entity.audio_sources {
            if !audio.asset_path.starts_with("assets/audio/")
                || !project.assets.contains_key(&audio.asset_path)
            {
                report.push_error(
                    "E_MISSING_AUDIO",
                    &ent_path,
                    format!(
                        "audio source references missing asset `{}`",
                        audio.asset_path
                    ),
                );
            }
            if let Some(vol) = audio.volume {
                if !vol.is_finite() || !(0.0..=1.0).contains(&vol) {
                    report.push_error(
                        "E_AUDIO_VOLUME",
                        &ent_path,
                        "audio volume must be finite and within 0.0..=1.0",
                    );
                }
            }
        }

        // Script references
        for script in &entity.scripts {
            if !script.path.starts_with("scripts/")
                || !script.path.ends_with(".rhai")
                || !project.scripts.contains_key(&script.path)
            {
                report.push_error(
                    "E_MISSING_SCRIPT",
                    &ent_path,
                    format!("entity references missing script `{}`", script.path),
                );
            }
        }
    }

    // Camera follow entity check
    if let Some(follow_id) = &scene.camera.follow_entity_id {
        if !entity_ids.contains(follow_id.as_str()) {
            report.push_error(
                "E_CAMERA_FOLLOW_MISSING",
                scene_path,
                format!("camera.follow_entity_id `{follow_id}` does not exist in scene"),
            );
        }
    }

    // Parent existence & cycle detection (3-color DFS: 0=unvisited, 1=visiting, 2=visited)
    for (&id, &parent) in &parent_map {
        if let Some(pid) = parent {
            if !entity_ids.contains(pid) {
                report.push_error(
                    "E_MISSING_PARENT",
                    format!("{scene_path}#{id}"),
                    format!("entity `{id}` references missing parent_id `{pid}`"),
                );
            }
        }
    }

    let mut color: HashMap<&str, u8> = HashMap::with_capacity(parent_map.len());
    for &start in parent_map.keys() {
        if color.get(start).copied().unwrap_or(0) != 0 {
            continue;
        }
        let mut chain: Vec<&str> = Vec::new();
        let mut curr = Some(start);
        while let Some(node) = curr {
            match color.get(node).copied().unwrap_or(0) {
                1 => {
                    report.push_error(
                        "E_PARENT_CYCLE",
                        format!("{scene_path}#{node}"),
                        format!("entity parent hierarchy contains a cycle involving `{node}`"),
                    );
                    break;
                }
                2 => break,
                _ => {
                    color.insert(node, 1);
                    chain.push(node);
                    curr = parent_map
                        .get(node)
                        .copied()
                        .flatten()
                        .filter(|pid| parent_map.contains_key(pid));
                }
            }
        }
        for n in chain {
            color.insert(n, 2);
        }
    }
}
