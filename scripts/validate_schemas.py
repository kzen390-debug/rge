#!/usr/bin/env python3
import json
import sys
from pathlib import Path
from jsonschema import Draft202012Validator

ROOT = Path(__file__).resolve().parent.parent

PAIRS_VALID = [
    ("schemas/manifest.v1.schema.json", "fixtures/valid/manifest.json"),
    ("schemas/project.v1.schema.json", "fixtures/valid/project.json"),
    ("schemas/scene.v1.schema.json", "fixtures/valid/scene.json"),
    ("schemas/rgetest.v1.schema.json", "fixtures/valid/rgetest.json"),
]

PAIRS_INVALID = [
    ("schemas/manifest.v1.schema.json", "fixtures/invalid/manifest_bad_magic.json"),
    ("schemas/project.v1.schema.json", "fixtures/invalid/project_bad_orientation.json"),
    ("schemas/scene.v1.schema.json", "fixtures/invalid/scene_bad_zoom.json"),
    ("schemas/rgetest.v1.schema.json", "fixtures/invalid/rgetest_no_assertions.json"),
]

def load_json(rel: str):
    return json.loads((ROOT / rel).read_text(encoding="utf-8"))

def main() -> int:
    errors = 0
    for schema_path, fixture_path in PAIRS_VALID:
        schema = load_json(schema_path)
        Draft202012Validator.check_schema(schema)
        v = Draft202012Validator(schema)
        errs = list(v.iter_errors(load_json(fixture_path)))
        if errs:
            print(f"FAIL [expected valid] {fixture_path}: {errs[0].message}")
            errors += 1
        else:
            print(f"PASS [valid] {fixture_path}")

    for schema_path, fixture_path in PAIRS_INVALID:
        schema = load_json(schema_path)
        v = Draft202012Validator(schema)
        errs = list(v.iter_errors(load_json(fixture_path)))
        if not errs:
            print(f"FAIL [expected invalid] {fixture_path} unexpectedly passed!")
            errors += 1
        else:
            print(f"PASS [rejected invalid] {fixture_path} ({errs[0].message})")

    return 1 if errors else 0

if __name__ == "__main__":
    sys.exit(main())
