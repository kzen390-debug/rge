//! `rge-format`: Portable `.rge` ZIP container models, security-hardened reader/writer,
//! referential validator, and schema migration registry.

pub mod archive;
pub mod error;
pub mod migrate;
pub mod model;
pub mod validate;

pub use archive::{sha256_hex, validate_entry_path, ArchiveLimits, RgeArchive, RgeProject};
pub use error::FormatError;
pub use migrate::{MigrationRegistry, ProjectMigrator};
pub use validate::{validate_project, Severity, ValidationDiagnostic, ValidationReport};

/// Format magic constant matching `schemas/manifest.v1.schema.json`.
pub const RGE_ARCHIVE_MAGIC_V1: &str = "RGE_ARCHIVE_V1";

/// Current `.rge` archive format version.
pub const RGE_FORMAT_VERSION: u32 = 1;
