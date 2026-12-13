//! wgpu renderer.
//!
//! iOS composites glass in layers, each sampling what is already beneath it (nested CABackdropLayers). A frame here
//! does the same in stages, all window-sized:
//! 1. `back`: the background and the page content (rects, icons, text), with a blurred mip chain;
//! 2. the page's top: the scroll-edge blur bands (frost.wgsl part of shaders.wgsl, sampling back's mips), then what
//!    stays above the scrolled page (inline title, pinned rows); back's mips are rebuilt when a band was drawn;
//! 3. `layer1`: back + the glass elements (glass.wgsl), with its own mip chain;
//! 4. `layer2`: layer1 + layers that sample layer1 (the tab bar's resting selection capsule, overlay.wgsl, and its
//!    lifted lens, glass.wgsl);
//! 5. target: layer2 with the tab bar's vibrant content (two masks, vibrant.wgsl), then the overlay (rects, icons,
//!    text on glass);
//! 6. blur groups: each drawn into `groups.content`, blurred across into `groups.tmp`, blurred down onto the target
//!    with its opacity (only while a group is in use; the two textures are dropped when idle).

mod light;
mod luma;
mod pano;
mod skin3d;
pub mod text;

pub use pano::{PanoImage, Snow, FADE_SECS};

use crate::glass::GlassGpu;
use crate::scene::{PillGpu, RectGpu, Scene, SpriteGpu, VibrantGpu, MAX_GROUPS};
use crate::ui::icons::IconAtlas;
use anyhow::{anyhow, Context, Result};
use std::sync::Arc;
use text::{Fonts, TextLayer};
use winit::window::Window;

const FMT: wgpu::TextureFormat = wgpu::TextureFormat::Rgba8Unorm;
/// Enough levels for blur radii up to ~128 px.
const MAX_MIPS: u32 = 8;
const MAX_GLASS: usize = 64;
const MAX_PILLS: usize = 16;
const MAX_RECTS: usize = 2048;
const MAX_SPRITES: usize = 1024;

#[repr(C)]
#[derive(Clone, Copy, bytemuck::Pod, bytemuck::Zeroable)]
struct FrameUbo {
    screen: [f32; 4],
}

#[repr(C)]
#[derive(Clone, Copy, bytemuck::Pod, bytemuck::Zeroable)]
struct XformUbo {
    xform: [f32; 4],
}

/// A window-sized texture, optionally with a blurred mip chain.
struct Layer {
    _texture: wgpu::Texture,
    mips: Vec<wgpu::TextureView>,
    all: wgpu::TextureView,
    /// the blurred levels only (mip 1 on): read while mip 0 is drawn to
    from1: Option<wgpu::TextureView>,
    down: Vec<wgpu::BindGroup>,
}

impl Layer {
    fn new(r: &Pipes, device: &wgpu::Device, label: &str, w: u32, h: u32, mips: u32) -> Layer {
        let texture = device.create_texture(&wgpu::TextureDescriptor {
            label: Some(label),
            size: wgpu::Extent3d { width: w, height: h, depth_or_array_layers: 1 },
            mip_level_count: mips,
            sample_count: 1,
            dimension: wgpu::TextureDimension::D2,
            format: FMT,
            // COPY_SRC: `back`'s small level is read back for luma-following glass (luma.rs)
            usage: wgpu::TextureUsages::RENDER_ATTACHMENT | wgpu::TextureUsages::TEXTURE_BINDING | wgpu::TextureUsages::COPY_SRC,
            view_formats: &[],
        });
        let views: Vec<wgpu::TextureView> = (0..mips)
            .map(|m| texture.create_view(&wgpu::TextureViewDescriptor { base_mip_level: m, mip_level_count: Some(1), ..Default::default() }))
            .collect();
        let down = (1..mips as usize)
            .map(|m| {
                let sw = (w >> (m - 1)).max(1) as f32;
                let sh = (h >> (m - 1)).max(1) as f32;
                full_group(device, &r.full_layout, &uniform(device, &XformUbo { xform: [1.0 / sw, 1.0 / sh, 0.0, 0.0] }), &views[m - 1], &r.linear)
            })
            .collect();
        let all = texture.create_view(&wgpu::TextureViewDescriptor::default());
        let from1 =
            (mips > 1).then(|| texture.create_view(&wgpu::TextureViewDescriptor { base_mip_level: 1, mip_level_count: Some(mips - 1), ..Default::default() }));
        Layer { _texture: texture, mips: views, all, from1, down }
    }

    fn build_mips(&self, enc: &mut wgpu::CommandEncoder, r: &Pipes) {
        for (m, group) in self.down.iter().enumerate() {
            full_pass(enc, &self.mips[m + 1], &r.down_pipe, group, "downsample", None);
        }
    }
}

/// Pipelines, layouts and samplers (independent of the window size).
struct Pipes {
    full_layout: wgpu::BindGroupLayout,
    glass_layout: wgpu::BindGroupLayout,
    sprite_layout: wgpu::BindGroupLayout,
    vibrant_layout: wgpu::BindGroupLayout,
    rect_layout: wgpu::BindGroupLayout,
    pano_layout: wgpu::BindGroupLayout,
    /// the panorama into `back` / straight into the window (software drawing's once-per-size background)
    pano_pipe: wgpu::RenderPipeline,
    pano_pipe_surface: wgpu::RenderPipeline,
    cover_pipe: wgpu::RenderPipeline,
    /// the background straight into the window's format (software drawing scales it once per size with this)
    cover_pipe_surface: wgpu::RenderPipeline,
    down_pipe: wgpu::RenderPipeline,
    blit_pipe: wgpu::RenderPipeline,
    glass_pipe: wgpu::RenderPipeline,
    pill_pipe: wgpu::RenderPipeline,
    vibrant_pipe: wgpu::RenderPipeline,
    rect_pipe: wgpu::RenderPipeline,
    rect_pipe_surface: wgpu::RenderPipeline,
    sprite_pipe: wgpu::RenderPipeline,
    sprite_pipe_surface: wgpu::RenderPipeline,
    blur_pipe: wgpu::RenderPipeline,
    blur_out_pipe: wgpu::RenderPipeline,
    frost_pipe: wgpu::RenderPipeline,
    linear: wgpu::Sampler,
    trilinear: wgpu::Sampler,
}

/// Everything sized to the window.
struct Targets {
    back: Layer,
    layer1: Layer,
    layer2: Layer,
    mask: Layer,
    mask_sel: Layer,
    cover_group: wgpu::BindGroup,
    blit_back: wgpu::BindGroup,
    blit_layer1: wgpu::BindGroup,
    glass_group: wgpu::BindGroup,
    pill_group: wgpu::BindGroup,
    lens_group: wgpu::BindGroup,
    vibrant_group: wgpu::BindGroup,
    /// the scroll edges (at most two bands): their uniforms and bind groups over the backdrop's blurred levels
    frost_ubos: [wgpu::Buffer; 2],
    frost_groups: Vec<wgpu::BindGroup>,
}

/// The page under a modal layer (menus, sheets, alerts): drawn first in the window's own format, then sampled as the
/// modal pass's background the way the background image is (`fs_cover` with an identity transform).
struct PageTarget {
    size: (u32, u32),
    _texture: wgpu::Texture,
    view: wgpu::TextureView,
    _ubo: wgpu::Buffer,
    group: wgpu::BindGroup,
}

/// The two window-sized textures blur groups need, made on first use and dropped after a second without groups.
struct GroupTargets {
    content: Layer,
    tmp: Layer,
    /// per group: content → tmp (horizontal), tmp → target (vertical, with opacity)
    across: Vec<wgpu::BindGroup>,
    down: Vec<wgpu::BindGroup>,
}

/// One storage buffer of instances, split into ranges per stage.
struct Instances {
    buf: wgpu::Buffer,
    cap: usize,
    stride: usize,
}

impl Instances {
    fn new<T>(device: &wgpu::Device, label: &str, cap: usize) -> Self {
        let stride = std::mem::size_of::<T>();
        Instances { buf: buffer(device, label, stride * cap, wgpu::BufferUsages::STORAGE), cap, stride }
    }
}

/// The window a renderer draws into, as the renderer thread can use it: winit hands the window's handle out on the UI
/// thread only, so it is taken there (`new`) and carried along with the window it belongs to.
#[derive(Clone)]
pub struct WindowRef {
    window: Arc<Window>,
    /// the window and its module (Vulkan needs both to make a surface)
    #[cfg(windows)]
    hwnd: std::num::NonZeroIsize,
    #[cfg(windows)]
    hinstance: Option<std::num::NonZeroIsize>,
}

impl WindowRef {
    /// On the UI thread.
    pub fn new(window: &Arc<Window>) -> Result<WindowRef> {
        #[cfg(windows)]
        {
            use winit::raw_window_handle::{HasWindowHandle, RawWindowHandle};
            match window.window_handle().map(|h| h.as_raw()) {
                Ok(RawWindowHandle::Win32(w)) => Ok(WindowRef { window: window.clone(), hwnd: w.hwnd, hinstance: w.hinstance }),
                _ => Err(anyhow!("無法取得視窗")),
            }
        }
        #[cfg(not(windows))]
        Ok(WindowRef { window: window.clone() })
    }

    /// A surface on the window, from any thread.
    fn surface(&self, instance: &wgpu::Instance) -> Result<wgpu::Surface<'static>> {
        #[cfg(windows)]
        {
            let target = wgpu::SurfaceTargetUnsafe::RawHandle {
                raw_display_handle: Some(wgpu::rwh::RawDisplayHandle::Windows(wgpu::rwh::WindowsDisplayHandle::new())),
                raw_window_handle: wgpu::rwh::RawWindowHandle::Win32({
                    let mut h = wgpu::rwh::Win32WindowHandle::new(self.hwnd);
                    h.hinstance = self.hinstance;
                    h
                }),
            };
            // SAFETY: the HWND is this window's, and the renderer keeps the window (Arc) until after its surface is gone
            // (Renderer::window is its last field, dropped last)
            unsafe { instance.create_surface_unsafe(target) }.context("無法建立視窗的繪圖表面")
        }
        #[cfg(not(windows))]
        instance.create_surface(self.window.clone()).context("無法建立視窗的繪圖表面")
    }
}

