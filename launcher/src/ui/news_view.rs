//! 最近更新, opened (user 2026-12-12: 「能不能按下後打開到全屏/完整介紹」): a tap on the widget stack opens every entry
//! written out in full, the way iOS opens a widget's app — the app grows out of the widget to the whole screen and
//! shrinks back into it when it is closed. Esc or the close button closes it; the wheel scrolls it.
//!
//! The zoom is SpringBoard's (iOS lab rW6: SBFluidSwitcherAnimationSettings dumped; rW7: every frame of two launches
//! from the home screen). One progress drives the app's container — its scale (icon width / screen width → 1), its
//! layout (a square of the screen's width → the screen) and its position (icon centre → screen centre): in the frames
//! they move in lockstep. The progress runs on _genieFullScreen…ZoomUpSettings (damping 1, response 0.24: 1 % rms on
//! the frames; not _zoomUpSettings, 0.336, which is 5 %), and back down on _iconZoomDownSettings (damping 1, 0.336) when
//! it is closed other than by the home gesture. The app's own corner (in its unscaled space) leaves the icon's for the
//! screen's _genieCornerRadiusToAppResetDelay (0.06 s) after the start, so the visible corner first grows with the
//! scale, then settles; the app's content covers the icon within ~30 ms at 10–40 % of the progress. Behind it the home
//! screen is dimmed by _dimmingAlphaInApplication (0.5). Not ported: the home screen's own shrink to 0.88 (the
//! launcher's page has no layer apart from its background) and its blur (it would blur the card too here), and the
//! corner's early rise in the frames (its spring is not read: it is taken as the zoom's).

use super::icons::Icon;
use super::style::{self, font, list};
use super::{label, Hit, Key, Layer, Painter, Scroll};
use crate::core::NewsItem;
use crate::scene::{Align, Weight};

/// _genieFullScreen…ZoomUpSettings and _iconZoomDownSettings (response, damping).
pub const OPEN: (f32, f32) = (0.24, 1.0);
pub const CLOSE: (f32, f32) = (0.336, 1.0);
/// _genieCornerRadiusToAppResetDelay
pub const CORNER_DELAY: f32 = 0.06;
/// _dimmingAlphaInApplication
const DIM_IN_APP: f32 = 0.5;
/// The app's content over the icon, by zoom progress (rW7: 0 at 8 %, 0.05 at 15 %, 1 at 39 %).
const COVER: (f32, f32) = (0.1, 0.39);
/// The window's own corner (Windows 10 draws square windows).
const WINDOW_CORNER: f32 = 0.0;

/// iOS's navigation bar (read: UINavigationBar 54 tall, symbol items 44 × 44 glass circles): here on the window's top
/// row (chrome::ROW_CY, the window controls' line), the ✕ at its right end (user 2026-12-12: 「✕應該在右上角而且要是液態
/// 玻璃」), the inline title in its middle.
const NAV_TOP: f32 = super::chrome::ROW_CY - NAV_H * 0.5;
const NAV_H: f32 = 54.0;
const BAR_ITEM: f32 = 44.0;
/// the ✕ as far from the top as from the side (user: 「✕上下距離要和左右一樣」), on the window's top row
const BAR_EDGE: f32 = super::chrome::ROW_EDGE;
/// The large title under the bar (NavigationBarLargeTitleView, 52 tall: the 31 pt title, 37 tall, in its middle).
const TITLE_Y: f32 = NAV_TOP + NAV_H + (52.0 - TITLE_H) * 0.5;
const TITLE_H: f32 = 37.0;
/// The scroll edge under the bar (ScrollEdgeEffectView: 168 from the screen's top on a 59 pt status bar, solid to the
/// bar's bottom, fading out below it).
const EDGE_END: f32 = NAV_TOP + 168.0 - 59.0;
/// From the large title to the first entry.
const FIRST_GAP: f32 = 20.0;
/// The entries as an inset grouped list in iOS's own colours for one (user: 「底色應該是灰色 你自己看看ios裡面檔案的配色」;
/// Files' Browse and Clock's Add Alarm sheet, read in rW8 / rW9: a black page — light: the grouped grey — with #1C1C1E
/// cards — light: white —, Palette::cell) and the launcher's read list values (rK1): each entry a section — its date and
/// tags as the section header (30.67 tall, the text 16 pt in and 8.67 down, 17.33 below the card before) over its card
/// (continuous corners 26): the symbol where a Settings row keeps its icon (12 pt in, 29 wide, on the title's first
/// line), the title (Emphasized Title 2 at xSmall: 19 pt bold on 23 pt lines) and the paragraphs (Body 14 on
/// OnBoardingKit's 18 pt lines, rA1) 52.67 pt in, 16 pt margins.
const HEADER: f32 = list::HEADER;
const HEADER_TEXT_Y: f32 = list::HEADER_TEXT_Y;
const HEADER_GAP: f32 = list::HEADER_GAP;
const PAD: f32 = list::TEXT_X;
const ICON_X: f32 = list::ICON_X;
const ICON_W: f32 = list::ICON;
const TEXT_X: f32 = list::ICON_TEXT_X;
const ICON_SIZE: f32 = 22.0;
const TAG_H: f32 = 20.0;
const TAG_PAD: f32 = 8.0;
const TITLE_SIZE: f32 = 19.0;
const TITLE_LINE: f32 = 23.0;
const TITLE_GAP: f32 = 6.0;
/// iOS's dark colours on a presented sheet (rW9, Clock's Add Alarm as drawn: page 28 28 30, cells 44 44 46 — the
/// elevated levels; the rW6 colour dump's secondarySystemBackground and tertiarySystemBackground).
const PAGE_DARK: [f32; 4] = [0.1098, 0.1098, 0.1177, 1.0];
const CARD_DARK: [f32; 4] = [0.1726, 0.1726, 0.1804, 1.0];
const BODY_LINE: f32 = 18.0;
const PARA_GAP: f32 = 8.0;
/// The widest column (the launcher's pages: `page_head`).
const COLUMN: f32 = 640.0;

