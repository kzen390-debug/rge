use crate::batch::{SpriteBatcher, SpriteVertex};
use crate::RendererError;
use bytemuck::{Pod, Zeroable};
use raw_window_handle::{RawDisplayHandle, RawWindowHandle};
use rge_core::WorldState;
use std::collections::HashMap;
use wgpu::util::DeviceExt;

/// Active graphics backend selected at runtime.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RendererBackend {
    Vulkan,
    Gles3,
    Headless,
}

impl RendererBackend {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::Vulkan => "Vulkan",
            Self::Gles3 => "GLES3",
            Self::Headless => "Headless",
        }
    }
}

#[repr(C)]
#[derive(Debug, Clone, Copy, Pod, Zeroable)]
struct CameraUniform {
    view_proj: [[f32; 4]; 4],
}

struct CachedTexture {
    bind_group: wgpu::BindGroup,
}

struct ActiveSurface {
    surface: wgpu::Surface<'static>,
    config: wgpu::SurfaceConfiguration,
}

/// Metrics returned from a rendered frame.
#[derive(Debug, Clone, Copy, Default)]
pub struct RenderMetrics {
    pub sprite_count: usize,
    pub draw_calls: usize,
}

/// Native `wgpu` 2D renderer with Vulkan primary / GLES3 fallback and explicit surface teardown.
pub struct WgpuRenderer {
    instance: wgpu::Instance,
    backend: RendererBackend,
    device: wgpu::Device,
    queue: wgpu::Queue,
    pipeline: wgpu::RenderPipeline,
    camera_buffer: wgpu::Buffer,
    camera_bind_group: wgpu::BindGroup,
    texture_bind_group_layout: wgpu::BindGroupLayout,
    sampler: wgpu::Sampler,
    fallback_texture: CachedTexture,
    textures: HashMap<String, CachedTexture>,
    active_surface: Option<ActiveSurface>,
}

impl WgpuRenderer {
    /// Creates a `WgpuRenderer` attached to a native window surface (e.g. Android `ANativeWindow`).
    /// Prefers Vulkan and falls back automatically to OpenGL ES 3.
    ///
    /// # Safety
    /// The caller must guarantee `raw_window_handle` remains valid until `detach_surface()` is called.
    pub unsafe fn new_with_raw_window(
        raw_display_handle: RawDisplayHandle,
        raw_window_handle: RawWindowHandle,
        width: u32,
        height: u32,
    ) -> Result<Self, RendererError> {
        // Try Vulkan first, then GLES3 fallback.
        let candidates = [
            (wgpu::Backends::VULKAN, RendererBackend::Vulkan),
            (wgpu::Backends::GL, RendererBackend::Gles3),
        ];

        let mut last_err = "no compatible Vulkan or GLES3 adapter found".to_string();

        for (backends, backend_kind) in candidates {
            let instance = wgpu::Instance::new(&wgpu::InstanceDescriptor {
                backends,
                ..Default::default()
            });

            let surface_res =
                instance.create_surface_unsafe(wgpu::SurfaceTargetUnsafe::RawHandle {
                    raw_display_handle,
                    raw_window_handle,
                });
            let surface = match surface_res {
                Ok(s) => s,
                Err(err) => {
                    last_err = format!("{backend_kind:?} surface creation failed: {err}");
                    continue;
                }
            };

            let adapter_opt =
                pollster::block_on(instance.request_adapter(&wgpu::RequestAdapterOptions {
                    power_preference: wgpu::PowerPreference::HighPerformance,
                    compatible_surface: Some(&surface),
                    force_fallback_adapter: false,
                }));

            let Some(adapter) = adapter_opt else {
                last_err = format!("{backend_kind:?} adapter unavailable");
                continue;
            };

            let limits =
                wgpu::Limits::downlevel_webgl2_defaults().using_resolution(adapter.limits());
            let dev_res = pollster::block_on(adapter.request_device(
                &wgpu::DeviceDescriptor {
                    label: Some("rge-device"),
                    required_features: wgpu::Features::empty(),
                    required_limits: limits,
                    memory_hints: wgpu::MemoryHints::Performance,
                },
                None,
            ));

            let (device, queue) = match dev_res {
                Ok(pair) => pair,
                Err(err) => {
                    last_err = format!("{backend_kind:?} device creation failed: {err}");
                    continue;
                }
            };

            let caps = surface.get_capabilities(&adapter);
            let format = caps
                .formats
                .iter()
                .copied()
                .find(wgpu::TextureFormat::is_srgb)
                .or_else(|| caps.formats.first().copied())
                .ok_or_else(|| RendererError::Surface("surface exposes no formats".to_string()))?;

            let present_mode = if caps.present_modes.contains(&wgpu::PresentMode::Fifo) {
                wgpu::PresentMode::Fifo
            } else {
                caps.present_modes[0]
            };

            let config = wgpu::SurfaceConfiguration {
                usage: wgpu::TextureUsages::RENDER_ATTACHMENT,
                format,
                width: width.max(1),
                height: height.max(1),
                present_mode,
                alpha_mode: caps.alpha_modes[0],
                view_formats: vec![],
                desired_maximum_frame_latency: 2,
            };
            surface.configure(&device, &config);

            return Ok(Self::build_pipeline(
                instance,
                backend_kind,
                device,
                queue,
                ActiveSurface { surface, config },
            ));
        }

        Err(RendererError::BackendUnavailable(last_err))
    }

