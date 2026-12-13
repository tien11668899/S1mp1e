//! The account page's 3D skin: the model's faces (crate::skin3d, projected on the CPU) drawn into a texture of their
//! own — with depth and 4× multisampling, the skin's texels sampled sharp — then laid onto the page content like a
//! picture (over its rects and pictures, under its text), where the glass above sees it like the rest of the page.
//! The model is drawn again only when something about it changed (its turn, the skin, the size, the highlight); a
//! still model costs one textured quad a frame.

use super::{sampler_entry, texture_entry, uniform_entry};
use crate::scene::SkinView;
use crate::skin3d::{quads, Pose};

const SAMPLES: u32 = 4;
const COLOR: wgpu::TextureFormat = wgpu::TextureFormat::Rgba8Unorm;
const DEPTH: wgpu::TextureFormat = wgpu::TextureFormat::Depth32Float;
/// 6 parts × 6 faces × 2 layers, two triangles a face
const MAX_VERTICES: usize = 72 * 6;
/// The model's own textures are let go after this many frames without it on screen.
const IDLE_FRAMES: u32 = 120;
/// Never bigger than this a side (px).
const MAX_SIDE: f32 = 2048.0;

#[repr(C)]
#[derive(Clone, Copy, bytemuck::Pod, bytemuck::Zeroable)]
struct Vertex {
    pos: [f32; 4],
    uv: [f32; 2],
    light: [f32; 2],
    bounds: [f32; 4],
}

#[repr(C)]
#[derive(Clone, Copy, bytemuck::Pod, bytemuck::Zeroable)]
struct ModelUbo {
    tint: [f32; 4],
}

#[repr(C)]
#[derive(Clone, Copy, bytemuck::Pod, bytemuck::Zeroable)]
struct CompUbo {
    rect: [f32; 4],
    screen: [f32; 4],
}

/// The model's picture at one size: the multisampled colour and depth it is drawn with, the resolved picture, and the
/// bind group that lays it onto the page.
struct Target {
    size: [u32; 2],
    msaa: wgpu::TextureView,
    depth: wgpu::TextureView,
    resolved: wgpu::TextureView,
    group: wgpu::BindGroup,
}

/// What the picture in the target shows.
#[derive(Clone, PartialEq)]
struct Drawn {
    pose: Pose,
    size: [u32; 2],
    generation: u64,
    tint: [f32; 4],
}

pub struct Skin3d {
    inner_pipe: wgpu::RenderPipeline,
    outer_pipe: wgpu::RenderPipeline,
    model_ubo: wgpu::Buffer,
    model_group: wgpu::BindGroup,
    skin: wgpu::Texture,
    generation: Option<u64>,
    vertices: wgpu::Buffer,
    comp_layout: wgpu::BindGroupLayout,
    comp_pl: wgpu::PipelineLayout,
    comp_module: wgpu::ShaderModule,
    /// one compositing pipeline per target format (the page's layer, or the window itself on software drawing)
    comp_pipes: Vec<(wgpu::TextureFormat, wgpu::RenderPipeline)>,
    comp_ubo: wgpu::Buffer,
    linear: wgpu::Sampler,
    target: Option<Target>,
    drawn: Option<Drawn>,
    idle: u32,
}

