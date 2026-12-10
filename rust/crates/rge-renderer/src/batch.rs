use bytemuck::{Pod, Zeroable};
use rge_animation::UvRect;
use rge_core::WorldState;
use rge_format::model::BodyType;
use rge_physics::DebugShapeKind;
use std::collections::HashMap;

/// Synthetic asset key resolved to the renderer's solid 1x1 white fallback texture.
pub const DEBUG_WHITE_ASSET: &str = "rge://debug_white";

/// GPU vertex format for batched 2D textured quads.
#[repr(C)]
#[derive(Debug, Clone, Copy, Pod, Zeroable)]
pub struct SpriteVertex {
    pub position: [f32; 2],
    pub uv: [f32; 2],
    pub color: [f32; 4],
}

impl SpriteVertex {
    pub const ATTRIBS: [wgpu::VertexAttribute; 3] = wgpu::vertex_attr_array![
        0 => Float32x2,
        1 => Float32x2,
        2 => Float32x4
    ];

    pub fn layout() -> wgpu::VertexBufferLayout<'static> {
        wgpu::VertexBufferLayout {
            array_stride: std::mem::size_of::<Self>() as wgpu::BufferAddress,
            step_mode: wgpu::VertexStepMode::Vertex,
            attributes: &Self::ATTRIBS,
        }
    }
}

/// Contiguous indexed draw call sharing a single texture asset.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DrawBatch {
    pub asset_path: String,
    pub index_start: u32,
    pub index_count: u32,
}

/// CPU-built batched geometry for one rendered frame.
#[derive(Debug, Clone, Default)]
pub struct BuiltFrame {
    pub background_color: [f32; 4],
    pub vertices: Vec<SpriteVertex>,
    pub indices: Vec<u32>,
    pub batches: Vec<DrawBatch>,
    pub sprite_count: usize,
    pub debug_quad_count: usize,
}

/// Deterministic 2D sprite batcher sorting by `(render_layer_order, z_index, entity_index)`.
pub struct SpriteBatcher;

impl SpriteBatcher {
    pub fn build(world: &WorldState) -> BuiltFrame {
        let Some(scene) = world.active_scene() else {
            return BuiltFrame::default();
        };

        let layer_order: HashMap<&str, usize> = scene
            .render_layers
            .iter()
            .enumerate()
            .map(|(idx, name)| (name.as_str(), idx))
            .collect();

        let transforms = world.resolve_world_transforms();

        struct DrawItem<'a> {
            sort_key: (usize, i32, usize),
            asset_path: &'a str,
            pos: [f32; 2],
            rot: f32,
            half_size: [f32; 2],
            tint: [f32; 4],
            uv: UvRect,
            flip_x: bool,
            flip_y: bool,
        }

        let mut items: Vec<DrawItem<'_>> = Vec::with_capacity(scene.entities.len());
        for (entity_idx, entity) in scene.entities.iter().enumerate() {
            if !entity.active {
                continue;
            }
            let Some(sprite) = &entity.sprite else {
                continue;
            };
            let Some(wt) = transforms.get(&entity.id) else {
                continue;
            };
            let layer_idx = layer_order
                .get(sprite.layer.as_str())
                .copied()
                .unwrap_or(usize::MAX);

            items.push(DrawItem {
                sort_key: (layer_idx, sprite.z_index, entity_idx),
                asset_path: sprite.asset_path.as_str(),
                pos: wt.position,
                rot: wt.rotation_rad,
                half_size: [
                    sprite.size[0] * 0.5 * wt.scale[0].abs(),
                    sprite.size[1] * 0.5 * wt.scale[1].abs(),
                ],
                tint: sprite.tint.unwrap_or([1.0, 1.0, 1.0, 1.0]),
                uv: UvRect::default(),
                flip_x: sprite.flip_x,
                flip_y: sprite.flip_y,
            });
        }

        items.sort_by_key(|item| item.sort_key);

        let mut frame = BuiltFrame {
            background_color: scene.background_color,
            vertices: Vec::with_capacity(items.len() * 4),
            indices: Vec::with_capacity(items.len() * 6),
            batches: Vec::new(),
            sprite_count: items.len(),
            debug_quad_count: 0,
        };

        for item in items {
            let (u0, u1) = if item.flip_x {
                (item.uv.u1, item.uv.u0)
            } else {
                (item.uv.u0, item.uv.u1)
            };
            let (v0, v1) = if item.flip_y {
                (item.uv.v1, item.uv.v0)
            } else {
                (item.uv.v0, item.uv.v1)
            };

            push_quad(
                &mut frame,
                item.asset_path,
                item.pos,
                item.rot,
                item.half_size,
                [u0, v0, u1, v1],
                item.tint,
            );
        }

        if world.show_physics_debug {
            append_physics_debug_overlay(&mut frame, world);
        }

        if !world.play_mode {
            if let Some(selected_id) = world.selected_entity_id.as_deref() {
                append_selection_gizmo(&mut frame, world, selected_id);
            }
        }

        frame
    }
}

