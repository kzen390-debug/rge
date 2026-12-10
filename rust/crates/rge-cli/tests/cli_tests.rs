use std::path::PathBuf;
use std::process::Command;
use tempfile::tempdir;

fn cli_bin() -> PathBuf {
    PathBuf::from(env!("CARGO_BIN_EXE_rge-cli"))
}

fn repo_root() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../../..")
        .canonicalize()
        .expect("repo root should resolve")
}

#[test]
fn cli_validate_succeeds_on_minimal_fixture() {
    let fixture = repo_root().join("fixtures/valid/minimal.rge");
    let output = Command::new(cli_bin())
        .args(["validate", fixture.to_str().unwrap()])
        .output()
        .expect("rge-cli should execute");

    assert!(
        output.status.success(),
        "stderr: {}",
        String::from_utf8_lossy(&output.stderr)
    );
    let stdout = String::from_utf8_lossy(&output.stdout);
    assert!(stdout.contains("VALID:"));
    assert!(stdout.contains("Starter Platformer"));
}

#[test]
fn cli_inspect_json_outputs_project_summary() {
    let fixture = repo_root().join("fixtures/valid/minimal.rge");
    let output = Command::new(cli_bin())
        .args(["inspect", "--json", fixture.to_str().unwrap()])
        .output()
        .expect("rge-cli should execute");

    assert!(
        output.status.success(),
        "stderr: {}",
        String::from_utf8_lossy(&output.stderr)
    );
    let parsed: serde_json::Value =
        serde_json::from_slice(&output.stdout).expect("stdout should be valid JSON");
    assert_eq!(parsed["name"], "Starter Platformer");
    assert_eq!(parsed["format_version"], 1);
    assert_eq!(parsed["entity_count"], 1);
}

#[test]
fn cli_validate_fails_on_invalid_archive() {
    let dir = tempdir().unwrap();
    let bad_path = dir.path().join("corrupt.rge");
    std::fs::write(&bad_path, b"not a valid zip file").unwrap();

    let output = Command::new(cli_bin())
        .args(["validate", bad_path.to_str().unwrap()])
        .output()
        .expect("rge-cli should execute");

    assert!(!output.status.success());
    let stderr = String::from_utf8_lossy(&output.stderr);
    assert!(stderr.contains("INVALID:"));
}

#[test]
fn cli_test_and_diff_verify_deterministic_gameplay_and_snapshots() {
    let dir = tempdir().unwrap();
    let minimal = repo_root().join("fixtures/valid/minimal.rge");
    let mut proj =
        rge_format::RgeArchive::open_and_validate(&minimal, &rge_format::ArchiveLimits::default())
            .expect("open minimal.rge");

    // Upgrade player script so smoke_jump moves right beyond x=200.0 deterministically.
    proj.scripts.insert(
        "scripts/player_controller.rhai".to_string(),
        r#"
fn on_fixed_update(ctx, id, props, dt) {
    let vel = ctx.get_velocity(id);
    let vx = 0.0;
    if ctx.is_pressed("move_right") {
        vx = 260.0;
    }
    let vy = vel.y;
    if ctx.just_pressed("jump") {
        vy = 220.0;
    }
    ctx.set_velocity(id, vx, vy);
}
"#
        .to_string(),
    );

    let archive_path = dir.path().join("playable.rge");
    let bytes = rge_format::RgeArchive::write_to_bytes(&mut proj).expect("write playable.rge");
    std::fs::write(&archive_path, bytes).expect("save playable.rge");

    let snap_dir = dir.path().join("snapshots");
    let base_dir = dir.path().join("baselines");

    // 1. Capture baseline snapshots via `rge-cli test --snapshot-dir`.
    let out1 = Command::new(cli_bin())
        .args([
            "test",
            archive_path.to_str().unwrap(),
            "--snapshot-dir",
            base_dir.to_str().unwrap(),
            "--width",
            "160",
            "--height",
            "90",
            "--json",
        ])
        .output()
        .expect("rge-cli test capture");

    assert!(
        out1.status.success(),
        "stdout: {}\nstderr: {}",
        String::from_utf8_lossy(&out1.stdout),
        String::from_utf8_lossy(&out1.stderr)
    );
    let parsed1: serde_json::Value = serde_json::from_slice(&out1.stdout).unwrap();
    assert_eq!(parsed1["overall_passed"], true);
    assert_eq!(parsed1["suite"]["passed"], 1);
    let hash1 = parsed1["suite"]["results"][0]["state_hash"]
        .as_str()
        .unwrap()
        .to_string();

    // 2. Re-run with `--baseline-dir` and verify visual diff passes with SSIM=1.0 and identical hash.
    let out2 = Command::new(cli_bin())
        .args([
            "test",
            archive_path.to_str().unwrap(),
            "--snapshot-dir",
            snap_dir.to_str().unwrap(),
            "--baseline-dir",
            base_dir.to_str().unwrap(),
            "--width",
            "160",
            "--height",
            "90",
            "--json",
        ])
        .output()
        .expect("rge-cli test compare");

    assert!(
        out2.status.success(),
        "stdout: {}\nstderr: {}",
        String::from_utf8_lossy(&out2.stdout),
        String::from_utf8_lossy(&out2.stderr)
    );
    let parsed2: serde_json::Value = serde_json::from_slice(&out2.stdout).unwrap();
    assert_eq!(parsed2["overall_passed"], true);
    assert_eq!(parsed2["suite"]["results"][0]["state_hash"], hash1);
    assert_eq!(parsed2["visual_diffs"]["smoke_jump"]["passed"], true);

    // 3. Verify standalone `rge-cli diff` succeeds on identical snapshots and generates heatmap.
    let base_png = base_dir.join("smoke_jump.png");
    let snap_png = snap_dir.join("smoke_jump.png");
    let heat_png = dir.path().join("heatmap.png");
    let diff_out = Command::new(cli_bin())
        .args([
            "diff",
            base_png.to_str().unwrap(),
            snap_png.to_str().unwrap(),
            "--out-diff",
            heat_png.to_str().unwrap(),
            "--json",
        ])
        .output()
        .expect("rge-cli diff");

    assert!(diff_out.status.success());
    let diff_json: serde_json::Value = serde_json::from_slice(&diff_out.stdout).unwrap();
    assert_eq!(diff_json["passed"], true);
    assert!(heat_png.exists());
}
