use clap::{Parser, Subcommand};
use rge_format::{ArchiveLimits, FormatError, RgeArchive};
use serde::Serialize;
use std::path::{Path, PathBuf};
use std::process::ExitCode;

#[derive(Parser)]
#[command(
    name = "rge-cli",
    version,
    about = "Validate and inspect portable .rge game engine archives"
)]
struct Cli {
    #[command(subcommand)]
    command: Commands,
}

#[derive(Subcommand)]
enum Commands {
    /// Validate a .rge archive against security limits, SHA-256 digests, schema, and referential integrity
    Validate {
        /// Path to the .rge archive file
        path: PathBuf,
        /// Emit structured JSON output
        #[arg(long)]
        json: bool,
    },
    /// Inspect project metadata, scenes, scripts, assets, and tests inside a .rge archive
    Inspect {
        /// Path to the .rge archive file
        path: PathBuf,
        /// Emit structured JSON output
        #[arg(long)]
        json: bool,
    },
}

#[derive(Serialize)]
struct ValidateOutput {
    valid: bool,
    path: String,
    project_name: Option<String>,
    format_version: Option<u32>,
    error: Option<String>,
}

#[derive(Serialize)]
struct InspectOutput {
    project_id: String,
    name: String,
    format_version: u32,
    min_engine_version: String,
    starting_scene: String,
    resolution: [u32; 2],
    fixed_timestep_hz: u32,
    scenes: Vec<String>,
    entity_count: usize,
    scripts: Vec<String>,
    assets: Vec<String>,
    tests: Vec<String>,
}

fn main() -> ExitCode {
    let cli = Cli::parse();
    let limits = ArchiveLimits::default();

    match cli.command {
        Commands::Validate { path, json } => match RgeArchive::open_and_validate(&path, &limits) {
            Ok(proj) => {
                if json {
                    let out = ValidateOutput {
                        valid: true,
                        path: path.display().to_string(),
                        project_name: Some(proj.project.name),
                        format_version: Some(proj.manifest.format_version),
                        error: None,
                    };
                    println!("{}", serde_json::to_string_pretty(&out).unwrap_or_default());
                } else {
                    println!(
                        "VALID: {} (project=\"{}\", v{}, scenes={}, scripts={}, assets={}, tests={})",
                        path.display(),
                        proj.project.name,
                        proj.manifest.format_version,
                        proj.scenes.len(),
                        proj.scripts.len(),
                        proj.assets.len(),
                        proj.tests.len()
                    );
                }
                ExitCode::SUCCESS
            }
            Err(err) => {
                report_error(&path, &err, json);
                ExitCode::from(1)
            }
        },
        Commands::Inspect { path, json } => match RgeArchive::open_and_validate(&path, &limits) {
            Ok(proj) => {
                let entity_count: usize = proj.scenes.values().map(|s| s.entities.len()).sum();
                let out = InspectOutput {
                    project_id: proj.manifest.project_id.clone(),
                    name: proj.project.name.clone(),
                    format_version: proj.manifest.format_version,
                    min_engine_version: proj.manifest.min_engine_version.clone(),
                    starting_scene: proj.project.starting_scene.clone(),
                    resolution: [
                        proj.project.virtual_resolution.width,
                        proj.project.virtual_resolution.height,
                    ],
                    fixed_timestep_hz: proj.project.fixed_timestep_hz,
                    scenes: proj.scenes.keys().cloned().collect(),
                    entity_count,
                    scripts: proj.scripts.keys().cloned().collect(),
                    assets: proj.assets.keys().cloned().collect(),
                    tests: proj.tests.keys().cloned().collect(),
                };

                if json {
                    println!("{}", serde_json::to_string_pretty(&out).unwrap_or_default());
                } else {
                    println!("Project:        {} ({})", out.name, out.project_id);
                    println!(
                        "Format:         v{} (min engine {})",
                        out.format_version, out.min_engine_version
                    );
                    println!(
                        "Viewport:       {}x{} @ {} Hz",
                        out.resolution[0], out.resolution[1], out.fixed_timestep_hz
                    );
                    println!("Starting Scene: {}", out.starting_scene);
                    println!(
                        "Scenes ({}):     {}",
                        out.scenes.len(),
                        out.scenes.join(", ")
                    );
                    println!("Entities:       {}", out.entity_count);
                    println!(
                        "Scripts ({}):    {}",
                        out.scripts.len(),
                        out.scripts.join(", ")
                    );
                    println!(
                        "Assets ({}):     {}",
                        out.assets.len(),
                        out.assets.join(", ")
                    );
                    println!(
                        "Tests ({}):      {}",
                        out.tests.len(),
                        out.tests.join(", ")
                    );
                }
                ExitCode::SUCCESS
            }
            Err(err) => {
                report_error(&path, &err, json);
                ExitCode::from(1)
            }
        },
    }
}

fn report_error(path: &Path, err: &FormatError, json: bool) {
    if json {
        let out = ValidateOutput {
            valid: false,
            path: path.display().to_string(),
            project_name: None,
            format_version: None,
            error: Some(err.to_string()),
        };
        eprintln!("{}", serde_json::to_string_pretty(&out).unwrap_or_default());
    } else {
        eprintln!("INVALID: {}\n{err}", path.display());
    }
}