pub struct Renderer {
    /// kept to make the surface again when Windows takes it away (CurrentSurfaceTexture::Lost)
    instance: wgpu::Instance,
    surface: wgpu::Surface<'static>,
    /// a GPU error wgpu reported outside any error scope, or the device lost (a driver reset): the window cannot be
    /// drawn on this device any more, so `render` hands it back and main.rs makes a renderer on the software adapter
    trouble: Arc<std::sync::Mutex<Option<String>>>,
    /// which adapter draws (for the log), and whether it is Windows' software renderer
    info: String,
    software: bool,
    /// software drawing: the background scaled to the window, copied in under every frame when the window's surface
    /// can be copied to (`copy_bg`), drawn by its pass otherwise
    light_bg: Option<wgpu::Texture>,
    copy_bg: bool,
    /// software drawing has made its text layers again at its first frame (see draw_light)
    text_remade: bool,
    device: wgpu::Device,
    queue: wgpu::Queue,
    config: wgpu::SurfaceConfiguration,
    scale: f32,
    pipes: Pipes,
    frame_ubo: wgpu::Buffer,
    vibrant_ubo: wgpu::Buffer,
    glass_sbo: wgpu::Buffer,
    pill_sbo: wgpu::Buffer,
    lens_sbo: wgpu::Buffer,
    rects: Instances,
    sprites: Instances,
    rect_group: wgpu::BindGroup,
    atlas_tex: wgpu::Texture,
    /// mod / project pictures (RGBA, premultiplied), written slot by slot
    images_tex: wgpu::Texture,
    sprite_group: wgpu::BindGroup,
    atlas_generation: u64,
    background: (wgpu::TextureView, [u32; 2]),
    /// the background panorama (none: the picture above): what is shown, what fades in over it and since when, the
    /// camera's turn (radians) the software background was last drawn at
    pano_ubo: wgpu::Buffer,
    pano_cur: Option<pano::CubeTex>,
    pano_next: Option<pano::CubeTex>,
    pano_group: Option<wgpu::BindGroup>,
    pano_fade: Option<std::time::Instant>,
    pano_yaw: f32,
    targets: Targets,
    pub fonts: Fonts,
    content_text: TextLayer,
    top_text: TextLayer,
    text: TextLayer,
    mask_text: TextLayer,
    sel_text: TextLayer,
    /// blur groups: two uniform buffers each (across, down), their text, and the textures while in use
    group_ubos: Vec<[wgpu::Buffer; 2]>,
    group_texts: Vec<TextLayer>,
    groups: Option<GroupTargets>,
    groups_idle: u32,
    /// the finished page a modal layer is drawn over (made on first use, dropped after 90 frames without one)
    page: Option<PageTarget>,
    page_idle: u32,
    /// the page backdrop's luma, read back for luma-following glass
    luma: luma::LumaReadback,
    /// the account page's 3D skin (made the first time it is shown)
    skin3d: Option<skin3d::Skin3d>,
    /// the window the surface draws into: last, so it outlives the surface
    window: WindowRef,
}

impl Renderer {
    /// A renderer for the window on the GPU — DX12 or Vulkan, whichever adapter Windows offers — or, with `software`,
    /// on Windows' software adapter (WARP: the CPU draws; slower, but it runs where a GPU or its driver cannot run our
    /// shaders). Anything the GPU refuses while everything is made (pipelines its driver cannot compile, memory) is an
    /// error here, so the caller can try the software adapter instead of the launcher closing.
    /// `S1MP1E_BACKEND` = vulkan / dx12 / warp picks one by hand.
    pub async fn new(window: WindowRef, background: &image::RgbaImage, software: bool) -> Result<Self> {
        let size = window.window.inner_size();
        let scale = window.window.scale_factor() as f32;
        let mut desc = wgpu::InstanceDescriptor::new_without_display_handle();
        let backend = std::env::var("S1MP1E_BACKEND").unwrap_or_default();
        let software = software || backend == "warp";
        // S1MP1E_LIGHTMODE (devtools): software drawing's frame on the GPU, to compare the two
        let force_warp = software;
        let software = software || crate::dev::on("S1MP1E_LIGHTMODE");
        desc.backends = match backend.as_str() {
            "vulkan" if !software => wgpu::Backends::VULKAN,
            "dx12" | "warp" => wgpu::Backends::DX12,
            // WARP is a DX12 adapter
            _ if software => wgpu::Backends::DX12,
            _ => wgpu::Backends::DX12 | wgpu::Backends::VULKAN,
        };
        if !software {
            match crate::dev::var("S1MP1E_GPU_FAIL").as_deref() {
                Some("init") => return Err(anyhow!("測試：顯示卡初始化失敗（S1MP1E_GPU_FAIL=init）")),
                // a driver that takes the process down, or never answers
                Some("crash") => std::process::abort(),
                Some("hang") => std::thread::sleep(std::time::Duration::from_secs(3600)),
                _ => {}
            }
        }
        let instance = wgpu::Instance::new(desc);
        let surface = window.surface(&instance)?;
        let adapter = instance
            .request_adapter(&wgpu::RequestAdapterOptions {
                power_preference: wgpu::PowerPreference::LowPower,
                compatible_surface: Some(&surface),
                force_fallback_adapter: force_warp,
                apply_limit_buckets: false,
            })
            .await
            .context(if software { "無法改用 Windows 的軟體繪圖" } else { "找不到可以用的顯示卡" })?;
        let a = adapter.get_info();
        let info = format!("{} ({:?}, {:?}, driver {} {})", a.name, a.backend, a.device_type, a.driver, a.driver_info);
        let (device, queue) = adapter
            .request_device(&wgpu::DeviceDescriptor {
                label: Some("s1mp1e"),
                memory_hints: match crate::dev::var("S1MP1E_MEMHINT").as_deref() {
                    Some("perf") => wgpu::MemoryHints::Performance,
                    Some("manual") => wgpu::MemoryHints::Manual { suballocated_device_memory_block_size: (1 << 20)..(8 << 20) },
                    _ => wgpu::MemoryHints::MemoryUsage,
                },
                ..Default::default()
            })
            .await
            .with_context(|| format!("顯示卡不接受啟動器的設定（{info}）"))?;
        // wgpu's default reaction to an error outside a scope is to panic, which would close the launcher: keep the
        // first one instead, and the device being lost (a driver reset), for `render` to hand back
        let trouble: Arc<std::sync::Mutex<Option<String>>> = Arc::default();
        let keep = |slot: &Arc<std::sync::Mutex<Option<String>>>, what: String| {
            if let Ok(mut t) = slot.lock() {
                t.get_or_insert(what);
            }
        };
        let slot = trouble.clone();
        device.on_uncaptured_error(Arc::new(move |e: wgpu::Error| keep(&slot, format!("繪圖錯誤：{e}"))));
        let slot = trouble.clone();
        device.set_device_lost_callback(move |reason, msg| keep(&slot, format!("顯示卡驅動程式重設了（{reason:?}）：{msg}")));
        let scopes = [wgpu::ErrorFilter::Validation, wgpu::ErrorFilter::OutOfMemory, wgpu::ErrorFilter::Internal].map(|f| device.push_error_scope(f));

        let caps = surface.get_capabilities(&adapter);
        let format = caps
            .formats
            .iter()
            .copied()
            .find(|f| matches!(f, wgpu::TextureFormat::Bgra8Unorm | wgpu::TextureFormat::Rgba8Unorm))
            .or_else(|| caps.formats.first().copied())
            .with_context(|| format!("這張顯示卡不能畫在這個視窗上（{info}）"))?;
        // software drawing copies the pre-scaled background straight into each frame
        let copy_bg = software && caps.usages.contains(wgpu::TextureUsages::COPY_DST);
        let config = wgpu::SurfaceConfiguration {
            usage: if copy_bg { wgpu::TextureUsages::RENDER_ATTACHMENT | wgpu::TextureUsages::COPY_DST } else { wgpu::TextureUsages::RENDER_ATTACHMENT },
            format,
            width: size.width.max(1),
            height: size.height.max(1),
            present_mode: wgpu::PresentMode::AutoVsync,
            desired_maximum_frame_latency: 2,
            alpha_mode: caps.alpha_modes.first().copied().unwrap_or(wgpu::CompositeAlphaMode::Auto),
            view_formats: vec![],
            color_space: wgpu::SurfaceColorSpace::Auto,
        };
        surface.configure(&device, &config);

        let pipes = Pipes::new(&device, format);
        let frame_ubo = buffer(&device, "frame", std::mem::size_of::<FrameUbo>(), wgpu::BufferUsages::UNIFORM);
        let vibrant_ubo = buffer(&device, "vibrant", std::mem::size_of::<VibrantGpu>(), wgpu::BufferUsages::UNIFORM);
        let glass_sbo = buffer(&device, "glass", std::mem::size_of::<GlassGpu>() * MAX_GLASS, wgpu::BufferUsages::STORAGE);
        let pill_sbo = buffer(&device, "pills", std::mem::size_of::<PillGpu>() * MAX_PILLS, wgpu::BufferUsages::STORAGE);
        let lens_sbo = buffer(&device, "lens", std::mem::size_of::<GlassGpu>(), wgpu::BufferUsages::STORAGE);
        let rects = Instances::new::<RectGpu>(&device, "rects", MAX_RECTS);
        let sprites = Instances::new::<SpriteGpu>(&device, "sprites", MAX_SPRITES);
        let rect_group = device.create_bind_group(&wgpu::BindGroupDescriptor {
            label: Some("rects"),
            layout: &pipes.rect_layout,
            entries: &[
                wgpu::BindGroupEntry { binding: 0, resource: frame_ubo.as_entire_binding() },
                wgpu::BindGroupEntry { binding: 1, resource: rects.buf.as_entire_binding() },
            ],
        });
        let atlas_tex = device.create_texture(&wgpu::TextureDescriptor {
            label: Some("icon atlas"),
            size: wgpu::Extent3d { width: 1024, height: 1024, depth_or_array_layers: 1 },
            mip_level_count: 1,
            sample_count: 1,
            dimension: wgpu::TextureDimension::D2,
            format: wgpu::TextureFormat::R8Unorm,
            usage: wgpu::TextureUsages::TEXTURE_BINDING | wgpu::TextureUsages::COPY_DST,
            view_formats: &[],
        });
        let atlas_view = atlas_tex.create_view(&Default::default());
        let side = crate::ui::images::SIZE;
        let images_tex = device.create_texture(&wgpu::TextureDescriptor {
            label: Some("pictures"),
            size: wgpu::Extent3d { width: side, height: side, depth_or_array_layers: 1 },
            mip_level_count: 1,
            sample_count: 1,
            dimension: wgpu::TextureDimension::D2,
            format: wgpu::TextureFormat::Rgba8Unorm,
            usage: wgpu::TextureUsages::TEXTURE_BINDING | wgpu::TextureUsages::COPY_DST,
            view_formats: &[],
        });
        let images_view = images_tex.create_view(&Default::default());
        let sprite_group = device.create_bind_group(&wgpu::BindGroupDescriptor {
            label: Some("sprites"),
            layout: &pipes.sprite_layout,
            entries: &[
                wgpu::BindGroupEntry { binding: 0, resource: frame_ubo.as_entire_binding() },
                wgpu::BindGroupEntry { binding: 1, resource: wgpu::BindingResource::TextureView(&atlas_view) },
                wgpu::BindGroupEntry { binding: 2, resource: wgpu::BindingResource::Sampler(&pipes.linear) },
                wgpu::BindGroupEntry { binding: 3, resource: sprites.buf.as_entire_binding() },
                wgpu::BindGroupEntry { binding: 4, resource: wgpu::BindingResource::TextureView(&images_view) },
            ],
        });
        let background = upload_image(&device, &queue, background);
        let fonts = Fonts::new();
        // software drawing renders every layer straight into the window: its text in the window's format
        let text_fmt = if software { format } else { FMT };
        let content_text = TextLayer::new(&device, &queue, text_fmt);
        let top_text = TextLayer::new(&device, &queue, text_fmt);
        let text = TextLayer::new(&device, &queue, format);
        let mask_text = TextLayer::new(&device, &queue, text_fmt);
        let sel_text = TextLayer::new(&device, &queue, text_fmt);
        let sbos = [&glass_sbo, &pill_sbo, &lens_sbo];
        let targets = Targets::new(&pipes, &device, &frame_ubo, &vibrant_ubo, sbos, &background, config.width, config.height);
        let pano_ubo = buffer(&device, "panorama", std::mem::size_of::<pano::PanoUbo>(), wgpu::BufferUsages::UNIFORM);
        let light_bg = software.then(|| light_background(&device, &queue, &pipes, &targets, &config, None));
        // rewritten every frame a group is drawn (buffer() adds COPY_DST)
        let ubo = |label| buffer(&device, label, std::mem::size_of::<XformUbo>(), wgpu::BufferUsages::UNIFORM);
        let group_ubos = (0..MAX_GROUPS).map(|_| [ubo("group across"), ubo("group down")]).collect();
        // the scopes come off in the reverse order they went on; the first error means this device cannot draw us
        let [validation, memory, internal] = scopes;
        for scope in [internal, memory, validation] {
            if let Some(e) = scope.pop().await {
                return Err(anyhow!("這張顯示卡跑不了啟動器的繪圖（{info}）：{e}"));
            }
        }
        if let Some(t) = trouble.lock().ok().and_then(|mut t| t.take()) {
            return Err(anyhow!("{t}（{info}）"));
        }
        Ok(Renderer {
            instance,
            surface,
            trouble,
            info,
            software,
            light_bg,
            copy_bg,
            text_remade: false,
            device,
            queue,
            config,
            scale,
            pipes,
            frame_ubo,
            vibrant_ubo,
            glass_sbo,
            pill_sbo,
            lens_sbo,
            rects,
            sprites,
            rect_group,
            atlas_tex,
            images_tex,
            sprite_group,
            atlas_generation: 0,
            background,
            pano_ubo,
            pano_cur: None,
            pano_next: None,
            pano_group: None,
            pano_fade: None,
            pano_yaw: 0.0,
            targets,
            fonts,
            content_text,
            top_text,
            text,
            mask_text,
            sel_text,
            group_ubos,
            group_texts: Vec::new(),
            groups: None,
            groups_idle: 0,
            page: None,
            page_idle: 0,
            luma: luma::LumaReadback::new(),
            skin3d: None,
            window,
        })
    }

