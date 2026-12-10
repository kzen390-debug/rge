use crate::error::FormatError;
use crate::model::{Manifest, ProjectConfig, RgeTest, Scene};
use crate::validate::validate_project;
use crate::{RGE_ARCHIVE_MAGIC_V1, RGE_FORMAT_VERSION};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, HashSet};
use std::fs::{self, File};
use std::io::{Read, Seek, Write};
use std::path::{Path, PathBuf};
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, ZipArchive, ZipWriter};

/// Security and resource limits enforced when reading `.rge` ZIP archives.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ArchiveLimits {
    pub max_archive_bytes: u64,
    pub max_uncompressed_bytes: u64,
    pub max_compression_ratio: f64,
    pub max_entries: usize,
    pub max_asset_bytes: u64,
    pub max_text_bytes: u64,
}

impl Default for ArchiveLimits {
    fn default() -> Self {
        Self {
            max_archive_bytes: 100 * 1024 * 1024,      // 100 MB
            max_uncompressed_bytes: 250 * 1024 * 1024, // 250 MB
            max_compression_ratio: 100.0,
            max_entries: 2_000,
            max_asset_bytes: 16 * 1024 * 1024, // 16 MB
            max_text_bytes: 2 * 1024 * 1024,   // 2 MB
        }
    }
}

/// Complete in-memory representation of a validated `.rge` project archive.
#[derive(Debug, Clone, PartialEq)]
pub struct RgeProject {
    pub manifest: Manifest,
    pub project: ProjectConfig,
    pub scenes: BTreeMap<String, Scene>,
    pub scripts: BTreeMap<String, String>,
    pub tests: BTreeMap<String, RgeTest>,
    pub assets: BTreeMap<String, Vec<u8>>,
    pub metadata: BTreeMap<String, Vec<u8>>,
}

/// Reader and atomic writer for `.rge` ZIP containers.
pub struct RgeArchive;

/// Computes lowercase hex-encoded SHA-256 digest of a byte slice.
pub fn sha256_hex(bytes: &[u8]) -> String {
    let digest = Sha256::digest(bytes);
    let mut out = String::with_capacity(64);
    const HEX: &[u8; 16] = b"0123456789abcdef";
    for b in digest {
        out.push(HEX[(b >> 4) as usize] as char);
        out.push(HEX[(b & 0x0f) as usize] as char);
    }
    out
}

/// Validates that an archive entry path is canonical, relative, and free of traversal attacks.
pub fn validate_entry_path(path: &str) -> Result<(), FormatError> {
    if path.is_empty() {
        return Err(FormatError::InvalidPath {
            path: path.to_string(),
            reason: "empty path".to_string(),
        });
    }
    if path.contains('\0') {
        return Err(FormatError::InvalidPath {
            path: path.to_string(),
            reason: "null byte forbidden".to_string(),
        });
    }
    if path.contains('\\') {
        return Err(FormatError::InvalidPath {
            path: path.to_string(),
            reason: "backslash separator forbidden".to_string(),
        });
    }
    if path.starts_with('/') {
        return Err(FormatError::InvalidPath {
            path: path.to_string(),
            reason: "absolute path forbidden".to_string(),
        });
    }
    if path.ends_with('/') {
        return Err(FormatError::InvalidPath {
            path: path.to_string(),
            reason: "trailing slash not allowed on file entries".to_string(),
        });
    }
    if path.as_bytes().get(1) == Some(&b':') {
        return Err(FormatError::InvalidPath {
            path: path.to_string(),
            reason: "drive-letter prefix forbidden".to_string(),
        });
    }
    for segment in path.split('/') {
        if segment.is_empty() || segment == "." || segment == ".." {
            return Err(FormatError::InvalidPath {
                path: path.to_string(),
                reason: format!("forbidden path segment `{segment}`"),
            });
        }
    }
    Ok(())
}

fn is_text_entry(path: &str) -> bool {
    path.ends_with(".json")
        || path.ends_with(".rhai")
        || path.ends_with(".txt")
        || path.ends_with(".md")
}

