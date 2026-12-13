//! What one frame draws, in the order the renderer composites it (render/mod.rs):
//! 1. page content (rects, icons, text) over the background — the layer every glass element samples;
//! 2. the scroll-edge blur bands (`frost`) and the page's top layer (inline title, pinned rows);
//! 3. glass elements;
//! 4. layers that sample the glass (selection capsule, tab lens);
//! 5. the tab bar's vibrant content;
//! 6. overlay (rects, icons, text on top of glass);
//! 7. blur groups (morphing content).
//!
//! Positions are points unless a field says px; `ui` builds it.

use crate::glass::GlassGpu;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Default)]
pub enum Weight {
    #[default]
    Regular,
    Medium,
    Semibold,
    Bold,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Default)]
pub enum Align {
    #[default]
    Left,
    Center,
    Right,
}

/// One block of text; x / y / sizes in points, y = top of the first line box.
#[derive(Clone, Debug)]
pub struct Text {
    pub content: String,
    pub x: f32,
    pub y: f32,
    pub size: f32,
    pub line_height: f32,
    pub weight: Weight,
    pub color: [u8; 4],
    pub max_width: f32,
    pub align: Align,
    /// lines it may wrap to
    pub lines: u32,
    /// clip rectangle (x, y, w, h)
    pub clip: Option<[f32; 4]>,
}

impl Default for Text {
    fn default() -> Self {
        Text {
            content: String::new(),
            x: 0.0,
            y: 0.0,
            size: 14.0,
            line_height: 17.0,
            weight: Weight::Regular,
            color: [255, 255, 255, 255],
            max_width: 2000.0,
            align: Align::Left,
            lines: 1,
            clip: None,
        }
    }
}

/// The resting selection capsule: a rounded box filled with the colour-matrixed, blurred layer beneath (overlay.wgsl).
#[repr(C)]
#[derive(Clone, Copy, Debug, bytemuck::Pod, bytemuck::Zeroable)]
pub struct PillGpu {
    pub rect: [f32; 4],
    pub shape: [f32; 4],
    pub cm0: [f32; 4],
    pub cm1: [f32; 4],
    pub cm2: [f32; 4],
}

/// A solid rounded rectangle (rect.wgsl).
#[repr(C)]
#[derive(Clone, Copy, Debug, bytemuck::Pod, bytemuck::Zeroable)]
pub struct RectGpu {
    /// centre px, half size pt
    pub rect: [f32; 4],
    /// corner radii pt: top-left, top-right, bottom-right, bottom-left
    pub radii: [f32; 4],
    /// straight-alpha colour
    pub color: [f32; 4],
    /// opacity
    pub extra: [f32; 4],
}

/// An icon quad (sprite.wgsl).
#[repr(C)]
#[derive(Clone, Copy, Debug, bytemuck::Pod, bytemuck::Zeroable)]
pub struct SpriteGpu {
    /// top-left px, size px
    pub rect: [f32; 4],
    pub uv: [f32; 4],
    pub color: [f32; 4],
}

/// vibrant.wgsl's uniforms.
#[repr(C)]
#[derive(Clone, Copy, Debug, Default, bytemuck::Pod, bytemuck::Zeroable)]
pub struct VibrantGpu {
    /// unselected content: a, b, offset
    pub normal: [f32; 4],
    /// selected content: per-channel scale and offset
    pub sel_scale: [f32; 4],
    pub sel_offset: [f32; 4],
    /// width px, height px, px per pt
    pub screen: [f32; 4],
    /// lens: centre px, half size pt
    pub lens: [f32; 4],
    /// lens corner radius pt, content warp amount pt, 1/height of the two content warps
    pub lens2: [f32; 4],
    /// inner shadow opacity, y offset pt, blur sigma pt
    pub shade: [f32; 4],
    /// platter: centre px, half size pt
    pub bar: [f32; 4],
    /// little glow: centre px, gaussian sigma pt, peak alpha
    pub glow: [f32; 4],
    /// big glow opacity
    pub big: [f32; 4],
    /// glass capsules (and an open menu) being pressed, `FLEX_GLOWS` at most, five vec4 each: clip box A (centre px,
    /// half size pt), clip box B (the same, half 0 = none), (radius A, radius B, BigGlow opacity, –), LittleGlow
    /// (centre px, sigma pt, peak alpha), LittleGlow's vibrantColorMatrix (a, b, –, –)
    pub flex: [[f32; 4]; 20],
    /// how many of them
    pub flex_n: [f32; 4],
}

/// Pressed glass lit by UIFlexInteraction's glows in one frame, at most.
pub const FLEX_GLOWS: usize = 4;

