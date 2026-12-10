use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

/// Archive manifest matching `schemas/manifest.v1.schema.json`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Manifest {
    pub magic: String,
    pub format_version: u32,
    pub min_engine_version: String,
    pub project_id: String,
    pub created_utc: String,
    pub modified_utc: String,
    pub entry_project_file: String,
    pub sha256_entries: BTreeMap<String, String>,
}