fn is_stored_media(path: &str) -> bool {
    let lower = path.to_ascii_lowercase();
    lower.ends_with(".png")
        || lower.ends_with(".webp")
        || lower.ends_with(".ogg")
        || lower.ends_with(".wav")
        || lower.ends_with(".mp3")
        || lower.ends_with(".jpg")
        || lower.ends_with(".jpeg")
}

/// Scans raw ZIP central directory records (`PK\x01\x02`) to detect duplicate entry names
/// before `zip::ZipArchive` can silently deduplicate them in its internal map.
fn scan_central_directory_for_duplicates<R: Read + Seek>(
    reader: &mut R,
) -> Result<(), FormatError> {
    use std::io::SeekFrom;

    let file_len = reader.seek(SeekFrom::End(0))?;
    let tail_len = file_len.min(65_557) as usize;
    reader.seek(SeekFrom::Start(file_len - tail_len as u64))?;
    let mut tail = vec![0u8; tail_len];
    reader.read_exact(&mut tail)?;

    // Locate End of Central Directory (EOCD) signature `PK\x05\x06` from the end
    let eocd_pos = (0..=tail.len().saturating_sub(22))
        .rev()
        .find(|&i| tail[i..i + 4] == [0x50, 0x4b, 0x05, 0x06]);

    if let Some(pos) = eocd_pos {
        let total_entries = u16::from_le_bytes([tail[pos + 10], tail[pos + 11]]) as usize;
        let cd_offset = u32::from_le_bytes([
            tail[pos + 16],
            tail[pos + 17],
            tail[pos + 18],
            tail[pos + 19],
        ]) as u64;

        // Only scan standard 32-bit EOCD (ZIP64 sentinel 0xFFFF / 0xFFFF_FFFF falls through)
        if total_entries != 0xFFFF && cd_offset != 0xFFFF_FFFF && cd_offset < file_len {
            reader.seek(SeekFrom::Start(cd_offset))?;
            let mut seen = HashSet::with_capacity(total_entries.min(4096));
            for _ in 0..total_entries {
                let mut hdr = [0u8; 46];
                if reader.read_exact(&mut hdr).is_err() {
                    break;
                }
                if hdr[0..4] != [0x50, 0x4b, 0x01, 0x02] {
                    break;
                }
                let name_len = u16::from_le_bytes([hdr[28], hdr[29]]) as usize;
                let extra_len = u16::from_le_bytes([hdr[30], hdr[31]]) as i64;
                let comment_len = u16::from_le_bytes([hdr[32], hdr[33]]) as i64;

                let mut name_bytes = vec![0u8; name_len];
                reader.read_exact(&mut name_bytes)?;
                let name = String::from_utf8_lossy(&name_bytes).into_owned();
                if !seen.insert(name.clone()) {
                    return Err(FormatError::DuplicateEntry { path: name });
                }
                reader.seek(SeekFrom::Current(extra_len + comment_len))?;
            }
        }
    }

    reader.seek(SeekFrom::Start(0))?;
    Ok(())
}

impl RgeArchive {
    /// Opens a `.rge` archive from disk, enforcing all security limits, SHA-256 digests,
    /// schema deserialization, and referential integrity checks.
    pub fn open_and_validate(
        path: impl AsRef<Path>,
        limits: &ArchiveLimits,
    ) -> Result<RgeProject, FormatError> {
        let path = path.as_ref();
        let meta = fs::metadata(path)?;
        if meta.len() > limits.max_archive_bytes {
            return Err(FormatError::ArchiveTooLarge {
                size_bytes: meta.len(),
                max_bytes: limits.max_archive_bytes,
            });
        }
        let file = File::open(path)?;
        Self::read_and_validate(file, meta.len(), limits)
    }

