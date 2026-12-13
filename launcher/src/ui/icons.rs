//! Our own icon set, drawn as vectors in the manner of iOS symbols (filled tab glyphs, 2 pt round-capped strokes) and
//! rasterized on demand into an R8 atlas. Apple's SF Symbols are licensed for Apple platforms only, so none of their
//! outlines are used: every shape here is built from circles, rounded rectangles and strokes in a 24-unit box.

use std::collections::HashMap;
use tiny_skia::{BlendMode, FillRule, LineCap, LineJoin, Paint, PathBuilder, Pixmap, Rect, Stroke, Transform};

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum Icon {
    Play,
    Puzzle,
    Person,
    Gear,
    ChevronRight,
    UpDown,
    Check,
    Xmark,
    Folder,
    Download,
    Warning,
    Trash,
    Stop,
    Refresh,
    Doc,
    Cube,
    Memory,
    Display,
    Terminal,
    Key,
    PersonCircle,
    Sparkles,
    /// magnifying glass (search fields)
    Search,
    /// a filled circle with an x knocked out (clear a field)
    ClearCircle,
    /// three dots (more actions)
    Ellipsis,
    /// an arrow up in a circle (a newer version)
    UpdateCircle,
    /// an empty ring / a filled circle with a check (selection)
    SelectRing,
    SelectedCircle,
    /// a curved arrow back (undo, roll back)
    Undo,
    /// two arrows up / down (sort)
    Sort,
    /// a box with an arrow out (share)
    Share,
    /// a link (open the project page)
    Link,
    /// a globe (the 世界 tab)
    Globe,
    /// a stack of two server boxes (servers)
    Server,
    /// the window buttons' glyphs (drawn on the 12 pt lights): ×, −, and zoom's two corner triangles
    WindowClose,
    WindowMinimize,
    WindowZoom,
    /// a power symbol (the game's title screen: quit; drawn by the s1mp1e-pano tool for the mod)
    #[allow(dead_code)]
    Power,
    /// a plus (the game's pages: add a world / a server; drawn by the s1mp1e-pano tool for the mod)
    #[allow(dead_code)]
    Plus,
    /// the game's 選項 page tiles (drawn by the s1mp1e-pano tool for the mod): 音樂與音效, 聊天設定, 協助工具, 控制
    #[allow(dead_code)]
    Speaker,
    #[allow(dead_code)]
    Bubble,
    #[allow(dead_code)]
    Accessibility,
    #[allow(dead_code)]
    Mouse,
    /// two people (the 連機 tab, launcher and game)
    People,
    /// a snowflake (the 26.4 update card)
    Snowflake,
    /// 最近更新's own symbols (one per entry, news.json "icon"): the hotbar with its selected slot raised, a switch
    /// turned on, two drops of glass flowing into one, a cherry blossom, a lightning bolt
    Hotbar,
    Toggle,
    Merge,
    Blossom,
    Bolt,
    /// iOS's bar-button ✕ (a sheet's close, Clock's Add Alarm, read in rW9: xmark at Body / Bold / Large, drawn 24 × 22.67
    /// in its button — strokes 18 × 18 pt with round ends 4 pt thick): drawn at 24 pt it is that size
    XmarkBold,
    /// UIActivityIndicatorView's frame `n & 15` (`n & 16`: the large style's proportions)
    Spinner(u8),
    /// The Mods page's category tiles (探索 → 瀏覽分類), one symbol per Modrinth category so no two tiles on a page share
    /// one (2026-12-13): every category (全部)
    Grid,
    /// 原版風格: a block seen from above a corner
    CubeFill,
    /// 寫實: a camera
    Camera,
    /// 半寫實: a ring half filled
    HalfCircle,
    /// 奇幻: a crescent moon and stars
    MoonStars,
    /// 卡通: a smiling face
    Smiley,
    /// 低配電腦: a laptop
    Laptop,
    /// 低 / 中 / 高效能需求: a speedometer, needle 0 low, 1 middle, 2 high
    Gauge(u8),
    /// 簡約: two plain shapes
    Shapes,
    /// PvP: two crossed swords
    Swords,
    /// 主題: a paint palette
    Palette,
    /// 微調: three sliders
    Sliders,
    /// 16x / 32x / 64x: a grid of n × n squares
    Pixels(u8),
    /// 冒險: a compass
    Compass,
    /// 科技: a chip
    Chip,
    /// 魔法: a magic wand
    Wand,
    /// 世界生成: two mountain peaks
    Mountain,
    /// 生物: a paw print
    Paw,
    /// 食物: a fork and a knife
    ForkKnife,
    /// 裝備: a shield
    Shield,
    /// 交通: a minecart
    Cart,
    /// 函式庫: books on a shelf
    Books,
    // the game's glyph buttons (SfIcons in the glass mods; these replace the SF Symbols PNGs it used to ship)
    /// two bars (pause)
    #[allow(dead_code, reason = "drawn by s1mp1e-pano for the glass mods' glyph buttons; the launcher does not show it")]
    Pause,
    /// two triangles (fast forward; mirrored for back)
    #[allow(dead_code, reason = "drawn by s1mp1e-pano for the glass mods' glyph buttons; the launcher does not show it")]
    Forward,
    /// a padlock, closed or open
    #[allow(dead_code, reason = "drawn by s1mp1e-pano for the glass mods' glyph buttons; the launcher does not show it")]
    Lock(bool),
    /// an octagon with an exclamation mark knocked out (a stop-level warning)
    #[allow(dead_code, reason = "drawn by s1mp1e-pano for the glass mods' glyph buttons; the launcher does not show it")]
    AlertOctagon,
    /// three lines, each shorter (a filter)
    #[allow(dead_code, reason = "drawn by s1mp1e-pano for the glass mods' glyph buttons; the launcher does not show it")]
    Filter,
}

/// Where an icon sits in the atlas.
#[derive(Clone, Copy, Debug)]
pub struct Entry {
    /// uv: left, top, right, bottom
    pub uv: [f32; 4],
    /// raster size in px (square)
    pub size: u32,
}

pub struct IconAtlas {
    pub width: u32,
    pub height: u32,
    pub data: Vec<u8>,
    map: HashMap<(Icon, u32), Entry>,
    shelf_x: u32,
    shelf_y: u32,
    shelf_h: u32,
    /// bumped whenever `data` changes (the renderer re-uploads when it differs)
    pub generation: u64,
}

const PAD: u32 = 2;

impl IconAtlas {
    pub fn new() -> Self {
        let (width, height) = (1024, 1024);
        IconAtlas { width, height, data: vec![0; (width * height) as usize], map: HashMap::new(), shelf_x: 0, shelf_y: 0, shelf_h: 0, generation: 1 }
    }

    /// The icon rasterized at `size_px` (square box), rounded to whole pixels.
    pub fn get(&mut self, icon: Icon, size_px: f32) -> Entry {
        let size = size_px.round().clamp(4.0, 256.0) as u32;
        if let Some(e) = self.map.get(&(icon, size)) {
            return *e;
        }
        if self.shelf_x + size + PAD > self.width {
            self.shelf_x = 0;
            self.shelf_y += self.shelf_h + PAD;
            self.shelf_h = 0;
        }
        if self.shelf_y + size + PAD > self.height {
            // full: start over (entries are re-rasterized as they are asked for)
            self.map.clear();
            self.data.iter_mut().for_each(|b| *b = 0);
            self.shelf_x = 0;
            self.shelf_y = 0;
            self.shelf_h = 0;
        }
        let (x, y) = (self.shelf_x, self.shelf_y);
        self.shelf_x += size + PAD;
        self.shelf_h = self.shelf_h.max(size);
        // `size` is clamped to 4…256 above, which a pixmap always takes
        let Some(mut pm) = Pixmap::new(size, size) else { return Entry { uv: [0.0; 4], size } };
        draw(icon, &mut pm, size as f32);
        for row in 0..size {
            for col in 0..size {
                let a = pm.pixel(col, row).map_or(0, |p| p.alpha());
                self.data[((y + row) * self.width + x + col) as usize] = a;
            }
        }
        self.generation += 1;
        let (w, h) = (self.width as f32, self.height as f32);
        let e = Entry { uv: [x as f32 / w, y as f32 / h, (x + size) as f32 / w, (y + size) as f32 / h], size };
        self.map.insert((icon, size), e);
        e
    }
}

fn paint() -> Paint<'static> {
    let mut p = Paint::default();
    p.set_color_rgba8(255, 255, 255, 255);
    p.anti_alias = true;
    p
}