    /// The newest backdrop luma read back from the GPU, if one finished since the last call.
    pub fn take_luma(&mut self) -> Option<crate::glass::LumaMap> {
        self.luma.take(&self.device)
    }

    /// Make the blur-group textures for the current size (once), and text layers for `n` groups.
    fn ensure_groups(&mut self, n: usize) {
        let fmt = if self.software { self.config.format } else { FMT };
        while self.group_texts.len() < n {
            self.group_texts.push(TextLayer::new(&self.device, &self.queue, fmt));
        }
        // software drawing leaves the blur out: no textures for it
        if self.groups.is_some() || self.software {
            return;
        }
        let (w, h) = (self.config.width, self.config.height);
        let p = &self.pipes;
        let content = Layer::new(p, &self.device, "group content", w, h, 1);
        let tmp = Layer::new(p, &self.device, "group blur", w, h, 1);
        let across = self.group_ubos.iter().map(|u| full_group(&self.device, &p.full_layout, &u[0], &content.mips[0], &p.linear)).collect();
        let down = self.group_ubos.iter().map(|u| full_group(&self.device, &p.full_layout, &u[1], &tmp.mips[0], &p.linear)).collect();
        self.groups = Some(GroupTargets { content, tmp, across, down });
    }

    /// Window size in physical pixels.
    pub fn size(&self) -> [u32; 2] {
        [self.config.width, self.config.height]
    }

    /// Physical pixels per point.
    pub fn scale(&self) -> f32 {
        self.scale
    }

    pub fn resize(&mut self, width: u32, height: u32, scale: f32) {
        if width == 0 || height == 0 {
            return;
        }
        self.scale = scale;
        self.config.width = width;
        self.config.height = height;
        self.surface.configure(&self.device, &self.config);
        let sbos = [&self.glass_sbo, &self.pill_sbo, &self.lens_sbo];
        self.groups = None;
        self.targets = Targets::new(&self.pipes, &self.device, &self.frame_ubo, &self.vibrant_ubo, sbos, &self.background, width, height);
        if self.software {
            self.redraw_light_background();
        }
    }

    /// Show a panorama as the background (None: back to the picture). `fade`: cross-dissolve from the one shown
    /// (FADE_SECS; software drawing switches at once).
    pub fn set_panorama(&mut self, img: Option<&PanoImage>, fade: bool) {
        match img {
            None => {
                self.pano_cur = None;
                self.pano_next = None;
                self.pano_fade = None;
                self.pano_group = None;
            }
            Some(img) => {
                let tex = pano::CubeTex::upload(&self.device, &self.queue, img);
                if fade && self.pano_cur.is_some() && !self.software {
                    self.pano_next = Some(tex);
                    self.pano_fade = Some(std::time::Instant::now());
                } else {
                    self.pano_cur = Some(tex);
                    self.pano_next = None;
                    self.pano_fade = None;
                }
                self.pano_group = self.make_pano_group();
            }
        }
        if self.software {
            self.redraw_light_background();
        }
    }

    /// The background is changing by itself (a cross-fade): keep drawing frames.
    pub fn background_fading(&self) -> bool {
        self.pano_fade.is_some()
    }

    fn make_pano_group(&self) -> Option<wgpu::BindGroup> {
        let a = &self.pano_cur.as_ref()?.view;
        let b = self.pano_next.as_ref().map_or(a, |t| &t.view);
        Some(self.device.create_bind_group(&wgpu::BindGroupDescriptor {
            label: Some("panorama"),
            layout: &self.pipes.pano_layout,
            entries: &[
                wgpu::BindGroupEntry { binding: 0, resource: self.pano_ubo.as_entire_binding() },
                wgpu::BindGroupEntry { binding: 1, resource: wgpu::BindingResource::TextureView(a) },
                wgpu::BindGroupEntry { binding: 2, resource: wgpu::BindingResource::TextureView(b) },
                wgpu::BindGroupEntry { binding: 3, resource: wgpu::BindingResource::Sampler(&self.pipes.trilinear) },
            ],
        }))
    }

    /// This frame's camera and cross-fade into the panorama's uniforms; a finished fade makes the new one current.
    fn pano_frame(&mut self, yaw: f32, snow: Snow) {
        let mut blend = 0.0;
        if let Some(t0) = self.pano_fade {
            let t = t0.elapsed().as_secs_f32() / FADE_SECS;
            if t >= 1.0 {
                self.pano_cur = self.pano_next.take();
                self.pano_fade = None;
                self.pano_group = self.make_pano_group();
            } else {
                blend = pano::fade_curve(t);
            }
        }
        if self.pano_group.is_some() {
            let aspect = self.config.width as f32 / self.config.height.max(1) as f32;
            let ubo = pano::PanoUbo::new(yaw, aspect, blend, snow, self.config.height as f32, self.scale);
            self.queue.write_buffer(&self.pano_ubo, 0, bytemuck::bytes_of(&ubo));
        }
    }

