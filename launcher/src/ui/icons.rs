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
            circle(pm, 12.0, 12.0, 6.9, ts, w);
            for i in 0..8 {
                let a = i as f32 * std::f32::consts::FRAC_PI_4;
                let mut pb = PathBuilder::new();
                rrect(&mut pb, -1.9, -10.3, 3.8, 5.0, 1.2);
                let rot = Transform::from_rotate_at(a.to_degrees(), 0.0, 0.0).post_translate(12.0, 12.0).post_concat(ts);
                fill(pm, pb, rot, w);
            }
            circle(pm, 12.0, 12.0, 2.9, ts, c);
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
    }
    let _ = Rect::from_xywh(0.0, 0.0, 1.0, 1.0);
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
                | Icon::WindowZoom => {}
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
}