pub struct NewsOpen {
    /// the entry the widget showed when it was tapped: the page opens scrolled to it
    pub entry: usize,
    /// the widget's box (pt) the page grows out of and shrinks back into
    pub from: [f32; 4],
    pub closing: bool,
    pub scroll: Scroll,
    /// the scroll has been put on the tapped entry (once the layout is known)
    placed: bool,
    /// the entries laid out for a column width
    layout: Option<(f32, Layout)>,
}

impl NewsOpen {
    pub fn new(entry: usize, from: [f32; 4]) -> NewsOpen {
        NewsOpen { entry, from, closing: false, scroll: Scroll { target: 0.0, value: 0.0, max: 0.0 }, placed: false, layout: None }
    }
}

struct Entry {
    /// top of the entry (its section header), from the top of the page's content; its card's height under the header
    top: f32,
    card_h: f32,
    icon: Icon,
    color: String,
    date: String,
    tags: Vec<String>,
    title: Vec<String>,
    paras: Vec<Vec<String>>,
}

struct Layout {
    entries: Vec<Entry>,
    /// from the top of the page to the end of the last entry
    height: f32,
}

/// "2026-12-11" → "12月11日".
pub fn date_label(date: &str) -> String {
    let mut it = date.split('-').skip(1).filter_map(|x| x.parse::<u32>().ok());
    match (it.next(), it.next()) {
        (Some(m), Some(d)) => format!("{m}月{d}日"),
        _ => date.to_string(),
    }
}

/// Characters that never start a line (they pull the character before them down) and that never end one.
fn closing_punct(c: char) -> bool {
    "，。、；：！？）」』》〉】,.;:!?)%…—".contains(c)
}
fn opening_punct(c: char) -> bool {
    "（「『《〈【(".contains(c)
}