    /// Reads and validates a `.rge` archive from any seekable reader.
    pub fn read_and_validate<R: Read + Seek>(
        mut reader: R,
        archive_size_bytes: u64,
        limits: &ArchiveLimits,
    ) -> Result<RgeProject, FormatError> {
        if archive_size_bytes > limits.max_archive_bytes {
            return Err(FormatError::ArchiveTooLarge {
                size_bytes: archive_size_bytes,
                max_bytes: limits.max_archive_bytes,
            });
        }

        scan_central_directory_for_duplicates(&mut reader)?;

        let mut archive = ZipArchive::new(reader).map_err(|err| {
            if let zip::result::ZipError::InvalidArchive(msg) = &err {
                if msg.to_ascii_lowercase().contains("duplicate") {
                    return FormatError::DuplicateEntry {
                        path: msg.to_string(),
                    };
                }
            }
            FormatError::Zip(err)
        })?;
        let entry_count = archive.len();
        if entry_count > limits.max_entries {
            return Err(FormatError::TooManyEntries {
                count: entry_count,
                max_entries: limits.max_entries,
            });
        }

        let mut seen_paths: HashSet<String> = HashSet::with_capacity(entry_count);
        let mut raw_entries: BTreeMap<String, Vec<u8>> = BTreeMap::new();
        let mut total_uncompressed: u64 = 0;

        for idx in 0..entry_count {
            let entry = archive.by_index(idx)?;
            let name = entry.name().to_string();

            // Check symlink via POSIX file mode bits (0o120000 = S_IFLNK)
            if let Some(mode) = entry.unix_mode() {
                if (mode & 0o170_000) == 0o120_000 {
                    return Err(FormatError::SymlinkForbidden { path: name });
                }
            }

            if entry.is_dir() {
                // Validate directory path components without trailing slash, then skip
                let trimmed = name.trim_end_matches('/');
                if !trimmed.is_empty() {
                    validate_entry_path(trimmed)?;
                }
                continue;
            }

            validate_entry_path(&name)?;

            if !seen_paths.insert(name.clone()) {
                return Err(FormatError::DuplicateEntry { path: name });
            }

            let per_entry_limit = if is_text_entry(&name) {
                limits.max_text_bytes
            } else {
                limits.max_asset_bytes
            };

            let compressed_size = entry.compressed_size();
            let remaining_budget = limits
                .max_uncompressed_bytes
                .saturating_sub(total_uncompressed);
            let read_cap = per_entry_limit.min(remaining_budget);

            // Stream at most read_cap + 1 bytes to detect oversized entries without unbounded allocation.
            let mut limited_reader = entry.take(read_cap.saturating_add(1));
            let mut buf = Vec::new();
            limited_reader.read_to_end(&mut buf)?;

            let actual_len = buf.len() as u64;
            if actual_len > per_entry_limit {
                return Err(FormatError::EntryTooLarge {
                    path: name,
                    size_bytes: actual_len,
                    max_bytes: per_entry_limit,
                });
            }

            total_uncompressed = total_uncompressed.saturating_add(actual_len);
            if total_uncompressed > limits.max_uncompressed_bytes {
                return Err(FormatError::UncompressedLimitExceeded {
                    total_bytes: total_uncompressed,
                    max_bytes: limits.max_uncompressed_bytes,
                });
            }

            // Guard against deflate bombs on non-trivial entries (> 1 KiB).
            if actual_len > 1024 {
                let denom = compressed_size.max(1) as f64;
                let ratio = (actual_len as f64) / denom;
                if ratio > limits.max_compression_ratio {
                    return Err(FormatError::CompressionRatioExceeded {
                        path: name,
                        ratio,
                        max_ratio: limits.max_compression_ratio,
                    });
                }
            }

            raw_entries.insert(name, buf);
        }

        // Parse and check manifest.json first
        let manifest_bytes = raw_entries.remove("manifest.json").ok_or_else(|| {
            FormatError::MissingRequiredEntry {
                path: "manifest.json".to_string(),
            }
        })?;

        let manifest: Manifest =
            serde_json::from_slice(&manifest_bytes).map_err(|source| FormatError::Json {
                path: "manifest.json".to_string(),
                source,
            })?;

        if manifest.magic != RGE_ARCHIVE_MAGIC_V1 {
            return Err(FormatError::InvalidMagic {
                expected: RGE_ARCHIVE_MAGIC_V1.to_string(),
                found: manifest.magic,
            });
        }
        if manifest.format_version != RGE_FORMAT_VERSION {
            return Err(FormatError::UnsupportedFormatVersion {
                found: manifest.format_version,
                max_supported: RGE_FORMAT_VERSION,
            });
        }

        // Verify SHA-256 digests for every non-manifest entry (1-to-1 match)
        for (entry_path, bytes) in &raw_entries {
            let expected = manifest.sha256_entries.get(entry_path).ok_or_else(|| {
                FormatError::MissingHashEntry {
                    path: entry_path.clone(),
                }
            })?;
            let actual = sha256_hex(bytes);
            if &actual != expected {
                return Err(FormatError::HashMismatch {
                    path: entry_path.clone(),
                    expected: expected.clone(),
                    actual,
                });
            }
        }
        for manifest_path in manifest.sha256_entries.keys() {
            if !raw_entries.contains_key(manifest_path) {
                return Err(FormatError::ExtraHashEntry {
                    path: manifest_path.clone(),
                });
            }
        }

        // Parse project.json
        let project_bytes = raw_entries.remove("project.json").ok_or_else(|| {
            FormatError::MissingRequiredEntry {
                path: "project.json".to_string(),
            }
        })?;
        let project: ProjectConfig =
            serde_json::from_slice(&project_bytes).map_err(|source| FormatError::Json {
                path: "project.json".to_string(),
                source,
            })?;

        let mut scenes = BTreeMap::new();
        let mut scripts = BTreeMap::new();
        let mut tests = BTreeMap::new();
        let mut assets = BTreeMap::new();
        let mut metadata = BTreeMap::new();

        for (entry_path, bytes) in raw_entries {
            if entry_path.starts_with("scenes/") && entry_path.ends_with(".json") {
                let scene: Scene =
                    serde_json::from_slice(&bytes).map_err(|source| FormatError::Json {
                        path: entry_path.clone(),
                        source,
                    })?;
                scenes.insert(entry_path, scene);
            } else if entry_path.starts_with("scripts/") && entry_path.ends_with(".rhai") {
                let script_src = String::from_utf8(bytes).map_err(|source| FormatError::Utf8 {
                    path: entry_path.clone(),
                    source,
                })?;
                scripts.insert(entry_path, script_src);
            } else if entry_path.starts_with("tests/") && entry_path.ends_with(".rgetest.json") {
                let test: RgeTest =
                    serde_json::from_slice(&bytes).map_err(|source| FormatError::Json {
                        path: entry_path.clone(),
                        source,
                    })?;
                tests.insert(entry_path, test);
            } else if entry_path.starts_with("assets/") {
                assets.insert(entry_path, bytes);
            } else if entry_path.starts_with("metadata/") {
                metadata.insert(entry_path, bytes);
            } else {
                return Err(FormatError::InvalidPath {
                    path: entry_path,
                    reason: "entry does not belong to a recognized .rge directory".to_string(),
                });
            }
        }

        let rge_project = RgeProject {
            manifest,
            project,
            scenes,
            scripts,
            tests,
            assets,
            metadata,
        };

        let report = validate_project(&rge_project);
        if !report.is_ok() {
            return Err(FormatError::ValidationFailed(report));
        }

        Ok(rge_project)
    }

