use crate::batch::SpriteBatcher;
use crate::RendererError;
use rge_core::WorldState;
use std::collections::HashMap;
use std::io::Cursor;

/// Decodes a PNG byte slice into `(width, height, rgba8_bytes)`.
pub fn decode_png_rgba(bytes: &[u8]) -> Result<(u32, u32, Vec<u8>), RendererError> {
    let mut decoder = png::Decoder::new(Cursor::new(bytes));
    decoder.set_transformations(png::Transformations::EXPAND | png::Transformations::ALPHA);
    let mut reader = decoder
        .read_info()
        .map_err(|e| RendererError::ImageDecode(e.to_string()))?;
    let mut buf = vec![0; reader.output_buffer_size()];
    let info = reader
        .next_frame(&mut buf)
        .map_err(|e| RendererError::ImageDecode(e.to_string()))?;
    let raw = &buf[..info.buffer_size()];

    let rgba = match info.color_type {
        png::ColorType::Rgba => raw.to_vec(),
        png::ColorType::Rgb => {
            let mut out = Vec::with_capacity((info.width * info.height * 4) as usize);
            for chunk in raw.chunks_exact(3) {
                out.extend_from_slice(&[chunk[0], chunk[1], chunk[2], 255]);
            }
            out
        }
        png::ColorType::GrayscaleAlpha => {
            let mut out = Vec::with_capacity((info.width * info.height * 4) as usize);
            for chunk in raw.chunks_exact(2) {
                out.extend_from_slice(&[chunk[0], chunk[0], chunk[0], chunk[1]]);
            }
            out
        }
        png::ColorType::Grayscale => {
            let mut out = Vec::with_capacity((info.width * info.height * 4) as usize);
            for &g in raw {
                out.extend_from_slice(&[g, g, g, 255]);
            }
            out
        }
        other => {
            return Err(RendererError::ImageDecode(format!(
                "unsupported PNG color type: {other:?}"
            )));
        }
    };

    Ok((info.width, info.height, rgba))
}

/// Encodes an RGBA8 pixel buffer into a PNG byte vector.
pub fn encode_png_rgba(width: u32, height: u32, rgba: &[u8]) -> Result<Vec<u8>, RendererError> {
    let mut out = Vec::new();
    {
        let mut encoder = png::Encoder::new(&mut out, width, height);
        encoder.set_color(png::ColorType::Rgba);
        encoder.set_depth(png::BitDepth::Eight);
        let mut writer = encoder
            .write_header()
            .map_err(|e| RendererError::ImageEncode(e.to_string()))?;
        writer
            .write_image_data(rgba)
            .map_err(|e| RendererError::ImageEncode(e.to_string()))?;
    }
    Ok(out)
}

/// Deterministic headless CPU software rasterizer for CI offscreen PNG capture and visual diffing.
pub struct OffscreenRenderer;

impl OffscreenRenderer {
    pub fn render_rgba(world: &WorldState, width: u32, height: u32) -> Vec<u8> {
        let w = width.max(1) as usize;
        let h = height.max(1) as usize;
        let built = SpriteBatcher::build(world);

        let bg = [
            (built.background_color[0].clamp(0.0, 1.0) * 255.0).round() as u8,
            (built.background_color[1].clamp(0.0, 1.0) * 255.0).round() as u8,
            (built.background_color[2].clamp(0.0, 1.0) * 255.0).round() as u8,
            (built.background_color[3].clamp(0.0, 1.0) * 255.0).round() as u8,
        ];
        let mut fb = vec![0u8; w * h * 4];
        for px in fb.chunks_exact_mut(4) {
            px.copy_from_slice(&bg);
        }

        let mut cam = world.camera.clone();
        cam.set_viewport_size(width, height);

        let mut decoded_cache: HashMap<&str, (u32, u32, Vec<u8>)> = HashMap::new();
        for batch in &built.batches {
            if !decoded_cache.contains_key(batch.asset_path.as_str()) {
                if let Some(bytes) = world.project.assets.get(&batch.asset_path) {
                    if let Ok(img) = decode_png_rgba(bytes) {
                        decoded_cache.insert(batch.asset_path.as_str(), img);
                    }
                }
            }

            let start = batch.index_start as usize;
            let end = start + batch.index_count as usize;
            for quad in built.indices[start..end].chunks_exact(6) {
                let v0 = built.vertices[quad[0] as usize];
                let v2 = built.vertices[quad[2] as usize];
                let s0 = cam.world_to_screen(v0.position);
                let s2 = cam.world_to_screen(v2.position);

                let min_x = s0[0].min(s2[0]).floor().max(0.0) as usize;
                let max_x = s0[0].max(s2[0]).ceil().min(w as f32) as usize;
                let min_y = s0[1].min(s2[1]).floor().max(0.0) as usize;
                let max_y = s0[1].max(s2[1]).ceil().min(h as f32) as usize;

                let tint = v0.color;
                let tex = decoded_cache.get(batch.asset_path.as_str());

                for py in min_y..max_y {
                    for px in min_x..max_x {
                        let (sr, sg, sb, sa) = if let Some((tw, th, rgba)) = tex {
                            let u = if max_x > min_x {
                                (px - min_x) as f32 / (max_x - min_x) as f32
                            } else {
                                0.0
                            };
                            let v = if max_y > min_y {
                                (py - min_y) as f32 / (max_y - min_y) as f32
                            } else {
                                0.0
                            };
                            let tx = ((u * (*tw as f32)).floor() as u32).min(tw.saturating_sub(1));
                            let ty = ((v * (*th as f32)).floor() as u32).min(th.saturating_sub(1));
                            let off = ((ty * tw + tx) * 4) as usize;
                            (
                                rgba[off] as f32 / 255.0 * tint[0],
                                rgba[off + 1] as f32 / 255.0 * tint[1],
                                rgba[off + 2] as f32 / 255.0 * tint[2],
                                rgba[off + 3] as f32 / 255.0 * tint[3],
                            )
                        } else {
                            (tint[0], tint[1], tint[2], tint[3])
                        };

                        let dst = (py * w + px) * 4;
                        let inv_a = 1.0 - sa;
                        fb[dst] =
                            ((sr * sa + (fb[dst] as f32 / 255.0) * inv_a) * 255.0).round() as u8;
                        fb[dst + 1] = ((sg * sa + (fb[dst + 1] as f32 / 255.0) * inv_a) * 255.0)
                            .round() as u8;
                        fb[dst + 2] = ((sb * sa + (fb[dst + 2] as f32 / 255.0) * inv_a) * 255.0)
                            .round() as u8;
                        fb[dst + 3] = 255;
                    }
                }
            }
        }

        fb
    }

    pub fn render_png(
        world: &WorldState,
        width: u32,
        height: u32,
    ) -> Result<Vec<u8>, RendererError> {
        let rgba = Self::render_rgba(world, width, height);
        encode_png_rgba(width, height, &rgba)
    }
}