/// `text` broken into lines at most `maxw` wide, measured by `width`: CJK breaks between any two characters, a run of
/// Latin letters and digits stays whole (unless it alone is wider than a line), closing punctuation never starts a line
/// and opening punctuation never ends one.
fn wrap_with(text: &str, maxw: f32, width: &mut dyn FnMut(&str) -> f32) -> Vec<String> {
    // units: a Latin word with the spaces after it, or one other character
    let mut units: Vec<String> = Vec::new();
    let mut word = String::new();
    for c in text.chars() {
        // Latin runs (letters, digits, "0.9.3", "26.4") stay whole
        if c.is_ascii() && !c.is_ascii_whitespace() {
            word.push(c);
            continue;
        }
        if c == ' ' {
            word.push(c);
            units.push(std::mem::take(&mut word));
            continue;
        }
        if !word.is_empty() {
            units.push(std::mem::take(&mut word));
        }
        units.push(c.to_string());
    }
    if !word.is_empty() {
        units.push(word);
    }
    let mut lines: Vec<Vec<String>> = vec![Vec::new()];
    let mut w = 0.0f32;
    for u in units {
        let uw = width(u.trim_end());
        let Some(cur) = lines.last_mut() else { break };
        if !cur.is_empty() && w + uw > maxw {
            let first = u.chars().next().unwrap_or(' ');
            let mut carry: Vec<String> = Vec::new();
            // keep closing punctuation off the new line's start, opening punctuation off this line's end
            if closing_punct(first) && cur.len() > 1 {
                carry.extend(cur.pop());
            }
            while cur.len() > 1 && cur.last().and_then(|x| x.chars().next()).is_some_and(opening_punct) {
                let Some(x) = cur.pop() else { break };
                carry.insert(0, x);
            }
            let mut next = carry;
            w = next.iter().map(|x| width(x)).sum::<f32>() + width(&u);
            next.push(u);
            lines.push(next);
            continue;
        }
        w += width(&u);
        cur.push(u);
    }
    lines.into_iter().map(|l| l.concat().trim_end().to_string()).filter(|l| !l.is_empty()).collect()
}

fn wrap(p: &mut Painter, text: &str, size: f32, weight: Weight, maxw: f32) -> Vec<String> {
    let mut cache: std::collections::HashMap<String, f32> = std::collections::HashMap::new();
    let mut width = |s: &str| -> f32 {
        if let Some(w) = cache.get(s) {
            return *w;
        }
        let w = p.measure(s, size, weight);
        cache.insert(s.to_string(), w);
        w
    };
    wrap_with(text, maxw, &mut width)
}

fn lay_out(p: &mut Painter, items: &[NewsItem], cw: f32) -> Layout {
    let mut y = TITLE_Y + TITLE_H + FIRST_GAP;
    let mut entries = Vec::new();
    let tw = cw - TEXT_X - PAD;
    for (i, it) in items.iter().enumerate() {
        if i > 0 {
            y += HEADER_GAP;
        }
        let top = y;
        let title = wrap(p, &it.title, TITLE_SIZE, Weight::Bold, tw);
        let texts: Vec<&str> = if it.detail.is_empty() { vec![it.body.as_str()] } else { it.detail.iter().map(String::as_str).collect() };
        let paras: Vec<Vec<String>> = texts.iter().filter(|t| !t.trim().is_empty()).map(|t| wrap(p, t, font::BODY, Weight::Regular, tw)).collect();
        let mut card_h = PAD + title.len() as f32 * TITLE_LINE + TITLE_GAP;
        for (k, para) in paras.iter().enumerate() {
            if k > 0 {
                card_h += PARA_GAP;
            }
            card_h += para.len() as f32 * BODY_LINE;
        }
        card_h += PAD;
        y = top + HEADER + card_h;
        entries.push(Entry {
            top,
            card_h,
            icon: entry_icon(&it.icon),
            color: it.color.clone(),
            date: date_label(&it.date),
            tags: it.tags.clone(),
            title,
            paras,
        });
    }
    Layout { entries, height: y }
}

/// Where the page's content goes on screen: content point (x, y) → `origin + (x, y) · k`, cut to `clip`.
#[derive(Clone, Copy)]
pub struct Place {
    pub origin: [f32; 2],
    pub k: f32,
    pub clip: [f32; 4],
    pub alpha: f32,
}

impl Place {
    fn at(&self, x: f32, y: f32) -> [f32; 2] {
        [self.origin[0] + x * self.k, self.origin[1] + y * self.k]
    }
    fn rect(&self, r: [f32; 4]) -> [f32; 4] {
        let o = self.at(r[0], r[1]);
        [o[0], o[1], r[2] * self.k, r[3] * self.k]
    }
    /// A rounded box `r` (content space) on screen, cut to the clip: a corner the cut goes through turns square.
    fn card(&self, p: &mut Painter, layer: Layer, r: [f32; 4], radius: f32, color: [f32; 4]) {
        let b = self.rect(r);
        let c = self.clip;
        let (x0, y0) = (b[0].max(c[0]), b[1].max(c[1]));
        let (x1, y1) = ((b[0] + b[2]).min(c[0] + c[2]), (b[1] + b[3]).min(c[1] + c[3]));
        if x1 - x0 < 0.5 || y1 - y0 < 0.5 {
            return;
        }
        let rad = radius * self.k;
        let (cl, ct, cr, cb) = (x0 > b[0] + 0.01, y0 > b[1] + 0.01, x1 < b[0] + b[2] - 0.01, y1 < b[1] + b[3] - 0.01);
        let corner = |a: bool, b: bool| if a || b { 0.0 } else { rad };
        // radii: top left, top right, bottom right, bottom left
        let radii = [corner(ct, cl), corner(ct, cr), corner(cb, cr), corner(cb, cl)];
        p.rect(layer, [x0, y0, x1 - x0, y1 - y0], radii, style::with_alpha(color, color[3] * self.alpha));
    }

