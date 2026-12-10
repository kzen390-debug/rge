#!/usr/bin/env python3
"""
Builds the 3 official RGE v1.0.0 playable starter games in fixtures/starters/:
  1. platformer_starter.rge ("Skybound Runner")
  2. topdown_arena.rge      ("Neon Arena")
  3. physics_sandbox.rge    ("Stack & Smash")

Each archive conforms strictly to the .rge v1 JSON schemas with valid SHA-256
entry manifests, procedurally generated RGBA PNG sprites, sandboxed Rhai scripts,
and deterministic .rgetest.json gameplay tests.
"""

import hashlib
import json
import os
import struct
import zipfile
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUT_DIR = ROOT / "fixtures" / "starters"


def make_png(width: int, height: int, pixel_fn) -> bytes:
    """Create a valid RGBA PNG using only the Python standard library."""
    raw = bytearray()
    for y in range(height):
        raw.append(0)  # filter type 0 (None)
        for x in range(width):
            r, g, b, a = pixel_fn(x, y, width, height)
            raw.extend((r & 0xFF, g & 0xFF, b & 0xFF, a & 0xFF))

    def chunk(tag: bytes, data: bytes) -> bytes:
        return (
            struct.pack(">I", len(data))
            + tag
            + data
            + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)
        )

    ihdr = struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)
    return (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", ihdr)
        + chunk(b"IDAT", zlib.compress(bytes(raw), 9))
        + chunk(b"IEND", b"")
    )


def solid_bevel_sprite(rgb, border_rgb, size=16):
    def px(x, y, w, h):
        if x == 0 or y == 0 or x == w - 1 or y == h - 1:
            return (*border_rgb, 255)
        if x == 1 or y == 1:
            return (min(255, rgb[0] + 35), min(255, rgb[1] + 35), min(255, rgb[2] + 35), 255)
        return (*rgb, 255)

    return make_png(size, size, px)


def circle_sprite(rgb, rim_rgb, size=16):
    cx = (size - 1) / 2.0
    cy = (size - 1) / 2.0
    r_outer = size * 0.48
    r_inner = size * 0.34

    def px(x, y, w, h):
        d = ((x - cx) ** 2 + (y - cy) ** 2) ** 0.5
        if d <= r_inner:
            return (*rgb, 255)
        if d <= r_outer:
            return (*rim_rgb, 255)
        return (0, 0, 0, 0)

    return make_png(size, size, px)