    /// Software drawing's window-sized background, again (size or panorama changed): the panorama at the camera's
    /// last turn, or the picture.
    fn redraw_light_background(&mut self) {
        if self.pano_group.is_some() {
            let aspect = self.config.width as f32 / self.config.height.max(1) as f32;
            let ubo = pano::PanoUbo::new(self.pano_yaw, aspect, 0.0, Snow::default(), self.config.height as f32, self.scale);
            self.queue.write_buffer(&self.pano_ubo, 0, bytemuck::bytes_of(&ubo));
        }
        let pano = self.pano_group.as_ref();
        self.light_bg = Some(light_background(&self.device, &self.queue, &self.pipes, &self.targets, &self.config, pano));
    }

    /// Which adapter draws the window (for the log).
    pub fn info(&self) -> &str {
        &self.info
    }

    /// Whether this is Windows' software renderer (the GPU path failed).
    pub fn software(&self) -> bool {
        self.software
    }

    /// Draw a frame. Ok(false) when the window could not take one just now — the GPU still busy with the last one
    /// (timeout), the window minimised or covered, the surface out of date or lost and made again: as wgpu asks, that
    /// frame is skipped and the next is tried later. An error only when this device cannot draw any more (a GPU
    /// error, a driver reset): the caller makes a new renderer.
    pub fn render(&mut self, scene: &Scene, atlas: &IconAtlas) -> Result<bool> {
        if !self.software && scene.time > 1.0 {
            match crate::dev::var("S1MP1E_GPU_FAIL").as_deref() {
                Some("frame") => {
                    if let Ok(mut t) = self.trouble.lock() {
                        t.get_or_insert("測試：顯示卡驅動程式重設了（S1MP1E_GPU_FAIL=frame）".into());
                    }
                }
                Some("timeout") => return Ok(false),
                _ => {}
            }
        }
        self.check()?;
        let (frame, suboptimal) = match self.surface.get_current_texture() {
            wgpu::CurrentSurfaceTexture::Success(f) => (f, false),
            wgpu::CurrentSurfaceTexture::Suboptimal(f) => (f, true),
            wgpu::CurrentSurfaceTexture::Timeout | wgpu::CurrentSurfaceTexture::Occluded => return Ok(false),
            wgpu::CurrentSurfaceTexture::Outdated | wgpu::CurrentSurfaceTexture::Validation => {
                self.surface.configure(&self.device, &self.config);
                return Ok(false);
            }
            wgpu::CurrentSurfaceTexture::Lost => {
                self.surface = self.window.surface(&self.instance).context("無法重新建立視窗的繪圖表面")?;
                self.surface.configure(&self.device, &self.config);
                return Ok(false);
            }
        };
        let view = frame.texture.create_view(&wgpu::TextureViewDescriptor::default());
        self.draw(scene, atlas, &view, &frame.texture)?;
        self.queue.present(frame);
        if suboptimal {
            self.surface.configure(&self.device, &self.config);
        }
        self.check()?;
        Ok(true)
    }

    /// A GPU error or a lost device since the last look: this renderer is done.
    fn check(&self) -> Result<()> {
        match self.trouble.lock().ok().and_then(|t| t.clone()) {
            Some(t) => Err(anyhow!("{t}（{}）", self.info)),
            None => Ok(()),
        }
    }

    /// Render one frame into an offscreen texture and save it as PNG (the launcher's own screenshot; no screen capture).
    /// `crop`: x, y, width, height in pixels (clamped to the frame).
    pub fn screenshot(&mut self, scene: &Scene, atlas: &IconAtlas, path: &std::path::Path, crop: Option<[u32; 4]>) -> Result<()> {
        let (w, h) = (self.config.width, self.config.height);
        let target = self.device.create_texture(&wgpu::TextureDescriptor {
            label: Some("screenshot"),
            size: wgpu::Extent3d { width: w, height: h, depth_or_array_layers: 1 },
            mip_level_count: 1,
            sample_count: 1,
            dimension: wgpu::TextureDimension::D2,
            format: self.config.format,
            usage: wgpu::TextureUsages::RENDER_ATTACHMENT | wgpu::TextureUsages::COPY_SRC | wgpu::TextureUsages::COPY_DST,
            view_formats: &[],
        });
        let view = target.create_view(&wgpu::TextureViewDescriptor::default());
        self.draw(scene, atlas, &view, &target)?;
        let row = (w * 4).div_ceil(256) * 256;
        let buf = self.device.create_buffer(&wgpu::BufferDescriptor {
            label: Some("screenshot readback"),
            size: (row * h) as u64,
            usage: wgpu::BufferUsages::COPY_DST | wgpu::BufferUsages::MAP_READ,
            mapped_at_creation: false,
        });
        let mut enc = self.device.create_command_encoder(&Default::default());
        enc.copy_texture_to_buffer(
            target.as_image_copy(),
            wgpu::TexelCopyBufferInfo { buffer: &buf, layout: wgpu::TexelCopyBufferLayout { offset: 0, bytes_per_row: Some(row), rows_per_image: Some(h) } },
            wgpu::Extent3d { width: w, height: h, depth_or_array_layers: 1 },
        );
        self.queue.submit([enc.finish()]);
        let slice = buf.slice(..);
        slice.map_async(wgpu::MapMode::Read, |_| {});
        self.device.poll(wgpu::PollType::wait_indefinitely()).context("poll")?;
        let data = slice.get_mapped_range().map_err(|e| anyhow!("map screenshot: {e:?}"))?;
        let bgra = matches!(self.config.format, wgpu::TextureFormat::Bgra8Unorm | wgpu::TextureFormat::Bgra8UnormSrgb);
        let mut img = image::RgbaImage::new(w, h);
        for y in 0..h {
            let src = &data[(y * row) as usize..(y * row + w * 4) as usize];
            for x in 0..w as usize {
                let p = &src[x * 4..x * 4 + 4];
                let px = if bgra { [p[2], p[1], p[0], 255] } else { [p[0], p[1], p[2], 255] };
                img.put_pixel(x as u32, y, image::Rgba(px));
            }
        }
        drop(data);
        buf.unmap();
        if let Some([x, y, cw, ch]) = crop {
            let x = x.min(w.saturating_sub(1));
            let y = y.min(h.saturating_sub(1));
            img = image::imageops::crop_imm(&img, x, y, cw.min(w - x), ch.min(h - y)).to_image();
        }
        img.save(path).with_context(|| format!("save {}", path.display()))?;
        Ok(())
    }

    /// Upload the picture slots that changed.
    /// A scene that is not drawn (a recording's skipped frame) still hands its pictures to the GPU: they are made once.
    pub fn sync_pictures(&mut self, scene: &Scene) {
        self.sync_images(&scene.image_uploads);
    }

    fn sync_images(&mut self, uploads: &[crate::ui::images::Upload]) {
        for (x, y, side, rgba) in uploads {
            self.queue.write_texture(
                wgpu::TexelCopyTextureInfo {
                    texture: &self.images_tex,
                    mip_level: 0,
                    origin: wgpu::Origin3d { x: *x, y: *y, z: 0 },
                    aspect: wgpu::TextureAspect::All,
                },
                rgba,
                wgpu::TexelCopyBufferLayout { offset: 0, bytes_per_row: Some(side * 4), rows_per_image: Some(*side) },
                wgpu::Extent3d { width: *side, height: *side, depth_or_array_layers: 1 },
            );
        }
    }

    fn sync_atlas(&mut self, atlas: &IconAtlas) {
        if atlas.generation == self.atlas_generation {
            return;
        }
        self.queue.write_texture(
            self.atlas_tex.as_image_copy(),
            &atlas.data,
            wgpu::TexelCopyBufferLayout { offset: 0, bytes_per_row: Some(atlas.width), rows_per_image: Some(atlas.height) },
            wgpu::Extent3d { width: atlas.width, height: atlas.height, depth_or_array_layers: 1 },
        );
        self.atlas_generation = atlas.generation;
    }