fn clear() -> Paint<'static> {
    let mut p = paint();
    p.blend_mode = BlendMode::Clear;
    p
}

fn stroke(width: f32) -> Stroke {
    Stroke { width, line_cap: LineCap::Round, line_join: LineJoin::Round, ..Default::default() }
}

/// Rounded rectangle path (circular corners) in icon units.
fn rrect(pb: &mut PathBuilder, x: f32, y: f32, w: f32, h: f32, r: f32) {
    let r = r.min(w * 0.5).min(h * 0.5);
    const C: f32 = 0.552_284_8;
    pb.move_to(x + r, y);
    pb.line_to(x + w - r, y);
    pb.cubic_to(x + w - r + r * C, y, x + w, y + r - r * C, x + w, y + r);
    pb.line_to(x + w, y + h - r);
    pb.cubic_to(x + w, y + h - r + r * C, x + w - r + r * C, y + h, x + w - r, y + h);
    pb.line_to(x + r, y + h);
    pb.cubic_to(x + r - r * C, y + h, x, y + h - r + r * C, x, y + h - r);
    pb.line_to(x, y + r);
    pb.cubic_to(x, y + r - r * C, x + r - r * C, y, x + r, y);
    pb.close();
}

/// Circular arc from angle a0 to a1 (radians, y down, clockwise positive), as cubics of at most 90°.
fn arc(pb: &mut PathBuilder, cx: f32, cy: f32, r: f32, a0: f32, a1: f32, start: bool) {
    let n = ((a1 - a0).abs() / std::f32::consts::FRAC_PI_2).ceil().max(1.0) as usize;
    let step = (a1 - a0) / n as f32;
    let k = 4.0 / 3.0 * (step / 4.0).tan();
    let (mut x, mut y) = (cx + r * a0.cos(), cy + r * a0.sin());
    if start {
        pb.move_to(x, y);
    } else {
        pb.line_to(x, y);
    }
    let mut a = a0;
    for _ in 0..n {
        let b = a + step;
        let (x2, y2) = (cx + r * b.cos(), cy + r * b.sin());
        let c1 = (x - k * r * a.sin(), y + k * r * a.cos());
        let c2 = (x2 + k * r * b.sin(), y2 - k * r * b.cos());
        pb.cubic_to(c1.0, c1.1, c2.0, c2.1, x2, y2);
        x = x2;
        y = y2;
        a = b;
    }
}

fn fill(pm: &mut Pixmap, pb: PathBuilder, ts: Transform, p: &Paint) {
    if let Some(path) = pb.finish() {
        pm.fill_path(&path, p, FillRule::Winding, ts, None);
    }
}

fn line(pm: &mut Pixmap, pts: &[(f32, f32)], width: f32, ts: Transform, p: &Paint) {
    let mut pb = PathBuilder::new();
    pb.move_to(pts[0].0, pts[0].1);
    for q in &pts[1..] {
        pb.line_to(q.0, q.1);
    }
    if let Some(path) = pb.finish() {
        pm.stroke_path(&path, p, &stroke(width), ts, None);
    }
}

/// A line with flat ends (the window buttons' glyphs).
fn butt_line(pm: &mut Pixmap, pts: &[(f32, f32)], width: f32, ts: Transform, p: &Paint) {
    let mut pb = PathBuilder::new();
    pb.move_to(pts[0].0, pts[0].1);
    for q in &pts[1..] {
        pb.line_to(q.0, q.1);
    }
    if let Some(path) = pb.finish() {
        pm.stroke_path(&path, p, &Stroke { width, line_cap: LineCap::Butt, ..Default::default() }, ts, None);
    }
}

fn circle(pm: &mut Pixmap, cx: f32, cy: f32, r: f32, ts: Transform, p: &Paint) {
    if let Some(path) = PathBuilder::from_circle(cx, cy, r) {
        pm.fill_path(&path, p, FillRule::Winding, ts, None);
    }
}

fn ring(pm: &mut Pixmap, cx: f32, cy: f32, r: f32, width: f32, ts: Transform, p: &Paint) {
    if let Some(path) = PathBuilder::from_circle(cx, cy, r) {
        pm.stroke_path(&path, p, &stroke(width), ts, None);
    }
}

