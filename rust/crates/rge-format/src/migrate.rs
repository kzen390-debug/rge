use crate::error::FormatError;
use serde_json::Value;
use std::collections::BTreeMap;

/// Trait implemented by format version migrators (e.g., v0 -> v1, v1 -> v2).
pub trait ProjectMigrator: Send + Sync {
    fn source_version(&self) -> u32;
    fn target_version(&self) -> u32;

    /// Transforms raw JSON manifest and project documents from `source_version` to `target_version`.
    fn migrate(
        &self,
        raw_manifest: &mut Value,
        raw_project: &mut Value,
    ) -> Result<(), FormatError>;
}

/// Registry that chains sequential `ProjectMigrator` steps to upgrade older `.rge` projects.
#[derive(Default)]
pub struct MigrationRegistry {
    migrators: BTreeMap<u32, Box<dyn ProjectMigrator>>,
}

impl MigrationRegistry {
    pub fn new() -> Self {
        Self::default()
    }

    /// Registers a migrator keyed by its `source_version`.
    pub fn register(&mut self, migrator: Box<dyn ProjectMigrator>) {
        self.migrators.insert(migrator.source_version(), migrator);
    }

    /// Runs sequential migrations from `current_version` until `target_version` is reached.
    /// Returns the list of `(from, to)` transitions applied.
    pub fn migrate_to(
        &self,
        current_version: u32,
        target_version: u32,
        raw_manifest: &mut Value,
        raw_project: &mut Value,
    ) -> Result<Vec<(u32, u32)>, FormatError> {
        if current_version > target_version {
            return Err(FormatError::UnsupportedFormatVersion {
                found: current_version,
                max_supported: target_version,
            });
        }

        let mut version = current_version;
        let mut applied = Vec::new();
        let mut steps = 0usize;
        const MAX_MIGRATION_STEPS: usize = 64;

        while version < target_version {
            if steps >= MAX_MIGRATION_STEPS {
                return Err(FormatError::MigrationFailed {
                    from: version,
                    to: target_version,
                    reason: "exceeded maximum migration step limit (possible cycle)".to_string(),
                });
            }

            let migrator =
                self.migrators
                    .get(&version)
                    .ok_or_else(|| FormatError::MigrationFailed {
                        from: version,
                        to: target_version,
                        reason: format!("no registered migrator for format version v{version}"),
                    })?;

            let next_version = migrator.target_version();
            if next_version <= version {
                return Err(FormatError::MigrationFailed {
                    from: version,
                    to: next_version,
                    reason: "migrator must strictly advance format_version".to_string(),
                });
            }

            migrator.migrate(raw_manifest, raw_project)?;
            applied.push((version, next_version));
            version = next_version;
            steps += 1;
        }

        Ok(applied)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::RGE_ARCHIVE_MAGIC_V1;
    use serde_json::json;

    struct DummyV0ToV1Migrator;

    impl ProjectMigrator for DummyV0ToV1Migrator {
        fn source_version(&self) -> u32 {
            0
        }

        fn target_version(&self) -> u32 {
            1
        }

        fn migrate(
            &self,
            raw_manifest: &mut Value,
            raw_project: &mut Value,
        ) -> Result<(), FormatError> {
            raw_manifest["magic"] = json!(RGE_ARCHIVE_MAGIC_V1);
            raw_manifest["format_version"] = json!(1);
            raw_project["schema_version"] = json!(1);
            raw_project["coordinate_system"] = json!("y_up_right_handed");
            Ok(())
        }
    }

    #[test]
    fn migrates_v0_to_v1_cleanly() {
        let mut registry = MigrationRegistry::new();
        registry.register(Box::new(DummyV0ToV1Migrator));

        let mut manifest = json!({
            "magic": "RGE_ARCHIVE_V0",
            "format_version": 0
        });
        let mut project = json!({
            "schema_version": 0,
            "name": "Legacy Prototype"
        });

        let steps = registry
            .migrate_to(0, 1, &mut manifest, &mut project)
            .expect("v0->v1 migration should succeed");

        assert_eq!(steps, vec![(0, 1)]);
        assert_eq!(manifest["magic"], RGE_ARCHIVE_MAGIC_V1);
        assert_eq!(manifest["format_version"], 1);
        assert_eq!(project["schema_version"], 1);
        assert_eq!(project["coordinate_system"], "y_up_right_handed");
    }

    #[test]
    fn missing_migrator_returns_typed_error() {
        let registry = MigrationRegistry::new();
        let mut manifest = json!({"format_version": 0});
        let mut project = json!({"schema_version": 0});

        let err = registry
            .migrate_to(0, 1, &mut manifest, &mut project)
            .expect_err("missing migrator should fail");
        assert!(matches!(
            err,
            FormatError::MigrationFailed {
                from: 0,
                to: 1,
                ..
            }
        ));
    }

    #[test]
    fn newer_version_returns_unsupported_error() {
        let registry = MigrationRegistry::new();
        let mut manifest = json!({"format_version": 2});
        let mut project = json!({"schema_version": 2});

        let err = registry
            .migrate_to(2, 1, &mut manifest, &mut project)
            .expect_err("downgrade should fail");
        assert!(matches!(
            err,
            FormatError::UnsupportedFormatVersion {
                found: 2,
                max_supported: 1
            }
        ));
    }
}