    /// Software drawing (Windows' WARP, where a pass over the whole window costs about 0.1 s): the background copied
    /// in from its window-sized copy, then a single pass of small shapes — the page, its pinned top, glass as flat
    /// fills, the tab bar's content in plain colours, the overlay, blur groups without blur (render/light.rs).
    fn draw_light(&mut self, scene: &Scene, atlas: &IconAtlas, target: &wgpu::TextureView, target_tex: &wgpu::Texture) -> Result<()> {
        let (w, h) = (self.config.width, self.config.height);
        self.sync_atlas(atlas);
        self.sync_images(&scene.image_uploads);
        self.queue.write_buffer(&self.frame_ubo, 0, bytemuck::bytes_of(&FrameUbo { screen: [w as f32, h as f32, self.scale, scene.time] }));
        let light = scene.light;
        let mut frost = Vec::new();
        light::frost(&scene.frost, [w as f32, h as f32], self.scale, light, &mut frost);
        let mut glass = Vec::new();
        for g in &scene.glass {
            light::glass(g, light::backdrop(light), light, true, &mut glass);
        }
        glass.extend(scene.pills.iter().filter_map(|p| light::pill(p, light)));
        if let Some(lens) = &scene.lens {
            light::glass(lens, light::backdrop(light), light, false, &mut glass);
        }
        let (bar_sprites, bar_texts) = light::vibrant(scene, light);
        let ng = scene.groups.len().min(MAX_GROUPS);
        let groups: Vec<_> = scene.groups[..ng].iter().map(|g| light::group(&g.rects, &g.sprites, &g.texts, g.opacity)).collect();
        // rects: content, scroll edges, top, glass, overlay, groups; sprites: content, top, tab bar, overlay, groups
        let mut rect_parts: Vec<&Vec<RectGpu>> = vec![&scene.content_rects, &frost, &scene.top_rects, &glass, &scene.overlay_rects];
        rect_parts.extend(groups.iter().map(|g| &g.0));
        let rr = pack(&self.queue, &self.rects, &rect_parts);
        let mut sprite_parts: Vec<&Vec<SpriteGpu>> = vec![&scene.content_sprites, &scene.top_sprites, &bar_sprites, &scene.overlay_sprites];
        sprite_parts.extend(groups.iter().map(|g| &g.1));
        let sr = pack(&self.queue, &self.sprites, &sprite_parts);
        if ng > 0 {
            self.ensure_groups(ng);
        }
        // on Windows' software adapter, text layers made while the renderer was set up draw nothing (WARP; found by
        // trial: made again at the first frame, they draw): make them again the first time
        if !self.text_remade {
            self.text_remade = true;
            let f = self.config.format;
            self.content_text = TextLayer::new(&self.device, &self.queue, f);
            self.top_text = TextLayer::new(&self.device, &self.queue, f);
            self.mask_text = TextLayer::new(&self.device, &self.queue, f);
            self.text = TextLayer::new(&self.device, &self.queue, f);
        }
        let size = [w, h];
        let f = &mut self.fonts;
        self.content_text.prepare(f, &self.device, &self.queue, size, self.scale, &scene.content_texts)?;
        self.top_text.prepare(f, &self.device, &self.queue, size, self.scale, &scene.top_texts)?;
        self.mask_text.prepare(f, &self.device, &self.queue, size, self.scale, &bar_texts)?;
        self.text.prepare(f, &self.device, &self.queue, size, self.scale, &scene.texts)?;
        for (i, g) in groups.iter().enumerate() {
            self.group_texts[i].prepare(f, &self.device, &self.queue, size, self.scale, &g.2)?;
        }

        let mut enc = self.device.create_command_encoder(&wgpu::CommandEncoderDescriptor { label: Some("frame (software)") });
        let skin = self.skin_pass(&mut enc, scene, self.config.format);
        let p = &self.pipes;
        let copied = match (&self.light_bg, self.copy_bg) {
            (Some(bg), true) => {
                enc.copy_texture_to_texture(bg.as_image_copy(), target_tex.as_image_copy(), wgpu::Extent3d { width: w, height: h, depth_or_array_layers: 1 });
                true
            }
            _ => false,
        };
        {
            let mut pass = if copied { begin_load(&mut enc, target, "software") } else { begin(&mut enc, target, "software", None) };
            if !copied {
                match &self.pano_group {
                    Some(g) => {
                        pass.set_pipeline(&p.pano_pipe_surface);
                        pass.set_bind_group(0, g, &[]);
                    }
                    None => {
                        pass.set_pipeline(&p.cover_pipe_surface);
                        pass.set_bind_group(0, &self.targets.cover_group, &[]);
                    }
                }
                pass.draw(0..3, 0..1);
            }
            let (rect, sprite) = (&p.rect_pipe_surface, &p.sprite_pipe_surface);
            draw_range(&mut pass, rect, &self.rect_group, &rr[0]);
            draw_range(&mut pass, sprite, &self.sprite_group, &sr[0]);
            if let (true, Some(sk)) = (skin, &self.skin3d) {
                sk.composite(&mut pass, self.config.format);
            }
            self.content_text.render(&mut pass)?;
            draw_range(&mut pass, rect, &self.rect_group, &rr[1]);
            draw_range(&mut pass, rect, &self.rect_group, &rr[2]);
            draw_range(&mut pass, sprite, &self.sprite_group, &sr[1]);
            self.top_text.render(&mut pass)?;
            draw_range(&mut pass, rect, &self.rect_group, &rr[3]);
            draw_range(&mut pass, sprite, &self.sprite_group, &sr[2]);
            self.mask_text.render(&mut pass)?;
            draw_range(&mut pass, rect, &self.rect_group, &rr[4]);
            draw_range(&mut pass, sprite, &self.sprite_group, &sr[3]);
            self.text.render(&mut pass)?;
            for i in 0..ng {
                draw_range(&mut pass, rect, &self.rect_group, &rr[5 + i]);
                draw_range(&mut pass, sprite, &self.sprite_group, &sr[4 + i]);
                self.group_texts[i].render(&mut pass)?;
            }
        }
        self.queue.submit([enc.finish()]);
        self.content_text.trim();
        self.top_text.trim();
        self.mask_text.trim();
        self.text.trim();
        for t in &mut self.group_texts[..ng] {
            t.trim();
        }
        Ok(())
    }

    fn draw(&mut self, scene: &Scene, atlas: &IconAtlas, target: &wgpu::TextureView, target_tex: &wgpu::Texture) -> Result<()> {
        if self.software {
            return match scene.modal {
                Some(_) => self.draw_light(&scene.flattened(), atlas, target, target_tex),
                None => self.draw_light(scene, atlas, target, target_tex),
            };
        }
        // a modal layer: the page first, finished, into its own texture; then the modal layer over it, its glass
        // refracting the page as drawn (iOS: the alert / menu / sheet over the dimmed app)
        let Some(modal) = scene.modal.as_deref() else {
            self.page_idle = self.page_idle.saturating_add(1);
            if self.page_idle > 90 {
                self.page = None;
            }
            return self.draw_full(scene, atlas, target, None);
        };
        self.page_idle = 0;
        self.ensure_page();
        let page = self.page.take().context("page target")?;
        let done = self.draw_full(scene, atlas, &page.view, None).and_then(|()| self.draw_full(modal, atlas, target, Some(&page.group)));
        self.page = Some(page);
        done
    }

    /// The account page's 3D skin for this scene, drawn into its own texture when it changed (made the first time it
    /// is shown); whether its picture goes onto the page (in `format`).
    fn skin_pass(&mut self, enc: &mut wgpu::CommandEncoder, scene: &Scene, format: wgpu::TextureFormat) -> bool {
        if scene.skin.is_none() && self.skin3d.is_none() {
            return false;
        }
        let device = &self.device;
        let sk = self.skin3d.get_or_insert_with(|| skin3d::Skin3d::new(device));
        sk.prepare(&self.device, &self.queue, enc, scene.skin.as_ref(), self.scale, [self.config.width, self.config.height], format)
    }

    /// The page texture at the window's size.
    fn ensure_page(&mut self) {
        let size = (self.config.width, self.config.height);
        if self.page.as_ref().is_some_and(|pg| pg.size == size) {
            return;
        }
        let texture = self.device.create_texture(&wgpu::TextureDescriptor {
            label: Some("page under a modal layer"),
            size: wgpu::Extent3d { width: size.0, height: size.1, depth_or_array_layers: 1 },
            mip_level_count: 1,
            sample_count: 1,
            dimension: wgpu::TextureDimension::D2,
            format: self.config.format,
            usage: wgpu::TextureUsages::RENDER_ATTACHMENT | wgpu::TextureUsages::TEXTURE_BINDING,
            view_formats: &[],
        });
        let view = texture.create_view(&wgpu::TextureViewDescriptor::default());
        let ubo = uniform(&self.device, &XformUbo { xform: [1.0, 1.0, 0.0, 0.0] });
        let group = full_group(&self.device, &self.pipes.full_layout, &ubo, &view, &self.pipes.linear);
        self.page = Some(PageTarget { size, _texture: texture, view, _ubo: ubo, group });
    }