    /// Validates, recomputes all SHA-256 digests, and serializes a `.rge` archive into memory.
    pub fn write_to_bytes(project: &mut RgeProject) -> Result<Vec<u8>, FormatError> {
        // Validate project invariants before serializing.
        let report = validate_project(project);
        if !report.is_ok() {
            return Err(FormatError::ValidationFailed(report));
        }

        let (manifest_bytes, payloads) = Self::collect_archive_payloads(project)?;
        let mut cursor = std::io::Cursor::new(Vec::new());
        {
            let mut zip = ZipWriter::new(&mut cursor);
            Self::write_zip_entries(&mut zip, &manifest_bytes, &payloads)?;
            zip.finish()?;
        }
        Ok(cursor.into_inner())
    }

    #[allow(clippy::type_complexity)]
    fn collect_archive_payloads(
        project: &mut RgeProject,
    ) -> Result<(Vec<u8>, BTreeMap<String, Vec<u8>>), FormatError> {
        let mut payloads: BTreeMap<String, Vec<u8>> = BTreeMap::new();

        let project_bytes =
            serde_json::to_vec_pretty(&project.project).map_err(|source| FormatError::Json {
                path: "project.json".to_string(),
                source,
            })?;
        payloads.insert("project.json".to_string(), project_bytes);

        for (path, scene) in &project.scenes {
            validate_entry_path(path)?;
            let bytes = serde_json::to_vec_pretty(scene).map_err(|source| FormatError::Json {
                path: path.clone(),
                source,
            })?;
            payloads.insert(path.clone(), bytes);
        }
        for (path, script) in &project.scripts {
            validate_entry_path(path)?;
            payloads.insert(path.clone(), script.as_bytes().to_vec());
        }
        for (path, test) in &project.tests {
            validate_entry_path(path)?;
            let bytes = serde_json::to_vec_pretty(test).map_err(|source| FormatError::Json {
                path: path.clone(),
                source,
            })?;
            payloads.insert(path.clone(), bytes);
        }
        for (path, bytes) in &project.assets {
            validate_entry_path(path)?;
            payloads.insert(path.clone(), bytes.clone());
        }
        for (path, bytes) in &project.metadata {
            validate_entry_path(path)?;
            payloads.insert(path.clone(), bytes.clone());
        }

        let mut sha_map = BTreeMap::new();
        for (path, bytes) in &payloads {
            sha_map.insert(path.clone(), sha256_hex(bytes));
        }
        project.manifest.sha256_entries = sha_map;

        let manifest_bytes =
            serde_json::to_vec_pretty(&project.manifest).map_err(|source| FormatError::Json {
                path: "manifest.json".to_string(),
                source,
            })?;

        Ok((manifest_bytes, payloads))
    }