/// Draw `icon` into a square pixmap of `size` px (24 icon units across).
pub fn draw(icon: Icon, pm: &mut Pixmap, size: f32) {
    let ts = Transform::from_scale(size / 24.0, size / 24.0);
    let w = &paint();
    let c = &clear();
    // stroke weight of the line icons (iOS medium weight at symbol scale)
    const S: f32 = 2.0;
    match icon {
        Icon::Play => {
            // rounded triangle: fill + a round-joined stroke rounds its corners
            let mut pb = PathBuilder::new();
            pb.move_to(8.0, 5.4);
            pb.line_to(18.6, 12.0);
            pb.line_to(8.0, 18.6);
            pb.close();
            if let Some(path) = pb.finish() {
                pm.fill_path(&path, w, FillRule::Winding, ts, None);
                pm.stroke_path(&path, w, &stroke(2.6), ts, None);
            }
        }
        Icon::Puzzle => {
            let mut pb = PathBuilder::new();
            rrect(&mut pb, 4.5, 6.5, 13.0, 13.0, 2.6);
            fill(pm, pb, ts, w);
            circle(pm, 11.0, 5.4, 2.7, ts, w);
            circle(pm, 18.6, 13.0, 2.7, ts, w);
            circle(pm, 4.4, 13.0, 2.4, ts, c);
            circle(pm, 11.0, 19.6, 2.4, ts, c);
        }
        Icon::Person => {
            circle(pm, 12.0, 7.6, 4.2, ts, w);
            let mut pb = PathBuilder::new();
            pb.move_to(4.0, 20.5);
            pb.cubic_to(4.0, 15.6, 7.6, 13.4, 12.0, 13.4);
            pb.cubic_to(16.4, 13.4, 20.0, 15.6, 20.0, 20.5);
            pb.close();
            fill(pm, pb, ts, w);
        }
        Icon::PersonCircle => {
            ring(pm, 12.0, 12.0, 9.6, 1.8, ts, w);
            circle(pm, 12.0, 9.6, 3.3, ts, w);
            let mut pb = PathBuilder::new();
            pb.move_to(6.4, 18.4);
            pb.cubic_to(7.4, 15.6, 9.4, 14.6, 12.0, 14.6);
            pb.cubic_to(14.6, 14.6, 16.6, 15.6, 17.6, 18.4);
            pb.cubic_to(16.1, 19.9, 14.1, 20.6, 12.0, 20.6);
            pb.cubic_to(9.9, 20.6, 7.9, 19.9, 6.4, 18.4);
            pb.close();
            fill(pm, pb, ts, w);
        }
        Icon::Gear => {
            // 2026-12-13 (「設定的圖示有點醜」): one smooth outline instead of a disc with eight boxes stuck on — every
            // tooth rounds into the body at its tip and its root (a radius profile with smoothstep flanks), eight teeth,
            // one starting at the top, and a large round hole: the look of the system settings gear, drawn from that
            // profile here rather than traced from any symbol
            let teeth = 8.0f32;
            let (r_tip, r_root) = (10.5f32, 8.5f32);
            let mut pb = PathBuilder::new();
            let n = 400;
            for i in 0..n {
                let t = i as f32 / n as f32;
                let a = t * std::f32::consts::TAU - std::f32::consts::FRAC_PI_2;
                let f = (t * teeth).rem_euclid(1.0);
                let d = f.min(1.0 - f);
                let s = 1.0 - smoothstep(0.155, 0.285, d);
                let r = r_root + (r_tip - r_root) * s;
                let (x, y) = (12.0 + r * a.cos(), 12.0 + r * a.sin());
                if i == 0 {
                    pb.move_to(x, y);
                } else {
                    pb.line_to(x, y);
                }
            }
            pb.close();
            fill(pm, pb, ts, w);
            circle(pm, 12.0, 12.0, 3.5, ts, c);
        }
        Icon::ChevronRight => line(pm, &[(9.5, 5.5), (16.0, 12.0), (9.5, 18.5)], 2.4, ts, w),
        Icon::UpDown => {
            line(pm, &[(7.5, 9.5), (12.0, 5.0), (16.5, 9.5)], 2.2, ts, w);
            line(pm, &[(7.5, 14.5), (12.0, 19.0), (16.5, 14.5)], 2.2, ts, w);
        }
        Icon::Check => line(pm, &[(5.0, 12.6), (9.8, 17.4), (19.0, 6.8)], 2.6, ts, w),
        Icon::Search => {
            ring(pm, 10.3, 10.3, 6.2, 2.2, ts, w);
            line(pm, &[(14.9, 14.9), (20.0, 20.0)], 2.6, ts, w);
        }
        Icon::ClearCircle => {
            circle(pm, 12.0, 12.0, 9.5, ts, w);
            line(pm, &[(8.6, 8.6), (15.4, 15.4)], 2.0, ts, c);
            line(pm, &[(15.4, 8.6), (8.6, 15.4)], 2.0, ts, c);
        }
        Icon::Ellipsis => {
            for x in [5.5f32, 12.0, 18.5] {
                circle(pm, x, 12.0, 2.0, ts, w);
            }
        }
        Icon::UpdateCircle => {
            circle(pm, 12.0, 12.0, 9.5, ts, w);
            line(pm, &[(12.0, 17.0), (12.0, 7.6)], 2.2, ts, c);
            line(pm, &[(8.0, 11.4), (12.0, 7.4), (16.0, 11.4)], 2.2, ts, c);
        }
        Icon::SelectRing => ring(pm, 12.0, 12.0, 9.2, 1.6, ts, w),
        Icon::SelectedCircle => {
            circle(pm, 12.0, 12.0, 10.0, ts, w);
            line(pm, &[(7.4, 12.4), (10.6, 15.6), (16.8, 8.8)], 2.2, ts, c);
        }
        Icon::Undo => {
            let mut pb = PathBuilder::new();
            pb.move_to(6.0, 9.5);
            pb.line_to(14.5, 9.5);
            pb.cubic_to(17.8, 9.5, 20.0, 11.8, 20.0, 14.6);
            pb.cubic_to(20.0, 17.4, 17.8, 19.6, 14.5, 19.6);
            pb.line_to(9.0, 19.6);
            if let Some(path) = pb.finish() {
                pm.stroke_path(&path, w, &stroke(S), ts, None);
            }
            line(pm, &[(9.6, 5.6), (5.6, 9.5), (9.6, 13.4)], S, ts, w);
        }
        Icon::Sort => {
            line(pm, &[(8.0, 19.0), (8.0, 5.0)], S, ts, w);
            line(pm, &[(4.6, 8.4), (8.0, 5.0), (11.4, 8.4)], S, ts, w);
            line(pm, &[(16.0, 5.0), (16.0, 19.0)], S, ts, w);
            line(pm, &[(12.6, 15.6), (16.0, 19.0), (19.4, 15.6)], S, ts, w);
        }
        Icon::Share => {
            line(pm, &[(12.0, 3.6), (12.0, 14.0)], S, ts, w);
            line(pm, &[(8.4, 7.2), (12.0, 3.6), (15.6, 7.2)], S, ts, w);
            line(pm, &[(8.6, 10.0), (6.0, 10.0), (6.0, 20.4), (18.0, 20.4), (18.0, 10.0), (15.4, 10.0)], S, ts, w);
        }
        Icon::Globe => {
            ring(pm, 12.0, 12.0, 9.2, 1.8, ts, w);
            let mut pb = PathBuilder::new();
            if let Some(r) = tiny_skia::Rect::from_xywh(7.6, 2.8, 8.8, 18.4) {
                pb.push_oval(r);
            }
            if let Some(path) = pb.finish() {
                pm.stroke_path(&path, w, &stroke(1.6), ts, None);
            }
            line(pm, &[(3.0, 12.0), (21.0, 12.0)], 1.6, ts, w);
            line(pm, &[(4.6, 7.4), (19.4, 7.4)], 1.5, ts, w);
            line(pm, &[(4.6, 16.6), (19.4, 16.6)], 1.5, ts, w);
        }
        Icon::Server => {
            for y in [3.6f32, 13.2] {
                let mut pb = PathBuilder::new();
                rrect(&mut pb, 3.4, y, 17.2, 7.2, 2.0);
                fill(pm, pb, ts, w);
                circle(pm, 7.2, y + 3.6, 1.1, ts, c);
                line(pm, &[(11.4, y + 3.6), (16.8, y + 3.6)], 1.4, ts, c);
            }
        }
        Icon::Link => {
            let mut pb = PathBuilder::new();
            rrect(&mut pb, 3.2, 9.0, 10.2, 6.0, 3.0);
            if let Some(path) = pb.finish() {
                let r = Transform::from_rotate_at(-45.0, 8.3, 12.0).post_concat(ts);
                pm.stroke_path(&path, w, &stroke(S), r, None);
            }
            let mut pb = PathBuilder::new();
            rrect(&mut pb, 10.6, 9.0, 10.2, 6.0, 3.0);
            if let Some(path) = pb.finish() {
                let r = Transform::from_rotate_at(-45.0, 15.7, 12.0).post_concat(ts);
                pm.stroke_path(&path, w, &stroke(S), r, None);
            }
        }
        Icon::WindowClose => {
            butt_line(pm, &[(6.7, 6.7), (17.3, 17.3)], 1.3, ts, w);
            butt_line(pm, &[(17.3, 6.7), (6.7, 17.3)], 1.3, ts, w);
        }
        Icon::WindowMinimize => butt_line(pm, &[(5.3, 12.0), (18.7, 12.0)], 1.7, ts, w),
        Icon::WindowZoom => {
            for tri in [[(9.2, 6.3), (17.7, 6.3), (17.7, 14.8)], [(6.3, 9.2), (6.3, 17.7), (14.8, 17.7)]] {
                let mut pb = PathBuilder::new();
                pb.move_to(tri[0].0, tri[0].1);
                pb.line_to(tri[1].0, tri[1].1);
                pb.line_to(tri[2].0, tri[2].1);
                pb.close();
                fill(pm, pb, ts, w);
            }
        }
        Icon::Xmark => {
            line(pm, &[(6.0, 6.0), (18.0, 18.0)], 2.4, ts, w);
            line(pm, &[(18.0, 6.0), (6.0, 18.0)], 2.4, ts, w);
        }
        Icon::Folder => {
            let mut pb = PathBuilder::new();
            rrect(&mut pb, 2.5, 5.0, 8.5, 5.0, 1.6);
            fill(pm, pb, ts, w);
            let mut pb = PathBuilder::new();
            rrect(&mut pb, 2.5, 7.5, 19.0, 12.5, 2.2);
            fill(pm, pb, ts, w);
        }
        Icon::Download => {
            ring(pm, 12.0, 12.0, 9.4, 1.8, ts, w);
            line(pm, &[(12.0, 6.8), (12.0, 16.4)], S, ts, w);
            line(pm, &[(8.2, 12.8), (12.0, 16.6), (15.8, 12.8)], S, ts, w);
        }
        Icon::Warning => {
            let mut pb = PathBuilder::new();
            pb.move_to(12.0, 4.0);
            pb.line_to(21.0, 19.6);
            pb.line_to(3.0, 19.6);
            pb.close();
            if let Some(path) = pb.finish() {
                pm.fill_path(&path, w, FillRule::Winding, ts, None);
                pm.stroke_path(&path, w, &stroke(2.4), ts, None);
            }
            line(pm, &[(12.0, 9.2), (12.0, 14.0)], 2.2, ts, c);
            circle(pm, 12.0, 17.0, 1.3, ts, c);
        }
        Icon::Trash => {
            line(pm, &[(4.5, 6.5), (19.5, 6.5)], S, ts, w);
            line(pm, &[(9.5, 6.0), (10.0, 3.8), (14.0, 3.8), (14.5, 6.0)], 1.8, ts, w);
            let mut pb = PathBuilder::new();
            pb.move_to(6.4, 8.8);
            pb.line_to(7.3, 19.2);
            pb.cubic_to(7.4, 20.1, 8.1, 20.6, 9.0, 20.6);
            pb.line_to(15.0, 20.6);
            pb.cubic_to(15.9, 20.6, 16.6, 20.1, 16.7, 19.2);
            pb.line_to(17.6, 8.8);
            pb.close();
            fill(pm, pb, ts, w);
            line(pm, &[(10.3, 11.4), (10.6, 17.6)], 1.3, ts, c);
            line(pm, &[(13.7, 11.4), (13.4, 17.6)], 1.3, ts, c);
        }
        Icon::Stop => {
            let mut pb = PathBuilder::new();
            rrect(&mut pb, 6.0, 6.0, 12.0, 12.0, 2.6);
            fill(pm, pb, ts, w);
        }
        Icon::Refresh => {
            let mut pb = PathBuilder::new();
            arc(&mut pb, 12.0, 12.6, 7.2, -1.35, 4.15, true);
            if let Some(path) = pb.finish() {
                pm.stroke_path(&path, w, &stroke(S), ts, None);
            }
            // arrow head at the end of the arc (top, pointing right)
            let mut pb = PathBuilder::new();
            pb.move_to(11.0, 2.4);
            pb.line_to(16.0, 5.4);
            pb.line_to(11.0, 8.4);
            pb.close();
            if let Some(path) = pb.finish() {
                pm.fill_path(&path, w, FillRule::Winding, ts, None);
                pm.stroke_path(&path, w, &stroke(1.0), ts, None);
            }
        }
        Icon::Doc => {
            let mut pb = PathBuilder::new();
            pb.move_to(6.0, 3.5);
            pb.line_to(13.8, 3.5);
            pb.line_to(18.5, 8.2);
            pb.line_to(18.5, 20.5);
            pb.line_to(6.0, 20.5);
            pb.close();
            if let Some(path) = pb.finish() {
                pm.stroke_path(&path, w, &stroke(1.8), ts, None);
            }
            line(pm, &[(13.6, 3.8), (13.6, 8.4), (18.2, 8.4)], 1.6, ts, w);
            line(pm, &[(9.0, 12.5), (15.5, 12.5)], 1.6, ts, w);
            line(pm, &[(9.0, 16.0), (15.5, 16.0)], 1.6, ts, w);
        }
        Icon::Cube => {
            line(pm, &[(12.0, 3.5), (19.5, 7.6), (19.5, 16.4), (12.0, 20.5), (4.5, 16.4), (4.5, 7.6), (12.0, 3.5)], 1.8, ts, w);
            line(pm, &[(4.8, 7.8), (12.0, 11.8), (19.2, 7.8)], 1.8, ts, w);
            line(pm, &[(12.0, 11.8), (12.0, 20.2)], 1.8, ts, w);
        }
        Icon::Memory => {
            let mut pb = PathBuilder::new();
            rrect(&mut pb, 5.5, 5.5, 13.0, 13.0, 2.2);
            if let Some(path) = pb.finish() {
                pm.stroke_path(&path, w, &stroke(1.8), ts, None);
            }
            let mut pb = PathBuilder::new();
            rrect(&mut pb, 9.0, 9.0, 6.0, 6.0, 1.0);
            fill(pm, pb, ts, w);
            for i in 0..3 {
                let p = 8.5 + i as f32 * 3.5;
                line(pm, &[(p, 2.5), (p, 5.0)], 1.4, ts, w);
                line(pm, &[(p, 19.0), (p, 21.5)], 1.4, ts, w);
                line(pm, &[(2.5, p), (5.0, p)], 1.4, ts, w);
                line(pm, &[(19.0, p), (21.5, p)], 1.4, ts, w);
            }
        }
        Icon::Display => {
            let mut pb = PathBuilder::new();
            rrect(&mut pb, 3.0, 4.5, 18.0, 12.5, 2.0);
            if let Some(path) = pb.finish() {
                pm.stroke_path(&path, w, &stroke(1.8), ts, None);
            }
            line(pm, &[(12.0, 17.2), (12.0, 19.8)], 1.8, ts, w);
            line(pm, &[(8.0, 20.0), (16.0, 20.0)], 1.8, ts, w);
        }
        Icon::Terminal => {
            let mut pb = PathBuilder::new();
            rrect(&mut pb, 3.0, 4.5, 18.0, 15.0, 2.6);
            if let Some(path) = pb.finish() {
                pm.stroke_path(&path, w, &stroke(1.8), ts, None);
            }
            line(pm, &[(7.5, 9.5), (10.5, 12.0), (7.5, 14.5)], 1.8, ts, w);
            line(pm, &[(12.5, 15.0), (16.5, 15.0)], 1.8, ts, w);
        }
        Icon::Key => {
            ring(pm, 8.0, 12.0, 3.9, 2.0, ts, w);
            line(pm, &[(11.8, 12.0), (20.5, 12.0)], S, ts, w);
            line(pm, &[(17.2, 12.0), (17.2, 15.2)], S, ts, w);
            line(pm, &[(20.2, 12.0), (20.2, 14.6)], S, ts, w);
        }
        Icon::Sparkles => {
            let star = |pm: &mut Pixmap, cx: f32, cy: f32, r: f32| {
                let mut pb = PathBuilder::new();
                pb.move_to(cx, cy - r);
                pb.quad_to(cx + r * 0.16, cy - r * 0.16, cx + r, cy);
                pb.quad_to(cx + r * 0.16, cy + r * 0.16, cx, cy + r);
                pb.quad_to(cx - r * 0.16, cy + r * 0.16, cx - r, cy);
                pb.quad_to(cx - r * 0.16, cy - r * 0.16, cx, cy - r);
                pb.close();
                fill(pm, pb, ts, w);
            };
            star(pm, 10.0, 13.0, 7.0);
            star(pm, 18.0, 6.0, 3.6);
        }
        Icon::Power => {
            let mut pb = PathBuilder::new();
            arc(&mut pb, 12.0, 13.0, 7.6, -std::f32::consts::FRAC_PI_2 + 0.75, 1.5 * std::f32::consts::PI - 0.75, true);
            if let Some(path) = pb.finish() {
                pm.stroke_path(&path, w, &stroke(S), ts, None);
            }
            line(pm, &[(12.0, 3.4), (12.0, 11.4)], S, ts, w);
        }
        Icon::Plus => {
            line(pm, &[(12.0, 5.0), (12.0, 19.0)], 2.2, ts, w);
            line(pm, &[(5.0, 12.0), (19.0, 12.0)], 2.2, ts, w);
        }
        Icon::Speaker => {
            // the box and the cone, filled (a thin round stroke softens their corners), then two waves
            let mut pb = PathBuilder::new();
            pb.move_to(3.4, 9.0);
            pb.line_to(7.4, 9.0);
            pb.line_to(12.2, 4.9);
            pb.line_to(12.2, 19.1);
            pb.line_to(7.4, 15.0);
            pb.line_to(3.4, 15.0);
            pb.close();
            if let Some(path) = pb.finish() {
                pm.fill_path(&path, w, FillRule::Winding, ts, None);
                pm.stroke_path(&path, w, &stroke(1.2), ts, None);
            }
            for (r, half) in [(4.0f32, 0.78f32), (7.4, 0.82)] {
                let mut pb = PathBuilder::new();
                arc(&mut pb, 12.6, 12.0, r, -half, half, true);
                if let Some(path) = pb.finish() {
                    pm.stroke_path(&path, w, &stroke(1.9), ts, None);
                }
            }
        }
        Icon::Bubble => {
            // a speech bubble with its tail at the lower left
            let mut pb = PathBuilder::new();
            if let Some(r) = Rect::from_xywh(2.8, 3.8, 18.4, 14.2) {
                pb.push_oval(r);
            }
            fill(pm, pb, ts, w);
            let mut pb = PathBuilder::new();
            pb.move_to(5.4, 14.2);
            pb.line_to(3.8, 20.6);
            pb.line_to(10.6, 16.9);
            pb.close();
            fill(pm, pb, ts, w);
        }
        Icon::Accessibility => {
            // a figure with spread arms in a ring
            ring(pm, 12.0, 12.0, 9.6, 1.8, ts, w);
            circle(pm, 12.0, 7.3, 1.8, ts, w);
            line(pm, &[(7.0, 10.0), (12.0, 10.9), (17.0, 10.0)], 1.8, ts, w);
            line(pm, &[(12.0, 10.9), (12.0, 14.0)], 1.8, ts, w);
            line(pm, &[(9.5, 18.0), (12.0, 14.0), (14.5, 18.0)], 1.8, ts, w);
        }
        Icon::Mouse => {
            let mut pb = PathBuilder::new();
            rrect(&mut pb, 6.6, 3.0, 10.8, 18.0, 5.4);
            if let Some(path) = pb.finish() {
                pm.stroke_path(&path, w, &stroke(1.8), ts, None);
            }
            line(pm, &[(12.0, 6.6), (12.0, 9.8)], 1.8, ts, w);
        }
        Icon::People => {
            // the friend behind (left, smaller)
            circle(pm, 7.6, 7.4, 3.2, ts, w);
            let mut pb = PathBuilder::new();
            pb.move_to(1.4, 18.2);
            pb.cubic_to(1.4, 14.6, 4.1, 12.6, 7.6, 12.6);
            pb.cubic_to(11.1, 12.6, 13.8, 14.6, 13.8, 18.2);
            pb.close();
            fill(pm, pb, ts, w);
            // a clear gap around the one in front, then the one in front
            circle(pm, 15.4, 8.6, 5.3, ts, c);
            let mut gap = PathBuilder::new();
            gap.move_to(7.2, 22.2);
            gap.cubic_to(7.2, 15.8, 10.9, 12.4, 15.4, 12.4);
            gap.cubic_to(19.9, 12.4, 23.6, 15.8, 23.6, 22.2);
            gap.close();
            fill(pm, gap, ts, c);
            circle(pm, 15.4, 8.6, 3.7, ts, w);
            let mut pb = PathBuilder::new();
            pb.move_to(8.8, 20.6);
            pb.cubic_to(8.8, 16.2, 11.6, 14.0, 15.4, 14.0);
            pb.cubic_to(19.2, 14.0, 22.0, 16.2, 22.0, 20.6);
            pb.close();
            fill(pm, pb, ts, w);
        }
        Icon::Spinner(n) => {
            // UIActivityIndicatorView as iOS 26 draws it (rA1 pixels, its 16 keyframe images read out): 8 spokes with
            // round ends, the first straight up, clockwise; the head and the three behind it at 130, 108, 86, 64 / 255
            // and the rest at 42, odd frames half a step dimmer (119 … 53); the head moves on one spoke every two
            // frames. Spokes from 3.37 to 9.92 pt, 2.58 wide on the 20 pt style; 5.53 to 17.58, 4.8 wide on the 37 pt one.
            let large = n & 16 != 0;
            let frame = i32::from(n & 15);
            let (r0, r1, wd) =
                if large { (5.53 / 37.0 * 24.0, 17.58 / 37.0 * 24.0, 4.8 / 37.0 * 24.0) } else { (3.37 / 20.0 * 24.0, 9.92 / 20.0 * 24.0, 2.58 / 20.0 * 24.0) };
            let head = (6 + frame / 2) % 8;
            let odd = frame % 2 == 1;
            for k in 0..8i32 {
                let back = (head - k).rem_euclid(8);
                let a = if back <= 3 { 130 - 22 * back - if odd { 11 } else { 0 } } else { 42 };
                let ang = -std::f32::consts::FRAC_PI_2 + k as f32 * std::f32::consts::FRAC_PI_4;
                let (c, s) = (ang.cos(), ang.sin());
                let (ri, ro) = (r0 + wd * 0.5, r1 - wd * 0.5);
                let mut p = paint();
                p.set_color_rgba8(255, 255, 255, a as u8);
                line(pm, &[(12.0 + ri * c, 12.0 + ri * s), (12.0 + ro * c, 12.0 + ro * s)], wd, ts, &p);
            }
        }
        Icon::Snowflake => {
            // six spokes, each with a V of two short branches two thirds of the way out
            for k in 0..6 {
                let (sn, cs) = (k as f32 * std::f32::consts::FRAC_PI_3 - std::f32::consts::FRAC_PI_2).sin_cos();
                let at = |r: f32, side: f32| (12.0 + cs * r - sn * side, 12.0 + sn * r + cs * side);
                line(pm, &[(12.0, 12.0), at(9.8, 0.0)], S, ts, w);
                line(pm, &[at(8.6, -2.9), at(5.9, 0.0), at(8.6, 2.9)], S, ts, w);
            }
        }
        Icon::Hotbar => {
            // the slot bar, cleared around the selected slot, whose frame stands taller than the bar
            let mut pb = PathBuilder::new();
            rrect(&mut pb, 2.4, 9.2, 19.2, 5.6, 1.8);
            if let Some(path) = pb.finish() {
                pm.stroke_path(&path, w, &stroke(1.8), ts, None);
            }
            let mut gap = PathBuilder::new();
            rrect(&mut gap, 6.3, 5.3, 11.4, 13.4, 3.6);
            fill(pm, gap, ts, c);
            let mut sel = PathBuilder::new();
            rrect(&mut sel, 7.6, 6.6, 8.8, 10.8, 2.6);
            if let Some(path) = sel.finish() {
                pm.stroke_path(&path, w, &stroke(S), ts, None);
            }
        }
        Icon::Toggle => {
            // a switch turned on: the track filled, its knob knocked out at the right end
            let mut pb = PathBuilder::new();
            rrect(&mut pb, 2.0, 6.8, 20.0, 10.4, 5.2);
            fill(pm, pb, ts, w);
            circle(pm, 16.8, 12.0, 3.7, ts, c);
        }
        Icon::Merge => {
            // two drops of glass flowing into one: two discs joined by a narrowing waist
            circle(pm, 7.4, 12.0, 5.0, ts, w);
            circle(pm, 16.6, 12.0, 5.0, ts, w);
            let mut pb = PathBuilder::new();
            pb.move_to(7.4, 7.0);
            pb.cubic_to(10.0, 7.0, 10.6, 9.4, 12.0, 9.4);
            pb.cubic_to(13.4, 9.4, 14.0, 7.0, 16.6, 7.0);
            pb.line_to(16.6, 17.0);
            pb.cubic_to(14.0, 17.0, 13.4, 14.6, 12.0, 14.6);
            pb.cubic_to(10.6, 14.6, 10.0, 17.0, 7.4, 17.0);
            pb.close();
            fill(pm, pb, ts, w);
        }
        Icon::Blossom => {
            // five round petals, each notched at its tip, around a knocked-out centre
            let at = |k: i32, r: f32| {
                let (sn, cs) = (-std::f32::consts::FRAC_PI_2 + k as f32 * std::f32::consts::TAU / 5.0).sin_cos();
                (12.0 + cs * r, 12.4 + sn * r)
            };
            for k in 0..5 {
                let (x, y) = at(k, 5.0);
                circle(pm, x, y, 4.3, ts, w);
            }
            for k in 0..5 {
                let (x, y) = at(k, 9.9);
                circle(pm, x, y, 1.3, ts, c);
            }
            circle(pm, 12.0, 12.4, 1.9, ts, c);
        }
        Icon::XmarkBold => {
            // two strokes 14 pt apart end to end (18 × 18 with their round ends), 4 pt thick, at 24 pt
            line(pm, &[(5.0, 5.0), (19.0, 19.0)], 4.0, ts, w);
            line(pm, &[(19.0, 5.0), (5.0, 19.0)], 4.0, ts, w);
        }
        Icon::Bolt => {
            // a lightning bolt, its corners rounded by a stroke
            let mut pb = PathBuilder::new();
            pb.move_to(13.6, 2.6);
            pb.line_to(5.6, 13.4);
            pb.line_to(11.4, 13.4);
            pb.line_to(10.2, 21.4);
            pb.line_to(18.4, 10.4);
            pb.line_to(12.6, 10.4);
            pb.close();
            if let Some(path) = pb.finish() {
                pm.fill_path(&path, w, FillRule::Winding, ts, None);
                pm.stroke_path(&path, w, &stroke(1.4), ts, None);
            }
        }
        // ---- the category tiles (filled, like the tab glyphs; holes and gaps knocked out)
        Icon::Grid => {
            for (x, y) in [(3.0f32, 3.0f32), (13.0, 3.0), (3.0, 13.0), (13.0, 13.0)] {
                let mut pb = PathBuilder::new();
                rrect(&mut pb, x, y, 8.0, 8.0, 2.4);
                fill(pm, pb, ts, w);
            }
        }
        Icon::CubeFill => {
            // the hexagon filled (a thin stroke rounds its corners), the three faces parted by gaps
            let mut pb = PathBuilder::new();
            pb.move_to(12.0, 2.8);
            pb.line_to(20.2, 7.4);
            pb.line_to(20.2, 16.6);
            pb.line_to(12.0, 21.2);
            pb.line_to(3.8, 16.6);
            pb.line_to(3.8, 7.4);
            pb.close();
            fill_round(pm, pb, 1.2, ts, w);
            line(pm, &[(2.9, 6.9), (12.0, 12.0), (21.1, 6.9)], 1.4, ts, c);
            line(pm, &[(12.0, 12.0), (12.0, 22.5)], 1.4, ts, c);
        }
        Icon::Camera => {
            let mut pb = PathBuilder::new();
            rrect(&mut pb, 2.2, 7.0, 19.6, 13.2, 3.0);
            fill(pm, pb, ts, w);
            let mut pb = PathBuilder::new();
            rrect(&mut pb, 8.0, 4.0, 8.0, 5.0, 1.6);
            fill(pm, pb, ts, w);
            circle(pm, 12.0, 13.6, 5.1, ts, c);
            circle(pm, 12.0, 13.6, 3.3, ts, w);
            circle(pm, 18.2, 10.0, 1.0, ts, c);
        }
        Icon::HalfCircle => {
            ring(pm, 12.0, 12.0, 9.0, 1.8, ts, w);
            let mut pb = PathBuilder::new();
            arc(&mut pb, 12.0, 12.0, 9.0, std::f32::consts::FRAC_PI_2, 1.5 * std::f32::consts::PI, true);
            pb.close();
            fill(pm, pb, ts, w);
        }
        Icon::MoonStars => {
            circle(pm, 10.2, 13.8, 7.8, ts, w);
            circle(pm, 14.8, 9.6, 6.8, ts, c);
            star4(pm, 17.8, 5.2, 3.2, ts, w);
            star4(pm, 19.6, 13.2, 1.9, ts, w);
        }
        Icon::Smiley => {
            circle(pm, 12.0, 12.0, 9.6, ts, w);
            for x in [7.9f32, 13.7] {
                let mut pb = PathBuilder::new();
                rrect(&mut pb, x, 7.4, 2.4, 4.0, 1.2);
                fill(pm, pb, ts, c);
            }
            let mut pb = PathBuilder::new();
            arc(&mut pb, 12.0, 12.0, 5.4, 0.55, std::f32::consts::PI - 0.55, true);
            if let Some(path) = pb.finish() {
                pm.stroke_path(&path, c, &stroke(2.0), ts, None);
            }
        }
        Icon::Laptop => {
            let mut pb = PathBuilder::new();
            rrect(&mut pb, 4.2, 4.4, 15.6, 11.4, 1.8);
            fill(pm, pb, ts, w);
            let mut pb = PathBuilder::new();
            rrect(&mut pb, 6.0, 6.2, 12.0, 7.8, 0.6);
            fill(pm, pb, ts, c);
            let mut pb = PathBuilder::new();
            rrect(&mut pb, 1.6, 16.8, 20.8, 2.8, 1.4);
            fill(pm, pb, ts, w);
        }
        Icon::Gauge(k) => {
            // the dial open at the bottom, the needle low / up / high, its hub
            let (cx, cy) = (12.0f32, 13.4f32);
            let mut pb = PathBuilder::new();
            arc(&mut pb, cx, cy, 9.0, 150f32.to_radians(), 390f32.to_radians(), true);
            if let Some(path) = pb.finish() {
                pm.stroke_path(&path, w, &stroke(2.2), ts, None);
            }
            let a = [205.0f32, 270.0, 335.0][k.min(2) as usize].to_radians();
            line(pm, &[(cx, cy), (cx + 6.2 * a.cos(), cy + 6.2 * a.sin())], 2.3, ts, w);
            circle(pm, cx, cy, 2.4, ts, w);
        }
        Icon::Shapes => {
            circle(pm, 8.8, 15.2, 6.4, ts, w);
            let mut pb = PathBuilder::new();
            rrect(&mut pb, 9.2, 1.6, 13.2, 13.2, 3.2);
            fill(pm, pb, ts, c);
            let mut pb = PathBuilder::new();
            rrect(&mut pb, 10.6, 3.0, 10.4, 10.4, 2.6);
            fill(pm, pb, ts, w);
        }
        Icon::Swords => {
            // two swords crossed mid-blade, points up; the second parted from the first by a gap
            let sword = |deg: f32| -> (PathBuilder, Transform) {
                let mut pb = PathBuilder::new();
                pb.move_to(-1.3, 7.0);
                pb.line_to(-1.3, -6.4);
                pb.line_to(0.0, -9.0);
                pb.line_to(1.3, -6.4);
                pb.line_to(1.3, 7.0);
                pb.close();
                rrect(&mut pb, -3.9, 6.6, 7.8, 2.0, 1.0);
                rrect(&mut pb, -0.95, 8.4, 1.9, 3.6, 0.6);
                rrect(&mut pb, -1.5, 11.6, 3.0, 3.0, 1.5);
                (pb, Transform::from_rotate(deg).post_translate(12.0, 10.2).post_concat(ts))
            };
            let (a, ta) = sword(45.0);
            fill_round(pm, a, 0.6, ta, w);
            let (b, tb) = sword(-45.0);
            if let Some(path) = b.finish() {
                pm.stroke_path(&path, c, &stroke(2.4), tb, None);
                pm.fill_path(&path, w, FillRule::Winding, tb, None);
                pm.stroke_path(&path, w, &stroke(0.6), tb, None);
            }
        }
        Icon::Palette => {
            circle(pm, 12.0, 12.0, 9.6, ts, w);
            circle(pm, 18.6, 17.4, 3.6, ts, c);
            for (x, y) in [(7.0f32, 10.8f32), (10.4, 6.6), (15.4, 7.0), (7.6, 15.8)] {
                circle(pm, x, y, 1.8, ts, c);
            }
        }
        Icon::Sliders => {
            for (y, k) in [(5.6f32, 15.4f32), (12.0, 8.4), (18.4, 13.8)] {
                line(pm, &[(3.0, y), (21.0, y)], 2.0, ts, w);
                circle(pm, k, y, 4.1, ts, c);
                circle(pm, k, y, 2.8, ts, w);
            }
        }
        Icon::Pixels(n) => {
            let n = n.clamp(2, 6) as usize;
            let gap = 1.6 - 0.1 * n as f32;
            let cell = (20.0 + gap) / n as f32;
            let s = cell - gap;
            for j in 0..n {
                for i in 0..n {
                    let mut pb = PathBuilder::new();
                    rrect(&mut pb, 2.0 + i as f32 * cell, 2.0 + j as f32 * cell, s, s, s * 0.22);
                    fill(pm, pb, ts, w);
                }
            }
        }
        Icon::Compass => {
            ring(pm, 12.0, 12.0, 9.2, 1.8, ts, w);
            let mut pb = PathBuilder::new();
            pb.move_to(16.8, 7.2);
            pb.line_to(13.5, 13.5);
            pb.line_to(7.2, 16.8);
            pb.line_to(10.5, 10.5);
            pb.close();
            fill_round(pm, pb, 1.0, ts, w);
            circle(pm, 12.0, 12.0, 1.2, ts, c);
        }
        Icon::Chip => {
            let mut pb = PathBuilder::new();
            rrect(&mut pb, 5.6, 5.6, 12.8, 12.8, 2.4);
            fill(pm, pb, ts, w);
            let mut pb = PathBuilder::new();
            rrect(&mut pb, 9.0, 9.0, 6.0, 6.0, 1.2);
            fill(pm, pb, ts, c);
            for i in 0..3 {
                let p = 8.6 + i as f32 * 3.4;
                line(pm, &[(p, 2.4), (p, 5.2)], 1.5, ts, w);
                line(pm, &[(p, 18.8), (p, 21.6)], 1.5, ts, w);
                line(pm, &[(2.4, p), (5.2, p)], 1.5, ts, w);
                line(pm, &[(18.8, p), (21.6, p)], 1.5, ts, w);
            }
        }
        Icon::Wand => {
            line(pm, &[(4.4, 19.6), (12.6, 11.4)], 2.6, ts, w);
            star4(pm, 16.4, 7.6, 4.6, ts, w);
            star4(pm, 7.0, 6.0, 2.2, ts, w);
            star4(pm, 19.4, 16.0, 1.8, ts, w);
        }
        Icon::Mountain => {
            let mut pb = PathBuilder::new();
            pb.move_to(2.6, 19.6);
            pb.line_to(8.8, 9.8);
            pb.line_to(11.8, 14.0);
            pb.line_to(15.4, 6.4);
            pb.line_to(21.4, 19.6);
            pb.close();
            fill_round(pm, pb, 1.4, ts, w);
            // the snow line on the higher peak
            line(pm, &[(13.0, 11.6), (14.4, 12.6), (15.7, 11.2), (17.2, 12.4)], 1.2, ts, c);
        }
        Icon::Paw => {
            let mut pb = PathBuilder::new();
            pb.move_to(12.0, 11.4);
            pb.cubic_to(15.8, 11.4, 18.8, 15.4, 18.8, 17.9);
            pb.cubic_to(18.8, 20.2, 16.6, 21.0, 15.0, 20.6);
            pb.cubic_to(13.8, 20.3, 13.0, 19.8, 12.0, 19.8);
            pb.cubic_to(11.0, 19.8, 10.2, 20.3, 9.0, 20.6);
            pb.cubic_to(7.4, 21.0, 5.2, 20.2, 5.2, 17.9);
            pb.cubic_to(5.2, 15.4, 8.2, 11.4, 12.0, 11.4);
            pb.close();
            fill(pm, pb, ts, w);
            for (x, y, rx, ry, deg) in
                [(5.0f32, 10.4f32, 2.0f32, 2.6f32, -28.0f32), (9.0, 6.0, 2.1, 2.8, -8.0), (15.0, 6.0, 2.1, 2.8, 8.0), (19.0, 10.4, 2.0, 2.6, 28.0)]
            {
                let mut pb = PathBuilder::new();
                rrect(&mut pb, -rx, -ry, 2.0 * rx, 2.0 * ry, rx);
                fill(pm, pb, Transform::from_rotate(deg).post_translate(x, y).post_concat(ts), w);
            }
        }
        Icon::ForkKnife => {
            for x in [5.2f32, 7.9, 10.6] {
                line(pm, &[(x, 3.0), (x, 8.2)], 1.3, ts, w);
            }
            let mut pb = PathBuilder::new();
            pb.move_to(4.55, 7.4);
            pb.line_to(11.25, 7.4);
            pb.cubic_to(11.25, 10.2, 9.8, 11.6, 7.9, 11.6);
            pb.cubic_to(6.0, 11.6, 4.55, 10.2, 4.55, 7.4);
            pb.close();
            fill(pm, pb, ts, w);
            line(pm, &[(7.9, 11.0), (7.9, 21.0)], 2.1, ts, w);
            let mut pb = PathBuilder::new();
            pb.move_to(15.2, 2.8);
            pb.cubic_to(18.4, 4.6, 19.6, 8.8, 19.2, 13.2);
            pb.line_to(15.2, 13.2);
            pb.close();
            fill_round(pm, pb, 0.8, ts, w);
            line(pm, &[(16.4, 12.6), (16.4, 21.0)], 2.1, ts, w);
        }
        Icon::Shield => {
            let mut pb = PathBuilder::new();
            pb.move_to(12.0, 2.6);
            pb.cubic_to(14.4, 4.2, 17.0, 5.0, 19.8, 5.2);
            pb.line_to(19.8, 11.2);
            pb.cubic_to(19.8, 16.0, 16.6, 19.6, 12.0, 21.6);
            pb.cubic_to(7.4, 19.6, 4.2, 16.0, 4.2, 11.2);
            pb.line_to(4.2, 5.2);
            pb.cubic_to(7.0, 5.0, 9.6, 4.2, 12.0, 2.6);
            pb.close();
            fill_round(pm, pb, 0.8, ts, w);
        }
        Icon::Cart => {
            // a minecart: the tub, its rim, two wheels parted from it by a gap
            let mut pb = PathBuilder::new();
            pb.move_to(3.0, 6.6);
            pb.line_to(21.0, 6.6);
            pb.line_to(18.8, 16.0);
            pb.line_to(5.2, 16.0);
            pb.close();
            fill_round(pm, pb, 1.2, ts, w);
            line(pm, &[(2.0, 9.2), (22.0, 9.2)], 1.1, ts, c);
            for x in [8.2f32, 15.8] {
                circle(pm, x, 19.0, 3.3, ts, c);
                circle(pm, x, 19.0, 2.2, ts, w);
            }
        }
        Icon::Books => {
            // two books standing, a third leaning on them
            for (x, y, h) in [(3.0f32, 6.0f32, 15.0f32), (8.4, 3.6, 17.4)] {
                let mut pb = PathBuilder::new();
                rrect(&mut pb, x, y, 4.4, h, 1.1);
                fill(pm, pb, ts, w);
                line(pm, &[(x + 0.6, y + 3.0), (x + 3.8, y + 3.0)], 1.0, ts, c);
                line(pm, &[(x + 0.6, y + h - 3.4), (x + 3.8, y + h - 3.4)], 1.0, ts, c);
            }
            let lean = Transform::from_rotate(14.0).post_translate(18.6, 21.0).post_concat(ts);
            let mut pb = PathBuilder::new();
            rrect(&mut pb, -4.4, -16.2, 4.4, 16.2, 1.1);
            fill(pm, pb, lean, w);
            line(pm, &[(-3.8, -13.0), (-0.6, -13.0)], 1.0, lean, c);
            line(pm, &[(-3.8, -3.4), (-0.6, -3.4)], 1.0, lean, c);
        }
        Icon::Pause => {
            for x in [5.8f32, 13.8] {
                let mut pb = PathBuilder::new();
                rrect(&mut pb, x, 4.6, 4.4, 14.8, 1.5);
                fill(pm, pb, ts, w);
            }
        }
        Icon::Forward => {
            // two rounded triangles, the second starting at the first's tip
            for x in [2.8f32, 12.0] {
                let mut pb = PathBuilder::new();
                pb.move_to(x, 6.2);
                pb.line_to(x + 8.4, 12.0);
                pb.line_to(x, 17.8);
                pb.close();
                if let Some(path) = pb.finish() {
                    pm.fill_path(&path, w, FillRule::Winding, ts, None);
                    pm.stroke_path(&path, w, &stroke(1.8), ts, None);
                }
            }
        }
        Icon::Lock(open) => {
            let (bx, sx) = if open { (3.0f32, 16.5f32) } else { (5.0, 12.0) };
            let mut pb = PathBuilder::new();
            rrect(&mut pb, bx, 10.4, 14.0, 10.8, 2.4);
            fill(pm, pb, ts, w);
            // the shackle: two legs and the arc over them; open, its right leg ends above the body's top
            let mut pb = PathBuilder::new();
            pb.move_to(sx - 4.0, 10.8);
            pb.line_to(sx - 4.0, 7.6);
            arc(&mut pb, sx, 7.6, 4.0, std::f32::consts::PI, 2.0 * std::f32::consts::PI, false);
            pb.line_to(sx + 4.0, if open { 9.0 } else { 10.8 });
            if let Some(path) = pb.finish() {
                pm.stroke_path(&path, w, &stroke(2.2), ts, None);
            }
        }
        Icon::AlertOctagon => {
            let mut pb = PathBuilder::new();
            for i in 0..8 {
                let a = (22.5 + 45.0 * i as f32).to_radians();
                let (x, y) = (12.0 + 9.2 * a.cos(), 12.0 + 9.2 * a.sin());
                if i == 0 {
                    pb.move_to(x, y);
                } else {
                    pb.line_to(x, y);
                }
            }
            pb.close();
            if let Some(path) = pb.finish() {
                pm.fill_path(&path, w, FillRule::Winding, ts, None);
                pm.stroke_path(&path, w, &stroke(1.8), ts, None);
            }
            line(pm, &[(12.0, 7.0), (12.0, 13.0)], 2.2, ts, c);
            circle(pm, 12.0, 16.6, 1.3, ts, c);
        }
        Icon::Filter => {
            line(pm, &[(4.0, 7.0), (20.0, 7.0)], S, ts, w);
            line(pm, &[(7.0, 12.0), (17.0, 12.0)], S, ts, w);
            line(pm, &[(10.0, 17.0), (14.0, 17.0)], S, ts, w);
        }
    }
    let _ = Rect::from_xywh(0.0, 0.0, 1.0, 1.0);
}

