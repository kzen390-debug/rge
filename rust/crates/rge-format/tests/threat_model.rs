use rge_format::{sha256_hex, ArchiveLimits, FormatError, RgeArchive};
use std::io::{Cursor, Write};
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, ZipWriter};

fn build_zip(entries: &[(&str, &[u8], CompressionMethod, Option<u32>)]) -> Vec<u8> {
    let mut cursor = Cursor::new(Vec::new());
    {
        let mut writer = ZipWriter::new(&mut cursor);
        for (name, bytes, method, unix_mode) in entries {
            let mut opts = SimpleFileOptions::default().compression_method(*method);
            if let Some(mode) = unix_mode {
                opts = opts.unix_permissions(*mode);
            }
            writer.start_file(*name, opts).expect("start zip entry");
            writer.write_all(bytes).expect("write zip entry");
        }
        writer.finish().expect("finish zip");
    }
    cursor.into_inner()
}

fn minimal_manifest_for(entries: &[(&str, &[u8])]) -> Vec<u8> {
    let mut hashes = serde_json::Map::new();
    for (path, bytes) in entries {
        hashes.insert(
            (*path).to_string(),
            serde_json::Value::String(sha256_hex(bytes)),
        );
    }
    serde_json::json!({
        "magic": "RGE_ARCHIVE_V1",
        "format_version": 1,
        "min_engine_version": "0.1.0",
        "project_id": "proj_threat_test",
        "created_utc": "2026-01-01T00:00:00Z",
        "modified_utc": "2026-01-01T00:00:00Z",
        "entry_project_file": "project.json",
        "sha256_entries": hashes,
    })
    .to_string()
    .into_bytes()
}

#[test]
fn rejects_zip_slip_traversal_backslash_absolute_drive_and_null_byte_paths() {
    let evil_paths = [
        "../escape.txt",
        "scenes/../../etc/passwd",
        "/etc/passwd",
        "scripts\\evil.rhai",
        "C:evil.json",
        "scripts/bad\0.rhai",
        "scenes/./main.json",
    ];

    for bad_path in evil_paths {
        let zip_bytes = build_zip(&[(bad_path, b"evil", CompressionMethod::Stored, None)]);
        let err = RgeArchive::read_and_validate(
            Cursor::new(&zip_bytes),
            zip_bytes.len() as u64,
            &ArchiveLimits::default(),
        )
        .expect_err(&format!("expected InvalidPath for {bad_path:?}"));

        assert!(
            matches!(err, FormatError::InvalidPath { .. }),
            "unexpected error for {bad_path:?}: {err:?}"
        );
    }
}

#[test]
fn rejects_posix_symlink_entries_in_archive() {
    let mut cursor = Cursor::new(Vec::new());
    {
        let mut writer = ZipWriter::new(&mut cursor);
        writer
            .add_symlink(
                "assets/link.png",
                "/etc/passwd",
                SimpleFileOptions::default().compression_method(CompressionMethod::Stored),
            )
            .expect("add symlink");
        writer.finish().expect("finish zip");
    }
    let zip_bytes = cursor.into_inner();
    let err = RgeArchive::read_and_validate(
        Cursor::new(&zip_bytes),
        zip_bytes.len() as u64,
        &ArchiveLimits::default(),
    )
    .expect_err("symlink entry must be rejected");

    assert!(
        matches!(err, FormatError::SymlinkForbidden { .. }),
        "unexpected error: {err:?}"
    );
}

#[test]
fn rejects_deflate_zip_bomb_exceeding_compression_ratio_cap() {
    // 1 MiB of zero bytes compresses down to ~1 KiB (~1000:1 ratio > 100:1 cap).
    let payload = vec![0u8; 1_024 * 1_024];
    let zip_bytes = build_zip(&[(
        "assets/bomb.bin",
        &payload,
        CompressionMethod::Deflated,
        None,
    )]);
    let err = RgeArchive::read_and_validate(
        Cursor::new(&zip_bytes),
        zip_bytes.len() as u64,
        &ArchiveLimits::default(),
    )
    .expect_err("deflate bomb must be rejected");

    assert!(
        matches!(err, FormatError::CompressionRatioExceeded { .. }),
        "unexpected error: {err:?}"
    );
}