    fn build_pipeline(
        instance: wgpu::Instance,
        backend: RendererBackend,
        device: wgpu::Device,
        queue: wgpu::Queue,
        active_surface: ActiveSurface,
    ) -> Self {
        let shader = device.create_shader_module(wgpu::ShaderModuleDescriptor {
            label: Some("rge-sprite-shader"),
            source: wgpu::ShaderSource::Wgsl(include_str!("shader.wgsl").into()),
        });

        let camera_uniform = CameraUniform {
            view_proj: [
                [1.0, 0.0, 0.0, 0.0],
                [0.0, 1.0, 0.0, 0.0],
                [0.0, 0.0, 1.0, 0.0],
                [0.0, 0.0, 0.0, 1.0],
            ],
        };
        let camera_buffer = device.create_buffer_init(&wgpu::util::BufferInitDescriptor {
            label: Some("rge-camera-uniform"),
            contents: bytemuck::bytes_of(&camera_uniform),
            usage: wgpu::BufferUsages::UNIFORM | wgpu::BufferUsages::COPY_DST,
        });

        let camera_bind_group_layout =
            device.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor {
                label: Some("rge-camera-bgl"),
                entries: &[wgpu::BindGroupLayoutEntry {
                    binding: 0,
                    visibility: wgpu::ShaderStages::VERTEX,
                    ty: wgpu::BindingType::Buffer {
                        ty: wgpu::BufferBindingType::Uniform,
                        has_dynamic_offset: false,
                        min_binding_size: None,
                    },
                    count: None,
                }],
            });

        let camera_bind_group = device.create_bind_group(&wgpu::BindGroupDescriptor {
            label: Some("rge-camera-bg"),
            layout: &camera_bind_group_layout,
            entries: &[wgpu::BindGroupEntry {
                binding: 0,
                resource: camera_buffer.as_entire_binding(),
            }],
        });

