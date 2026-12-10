use rge_format::archive::{sha256_hex, ArchiveLimits, RgeArchive, RgeProject};
use rge_format::error::FormatError;
use rge_format::model::{Manifest, ProjectConfig, RgeTest, Scene};
use rge_format::validate::validate_project;
use std::collections::BTreeMap;
use std::io::{Cursor, Write};
use std::path::PathBuf;
use tempfile::tempdir;
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, ZipWriter};

fn repo_root() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../../..")
        .canonicalize()
        .expect("repo root should resolve")
}

/// Minimal valid 1x1 transparent PNG bytes.
const MINIMAL_PNG: &[u8] = &[
    0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
    0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4,
    0x89, 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41, 0x54, 0x78, 0x9C, 0x63, 0x00, 0x01, 0x00, 0x00,
    0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4, 0x00, 0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, 0xAE,
    0x42, 0x60, 0x82,
];

fn sample_project() -> RgeProject {
    let root = repo_root();
    let manifest: Manifest = serde_json::from_str(
        &std::fs::read_to_string(root.join("fixtures/valid/manifest.json")).unwrap(),
    )
    .unwrap();
    let project: ProjectConfig = serde_json::from_str(
        &std::fs::read_to_string(root.join("fixtures/valid/project.json")).unwrap(),
    )
    .unwrap();
    let scene: Scene = serde_json::from_str(
        &std::fs::read_to_string(root.join("fixtures/valid/scene.json")).unwrap(),
    )
    .unwrap();
    let test: RgeTest = serde_json::from_str(
        &std::fs::read_to_string(root.join("fixtures/valid/rgetest.json")).unwrap(),
    )
    .unwrap();

    let mut scenes = BTreeMap::new();
    scenes.insert("scenes/level_1.json".to_string(), scene);

    let mut scripts = BTreeMap::new();
    scripts.insert(
        "scripts/player_controller.rhai".to_string(),
        "fn on_update(dt) { /* starter movement hook */ }\n".to_string(),
    );

    let mut tests = BTreeMap::new();
    tests.insert("tests/smoke_jump.rgetest.json".to_string(), test);

    let mut assets = BTreeMap::new();
    assets.insert("assets/sprites/hero.png".to_string(), MINIMAL_PNG.to_vec());

    RgeProject {
        manifest,
        project,
        scenes,
        scripts,
        tests,
        assets,
        metadata: BTreeMap::new(),
    }
}

#[test]
fn valid_json_fixtures_round_trip() {
    let root = repo_root();

    let m_raw = std::fs::read_to_string(root.join("fixtures/valid/manifest.json")).unwrap();
    let m: Manifest = serde_json::from_str(&m_raw).unwrap();
    let m2: Manifest = serde_json::from_str(&serde_json::to_string(&m).unwrap()).unwrap();
    assert_eq!(m, m2);

    let p_raw = std::fs::read_to_string(root.join("fixtures/valid/project.json")).unwrap();
    let p: ProjectConfig = serde_json::from_str(&p_raw).unwrap();
    let p2: ProjectConfig = serde_json::from_str(&serde_json::to_string(&p).unwrap()).unwrap();
    assert_eq!(p, p2);

    let s_raw = std::fs::read_to_string(root.join("fixtures/valid/scene.json")).unwrap();
    let s: Scene = serde_json::from_str(&s_raw).unwrap();
    let s2: Scene = serde_json::from_str(&serde_json::to_string(&s).unwrap()).unwrap();
    assert_eq!(s, s2);

    let t_raw = std::fs::read_to_string(root.join("fixtures/valid/rgetest.json")).unwrap();
    let t: RgeTest = serde_json::from_str(&t_raw).unwrap();
    let t2: RgeTest = serde_json::from_str(&serde_json::to_string(&t).unwrap()).unwrap();
    assert_eq!(t, t2);
}