    #[allow(clippy::too_many_arguments)]
    fn text(&self, p: &mut Painter, layer: Layer, s: &str, x: f32, y: f32, size: f32, line: f32, weight: Weight, color: [f32; 4], align: Align) {
        let o = self.at(x, y);
        let mut t = label(s, o[0], o[1], size * self.k, weight, style::with_alpha(color, color[3] * self.alpha), align);
        t.line_height = line * self.k;
        t.clip = Some(self.clip);
        p.text(layer, t);
    }
}

impl NewsOpen {
    /// The page's column for a window `w` wide: (x, width).
    pub fn column(w: f32) -> (f32, f32) {
        let cw = (w - 48.0).min(COLUMN);
        ((w - cw) * 0.5, cw)
    }

    /// Lays the entries out for the window (again when its width changed) and, the first time, scrolls to the entry
    /// the widget showed.
    pub fn prepare(&mut self, p: &mut Painter, items: &[NewsItem], size: [f32; 2]) {
        let (_, cw) = Self::column(size[0]);
        if self.layout.as_ref().is_none_or(|(w, _)| (*w - cw).abs() > 0.5) {
            self.layout = Some((cw, lay_out(p, items, cw)));
        }
        let Some((_, l)) = &self.layout else { return };
        self.scroll.max = (l.height + 48.0 - size[1]).max(0.0);
        if !self.placed {
            self.placed = true;
            // the first entry shows under the large title; a later one where the scroll edge under the bar has faded
            // out (the large title scrolled away), so its title is sharp
            let to = match l.entries.get(self.entry) {
                Some(e) if self.entry > 0 => e.top - (EDGE_END - 8.0),
                _ => 0.0,
            };
            self.scroll.target = to.clamp(0.0, self.scroll.max);
            self.scroll.value = self.scroll.target;
        }
        self.scroll.target = self.scroll.target.clamp(0.0, self.scroll.max);
        self.scroll.value = self.scroll.value.clamp(0.0, self.scroll.max);
    }

    /// Draws the page's content (title, entries) through `place`, scrolled; `w` is the window's width.
    pub fn draw_content(&self, p: &mut Painter, pal: &style::Palette, place: &Place, w: f32, h: f32) {
        let Some((_, l)) = &self.layout else { return };
        let (x, cw) = Self::column(w);
        let s = self.scroll.value;
        let layer = Layer::Content;
        // the large title scrolls with the page
        place.text(p, layer, "最近更新", x, TITLE_Y - s, font::LARGE_TITLE, TITLE_H, Weight::Bold, pal.label, Align::Left);
        for e in &l.entries {
            let y0 = e.top - s;
            if y0 > h + 40.0 {
                break;
            }
            let card_y = y0 + HEADER;
            if card_y + e.card_h < -40.0 {
                continue;
            }
            // the section header: the date, then the tags as small capsules after it
            let hy = y0 + HEADER_TEXT_Y;
            let date_w = p.measure(&e.date, font::BODY, Weight::Bold);
            place.text(p, layer, &e.date, x + PAD, hy, font::BODY, font::BODY_LINE, Weight::Bold, pal.secondary, Align::Left);
            let mut tx = x + PAD + date_w + 10.0;
            let ty = hy + font::BODY_LINE * 0.5 - TAG_H * 0.5;
            for t in &e.tags {
                let tag_w = p.measure(t, font::FOOTNOTE, Weight::Medium) + TAG_PAD * 2.0;
                if tx + tag_w > x + cw - PAD {
                    break;
                }
                place.card(p, layer, [tx, ty, tag_w, TAG_H], TAG_H * 0.5, pal.fill);
                place.text(
                    p,
                    layer,
                    t,
                    tx + tag_w * 0.5,
                    ty + (TAG_H - font::FOOTNOTE_LINE) * 0.5,
                    font::FOOTNOTE,
                    font::FOOTNOTE_LINE,
                    Weight::Medium,
                    pal.secondary,
                    Align::Center,
                );
                tx += tag_w + 6.0;
            }
            // the card (on the sheet's grey: tertiarySystemBackground, rW9 drew 44 44 46; light: white)
            place.card(p, layer, [x, card_y, cw, e.card_h], list::RADIUS, if pal.light { pal.cell } else { CARD_DARK });
            // its symbol, in its colour, on the title's first line
            let c = place.at(x + ICON_X + ICON_W * 0.5, card_y + PAD + TITLE_LINE * 0.5);
            let ink = entry_color(&e.color, pal.light);
            p.icon_clipped(layer, e.icon, c, ICON_SIZE * place.k, style::with_alpha(ink, place.alpha), place.clip);
            let mut y = card_y + PAD;
            for line in &e.title {
                place.text(p, layer, line, x + TEXT_X, y, TITLE_SIZE, TITLE_LINE, Weight::Bold, pal.label, Align::Left);
                y += TITLE_LINE;
            }
            y += TITLE_GAP;
            for (k, para) in e.paras.iter().enumerate() {
                if k > 0 {
                    y += PARA_GAP;
                }
                for line in para {
                    if y + BODY_LINE >= -40.0 && y <= h + 40.0 {
                        place.text(p, layer, line, x + TEXT_X, y, font::BODY, BODY_LINE, Weight::Regular, pal.label, Align::Left);
                    }
                    y += BODY_LINE;
                }
            }
        }
    }