impl Scene {
    /// The page with its modal layer laid on top as plain overlay (software drawing has a single pass).
    pub fn flattened(&self) -> Scene {
        let mut s = self.clone();
        s.modal = None;
        if let Some(m) = &self.modal {
            s.overlay_rects.extend(m.content_rects.iter().copied());
            s.overlay_sprites.extend(m.content_sprites.iter().copied());
            s.texts.extend(m.content_texts.iter().cloned());
            s.glass.extend(m.glass.iter().copied());
            s.overlay_rects.extend(m.overlay_rects.iter().copied());
            s.overlay_sprites.extend(m.overlay_sprites.iter().copied());
            s.texts.extend(m.texts.iter().cloned());
            s.groups.extend(m.groups.iter().cloned());
        }
        s
    }
}

/// Content drawn into a layer of its own and composited over everything with a Gaussian blur and an opacity — a CALayer
/// with a `gaussianBlur` filter, as iOS blurs a menu's rows and labels while they morph. Groups composite in order,
/// after the overlay.
#[derive(Clone, Debug, Default)]
pub struct BlurGroup {
    pub rects: Vec<RectGpu>,
    pub sprites: Vec<SpriteGpu>,
    pub texts: Vec<Text>,
    /// Gaussian standard deviation in points (gaussianBlur inputRadius, already in window space)
    pub blur: f32,
    pub opacity: f32,
    /// the region (x, y, w, h points) the content stays inside; drawing and compositing are limited to it plus the
    /// blur's reach
    pub bounds: [f32; 4],
}

/// At most this many blur groups per frame (a morphing menu uses three).
pub const MAX_GROUPS: usize = 4;

/// The account page's 3D skin (skin3d.rs): drawn into a texture of its own with depth, then laid onto the page content
/// over its rects and pictures and under its text.
#[derive(Clone)]
pub struct SkinView {
    /// where on the page (pt)
    pub rect: [f32; 4],
    pub pose: crate::skin3d::Pose,
    /// the skin (64 × 64, straight alpha, as the game draws it) and its version: the GPU's copy follows the version
    pub texture: std::sync::Arc<image::RgbaImage>,
    pub generation: u64,
    /// the highlight's colour (rgb) and strength (a)
    pub tint: [f32; 4],
    pub opacity: f32,
}

#[derive(Clone, Default)]
pub struct Scene {
    pub time: f32,
    /// the background panorama's turn (radians, Minecraft's yaw: clockwise from above; 0 = its front face)
    pub bg_yaw: f32,
    /// falling snow over it (none: amount 0)
    pub bg_snow: crate::render::Snow,
    /// light appearance (software drawing picks its flat colours by it)
    pub light: bool,
    pub content_rects: Vec<RectGpu>,
    pub content_sprites: Vec<SpriteGpu>,
    pub content_texts: Vec<Text>,
    /// page content drawn over the rest of the page (a pinned header), still under the glass
    pub top_rects: Vec<RectGpu>,
    pub top_sprites: Vec<SpriteGpu>,
    pub top_texts: Vec<Text>,
    /// scroll edges, at most two (top, bottom): [solid, fade, opacity, dim] in points (see shaders.wgsl fs_frost)
    pub frost: Vec<[f32; 4]>,
    pub glass: Vec<GlassGpu>,
    pub pills: Vec<PillGpu>,
    /// the tab bar's lifted lens (glass that samples the bar beneath it)
    pub lens: Option<GlassGpu>,
    /// tab content, unselected copy (white = coverage)
    pub vibrant_texts: Vec<Text>,
    pub vibrant_sprites: Vec<SpriteGpu>,
    /// tab content, selected copy seen through the lens
    pub selected_texts: Vec<Text>,
    pub selected_sprites: Vec<SpriteGpu>,
    pub vibrant: VibrantGpu,
    /// this frame's pressed capsules' lights (`VibrantGpu::flex`)
    pub flex_glows: Vec<[[f32; 4]; 5]>,
    /// menus, sheets and alerts: a second scene drawn over this one once it is finished, which it sees as its
    /// background (its glass refracts the whole page, page text included; its dimming lies under its glass)
    pub modal: Option<Box<Scene>>,
    pub overlay_rects: Vec<RectGpu>,
    pub overlay_sprites: Vec<SpriteGpu>,
    pub texts: Vec<Text>,
    /// blurred, faded content on top of the overlay (at most MAX_GROUPS)
    pub groups: Vec<BlurGroup>,
    /// picture atlas slots to upload before drawing
    pub image_uploads: Vec<crate::ui::images::Upload>,
    /// the account page's 3D skin, when it shows
    pub skin: Option<SkinView>,
}