    /// The full drawing path. `backdrop`: draw over this (a finished page) instead of the background image.
    fn draw_full(&mut self, scene: &Scene, atlas: &IconAtlas, target: &wgpu::TextureView, backdrop: Option<&wgpu::BindGroup>) -> Result<()> {
        let (w, h) = (self.config.width as f32, self.config.height as f32);
        self.sync_atlas(atlas);
        self.sync_images(&scene.image_uploads);
        if backdrop.is_none() {
            self.pano_frame(scene.bg_yaw, scene.bg_snow);
        }
        self.queue.write_buffer(&self.frame_ubo, 0, bytemuck::bytes_of(&FrameUbo { screen: [w, h, self.scale, scene.time] }));
        self.queue.write_buffer(&self.vibrant_ubo, 0, bytemuck::bytes_of(&scene.vibrant));
        let n = scene.glass.len().min(MAX_GLASS);
        if n > 0 {
            // glass groups (iOS glass containers) merge in glass.wgsl: give each member its group's record
            let mut glass = scene.glass[..n].to_vec();
            crate::glass::resolve_groups(&mut glass);
            self.queue.write_buffer(&self.glass_sbo, 0, bytemuck::cast_slice(&glass));
        }
        let np = scene.pills.len().min(MAX_PILLS);
        if np > 0 {
            self.queue.write_buffer(&self.pill_sbo, 0, bytemuck::cast_slice(&scene.pills[..np]));
        }
        if let Some(lens) = &scene.lens {
            self.queue.write_buffer(&self.lens_sbo, 0, bytemuck::bytes_of(lens));
        }
        // rects: content then overlay; sprites: content, normal mask, selected mask, overlay
        let ng = scene.groups.len().min(MAX_GROUPS);
        let groups = &scene.groups[..ng];
        let mut rect_parts: Vec<&Vec<RectGpu>> = vec![&scene.content_rects, &scene.overlay_rects];
        rect_parts.extend(groups.iter().map(|g| &g.rects));
        // the page's top layer goes last: index 2 + groups
        rect_parts.push(&scene.top_rects);
        let rect_ranges = pack(&self.queue, &self.rects, &rect_parts);
        let mut sprite_parts: Vec<&Vec<SpriteGpu>> = vec![&scene.content_sprites, &scene.vibrant_sprites, &scene.selected_sprites, &scene.overlay_sprites];
        sprite_parts.extend(groups.iter().map(|g| &g.sprites));
        sprite_parts.push(&scene.top_sprites);
        let sprite_ranges = pack(&self.queue, &self.sprites, &sprite_parts);
        if ng > 0 {
            self.groups_idle = 0;
            self.ensure_groups(ng);
        } else if self.groups.is_some() {
            self.groups_idle += 1;
            if self.groups_idle > 90 {
                self.groups = None;
            }
        }
        // a group's scissor (px) and sigma (px); None when it draws nothing
        let (tw, th) = (self.config.width, self.config.height);
        let group_rects: Vec<Option<([u32; 4], f32)>> = groups
            .iter()
            .map(|g| {
                if g.opacity <= 0.002 || (g.rects.is_empty() && g.sprites.is_empty() && g.texts.is_empty()) {
                    return None;
                }
                let reach = g.blur * 3.0 + 2.0;
                let s = self.scale;
                let x0 = ((g.bounds[0] - reach) * s).floor().clamp(0.0, tw as f32) as u32;
                let y0 = ((g.bounds[1] - reach) * s).floor().clamp(0.0, th as f32) as u32;
                let x1 = ((g.bounds[0] + g.bounds[2] + reach) * s).ceil().clamp(0.0, tw as f32) as u32;
                let y1 = ((g.bounds[1] + g.bounds[3] + reach) * s).ceil().clamp(0.0, th as f32) as u32;
                (x1 > x0 && y1 > y0).then_some(([x0, y0, x1 - x0, y1 - y0], g.blur * s))
            })
            .collect();
        for (i, (g, r)) in groups.iter().zip(&group_rects).enumerate() {
            if let Some((_, sigma)) = r {
                let [a, d] = &self.group_ubos[i];
                self.queue.write_buffer(a, 0, bytemuck::bytes_of(&XformUbo { xform: [1.0 / tw as f32, 0.0, *sigma, 1.0] }));
                self.queue.write_buffer(d, 0, bytemuck::bytes_of(&XformUbo { xform: [0.0, 1.0 / th as f32, *sigma, g.opacity.min(1.0)] }));
            }
        }
        let size = [self.config.width, self.config.height];
        let f = &mut self.fonts;
        self.content_text.prepare(f, &self.device, &self.queue, size, self.scale, &scene.content_texts)?;
        self.top_text.prepare(f, &self.device, &self.queue, size, self.scale, &scene.top_texts)?;
        self.text.prepare(f, &self.device, &self.queue, size, self.scale, &scene.texts)?;
        self.mask_text.prepare(f, &self.device, &self.queue, size, self.scale, &scene.vibrant_texts)?;
        self.sel_text.prepare(f, &self.device, &self.queue, size, self.scale, &scene.selected_texts)?;
        for (i, g) in groups.iter().enumerate() {
            self.group_texts[i].prepare(f, &self.device, &self.queue, size, self.scale, &g.texts)?;
        }

        let mut enc = self.device.create_command_encoder(&wgpu::CommandEncoderDescriptor { label: Some("frame") });
        // 0) the account page's 3D skin into its own texture (when it changed)
        let skin = self.skin_pass(&mut enc, scene, FMT);
        let t = &self.targets;
        let p = &self.pipes;
        // 1) background + page content → back, blurred mips
        {
            let mut pass = begin(&mut enc, &t.back.mips[0], "content", None);
            match (backdrop, &self.pano_group) {
                (Some(g), _) => {
                    pass.set_pipeline(&p.cover_pipe);
                    pass.set_bind_group(0, g, &[]);
                }
                (None, Some(g)) => {
                    pass.set_pipeline(&p.pano_pipe);
                    pass.set_bind_group(0, g, &[]);
                }
                (None, None) => {
                    pass.set_pipeline(&p.cover_pipe);
                    pass.set_bind_group(0, &t.cover_group, &[]);
                }
            }
            pass.draw(0..3, 0..1);
            draw_range(&mut pass, &p.rect_pipe, &self.rect_group, &rect_ranges[0]);
            draw_range(&mut pass, &p.sprite_pipe, &self.sprite_group, &sprite_ranges[0]);
            if let (true, Some(sk)) = (skin, &self.skin3d) {
                sk.composite(&mut pass, FMT);
            }
            self.content_text.render(&mut pass)?;
        }
        t.back.build_mips(&mut enc, p);
        // 1b) the scroll edges (the content under them, blurred), then the page's top layer (pinned headers, the inline
        // title) sharp over them
        let frost: Vec<&[f32; 4]> = scene.frost.iter().take(t.frost_groups.len().min(2)).collect();
        if !frost.is_empty() || !rect_ranges[2 + ng].is_empty() || !sprite_ranges[4 + ng].is_empty() || !scene.top_texts.is_empty() {
            let (tw, th) = (self.config.width, self.config.height);
            let s = self.scale;
            for (k, f) in frost.iter().enumerate() {
                let xf = XformUbo { xform: [f[0] * s / th as f32, f[1] * s / th as f32, f[2], f[3]] };
                self.queue.write_buffer(&t.frost_ubos[k], 0, bytemuck::bytes_of(&xf));
            }
            let mut pass = begin_load(&mut enc, &t.back.mips[0], "top");
            for (k, f) in frost.iter().enumerate() {
                // only the rows the band covers
                let (a, b) = if f[1] >= f[0] { (0.0, f[1] * s) } else { (f[1] * s, th as f32) };
                let y0 = a.floor().clamp(0.0, th as f32) as u32;
                let y1 = b.ceil().clamp(0.0, th as f32) as u32;
                if y1 <= y0 {
                    continue;
                }
                pass.set_scissor_rect(0, y0, tw, y1 - y0);
                pass.set_pipeline(&p.frost_pipe);
                pass.set_bind_group(0, &t.frost_groups[k], &[]);
                pass.draw(0..3, 0..1);
            }
            pass.set_scissor_rect(0, 0, tw, th);
            draw_range(&mut pass, &p.rect_pipe, &self.rect_group, &rect_ranges[2 + ng]);
            draw_range(&mut pass, &p.sprite_pipe, &self.sprite_group, &sprite_ranges[4 + ng]);
            self.top_text.render(&mut pass)?;
        }
        // the glass over a scroll edge sees the edge as it now is (blurred), as iOS's bars sit over their pocket
        if !frost.is_empty() {
            t.back.build_mips(&mut enc, p);
        }
        // the page as the glass sees it, at a coarse level, for the CPU's luma-following glass (iOS samples its backdrop's
        // luma the same way: the look and face of each glass, and the content on it, follow it)
        if backdrop.is_none() {
            self.luma.encode(&self.device, &mut enc, &t.back._texture);
        }
        // 2) layer1 = back + glass, then its mips
        {
            let mut pass = begin(&mut enc, &t.layer1.mips[0], "layer1", None);
            pass.set_pipeline(&p.blit_pipe);
            pass.set_bind_group(0, &t.blit_back, &[]);
            pass.draw(0..3, 0..1);
            if n > 0 {
                pass.set_pipeline(&p.glass_pipe);
                pass.set_bind_group(0, &t.glass_group, &[]);
                pass.draw(0..4, 0..n as u32);
            }
        }
        t.layer1.build_mips(&mut enc, p);
        // 3) layer2 = layer1 + what samples it (selection capsule, lens)
        {
            let mut pass = begin(&mut enc, &t.layer2.mips[0], "layer2", None);
            pass.set_pipeline(&p.blit_pipe);
            pass.set_bind_group(0, &t.blit_layer1, &[]);
            pass.draw(0..3, 0..1);
            if np > 0 {
                pass.set_pipeline(&p.pill_pipe);
                pass.set_bind_group(0, &t.pill_group, &[]);
                pass.draw(0..4, 0..np as u32);
            }
            if scene.lens.is_some() {
                pass.set_pipeline(&p.glass_pipe);
                pass.set_bind_group(0, &t.lens_group, &[]);
                pass.draw(0..4, 0..1);
            }
        }
        // 4) tab content masks: the unselected copy and the selected copy
        {
            let mut pass = begin(&mut enc, &t.mask.mips[0], "mask", Some(wgpu::Color::TRANSPARENT));
            draw_range(&mut pass, &p.sprite_pipe, &self.sprite_group, &sprite_ranges[1]);
            self.mask_text.render(&mut pass)?;
        }
        {
            let mut pass = begin(&mut enc, &t.mask_sel.mips[0], "mask selected", Some(wgpu::Color::TRANSPARENT));
            draw_range(&mut pass, &p.sprite_pipe, &self.sprite_group, &sprite_ranges[2]);
            self.sel_text.render(&mut pass)?;
        }
        // 5) target: vibrant composite, then the overlay
        {
            let mut pass = begin(&mut enc, target, "compose", None);
            pass.set_pipeline(&p.vibrant_pipe);
            pass.set_bind_group(0, &t.vibrant_group, &[]);
            pass.draw(0..3, 0..1);
            draw_range(&mut pass, &p.rect_pipe_surface, &self.rect_group, &rect_ranges[1]);
            draw_range(&mut pass, &p.sprite_pipe_surface, &self.sprite_group, &sprite_ranges[3]);
            self.text.render(&mut pass)?;
        }
        // 6) blur groups: content → across → down onto the target
        if let Some(gt) = &self.groups {
            for (i, r) in group_rects.iter().enumerate() {
                let Some(([x, y, sw, sh], _)) = *r else { continue };
                {
                    let mut pass = begin(&mut enc, &gt.content.mips[0], "group", Some(wgpu::Color::TRANSPARENT));
                    pass.set_scissor_rect(x, y, sw, sh);
                    draw_range(&mut pass, &p.rect_pipe, &self.rect_group, &rect_ranges[2 + i]);
                    draw_range(&mut pass, &p.sprite_pipe, &self.sprite_group, &sprite_ranges[4 + i]);
                    self.group_texts[i].render(&mut pass)?;
                }
                {
                    let mut pass = begin(&mut enc, &gt.tmp.mips[0], "group across", Some(wgpu::Color::TRANSPARENT));
                    pass.set_scissor_rect(x, y, sw, sh);
                    pass.set_pipeline(&p.blur_pipe);
                    pass.set_bind_group(0, &gt.across[i], &[]);
                    pass.draw(0..3, 0..1);
                }
                {
                    let mut pass = begin_load(&mut enc, target, "group down");
                    pass.set_scissor_rect(x, y, sw, sh);
                    pass.set_pipeline(&p.blur_out_pipe);
                    pass.set_bind_group(0, &gt.down[i], &[]);
                    pass.draw(0..3, 0..1);
                }
            }
        }
        self.queue.submit([enc.finish()]);
        if backdrop.is_none() {
            self.luma.after_submit();
        }
        self.content_text.trim();
        self.top_text.trim();
        self.text.trim();
        self.mask_text.trim();
        self.sel_text.trim();
        for t in &mut self.group_texts[..ng] {
            t.trim();
        }
        Ok(())
    }
}