#[test]
fn rejects_oversized_text_entry_above_per_entry_limit() {
    let limits = ArchiveLimits {
        max_text_bytes: 4_096,
        max_compression_ratio: 10_000.0,
        ..ArchiveLimits::default()
    };
    let big_script = vec![b'a'; 8_192];
    let zip_bytes = build_zip(&[(
        "scripts/huge.rhai",
        &big_script,
        CompressionMethod::Stored,
        None,
    )]);
    let err =
        RgeArchive::read_and_validate(Cursor::new(&zip_bytes), zip_bytes.len() as u64, &limits)
            .expect_err("oversized text entry must be rejected");

    assert!(
        matches!(err, FormatError::EntryTooLarge { .. }),
        "unexpected error: {err:?}"
    );
}

#[test]
fn rejects_total_uncompressed_budget_exceeded() {
    let limits = ArchiveLimits {
        max_uncompressed_bytes: 10_000,
        max_asset_bytes: 8_000,
        ..ArchiveLimits::default()
    };
    let chunk_a = vec![0x42u8; 6_000];
    let chunk_b = vec![0x43u8; 6_000];
    let zip_bytes = build_zip(&[
        ("assets/a.bin", &chunk_a, CompressionMethod::Stored, None),
        ("assets/b.bin", &chunk_b, CompressionMethod::Stored, None),
    ]);
    let err =
        RgeArchive::read_and_validate(Cursor::new(&zip_bytes), zip_bytes.len() as u64, &limits)
            .expect_err("uncompressed budget overrun must be rejected");

    assert!(
        matches!(err, FormatError::UncompressedLimitExceeded { .. }),
        "unexpected error: {err:?}"
    );
}

#[test]
fn rejects_tampered_sha256_and_unrecognized_top_level_directory() {
    let project_json = include_bytes!("../../../../fixtures/valid/project.json");
    let manifest_with_bad_hash = serde_json::json!({
        "magic": "RGE_ARCHIVE_V1",
        "format_version": 1,
        "min_engine_version": "0.1.0",
        "project_id": "proj_threat_test",
        "created_utc": "2026-01-01T00:00:00Z",
        "modified_utc": "2026-01-01T00:00:00Z",
        "entry_project_file": "project.json",
        "sha256_entries": {
            "project.json": "0000000000000000000000000000000000000000000000000000000000000000"
        }
    })
    .to_string()
    .into_bytes();

    let tampered_zip = build_zip(&[
        (
            "manifest.json",
            &manifest_with_bad_hash,
            CompressionMethod::Stored,
            None,
        ),
        (
            "project.json",
            project_json,
            CompressionMethod::Stored,
            None,
        ),
    ]);
    let err = RgeArchive::read_and_validate(
        Cursor::new(&tampered_zip),
        tampered_zip.len() as u64,
        &ArchiveLimits::default(),
    )
    .expect_err("SHA-256 mismatch must fail");
    assert!(
        matches!(err, FormatError::HashMismatch { .. }),
        "got {err:?}"
    );

    // Valid SHA-256 but forbidden top-level directory (`secrets/api_key.txt`)
    let secret = b"sk-or-v1-should-never-be-in-rge";
    let entries: Vec<(&str, &[u8])> = vec![
        ("project.json", project_json),
        ("secrets/api_key.txt", secret),
    ];
    let manifest = minimal_manifest_for(&entries);
    let rogue_dir_zip = build_zip(&[
        ("manifest.json", &manifest, CompressionMethod::Stored, None),
        (
            "project.json",
            project_json,
            CompressionMethod::Stored,
            None,
        ),
        (
            "secrets/api_key.txt",
            secret,
            CompressionMethod::Stored,
            None,
        ),
    ]);
    let err2 = RgeArchive::read_and_validate(
        Cursor::new(&rogue_dir_zip),
        rogue_dir_zip.len() as u64,
        &ArchiveLimits::default(),
    )
    .expect_err("unrecognized top-level directory must be rejected");
    assert!(
        matches!(err2, FormatError::InvalidPath { .. }),
        "got {err2:?}"
    );
}

#[test]
fn rejects_corrupt_or_truncated_non_zip_payloads() {
    let garbage = b"not-a-valid-zip-archive-at-all";
    let err = RgeArchive::read_and_validate(
        Cursor::new(garbage),
        garbage.len() as u64,
        &ArchiveLimits::default(),
    )
    .expect_err("corrupt non-zip bytes must be rejected cleanly");
    assert!(matches!(err, FormatError::Zip(_)), "got {err:?}");
}