impl Skin3d {
    pub fn new(device: &wgpu::Device) -> Skin3d {
        let model_layout = device.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor {
            label: Some("skin model"),
            entries: &[uniform_entry(0, wgpu::ShaderStages::FRAGMENT), texture_entry(1), sampler_entry(2)],
        });
        let comp_layout = device.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor {
            label: Some("skin picture"),
            entries: &[uniform_entry(0, wgpu::ShaderStages::VERTEX_FRAGMENT), texture_entry(1), sampler_entry(2)],
        });
        let layout = |l: &wgpu::BindGroupLayout| {
            device.create_pipeline_layout(&wgpu::PipelineLayoutDescriptor { label: None, bind_group_layouts: &[Some(l)], ..Default::default() })
        };
        let model_pl = layout(&model_layout);
        let comp_pl = layout(&comp_layout);
        let module = device.create_shader_module(wgpu::ShaderModuleDescriptor {
            label: Some("skin3d.wgsl"),
            source: wgpu::ShaderSource::Wgsl(include_str!("skin3d.wgsl").into()),
        });
        let comp_module = device.create_shader_module(wgpu::ShaderModuleDescriptor {
            label: Some("skin_comp.wgsl"),
            source: wgpu::ShaderSource::Wgsl(include_str!("skin_comp.wgsl").into()),
        });
        let attrs = wgpu::vertex_attr_array![0 => Float32x4, 1 => Float32x2, 2 => Float32x2, 3 => Float32x4];
        let pipe = |fragment: &str, blend: Option<wgpu::BlendState>| {
            device.create_render_pipeline(&wgpu::RenderPipelineDescriptor {
                label: Some(fragment),
                layout: Some(&model_pl),
                vertex: wgpu::VertexState {
                    module: &module,
                    entry_point: Some("vs_model"),
                    compilation_options: Default::default(),
                    buffers: &[Some(wgpu::VertexBufferLayout {
                        array_stride: std::mem::size_of::<Vertex>() as u64,
                        step_mode: wgpu::VertexStepMode::Vertex,
                        attributes: &attrs,
                    })],
                },
                // faces turned away were left out on the CPU; the outer layer shows its inside through clear texels
                primitive: wgpu::PrimitiveState { topology: wgpu::PrimitiveTopology::TriangleList, cull_mode: None, ..Default::default() },
                depth_stencil: Some(wgpu::DepthStencilState {
                    format: DEPTH,
                    depth_write_enabled: Some(true),
                    depth_compare: Some(wgpu::CompareFunction::Less),
                    stencil: Default::default(),
                    bias: Default::default(),
                }),
                multisample: wgpu::MultisampleState { count: SAMPLES, mask: !0, alpha_to_coverage_enabled: false },
                fragment: Some(wgpu::FragmentState {
                    module: &module,
                    entry_point: Some(fragment),
                    compilation_options: Default::default(),
                    targets: &[Some(wgpu::ColorTargetState { format: COLOR, blend, write_mask: wgpu::ColorWrites::ALL })],
                }),
                multiview_mask: None,
                cache: None,
            })
        };
        let inner_pipe = pipe("fs_inner", None);
        let outer_pipe = pipe("fs_outer", Some(wgpu::BlendState::PREMULTIPLIED_ALPHA_BLENDING));
        let nearest = device.create_sampler(&wgpu::SamplerDescriptor { label: Some("skin texels"), ..Default::default() });
        let linear = device.create_sampler(&wgpu::SamplerDescriptor {
            label: Some("skin picture"),
            mag_filter: wgpu::FilterMode::Linear,
            min_filter: wgpu::FilterMode::Linear,
            ..Default::default()
        });
        let skin = device.create_texture(&wgpu::TextureDescriptor {
            label: Some("skin"),
            size: wgpu::Extent3d { width: 64, height: 64, depth_or_array_layers: 1 },
            mip_level_count: 1,
            sample_count: 1,
            dimension: wgpu::TextureDimension::D2,
            format: COLOR,
            usage: wgpu::TextureUsages::TEXTURE_BINDING | wgpu::TextureUsages::COPY_DST,
            view_formats: &[],
        });
        let skin_view = skin.create_view(&Default::default());
        let model_ubo = super::buffer(device, "skin model", std::mem::size_of::<ModelUbo>(), wgpu::BufferUsages::UNIFORM);
        let model_group = device.create_bind_group(&wgpu::BindGroupDescriptor {
            label: Some("skin model"),
            layout: &model_layout,
            entries: &[
                wgpu::BindGroupEntry { binding: 0, resource: model_ubo.as_entire_binding() },
                wgpu::BindGroupEntry { binding: 1, resource: wgpu::BindingResource::TextureView(&skin_view) },
                wgpu::BindGroupEntry { binding: 2, resource: wgpu::BindingResource::Sampler(&nearest) },
            ],
        });
        let vertices = super::buffer(device, "skin faces", std::mem::size_of::<Vertex>() * MAX_VERTICES, wgpu::BufferUsages::VERTEX);
        let comp_ubo = super::buffer(device, "skin picture", std::mem::size_of::<CompUbo>(), wgpu::BufferUsages::UNIFORM);
        Skin3d {
            inner_pipe,
            outer_pipe,
            model_ubo,
            model_group,
            skin,
            generation: None,
            vertices,
            comp_layout,
            comp_pl,
            comp_module,
            comp_pipes: Vec::new(),
            comp_ubo,
            linear,
            target: None,
            drawn: None,
            idle: 0,
        }
    }

    /// This frame's model, drawn into its texture when anything about it changed (into `enc`, before the pass that
    /// lays it onto the page). Returns whether there is a picture to lay down (`composite`) on a target of `screen`
    /// pixels in `format`. A frame without the model counts toward letting its textures go.
    #[allow(clippy::too_many_arguments)]
    pub fn prepare(
        &mut self,
        device: &wgpu::Device,
        queue: &wgpu::Queue,
        enc: &mut wgpu::CommandEncoder,
        view: Option<&SkinView>,
        scale: f32,
        screen: [u32; 2],
        format: wgpu::TextureFormat,
    ) -> bool {
        let Some(v) = view else {
            self.idle = self.idle.saturating_add(1);
            if self.idle > IDLE_FRAMES {
                self.target = None;
                self.drawn = None;
            }
            return false;
        };
        self.idle = 0;
        let px = [
            (v.rect[0] * scale).round(),
            (v.rect[1] * scale).round(),
            (v.rect[2] * scale).round().clamp(1.0, MAX_SIDE),
            (v.rect[3] * scale).round().clamp(1.0, MAX_SIDE),
        ];
        let (sw, sh) = (screen[0] as f32, screen[1] as f32);
        if v.opacity <= 0.002 || px[0] >= sw || px[1] >= sh || px[0] + px[2] <= 0.0 || px[1] + px[3] <= 0.0 {
            return false;
        }
        let size = [px[2] as u32, px[3] as u32];
        if self.target.as_ref().is_none_or(|t| t.size != size) {
            self.target = Some(self.make_target(device, size));
            self.drawn = None;
        }
        if self.generation != Some(v.generation) && v.texture.dimensions() == (64, 64) {
            queue.write_texture(
                self.skin.as_image_copy(),
                v.texture.as_raw(),
                wgpu::TexelCopyBufferLayout { offset: 0, bytes_per_row: Some(64 * 4), rows_per_image: Some(64) },
                wgpu::Extent3d { width: 64, height: 64, depth_or_array_layers: 1 },
            );
            self.generation = Some(v.generation);
            self.drawn = None;
        }
        if !self.comp_pipes.iter().any(|(f, _)| *f == format) {
            let p = self.comp_pipe(device, format);
            self.comp_pipes.push((format, p));
        }
        queue.write_buffer(&self.comp_ubo, 0, bytemuck::bytes_of(&CompUbo { rect: px, screen: [sw, sh, v.opacity.min(1.0), 0.0] }));
        let want = Drawn { pose: v.pose, size, generation: v.generation, tint: v.tint };
        if self.drawn.as_ref() == Some(&want) {
            return true;
        }
        let Some(t) = &self.target else { return false };
        let qs = quads(&v.pose, [size[0] as f32, size[1] as f32]);
        let n_inner = qs.iter().filter(|q| !q.outer).count();
        let mut verts: Vec<Vertex> = Vec::with_capacity(qs.len() * 6);
        for q in qs.iter().take(MAX_VERTICES / 6) {
            let vx = |i: usize| Vertex { pos: q.clip[i], uv: q.uv[i], light: [q.shade, q.tint], bounds: q.bounds };
            verts.extend([vx(0), vx(1), vx(2), vx(0), vx(2), vx(3)]);
        }
        queue.write_buffer(&self.vertices, 0, bytemuck::cast_slice(&verts));
        queue.write_buffer(&self.model_ubo, 0, bytemuck::bytes_of(&ModelUbo { tint: v.tint }));
        {
            let mut pass = enc.begin_render_pass(&wgpu::RenderPassDescriptor {
                label: Some("skin model"),
                color_attachments: &[Some(wgpu::RenderPassColorAttachment {
                    view: &t.msaa,
                    resolve_target: Some(&t.resolved),
                    depth_slice: None,
                    ops: wgpu::Operations { load: wgpu::LoadOp::Clear(wgpu::Color::TRANSPARENT), store: wgpu::StoreOp::Discard },
                })],
                depth_stencil_attachment: Some(wgpu::RenderPassDepthStencilAttachment {
                    view: &t.depth,
                    depth_ops: Some(wgpu::Operations { load: wgpu::LoadOp::Clear(1.0), store: wgpu::StoreOp::Discard }),
                    stencil_ops: None,
                }),
                ..Default::default()
            });
            pass.set_vertex_buffer(0, self.vertices.slice(..));
            pass.set_bind_group(0, &self.model_group, &[]);
            let inner = (n_inner * 6).min(verts.len()) as u32;
            if inner > 0 {
                pass.set_pipeline(&self.inner_pipe);
                pass.draw(0..inner, 0..1);
            }
            if (verts.len() as u32) > inner {
                pass.set_pipeline(&self.outer_pipe);
                pass.draw(inner..verts.len() as u32, 0..1);
            }
        }
        self.drawn = Some(want);
        true
    }

    /// Lay the model's picture onto the target being drawn (after `prepare` said there is one, in that format).
    pub fn composite(&self, pass: &mut wgpu::RenderPass<'_>, format: wgpu::TextureFormat) {
        let (Some(t), Some((_, pipe))) = (&self.target, self.comp_pipes.iter().find(|(f, _)| *f == format)) else { return };
        pass.set_pipeline(pipe);
        pass.set_bind_group(0, &t.group, &[]);
        pass.draw(0..4, 0..1);
    }

    fn make_target(&self, device: &wgpu::Device, size: [u32; 2]) -> Target {
        let extent = wgpu::Extent3d { width: size[0], height: size[1], depth_or_array_layers: 1 };
        let tex = |label, format, samples, usage| {
            device.create_texture(&wgpu::TextureDescriptor {
                label: Some(label),
                size: extent,
                mip_level_count: 1,
                sample_count: samples,
                dimension: wgpu::TextureDimension::D2,
                format,
                usage,
                view_formats: &[],
            })
        };
        let msaa = tex("skin model (samples)", COLOR, SAMPLES, wgpu::TextureUsages::RENDER_ATTACHMENT);
        let depth = tex("skin model (depth)", DEPTH, SAMPLES, wgpu::TextureUsages::RENDER_ATTACHMENT);
        let resolved = tex("skin model", COLOR, 1, wgpu::TextureUsages::RENDER_ATTACHMENT | wgpu::TextureUsages::TEXTURE_BINDING);
        let rv = resolved.create_view(&Default::default());
        let group = device.create_bind_group(&wgpu::BindGroupDescriptor {
            label: Some("skin picture"),
            layout: &self.comp_layout,
            entries: &[
                wgpu::BindGroupEntry { binding: 0, resource: self.comp_ubo.as_entire_binding() },
                wgpu::BindGroupEntry { binding: 1, resource: wgpu::BindingResource::TextureView(&rv) },
                wgpu::BindGroupEntry { binding: 2, resource: wgpu::BindingResource::Sampler(&self.linear) },
            ],
        });
        Target { size, msaa: msaa.create_view(&Default::default()), depth: depth.create_view(&Default::default()), resolved: rv, group }
    }

    fn comp_pipe(&self, device: &wgpu::Device, format: wgpu::TextureFormat) -> wgpu::RenderPipeline {
        device.create_render_pipeline(&wgpu::RenderPipelineDescriptor {
            label: Some("skin picture"),
            layout: Some(&self.comp_pl),
            vertex: wgpu::VertexState { module: &self.comp_module, entry_point: Some("vs_comp"), compilation_options: Default::default(), buffers: &[] },
            primitive: wgpu::PrimitiveState { topology: wgpu::PrimitiveTopology::TriangleStrip, ..Default::default() },
            depth_stencil: None,
            multisample: Default::default(),
            fragment: Some(wgpu::FragmentState {
                module: &self.comp_module,
                entry_point: Some("fs_comp"),
                compilation_options: Default::default(),
                targets: &[Some(wgpu::ColorTargetState {
                    format,
                    blend: Some(wgpu::BlendState::PREMULTIPLIED_ALPHA_BLENDING),
                    write_mask: wgpu::ColorWrites::ALL,
                })],
            }),
            multiview_mask: None,
            cache: None,
        })
    }
}
