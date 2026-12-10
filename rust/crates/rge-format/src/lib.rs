//! Phase 0 workspace placeholder for `rge-format`.
//! Full `.rge` Serde models, ZIP security guards, and migrations are implemented in Phase 1 (RGE-005..RGE-007).

/// Format magic constant matching `schemas/manifest.v1.schema.json`.
pub const RGE_ARCHIVE_MAGIC_V1: &str = "RGE_ARCHIVE_V1";

/// Current `.rge` archive format version.
pub const RGE_FORMAT_VERSION: u32 = 1;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn format_constants_match_v1_spec() {
        assert_eq!(RGE_ARCHIVE_MAGIC_V1, "RGE_ARCHIVE_V1");
        assert_eq!(RGE_FORMAT_VERSION, 1);
    }
}