#[test]
fn invalid_project_orientation_fails_deserialization() {
    let root = repo_root();
    let raw = std::fs::read_to_string(root.join("fixtures/invalid/project_bad_orientation.json"))
        .unwrap();
    let res: Result<ProjectConfig, _> = serde_json::from_str(&raw);
    assert!(res.is_err());
}

#[test]
fn archive_round_trip_and_atomic_backup() {
    let dir = tempdir().unwrap();
    let archive_path = dir.path().join("starter.rge");

    let mut proj = sample_project();
    RgeArchive::save_atomic(&mut proj, &archive_path).expect("initial save should succeed");
    assert!(archive_path.exists());
    let first_bytes = std::fs::read(&archive_path).unwrap();

    let loaded = RgeArchive::open_and_validate(&archive_path, &ArchiveLimits::default())
        .expect("saved archive should open and validate cleanly");
    assert_eq!(loaded, proj);

    // Modify and overwrite to verify backup preservation
    proj.project.name = "Starter Platformer v2".to_string();
    RgeArchive::save_atomic(&mut proj, &archive_path).expect("overwrite save should succeed");

    let bak_path = dir.path().join("starter.rge.bak");
    assert!(bak_path.exists(), "overwrite must preserve .bak backup");
    assert_eq!(std::fs::read(&bak_path).unwrap(), first_bytes);

    let reloaded = RgeArchive::open_and_validate(&archive_path, &ArchiveLimits::default()).unwrap();
    assert_eq!(reloaded.project.name, "Starter Platformer v2");
}

#[test]
fn rejects_zip_slip_path_traversal() {
    let mut buf = Cursor::new(Vec::new());
    {
        let mut zip = ZipWriter::new(&mut buf);
        let opts = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);
        zip.start_file("../escape.txt", opts).unwrap();
        zip.write_all(b"evil").unwrap();
        zip.finish().unwrap();
    }
    let bytes = buf.into_inner();
    let len = bytes.len() as u64;
    let err = RgeArchive::read_and_validate(Cursor::new(bytes), len, &ArchiveLimits::default())
        .expect_err("ZIP slip must be rejected");
    assert!(matches!(err, FormatError::InvalidPath { .. }));
}

#[test]
fn rejects_symlink_entry() {
    let mut buf = Cursor::new(Vec::new());
    {
        let mut zip = ZipWriter::new(&mut buf);
        let opts = SimpleFileOptions::default().compression_method(CompressionMethod::Stored);
        zip.add_symlink("scripts/link.rhai", "/etc/passwd", opts)
            .unwrap();
        zip.finish().unwrap();
    }
    let bytes = buf.into_inner();
    let len = bytes.len() as u64;
    let err = RgeArchive::read_and_validate(Cursor::new(bytes), len, &ArchiveLimits::default())
        .expect_err("symlink entry must be rejected");
    assert!(matches!(err, FormatError::SymlinkForbidden { .. }));
}

#[test]
fn rejects_deflate_bomb_ratio() {
    let mut buf = Cursor::new(Vec::new());
    {
        let mut zip = ZipWriter::new(&mut buf);
        let opts = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);
        zip.start_file("assets/sprites/bomb.bin", opts).unwrap();
        // 512 KiB of zeroes compresses to ~500 bytes (> 1000:1 ratio)
        let zeroes = vec![0u8; 512 * 1024];
        zip.write_all(&zeroes).unwrap();
        zip.finish().unwrap();
    }
    let bytes = buf.into_inner();
    let len = bytes.len() as u64;
    let err = RgeArchive::read_and_validate(Cursor::new(bytes), len, &ArchiveLimits::default())
        .expect_err("deflate bomb must be rejected");
    assert!(matches!(err, FormatError::CompressionRatioExceeded { .. }));
}

