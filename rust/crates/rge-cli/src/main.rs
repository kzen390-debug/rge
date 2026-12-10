use clap::{Parser, Subcommand};
use rge_format::{ArchiveLimits, FormatError, RgeArchive};
use rge_testkit::{
    compare_png_bytes, generate_diff_heatmap_png, run_project_benchmark, run_project_suite,
    run_stress_benchmark, BenchConfig, RunStatus, TestRunConfig, VisualDiffResult,
    VisualDiffThreshold,
};
use serde::Serialize;
use std::collections::BTreeMap;
use std::fs;
use std::path::{Path, PathBuf};
use std::process::ExitCode;
use std::time::Instant;

#[derive(Parser)]
#[command(
    name = "rge-cli",
    version,
    about = "Validate, inspect, test, benchmark, and visually diff portable .rge game engine archives"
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
    /// Run deterministic headless gameplay tests (.rgetest.json) inside a .rge archive
    Test {
        /// Path to the .rge archive file
        path: PathBuf,
        /// Optional substring filter matched against test_id or archive path
        #[arg(long)]
        filter: Option<String>,
        /// Directory to save captured final-frame PNG snapshots (<test_id>.png)
        #[arg(long)]
        snapshot_dir: Option<PathBuf>,
        /// Directory containing baseline PNGs (<test_id>.png) for SSIM/RMSE visual regression checks
        #[arg(long)]
        baseline_dir: Option<PathBuf>,
        /// Minimum acceptable SSIM score (default: 0.98)
        #[arg(long, default_value_t = 0.98)]
        min_ssim: f64,
        /// Maximum acceptable RMSE in [0, 255] (default: 4.0)
        #[arg(long, default_value_t = 4.0)]
        max_rmse: f64,
        /// Optional override for offscreen frame width
        #[arg(long)]
        width: Option<u32>,
        /// Optional override for offscreen frame height
        #[arg(long)]
        height: Option<u32>,
        /// Emit structured JSON output
        #[arg(long)]
        json: bool,
    },
    /// Compare two PNG frames using perceptual SSIM, RMSE, and PSNR metrics
    Diff {
        /// Baseline reference PNG image
        baseline: PathBuf,
        /// Actual rendered PNG image
        actual: PathBuf,
        /// Minimum acceptable SSIM score (default: 0.98)
        #[arg(long, default_value_t = 0.98)]
        min_ssim: f64,
        /// Maximum acceptable RMSE in [0, 255] (default: 4.0)
        #[arg(long, default_value_t = 4.0)]
        max_rmse: f64,
        /// Optional path to write a visual diff heatmap PNG
        #[arg(long)]
        out_diff: Option<PathBuf>,
        /// Emit structured JSON output
        #[arg(long)]
        json: bool,
    },
    /// Run headless performance benchmark against docs/PERFORMANCE_TARGETS.md budgets
    Bench {
        /// Optional .rge archive to benchmark (if omitted, runs the 200-sprite/100-body stress scene)
        path: Option<PathBuf>,
        /// Synthetic stress sprite count when no archive path is supplied (default: 200)
        #[arg(long, default_value_t = 200)]
        sprites: usize,
        /// Synthetic stress physics body count when no archive path is supplied (default: 100)
        #[arg(long, default_value_t = 100)]
        bodies: usize,
        /// Number of 60 Hz simulation ticks to measure (default: 300)
        #[arg(long, default_value_t = 300)]
        ticks: u32,
        /// Fail with exit code 1 if any performance budget is exceeded
        #[arg(long)]
        strict: bool,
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

#[derive(Serialize)]
struct CliTestOutput {
    suite: rge_testkit::TestSuiteReport,
    visual_diffs: BTreeMap<String, VisualDiffResult>,
    overall_passed: bool,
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
                    println!("Tests ({}):      {}", out.tests.len(), out.tests.join(", "));
                }
                ExitCode::SUCCESS
            }
            Err(err) => {
                report_error(&path, &err, json);
                ExitCode::from(1)
            }
        },
        Commands::Test {
            path,
            filter,
            snapshot_dir,
            baseline_dir,
            min_ssim,
            max_rmse,
            width,
            height,
            json,
        } => {
            let proj = match RgeArchive::open_and_validate(&path, &limits) {
                Ok(p) => p,
                Err(err) => {
                    report_error(&path, &err, json);
                    return ExitCode::from(1);
                }
            };

            let capture_frames = snapshot_dir.is_some() || baseline_dir.is_some();
            if let Some(dir) = &snapshot_dir {
                if let Err(err) = fs::create_dir_all(dir) {
                    eprintln!(
                        "ERROR: failed to create snapshot directory {}: {err}",
                        dir.display()
                    );
                    return ExitCode::from(1);
                }
            }

            let config = TestRunConfig {
                capture_final_frame: capture_frames,
                frame_width: width,
                frame_height: height,
            };
            let suite = run_project_suite(&proj, filter.as_deref(), &config);
            let threshold = VisualDiffThreshold { min_ssim, max_rmse };

            let mut visual_diffs = BTreeMap::new();
            let mut visual_ok = true;

            for case in &suite.results {
                if let Some(png_bytes) = &case.final_frame_png {
                    if let Some(dir) = &snapshot_dir {
                        let out_path = dir.join(format!("{}.png", case.test_id));
                        if let Err(err) = fs::write(&out_path, png_bytes) {
                            eprintln!("ERROR: failed to write {}: {err}", out_path.display());
                            visual_ok = false;
                        }
                    }

                    if let Some(base_dir) = &baseline_dir {
                        let base_path = base_dir.join(format!("{}.png", case.test_id));
                        match fs::read(&base_path) {
                            Ok(base_bytes) => match compare_png_bytes(&base_bytes, png_bytes) {
                                Ok(metrics) => {
                                    let res = threshold.evaluate(metrics);
                                    if !res.passed {
                                        visual_ok = false;
                                        if let Some(snap_dir) = &snapshot_dir {
                                            if let Ok(heat) =
                                                generate_diff_heatmap_png(&base_bytes, png_bytes)
                                            {
                                                let diff_path = snap_dir
                                                    .join(format!("{}.diff.png", case.test_id));
                                                let _ = fs::write(diff_path, heat);
                                            }
                                        }
                                    }
                                    visual_diffs.insert(case.test_id.clone(), res);
                                }
                                Err(err) => {
                                    eprintln!(
                                        "ERROR: visual diff failed for {}: {err}",
                                        case.test_id
                                    );
                                    visual_ok = false;
                                }
                            },
                            Err(err) => {
                                eprintln!(
                                    "ERROR: missing baseline PNG {}: {err}",
                                    base_path.display()
                                );
                                visual_ok = false;
                            }
                        }
                    }
                }
            }

            let overall_passed = suite.status == RunStatus::Passed && visual_ok;

            if json {
                let out = CliTestOutput {
                    suite,
                    visual_diffs,
                    overall_passed,
                };
                println!("{}", serde_json::to_string_pretty(&out).unwrap_or_default());
            } else {
                println!(
                    "RGE Test Suite: {} ({} passed, {} failed, {} errored, {}ms)",
                    suite.project_name,
                    suite.passed,
                    suite.failed,
                    suite.errored,
                    suite.duration_ms
                );
                for case in &suite.results {
                    let badge = match case.status {
                        RunStatus::Passed => "PASS",
                        RunStatus::Failed => "FAIL",
                        RunStatus::Error => "ERR ",
                    };
                    println!(
                        "  [{badge}] {} ({} ticks @ {}Hz, {}ms, hash={}..)",
                        case.test_id,
                        case.ticks_executed,
                        case.fixed_dt_hz,
                        case.duration_ms,
                        &case.state_hash[..case.state_hash.len().min(12)]
                    );
                    for a in &case.assertions {
                        let mark = if a.passed { "ok" } else { "FAILED" };
                        println!("         - {}: [{}] {}", a.assertion_type, mark, a.detail);
                    }
                    if let Some(v) = visual_diffs.get(&case.test_id) {
                        println!(
                            "         - visual_diff: [{}] ssim={:.4} (min {:.4}), rmse={:.3} (max {:.3})",
                            if v.passed { "ok" } else { "FAILED" },
                            v.metrics.ssim,
                            v.threshold.min_ssim,
                            v.metrics.rmse,
                            v.threshold.max_rmse
                        );
                    }
                }
            }

            if overall_passed {
                ExitCode::SUCCESS
            } else {
                ExitCode::from(1)
            }
        }
        Commands::Diff {
            baseline,
            actual,
            min_ssim,
            max_rmse,
            out_diff,
            json,
        } => {
            let base_bytes = match fs::read(&baseline) {
                Ok(b) => b,
                Err(err) => {
                    eprintln!(
                        "ERROR: failed to read baseline {}: {err}",
                        baseline.display()
                    );
                    return ExitCode::from(1);
                }
            };
            let actual_bytes = match fs::read(&actual) {
                Ok(b) => b,
                Err(err) => {
                    eprintln!("ERROR: failed to read actual {}: {err}", actual.display());
                    return ExitCode::from(1);
                }
            };

            let metrics = match compare_png_bytes(&base_bytes, &actual_bytes) {
                Ok(m) => m,
                Err(err) => {
                    eprintln!("ERROR: visual diff failed: {err}");
                    return ExitCode::from(1);
                }
            };

            let threshold = VisualDiffThreshold { min_ssim, max_rmse };
            let result = threshold.evaluate(metrics);

            if let Some(out_path) = out_diff {
                match generate_diff_heatmap_png(&base_bytes, &actual_bytes) {
                    Ok(heat) => {
                        if let Err(err) = fs::write(&out_path, heat) {
                            eprintln!("ERROR: failed to write {}: {err}", out_path.display());
                            return ExitCode::from(1);
                        }
                    }
                    Err(err) => {
                        eprintln!("ERROR: failed to generate heatmap: {err}");
                        return ExitCode::from(1);
                    }
                }
            }

            if json {
                println!(
                    "{}",
                    serde_json::to_string_pretty(&result).unwrap_or_default()
                );
            } else {
                println!(
                    "VISUAL DIFF [{}]: {}x{} | SSIM={:.4} (min {:.4}) | RMSE={:.3} (max {:.3}) | PSNR={:.2}dB | changed={:.2}%",
                    if result.passed { "PASS" } else { "FAIL" },
                    result.metrics.width,
                    result.metrics.height,
                    result.metrics.ssim,
                    result.threshold.min_ssim,
                    result.metrics.rmse,
                    result.threshold.max_rmse,
                    result.metrics.psnr,
                    result.metrics.changed_pixel_ratio * 100.0
                );
            }

            if result.passed {
                ExitCode::SUCCESS
            } else {
                ExitCode::from(1)
            }
        }
        Commands::Bench {
            path,
            sprites,
            bodies,
            ticks,
            strict,
            json,
        } => {
            let report_res = if let Some(archive_path) = path {
                let t0 = Instant::now();
                match RgeArchive::open_and_validate(&archive_path, &limits) {
                    Ok(proj) => {
                        let load_ms = t0.elapsed().as_secs_f64() * 1000.0;
                        run_project_benchmark(proj, ticks, load_ms)
                    }
                    Err(err) => {
                        report_error(&archive_path, &err, json);
                        return ExitCode::from(1);
                    }
                }
            } else {
                let config = BenchConfig {
                    sprite_count: sprites,
                    body_count: bodies,
                    ticks,
                    fixed_dt_hz: 60,
                };
                run_stress_benchmark(&config)
            };

            let report = match report_res {
                Ok(r) => r,
                Err(err) => {
                    eprintln!("ERROR: benchmark failed: {err}");
                    return ExitCode::from(1);
                }
            };

            if json {
                println!(
                    "{}",
                    serde_json::to_string_pretty(&report).unwrap_or_default()
                );
            } else {
                println!(
                    "RGE BENCH [{}]: {} ({} sprites, {} bodies, {} ticks @ {}Hz)",
                    if report.overall_passed {
                        "PASS"
                    } else {
                        "WARN"
                    },
                    report.project_name,
                    report.sprite_count,
                    report.body_count,
                    report.ticks,
                    report.fixed_dt_hz
                );
                println!(
                    "  Load: {:.2} ms (target <= {:.1} ms) [{}]",
                    report.project_load_ms,
                    report.target_load_ms,
                    if report.meets_load_target {
                        "ok"
                    } else {
                        "OVER"
                    }
                );
                println!(
                    "  Tick: mean={:.3} ms | P50={:.3} ms | P95={:.3} ms (<= {:.1}) | P99={:.3} ms (<= {:.1}) | max={:.3} ms",
                    report.tick_mean_ms,
                    report.tick_p50_ms,
                    report.tick_p95_ms,
                    report.target_p95_ms,
                    report.tick_p99_ms,
                    report.target_p99_ms,
                    report.tick_max_ms
                );
                println!(
                    "  Hash: {}..",
                    &report.state_hash[..report.state_hash.len().min(12)]
                );
            }

            if strict && !report.overall_passed {
                ExitCode::from(1)
            } else {
                ExitCode::SUCCESS
            }
        }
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
