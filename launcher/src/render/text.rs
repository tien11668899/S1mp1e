//! Text with glyphon (cosmic-text shaping + a GPU glyph atlas).
//!
//! Fonts: SF Pro (Latin, variable weight) and PingFang TC (Chinese), as iOS cascades them, taken from the fonts
//! installed on this PC. They are Apple's and may not be redistributed, so the launcher never ships them: on a PC
//! without them it falls back to Segoe UI and Microsoft JhengHei UI. Only these files are loaded (not the whole Fonts
//! folder), and one font system is shared by every text layer.

use crate::scene::{Align, Text, Weight};
use anyhow::{anyhow, Result};
use glyphon::{
    Attrs, Buffer, Cache, Color, ColorMode, Family, FontSystem, Metrics, Resolution, Shaping, SwashCache, TextArea, TextAtlas, TextBounds, TextRenderer,
    Viewport,
};
use std::path::PathBuf;

pub struct Fonts {
    pub system: FontSystem,
    pub swash: SwashCache,
    /// names actually in use, for the about page
    pub latin: String,
    pub han: String,
}

fn font_dirs() -> Vec<PathBuf> {
    let mut dirs = Vec::new();
    if let Ok(w) = std::env::var("WINDIR") {
        dirs.push(PathBuf::from(w).join("Fonts"));
    }
    if let Ok(l) = std::env::var("LOCALAPPDATA") {
        dirs.push(PathBuf::from(l).join("Microsoft").join("Windows").join("Fonts"));
    }
    dirs
}

fn find(names: &[&str]) -> Option<PathBuf> {
    for d in font_dirs() {
        for n in names {
            let p = d.join(n);
            if p.is_file() {
                return Some(p);
            }
        }
    }
    None
}

impl Fonts {
    pub fn new() -> Self {
        let mut db = glyphon::fontdb::Database::new();
        let mut latin = "Segoe UI".to_owned();
        let mut han = "Microsoft JhengHei UI".to_owned();
        match find(&["SFPro.ttf", "SF-Pro.ttf"]) {
            Some(p) if db.load_font_file(&p).is_ok() => latin = "SF Pro".into(),
            _ => {
                for f in ["segoeui.ttf", "seguisb.ttf", "segoeuib.ttf"] {
                    if let Some(p) = find(&[f]) {
                        let _ = db.load_font_file(p);
                    }
                }
            }
        }
        match find(&["PingFangTC-Semibold.ttf", "PingFangTC-Medium.ttf", "PingFangTC-Regular.ttf", "PingFang.ttc"]) {
            Some(p) if db.load_font_file(&p).is_ok() => han = ".PingFang TC".into(),
            _ => {
                for f in ["msjh.ttc", "msjhbd.ttc"] {
                    if let Some(p) = find(&[f]) {
                        let _ = db.load_font_file(p);
                    }
                }
            }
        }
        db.set_sans_serif_family(latin.clone());
        let system = FontSystem::new_with_locale_and_db("zh-TW".into(), db);
        Fonts { system, swash: SwashCache::new(), latin, han }
    }

    fn attrs(&self, t: &Text) -> Attrs<'static> {
        let weight = match t.weight {
            Weight::Regular => glyphon::Weight::NORMAL,
            Weight::Medium => glyphon::Weight::MEDIUM,
            Weight::Semibold => glyphon::Weight::SEMIBOLD,
            Weight::Bold => glyphon::Weight::BOLD,
        };
        Attrs::new().family(Family::SansSerif).weight(weight)
    }

    /// Width of one line of text in points.
    pub fn measure(&mut self, content: &str, size: f32, weight: Weight) -> f32 {
        let t = Text { content: content.into(), size, weight, ..Text::default() };
        let attrs = self.attrs(&t);
        let mut buf = Buffer::new(&mut self.system, Metrics::new(size, size * 1.3));
        buf.set_size(Some(10_000.0), None);
        buf.set_text(content, &attrs, Shaping::Advanced, None);
        buf.shape_until_scroll(&mut self.system, false);
        buf.layout_runs().map(|r| r.line_w).fold(0.0, f32::max)
    }
}

pub struct TextLayer {
    viewport: Viewport,
    atlas: TextAtlas,
    renderer: TextRenderer,
    buffers: Vec<Buffer>,
}

impl TextLayer {
    pub fn new(device: &wgpu::Device, queue: &wgpu::Queue, format: wgpu::TextureFormat) -> Self {
        let cache = Cache::new(device);
        let viewport = Viewport::new(device, &cache);
        // every target is Unorm and the UI composites in gamma space: glyphon's default (Accurate) would turn the
        // sRGB colours linear and they would land darker (systemBlue 145 → 72), so colours stay sRGB (Web)
        let mut atlas = TextAtlas::with_color_mode(device, queue, &cache, format, ColorMode::Web);
        let renderer = TextRenderer::new(&mut atlas, device, wgpu::MultisampleState::default(), None);
        TextLayer { viewport, atlas, renderer, buffers: Vec::new() }
    }

    /// Shape and upload this frame's text. Positions and sizes are in points; `scale` = pixels per point.
    pub fn prepare(&mut self, fonts: &mut Fonts, device: &wgpu::Device, queue: &wgpu::Queue, size: [u32; 2], scale: f32, texts: &[Text]) -> Result<()> {
        self.viewport.update(queue, Resolution { width: size[0], height: size[1] });
        self.buffers.clear();
        let mut lefts = Vec::with_capacity(texts.len());
        for t in texts {
            let mut buf = Buffer::new(&mut fonts.system, Metrics::new(t.size * scale, t.line_height * scale));
            buf.set_size(Some(t.max_width * scale), Some(t.line_height * scale * t.lines.max(1) as f32 * 1.05));
            let attrs = fonts.attrs(t);
            buf.set_text(&t.content, &attrs, Shaping::Advanced, None);
            buf.shape_until_scroll(&mut fonts.system, false);
            let width = buf.layout_runs().map(|r| r.line_w).fold(0.0, f32::max);
            let left = match t.align {
                Align::Left => t.x * scale,
                Align::Center => t.x * scale - width * 0.5,
                Align::Right => t.x * scale - width,
            };
            lefts.push(left);
            self.buffers.push(buf);
        }
        let areas = texts.iter().zip(&self.buffers).zip(&lefts).map(|((t, buf), &left)| {
            let [r, g, b, a] = t.color;
            let clip = t.clip.map(|c| TextBounds {
                left: (c[0] * scale) as i32,
                top: (c[1] * scale) as i32,
                right: ((c[0] + c[2]) * scale) as i32,
                bottom: ((c[1] + c[3]) * scale) as i32,
            });
            TextArea {
                buffer: buf,
                left,
                top: t.y * scale,
                scale: 1.0,
                bounds: clip.unwrap_or(TextBounds { left: 0, top: 0, right: size[0] as i32, bottom: size[1] as i32 }),
                default_color: Color::rgba(r, g, b, a),
                custom_glyphs: &[],
            }
        });
        self.renderer
            .prepare(device, queue, &mut fonts.system, &mut self.atlas, &self.viewport, areas, &mut fonts.swash)
            .map_err(|e| anyhow!("text prepare: {e:?}"))
    }

    pub fn render(&mut self, pass: &mut wgpu::RenderPass<'_>) -> Result<()> {
        self.renderer.render(&self.atlas, &self.viewport, pass).map_err(|e| anyhow!("text render: {e:?}"))
    }

    pub fn trim(&mut self) {
        self.atlas.trim();
    }
}