        let texture_bind_group_layout =
            device.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor {
                label: Some("rge-texture-bgl"),
                entries: &[
                    wgpu::BindGroupLayoutEntry {
                        binding: 0,
                        visibility: wgpu::ShaderStages::FRAGMENT,
                        ty: wgpu::BindingType::Texture {
                            multisampled: false,
                            view_dimension: wgpu::TextureViewDimension::D2,
                            sample_type: wgpu::TextureSampleType::Float { filterable: true },
                        },
                        count: None,
                    },
                    wgpu::BindGroupLayoutEntry {
                        binding: 1,
                        visibility: wgpu::ShaderStages::FRAGMENT,
                        ty: wgpu::BindingType::Sampler(wgpu::SamplerBindingType::Filtering),
                        count: None,
                    },
                ],
            });

        let sampler = device.create_sampler(&wgpu::SamplerDescriptor {
            label: Some("rge-sprite-sampler"),
            address_mode_u: wgpu::AddressMode::ClampToEdge,
            address_mode_v: wgpu::AddressMode::ClampToEdge,
            mag_filter: wgpu::FilterMode::Nearest,
            min_filter: wgpu::FilterMode::Nearest,
            ..Default::default()
        });

        let pipeline_layout = device.create_pipeline_layout(&wgpu::PipelineLayoutDescriptor {
            label: Some("rge-sprite-pipeline-layout"),
            bind_group_layouts: &[&camera_bind_group_layout, &texture_bind_group_layout],
            push_constant_ranges: &[],
        });

        let pipeline = device.create_render_pipeline(&wgpu::RenderPipelineDescriptor {
            label: Some("rge-sprite-pipeline"),
            layout: Some(&pipeline_layout),
            vertex: wgpu::VertexState {
                module: &shader,
                entry_point: Some("vs_main"),
                buffers: &[SpriteVertex::layout()],
                compilation_options: wgpu::PipelineCompilationOptions::default(),
            },
            fragment: Some(wgpu::FragmentState {
                module: &shader,
                entry_point: Some("fs_main"),
                targets: &[Some(wgpu::ColorTargetState {
                    format: active_surface.config.format,
                    blend: Some(wgpu::BlendState::ALPHA_BLENDING),
                    write_mask: wgpu::ColorWrites::ALL,
                })],
                compilation_options: wgpu::PipelineCompilationOptions::default(),
            }),
            primitive: wgpu::PrimitiveState {
                topology: wgpu::PrimitiveTopology::TriangleList,
                ..Default::default()
            },
            depth_stencil: None,
            multisample: wgpu::MultisampleState::default(),
            multiview: None,
            cache: None,
        });

        let fallback_texture = Self::upload_rgba_texture(
            &device,
            &queue,
            &texture_bind_group_layout,
            &sampler,
            1,
            1,
            &[255, 255, 255, 255],
        );

        Self {
            instance,
            backend,
            device,
            queue,
            pipeline,
            camera_buffer,
            camera_bind_group,
            texture_bind_group_layout,
            sampler,
            fallback_texture,
            textures: HashMap::new(),
            active_surface: Some(active_surface),
        }
    }

    pub fn backend(&self) -> RendererBackend {
        self.backend
    }

    /// Reconfigures the active swapchain surface after viewport resize or rotation.
    pub fn resize(&mut self, width: u32, height: u32) {
        if let Some(active) = &mut self.active_surface {
            active.config.width = width.max(1);
            active.config.height = height.max(1);
            active.surface.configure(&self.device, &active.config);
        }
    }

    /// Synchronous teardown barrier: drops the `wgpu::Surface` and flushes device work
    /// BEFORE Android destroys the backing `ANativeWindow`.
    pub fn detach_surface(&mut self) {
        self.active_surface = None;
        self.device.poll(wgpu::Maintain::Wait);
    }

    /// Re-attaches a new native window surface (e.g., after Android Activity resume / rotation).
    ///
    /// # Safety
    /// The caller must guarantee `raw_window_handle` remains valid until `detach_surface()` is called.
    pub unsafe fn reattach_surface(
        &mut self,
        raw_display_handle: RawDisplayHandle,
        raw_window_handle: RawWindowHandle,
        width: u32,
        height: u32,
    ) -> Result<(), RendererError> {
        self.detach_surface();
        let surface = self
            .instance
            .create_surface_unsafe(wgpu::SurfaceTargetUnsafe::RawHandle {
                raw_display_handle,
                raw_window_handle,
            })
            .map_err(|e| RendererError::Surface(e.to_string()))?;

        let config = wgpu::SurfaceConfiguration {
            usage: wgpu::TextureUsages::RENDER_ATTACHMENT,
            format: wgpu::TextureFormat::Rgba8UnormSrgb,
            width: width.max(1),
            height: height.max(1),
            present_mode: wgpu::PresentMode::Fifo,
            alpha_mode: wgpu::CompositeAlphaMode::Auto,
            view_formats: vec![],
            desired_maximum_frame_latency: 2,
        };
        surface.configure(&self.device, &config);
        self.active_surface = Some(ActiveSurface { surface, config });
        Ok(())
    }

    /// Renders the active scene from `WorldState` to the attached swapchain surface.
    pub fn render_world(&mut self, world: &WorldState) -> Result<RenderMetrics, RendererError> {
        let built = SpriteBatcher::build(world);

        // Ensure all referenced sprite textures are uploaded.
        for batch in &built.batches {
            if !self.textures.contains_key(&batch.asset_path) {
                if let Some(bytes) = world.project.assets.get(&batch.asset_path) {
                    if let Ok((w, h, rgba)) = crate::offscreen::decode_png_rgba(bytes) {
                        let tex = Self::upload_rgba_texture(
                            &self.device,
                            &self.queue,
                            &self.texture_bind_group_layout,
                            &self.sampler,
                            w,
                            h,
                            &rgba,
                        );
                        self.textures.insert(batch.asset_path.clone(), tex);
                    }
                }
            }
        }

        let Some(active) = &self.active_surface else {
            return Ok(RenderMetrics::default());
        };

        let camera_uniform = CameraUniform {
            view_proj: world.camera.view_proj_matrix(),
        };
        self.queue
            .write_buffer(&self.camera_buffer, 0, bytemuck::bytes_of(&camera_uniform));

        let output = match active.surface.get_current_texture() {
            Ok(frame) => frame,
            Err(wgpu::SurfaceError::Lost | wgpu::SurfaceError::Outdated) => {
                active.surface.configure(&self.device, &active.config);
                return Ok(RenderMetrics::default());
            }
            Err(err) => return Err(RendererError::Surface(err.to_string())),
        };

        let view = output
            .texture
            .create_view(&wgpu::TextureViewDescriptor::default());

        let vertex_buffer = if !built.vertices.is_empty() {
            Some(
                self.device
                    .create_buffer_init(&wgpu::util::BufferInitDescriptor {
                        label: Some("rge-frame-vb"),
                        contents: bytemuck::cast_slice(&built.vertices),
                        usage: wgpu::BufferUsages::VERTEX,
                    }),
            )
        } else {
            None
        };

        let index_buffer = if !built.indices.is_empty() {
            Some(
                self.device
                    .create_buffer_init(&wgpu::util::BufferInitDescriptor {
                        label: Some("rge-frame-ib"),
                        contents: bytemuck::cast_slice(&built.indices),
                        usage: wgpu::BufferUsages::INDEX,
                    }),
            )
        } else {
            None
        };

        let mut encoder = self
            .device
            .create_command_encoder(&wgpu::CommandEncoderDescriptor {
                label: Some("rge-frame-encoder"),
            });

        {
            let bg = built.background_color;
            let mut rpass = encoder.begin_render_pass(&wgpu::RenderPassDescriptor {
                label: Some("rge-sprite-pass"),
                color_attachments: &[Some(wgpu::RenderPassColorAttachment {
                    view: &view,
                    resolve_target: None,
                    ops: wgpu::Operations {
                        load: wgpu::LoadOp::Clear(wgpu::Color {
                            r: bg[0] as f64,
                            g: bg[1] as f64,
                            b: bg[2] as f64,
                            a: bg[3] as f64,
                        }),
                        store: wgpu::StoreOp::Store,
                    },
                })],
                depth_stencil_attachment: None,
                timestamp_writes: None,
                occlusion_query_set: None,
            });

            if let (Some(vb), Some(ib)) = (&vertex_buffer, &index_buffer) {
                rpass.set_pipeline(&self.pipeline);
                rpass.set_bind_group(0, &self.camera_bind_group, &[]);
                rpass.set_vertex_buffer(0, vb.slice(..));
                rpass.set_index_buffer(ib.slice(..), wgpu::IndexFormat::Uint32);

                for batch in &built.batches {
                    let tex = self
                        .textures
                        .get(&batch.asset_path)
                        .unwrap_or(&self.fallback_texture);
                    rpass.set_bind_group(1, &tex.bind_group, &[]);
                    rpass.draw_indexed(
                        batch.index_start..(batch.index_start + batch.index_count),
                        0,
                        0..1,
                    );
                }
            }
        }

        self.queue.submit(std::iter::once(encoder.finish()));
        output.present();

        Ok(RenderMetrics {
            sprite_count: built.sprite_count,
            draw_calls: built.batches.len(),
        })
    }

    fn upload_rgba_texture(
        device: &wgpu::Device,
        queue: &wgpu::Queue,
        layout: &wgpu::BindGroupLayout,
        sampler: &wgpu::Sampler,
        width: u32,
        height: u32,
        rgba: &[u8],
    ) -> CachedTexture {
        let size = wgpu::Extent3d {
            width: width.max(1),
            height: height.max(1),
            depth_or_array_layers: 1,
        };
        let texture = device.create_texture(&wgpu::TextureDescriptor {
            label: Some("rge-sprite-tex"),
            size,
            mip_level_count: 1,
            sample_count: 1,
            dimension: wgpu::TextureDimension::D2,
            format: wgpu::TextureFormat::Rgba8UnormSrgb,
            usage: wgpu::TextureUsages::TEXTURE_BINDING | wgpu::TextureUsages::COPY_DST,
            view_formats: &[],
        });

        queue.write_texture(
            wgpu::TexelCopyTextureInfo {
                texture: &texture,
                mip_level: 0,
                origin: wgpu::Origin3d::ZERO,
                aspect: wgpu::TextureAspect::All,
            },
            rgba,
            wgpu::TexelCopyBufferLayout {
                offset: 0,
                bytes_per_row: Some(4 * size.width),
                rows_per_image: Some(size.height),
            },
            size,
        );

        let view = texture.create_view(&wgpu::TextureViewDescriptor::default());
        let bind_group = device.create_bind_group(&wgpu::BindGroupDescriptor {
            label: Some("rge-sprite-tex-bg"),
            layout,
            entries: &[
                wgpu::BindGroupEntry {
                    binding: 0,
                    resource: wgpu::BindingResource::TextureView(&view),
                },
                wgpu::BindGroupEntry {
                    binding: 1,
                    resource: wgpu::BindingResource::Sampler(sampler),
                },
            ],
        });

        CachedTexture { bind_group }
    }
}
