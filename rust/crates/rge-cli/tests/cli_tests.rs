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