    /// The inline title over the scrolled page (iOS's large title collapsing into the navigation bar as it slides
    /// under it), 0 … 1.
    pub fn inline_title(&self) -> f32 {
        let under = self.scroll.value - (TITLE_Y - (NAV_TOP + NAV_H));
        ((under - TITLE_H * 0.5) / 14.0).clamp(0.0, 1.0)
    }
}

/// The symbol an entry's `icon` names: 最近更新's own, or one of the launcher's (unknown names: sparkles).
pub fn entry_icon(name: &str) -> Icon {
    match name {
        "hotbar" => Icon::Hotbar,
        "toggle" => Icon::Toggle,
        "merge" => Icon::Merge,
        "blossom" => Icon::Blossom,
        "bolt" => Icon::Bolt,
        "snowflake" => Icon::Snowflake,
        "people" => Icon::People,
        "play" => Icon::Play,
        "puzzle" => Icon::Puzzle,
        "gear" => Icon::Gear,
        "globe" => Icon::Globe,
        "server" => Icon::Server,
        "display" => Icon::Display,
        "key" => Icon::Key,
        "download" => Icon::Download,
        "cube" => Icon::Cube,
        "palette" => Icon::Palette,
        _ => Icon::Sparkles,
    }
}

/// iOS 26's system colours by name, dark and light (read in iOS lab rW6: the probe's UIColor dump); unknown: blue.
pub fn entry_color(name: &str, light: bool) -> [f32; 4] {
    let (dark, lite): ([f32; 3], [f32; 3]) = match name {
        "red" => ([1.0, 0.2588, 0.2706], [1.0, 0.2196, 0.2353]),
        "orange" => ([1.0, 0.5726, 0.1882], [1.0, 0.5529, 0.1569]),
        "yellow" => ([1.0, 0.8392, 0.0], [1.0, 0.8, 0.0]),
        "green" => ([0.1882, 0.8196, 0.3451], [0.2039, 0.7804, 0.349]),
        "mint" => ([0.0, 0.8549, 0.7647], [0.0, 0.7843, 0.702]),
        "teal" => ([0.0, 0.8235, 0.8784], [0.0, 0.7647, 0.8157]),
        "cyan" => ([0.2353, 0.8275, 0.9961], [0.0, 0.7529, 0.9098]),
        "indigo" => ([0.4274, 0.4863, 1.0], [0.3804, 0.3333, 0.9608]),
        "purple" => ([0.8588, 0.2039, 0.949], [0.7961, 0.1882, 0.8784]),
        "pink" => ([1.0, 0.2157, 0.3725], [1.0, 0.1765, 0.3333]),
        "brown" => ([0.7177, 0.5412, 0.4], [0.6745, 0.498, 0.3686]),
        "gray" => ([0.5569, 0.5569, 0.5765], [0.5569, 0.5569, 0.5765]),
        _ => ([0.0, 0.5686, 1.0], [0.0, 0.5333, 1.0]),
    };
    let c = if light { lite } else { dark };
    [c[0], c[1], c[2], 1.0]
}

