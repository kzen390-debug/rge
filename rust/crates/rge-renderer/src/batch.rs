use bytemuck::{Pod, Zeroable};
use rge_animation::UvRect;
use rge_core::WorldState;
use std::collections::HashMap;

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
        };

        for item in items {
            let base_vertex = frame.vertices.len() as u32;
            let index_start = frame.indices.len() as u32;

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

            let (sin, cos) = item.rot.sin_cos();
            let hw = item.half_size[0];
            let hh = item.half_size[1];

            // Local corners in y_up_right_handed: BL, BR, TR, TL
            let local_corners = [
                ([-hw, -hh], [u0, v1]),
                ([hw, -hh], [u1, v1]),
                ([hw, hh], [u1, v0]),
                ([-hw, hh], [u0, v0]),
            ];

            for ([lx, ly], uv) in local_corners {
                let wx = item.pos[0] + lx * cos - ly * sin;
                let wy = item.pos[1] + lx * sin + ly * cos;
                frame.vertices.push(SpriteVertex {
                    position: [wx, wy],
                    uv,
                    color: item.tint,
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
                if last.asset_path == item.asset_path {
                    last.index_count += 6;
                    continue;
                }
            }
            frame.batches.push(DrawBatch {
                asset_path: item.asset_path.to_string(),
                index_start,
                index_count: 6,
            });
        }

        frame
    }
}
