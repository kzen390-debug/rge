use crate::validate::ValidationReport;
use thiserror::Error;

/// Typed error enum for `.rge` archive parsing, security enforcement, validation, and migration.
#[derive(Debug, Error)]
pub enum FormatError {
    #[error("I/O error: {0}")]
    Io(#[from] std::io::Error),

    #[error("JSON parse error in `{path}`: {source}")]
    Json {
        path: String,
        #[source]
        source: serde_json::Error,
    },

    #[error("UTF-8 decode error in `{path}`: {source}")]
    Utf8 {
        path: String,
        #[source]
        source: std::string::FromUtf8Error,
    },

    #[error("ZIP archive error: {0}")]
    Zip(#[from] zip::result::ZipError),

    #[error("invalid archive magic: expected `{expected}`, found `{found}`")]
    InvalidMagic { expected: String, found: String },

    #[error("unsupported format version {found} (max supported: {max_supported})")]
    UnsupportedFormatVersion { found: u32, max_supported: u32 },

    #[error("invalid archive entry path `{path}`: {reason}")]
    InvalidPath { path: String, reason: String },

    #[error("duplicate archive entry path `{path}`")]
    DuplicateEntry { path: String },

    #[error("archive size {size_bytes} bytes exceeds limit of {max_bytes} bytes")]
    ArchiveTooLarge { size_bytes: u64, max_bytes: u64 },

    #[error("archive contains {count} entries, exceeding limit of {max_entries}")]
    TooManyEntries { count: usize, max_entries: usize },

    #[error("entry `{path}` size {size_bytes} bytes exceeds limit of {max_bytes} bytes")]
    EntryTooLarge {
        path: String,
        size_bytes: u64,
        max_bytes: u64,
    },

    #[error("total uncompressed size {total_bytes} bytes exceeds limit of {max_bytes} bytes")]
    UncompressedLimitExceeded { total_bytes: u64, max_bytes: u64 },

    #[error("entry `{path}` compression ratio {ratio:.1}:1 exceeds limit of {max_ratio:.1}:1")]
    CompressionRatioExceeded {
        path: String,
        ratio: f64,
        max_ratio: f64,
    },

    #[error("symbolic link entry `{path}` is forbidden in .rge archives")]
    SymlinkForbidden { path: String },

    #[error("missing required archive entry `{path}`")]
    MissingRequiredEntry { path: String },

    #[error("SHA-256 mismatch for `{path}`: expected {expected}, actual {actual}")]
    HashMismatch {
        path: String,
        expected: String,
        actual: String,
    },

    #[error("missing SHA-256 entry in manifest for `{path}`")]
    MissingHashEntry { path: String },

    #[error("manifest lists SHA-256 for non-existent archive entry `{path}`")]
    ExtraHashEntry { path: String },

    #[error("project validation failed:\n{0}")]
    ValidationFailed(ValidationReport),

    #[error("migration failed from v{from} to v{to}: {reason}")]
    MigrationFailed {
        from: u32,
        to: u32,
        reason: String,
    },
}