def write_rge(archive_path: Path, project_id: str, files: dict[str, bytes]) -> None:
    sha_entries = {}
    for rel_path in sorted(files.keys()):
        sha_entries[rel_path] = hashlib.sha256(files[rel_path]).hexdigest()

    manifest = {
        "magic": "RGE_ARCHIVE_V1",
        "format_version": 1,
        "min_engine_version": "1.0.0",
        "project_id": project_id,
        "created_utc": "2026-12-10T12:00:00Z",
        "modified_utc": "2026-12-10T12:00:00Z",
        "entry_project_file": "project.json",
        "sha256_entries": sha_entries,
    }
    manifest_bytes = (json.dumps(manifest, indent=2) + "\n").encode("utf-8")

    archive_path.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(archive_path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        zf.writestr("manifest.json", manifest_bytes)
        for rel_path in sorted(files.keys()):
            zf.writestr(rel_path, files[rel_path])


def jbytes(obj) -> bytes:
    return (json.dumps(obj, indent=2) + "\n").encode("utf-8")


def build_platformer_starter() -> None:
    project = {
        "schema_version": 1,
        "name": "Skybound Runner",
        "starting_scene": "scenes/level_1.json",
        "orientation": "landscape",
        "virtual_resolution": {"width": 1280, "height": 720},
        "coordinate_system": "y_up_right_handed",
        "pixels_per_meter": 64.0,
        "default_gravity": [0.0, -14.0],
        "fixed_timestep_hz": 60,
        "collision_layers": {"0": "world", "1": "player", "2": "coin"},
        "input_actions": {
            "move_left": {"virtual_control": "dpad_left"},
            "move_right": {"virtual_control": "dpad_right"},
            "jump": {"virtual_control": "button_a"},
        },
    }

    scene = {
        "schema_version": 1,
        "scene_id": "level_1",
        "name": "Skybound Meadow",
        "gravity_override": None,
        "background_color": [0.07, 0.11, 0.2, 1.0],
        "camera": {
            "position": [320.0, 220.0],
            "zoom": 1.0,
            "follow_entity_id": "ent_player",
            "follow_smoothing": 0.12,
            "bounds": None,
        },
        "render_layers": ["background", "world", "actors", "ui"],
        "entities": [
            {
                "id": "ent_ground",
                "name": "Main Ground",
                "parent_id": None,
                "active": True,
                "tags": ["world", "ground"],
                "transform": {"position": [640.0, 48.0], "rotation_deg": 0.0, "scale": [1.0, 1.0]},
                "sprite": {
                    "asset_path": "assets/sprites/platform.png",
                    "size": [1400.0, 64.0],
                    "tint": [1.0, 1.0, 1.0, 1.0],
                    "layer": "world",
                    "z_index": 0,
                    "flip_x": False,
                    "flip_y": False,
                    "animation": None,
                },
                "physics": {
                    "body_type": "static",
                    "fixed_rotation": True,
                    "gravity_scale": 0.0,
                    "linear_damping": 0.0,
                    "collider": {
                        "shape": {"type": "box", "half_extents": [700.0, 32.0]},
                        "offset": [0.0, 0.0],
                        "is_sensor": False,
                        "friction": 0.6,
                        "restitution": 0.0,
                        "density": 1.0,
                        "layer_bit": 1,
                        "mask_bits": 7,
                    },
                },
                "audio_sources": [],
                "scripts": [],
            },
            {
                "id": "ent_ledge_1",
                "name": "Floating Ledge",
                "parent_id": None,
                "active": True,
                "tags": ["world", "platform"],
                "transform": {"position": [440.0, 180.0], "rotation_deg": 0.0, "scale": [1.0, 1.0]},
                "sprite": {
                    "asset_path": "assets/sprites/platform.png",
                    "size": [220.0, 32.0],
                    "tint": [0.85, 0.95, 1.0, 1.0],
                    "layer": "world",
                    "z_index": 1,
                    "flip_x": False,
                    "flip_y": False,
                    "animation": None,
                },
                "physics": {
                    "body_type": "static",
                    "fixed_rotation": True,
                    "gravity_scale": 0.0,
                    "linear_damping": 0.0,
                    "collider": {
                        "shape": {"type": "box", "half_extents": [110.0, 16.0]},
                        "offset": [0.0, 0.0],
                        "is_sensor": False,
                        "friction": 0.6,
                        "restitution": 0.0,
                        "density": 1.0,
                        "layer_bit": 1,
                        "mask_bits": 7,
                    },
                },
                "audio_sources": [],
                "scripts": [],
            },
            {
                "id": "ent_coin_1",
                "name": "Star Coin",
                "parent_id": None,
                "active": True,
                "tags": ["coin", "collectible"],
                "transform": {"position": [280.0, 112.0], "rotation_deg": 0.0, "scale": [1.0, 1.0]},
                "sprite": {
                    "asset_path": "assets/sprites/coin.png",
                    "size": [32.0, 32.0],
                    "tint": [1.0, 1.0, 1.0, 1.0],
                    "layer": "actors",
                    "z_index": 5,
                    "flip_x": False,
                    "flip_y": False,
                    "animation": None,
                },
                "physics": {
                    "body_type": "static",
                    "fixed_rotation": True,
                    "gravity_scale": 0.0,
                    "linear_damping": 0.0,
                    "collider": {
                        "shape": {"type": "circle", "radius": 18.0},
                        "offset": [0.0, 0.0],
                        "is_sensor": True,
                        "friction": 0.0,
                        "restitution": 0.0,
                        "density": 1.0,
                        "layer_bit": 4,
                        "mask_bits": 2,
                    },
                },
                "audio_sources": [],
                "scripts": [],
            },
            {
                "id": "ent_player",
                "name": "Runner Hero",
                "parent_id": None,
                "active": True,
                "tags": ["player"],
                "transform": {"position": [128.0, 128.0], "rotation_deg": 0.0, "scale": [1.0, 1.0]},
                "sprite": {
                    "asset_path": "assets/sprites/hero.png",
                    "size": [48.0, 64.0],
                    "tint": [1.0, 1.0, 1.0, 1.0],
                    "layer": "actors",
                    "z_index": 10,
                    "flip_x": False,
                    "flip_y": False,
                    "animation": None,
                },
                "physics": {
                    "body_type": "dynamic",
                    "fixed_rotation": True,
                    "gravity_scale": 1.0,
                    "linear_damping": 0.08,
                    "collider": {
                        "shape": {"type": "box", "half_extents": [20.0, 30.0]},
                        "offset": [0.0, 0.0],
                        "is_sensor": False,
                        "friction": 0.35,
                        "restitution": 0.0,
                        "density": 1.0,
                        "layer_bit": 2,
                        "mask_bits": 7,
                    },
                },
                "audio_sources": [],
                "scripts": [
                    {
                        "path": "scripts/platformer_player.rhai",
                        "enabled": True,
                        "properties": {"move_speed": 260.0, "jump_speed": 480.0},
                    }
                ],
            },
        ],
    }

    script = """// Skybound Runner player controller
fn on_start(ctx, self_id, props) {
    ctx.log("Skybound Runner ready");
}

fn on_fixed_update(ctx, self_id, props, dt) {
    let vel = ctx.get_velocity(self_id);
    let vx = 0.0;
    if ctx.is_pressed("move_right") {
        vx = props.move_speed;
        ctx.set_flip_x(self_id, false);
    } else if ctx.is_pressed("move_left") {
        vx = -props.move_speed;
        ctx.set_flip_x(self_id, true);
    }
    let vy = vel.y;
    if ctx.just_pressed("jump") && vy >= -15.0 && vy <= 15.0 {
        vy = props.jump_speed;
    }
    ctx.set_velocity(self_id, vx, vy);
}

fn on_trigger_enter(ctx, self_id, props, other_id, other_tags) {
    if other_tags.contains("coin") {
        ctx.destroy(other_id);
        ctx.log("collected:" + other_id);
    }
}
"""

    test_run = {
        "test_id": "platformer_run_and_collect",
        "scene": "scenes/level_1.json",
        "fixed_dt_hz": 60,
        "max_ticks": 120,
        "steps": [
            {"at_tick": 0, "input": {"action": "move_right", "state": "press"}},
            {"at_tick": 60, "input": {"action": "jump", "state": "press"}},
        ],
        "assertions": [
            {"type": "no_script_errors"},
            {
                "type": "entity_moved_beyond",
                "entity_id": "ent_player",
                "axis": "x",
                "min_value": 280.0,
            },
            {"type": "entity_destroyed", "entity_id": "ent_coin_1"},
        ],
    }

    write_rge(
        OUT_DIR / "platformer_starter.rge",
        "11111111-1111-4111-8111-111111111101",
        {
            "project.json": jbytes(project),
            "scenes/level_1.json": jbytes(scene),
            "scripts/platformer_player.rhai": script.encode("utf-8"),
            "assets/sprites/hero.png": solid_bevel_sprite((56, 189, 248), (14, 116, 144), 16),
            "assets/sprites/platform.png": solid_bevel_sprite((52, 211, 153), (6, 95, 70), 16),
            "assets/sprites/coin.png": circle_sprite((250, 204, 21), (202, 138, 4), 16),
            "tests/platformer_run_and_collect.rgetest.json": jbytes(test_run),
        },
    )


def build_topdown_arena() -> None:
    project = {
        "schema_version": 1,
        "name": "Neon Arena",
        "starting_scene": "scenes/arena.json",
        "orientation": "landscape",
        "virtual_resolution": {"width": 1280, "height": 720},
        "coordinate_system": "y_up_right_handed",
        "pixels_per_meter": 64.0,
        "default_gravity": [0.0, 0.0],
        "fixed_timestep_hz": 60,
        "collision_layers": {"0": "wall", "1": "player", "2": "orb"},
        "input_actions": {
            "move_left": {"virtual_control": "dpad_left"},
            "move_right": {"virtual_control": "dpad_right"},
            "move_up": {"virtual_control": "dpad_up"},
            "move_down": {"virtual_control": "dpad_down"},
        },
    }

    scene = {
        "schema_version": 1,
        "scene_id": "arena",
        "name": "Neon Grid",
        "gravity_override": [0.0, 0.0],
        "background_color": [0.04, 0.03, 0.09, 1.0],
        "camera": {
            "position": [640.0, 360.0],
            "zoom": 1.0,
            "follow_entity_id": "ent_pilot",
            "follow_smoothing": 0.1,
            "bounds": None,
        },
        "render_layers": ["background", "world", "actors", "ui"],
        "entities": [
            {
                "id": "ent_wall_top",
                "name": "North Wall",
                "parent_id": None,
                "active": True,
                "tags": ["wall"],
                "transform": {"position": [640.0, 680.0], "rotation_deg": 0.0, "scale": [1.0, 1.0]},
                "sprite": {
                    "asset_path": "assets/sprites/wall.png",
                    "size": [1200.0, 28.0],
                    "tint": [1.0, 1.0, 1.0, 1.0],
                    "layer": "world",
                    "z_index": 0,
                    "flip_x": False,
                    "flip_y": False,
                    "animation": None,
                },
                "physics": {
                    "body_type": "static",
                    "fixed_rotation": True,
                    "gravity_scale": 0.0,
                    "linear_damping": 0.0,
                    "collider": {
                        "shape": {"type": "box", "half_extents": [600.0, 14.0]},
                        "offset": [0.0, 0.0],
                        "is_sensor": False,
                        "friction": 0.2,
                        "restitution": 0.5,
                        "density": 1.0,
                        "layer_bit": 1,
                        "mask_bits": 7,
                    },
                },
                "audio_sources": [],
                "scripts": [],
            },
            {
                "id": "ent_orb_1",
                "name": "Energy Core",
                "parent_id": None,
                "active": True,
                "tags": ["orb"],
                "transform": {"position": [440.0, 460.0], "rotation_deg": 0.0, "scale": [1.0, 1.0]},
                "sprite": {
                    "asset_path": "assets/sprites/orb.png",
                    "size": [34.0, 34.0],
                    "tint": [1.0, 1.0, 1.0, 1.0],
                    "layer": "actors",
                    "z_index": 5,
                    "flip_x": False,
                    "flip_y": False,
                    "animation": None,
                },
                "physics": {
                    "body_type": "static",
                    "fixed_rotation": True,
                    "gravity_scale": 0.0,
                    "linear_damping": 0.0,
                    "collider": {
                        "shape": {"type": "circle", "radius": 20.0},
                        "offset": [0.0, 0.0],
                        "is_sensor": True,
                        "friction": 0.0,
                        "restitution": 0.0,
                        "density": 1.0,
                        "layer_bit": 4,
                        "mask_bits": 2,
                    },
                },
                "audio_sources": [],
                "scripts": [],
            },
            {
                "id": "ent_pilot",
                "name": "Neon Pilot",
                "parent_id": None,
                "active": True,
                "tags": ["player"],
                "transform": {"position": [320.0, 340.0], "rotation_deg": 0.0, "scale": [1.0, 1.0]},
                "sprite": {
                    "asset_path": "assets/sprites/pilot.png",
                    "size": [44.0, 44.0],
                    "tint": [1.0, 1.0, 1.0, 1.0],
                    "layer": "actors",
                    "z_index": 10,
                    "flip_x": False,
                    "flip_y": False,
                    "animation": None,
                },
                "physics": {
                    "body_type": "dynamic",
                    "fixed_rotation": True,
                    "gravity_scale": 0.0,
                    "linear_damping": 0.15,
                    "collider": {
                        "shape": {"type": "circle", "radius": 20.0},
                        "offset": [0.0, 0.0],
                        "is_sensor": False,
                        "friction": 0.1,
                        "restitution": 0.2,
                        "density": 1.0,
                        "layer_bit": 2,
                        "mask_bits": 7,
                    },
                },
                "audio_sources": [],
                "scripts": [
                    {
                        "path": "scripts/topdown_pilot.rhai",
                        "enabled": True,
                        "properties": {"speed": 280.0},
                    }
                ],
            },
        ],
    }

    script = """// Neon Arena 4-way zero-gravity controller
fn on_fixed_update(ctx, self_id, props, dt) {
    let vx = 0.0;
    let vy = 0.0;
    if ctx.is_pressed("move_right") { vx += props.speed; }
    if ctx.is_pressed("move_left") { vx -= props.speed; }
    if ctx.is_pressed("move_up") { vy += props.speed; }
    if ctx.is_pressed("move_down") { vy -= props.speed; }
    ctx.set_velocity(self_id, vx, vy);
}

fn on_trigger_enter(ctx, self_id, props, other_id, other_tags) {
    if other_tags.contains("orb") {
        ctx.destroy(other_id);
        ctx.log("orb_collected:" + other_id);
    }
}
"""

    test_arena = {
        "test_id": "arena_diagonal_pickup",
        "scene": "scenes/arena.json",
        "fixed_dt_hz": 60,
        "max_ticks": 90,
        "steps": [
            {"at_tick": 0, "input": {"action": "move_right", "state": "press"}},
            {"at_tick": 0, "input": {"action": "move_up", "state": "press"}},
        ],
        "assertions": [
            {"type": "no_script_errors"},
            {
                "type": "entity_moved_beyond",
                "entity_id": "ent_pilot",
                "axis": "x",
                "min_value": 440.0,
            },
            {
                "type": "entity_moved_beyond",
                "entity_id": "ent_pilot",
                "axis": "y",
                "min_value": 460.0,
            },
            {"type": "entity_destroyed", "entity_id": "ent_orb_1"},
        ],
    }

    write_rge(
        OUT_DIR / "topdown_arena.rge",
        "22222222-2222-4222-8222-222222222202",
        {
            "project.json": jbytes(project),
            "scenes/arena.json": jbytes(scene),
            "scripts/topdown_pilot.rhai": script.encode("utf-8"),
            "assets/sprites/pilot.png": circle_sprite((244, 114, 182), (157, 23, 77), 16),
            "assets/sprites/orb.png": circle_sprite((34, 211, 238), (8, 145, 178), 16),
            "assets/sprites/wall.png": solid_bevel_sprite((129, 140, 248), (67, 56, 202), 16),
            "tests/arena_diagonal_pickup.rgetest.json": jbytes(test_arena),
        },
    )


def build_physics_sandbox() -> None:
    project = {
        "schema_version": 1,
        "name": "Stack & Smash",
        "starting_scene": "scenes/sandbox.json",
        "orientation": "landscape",
        "virtual_resolution": {"width": 1280, "height": 720},
        "coordinate_system": "y_up_right_handed",
        "pixels_per_meter": 64.0,
        "default_gravity": [0.0, -9.81],
        "fixed_timestep_hz": 60,
        "collision_layers": {"0": "world", "1": "ball", "2": "crate"},
        "input_actions": {
            "launch": {"virtual_control": "button_a"},
        },
    }

    entities = [
        {
            "id": "ent_floor",
            "name": "Sandbox Floor",
            "parent_id": None,
            "active": True,
            "tags": ["world"],
            "transform": {"position": [640.0, 40.0], "rotation_deg": 0.0, "scale": [1.0, 1.0]},
            "sprite": {
                "asset_path": "assets/sprites/floor.png",
                "size": [1280.0, 48.0],
                "tint": [1.0, 1.0, 1.0, 1.0],
                "layer": "world",
                "z_index": 0,
                "flip_x": False,
                "flip_y": False,
                "animation": None,
            },
            "physics": {
                "body_type": "static",
                "fixed_rotation": True,
                "gravity_scale": 0.0,
                "linear_damping": 0.0,
                "collider": {
                    "shape": {"type": "box", "half_extents": [640.0, 24.0]},
                    "offset": [0.0, 0.0],
                    "is_sensor": False,
                    "friction": 0.6,
                    "restitution": 0.2,
                    "density": 1.0,
                    "layer_bit": 1,
                    "mask_bits": 7,
                },
            },
            "audio_sources": [],
            "scripts": [],
        },
        {
            "id": "ent_ball",
            "name": "Wrecking Ball",
            "parent_id": None,
            "active": True,
            "tags": ["ball"],
            "transform": {"position": [180.0, 120.0], "rotation_deg": 0.0, "scale": [1.0, 1.0]},
            "sprite": {
                "asset_path": "assets/sprites/ball.png",
                "size": [48.0, 48.0],
                "tint": [1.0, 1.0, 1.0, 1.0],
                "layer": "actors",
                "z_index": 10,
                "flip_x": False,
                "flip_y": False,
                "animation": None,
            },
            "physics": {
                "body_type": "dynamic",
                "fixed_rotation": False,
                "gravity_scale": 1.0,
                "linear_damping": 0.02,
                "collider": {
                    "shape": {"type": "circle", "radius": 24.0},
                    "offset": [0.0, 0.0],
                    "is_sensor": False,
                    "friction": 0.25,
                    "restitution": 0.55,
                    "density": 2.5,
                    "layer_bit": 2,
                    "mask_bits": 7,
                },
            },
            "audio_sources": [],
            "scripts": [
                {
                    "path": "scripts/ball_launcher.rhai",
                    "enabled": True,
                    "properties": {"launch_vx": 560.0, "launch_vy": 140.0},
                }
            ],
        },
    ]

    # Stack 4 wooden crates for the ball to knock over.
    for idx in range(4):
        entities.append(
            {
                "id": f"ent_crate_{idx + 1}",
                "name": f"Crate {idx + 1}",
                "parent_id": None,
                "active": True,
                "tags": ["crate"],
                "transform": {
                    "position": [520.0, 92.0 + idx * 54.0],
                    "rotation_deg": 0.0,
                    "scale": [1.0, 1.0],
                },
                "sprite": {
                    "asset_path": "assets/sprites/crate.png",
                    "size": [52.0, 52.0],
                    "tint": [1.0, 1.0, 1.0, 1.0],
                    "layer": "actors",
                    "z_index": 5 + idx,
                    "flip_x": False,
                    "flip_y": False,
                    "animation": None,
                },
                "physics": {
                    "body_type": "dynamic",
                    "fixed_rotation": False,
                    "gravity_scale": 1.0,
                    "linear_damping": 0.05,
                    "collider": {
                        "shape": {"type": "box", "half_extents": [25.0, 25.0]},
                        "offset": [0.0, 0.0],
                        "is_sensor": False,
                        "friction": 0.5,
                        "restitution": 0.1,
                        "density": 1.0,
                        "layer_bit": 4,
                        "mask_bits": 7,
                    },
                },
                "audio_sources": [],
                "scripts": [],
            }
        )

    scene = {
        "schema_version": 1,
        "scene_id": "sandbox",
        "name": "Crate Tower",
        "gravity_override": None,
        "background_color": [0.09, 0.09, 0.12, 1.0],
        "camera": {
            "position": [440.0, 240.0],
            "zoom": 1.0,
            "follow_entity_id": None,
            "follow_smoothing": 0.0,
            "bounds": None,
        },
        "render_layers": ["background", "world", "actors", "ui"],
        "entities": entities,
    }

    script = """// Stack & Smash launcher script
fn on_fixed_update(ctx, self_id, props, dt) {
    if ctx.just_pressed("launch") {
        ctx.set_velocity(self_id, props.launch_vx, props.launch_vy);
        ctx.log("launched_ball");
    }
}
"""

    test_smash = {
        "test_id": "physics_ball_knocks_crate_tower",
        "scene": "scenes/sandbox.json",
        "fixed_dt_hz": 60,
        "max_ticks": 120,
        "steps": [
            {"at_tick": 5, "input": {"action": "launch", "state": "press"}},
        ],
        "assertions": [
            {"type": "no_script_errors"},
            {
                "type": "entity_moved_beyond",
                "entity_id": "ent_ball",
                "axis": "x",
                "min_value": 450.0,
            },
            {
                "type": "entity_moved_beyond",
                "entity_id": "ent_crate_1",
                "axis": "x",
                "min_value": 540.0,
            },
        ],
    }

    write_rge(
        OUT_DIR / "physics_sandbox.rge",
        "33333333-3333-4333-8333-333333333303",
        {
            "project.json": jbytes(project),
            "scenes/sandbox.json": jbytes(scene),
            "scripts/ball_launcher.rhai": script.encode("utf-8"),
            "assets/sprites/ball.png": circle_sprite((248, 113, 113), (185, 28, 28), 16),
            "assets/sprites/crate.png": solid_bevel_sprite((217, 119, 6), (120, 53, 15), 16),
            "assets/sprites/floor.png": solid_bevel_sprite((100, 116, 139), (51, 65, 85), 16),
            "tests/physics_ball_knocks_crate_tower.rgetest.json": jbytes(test_smash),
        },
    )


if __name__ == "__main__":
    build_platformer_starter()
    build_topdown_arena()
    build_physics_sandbox()
    for p in sorted(OUT_DIR.glob("*.rge")):
        print(f"Built {p.relative_to(ROOT)} ({p.stat().st_size} bytes)")