fn push_quad(
    frame: &mut BuiltFrame,
    asset_path: &str,
    pos: [f32; 2],
    rot: f32,
    half_size: [f32; 2],
    uv_rect: [f32; 4],
    color: [f32; 4],
) {
    let base_vertex = frame.vertices.len() as u32;
    let index_start = frame.indices.len() as u32;

    let [u0, v0, u1, v1] = uv_rect;
    let (sin, cos) = rot.sin_cos();
    let hw = half_size[0];
    let hh = half_size[1];

    // Local corners in y_up_right_handed: BL, BR, TR, TL
    let local_corners = [
        ([-hw, -hh], [u0, v1]),
        ([hw, -hh], [u1, v1]),
        ([hw, hh], [u1, v0]),
        ([-hw, hh], [u0, v0]),
    ];

    for ([lx, ly], uv) in local_corners {
        let wx = pos[0] + lx * cos - ly * sin;
        let wy = pos[1] + lx * sin + ly * cos;
        frame.vertices.push(SpriteVertex {
            position: [wx, wy],
            uv,
            color,
        });
    }

    frame.indices.extend_from_slice(&[
        base_vertex,
        base_vertex + 1,
        base_vertex + 2,
        base_vertex,
        base_vertex + 2,
        base_vertex + 3,
    ]);

    if let Some(last) = frame.batches.last_mut() {
        if last.asset_path == asset_path {
            last.index_count += 6;
            return;
        }
    }
    frame.batches.push(DrawBatch {
        asset_path: asset_path.to_string(),
        index_start,
        index_count: 6,
    });
}

fn append_physics_debug_overlay(frame: &mut BuiltFrame, world: &WorldState) {
    let thickness = (2.0 / world.camera.zoom.max(0.25)).clamp(1.0, 6.0);
    let half_t = thickness * 0.5;

    for col in world.physics.debug_colliders() {
        let color = if col.is_sensor {
            [1.0, 0.25, 0.85, 0.9]
        } else {
            match col.body_type {
                BodyType::Static => [0.2, 0.9, 0.35, 0.9],
                BodyType::Dynamic => [0.2, 0.85, 1.0, 0.9],
                BodyType::Kinematic => [1.0, 0.8, 0.2, 0.9],
            }
        };

        let (hw, hh) = match col.shape {
            DebugShapeKind::Box { half_extents_px } => (half_extents_px[0], half_extents_px[1]),
            DebugShapeKind::Circle { radius_px } => (radius_px, radius_px),
            DebugShapeKind::Capsule {
                half_height_px,
                radius_px,
            } => (radius_px, half_height_px + radius_px),
        };

        let (sin, cos) = col.rotation_rad.sin_cos();
        let edges = [
            ([0.0, hh], [hw + half_t, half_t]),
            ([0.0, -hh], [hw + half_t, half_t]),
            ([-hw, 0.0], [half_t, hh + half_t]),
            ([hw, 0.0], [half_t, hh + half_t]),
        ];

        for ([lx, ly], edge_half) in edges {
            let wx = col.position_px[0] + lx * cos - ly * sin;
            let wy = col.position_px[1] + lx * sin + ly * cos;
            push_quad(
                frame,
                DEBUG_WHITE_ASSET,
                [wx, wy],
                col.rotation_rad,
                edge_half,
                [0.0, 0.0, 1.0, 1.0],
                color,
            );
            frame.debug_quad_count += 1;
        }
    }
}

fn append_selection_gizmo(frame: &mut BuiltFrame, world: &WorldState, entity_id: &str) {
    let Some(scene) = world.active_scene() else {
        return;
    };
    let Some(entity) = scene.entities.iter().find(|e| e.id == entity_id) else {
        return;
    };
    let transforms = world.resolve_world_transforms();
    let Some(wt) = transforms.get(entity_id) else {
        return;
    };

    let (hw, hh) = if let Some(sprite) = &entity.sprite {
        (
            sprite.size[0] * 0.5 * wt.scale[0].abs(),
            sprite.size[1] * 0.5 * wt.scale[1].abs(),
        )
    } else {
        (24.0 * wt.scale[0].abs(), 24.0 * wt.scale[1].abs())
    };

    let thickness = (2.5 / world.camera.zoom.max(0.25)).clamp(1.2, 7.0);
    let half_t = thickness * 0.5;
    let pad = thickness * 1.5;
    let box_hw = hw + pad;
    let box_hh = hh + pad;
    let accent = [0.22, 0.74, 0.97, 0.98]; // Cyan selection highlight
    let handle_color = [1.0, 0.84, 0.25, 1.0]; // Amber corner handles

    let (sin, cos) = wt.rotation_rad.sin_cos();
    let edges = [
        ([0.0, box_hh], [box_hw + half_t, half_t]),
        ([0.0, -box_hh], [box_hw + half_t, half_t]),
        ([-box_hw, 0.0], [half_t, box_hh + half_t]),
        ([box_hw, 0.0], [half_t, box_hh + half_t]),
    ];

    for ([lx, ly], edge_half) in edges {
        let wx = wt.position[0] + lx * cos - ly * sin;
        let wy = wt.position[1] + lx * sin + ly * cos;
        push_quad(
            frame,
            DEBUG_WHITE_ASSET,
            [wx, wy],
            wt.rotation_rad,
            edge_half,
            [0.0, 0.0, 1.0, 1.0],
            accent,
        );
        frame.debug_quad_count += 1;
    }

    // Corner handles + center pivot crosshair
    let handle_half = (4.5 / world.camera.zoom.max(0.25)).clamp(2.5, 10.0);
    let corners = [
        [-box_hw, -box_hh],
        [box_hw, -box_hh],
        [box_hw, box_hh],
        [-box_hw, box_hh],
        [0.0, 0.0],
    ];
    for [lx, ly] in corners {
        let wx = wt.position[0] + lx * cos - ly * sin;
        let wy = wt.position[1] + lx * sin + ly * cos;
        push_quad(
            frame,
            DEBUG_WHITE_ASSET,
            [wx, wy],
            wt.rotation_rad,
            [handle_half, handle_half],
            [0.0, 0.0, 1.0, 1.0],
            handle_color,
        );
        frame.debug_quad_count += 1;
    }
}