#[test]
fn rejects_duplicate_entries() {
    let mut buf = Cursor::new(Vec::new());
    {
        let mut zip = ZipWriter::new(&mut buf);
        let opts = SimpleFileOptions::default().compression_method(CompressionMethod::Stored);
        zip.start_file("project.json", opts).unwrap();
        zip.write_all(b"{}").unwrap();
        zip.start_file("project.jsom", opts).unwrap();
        zip.write_all(b"{}").unwrap();
        zip.finish().unwrap();
    }
    // Mutate raw ZIP bytes so both local header and central directory name the second entry `project.json`
    let mut bytes = buf.into_inner();
    let needle = b"project.jsom";
    let replacement = b"project.json";
    for i in 0..=bytes.len().saturating_sub(needle.len()) {
        if &bytes[i..i + needle.len()] == needle {
            bytes[i..i + needle.len()].copy_from_slice(replacement);
        }
    }

    let len = bytes.len() as u64;
    let err = RgeArchive::read_and_validate(Cursor::new(bytes), len, &ArchiveLimits::default())
        .expect_err("duplicate entries must be rejected");
    assert!(
        matches!(err, FormatError::DuplicateEntry { .. }),
        "actual err: {err:?}"
    );
}

#[test]
fn rejects_tampered_sha256_hash() {
    let mut proj = sample_project();
    let project_bytes = serde_json::to_vec(&proj.project).unwrap();
    proj.manifest.sha256_entries.clear();
    proj.manifest
        .sha256_entries
        .insert("project.json".to_string(), sha256_hex(&project_bytes));

    let manifest_bytes = serde_json::to_vec(&proj.manifest).unwrap();

    // Tamper with project.json after computing manifest hash
    let mut tampered = project_bytes;
    tampered.push(b' ');

    let mut buf = Cursor::new(Vec::new());
    {
        let mut zip = ZipWriter::new(&mut buf);
        let opts = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);
        zip.start_file("manifest.json", opts).unwrap();
        zip.write_all(&manifest_bytes).unwrap();
        zip.start_file("project.json", opts).unwrap();
        zip.write_all(&tampered).unwrap();
        zip.finish().unwrap();
    }
    let bytes = buf.into_inner();
    let len = bytes.len() as u64;
    let err = RgeArchive::read_and_validate(Cursor::new(bytes), len, &ArchiveLimits::default())
        .expect_err("tampered hash must be rejected");
    assert!(matches!(err, FormatError::HashMismatch { .. }));
}

#[test]
fn validator_catches_duplicate_ids_cycles_nan_and_missing_refs() {
    let mut proj = sample_project();
    let scene = proj.scenes.get_mut("scenes/level_1.json").unwrap();

    // Duplicate entity ID
    let mut clone = scene.entities[0].clone();
    clone.transform.position[0] = f32::NAN;
    scene.entities.push(clone);

    // Parent cycle: ent_a -> ent_b -> ent_a
    let mut ent_a = scene.entities[0].clone();
    ent_a.id = "ent_a".to_string();
    ent_a.parent_id = Some("ent_b".to_string());
    ent_a.sprite.as_mut().unwrap().asset_path = "assets/sprites/missing.png".to_string();
    ent_a.scripts[0].path = "scripts/missing.rhai".to_string();

    let mut ent_b = scene.entities[0].clone();
    ent_b.id = "ent_b".to_string();
    ent_b.parent_id = Some("ent_a".to_string());

    scene.entities.push(ent_a);
    scene.entities.push(ent_b);

    let report = validate_project(&proj);
    assert!(!report.is_ok());

    let codes: Vec<&str> = report.diagnostics.iter().map(|d| d.code.as_str()).collect();
    assert!(codes.contains(&"E_DUPLICATE_ENTITY_ID"), "got: {codes:?}");
    assert!(codes.contains(&"E_NON_FINITE_TRANSFORM"), "got: {codes:?}");
    assert!(codes.contains(&"E_PARENT_CYCLE"), "got: {codes:?}");
    assert!(codes.contains(&"E_MISSING_ASSET"), "got: {codes:?}");
    assert!(codes.contains(&"E_MISSING_SCRIPT"), "got: {codes:?}");
}