/// Upload consecutive slices into one instance buffer; returns each slice's instance range.
fn pack<T: bytemuck::Pod>(queue: &wgpu::Queue, inst: &Instances, parts: &[&Vec<T>]) -> Vec<std::ops::Range<u32>> {
    let mut ranges = Vec::with_capacity(parts.len());
    let mut at = 0usize;
    for part in parts {
        let n = part.len().min(inst.cap - at);
        if n > 0 {
            queue.write_buffer(&inst.buf, (at * inst.stride) as u64, bytemuck::cast_slice(&part[..n]));
        }
        ranges.push(at as u32..(at + n) as u32);
        at += n;
    }
    ranges
}

fn draw_range(pass: &mut wgpu::RenderPass<'_>, pipe: &wgpu::RenderPipeline, group: &wgpu::BindGroup, range: &std::ops::Range<u32>) {
    if range.is_empty() {
        return;
    }
    pass.set_pipeline(pipe);
    pass.set_bind_group(0, group, &[]);
    pass.draw(0..4, range.clone());
}

impl Pipes {
    fn new(device: &wgpu::Device, surface_format: wgpu::TextureFormat) -> Pipes {
        let full_layout = device.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor {
            label: Some("full-screen"),
            entries: &[uniform_entry(0, wgpu::ShaderStages::FRAGMENT), texture_entry(1), sampler_entry(2)],
        });
        let storage = |binding| wgpu::BindGroupLayoutEntry {
            binding,
            visibility: wgpu::ShaderStages::VERTEX_FRAGMENT,
            ty: wgpu::BindingType::Buffer { ty: wgpu::BufferBindingType::Storage { read_only: true }, has_dynamic_offset: false, min_binding_size: None },
            count: None,
        };
        let glass_layout = device.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor {
            label: Some("glass"),
            entries: &[uniform_entry(0, wgpu::ShaderStages::VERTEX_FRAGMENT), texture_entry(1), sampler_entry(2), storage(3)],
        });
        let sprite_layout = device.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor {
            label: Some("sprites"),
            entries: &[uniform_entry(0, wgpu::ShaderStages::VERTEX_FRAGMENT), texture_entry(1), sampler_entry(2), storage(3), texture_entry(4)],
        });
        let vibrant_layout = device.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor {
            label: Some("vibrant"),
            entries: &[uniform_entry(0, wgpu::ShaderStages::FRAGMENT), texture_entry(1), sampler_entry(2), texture_entry(3), texture_entry(4)],
        });
        let rect_layout = device.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor {
            label: Some("rects"),
            entries: &[uniform_entry(0, wgpu::ShaderStages::VERTEX_FRAGMENT), storage(1)],
        });
        let cube = |binding| wgpu::BindGroupLayoutEntry {
            binding,
            visibility: wgpu::ShaderStages::FRAGMENT,
            ty: wgpu::BindingType::Texture {
                sample_type: wgpu::TextureSampleType::Float { filterable: true },
                view_dimension: wgpu::TextureViewDimension::Cube,
                multisampled: false,
            },
            count: None,
        };
        let pano_layout = device.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor {
            label: Some("panorama"),
            entries: &[uniform_entry(0, wgpu::ShaderStages::FRAGMENT), cube(1), cube(2), sampler_entry(3)],
        });
        let module = |label: &'static str, src: &'static str| {
            device.create_shader_module(wgpu::ShaderModuleDescriptor { label: Some(label), source: wgpu::ShaderSource::Wgsl(src.into()) })
        };
        let shaders = module("shaders.wgsl", include_str!("shaders.wgsl"));
        let glass_src = module("glass.wgsl", include_str!("../glass/glass.wgsl"));
        let overlay_src = module("overlay.wgsl", include_str!("overlay.wgsl"));
        let vibrant_src = module("vibrant.wgsl", include_str!("vibrant.wgsl"));
        let rect_src = module("rect.wgsl", include_str!("rect.wgsl"));
        let pano_src = module("pano.wgsl", include_str!("pano.wgsl"));
        let sprite_src = module("sprite.wgsl", include_str!("sprite.wgsl"));
        let layout = |l: &wgpu::BindGroupLayout| {
            device.create_pipeline_layout(&wgpu::PipelineLayoutDescriptor { label: None, bind_group_layouts: &[Some(l)], ..Default::default() })
        };
        let full_pl = layout(&full_layout);
        let glass_pl = layout(&glass_layout);
        let sprite_pl = layout(&sprite_layout);
        let vibrant_pl = layout(&vibrant_layout);
        let rect_pl = layout(&rect_layout);
        let pano_pl = layout(&pano_layout);
        let premul = Some(wgpu::BlendState::PREMULTIPLIED_ALPHA_BLENDING);
        let strip = wgpu::PrimitiveTopology::TriangleStrip;
        let list = wgpu::PrimitiveTopology::TriangleList;
        Pipes {
            pano_pipe: pipeline(device, &pano_pl, &pano_src, "vs_pano", "fs_pano", FMT, None, list),
            pano_pipe_surface: pipeline(device, &pano_pl, &pano_src, "vs_pano", "fs_pano", surface_format, None, list),
            cover_pipe: pipeline(device, &full_pl, &shaders, "vs_full", "fs_cover", FMT, None, list),
            cover_pipe_surface: pipeline(device, &full_pl, &shaders, "vs_full", "fs_cover", surface_format, None, list),
            down_pipe: pipeline(device, &full_pl, &shaders, "vs_full", "fs_down", FMT, None, list),
            blit_pipe: pipeline(device, &full_pl, &shaders, "vs_full", "fs_blit", FMT, None, list),
            glass_pipe: pipeline(device, &glass_pl, &glass_src, "vs_main", "fs_main", FMT, premul, strip),
            pill_pipe: pipeline(device, &glass_pl, &overlay_src, "vs_pill", "fs_pill", FMT, premul, strip),
            vibrant_pipe: pipeline(device, &vibrant_pl, &vibrant_src, "vs_full", "fs_vibrant", surface_format, None, list),
            rect_pipe: pipeline(device, &rect_pl, &rect_src, "vs_rect", "fs_rect", FMT, premul, strip),
            rect_pipe_surface: pipeline(device, &rect_pl, &rect_src, "vs_rect", "fs_rect", surface_format, premul, strip),
            sprite_pipe: pipeline(device, &sprite_pl, &sprite_src, "vs_sprite", "fs_sprite", FMT, premul, strip),
            sprite_pipe_surface: pipeline(device, &sprite_pl, &sprite_src, "vs_sprite", "fs_sprite", surface_format, premul, strip),
            blur_pipe: pipeline(device, &full_pl, &shaders, "vs_full", "fs_blur", FMT, None, list),
            blur_out_pipe: pipeline(device, &full_pl, &shaders, "vs_full", "fs_blur", surface_format, premul, list),
            frost_pipe: pipeline(device, &full_pl, &shaders, "vs_full", "fs_frost", FMT, premul, list),
            linear: device.create_sampler(&wgpu::SamplerDescriptor {
                label: Some("linear"),
                mag_filter: wgpu::FilterMode::Linear,
                min_filter: wgpu::FilterMode::Linear,
                ..Default::default()
            }),
            trilinear: device.create_sampler(&wgpu::SamplerDescriptor {
                label: Some("trilinear"),
                mag_filter: wgpu::FilterMode::Linear,
                min_filter: wgpu::FilterMode::Linear,
                mipmap_filter: wgpu::MipmapFilterMode::Linear,
                ..Default::default()
            }),
            full_layout,
            glass_layout,
            sprite_layout,
            vibrant_layout,
            rect_layout,
            pano_layout,
        }
    }
}

impl Targets {
    #[allow(clippy::too_many_arguments)]
    fn new(
        p: &Pipes,
        device: &wgpu::Device,
        frame_ubo: &wgpu::Buffer,
        vibrant_ubo: &wgpu::Buffer,
        [glass_sbo, pill_sbo, lens_sbo]: [&wgpu::Buffer; 3],
        background: &(wgpu::TextureView, [u32; 2]),
        w: u32,
        h: u32,
    ) -> Targets {
        let mips = (32 - w.max(h).leading_zeros()).min(MAX_MIPS);
        let back = Layer::new(p, device, "back", w, h, mips);
        let layer1 = Layer::new(p, device, "layer1", w, h, mips);
        let layer2 = Layer::new(p, device, "layer2", w, h, 1);
        let mask = Layer::new(p, device, "mask", w, h, 1);
        let mask_sel = Layer::new(p, device, "mask selected", w, h, 1);
        // cover fit: scale the image so its shorter side fills the window, centred
        let (iw, ih) = (background.1[0] as f32, background.1[1] as f32);
        let s = (w as f32 / iw).max(h as f32 / ih);
        let (uw, uh) = (w as f32 / (iw * s), h as f32 / (ih * s));
        let cover = XformUbo { xform: [uw, uh, (1.0 - uw) * 0.5, (1.0 - uh) * 0.5] };
        let identity = uniform(device, &XformUbo { xform: [1.0, 1.0, 0.0, 0.0] });
        let sampled = |layout: &wgpu::BindGroupLayout, ubo: &wgpu::Buffer, view: &wgpu::TextureView, sbo: &wgpu::Buffer| {
            device.create_bind_group(&wgpu::BindGroupDescriptor {
                label: None,
                layout,
                entries: &[
                    wgpu::BindGroupEntry { binding: 0, resource: ubo.as_entire_binding() },
                    wgpu::BindGroupEntry { binding: 1, resource: wgpu::BindingResource::TextureView(view) },
                    wgpu::BindGroupEntry { binding: 2, resource: wgpu::BindingResource::Sampler(&p.trilinear) },
                    wgpu::BindGroupEntry { binding: 3, resource: sbo.as_entire_binding() },
                ],
            })
        };
        let vibrant_group = device.create_bind_group(&wgpu::BindGroupDescriptor {
            label: Some("vibrant"),
            layout: &p.vibrant_layout,
            entries: &[
                wgpu::BindGroupEntry { binding: 0, resource: vibrant_ubo.as_entire_binding() },
                wgpu::BindGroupEntry { binding: 1, resource: wgpu::BindingResource::TextureView(&layer2.mips[0]) },
                wgpu::BindGroupEntry { binding: 2, resource: wgpu::BindingResource::Sampler(&p.linear) },
                wgpu::BindGroupEntry { binding: 3, resource: wgpu::BindingResource::TextureView(&mask.mips[0]) },
                wgpu::BindGroupEntry { binding: 4, resource: wgpu::BindingResource::TextureView(&mask_sel.mips[0]) },
            ],
        });
        let frost_ubos = [0, 1].map(|_| buffer(device, "frost", std::mem::size_of::<XformUbo>(), wgpu::BufferUsages::UNIFORM));
        let frost_groups = match &back.from1 {
            Some(v) => frost_ubos.iter().map(|u| full_group(device, &p.full_layout, u, v, &p.trilinear)).collect(),
            None => Vec::new(),
        };
        Targets {
            frost_ubos,
            frost_groups,
            cover_group: full_group(device, &p.full_layout, &uniform(device, &cover), &background.0, &p.linear),
            blit_back: full_group(device, &p.full_layout, &identity, &back.mips[0], &p.linear),
            blit_layer1: full_group(device, &p.full_layout, &identity, &layer1.mips[0], &p.linear),
            glass_group: sampled(&p.glass_layout, frame_ubo, &back.all, glass_sbo),
            pill_group: sampled(&p.glass_layout, frame_ubo, &layer1.all, pill_sbo),
            lens_group: sampled(&p.glass_layout, frame_ubo, &layer1.all, lens_sbo),
            vibrant_group,
            back,
            layer1,
            layer2,
            mask,
            mask_sel,
        }
    }
}