/// The ✕: the navigation bar's trailing item, in a window `w` wide.
pub fn close_rect(w: f32) -> [f32; 4] {
    [w - BAR_EDGE - BAR_ITEM, NAV_TOP + (NAV_H - BAR_ITEM) * 0.5, BAR_ITEM, BAR_ITEM]
}

/// The hit while it is open: the whole window (nothing under it takes a click; the close button adds its own).
pub fn hits(p: &mut Painter, w: f32, h: f32, _closable: bool) {
    p.hit(Hit::NewsView, [0.0, 0.0, w, h]);
}

/// The zoom at progress `z` (0 in the widget `from`, 1 the window) and corner progress `q`: the card's box, its corner,
/// and its content's scale (the window's content is laid out full size, scaled by it about the card's centre).
pub fn zoom_at(z: f32, q: f32, from: [f32; 4], w: f32, h: f32) -> ([f32; 4], f32, f32) {
    let l = |a: f32, b: f32, t: f32| a + (b - a) * t;
    // SpringBoard starts from a square of the screen's width, scaled to the icon: the window's short side here
    let side = w.min(h);
    let s0 = from[2] / side;
    let s = l(s0, 1.0, z);
    let (bw, bh) = (l(side, w, z), l(side * from[3] / from[2], h, z));
    let c = [l(from[0] + from[2] * 0.5, w * 0.5, z), l(from[1] + from[3] * 0.5, h * 0.5, z)];
    let card = [c[0] - bw * s * 0.5, c[1] - bh * s * 0.5, bw * s, bh * s];
    // the corner in the unscaled space: the widget's, then the window's
    let r = l(super::stack::CORNER / s0, WINDOW_CORNER, q.clamp(0.0, 1.0)) * s;
    (card, r.max(0.0).min(card[2].min(card[3]) * 0.5), s)
}

fn smooth(a: f32, b: f32, x: f32) -> f32 {
    let t = ((x - a) / (b - a)).clamp(0.0, 1.0);
    t * t * (3.0 - 2.0 * t)
}

