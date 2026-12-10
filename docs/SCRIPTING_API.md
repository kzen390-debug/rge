# RGE Rhai Scripting API (v1)

Gameplay logic runs inside a sandboxed `rhai` (`1.27.0`) interpreter with zero filesystem, network, or OS access.

## Sandbox Limits
- `max_operations`: `25,000` (runtime) / `100,000` (headless tests)
- `max_call_levels`: `32`; `max_expr_depths`: `(32, 16)`
- `max_string_size`: `65,536` bytes; `max_array_size`: `1,024`; `max_map_size`: `256`; `max_modules`: `0`

## Lifecycle Hooks
- `fn on_start(ctx, self_id, props)`
- `fn on_update(ctx, self_id, props, dt)`
- `fn on_fixed_update(ctx, self_id, props, fixed_dt)`
- `fn on_collision(ctx, self_id, props, other_id, other_tags)`
- `fn on_trigger_enter(ctx, self_id, props, other_id, other_tags)`
- `fn on_trigger_exit(ctx, self_id, props, other_id, other_tags)`
- `fn on_destroy(ctx, self_id, props)`

## `ctx` Engine API
- **Entities:** `find_by_tag(tag)`, `exists(id)`, `get_tags(id)`, `spawn_prefab(id, x, y)`, `destroy(id)`
- **Transform:** `get_position(id)`, `set_position(id, x, y)`, `get_rotation(id)`, `set_rotation(id, deg)`
- **Physics:** `get_velocity(id)`, `set_velocity(id, vx, vy)`, `apply_impulse(id, ix, iy)`, `raycast(ox, oy, dx, dy, dist, mask)`
- **Input:** `is_pressed(action)`, `just_pressed(action)`, `just_released(action)`, `pointer_world_pos()`
- **Animation & Audio:** `play_anim(id, clip)`, `set_flip_x(id, flip)`, `play_sound(id, audio_id)`, `stop_sound(id, audio_id)`
- **Scenes & Logs:** `load_scene(scene_path)`, `log(message)`