fn buffer(device: &wgpu::Device, label: &str, size: usize, usage: wgpu::BufferUsages) -> wgpu::Buffer {
    device.create_buffer(&wgpu::BufferDescriptor {
        label: Some(label),
        size: size as u64,
        usage: usage | wgpu::BufferUsages::COPY_DST,
        mapped_at_creation: false,
    })
}

fn uniform_entry(binding: u32, visibility: wgpu::ShaderStages) -> wgpu::BindGroupLayoutEntry {
    wgpu::BindGroupLayoutEntry {
        binding,
        visibility,
        ty: wgpu::BindingType::Buffer { ty: wgpu::BufferBindingType::Uniform, has_dynamic_offset: false, min_binding_size: None },
        count: None,
    }
}

fn texture_entry(binding: u32) -> wgpu::BindGroupLayoutEntry {
    wgpu::BindGroupLayoutEntry {
        binding,
        visibility: wgpu::ShaderStages::FRAGMENT,
        ty: wgpu::BindingType::Texture {
            sample_type: wgpu::TextureSampleType::Float { filterable: true },
            view_dimension: wgpu::TextureViewDimension::D2,
            multisampled: false,
        },
        count: None,
    }
}

fn sampler_entry(binding: u32) -> wgpu::BindGroupLayoutEntry {
    wgpu::BindGroupLayoutEntry {
        binding,
        visibility: wgpu::ShaderStages::FRAGMENT,
        ty: wgpu::BindingType::Sampler(wgpu::SamplerBindingType::Filtering),
        count: None,
    }
}

#[allow(clippy::too_many_arguments)]
fn pipeline(
    device: &wgpu::Device,
    layout: &wgpu::PipelineLayout,
    module: &wgpu::ShaderModule,
    vertex: &str,
    fragment: &str,
    format: wgpu::TextureFormat,
    blend: Option<wgpu::BlendState>,
    topology: wgpu::PrimitiveTopology,
) -> wgpu::RenderPipeline {
    device.create_render_pipeline(&wgpu::RenderPipelineDescriptor {
        label: Some(fragment),
        layout: Some(layout),
        vertex: wgpu::VertexState { module, entry_point: Some(vertex), compilation_options: Default::default(), buffers: &[] },
        primitive: wgpu::PrimitiveState { topology, ..Default::default() },
        depth_stencil: None,
        multisample: Default::default(),
        fragment: Some(wgpu::FragmentState {
            module,
            entry_point: Some(fragment),
            compilation_options: Default::default(),
            targets: &[Some(wgpu::ColorTargetState { format, blend, write_mask: wgpu::ColorWrites::ALL })],
        }),
        multiview_mask: None,
        cache: None,
    })
}

fn uniform(device: &wgpu::Device, data: &XformUbo) -> wgpu::Buffer {
    use wgpu::util::DeviceExt;
    device.create_buffer_init(&wgpu::util::BufferInitDescriptor {
        label: Some("xform"),
        contents: bytemuck::bytes_of(data),
        usage: wgpu::BufferUsages::UNIFORM,
    })
}

fn full_group(device: &wgpu::Device, layout: &wgpu::BindGroupLayout, ubo: &wgpu::Buffer, view: &wgpu::TextureView, sampler: &wgpu::Sampler) -> wgpu::BindGroup {
    device.create_bind_group(&wgpu::BindGroupDescriptor {
        label: None,
        layout,
        entries: &[
            wgpu::BindGroupEntry { binding: 0, resource: ubo.as_entire_binding() },
            wgpu::BindGroupEntry { binding: 1, resource: wgpu::BindingResource::TextureView(view) },
            wgpu::BindGroupEntry { binding: 2, resource: wgpu::BindingResource::Sampler(sampler) },
        ],
    })
}

/// Software drawing's background: the picture scaled to cover the window, in the window's format, drawn once (one
/// pass over the window; then each frame only copies it).
fn light_background(
    device: &wgpu::Device,
    queue: &wgpu::Queue,
    p: &Pipes,
    t: &Targets,
    config: &wgpu::SurfaceConfiguration,
    pano: Option<&wgpu::BindGroup>,
) -> wgpu::Texture {
    let tex = device.create_texture(&wgpu::TextureDescriptor {
        label: Some("background, window-sized"),
        size: wgpu::Extent3d { width: config.width, height: config.height, depth_or_array_layers: 1 },
        mip_level_count: 1,
        sample_count: 1,
        dimension: wgpu::TextureDimension::D2,
        format: config.format,
        usage: wgpu::TextureUsages::RENDER_ATTACHMENT | wgpu::TextureUsages::COPY_SRC,
        view_formats: &[],
    });
    let view = tex.create_view(&wgpu::TextureViewDescriptor::default());
    let mut enc = device.create_command_encoder(&wgpu::CommandEncoderDescriptor { label: Some("background, window-sized") });
    {
        let mut pass = begin(&mut enc, &view, "background, window-sized", None);
        match pano {
            Some(g) => {
                pass.set_pipeline(&p.pano_pipe_surface);
                pass.set_bind_group(0, g, &[]);
            }
            None => {
                pass.set_pipeline(&p.cover_pipe_surface);
                pass.set_bind_group(0, &t.cover_group, &[]);
            }
        }
        pass.draw(0..3, 0..1);
    }
    queue.submit([enc.finish()]);
    tex
}

fn begin<'a>(enc: &'a mut wgpu::CommandEncoder, view: &'a wgpu::TextureView, label: &str, clear: Option<wgpu::Color>) -> wgpu::RenderPass<'a> {
    enc.begin_render_pass(&wgpu::RenderPassDescriptor {
        label: Some(label),
        color_attachments: &[Some(wgpu::RenderPassColorAttachment {
            view,
            resolve_target: None,
            depth_slice: None,
            ops: wgpu::Operations { load: wgpu::LoadOp::Clear(clear.unwrap_or(wgpu::Color::BLACK)), store: wgpu::StoreOp::Store },
        })],
        ..Default::default()
    })
}

/// A pass that draws over what the target already holds.
fn begin_load<'a>(enc: &'a mut wgpu::CommandEncoder, view: &'a wgpu::TextureView, label: &str) -> wgpu::RenderPass<'a> {
    enc.begin_render_pass(&wgpu::RenderPassDescriptor {
        label: Some(label),
        color_attachments: &[Some(wgpu::RenderPassColorAttachment {
            view,
            resolve_target: None,
            depth_slice: None,
            ops: wgpu::Operations { load: wgpu::LoadOp::Load, store: wgpu::StoreOp::Store },
        })],
        ..Default::default()
    })
}

fn full_pass(
    enc: &mut wgpu::CommandEncoder,
    view: &wgpu::TextureView,
    pipe: &wgpu::RenderPipeline,
    group: &wgpu::BindGroup,
    label: &str,
    clear: Option<wgpu::Color>,
) {
    let mut pass = begin(enc, view, label, clear);
    pass.set_pipeline(pipe);
    pass.set_bind_group(0, group, &[]);
    pass.draw(0..3, 0..1);
}

fn upload_image(device: &wgpu::Device, queue: &wgpu::Queue, img: &image::RgbaImage) -> (wgpu::TextureView, [u32; 2]) {
    let (w, h) = img.dimensions();
    let tex = device.create_texture(&wgpu::TextureDescriptor {
        label: Some("background"),
        size: wgpu::Extent3d { width: w, height: h, depth_or_array_layers: 1 },
        mip_level_count: 1,
        sample_count: 1,
        dimension: wgpu::TextureDimension::D2,
        format: FMT,
        usage: wgpu::TextureUsages::TEXTURE_BINDING | wgpu::TextureUsages::COPY_DST,
        view_formats: &[],
    });
    queue.write_texture(
        tex.as_image_copy(),
        img.as_raw(),
        wgpu::TexelCopyBufferLayout { offset: 0, bytes_per_row: Some(w * 4), rows_per_image: Some(h) },
        wgpu::Extent3d { width: w, height: h, depth_or_array_layers: 1 },
    );
    (tex.create_view(&Default::default()), [w, h])
}

// the renderer is made on a thread of its own while the window shows its start-up picture (main.rs)
const _: fn() = || {
    fn send<T: Send>() {}
    send::<Renderer>();
};