impl super::Ui {
    /// 最近更新 opened: the page under it dims, and the card grows out of the widget to the whole window — or, closing,
    /// back into it — with the page's content scaled inside it and the widget's own face fading out over it.
    pub(super) fn draw_news(&mut self, p: &mut Painter) {
        let Some(mut n) = self.news_open.take() else { return };
        let [w, h] = self.size;
        let pal = self.pal;
        let z = if n.closing { self.anim(Key::NewsZoom, 0.0, CLOSE) } else { self.anim(Key::NewsZoom, 1.0, OPEN) };
        let q = if n.closing { self.anim(Key::NewsCorner, 0.0, CLOSE) } else { self.val(Key::NewsCorner, 0.0) };
        if n.closing && z < 0.002 && self.anims.get(&Key::NewsZoom).is_none_or(|s| s.settled(1e-3)) {
            // back in the widget: the stack shows again
            self.anims.remove(&Key::NewsZoom);
            self.anims.remove(&Key::NewsCorner);
            return;
        }
        n.prepare(p, &self.snap.news, self.size);
        let zc = z.clamp(0.0, 1.0);
        // the page under it, dimmed as iOS's home screen behind an open app
        p.rect(Layer::Content, [0.0, 0.0, w, h], [0.0; 4], [0.0, 0.0, 0.0, DIM_IN_APP * zc]);
        // the card: the widget's background until the page's content covers it
        let (card, corner, k) = zoom_at(z, q, n.from, w, h);
        let widget_bg = if pal.light { [1.0, 1.0, 1.0, 1.0] } else { super::stack::BACKGROUND };
        // the page under the cards, as iOS draws a presented sheet (rW9, Clock's Add Alarm: 28 28 30 — the elevated
        // systemBackground, = the widget's own background, so the zoom keeps its colour; light: the grouped grey)
        let page_bg = if pal.light { [0.949, 0.949, 0.9686, 1.0] } else { PAGE_DARK };
        let cover = smooth(COVER.0, COVER.1, zc);
        let face = 1.0 - cover;
        p.rect(Layer::Content, card, [corner; 4], style::mix(widget_bg, page_bg, cover));
        // the page's content, laid out for the window and scaled about the card's centre
        let cx = card[0] + card[2] * 0.5;
        let cy = card[1] + card[3] * 0.5;
        let place = Place { origin: [cx - w * k * 0.5, cy - h * k * 0.5], k, clip: card, alpha: cover };
        if place.alpha > 0.002 {
            n.draw_content(p, &pal, &place, w, h);
        }
        // the widget's own face, growing with the card and fading
        if face > 0.002 {
            if let Some(item) = self.snap.news.get(n.entry) {
                // the widget is square, the card turns into the window's shape: the face keeps to the square it fits
                let s = card[2].min(card[3]) / super::stack::SIZE[0];
                super::pages::news_page(p, Layer::Content, &pal, item, [card[0], card[1], super::stack::SIZE[0] * s, super::stack::SIZE[1] * s], s, card, face);
            }
        }
        // open: the inline title once the large one has scrolled away, and the close button
        let shown = if n.closing { 0.0 } else { smooth(0.85, 1.0, zc) };
        let a = n.inline_title() * shown;
        if a > 0.002 {
            // iOS's scroll edge under the navigation bar: the page's own content blurred, then the inline title sharp,
            // in the bar's middle (Headline 17)
            p.frost(NAV_TOP + NAV_H, EDGE_END, a, if pal.light { -0.45 } else { 0.35 });
            let ty = NAV_TOP + NAV_H * 0.5 - 10.0;
            p.text(Layer::Top, label("最近更新", w * 0.5, ty, font::TITLE3, Weight::Semibold, style::with_alpha(pal.label, a), Align::Center));
        }
        hits(p, w, h, false);
        // the ✕: liquid glass over the page's own background (its luma)
        self.close_button(p, Hit::NewsClose, close_rect(w), if pal.light { 0.95 } else { PAGE_DARK[0] }, shown);
        self.news_open = Some(n);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// every character 10 wide, a space 4
    fn w10(s: &str) -> f32 {
        s.chars().map(|c| if c == ' ' { 4.0 } else { 10.0 }).sum()
    }

    #[test]
    fn chinese_breaks_anywhere_but_punctuation_never_starts_a_line() {
        let mut w = w10;
        // 10 characters per line: the 11th is a comma, so the 10th comes down with it
        let lines = wrap_with("一二三四五六七八九十，十一", 100.0, &mut w);
        assert_eq!(lines, vec!["一二三四五六七八九".to_string(), "十，十一".to_string()]);
        // an opening bracket never ends a line
        let lines = wrap_with("一二三四五六七八九「十」", 100.0, &mut w);
        assert_eq!(lines[0], "一二三四五六七八九");
        assert!(lines[1].starts_with('「'));
    }

    #[test]
    fn latin_words_stay_whole() {
        let mut w = w10;
        let lines = wrap_with("一二三四五六 Sodium 0.9.3", 100.0, &mut w);
        assert_eq!(lines, vec!["一二三四五六".to_string(), "Sodium".to_string(), "0.9.3".to_string()]);
        assert!(lines.iter().all(|l| w10(l) <= 100.0));
    }

    /// The zoom starts as the widget (its corner) and ends as the window (square), passing through rounder corners.
    #[test]
    fn the_zoom_runs_from_the_widget_to_the_window() {
        let from = [32.0, 80.0, super::super::stack::SIZE[0], super::super::stack::SIZE[1]];
        let (w, h) = (1180.0, 760.0);
        let (c0, r0, _) = zoom_at(0.0, 0.0, from, w, h);
        for i in 0..4 {
            assert!((c0[i] - from[i]).abs() < 1e-3, "{c0:?}");
        }
        assert!((r0 - super::super::stack::CORNER).abs() < 1e-3);
        let (c1, r1, k1) = zoom_at(1.0, 1.0, from, w, h);
        assert!(c1.iter().zip([0.0, 0.0, w, h]).all(|(a, b)| (a - b).abs() < 1e-3), "{c1:?}");
        assert!(r1.abs() < 1e-3 && (k1 - 1.0).abs() < 1e-6);
        // half way, the corner (still mostly the widget's, unscaled) has grown with the card
        let (_, rm, _) = zoom_at(0.5, 0.3, from, w, h);
        assert!(rm > r0, "{rm}");
    }

    #[test]
    fn dates_read_as_month_and_day() {
        assert_eq!(date_label("2026-12-04"), "12月4日");
        assert_eq!(date_label("bad"), "bad");
    }
}