    fn write_zip_entries<W: Write + Seek>(
        zip: &mut ZipWriter<W>,
        manifest_bytes: &[u8],
        payloads: &BTreeMap<String, Vec<u8>>,
    ) -> Result<(), FormatError> {
        let deflate_opts = SimpleFileOptions::default()
            .compression_method(CompressionMethod::Deflated)
            .unix_permissions(0o644);
        let stored_opts = SimpleFileOptions::default()
            .compression_method(CompressionMethod::Stored)
            .unix_permissions(0o644);

        zip.start_file("manifest.json", deflate_opts)?;
        zip.write_all(manifest_bytes)?;

        for (path, bytes) in payloads {
            let opts = if is_stored_media(path) {
                stored_opts
            } else {
                deflate_opts
            };
            zip.start_file(path, opts)?;
            zip.write_all(bytes)?;
        }
        Ok(())
    }

    /// Validates, recomputes all SHA-256 digests, and atomically writes a `.rge` archive.
    /// When overwriting an existing file, writes a sibling `.bak` backup before renaming.
    pub fn save_atomic(
        project: &mut RgeProject,
        dest: impl AsRef<Path>,
    ) -> Result<(), FormatError> {
        let dest = dest.as_ref();

        // Validate project invariants before touching the filesystem.
        let report = validate_project(project);
        if !report.is_ok() {
            return Err(FormatError::ValidationFailed(report));
        }

        let (manifest_bytes, payloads) = Self::collect_archive_payloads(project)?;

        // Prepare sibling temp path for atomic rename
        let parent = dest.parent().unwrap_or_else(|| Path::new("."));
        fs::create_dir_all(parent)?;
        let file_name = dest
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or("project.rge");
        let tmp_path: PathBuf = parent.join(format!(".{file_name}.tmp"));
        let bak_path: PathBuf = parent.join(format!("{file_name}.bak"));

        {
            let tmp_file = File::create(&tmp_path)?;
            let mut zip = ZipWriter::new(tmp_file);
            Self::write_zip_entries(&mut zip, &manifest_bytes, &payloads)?;
            let finished_file = zip.finish()?;
            finished_file.sync_all()?;
        }

        // Preserve existing file as .bak before atomic replacement
        if dest.exists() {
            fs::copy(dest, &bak_path)?;
        }

        fs::rename(&tmp_path, dest)?;
        Ok(())
    }
}