/// Hermite smoothstep (the gear's tooth flanks).
fn smoothstep(e0: f32, e1: f32, x: f32) -> f32 {
    let t = ((x - e0) / (e1 - e0)).clamp(0.0, 1.0);
    t * t * (3.0 - 2.0 * t)
}

/// A four-point star (the sparkle's shape), filled.
fn star4(pm: &mut Pixmap, cx: f32, cy: f32, r: f32, ts: Transform, p: &Paint) {
    let mut pb = PathBuilder::new();
    pb.move_to(cx, cy - r);
    pb.quad_to(cx + r * 0.16, cy - r * 0.16, cx + r, cy);
    pb.quad_to(cx + r * 0.16, cy + r * 0.16, cx, cy + r);
    pb.quad_to(cx - r * 0.16, cy + r * 0.16, cx - r, cy);
    pb.quad_to(cx - r * 0.16, cy - r * 0.16, cx, cy - r);
    pb.close();
    fill(pm, pb, ts, p);
}

/// Fill a path and stroke it `width` wide with the same paint (round joins: soft corners).
fn fill_round(pm: &mut Pixmap, pb: PathBuilder, width: f32, ts: Transform, p: &Paint) {
    if let Some(path) = pb.finish() {
        pm.fill_path(&path, p, FillRule::Winding, ts, None);
        pm.stroke_path(&path, p, &stroke(width), ts, None);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Every icon draws something, and the atlas hands out stable entries.
    #[test]
    fn icons_rasterize() {
        let all = [
            Icon::Play,
            Icon::Puzzle,
            Icon::Person,
            Icon::Gear,
            Icon::ChevronRight,
            Icon::UpDown,
            Icon::Check,
            Icon::Xmark,
            Icon::Folder,
            Icon::Download,
            Icon::Warning,
            Icon::Trash,
            Icon::Stop,
            Icon::Refresh,
            Icon::Doc,
            Icon::Cube,
            Icon::Memory,
            Icon::Display,
            Icon::Terminal,
            Icon::Key,
            Icon::PersonCircle,
            Icon::Sparkles,
            Icon::Search,
            Icon::ClearCircle,
            Icon::Ellipsis,
            Icon::UpdateCircle,
            Icon::SelectRing,
            Icon::SelectedCircle,
            Icon::Undo,
            Icon::Sort,
            Icon::Share,
            Icon::Link,
            Icon::Globe,
            Icon::Server,
            Icon::WindowClose,
            Icon::WindowMinimize,
            Icon::WindowZoom,
            Icon::Power,
            Icon::Plus,
            Icon::Speaker,
            Icon::Bubble,
            Icon::Accessibility,
            Icon::Mouse,
            Icon::People,
            Icon::Snowflake,
            Icon::Hotbar,
            Icon::Toggle,
            Icon::Merge,
            Icon::Blossom,
            Icon::Bolt,
            Icon::XmarkBold,
            Icon::Spinner(0),
            Icon::Spinner(17),
            Icon::Grid,
            Icon::CubeFill,
            Icon::Camera,
            Icon::HalfCircle,
            Icon::MoonStars,
            Icon::Smiley,
            Icon::Laptop,
            Icon::Gauge(0),
            Icon::Gauge(1),
            Icon::Gauge(2),
            Icon::Shapes,
            Icon::Swords,
            Icon::Palette,
            Icon::Sliders,
            Icon::Pixels(3),
            Icon::Pixels(4),
            Icon::Pixels(5),
            Icon::Compass,
            Icon::Chip,
            Icon::Wand,
            Icon::Mountain,
            Icon::Paw,
            Icon::ForkKnife,
            Icon::Shield,
            Icon::Cart,
            Icon::Books,
            Icon::Pause,
            Icon::Forward,
            Icon::Lock(false),
            Icon::Lock(true),
            Icon::AlertOctagon,
            Icon::Filter,
        ];
        // every variant is listed above (a new icon fails to compile here until it is added to the list)
        for icon in all {
            match icon {
                Icon::Play
                | Icon::Puzzle
                | Icon::Person
                | Icon::Gear
                | Icon::ChevronRight
                | Icon::UpDown
                | Icon::Check
                | Icon::Xmark
                | Icon::Folder
                | Icon::Download
                | Icon::Warning
                | Icon::Trash
                | Icon::Stop
                | Icon::Refresh
                | Icon::Doc
                | Icon::Cube
                | Icon::Memory
                | Icon::Display
                | Icon::Terminal
                | Icon::Key
                | Icon::PersonCircle
                | Icon::Sparkles
                | Icon::Search
                | Icon::ClearCircle
                | Icon::Ellipsis
                | Icon::UpdateCircle
                | Icon::SelectRing
                | Icon::SelectedCircle
                | Icon::Undo
                | Icon::Sort
                | Icon::Share
                | Icon::Link
                | Icon::Globe
                | Icon::Server
                | Icon::WindowClose
                | Icon::WindowMinimize
                | Icon::WindowZoom
                | Icon::Power
                | Icon::Plus
                | Icon::Speaker
                | Icon::Bubble
                | Icon::Accessibility
                | Icon::Mouse
                | Icon::People
                | Icon::Snowflake
                | Icon::Hotbar
                | Icon::Toggle
                | Icon::Merge
                | Icon::Blossom
                | Icon::Bolt
                | Icon::XmarkBold
                | Icon::Spinner(_)
                | Icon::Grid
                | Icon::CubeFill
                | Icon::Camera
                | Icon::HalfCircle
                | Icon::MoonStars
                | Icon::Smiley
                | Icon::Laptop
                | Icon::Gauge(_)
                | Icon::Shapes
                | Icon::Swords
                | Icon::Palette
                | Icon::Sliders
                | Icon::Pixels(_)
                | Icon::Compass
                | Icon::Chip
                | Icon::Wand
                | Icon::Mountain
                | Icon::Paw
                | Icon::ForkKnife
                | Icon::Shield
                | Icon::Cart
                | Icon::Books
                | Icon::Pause
                | Icon::Forward
                | Icon::Lock(_)
                | Icon::AlertOctagon
                | Icon::Filter => {}
            }
        }
        let mut atlas = IconAtlas::new();
        for icon in all {
            let e = atlas.get(icon, 48.0);
            let x0 = (e.uv[0] * atlas.width as f32) as u32;
            let y0 = (e.uv[1] * atlas.height as f32) as u32;
            let mut ink = 0u32;
            for y in y0..y0 + e.size {
                for x in x0..x0 + e.size {
                    ink += atlas.data[(y * atlas.width + x) as usize] as u32;
                }
            }
            assert!(ink > 255 * 20, "{icon:?} drew almost nothing");
            let again = atlas.get(icon, 48.2);
            assert_eq!(again.uv, e.uv);
        }
    }

    /// The category tiles' symbols on grey tiles at two sizes (S1MP1E_TEST_OUT=<png>): white glyph, top row 64 px,
    /// bottom row 26 px (the tile's real size at 1x), in the order of `ui::pages::category_look`.
    #[test]
    #[ignore]
    fn category_sheet() {
        let icons = [
            Icon::Gear,
            Icon::Grid,
            Icon::Bolt,
            Icon::Sparkles,
            Icon::Compass,
            Icon::Chip,
            Icon::Wand,
            Icon::Mountain,
            Icon::Paw,
            Icon::Folder,
            Icon::ForkKnife,
            Icon::Shield,
            Icon::Cart,
            Icon::People,
            Icon::Books,
            Icon::CubeFill,
            Icon::Camera,
            Icon::Shapes,
            Icon::Swords,
            Icon::Palette,
            Icon::Sliders,
            Icon::Pixels(3),
            Icon::Pixels(4),
            Icon::Pixels(5),
            Icon::HalfCircle,
            Icon::MoonStars,
            Icon::Smiley,
            Icon::Laptop,
            Icon::Gauge(0),
            Icon::Gauge(1),
            Icon::Gauge(2),
        ];
        let Ok(out) = std::env::var("S1MP1E_TEST_OUT") else { return };
        let (big, small, pad) = (64u32, 26u32, 12u32);
        let cols = icons.len() as u32;
        let (w, h) = (cols * (big + pad) + pad, big + small + pad * 3);
        let mut sheet = Pixmap::new(w, h).unwrap_or_else(|| panic!("pixmap"));
        sheet.fill(tiny_skia::Color::from_rgba8(99, 99, 102, 255));
        for (i, icon) in icons.iter().enumerate() {
            for (size, y) in [(big, pad), (small, pad * 2 + big)] {
                let mut pm = Pixmap::new(size, size).unwrap_or_else(|| panic!("pixmap"));
                draw(*icon, &mut pm, size as f32);
                let x = pad + i as u32 * (big + pad) + (big - size) / 2;
                sheet.draw_pixmap(x as i32, y as i32, pm.as_ref(), &tiny_skia::PixmapPaint::default(), Transform::identity(), None);
            }
        }
        // (the sheet is opaque: premultiplied = straight)
        image::save_buffer(&out, sheet.data(), w, h, image::ColorType::Rgba8).unwrap_or_else(|e| panic!("png: {e}"));
    }
}
