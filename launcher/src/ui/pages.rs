//! The four pages, the popup menu, sheets and notices. Layout follows iOS Settings (inset grouped lists, values read
//! from the user's iOS, see style.rs) on a centred column; the Play page is the launcher's own.

use super::icons::Icon;
use super::style::{self, font, list, spring};
use super::*;
use crate::core::{AccountKind, AfterLaunch, GameState, GraphicsApi, JavaChoice, Level, ModSource, Place, Stage};
use crate::glass::{Material, Shape};

/// One list row.
pub struct Row {
    pub icon: Option<(Icon, [f32; 4])>,
    pub title: String,
    pub subtitle: Option<(String, [f32; 4])>,
    pub acc: Acc,
    pub hit: Option<Hit>,
    /// a picture in place of the icon tile (mod / project icon); the tile shows until it is loaded
    pub picture: Option<crate::core::IconSrc>,
    /// greyed out: nothing to do now (no hit, no highlight)
    pub disabled: bool,
}

pub enum Acc {
    None,
    Chevron,
    Switch(Hit, bool),
    Value(String),
    ValueChevron(String),
    Menu(String),
    /// the App Store's get button: "取得" (a capsule), a percentage (a progress ring) or plain text ("已安裝")
    Get(String, Hit),
}

impl Row {
    pub fn new(title: impl Into<String>) -> Self {
        Row { icon: None, title: title.into(), subtitle: None, acc: Acc::None, hit: None, picture: None, disabled: false }
    }
    fn icon(mut self, i: Icon, tile: [f32; 4]) -> Self {
        self.icon = Some((i, tile));
        self
    }
    fn acc(mut self, a: Acc) -> Self {
        self.acc = a;
        self
    }
    fn hit(mut self, h: Hit) -> Self {
        self.hit = Some(h);
        self
    }
    fn sub(mut self, s: impl Into<String>, c: [f32; 4]) -> Self {
        self.subtitle = Some((s.into(), c));
        self
    }
    fn picture(mut self, src: Option<crate::core::IconSrc>) -> Self {
        self.picture = src;
        self
    }
    fn disabled(mut self, d: bool) -> Self {
        self.disabled = d;
        self
    }
}

/// Icon tile colours (system colours, dark).
const TILE_BLUE: [f32; 4] = [0.039, 0.518, 1.0, 1.0];
const TILE_GRAY: [f32; 4] = [0.557, 0.557, 0.576, 1.0];
const TILE_GREEN: [f32; 4] = [0.188, 0.82, 0.345, 1.0];
const TILE_ORANGE: [f32; 4] = [1.0, 0.624, 0.039, 1.0];
const TILE_INDIGO: [f32; 4] = [0.369, 0.361, 0.902, 1.0];
const TILE_RED: [f32; 4] = [1.0, 0.271, 0.227, 1.0];
const TILE_TEAL: [f32; 4] = [0.251, 0.784, 0.878, 1.0];

/// A sheet's button: its text, colour, and whether it is the primary (bold) one.
type SheetButton = (String, [f32; 4], bool);
/// A detail sheet: title, body, buttons.
type SheetContent = (String, String, Vec<SheetButton>);

/// A status card at the top of 已安裝 (mods with problems, mods to update).
struct StatusCard<'a> {
    icon: Icon,
    color: [f32; 4],
    title: String,
    /// the second line (left out when empty: the title is centred)
    detail: String,
    /// a capsule button instead of the chevron
    button: Option<&'a str>,
    hit: Hit,
}

/// A tool in 已安裝's grid, drawn like a Home Screen app icon.
struct Tool {
    icon: Icon,
    color: [f32; 4],
    name: &'static str,
    /// a count, as an app icon's badge
    badge: Option<String>,
    hit: Hit,
}

/// Space the floating tab bar takes at the bottom (21 + 62 + 16).
const BOTTOM: f32 = 99.0;

/// 帳號's vertical account bar: on the window controls' left edge, below their row. Every 36 pt face has the same 10 pt
/// round it — to the bar's sides, to the next face, to the bar's ends — so the bar is 56 wide, the faces 46 apart and
/// the ends 5 pt beyond the first and last item; the selection circle (48: the bottom bar's capsule, inset 4) then
/// keeps 4 pt on every side and sits concentric with the bar's rounded ends, as the bottom bar's does with its ends.
const ACCOUNT_BAR_X: f32 = super::chrome::ROW_EDGE;
const ACCOUNT_BAR_Y: f32 = 84.0;
const ACCOUNT_BAR_W: f32 = 56.0;
const ACCOUNT_AVATAR: f32 = 36.0;
const ACCOUNT_GAP: f32 = (ACCOUNT_BAR_W - ACCOUNT_AVATAR) * 0.5;
const ACCOUNT_ITEM: f32 = ACCOUNT_AVATAR + ACCOUNT_GAP;
const ACCOUNT_BAR_PAD: f32 = ACCOUNT_GAP * 0.5;
/// The selection's resting circle: inset 4 from the bar's sides, as the bottom bar's capsule is from its platter.
const ACCOUNT_SELECTION: f32 = ACCOUNT_BAR_W - 8.0;
const TOP: f32 = 28.0;

/// The version the home page's update card offers, and its new content (the game's own zh_TW names).
const PROMO_VERSION: &str = "26.4";
const PROMO_NEWS: &str = "寒冰洞窟、凍屍、冰錐與冰晶、冰凍效果";

fn gb(mb: u32) -> String {
    let g = mb as f32 / 1024.0;
    if (g - g.round()).abs() < 0.05 {
        format!("{} GB", g.round() as u32)
    } else {
        format!("{g:.1} GB")
    }
}

fn stage_name(s: Stage) -> &'static str {
    match s {
        Stage::Metadata => "讀取版本資料",
        Stage::Java => "準備 Java",
        Stage::Libraries => "下載函式庫",
        Stage::Assets => "下載資源",
        Stage::Loader => "安裝載入器",
        Stage::Mods => "準備模組",
        Stage::Starting => "啟動中",
    }
}

/// Where a pressed glass button's content goes: UIFlexInteraction transforms the whole button, content included.
#[derive(Clone, Copy, Debug)]
pub(super) struct Flexed {
    /// the glass's centre now (pt)
    c: [f32; 2],
    /// its scale on each axis
    sx: f32,
    sy: f32,
    /// the button at rest
    r: [f32; 4],
    /// the glass's look now (0 dark … 1 light; luma-following glass flips over very bright / dark backdrops) and the
    /// content colours on it (label, secondary label)
    look: f32,
    ink: [f32; 4],
    ink2: [f32; 4],
}

impl Flexed {
    /// A point of the button at rest, `u`, `v` pt from its top-left, where the press has put it.
    pub(super) fn at(&self, u: f32, v: f32) -> [f32; 2] {
        [self.c[0] + (u - self.r[2] * 0.5) * self.sx, self.c[1] + (v - self.r[3] * 0.5) * self.sy]
    }

    /// The content's scale (text and icons keep their shape: the mean of the two axes).
    pub(super) fn s(&self) -> f32 {
        (self.sx * self.sy).max(0.0).sqrt()
    }

    /// The button's box now.
    pub(super) fn rect(&self) -> [f32; 4] {
        let (w, h) = (self.r[2] * self.sx, self.r[3] * self.sy);
        [self.c[0] - w * 0.5, self.c[1] - h * 0.5, w, h]
    }

    /// A line of text placed at `o` (a point already mapped by `at`), scaled with the button.
    pub(super) fn label(&self, text: &str, o: [f32; 2], size: f32, weight: Weight, color: [f32; 4], align: Align) -> Text {
        let k = self.s();
        let mut t = label(text, o[0], o[1], size * k, weight, color, align);
        t.line_height = (size * 1.21).round() * k;
        t
    }
}

impl Ui {
    pub(super) fn draw(&mut self, p: &mut Painter) {
        let [w, h] = self.size;
        let page = self.page();
        let dim = self.anim(Key::Dim, if page == 0 { 0.0 } else { 0.62 }, spring::DEFAULT);
        p.rect(Layer::Content, [0.0, 0.0, w, h], [0.0; 4], style::with_alpha(self.pal.page_veil, dim / 0.62));
        match page {
            0 => self.page_play(p),
            1 => self.page_mods(p),
            2 => self.page_accounts(p),
            3 => self.page_settings(p),
            5 => self.page_connect(p),
            _ => self.page_world(p),
        }
        // the Mods page: the search field is the tab bar's bottom accessory; scrolling down minimizes the bar and
        // slides the field into its row (Music, read rT1)
        let accessory = page == 1 && !self.mods.selecting;
        if !accessory {
            self.bar_min = false;
        }
        let m = self.anim(Key::BarMin, if self.bar_min { 1.0 } else { 0.0 }, spring::BAR_MINIMIZE).clamp(0.0, 1.0);
        let a = self.anim(Key::Accessory, if accessory { 1.0 } else { 0.0 }, spring::BAR_MINIMIZE).clamp(0.0, 1.0);
        if page == 1 && self.mods.selecting {
            self.mods_select_bar(p);
        } else {
            let bar_state = self.tabbar.state();
            // the bar's glass follows the luma behind it like the other UIKit glass (look, face, content)
            let face = self.glass_face(super::LookKey::TabBar, crate::glass::Adaptive::Bar, bar::platter_rect(w, h, m), crate::tabbar::SIZE[1], p.scale);
            bar::draw(p, &bar_state, w, h, m, self.tabbar.selected, &face);
        }
        if a > 0.005 {
            // the bottom scroll edge (rT1: from 64.8 pt above the bars down, a 0.6 backdrop): the list calms down
            // under the accessory and the bar
            // the bottom edge: only below the tab bar's bottom edge, open or minimized (the player's call)
            let line = bar::origin(w, h)[1] + crate::tabbar::SIZE[1];
            p.frost(line, line - 12.0, a, if self.pal.light { -0.3 } else { 0.2 });
            self.mods_accessory(p, m, a);
        }
        self.draw_notices(p);
        // 最近更新 opened full screen: over the finished page, as an app over the home screen
        if self.news_open.is_some() {
            p.begin_modal();
            self.draw_news(p);
        }
        // menus, sheets, alerts and the drop overlay lie over the finished page (render: a second pass over it)
        if self.menu.is_some() || self.sheet.is_some() || self.drop_hover || self.val(Key::DropHover, 0.0) > 0.002 {
            p.begin_modal();
        }
        self.draw_menu(p);
        self.draw_sheet(p);
        self.draw_drop(p);
    }

    /// Files dragged over the window: the page dims and a glass card says where they go.
    fn draw_drop(&mut self, p: &mut Painter) {
        let pal = self.pal;
        let a = self.anim(Key::DropHover, if self.drop_hover { 1.0 } else { 0.0 }, spring::DEFAULT).clamp(0.0, 1.0);
        if a < 0.01 {
            return;
        }
        let [w, h] = self.size;
        p.rect(Layer::Content, [0.0, 0.0, w, h], [0.0; 4], [0.0, 0.0, 0.0, 0.35 * a]);
        let (cw, ch) = (360.0f32.min(w - 48.0), 150.0);
        let r = [(w - cw) * 0.5, (h - ch) * 0.5 - 20.0 + 12.0 * (1.0 - a), cw, ch];
        let g = Material::EDIT_MENU.to_gpu(&Shape::new(cw, ch, 32.0), [(r[0] + cw * 0.5) * p.scale, (r[1] + ch * 0.5) * p.scale], a.max(0.02));
        p.sc().glass.push(g);
        let fade = |c: [f32; 4]| style::with_alpha(c, a);
        p.icon(Layer::Overlay, Icon::Download, [r[0] + cw * 0.5, r[1] + 40.0], 34.0, fade(pal.tint));
        // on the account page a picture goes onto the skin editor's part
        let (title, sub) = if self.skin_drop_target() {
            let part = self.skin.part;
            let target = if self.skin.outer { part.outer_name() } else { part.name() };
            (format!("放開以貼到{target}"), format!("圖片會貼到{target}的{}；外觀檔只換這個部位", self.skin.paste.name()))
        } else {
            let mc = self.snap.settings.version.clone();
            ("放開以安裝".to_string(), format!("模組會裝到 {mc}，.mrpack 會匯入整套"))
        };
        p.text(Layer::Overlay, label(&title, r[0] + cw * 0.5, r[1] + 68.0, font::TITLE3, Weight::Semibold, fade(pal.label), Align::Center));
        p.text(Layer::Overlay, label(&sub, r[0] + cw * 0.5, r[1] + 100.0, font::FOOTNOTE, Weight::Regular, fade(pal.secondary), Align::Center));
    }

    // ---------------------------------------------------------------- Play

    fn page_play(&mut self, p: &mut Painter) {
        let pal = self.pal;
        let [w, h] = self.size;
        let snap = self.snap.clone();
        // no large title (user 2026-12-12: 「把左上的s1mple刪掉」): the cards start below the window's top row
        self.promo_card(p);
        self.news_stack(p);

        // account chip, top right (the 44 pt glass of Settings' round buttons)
        let active = snap.accounts.iter().find(|a| a.active);
        let name = active.map_or("登入".to_owned(), |a| a.name.clone());
        let tw = p.measure(&name, font::BODY, Weight::Medium);
        let chip_w = 10.0 + 26.0 + 8.0 + tw + 16.0;
        // on the window's top row, as far from the right edge as the window controls from the left (chrome::ROW_*)
        let chip = [w - super::chrome::ROW_EDGE - chip_w, super::chrome::ROW_CY - 22.0, chip_w, 44.0];
        let xf = self.glass_button(p, Hit::AccountChip, Material::bar(chip[3], p.light), chip);
        p.icon(Layer::Overlay, Icon::PersonCircle, xf.at(10.0 + 13.0, 22.0), 26.0 * xf.s(), xf.ink);
        let o = xf.at(44.0, 22.0 - 8.5);
        p.text(Layer::Overlay, xf.label(&name, o, font::BODY, Weight::Medium, xf.ink, Align::Left));

        // one row above the tab bar, as wide as it: the version picker on the left, Play on the right — both 48 tall in
        // the glass of Settings' floating search bar
        let [bar_x, bar_y] = bar::origin(w, h);
        let row_w = crate::tabbar::SIZE[0];
        let ph = 48.0;
        // the launcher's own icon in the bottom-left corner: as tall as the row above the tab bar, on the tab bar's
        // centre line, as far from the left edge as from the bottom
        let icon_cy = bar_y + crate::tabbar::SIZE[1] * 0.5;
        let corner = h - icon_cy - ph * 0.5;
        p.app_icon(Layer::Content, [corner, icon_cy - ph * 0.5, ph, ph]);
        // the background picker in the bottom-right corner, the icon's mirror image (same centre line, same distance
        // from the corner); an icon-only circle when the window leaves no room beside the tab bar
        self.backdrop_capsule(p, icon_cy, corner, ph);
        let row_y = bar_y - 24.0 - ph;
        let ver = snap.versions.iter().find(|v| v.id == snap.settings.version);
        let ver_label = ver.map_or(snap.settings.version.clone(), |v| v.label());
        let vw = (p.measure(&ver_label, font::BODY, Weight::Semibold) + 16.0 + 22.0 + 12.0).max(120.0);
        let cap = [bar_x, row_y, vw, ph];
        let pw = row_w - vw - 12.0;
        let play = [bar_x + vw + 12.0, row_y, pw, ph];
        let busy = matches!(snap.game, GameState::Preparing { .. } | GameState::Running { .. });
        // the version picker and Play share one glass group (a floating bar's, smoothness 12): pressed or dragged into
        // each other they merge
        let play_row = Some((crate::glass::GROUP_PLAY_ROW, crate::glass::SMOOTH_BAR));
        self.glass_group = play_row;
        let xf = self.glass_button(p, Hit::Play, Material::regular(ph, p.light), play);
        self.glass_group = None;
        let (title, progress) = match &snap.game {
            GameState::Preparing { stage, done, total } => {
                let f = if *total > 0 { (*done as f32 / *total as f32).clamp(0.0, 1.0) } else { 0.0 };
                (if *total > 0 { format!("{} {}%", stage_name(*stage), (f * 100.0).floor() as u32) } else { format!("{}…", stage_name(*stage)) }, Some(f))
            }
            GameState::Running { .. } => ("遊戲執行中".to_owned(), None),
            _ => ("Play".to_owned(), None),
        };
        let o = xf.at(pw * 0.5, (ph - 20.0) * 0.5);
        p.text(Layer::Overlay, xf.label(&title, o, font::TITLE3, Weight::Semibold, xf.ink, Align::Center));
        if let Some(f) = progress {
            // UIProgressView (rK1): 4 pt, round ends; a new value is reached in 0.35 s, linearly
            let (from, to, t0) = self.progress_tween;
            let now_shown = from + (to - from) * ((self.time - t0) / PROGRESS_TWEEN).clamp(0.0, 1.0);
            if (f - to).abs() > 1e-4 {
                self.progress_tween = (now_shown, f, self.time);
            }
            let (from, to, t0) = self.progress_tween;
            let shown = from + (to - from) * ((self.time - t0) / PROGRESS_TWEEN).clamp(0.0, 1.0);
            let t0 = xf.at(24.0, ph - 10.0);
            let track = [t0[0], t0[1], (pw - 48.0) * xf.sx, 4.0];
            // track: systemFill (rA1 pixels: dark (0.47, 0.47, 0.49) at 0.36); fill: the tint
            let fill_c = [0.47059, 0.47059, 0.50196, 0.36 + (0.2 - 0.36) * xf.look];
            p.rect(Layer::Overlay, track, [2.0; 4], fill_c);
            p.rect(Layer::Overlay, [track[0], track[1], track[2] * shown, 4.0], [2.0; 4], pal.tint);
        }
        if !busy {
            p.hit(Hit::Play, play);
        }
        // stop button next to it while the game runs or installs
        if busy {
            let b = [play[0] + pw + 12.0, play[1] + 2.0, 44.0, 44.0];
            let xf = self.glass_button(p, Hit::Stop, Material::bar(b[3], p.light), b);
            p.icon(
                Layer::Overlay,
                if matches!(snap.game, GameState::Running { .. }) { Icon::Stop } else { Icon::Xmark },
                xf.at(22.0, 22.0),
                22.0 * xf.s(),
                pal.red,
            );
        }

        // the version picker
        let menu_open = self.menu.as_ref().is_some_and(|m| m.kind == MenuKind::Version);
        // pressed the iOS way (UIFlexInteraction: lift, lights under the finger); while its menu is out the morph
        // draws it (and carries its lights)
        let fh = Hit::VersionCapsule;
        if !menu_open {
            self.glass_group = play_row;
            let xf = self.flex_glass(p, fh, Material::regular(ph, p.light), cap, 1.0);
            self.glass_group = None;
            let hl = self.highlight(fh);
            let o = xf.at(16.0, (ph - font::BODY_LINE) * 0.5);
            p.text(Layer::Overlay, xf.label(&ver_label, o, font::BODY, Weight::Semibold, highlighted(xf.ink, hl), Align::Left));
            p.icon(Layer::Overlay, Icon::UpDown, xf.at(vw - 20.0, ph * 0.5), 15.0 * xf.s(), highlighted(xf.ink2, hl));
        }
        p.hit(Hit::VersionCapsule, cap);

        // status line above the version capsule
        let status = match (&snap.game, ver) {
            (GameState::Exited { summary, .. }, _) if !summary.is_empty() => summary.clone(),
            (GameState::Running { version }, _) => format!("{version} 執行中"),
            (_, Some(v)) if !v.installed => "尚未安裝，按「開始遊戲」會先下載".into(),
            (_, Some(v)) if !v.glass => "已安裝（找不到可信任的玻璃模組）".into(),
            (_, Some(_)) => "已就緒".into(),
            _ => String::new(),
        };
        // time played on this version
        let played = snap.play_time.get(&snap.settings.version).copied().unwrap_or(0);
        let status = if played >= 60 && !matches!(snap.game, GameState::Exited { .. } | GameState::Preparing { .. }) {
            format!("{status} · 已玩 {}", played_text(played))
        } else {
            status
        };
        let idle = !matches!(snap.game, GameState::Preparing { .. } | GameState::Running { .. });
        if ver.is_some_and(|v| !v.installed) && idle {
            // not installed yet: say so, with a link that only downloads it
            let (a, b) = ("尚未安裝", "下載這個版本");
            let (aw, bw) = (p.measure(a, font::FOOTNOTE, Weight::Medium), p.measure(b, font::FOOTNOTE, Weight::Semibold));
            let x0 = (w - aw - 10.0 - bw) * 0.5;
            p.text_on_image(Layer::Content, label(a, x0, cap[1] - 26.0, font::FOOTNOTE, Weight::Medium, [1.0, 1.0, 1.0, 0.9], Align::Left));
            p.text_on_image(Layer::Content, label(b, x0 + aw + 10.0, cap[1] - 26.0, font::FOOTNOTE, Weight::Semibold, pal.tint, Align::Left));
            p.hit(Hit::InstallOnly, [x0 + aw + 4.0, cap[1] - 32.0, bw + 12.0, 26.0]);
        } else if snap.accounts.is_empty() {
            p.text_on_image(
                Layer::Content,
                label(
                    "還沒有帳號：到「帳號」登入 Microsoft 或使用離線名稱",
                    w * 0.5,
                    cap[1] - 26.0,
                    font::FOOTNOTE,
                    Weight::Medium,
                    [1.0, 1.0, 1.0, 0.9],
                    Align::Center,
                ),
            );
        } else {
            p.text_on_image(Layer::Content, label(&status, w * 0.5, cap[1] - 26.0, font::FOOTNOTE, Weight::Medium, [1.0, 1.0, 1.0, 0.9], Align::Center));
        }
    }

    /// The update card on 開始遊戲, under the title: the newest version this launcher supports, offered while another one
    /// is selected, until the player switches to it (tap the card: it becomes the selected version, Play installs it) or
    /// closes it (×, remembered). The list is the version's real new content, in the game's own zh_TW names.
    fn promo_card(&mut self, p: &mut Painter) {
        let pal = self.pal;
        let s = &self.snap.settings;
        let offered = self.snap.versions.iter().any(|v| v.id == PROMO_VERSION);
        let show = offered && s.version != PROMO_VERSION && s.promo_closed != PROMO_VERSION;
        let a = self.anim(Key::Promo, if show { 1.0 } else { 0.0 }, spring::DEFAULT).clamp(0.0, 1.0);
        if a < 0.01 {
            return;
        }
        let w = self.size[0];
        // its left edge on the window controls' (user 2026-12-12: 「紅綠燈現在還是沒有視覺對齊」 — they stood 10 pt out)
        let side = super::chrome::ROW_EDGE;
        let (cw, ch) = (372.0f32.min(w - 2.0 * side), 118.0);
        // pressed, the card sinks a little as iOS's cards do; it settles up 8 pt as it appears
        let q = self.val(Key::Press(Hit::PromoCard), 0.0).clamp(0.0, 1.0);
        let k = (1.0 - 0.03 * q) * (0.96 + 0.04 * a);
        let (cx, cy) = (side + cw * 0.5, TOP + 52.0 + ch * 0.5 + 8.0 * (1.0 - a));
        let at = |u: f32, v: f32| [cx + (u - cw * 0.5) * k, cy + (v - ch * 0.5) * k];
        p.scene.glass.push(Material::EDIT_MENU.to_gpu(&Shape::new(cw * k, ch * k, 26.0 * k), [cx * p.scale, cy * p.scale], a.max(0.02)));
        let fade = |c: [f32; 4]| style::with_alpha(c, a);
        // the 注意事項 sheet's inner veil: the text stays readable over a bright sky
        let dark = pal.label[0] > 0.5;
        let c0 = at(0.0, 0.0);
        p.rect(Layer::Overlay, [c0[0], c0[1], cw * k, ch * k], [26.0 * k; 4], fade(if dark { [0.0, 0.0, 0.0, 0.42] } else { [1.0, 1.0, 1.0, 0.6] }));
        let chip = if dark { [1.0, 1.0, 1.0, 0.12] } else { [0.0, 0.0, 0.0, 0.06] };
        // the tile: a frosted square with an ice-blue snowflake
        let t0 = at(16.0, 16.0);
        p.rect(Layer::Overlay, [t0[0], t0[1], 46.0 * k, 46.0 * k], [11.0 * k; 4], fade(chip));
        let tc = at(39.0, 39.0);
        p.icon(Layer::Overlay, Icon::Snowflake, tc, 28.0 * k, fade([0.392, 0.824, 1.0, 1.0]));
        let o = at(74.0, 15.0);
        let title = format!("Minecraft {PROMO_VERSION} 已推出");
        p.text(Layer::Overlay, label(&title, o[0], o[1], font::TITLE3 * k, Weight::Semibold, fade(pal.label), Align::Left));
        let o = at(74.0, 40.0);
        p.text(Layer::Overlay, label(PROMO_NEWS, o[0], o[1], font::FOOTNOTE * k, Weight::Regular, fade(pal.secondary), Align::Left));
        // the switch button: a filled capsule in the accent colour (what tapping the card does)
        let btn = format!("切換到 {PROMO_VERSION}");
        let bw = p.measure(&btn, font::BODY, Weight::Semibold) + 28.0;
        let b0 = at(74.0, ch - 16.0 - 30.0);
        p.rect(Layer::Overlay, [b0[0], b0[1], bw * k, 30.0 * k], [15.0 * k; 4], fade(pal.tint));
        let bc = at(74.0 + bw * 0.5, ch - 16.0 - 15.0);
        p.text(Layer::Overlay, label(&btn, bc[0], bc[1] - 8.5 * k, font::BODY * k, Weight::Semibold, fade([1.0, 1.0, 1.0, 1.0]), Align::Center));
        // close: a small round button in the corner
        let xc = at(cw - 12.0 - 13.0, 12.0 + 13.0);
        p.rect(Layer::Overlay, [xc[0] - 13.0 * k, xc[1] - 13.0 * k, 26.0 * k, 26.0 * k], [13.0 * k; 4], fade(chip));
        p.icon(Layer::Overlay, Icon::Xmark, xc, 11.0 * k, fade(pal.secondary));
        if show {
            p.hit(Hit::PromoCard, [side, TOP + 52.0, cw, ch]);
            p.hit(Hit::PromoClose, [side + cw - 12.0 - 26.0 - 6.0, TOP + 52.0 + 6.0, 38.0, 38.0]);
        }
    }

    /// 最近更新: iOS's home-screen widget stack (ui/stack.rs) under the title — and under the update card while that
    /// shows — one entry of glass-mods/news.json a page; dragged or wheeled through, circular.
    fn news_stack(&mut self, p: &mut Painter) {
        let news = &self.snap.news;
        if news.is_empty() {
            return;
        }
        self.stack.count = news.len();
        let pal = self.pal;
        let [sw, sh] = super::stack::SIZE;
        let promo = self.val(Key::Promo, 0.0).clamp(0.0, 1.0);
        // under the promo card, on the same left edge as it and the window controls
        let (x, y) = (super::chrome::ROW_EDGE, TOP + 52.0 + (118.0 + 24.0) * promo);
        // the window must leave it room above the play row
        let [_, bar_y] = bar::origin(self.size[0], self.size[1]);
        if y + sh + 26.0 > bar_y - 24.0 - 48.0 - 40.0 {
            return;
        }
        let now = self.time;
        self.stack.appear(now);
        // opened full screen, the card is the widget: it shows again once the card is back in its place
        if self.news_open.is_some() {
            p.text_on_image(
                Layer::Content,
                label("最近更新", x + sw * 0.5, y + sh + 5.0, font::FOOTNOTE, Weight::Medium, [1.0, 1.0, 1.0, 0.95], Align::Center),
            );
            p.hit(Hit::NewsStack, [x, y, sw, sh]);
            return;
        }
        let look = self.stack.look(now);
        let clip = [x + look.clip[0], y + look.clip[1], look.clip[2], look.clip[3]];
        // the glass well (SpringBoard's glass group) shows where the pages leave room, while they page
        let scaled = look.pages.iter().any(|pg| pg.3 < 0.999);
        if look.grown > 0.001 || scaled {
            let s = p.scale;
            let g =
                Material::STACK_WELL.to_gpu(&Shape::new(clip[2], clip[3], look.corner), [(clip[0] + clip[2] * 0.5) * s, (clip[1] + clip[3] * 0.5) * s], 1.0);
            p.sc().glass.push(g);
        }
        let bg = if pal.light { [1.0, 1.0, 1.0, 1.0] } else { super::stack::BACKGROUND };
        for &(_, e, dy, s) in &look.pages {
            let Some(item) = news.get(e) else { continue };
            let (pw, ph) = (sw * s, sh * s);
            let page = [x + (sw - pw) * 0.5, y + (sh - ph) * 0.5 + dy, pw, ph];
            // the part inside the clip (UIKit clips the widgets to the grown, rounded clip)
            let top = page[1].max(clip[1]);
            let bottom = (page[1] + ph).min(clip[1] + clip[3]);
            if bottom - top < 0.5 {
                continue;
            }
            let r_page = super::stack::CORNER * s;
            // where the clip cuts a page, its corner there follows the clip's, concentric with it
            let r_cut = (look.corner - (page[0] - clip[0])).max(0.0).min(r_page);
            let cut_top = top > page[1] + 0.01;
            let cut_bottom = bottom < page[1] + ph - 0.01;
            let (rt, rb) = (if cut_top { r_cut } else { r_page }, if cut_bottom { r_cut } else { r_page });
            let vis = [page[0], top, pw, bottom - top];
            p.rect(Layer::Overlay, vis, [rt, rt, rb, rb], bg);
            if !cut_top && !cut_bottom && !pal.light {
                p.rim(Layer::Overlay, page, r_page, super::stack::RIM_AMOUNT, super::stack::RIM);
            }
            news_page(p, Layer::Overlay, &pal, item, page, s, vis, 1.0);
        }
        // the page control: vertical dots right of the clip, the current entry white
        if look.dots_alpha > 0.002 {
            let n = look.dot_alpha.len();
            let dx = clip[0] + clip[2] + super::stack::DOT_GAP + super::stack::DOT * 0.5;
            let cy = y + sh * 0.5;
            for (i, a) in look.dot_alpha.iter().enumerate() {
                let dy = (i as f32 - (n as f32 - 1.0) * 0.5) * super::stack::DOT_PITCH;
                let d = super::stack::DOT;
                let c = if pal.light { [0.0, 0.0, 0.0, a * look.dots_alpha] } else { [1.0, 1.0, 1.0, a * look.dots_alpha] };
                p.rect(Layer::Overlay, [dx - d * 0.5, cy + dy - d * 0.5, d, d], [d * 0.5; 4], c);
            }
        }
        // the stack's name under it, as a home-screen icon's label
        p.text_on_image(Layer::Content, label("最近更新", x + sw * 0.5, y + sh + 5.0, font::FOOTNOTE, Weight::Medium, [1.0, 1.0, 1.0, 0.95], Align::Center));
        p.hit(Hit::NewsStack, [x, y, sw, sh]);
    }

    /// The background picker: the version picker's own capsule (its read layout: label 16 pt in, chevrons 20 pt from
    /// the end), in the bottom-right corner. The narrowest window (760 pt) still leaves it room beside the tab bar.
    fn backdrop_capsule(&mut self, p: &mut Painter, cy: f32, corner: f32, ph: f32) {
        let text = self.backdrop.label(self.bg_hour());
        let cw = (p.measure(&text, font::BODY, Weight::Semibold) + 16.0 + 22.0 + 12.0).max(120.0);
        let cap = [self.size[0] - corner - cw, cy - ph * 0.5, cw, ph];
        let fh = Hit::BackdropCapsule;
        let menu_open = self.menu.as_ref().is_some_and(|m| m.kind == MenuKind::Backdrop);
        // pressed like the version capsule (UIFlexInteraction)
        if !menu_open {
            let xf = self.flex_glass(p, fh, Material::regular(ph, p.light), cap, 1.0);
            let hl = self.highlight(fh);
            let o = xf.at(16.0, (ph - font::BODY_LINE) * 0.5);
            p.text(Layer::Overlay, xf.label(&text, o, font::BODY, Weight::Semibold, highlighted(xf.ink, hl), Align::Left));
            p.icon(Layer::Overlay, Icon::UpDown, xf.at(cw - 20.0, ph * 0.5), 15.0 * xf.s(), highlighted(xf.ink2, hl));
        }
        p.hit(fh, cap);
    }

    /// The picker's menu, an iOS pull-down of two groups (the scenes, then the times of day; a scene without times
    /// greys them out) with a check on each chosen one. Rows 0–1 scenes, 2 the separator, 3–7 times.
    fn backdrop_menu(&self) -> Vec<String> {
        use super::backdrop::{self as bd, Scene};
        let sel = self.backdrop;
        let mut items = Vec::new();
        for sc in bd::SCENES {
            let ok = sc != Scene::Vanilla || bd::vanilla_known() != Some(false);
            let name = if ok { sc.name().to_owned() } else { format!("{}（尚未安裝遊戲）", sc.name()) };
            items.push(if !ok {
                format!("~ {name}")
            } else if sel.scene == sc {
                format!("✓ {name}")
            } else {
                name
            });
        }
        items.push("—".into());
        for t in bd::TIMES {
            let name = t.name();
            items.push(if !sel.scene.has_times() {
                format!("~ {name}")
            } else if sel.time == t {
                format!("✓ {name}")
            } else {
                name.to_owned()
            });
        }
        items
    }

    /// A glass button pressed the way iOS 26 presses glass buttons (UIKit's `_UIFlexInteraction`, ui/flex.rs, read
    /// 2026-12-10): it lifts — glass and content together — by its variant's points, stretches a little toward the
    /// finger, and BigGlow / LittleGlow light it, LittleGlow following the finger. It never turns into a clear lens:
    /// that is the press of lens controls (switch knobs, the tab bar's selection), not of buttons.
    pub(super) fn glass_button(&mut self, p: &mut Painter, h: Hit, m: Material, r: [f32; 4]) -> Flexed {
        let f = self.flex_glass(p, h, m, r, 1.0);
        p.hit(h, r);
        f
    }

    /// A 44 pt round liquid-glass button holding an ✕, `appear` 0 … 1, with its hit once shown: UIKit's button glass with
    /// the face it takes over a backdrop of luma `backdrop` (given: the luma map sees the page, not what a modal layer
    /// draws over it) on a presented (elevated) layer, pressed the iOS way (flex). Clock's Add Alarm ✕ (rW9) is drawn
    /// 37 over its sheet's 28: the dark look's black and white 0.05 higher, as UIKit's glass is under a sheet (rA4) —
    /// a fit on that one frame; the shader's own highlight gives the rim (iOS: a pixel of 42–57 on black, Files rW8).
    pub(super) fn close_button(&mut self, p: &mut Painter, h: Hit, r: [f32; 4], backdrop: f32, appear: f32) {
        if appear <= 0.002 {
            return;
        }
        let light = p.light;
        let mut face = crate::glass::Face::of(crate::glass::Adaptive::Button, light, backdrop, r[3]);
        if !light {
            face.black += 0.05;
            face.white += 0.05;
        }
        let xf = self.glass_lens(p, h, Material::regular(r[3], light).with_face(&face, r[3]), r, appear);
        // iOS's ✕ (rW9: xmark Body / Bold / Large, 18 × 18 pt, 4 pt strokes)
        p.icon(Layer::Overlay, Icon::XmarkBold, xf.at(r[2] * 0.5, r[3] * 0.5), 24.0 * xf.s(), style::with_alpha(xf.ink, xf.ink[3] * appear));
        if appear > 0.5 {
            p.hit(h, r);
        }
    }

    /// `glass_button`'s glass alone (no hit), `appear` 0 … 1 as iOS's appear amount.
    fn glass_lens(&mut self, p: &mut Painter, h: Hit, m: Material, r: [f32; 4], appear: f32) -> Flexed {
        self.flex_glass(p, h, m, r, appear)
    }

    /// The glass of a capsule under UIFlexInteraction, and where its content goes now.
    pub(super) fn flex_glass(&mut self, p: &mut Painter, h: Hit, m: Material, r: [f32; 4], appear: f32) -> Flexed {
        let spec = super::flex::spec(r[2], r[3]);
        // the lift is started by the touch (pointer_down); let go it lands on a bouncy spring and dips below 1
        let q = self.val(Key::Press(h), 0.0).clamp(-0.3, 1.3);
        let lift = super::flex::lift_scale(&spec, r[2], r[3]) - 1.0;
        // the finger's stretch and drift on their own springs (FlexPress::stretch): held they track the finger, let go
        // they spring back from wherever they are, with the lift
        let (kx, ky, dx, dy) =
            self.flex.iter().rev().find(|f| f.hit == h).map_or((0.0, 0.0, 0.0, 0.0), |f| (f.stretch[0].x, f.stretch[1].x, f.stretch[2].x, f.stretch[3].x));
        let sx = 1.0 + lift * q + kx - ky;
        let sy = 1.0 + lift * q - kx + ky;
        let c = [r[0] + r[2] * 0.5 + dx, r[1] + r[3] * 0.5 + dy];
        // S1MP1E_FLEXLOG=<file> (devtools): every frame's press transform of the pressed buttons, for continuity checks
        if let Some(path) = crate::dev::var("S1MP1E_FLEXLOG").filter(|_| self.flex.iter().any(|f| f.hit == h)) {
            let line = format!("{:.4},{h:?},{q:.5},{kx:.5},{ky:.5},{dx:.3},{dy:.3},{sx:.5},{sy:.5},{:.3},{:.3}\n", self.time, c[0], c[1]);
            if let Ok(mut f) = std::fs::OpenOptions::new().create(true).append(true).open(path) {
                let _ = std::io::Write::write_all(&mut f, line.as_bytes());
            }
        }
        let (w, hh) = (r[2] * sx, r[3] * sy);
        // UIKit glass follows the luma behind it: its face, its look and the content on it (Ui::glass_face)
        let (m, look) = if m.adaptive != crate::glass::Adaptive::Off {
            let face = self.glass_face(super::LookKey::Hit(h), m.adaptive, r, r[3], p.scale);
            (m.with_face(&face, r[3]), face.look)
        } else {
            (m.themed(p.light), if p.light { 1.0 } else { 0.0 })
        };
        let mut g = m.to_gpu(&Shape::capsule(w, hh), [c[0] * p.scale, c[1] * p.scale], appear);
        // inside a glass group (iOS glass container) it merges with the group's other glass when they come close
        if let Some((id, k)) = self.glass_group {
            g = g.grouped(id, k);
        }
        // into the layer being drawn: a button over a modal layer (最近更新's ✕) is drawn with it, not under it
        p.sc().glass.push(g);
        // the lights, clipped to the glass: LittleGlow under the finger (carried along if the page moves the button)
        for f in self.flex.iter().filter(|f| f.hit == h) {
            let rel = f.glow_rel();
            let at = [r[0] + r[2] * 0.5 + rel[0], r[1] + r[3] * 0.5 + rel[1]];
            let g = f.glow_gpu(self.time, (c, [w * 0.5, hh * 0.5], w.min(hh) * 0.5), at, 1.0, p.scale, p.light);
            p.sc().flex_glows.push(g);
        }
        let (ink, ink2) = super::Ui::glass_ink(look);
        Flexed { c, sx, sy, r, look, ink, ink2 }
    }

    /// UIFlexInteraction's press on something that is not glass (the Mods page's status cards: 「長按也要會像按鈕一樣
    /// 能長按後左右拉」): the same lift, stretch toward the finger and drift as a glass button, the lights under the finger
    /// clipped to it (corner `radius`), and where its content goes now.
    fn flex_xf(&mut self, p: &mut Painter, h: Hit, r: [f32; 4], radius: f32) -> Flexed {
        let spec = super::flex::spec(r[2], r[3]);
        let q = self.val(Key::Press(h), 0.0).clamp(-0.3, 1.3);
        let lift = super::flex::lift_scale(&spec, r[2], r[3]) - 1.0;
        let (kx, ky, dx, dy) =
            self.flex.iter().rev().find(|f| f.hit == h).map_or((0.0, 0.0, 0.0, 0.0), |f| (f.stretch[0].x, f.stretch[1].x, f.stretch[2].x, f.stretch[3].x));
        let sx = 1.0 + lift * q + kx - ky;
        let sy = 1.0 + lift * q - kx + ky;
        let c = [r[0] + r[2] * 0.5 + dx, r[1] + r[3] * 0.5 + dy];
        if let Some(path) = crate::dev::var("S1MP1E_FLEXLOG").filter(|_| self.flex.iter().any(|f| f.hit == h)) {
            let line = format!("{:.4},{h:?},{q:.5},{kx:.5},{ky:.5},{dx:.3},{dy:.3},{sx:.5},{sy:.5},{:.3},{:.3}\n", self.time, c[0], c[1]);
            if let Ok(mut f) = std::fs::OpenOptions::new().create(true).append(true).open(path) {
                let _ = std::io::Write::write_all(&mut f, line.as_bytes());
            }
        }
        let (w, hh) = (r[2] * sx, r[3] * sy);
        for f in self.flex.iter().filter(|f| f.hit == h) {
            let rel = f.glow_rel();
            let at = [r[0] + r[2] * 0.5 + rel[0], r[1] + r[3] * 0.5 + rel[1]];
            let g = f.glow_gpu(self.time, (c, [w * 0.5, hh * 0.5], radius * (sx * sy).max(0.0).sqrt()), at, 1.0, p.scale, p.light);
            p.scene.flex_glows.push(g);
        }
        let look = if p.light { 1.0 } else { 0.0 };
        let (ink, ink2) = super::Ui::glass_ink(look);
        Flexed { c, sx, sy, r, look, ink, ink2 }
    }

    // ---------------------------------------------------------------- lists

    /// Page title + returns the column (x, width) and the first content y, already scrolled.
    fn page_head(&mut self, p: &mut Painter, title: &str, subtitle: Option<&str>) -> (f32, f32, f32) {
        // the large title shares the window controls' row: on a narrow window the column keeps clear of them
        let clear = super::chrome::controls_rest_right() + 16.0;
        self.page_head_clear(p, title, subtitle, clear)
    }

    /// `page_head` with the column kept `clear` pt from the window's left (and right) edge.
    fn page_head_clear(&mut self, p: &mut Painter, title: &str, subtitle: Option<&str>, clear: f32) -> (f32, f32, f32) {
        let pal = self.pal;
        let [w, _] = self.size;
        let cw = (w - 48.0).min(640.0).min(w - 2.0 * clear);
        let x = (w - cw) * 0.5;
        let y0 = TOP - self.scroll[self.page()].value;
        p.text(Layer::Content, label(title, x, y0, font::LARGE_TITLE, Weight::Bold, pal.label, Align::Left));
        let mut y = y0 + 37.0 + 12.0;
        if let Some(s) = subtitle {
            p.text(Layer::Content, label(s, x, y0 + 40.0, font::FOOTNOTE, Weight::Regular, pal.secondary, Align::Left));
            y += 14.0;
        }
        (x, cw, y)
    }

    /// iOS large-title behaviour: once the large title has scrolled under the top edge, a scroll-edge veil fades in
    /// with the inline title (Headline 17 bold, centred) over it.
    fn page_top(&mut self, p: &mut Painter, title: &str) {
        let pal = self.pal;
        let [w, _] = self.size;
        let s = self.scroll[self.page()].value;
        let a = ((s - 30.0) / 14.0).clamp(0.0, 1.0);
        if a <= 0.0 {
            return;
        }
        // the content under the inline title is blurred (iOS's scroll edge), not covered
        p.frost(40.0, 66.0, a, if pal.light { -0.45 } else { 0.35 });
        p.text(Layer::Top, label(title, w * 0.5, 16.0, font::TITLE3, Weight::Semibold, style::with_alpha(pal.label, a), Align::Center));
    }

    fn page_end(&mut self, y_end: f32) {
        let page = self.page();
        let content = y_end + self.scroll[page].value;
        self.scroll[page].max = (content - (self.size[1] - BOTTOM)).max(0.0);
    }

    /// One inset grouped section; returns the y after it.
    #[expect(clippy::too_many_arguments, reason = "a section is drawn from its column, its position and its three parts")]
    fn section(&mut self, p: &mut Painter, x: f32, w: f32, mut y: f32, header: Option<&str>, rows: Vec<Row>, footer: Option<&str>) -> f32 {
        let pal = self.pal;
        if let Some(hd) = header {
            // after a footer the header is 38 tall with its label 16 down (UITableView, rK1); otherwise 48 / 26
            let after_footer = (y - self.list_footer_end).abs() < 0.01;
            y += if after_footer { list::HEADER_GAP - 10.0 } else { list::HEADER_GAP };
            p.text(Layer::Content, label(hd, x + 16.0, y + list::HEADER_TEXT_Y, font::BODY, Weight::Bold, pal.secondary, Align::Left));
            y += list::HEADER;
        } else {
            y += list::GAP * 0.5;
        }
        let n = rows.len();
        for (i, row) in rows.into_iter().enumerate() {
            // a greyed-out row takes no presses
            let row = if row.disabled { Row { hit: None, ..row } } else { row };
            let title_c = if row.disabled { pal.tertiary } else { pal.label };
            let rh = if row.subtitle.is_some() { list::SUBTITLE_ROW } else { list::ROW };
            let r = [x, y, w, rh];
            let top = if i == 0 { list::RADIUS } else { 0.0 };
            let bottom = if i + 1 == n { list::RADIUS } else { 0.0 };
            let pressed = row.hit.is_some_and(|h| self.down == Some(h) && inside(r, self.pointer) && !Ui::is_popup_row(h));
            let hovered = row.hit.is_some_and(|h| self.hover == Some(h)) && self.down.is_none();
            let hk = row.hit.map(Key::Hover);
            let hv = hk.map_or(0.0, |k| self.anim(k, (hovered as u8) as f32, spring::DEFAULT));
            // pressed: the highlight at once; let go: it fades on Settings' cell-highlight spring (CASpringAnimation,
            // ratio 1, response 0.3)
            let pk = row.hit.map(Key::CellPress);
            if let (true, Some(k)) = (pressed, pk) {
                self.anims.insert(k, crate::motion::Spring::new(1.0, spring::LIST.0, spring::LIST.1));
            }
            let pv = pk.map_or(0.0, |k| self.anim(k, 0.0, spring::LIST)).clamp(0.0, 1.0);
            let bg = style::mix(style::mix(pal.cell, pal.cell_hover, hv), pal.cell_pressed, pv);
            p.rect(Layer::Content, r, [top, top, bottom, bottom], bg);
            if let Some(h) = row.hit {
                p.hit(h, r);
            }
            let mut tx = x + list::TEXT_X;
            let ix = x + list::ICON_X;
            let iy = y + (rh - list::ICON) * 0.5;
            let pictured = row.picture.as_ref().is_some_and(|src| p.picture(Layer::Content, [ix, iy, list::ICON, list::ICON], src, 6.5, 1.0));
            if pictured {
                tx = x + list::ICON_TEXT_X;
            } else if let Some((icon, tile)) = row.icon {
                let k = if row.disabled { 0.4 } else { 1.0 };
                p.rect(Layer::Content, [ix, iy, list::ICON, list::ICON], [7.0; 4], style::with_alpha(tile, k));
                p.icon(Layer::Content, icon, [ix + list::ICON * 0.5, iy + list::ICON * 0.5], 19.0, style::with_alpha(pal.label, k));
                tx = x + list::ICON_TEXT_X;
            }
            // trailing accessory
            let mut right = x + w - list::TRAIL;
            match &row.acc {
                Acc::Chevron => {
                    p.icon(Layer::Content, Icon::ChevronRight, [right - 5.0, y + rh * 0.5], 13.0, pal.tertiary);
                    right -= 18.0;
                }
                Acc::Value(v) => {
                    p.text(Layer::Content, label(v, right, y + (rh - font::BODY_LINE) * 0.5, font::BODY, Weight::Regular, pal.secondary, Align::Right));
                    right -= p.measure(v, font::BODY, Weight::Regular) + 8.0;
                }
                Acc::ValueChevron(v) => {
                    p.icon(Layer::Content, Icon::ChevronRight, [right - 5.0, y + rh * 0.5], 13.0, pal.tertiary);
                    right -= 18.0;
                    p.text(Layer::Content, label(v, right, y + (rh - font::BODY_LINE) * 0.5, font::BODY, Weight::Regular, pal.secondary, Align::Right));
                    right -= p.measure(v, font::BODY, Weight::Regular) + 8.0;
                }
                Acc::Menu(v) => {
                    // the pop-up button: its value and up/down chevrons, 28 tall; the menu morphs out of exactly this
                    let tw = p.measure(v, font::BODY, Weight::Regular);
                    let trig = [right - 20.0 - tw, y + (rh - 28.0) * 0.5, tw + 21.0, 28.0];
                    let tc = TriggerContent {
                        text: v.clone(),
                        text_at: [0.0, (28.0 - font::BODY_LINE) * 0.5],
                        size: font::BODY,
                        weight: Weight::Regular,
                        color: pal.secondary,
                        icon: Some((Icon::UpDown, [trig[2] - 7.0, 14.0], 14.0, pal.secondary)),
                    };
                    let morphing = row.hit.is_some() && self.menu.as_ref().is_some_and(|m| m.trigger_hit == row.hit);
                    if !morphing {
                        // pressed: 20 % toward white at once; let go: back over 0.25 s (CABasicAnimation, read rL3)
                        let held = row.hit.is_some_and(|h| self.down == Some(h) && inside(r, self.pointer));
                        let hl = row.hit.map_or(0.0, |h| self.popup_highlight(h, held));
                        let c = style::mix(pal.secondary, [1.0, 1.0, 1.0, pal.secondary[3]], 0.2 * hl);
                        let o = [trig[0] + tc.text_at[0], trig[1] + tc.text_at[1]];
                        p.text(Layer::Content, label(v, o[0], o[1], font::BODY, Weight::Regular, c, Align::Left));
                        if let Some((icon, ic, size, _)) = tc.icon {
                            p.icon(Layer::Content, icon, [trig[0] + ic[0], trig[1] + ic[1]], size, c);
                        }
                    }
                    if let Some(h) = row.hit {
                        self.triggers.push((h, trig, tc));
                    }
                    right -= 20.0 + tw + 8.0;
                }
                Acc::Get(state, h) => {
                    right -= self.get_button(p, state, *h, right, y + rh * 0.5);
                }
                Acc::Switch(h, on) => {
                    let sw = style::switch::SIZE;
                    let sr = [x + w - style::switch::TRAIL - sw[0], y + (rh - sw[1]) * 0.5, sw[0], sw[1]];
                    self.draw_switch(p, *h, *on, sr);
                    right = sr[0] - 8.0;
                }
                Acc::None => {}
            }
            // title (+ subtitle), clipped before the accessory
            let clip = Some([tx, y, (right - tx).max(10.0), rh]);
            if let Some((sub, sc)) = &row.subtitle {
                let mut t = label(&row.title, tx, y + 11.0, font::BODY, Weight::Regular, title_c, Align::Left);
                t.clip = clip;
                p.text(Layer::Content, t);
                let mut s = label(sub, tx, y + 28.0, font::FOOTNOTE, Weight::Regular, *sc, Align::Left);
                s.line_height = font::FOOTNOTE_LINE;
                s.clip = clip;
                p.text(Layer::Content, s);
            } else {
                let mut t = label(&row.title, tx, y + (rh - font::BODY_LINE) * 0.5, font::BODY, Weight::Regular, title_c, Align::Left);
                t.clip = clip;
                p.text(Layer::Content, t);
            }
            if i + 1 < n {
                p.rect(Layer::Content, [tx, y + rh - 1.0, x + w - list::TRAIL - tx, 1.0], [0.0; 4], pal.separator);
            }
            y += rh;
        }
        if let Some(f) = footer {
            let mut t = label(f, x + 16.0, y + 6.0, font::FOOTNOTE, Weight::Regular, pal.secondary, Align::Left);
            t.line_height = font::FOOTNOTE_LINE;
            t.max_width = w - 32.0;
            t.lines = 3;
            p.text(Layer::Content, t);
            y += list::FOOTER + if f.chars().count() > 46 { font::FOOTNOTE_LINE } else { 0.0 };
            self.list_footer_end = y;
        }
        y
    }

    /// UISwitch (read values): track colour springs ON 0.68 / OFF 0.4, knob travel critically damped 0.3, the knob
    /// lifts into a clear glass lens (58 × 38.33) while pressed and lands on release.
    fn draw_switch(&mut self, p: &mut Painter, h: Hit, on: bool, r: [f32; 4]) {
        let pal = self.pal;
        let dragging = self.switch_drag.is_some_and(|d| d.0 == h && d.3);
        let mut t = self.anim(Key::Switch(h), on as u8 as f32, spring::SWITCH_TRAVEL);
        if dragging {
            t = self.switch_knob;
        }
        // the well's colour (UISwitch's SwitchWellPosition: a 630 pt gradient strip slid on these springs, a linear mix):
        // the value, or while the knob is held the end it last turned to — dragged across, the well turns once the
        // finger is 4.5 pt past the far end, not at the middle (iOS labs rL9, rN3)
        let well_on = if self.switch_drag.is_some_and(|d| d.0 == h) { self.switch_well } else { on };
        let well = self.anim(Key::Well(h), well_on as u8 as f32, if well_on { spring::WELL_ON } else { spring::WELL_OFF });
        // lift / land are started by the touch (pointer_down, Ui::advance); drawing only reads the spring
        // the landing dips below 0 (iOS: the knob shrinks to 36 × 23.3 before settling at 37 × 24)
        let lift = self.val(Key::Press(h), 0.0).clamp(-0.2, 1.2);
        // jelly: lens x-scale = 1 + 0.000184 × knob speed (pt/s, signed) through damping 0.20 / response 0.5
        let knob_x = style::switch::TRAVEL * t;
        let mut jelly = 1.0;
        // keeps running until the stretch has settled (stopping it early made the lens jump as it landed)
        // (the jelly of every UIKit lens, read on the slider (rL5): the speed's change through a spring, y = 1 / x)
        // (one jelly, the last pressed switch's: the others on the page stay round)
        let owns = self.jelly_owner == Some(h);
        if owns && (self.down == Some(h) || lift.abs() > 0.001 || self.jelly.s.abs() > 1e-4 || self.jelly.v.abs() > 1e-3) {
            let dt = self.last_dt;
            let v = self.jelly_prev.map_or(0.0, |px| (knob_x - px) / dt);
            self.jelly_prev = Some(knob_x);
            self.jelly_vslow += (v - self.jelly_vslow) * (1.0 - (-dt / spring::SLIDER_JELLY_TAU).exp());
            let target = spring::SLIDER_JELLY_K * (v - self.jelly_vslow);
            let n = (dt / crate::motion::STEP).ceil().max(1.0);
            for _ in 0..n as u32 {
                self.jelly.step(target, spring::SLIDER_JELLY.0, spring::SLIDER_JELLY.1, dt / n);
            }
            jelly = 1.0 + self.jelly.s.clamp(-0.3, 0.3);
        } else if owns {
            self.jelly_vslow = 0.0;
        }
        p.rect(Layer::Content, r, [14.0; 4], style::mix(pal.switch_off, pal.switch_on, well));
        let k = style::switch::KNOB;
        let cx = r[0] + 2.0 + k[0] * 0.5 + style::switch::TRAVEL * t;
        let cy = r[1] + r[3] * 0.5;
        let l = style::switch::LENS;
        let bw = k[0] + (l[0] - k[0]) * lift;
        let kw = bw * jelly;
        let kh = (k[1] + (l[1] - k[1]) * lift) / jelly;
        let cx = cx - spring::SLIDER_JELLY_SHIFT * bw * (jelly - 1.0);
        // the white fill gives way to the lens (opacity 1 − lift)
        p.rect(Layer::Content, [cx - kw * 0.5, cy - kh * 0.5, kw, kh], [kh * 0.5; 4], [1.0, 1.0, 1.0, (1.0 - lift).clamp(0.0, 1.0)]);
        ctrl_log(&format!(
            "switch,{:.5},{:.3},{:.3},{:.3},{:.3},{:.4},{:.4},{:.4},{:.4}",
            self.time,
            cx - r[0],
            cy - r[1],
            kw,
            kh,
            (1.0 - lift).clamp(0.0, 1.0),
            lift,
            well,
            jelly
        ));
        if lift > 0.01 {
            let pl = lift.min(1.0);
            p.scene.glass.push(Material::switch_lens_gpu(pl, &Shape::capsule(kw, kh), [cx * p.scale, cy * p.scale]));
            // the lens's innerShadowView (rL3: 0.135 / 3.37 / 7.86 at the 1.12 peak = 0.12 / 3 / 7 × the lift)
            let lf = lift.clamp(0.0, 1.2);
            p.inner_shadow(Layer::Overlay, [cx - kw * 0.5, cy - kh * 0.5, kw, kh], kh * 0.5, 7.0 * lf, (3.0 * lf).max(0.3), [0.0, 0.0, 0.0, 0.12 * lf]);
        }
        p.hit(h, [r[0] - 6.0, r[1] - 8.0, r[2] + 12.0, r[3] + 16.0]);
    }

    // ---------------------------------------------------------------- Mods

    //
    // Laid out like iOS 26 Photos (read in ios26rt, rP4): a large title with a subtitle line, a segmented control for
    // the two parts (Photos: Years / Months / All), glass buttons at the top right (選取, …), a search circle beside
    // the tab bar (Photos: the search tab next to Library / Collections), and in select mode a toolbar in place of the
    // tab bar. Lists are iOS inset grouped sections; the tools at the end are Photos' "Utilities" rows.

    fn page_mods(&mut self, p: &mut Painter) {
        let snap = self.snap.clone();
        let mc = snap.settings.version.clone();
        let loading = snap.mods.iter().filter(|m| m.loads).count();
        let sub = match self.mods.tab {
            super::mods::Tab::Installed => format!("{mc} · {} 個模組，{loading} 個會載入", snap.mods.len()),
            super::mods::Tab::Explore => format!("{mc} · Modrinth"),
        };
        let (x, w, y) = self.page_head(p, "模組", Some(&sub));
        let mut y = y + 2.0;
        self.mods_top_buttons(p, x, w);
        let tab = self.mods.tab as usize;
        // a control sized to its segments (UIKit's intrinsic width on a wide screen), centred in the column
        let sw = (2.0 * 130.0f32).min(w);
        y = self.segmented(p, [x + (w - sw) * 0.5, y, sw, 32.0], &["已安裝", "探索"], tab, 0, Hit::ModTab) + 6.0;
        y = match self.mods.tab {
            super::mods::Tab::Installed => self.mods_installed(p, x, w, y, &snap),
            super::mods::Tab::Explore => self.mods_explore(p, x, w, y, &snap),
        };
        self.page_top(p, "模組");
        // room for the search accessory above the tab bar
        self.page_end(y + 56.0);
    }

    /// iOS 26 navigation bar items (rK1 nav): 44 pt glass platters (r 22) on the title row, the item 36 pt inside; a
    /// text item's platter is its title + 12 pt, at least 44 (Body 14 regular).
    fn mods_top_buttons(&mut self, p: &mut Painter, x: f32, w: f32) {
        let pal = self.pal;
        let y0 = Self::nav_item_y(TOP - self.scroll[self.page()].value);
        let right = x + w;
        // "…": a 44 pt glass circle; "選取" / "完成": a platter left of it
        let more = [right - 44.0, y0, 44.0, 44.0];
        // the navigation bar's items are one glass group (NavigationBarPlatterContainer, smoothness 12)
        self.glass_group = Some((crate::glass::GROUP_NAV, crate::glass::SMOOTH_BAR));
        let xf = self.glass_button(p, Hit::ModMore, Material::bar(44.0, p.light), more);
        p.icon(Layer::Overlay, Icon::Ellipsis, xf.at(22.0, 22.0), 18.0 * xf.s(), xf.ink);
        if self.mods.tab == super::mods::Tab::Installed {
            let t = if self.mods.selecting { "完成" } else { "選取" };
            // a text item of a real app's navigation bar (read 2026-12-11 with iOS in Chinese: Clock's and Reminders'
            // 「編輯」 is Body 17 bold, 34 pt wide, in a 66 × 44 glass platter — the text + 32 (12 + 4 a side); English
            // "Edit" 32 → 64): the text + 32, at least 44
            let tw = (p.measure(t, font::TITLE3, Weight::Semibold) + 32.0).max(44.0);
            let sel = [more[0] - 8.0 - tw, y0, tw, 44.0];
            let xf = self.glass_button(p, Hit::ModSelect, Material::bar(44.0, p.light), sel);
            let c = if self.mods.selecting { pal.tint } else { xf.ink };
            let o = xf.at(tw * 0.5, (44.0 - 20.333) * 0.5);
            let mut lt = xf.label(t, o, font::TITLE3, Weight::Semibold, c, Align::Center);
            lt.line_height = 20.333 * xf.s();
            p.text(Layer::Overlay, lt);
        }
        self.glass_group = None;
    }

    /// A 44 pt navigation item centred on the large title's line (31 pt, 37 tall) whose top is `title_y`.
    fn nav_item_y(title_y: f32) -> f32 {
        title_y + 37.0 * 0.5 - 22.0
    }

    /// UISegmentedControl as iOS 26 draws it (lab rG1): a 32 pt capsule track, equal segments, the selection a capsule
    /// inset 2 pt (UIKit makes it a liquid lens, 116 × 28 in a 361 pt control); the selection glides on a spring.
    /// Returns the y below it.
    fn segmented(&mut self, p: &mut Painter, r: [f32; 4], labels: &[&str], sel: usize, group: u8, hit: fn(u8) -> Hit) -> f32 {
        let pal = self.pal;
        // UISegmentedControl (rA1 / rA3): the segments split the whole width, the selection is its segment inset 2 pt
        // on every side (a 361 × 32 control: segments 120 / 120 / 121, the lens 116 × 28 at +2)
        let n = labels.len().max(1) as f32;
        let seg_w = r[2] / n;
        self.seg_geom[(group as usize).min(super::SEGMENTED - 1)] = (r, labels.len());
        // pressed on the selected segment and slid, the lens is the finger's (Ui::pointer_move); otherwise it springs
        let pos = match self.seg_drag_at(group) {
            Some(x) => (x - r[0]) / seg_w - 0.5,
            None => self.anim(Key::Segment(group), sel as f32, spring::SEGMENT),
        };
        let track = if pal.light { [0.4627, 0.4627, 0.502, 0.12] } else { [0.4627, 0.4627, 0.502, 0.24] };
        p.rect(Layer::Content, r, [r[3] * 0.5; 4], track);
        let thumb = [r[0] + seg_w * pos + 2.0, r[1] + 2.0, seg_w - 4.0, r[3] - 4.0];
        // the selection is a _UILiquidLensView (rA1): a touch lifts it into a clear lens 1.3 × as wide and 1.55 × as
        // tall (76 × 28 → 98.8 × 43.2) on the lens springs, stretched by its speed on the way (x 0.87 … 1.10, y = 2 − x)
        // and landed again when it has arrived
        let lift = (0..labels.len()).map(|i| self.val(Key::Press(hit(i as u8)), 0.0)).fold(0.0f32, f32::max).clamp(-0.2, 1.2);
        let gi = (group as usize).min(super::SEGMENTED - 1);
        let cx = thumb[0] + thumb[2] * 0.5;
        let mut jelly = 1.0;
        if lift.abs() > 0.001 || self.seg_jelly[gi].s.abs() > 1e-4 || self.seg_jelly[gi].v.abs() > 1e-3 {
            let dt = self.last_dt;
            let v = self.seg_prev[gi].map_or(0.0, |px| (cx - px) / dt);
            self.seg_vslow[gi] += (v - self.seg_vslow[gi]) * (1.0 - (-dt / spring::SLIDER_JELLY_TAU).exp());
            let target = spring::SLIDER_JELLY_K * (v - self.seg_vslow[gi]);
            let steps = (dt / crate::motion::STEP).ceil().max(1.0);
            for _ in 0..steps as u32 {
                self.seg_jelly[gi].step(target, spring::SLIDER_JELLY.0, spring::SLIDER_JELLY.1, dt / steps);
            }
            jelly = 1.0 + self.seg_jelly[gi].s.clamp(-0.3, 0.3);
        } else {
            self.seg_vslow[gi] = 0.0;
        }
        self.seg_prev[gi] = Some(cx);
        let l = lift.max(0.0);
        // lifted it is the resting selection plus 24 × 16 pt (rN1: 116 × 28 → 140 × 44, 126 × 28 → 150 × 44)
        let bw = thumb[2] + 24.0 * l;
        let (kw, kh) = (bw * jelly, (thumb[3] + 16.0 * l) / jelly);
        let cx = cx - spring::SLIDER_JELLY_SHIFT * bw * (jelly - 1.0);
        let cy = thumb[1] + thumb[3] * 0.5;
        // at rest the lens shows a fill: dark (235, 235, 245) at 0.3 (rA3, the lens's own background view), light white
        let thumb_c = if pal.light { [1.0, 1.0, 1.0, 1.0] } else { [0.9216, 0.9216, 0.9608, 0.3] };
        // the resting fill gives way to the lens (opacity 1 − lift, as the switch's knob)
        let fill_a = (1.0 - lift).clamp(0.0, 1.0);
        let kr = [cx - kw * 0.5, cy - kh * 0.5, kw, kh];
        p.rect(Layer::Content, [kr[0], kr[1] + 1.0, kr[2], kr[3]], [kh * 0.5; 4], [0.0, 0.0, 0.0, if pal.light { 0.06 * fill_a } else { 0.0 }]);
        p.rect(Layer::Content, kr, [kh * 0.5; 4], style::with_alpha(thumb_c, fill_a));
        if l > 0.001 {
            p.scene.glass.push(Material::segment_lens_gpu(l.min(1.0), &Shape::capsule(kw, kh), [cx * p.scale, cy * p.scale]));
            // its innerShadowView, as every UIKit lens (rL7: 0.12 / 3 / (0, 7))
            let lf = l.min(1.2);
            p.inner_shadow(Layer::Overlay, kr, kh * 0.5, 7.0 * lf, (3.0 * lf).max(0.3), [0.0, 0.0, 0.0, 0.12 * lf]);
        }
        // slid by its lens, the bold label is the one under the lens (rN2)
        let bold = self.seg_drag_at(group).map_or(sel, |x| (((x - r[0]) / seg_w).floor().max(0.0) as usize).min(labels.len().saturating_sub(1)));
        for (i, l) in labels.iter().enumerate() {
            let cx = r[0] + seg_w * (i as f32 + 0.5);
            let on = i == bold;
            // a held segment that is not selected dims its label (rN1)
            let la = self.seg_label_alpha(group, i as u8);
            // iOS 26 (lab rG1): 13 pt, the selected segment bold, the others semibold
            p.text(
                Layer::Content,
                label(
                    *l,
                    cx,
                    r[1] + (r[3] - 15.67) * 0.5,
                    13.0,
                    if on { Weight::Bold } else { Weight::Semibold },
                    style::with_alpha(pal.label, la),
                    Align::Center,
                ),
            );
            p.hit(hit(i as u8), [r[0] + seg_w * i as f32, r[1], seg_w, r[3]]);
        }
        r[1] + r[3]
    }

    /// 已安裝 as cards: status cards (problems, updates), each group's mods as App Store lockups in two columns with
    /// the switch at the end, and the tools as an app-icon grid — no grouped (Settings) list.
    fn mods_installed(&mut self, p: &mut Painter, x: f32, w: f32, mut y: f32, snap: &crate::core::Snapshot) -> f32 {
        let pal = self.pal;
        // work in progress: one card each
        for o in snap.mod_ops.iter().take(3) {
            y += 12.0;
            let r = [x, y, w, 56.0];
            p.rect(Layer::Content, r, [18.0; 4], pal.cell);
            p.icon(Layer::Content, Icon::Download, [x + 30.0, y + 28.0], 22.0, pal.tint);
            let t = p.fit_line(&o.title, font::BODY, Weight::Semibold, w - 140.0);
            p.text(Layer::Content, label(&t, x + 56.0, y + 11.0, font::BODY, Weight::Semibold, pal.label, Align::Left));
            let f = if o.total > 0 { (o.done as f32 / o.total as f32).clamp(0.0, 1.0) } else { 0.0 };
            let v = if o.queued {
                "等待中".to_string()
            } else if o.total > 0 {
                format!("{}%", (f * 100.0) as u32)
            } else {
                "處理中…".to_string()
            };
            p.text(Layer::Content, label(&v, x + w - 18.0, y + 11.0, font::FOOTNOTE, Weight::Regular, pal.secondary, Align::Right));
            p.rect(Layer::Content, [x + 56.0, y + 36.0, w - 74.0, 4.0], [2.0; 4], style::with_alpha(pal.secondary, 0.25));
            p.rect(Layer::Content, [x + 56.0, y + 36.0, (w - 74.0) * f, 4.0], [2.0; 4], pal.tint);
            y += 56.0;
        }
        // status: what needs the player, side by side
        let fatal = snap.mods.iter().filter(|m| !m.problems.is_empty()).count();
        let updatable: Vec<&crate::core::ModInfo> = snap.mods.iter().filter(|m| m.update.is_some() && m.locked.is_none() && m.loads).collect();
        let mut cards: Vec<StatusCard> = Vec::new();
        if fatal > 0 {
            cards.push(StatusCard {
                icon: Icon::Warning,
                color: TILE_ORANGE,
                title: format!("{fatal} 個模組有問題"),
                detail: snap.mod_problems.first().cloned().unwrap_or_default(),
                button: None,
                hit: Hit::ModProblemsRow,
            });
        }
        if !updatable.is_empty() {
            let names: Vec<&str> = updatable.iter().take(2).map(|m| m.name.as_str()).collect();
            let more = if updatable.len() > 2 { format!(" 等 {} 個", updatable.len()) } else { String::new() };
            cards.push(StatusCard {
                icon: Icon::UpdateCircle,
                color: TILE_BLUE,
                title: format!("{} 個可以更新", updatable.len()),
                detail: format!("{}{more}", names.join("、")),
                button: Some("更新"),
                hit: Hit::ModUpdateAll,
            });
        }
        if !cards.is_empty() {
            y += 14.0;
            let n = cards.len() as f32;
            let gap = 14.0;
            let cw = (w - gap * (n - 1.0)) / n;
            for (k, StatusCard { icon, color: col, title, detail: sub, button, hit }) in cards.into_iter().enumerate() {
                let r = [x + (cw + gap) * k as f32, y, cw, 76.0];
                // pressed like a glass button (UIFlexInteraction): lifted with its content, stretched toward the finger
                // and dragged along by it, its lights under the finger; let go it springs back from where it was
                let xf = self.flex_xf(p, hit, r, 22.0);
                let s = xf.s();
                let hv = self.anim(Key::Hover(hit), (self.hover == Some(hit) && self.down.is_none()) as u8 as f32, spring::DEFAULT);
                let fill = style::mix(pal.cell, pal.cell_hover, hv);
                p.rect(Layer::Content, xf.rect(), [22.0 * s; 4], fill);
                p.hit(hit, r);
                let c = xf.at(36.0, 38.0);
                p.rect(Layer::Content, [c[0] - 20.0 * s, c[1] - 20.0 * s, 40.0 * s, 40.0 * s], [20.0 * s; 4], col);
                p.icon(Layer::Content, icon, c, 22.0 * s, [1.0, 1.0, 1.0, 1.0]);
                // the content in the card's own coordinates, placed by the press
                let right = match button {
                    Some(b) => {
                        let tw = p.measure(b, 15.0, Weight::Bold) + 32.0;
                        let (bx, by) = (r[2] - 16.0 - tw, 38.0 - 15.0);
                        let pressed = self.down == Some(hit) && inside(r, self.pointer);
                        let bfill = if pal.light {
                            [0.4627, 0.4627, 0.502, if pressed { 0.24 } else { 0.12 }]
                        } else {
                            [0.4627, 0.4627, 0.502, if pressed { 0.36 } else { 0.24 }]
                        };
                        let bo = xf.at(bx, by);
                        p.rect(Layer::Content, [bo[0], bo[1], tw * xf.sx, 30.0 * xf.sy], [15.0 * s; 4], bfill);
                        p.text(Layer::Content, xf.label(b, xf.at(bx + tw * 0.5, by + 6.0), 15.0, Weight::Bold, pal.tint, Align::Center));
                        bx - 8.0
                    }
                    None => {
                        p.icon(Layer::Content, Icon::ChevronRight, xf.at(r[2] - 22.0, 38.0), 13.0 * s, pal.tertiary);
                        r[2] - 36.0
                    }
                };
                let tx = 68.0;
                let t = p.fit_line(&title, 15.0, Weight::Semibold, right - tx);
                // one line: centred on the icon; two: the detail under it
                let ty = if sub.is_empty() { 38.0 - 9.0 } else { 17.0 };
                p.text(Layer::Content, xf.label(&t, xf.at(tx, ty), 15.0, Weight::Semibold, pal.label, Align::Left));
                if !sub.is_empty() {
                    let sl = p.fit_line(&sub, font::FOOTNOTE, Weight::Regular, right - tx);
                    p.text(Layer::Content, xf.label(&sl, xf.at(tx, 41.0), font::FOOTNOTE, Weight::Regular, pal.secondary, Align::Left));
                }
            }
            y += 76.0;
        }
        if snap.mods.is_empty() {
            let installed = snap.versions.iter().any(|v| v.id == snap.settings.version && v.installed);
            let t = if installed { "這個版本還沒有模組" } else { "這個版本還沒安裝" };
            y = self.empty_state(p, x, w, y, Some(Icon::Puzzle), t, "到「探索」找模組，或把 .jar、.mrpack 拖進視窗");
        } else {
            let visible: Vec<String> = self.mods.visible(&snap.mods).iter().map(|m| m.file.clone()).collect();
            let index = |f: &str| snap.mods.iter().position(|m| m.file == f).unwrap_or(0);
            // a filter or search in effect: a chip that clears it
            if self.mods.filter != super::mods::Filter::All || !self.mods.installed_query.trim().is_empty() {
                let what = if self.mods.installed_query.trim().is_empty() {
                    format!("只顯示「{}」", self.mods.filter.name())
                } else {
                    format!("搜尋「{}」", self.mods.installed_query.trim())
                };
                y += 16.0;
                let tw = p.measure(&what, font::BODY, Weight::Medium);
                let r = [x, y, tw + 16.0 + 26.0, 34.0];
                p.rect(Layer::Content, r, [17.0; 4], style::with_alpha(pal.tint, 0.16));
                p.text(Layer::Content, label(&what, x + 16.0, y + (34.0 - font::BODY_LINE) * 0.5, font::BODY, Weight::Medium, pal.tint, Align::Left));
                p.icon(Layer::Content, Icon::Xmark, [x + 16.0 + tw + 13.0, y + 17.0], 11.0, pal.tint);
                p.hit(Hit::ModShowAll, r);
                y += 34.0;
            }
            for (title, src, foot) in [
                ("S1mp1e", ModSource::Glass, "液態玻璃是 S1mp1e 本體，不能關掉。"),
                ("推薦組合", ModSource::Recommended, "S1mp1e 測試過可以一起用的模組；關掉的不會被載入。"),
                ("我的模組", ModSource::User, "把 .jar 或 .mrpack 拖進視窗就能安裝。"),
            ] {
                let list: Vec<usize> = visible.iter().filter(|f| snap.mods[index(f)].source == src).map(|f| index(f)).collect();
                if list.is_empty() {
                    continue;
                }
                // the group: a Title 3 heading with its count, a line about it, then its cards
                y += 26.0;
                p.text(Layer::Content, label(title, x + 4.0, y, font::TITLE3, Weight::Bold, pal.label, Align::Left));
                let tw = p.measure(title, font::TITLE3, Weight::Bold);
                p.text(Layer::Content, label(list.len().to_string(), x + 4.0 + tw + 8.0, y + 3.0, font::BODY, Weight::Regular, pal.secondary, Align::Left));
                y += 26.0;
                if !self.mods.selecting {
                    p.text(Layer::Content, label(foot, x + 4.0, y, font::FOOTNOTE, Weight::Regular, pal.secondary, Align::Left));
                    y += 18.0;
                }
                y += 4.0;
                let (cols, gap, lh) = (if w >= 560.0 { 2 } else { 1 }, 28.0, 84.0);
                let cw = (w - gap * (cols as f32 - 1.0)) / cols as f32;
                let rows = list.len().div_ceil(cols);
                for (k, &i) in list.iter().enumerate() {
                    let r = [x + (cw + gap) * (k % cols) as f32, y + lh * (k / cols) as f32, cw, lh];
                    if r[1] > self.size[1] + 20.0 || r[1] + lh < -20.0 {
                        continue;
                    }
                    self.mod_card(p, r, i, &snap.mods[i], k / cols + 1 < rows);
                }
                y += lh * rows as f32;
            }
            if visible.is_empty() {
                p.text(Layer::Content, label("沒有符合的模組", x + w * 0.5, y + 40.0, font::BODY, Weight::Regular, pal.secondary, Align::Center));
                y += 80.0;
            }
        }
        // the tools as an app-icon grid (Photos' Utilities, laid out like the Home Screen)
        if !self.mods.selecting {
            let dups = snap.mods.iter().filter(|m| m.copies > 1).count();
            let tool = |icon, color, name, hit| Tool { icon, color, name, badge: None, hit };
            let mut tools: Vec<Tool> = Vec::new();
            if dups > 0 {
                tools.push(Tool { badge: Some(dups.to_string()), ..tool(Icon::Doc, TILE_ORANGE, "重複項目", Hit::ModTool(0)) });
            }
            if snap.mod_undo.is_some() {
                tools.push(tool(Icon::Undo, TILE_GRAY, "復原變更", Hit::ModTool(1)));
            }
            if !snap.copy_sources.is_empty() {
                tools.push(tool(Icon::Refresh, TILE_GREEN, "從其他版本補齊", Hit::ModTool(2)));
            }
            tools.extend([
                tool(Icon::Download, TILE_BLUE, "匯入", Hit::ModTool(3)),
                tool(Icon::Share, TILE_BLUE, "匯出整合包", Hit::ModTool(4)),
                tool(Icon::Share, TILE_INDIGO, "匯出整套", Hit::ModTool(5)),
                tool(Icon::Link, TILE_TEAL, "複製分享碼", Hit::ModTool(6)),
                tool(Icon::Doc, TILE_TEAL, "貼上分享碼", Hit::ModTool(7)),
                tool(Icon::UpdateCircle, TILE_BLUE, "檢查更新", Hit::ModTool(8)),
                tool(Icon::Folder, TILE_BLUE, "打開資料夾", Hit::OpenMods),
            ]);
            y += 30.0;
            p.text(Layer::Content, label("工具", x + 4.0, y, font::TITLE3, Weight::Bold, pal.label, Align::Left));
            y += 38.0;
            let cols = if w >= 560.0 { 6 } else { 4 };
            let colw = w / cols as f32;
            let (tile, cellh) = (56.0, 96.0);
            for (k, Tool { icon, color: col, name, badge, hit }) in tools.iter().enumerate() {
                let cell = [x + colw * (k % cols) as f32, y + cellh * (k / cols) as f32, colw, cellh];
                let tr = [cell[0] + (colw - tile) * 0.5, cell[1], tile, tile];
                let pressed = self.down == Some(*hit) && inside(cell, self.pointer);
                p.rect(Layer::Content, tr, [tile * 0.2237; 4], if pressed { style::mix(*col, [0.0, 0.0, 0.0, 1.0], 0.25) } else { *col });
                p.icon(Layer::Content, *icon, [tr[0] + tile * 0.5, tr[1] + tile * 0.5], 28.0, [1.0, 1.0, 1.0, 1.0]);
                if let Some(b) = badge {
                    // a count, as an app icon's badge
                    let bw = (p.measure(b, 12.0, Weight::Semibold) + 12.0).max(22.0);
                    p.rect(Layer::Content, [tr[0] + tile - bw * 0.5 - 2.0, tr[1] - 8.0, bw, 22.0], [11.0; 4], pal.red);
                    p.text(Layer::Content, label(b, tr[0] + tile - 2.0, tr[1] - 5.0, 12.0, Weight::Semibold, [1.0, 1.0, 1.0, 1.0], Align::Center));
                }
                let t = p.fit_line(name, font::FOOTNOTE, Weight::Regular, colw - 8.0);
                p.text(Layer::Content, label(&t, cell[0] + colw * 0.5, tr[1] + tile + 8.0, font::FOOTNOTE, Weight::Regular, pal.label, Align::Center));
                p.hit(*hit, cell);
            }
            y += cellh * tools.len().div_ceil(cols) as f32;
            let now = crate::core::util::now_secs();
            let checked = if snap.updates_checked > 0 {
                format!("上次檢查更新：{}", super::mods::ago_text(snap.updates_checked, now))
            } else {
                "還沒檢查過更新".into()
            };
            let mut notes = vec![snap.mod_status.clone().unwrap_or(checked)];
            if let Some(u) = &snap.mod_undo {
                notes.push(format!("「復原變更」會復原：{u}"));
            }
            for n in notes {
                let t = p.fit_line(&n, font::FOOTNOTE, Weight::Regular, w - 8.0);
                p.text(Layer::Content, label(&t, x + 4.0, y, font::FOOTNOTE, Weight::Regular, pal.secondary, Align::Left));
                y += 18.0;
            }
        }
        y
    }

    /// An installed mod as a lockup: its picture (faded when it does not load), name and badges, version · source ·
    /// when, what is wrong with it (or what it is), and its switch (「必要」 when it cannot be turned off). In select
    /// mode a circle leads and the switch goes.
    fn mod_card(&mut self, p: &mut Painter, r: [f32; 4], i: usize, m: &crate::core::ModInfo, sep: bool) {
        use crate::core::ModOrigin;
        let pal = self.pal;
        let hit = Hit::ModRow(i as u16);
        let hovered = self.hover == Some(hit) && self.down.is_none();
        let hv = self.anim(Key::Hover(hit), (hovered as u8) as f32, spring::DEFAULT);
        let pressed = self.down == Some(hit) && inside(r, self.pointer);
        let hl = if pressed { 1.0 } else { 0.6 * hv };
        if hl > 0.01 {
            p.rect(Layer::Content, [r[0] - 10.0, r[1] + 3.0, r[2] + 20.0, r[3] - 6.0], [18.0; 4], with_a(pal.fill, hl));
        }
        p.hit(hit, r);
        let mut x0 = r[0];
        if self.mods.selecting {
            let on = self.mods.selected.contains(&m.file);
            p.icon(
                Layer::Content,
                if on { Icon::SelectedCircle } else { Icon::SelectRing },
                [x0 + 12.0, r[1] + r[3] * 0.5],
                24.0,
                if on { pal.tint } else { pal.tertiary },
            );
            x0 += 34.0;
        }
        let live = m.enabled && m.loads;
        let fade = if live { 1.0 } else { 0.45 };
        let is = 60.0;
        let ir = [x0, r[1] + (r[3] - is) * 0.5, is, is];
        let rad = is * 0.2237;
        let pictured = m.icon.as_ref().is_some_and(|src| p.picture(Layer::Content, ir, src, rad, fade));
        if !pictured {
            let (icon, tile) = match m.source {
                ModSource::Glass => (Icon::Sparkles, TILE_ORANGE),
                ModSource::Recommended => (Icon::Puzzle, TILE_INDIGO),
                ModSource::User => (Icon::Puzzle, TILE_GRAY),
            };
            p.rect(Layer::Content, ir, [rad; 4], with_a(tile, fade));
            p.icon(Layer::Content, icon, [ir[0] + is * 0.5, ir[1] + is * 0.5], 28.0, [1.0, 1.0, 1.0, fade]);
        }
        let right = r[0] + r[2];
        let mut used = 0.0;
        if !self.mods.selecting {
            if m.required {
                p.text(
                    Layer::Content,
                    label("必要", right, r[1] + (r[3] - font::BODY_LINE) * 0.5, font::FOOTNOTE, Weight::Regular, pal.secondary, Align::Right),
                );
                used = p.measure("必要", font::FOOTNOTE, Weight::Regular) + 8.0;
            } else {
                let sw = style::switch::SIZE;
                let sr = [right - sw[0], r[1] + (r[3] - sw[1]) * 0.5, sw[0], sw[1]];
                self.draw_switch(p, Hit::ModSwitch(i as u16), m.enabled, sr);
                used = sw[0] + 10.0;
            }
        }
        let tx = ir[0] + is + 12.0;
        let maxw = (right - used - 6.0 - tx).max(40.0);
        // name, then its badges while there is room
        let mut badges: Vec<(String, [f32; 4])> = Vec::new();
        if m.update.is_some() {
            badges.push(("有更新".into(), pal.tint));
        }
        if m.locked.is_some() {
            badges.push(("已鎖定".into(), pal.secondary));
        }
        if m.copies > 1 {
            badges.push((format!("重複 ×{}", m.copies), pal.warning));
        }
        if !m.dep_of.is_empty() {
            badges.push(("前置".into(), TILE_TEAL));
        }
        let name = p.fit_line(&m.name, font::BODY, Weight::Semibold, maxw);
        p.text(Layer::Content, label(&name, tx, r[1] + 15.0, font::BODY, Weight::Semibold, if live { pal.label } else { pal.secondary }, Align::Left));
        let mut bx = tx + p.measure(&name, font::BODY, Weight::Semibold) + 8.0;
        for (t, c) in &badges {
            let bw = p.measure(t, 12.0, Weight::Semibold) + 12.0;
            if bx + bw > tx + maxw {
                break;
            }
            let br = [bx, r[1] + 15.0 + (font::BODY_LINE - 18.0) * 0.5, bw, 18.0];
            p.rect(Layer::Content, br, [9.0; 4], style::with_alpha(*c, 0.16 * c[3]));
            p.text(Layer::Content, label(t, bx + 6.0, br[1] + 1.5, 12.0, Weight::Semibold, *c, Align::Left));
            bx += bw + 5.0;
        }
        // version · where it came from · when
        let now = crate::core::util::now_secs();
        let mut parts = Vec::new();
        if !m.version.is_empty() {
            parts.push(format!("v{}", m.version));
        }
        parts.push(
            match m.origin {
                ModOrigin::Launcher => "S1mp1e",
                ModOrigin::Modrinth => "Modrinth",
                ModOrigin::Manual => "手動加入",
            }
            .to_string(),
        );
        if m.added > 0 {
            parts.push(super::mods::ago_text(m.added, now));
        }
        let l2 = p.fit_line(&parts.join(" · "), font::FOOTNOTE, Weight::Regular, maxw);
        p.text(Layer::Content, label(&l2, tx, r[1] + 35.0, font::FOOTNOTE, Weight::Regular, pal.secondary, Align::Left));
        // what is wrong with it, a note, or what it is
        let (l3, c3) = match (&m.note, m.problems.first()) {
            (_, Some(pb)) => (pb.clone(), pal.red),
            (Some(n), None) => (n.clone(), pal.secondary),
            _ => (m.description.clone().unwrap_or_else(|| m.authors.join("、")), pal.tertiary),
        };
        if !l3.is_empty() {
            let l3 = p.fit_line(&l3, font::FOOTNOTE, Weight::Regular, maxw);
            p.text(Layer::Content, label(&l3, tx, r[1] + 52.0, font::FOOTNOTE, Weight::Regular, c3, Align::Left));
        }
        if sep {
            p.rect(Layer::Content, [tx, r[1] + r[3] - 0.5, right - tx, 0.5], [0.0; 4], pal.separator);
        }
    }

    fn mods_explore(&mut self, p: &mut Painter, x: f32, w: f32, mut y: f32, snap: &crate::core::Snapshot) -> f32 {
        use crate::core::{ModKind, ModSort};
        let pal = self.pal;
        let kind = match self.mods.kind {
            ModKind::Mod => 0,
            ModKind::ResourcePack => 1,
            ModKind::Shader => 2,
        };
        let sw = (3.0 * 110.0f32).min(w);
        y = self.segmented(p, [x + (w - sw) * 0.5, y + 6.0, sw, 32.0], &["模組", "資源包", "光影"], kind, 1, Hit::ModKindSeg) + 6.0;
        let sort = if self.mods.explore_query.trim().is_empty() && self.mods.sort == ModSort::Relevance {
            "下載數".to_string()
        } else {
            super::mods::sort_name(self.mods.sort).to_string()
        };
        // categories B+C: Apple Music's tiles at rest, Mail's icon row once the page scrolls down — the tab bar's
        // minimize amount drives both, so they change together
        let m = self.anim(Key::CatsMin, if self.cats_min { 1.0 } else { 0.0 }, spring::BAR_MINIMIZE).clamp(0.0, 1.0);
        if m < 0.99 {
            // gone before the row takes its place
            p.text(Layer::Content, label("瀏覽分類", x + 4.0, y + 18.0, font::TITLE3, Weight::Bold, with_a(pal.label, (1.0 - 2.5 * m).max(0.0)), Align::Left));
        }
        y += 10.0 + 42.0 * (1.0 - m);
        let y_cats = y;
        y += self.cats_height(m);
        // the list's title and its order (a pull-down button); in C the order is the circle at the end of the row
        if m < 0.99 {
            let head = if !self.mods.explore_query.trim().is_empty() {
                "搜尋結果".to_string()
            } else {
                self.mods
                    .category
                    .as_deref()
                    .and_then(|c| super::mods::categories(self.mods.kind).iter().find(|(id, _)| *id == c).map(|(_, n)| n.to_string()))
                    .unwrap_or_else(|| "熱門".into())
            };
            let fade = (1.0 - 2.5 * m).max(0.0);
            p.text(Layer::Content, label(&head, x + 4.0, y + 12.0, font::TITLE3, Weight::Bold, with_a(pal.label, fade), Align::Left));
            let t = format!("依{sort}");
            let tw = p.measure(&t, font::BODY, Weight::Regular);
            let r = [x + w - 4.0 - tw - 22.0, y + 8.5, tw + 22.0, 28.0];
            let morphing = self.menu.as_ref().is_some_and(|mm| mm.trigger_hit == Some(Hit::ModSortRow));
            if !morphing {
                p.text(
                    Layer::Content,
                    label(&t, r[0], r[1] + (28.0 - font::BODY_LINE) * 0.5, font::BODY, Weight::Regular, with_a(pal.tint, fade), Align::Left),
                );
                p.icon(Layer::Content, Icon::UpDown, [r[0] + tw + 12.0, r[1] + 14.0], 14.0, with_a(pal.tint, fade));
            }
            if fade > 0.5 {
                p.hit(Hit::ModSortRow, r);
                let tc = TriggerContent {
                    text: t.clone(),
                    text_at: [0.0, (28.0 - font::BODY_LINE) * 0.5],
                    size: font::BODY,
                    weight: Weight::Regular,
                    color: pal.tint,
                    icon: Some((Icon::UpDown, [tw + 12.0, 14.0], 14.0, pal.tint)),
                };
                self.triggers.push((Hit::ModSortRow, r, tc));
            }
        }
        y += 12.0 + 34.0 * (1.0 - m);
        let end = self.explore_results(p, x, w, y, snap);
        // the categories last: pinned under the inline title they cover the list scrolling beneath
        self.explore_cats(p, x, w, y_cats, m);
        end
    }

    /// An installed mod's sheet: what it is, what is wrong with it, and what can be done.
    /// A world's sheet: what it is, and 開始 / 備份 / 還原 / 在檔案總管顯示.
    fn world_detail(&mut self, folder: &str) -> SheetContent {
        use super::mods::SheetAct;
        let pal = self.pal;
        let Some(wd) = self.world.worlds.iter().find(|w| w.folder == folder).cloned() else {
            self.mods.sheet_acts = vec![SheetAct::Close];
            return ("找不到這個世界".into(), "它可能已經被移走了。".into(), vec![("關閉".into(), pal.label, false)]);
        };
        let now = crate::core::util::now_secs();
        let version = if wd.version.is_empty() { "版本不明".to_string() } else { wd.version.clone() };
        let mut body = format!(
            "{} · {} · {}\n{} · 上次遊玩 {}",
            super::world::mode_name(wd.mode, wd.hardcore),
            version,
            super::world::size_text(wd.size),
            wd.folder,
            super::mods::ago_text(wd.last_played, now)
        );
        let mut buttons = Vec::new();
        let mut acts = Vec::new();
        if wd.in_use {
            body.push_str("\n這個世界正在遊戲裡開著。");
        } else {
            buttons.push(("開始".to_string(), pal.tint, true));
            acts.push(SheetAct::Cmd(Command::PlayWorld(wd.folder.clone())));
            buttons.push(("立即備份".into(), pal.tint, false));
            acts.push(SheetAct::Cmd(Command::BackupWorld(wd.folder.clone())));
            if let Some((zip, t, _)) = wd.backups.first() {
                buttons.push((format!("還原 {} 的備份", super::mods::ago_text(*t, now)), pal.red, false));
                acts.push(SheetAct::Cmd(Command::RestoreWorld(zip.clone())));
                body.push_str("\n還原會把目前的世界改名保留在旁邊。");
            }
            // a converted copy for another version (the original stays)
            for to in crate::core::worldconv::TARGETS.iter().filter(|t| **t != wd.version) {
                buttons.push((format!("轉換成 {to} 的副本"), pal.tint, false));
                acts.push(SheetAct::Cmd(Command::ConvertWorld { folder: wd.folder.clone(), to: to.to_string() }));
            }
        }
        buttons.push(("在檔案總管顯示".into(), pal.tint, false));
        acts.push(SheetAct::Cmd(Command::Open(Place::Reveal(self.snap.game_dir.join("saves").join(&wd.folder).join("level.dat")))));
        buttons.push(("關閉".into(), pal.label, false));
        acts.push(SheetAct::Close);
        self.mods.sheet_acts = acts;
        (wd.name.clone(), body, buttons)
    }

    fn mod_detail(&mut self, file: &str) -> SheetContent {
        use super::mods::SheetAct;
        let pal = self.pal;
        let snap = self.snap.clone();
        let Some(m) = snap.mods.iter().find(|m| m.file == file).cloned() else {
            self.mods.sheet_acts = vec![SheetAct::Close];
            return ("找不到這個模組".into(), "它可能已經被移走了。".into(), vec![("關閉".into(), pal.label, false)]);
        };
        let now = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0);
        let mut body = Vec::new();
        body.push(format!("版本 {}", if m.version.is_empty() { "不明".to_string() } else { format!("v{}", m.version) }));
        body.push(format!("檔案 {}（{}）", m.file, super::mods::size_text(m.size)));
        let origin = match m.origin {
            crate::core::ModOrigin::Launcher => "S1mp1e 放的",
            crate::core::ModOrigin::Modrinth => "Modrinth",
            crate::core::ModOrigin::Manual => "手動加入",
        };
        body.push(format!("來源 {origin} · {}加入", super::mods::ago_text(m.added, now)));
        if let Some(r) = &m.locked {
            body.push(if r.is_empty() { "已鎖定版本".into() } else { format!("已鎖定版本：{r}") });
        }
        if !m.dep_of.is_empty() {
            body.push(format!("是「{}」的前置模組", m.dep_of.join("、")));
        }
        if let Some(n) = &m.note {
            body.push(n.clone());
        }
        for pr in m.problems.iter().skip(1) {
            body.push(pr.clone());
        }
        if let Some(d) = &m.description {
            let shown = match self.mods.translated.get(d) {
                Some(Some(t)) => t.clone(),
                Some(None) => format!("{d}（翻譯中…）"),
                None => d.clone(),
            };
            body.push(String::new());
            body.push(shown);
        }
        let mut btns = Vec::new();
        let mut acts = Vec::new();
        if let Some(u) = &m.update {
            btns.push((format!("更新到 v{u}"), pal.tint, true));
            acts.push(SheetAct::Cmd(Command::UpdateMods { files: vec![m.file.clone()], unlock: false }));
        }
        if let Some(r) = &m.rollback {
            btns.push((format!("退回 v{r}"), pal.label, false));
            acts.push(SheetAct::Cmd(Command::RollbackMod(m.file.clone())));
        }
        btns.push((if m.locked.is_some() { "解除鎖定".into() } else { "鎖定這個版本".into() }, pal.label, false));
        acts.push(SheetAct::Cmd(Command::LockMod { file: m.file.clone(), lock: m.locked.is_none(), reason: String::new() }));
        if !m.required {
            btns.push((if m.enabled { "停用".into() } else { "啟用".into() }, pal.label, false));
            acts.push(SheetAct::Cmd(Command::SetModEnabled { file: m.file.clone(), enabled: !m.enabled }));
        }
        let path = snap.game_dir.join("s1mp1e").join("instances").join(&snap.settings.version).join("mods").join(&m.file);
        btns.push(("在檔案總管中顯示".into(), pal.label, false));
        acts.push(SheetAct::Cmd(Command::Open(Place::Reveal(path))));
        if let Some(p) = &m.project {
            btns.push(("在 Modrinth 查看".into(), pal.label, false));
            acts.push(SheetAct::Url(format!("https://modrinth.com/project/{p}")));
        }
        if !m.required {
            btns.push(("刪除".into(), pal.red, false));
            acts.push(SheetAct::Cmd(Command::DeleteMods { files: vec![m.file.clone()], force: false }));
        }
        btns.push(("關閉".into(), pal.label, false));
        acts.push(SheetAct::Close);
        self.mods.sheet_acts = acts;
        (m.name.clone(), body.join("\n"), btns)
    }

    /// A Modrinth project's sheet (from the explore list): its description, numbers, dependencies, and getting it.
    fn project_detail(&mut self, id: &str) -> SheetContent {
        use super::mods::SheetAct;
        let pal = self.pal;
        let snap = self.snap.clone();
        let hit = self.mods.hits.iter().find(|h| h.project == id).cloned();
        let view = self.mods.project.clone().filter(|v| v.project == id);
        let title = view.as_ref().map(|v| v.title.clone()).filter(|t| !t.is_empty()).or_else(|| hit.as_ref().map(|h| h.title.clone())).unwrap_or_default();
        let mut body = Vec::new();
        let desc =
            view.as_ref().map(|v| v.description.clone()).filter(|d| !d.is_empty()).or_else(|| hit.as_ref().map(|h| h.description.clone())).unwrap_or_default();
        if !desc.is_empty() {
            body.push(match self.mods.translated.get(&desc) {
                Some(Some(t)) => t.clone(),
                Some(None) => format!("{desc}（翻譯中…）"),
                None => desc.clone(),
            });
        }
        if let Some(v) = &view {
            if let Some(e) = &v.error {
                body.push(format!("無法讀取專案：{e}"));
            } else {
                body.push(String::new());
                body.push(format!("{}次下載 · {}人追蹤", super::mods::count_text(v.downloads), super::mods::count_text(v.followers)));
                match v.versions.first() {
                    Some(n) => body.push(format!("{} 可用的版本 {} 個，最新 {}", snap.settings.version, v.versions.len(), n.number)),
                    None => body.push(format!("沒有支援 {} 的版本", snap.settings.version)),
                }
                let req: Vec<&str> = v.dependencies.iter().filter(|(_, k)| k == "required").map(|(t, _)| t.as_str()).collect();
                if !req.is_empty() {
                    body.push(format!("需要：{}（會一起安裝）", req.join("、")));
                }
                let bad: Vec<&str> = v.dependencies.iter().filter(|(_, k)| k == "incompatible").map(|(t, _)| t.as_str()).collect();
                if !bad.is_empty() {
                    body.push(format!("不相容：{}", bad.join("、")));
                }
            }
        } else {
            body.push(String::new());
            body.push("讀取中…".into());
        }
        let installed = snap.installed_projects.iter().any(|p| p == id);
        let mut btns = Vec::new();
        let mut acts = Vec::new();
        let has_version = view.as_ref().is_none_or(|v| !v.versions.is_empty());
        if !installed && has_version {
            btns.push(("取得".into(), pal.tint, true));
            acts.push(SheetAct::Cmd(Command::InstallProject {
                kind: self.mods.kind,
                project: id.to_string(),
                title: title.clone(),
                version: None,
                unlock: false,
            }));
        }
        if self.mods.kind == crate::core::ModKind::Mod {
            btns.push(("安裝到所有已安裝的版本".into(), pal.label, false));
            acts.push(SheetAct::Cmd(Command::InstallEverywhere { project: id.to_string(), title: title.clone(), confirmed: false }));
        }
        let slug =
            view.as_ref().map(|v| v.slug.clone()).filter(|s| !s.is_empty()).or_else(|| hit.as_ref().map(|h| h.slug.clone())).unwrap_or_else(|| id.to_string());
        let kind = match self.mods.kind {
            crate::core::ModKind::Mod => "mod",
            crate::core::ModKind::ResourcePack => "resourcepack",
            crate::core::ModKind::Shader => "shader",
        };
        btns.push(("在 Modrinth 查看".into(), pal.label, false));
        acts.push(SheetAct::Url(format!("https://modrinth.com/{kind}/{slug}")));
        if let Some(src) = view.as_ref().and_then(|v| v.source_url.clone()) {
            btns.push(("原始碼".into(), pal.label, false));
            acts.push(SheetAct::Url(src));
        }
        btns.push(("關閉".into(), pal.label, false));
        acts.push(SheetAct::Close);
        self.mods.sheet_acts = acts;
        (title, body.join("\n"), btns)
    }

    /// The "…" menu: what the list shows and in which order (checked), then the actions.
    fn open_mods_menu(&mut self) {
        use super::mods::{Filter, MenuAct, Order};
        let snap = self.snap.clone();
        let mut items = Vec::new();
        let mut acts = Vec::new();
        if self.mods.tab == super::mods::Tab::Installed {
            for (f, n) in super::mods::ModsState::counts(&snap.mods) {
                if n == 0 && f != Filter::All && f != self.mods.filter {
                    continue;
                }
                let t = format!("{}（{n}）", f.name());
                items.push(if f == self.mods.filter { format!("✓ {t}") } else { t });
                acts.push(MenuAct::Filter(f));
            }
            items.push("—".into());
            acts.push(MenuAct::Separator);
            for o in Order::ALL {
                let t = format!("依{}排序", o.name());
                items.push(if o == self.mods.order { format!("✓ {t}") } else { t });
                acts.push(MenuAct::Order(o));
            }
            items.push("—".into());
            acts.push(MenuAct::Separator);
            items.push("全部啟用".into());
            acts.push(MenuAct::AllOn);
            items.push("全部停用".into());
            acts.push(MenuAct::AllOff);
            if snap.mods.iter().any(|m| m.copies > 1) {
                items.push("整理重複".into());
                acts.push(MenuAct::Dedupe);
            }
            items.push("檢查更新".into());
            acts.push(MenuAct::CheckUpdates);
            items.push("—".into());
            acts.push(MenuAct::Separator);
            items.push("儲存為方案…".into());
            acts.push(MenuAct::SaveProfile);
            for n in &self.snap.mod_profiles {
                items.push(format!("方案：{n}"));
                acts.push(MenuAct::ApplyProfile(n.clone()));
            }
            for n in &self.snap.mod_profiles {
                items.push(format!("刪除方案：{n}"));
                acts.push(MenuAct::DeleteProfile(n.clone()));
            }
        } else {
            items.push("重新整理".into());
            acts.push(MenuAct::Refresh);
        }
        self.mods.menu = acts;
        let a = self.anchor_of(Hit::ModMore);
        self.open_menu(MenuKind::ModMore, a, items, None, false, true, None, Some(Hit::ModMore));
    }

    /// Select mode: a glass toolbar where the tab bar was (iOS: the tab bar gives way to the selection's actions).
    fn mods_select_bar(&mut self, p: &mut Painter) {
        // iOS 26's toolbar (rK1 nav): no platter of its own — each item is its own 48 pt glass, a text item a capsule
        // 16 pt wider than its title each side (Body 17 semibold, tinted), on the tab bar's centre line (28 pt above the
        // bottom); the count stands as plain text at the start
        let pal = self.pal;
        let [w, h] = self.size;
        let n = self.mods.selected.len();
        let bw = crate::tabbar::SIZE[0] + 74.0;
        let r = [(w - bw) * 0.5, h - 28.0 - 48.0, bw, 48.0];
        let title = if n == 0 { "選擇模組".to_string() } else { format!("已選取 {n} 個") };
        p.text(Layer::Overlay, label(&title, r[0] + 4.0, r[1] + (48.0 - font::BODY_LINE) * 0.5, font::BODY, Weight::Semibold, pal.label, Align::Left));
        let acts = [("啟用", 0u8, pal.tint), ("停用", 1, pal.tint), ("更新", 2, pal.tint), ("刪除", 3, pal.red)];
        let mut x = r[0] + r[2];
        // the toolbar's items are one glass group (a floating toolbar's, smoothness 12): a pressed item swells into its
        // neighbour and merges with it
        self.glass_group = Some((crate::glass::GROUP_TOOLBAR, crate::glass::SMOOTH_BAR));
        for (t, k, c) in acts.iter().rev() {
            let tw = p.measure(t, font::TITLE3, Weight::Semibold) + 32.0;
            x -= tw;
            let br = [x, r[1], tw, 48.0];
            let on = n > 0;
            let xf = self.glass_lens(p, Hit::ModBar(*k), Material::bar(48.0, p.light), br, 1.0);
            let o = xf.at(tw * 0.5, (48.0 - 20.333) * 0.5);
            let mut lt = xf.label(t, o, font::TITLE3, Weight::Semibold, if on { *c } else { pal.tertiary }, Align::Center);
            lt.line_height = 20.333 * xf.s();
            p.text(Layer::Overlay, lt);
            if on {
                p.hit(Hit::ModBar(*k), br);
            }
            x -= 8.0;
        }
        self.glass_group = None;
    }

    /// The search field as the tab bar's bottom accessory (UITabAccessory, read rT1): 48 tall, as wide as the bar and
    /// 8 pt above it; when the bar minimizes it slides down into the bar's row. `a`: shown with the Mods page.
    fn mods_accessory(&mut self, p: &mut Painter, m: f32, a: f32) {
        let pal = self.pal;
        let [w, h] = self.size;
        let r0 = bar::accessory_rect(w, h, m);
        // coming and going with the Mods page: the glass grows in from 90 % as it fades in
        let k = 0.9 + 0.1 * a;
        let r = [r0[0] + r0[2] * (1.0 - k) * 0.5, r0[1] + r0[3] * (1.0 - k) * 0.5, r0[2] * k, r0[3] * k];
        // the accessory's own glass: the bar's family at its own height (iOS scales every length by the height), its
        // face (and the content on it) following the luma behind it
        let face = self.glass_face(super::LookKey::Hit(Hit::ModSearch), crate::glass::Adaptive::Bar, r0, r0[3], p.scale);
        let (ink, ink2) = super::Ui::glass_ink(face.look);
        let ink3 = style::mix(style::DARK.tertiary, style::LIGHT.tertiary, face.look);
        // in the tab bar's glass group (smoothness 6): it takes the bar's material, and the bar merges into it when
        // dragged up against it or while it slides into the minimized bar's row
        p.scene.glass.push(
            Material::bar(r0[3], p.light)
                .with_face(&face, r0[3])
                .to_gpu(&Shape::capsule(r[2], r[3]), [(r[0] + r[2] * 0.5) * p.scale, (r[1] + r[3] * 0.5) * p.scale], a)
                .grouped(crate::glass::GROUP_TAB_BAR, crate::glass::SMOOTH_TAB_BAR),
        );
        if a > 0.5 {
            p.hit(Hit::ModSearch, r);
        }
        let focused = self.field.as_ref().is_some_and(|f| f.hit == Hit::ModSearch);
        let explore = self.mods.tab == super::mods::Tab::Explore;
        let place = if explore { format!("搜尋 Modrinth {}", super::mods::kind_name(self.mods.kind)) } else { "搜尋已安裝的模組".to_string() };
        let (text, caret) = match &self.field {
            Some(f) if focused => (f.text.clone(), f.caret),
            _ => {
                let q = if explore { self.mods.explore_query.clone() } else { self.mods.installed_query.clone() };
                let c = q.len();
                (q, c)
            }
        };
        // Settings' bottom search bar (rA3): magnifyingglass 20.67 × 19.33 at +18 in labelColor, the text at +46.67 in
        // Body with the bold trait (Semibold), the placeholder in secondaryLabel
        let cy = r[1] + r[3] * 0.5;
        p.icon(Layer::Overlay, Icon::Search, [r[0] + 28.33, cy], 20.67, with_a(ink, a));
        let tx = r[0] + 46.67;
        let clip = [tx, r[1], (r[2] - 46.67 - 40.0).max(10.0), r[3]];
        let ty = cy - font::BODY_LINE * 0.5;
        let preedit = if focused { self.preedit.clone() } else { String::new() };
        let cut = caret.min(text.len());
        if text.is_empty() && preedit.is_empty() {
            let mut t = label(&place, tx, ty, font::BODY, Weight::Semibold, with_a(ink2, a), Align::Left);
            t.clip = Some(clip);
            p.text(Layer::Overlay, t);
        } else {
            let shown = format!("{}{}{}", &text[..cut], preedit, &text[cut..]);
            let mut t = label(&shown, tx, ty, font::BODY, Weight::Semibold, with_a(ink, a), Align::Left);
            t.clip = Some(clip);
            p.text(Layer::Overlay, t);
            if !preedit.is_empty() {
                // the input method's composing text is underlined
                let px = tx + p.measure(&text[..cut], font::BODY, Weight::Semibold);
                let pw = p.measure(&preedit, font::BODY, Weight::Semibold);
                p.rect(Layer::Overlay, [px, cy + 10.0, pw, 1.0], [0.0; 4], ink);
            }
            let c = [r[0] + r[2] - 22.0, cy];
            p.icon(Layer::Overlay, Icon::ClearCircle, c, 18.0, with_a(ink3, a));
            if a > 0.5 {
                p.hit(Hit::ModSearchClear, [c[0] - 16.0, c[1] - 16.0, 32.0, 32.0]);
            }
        }
        if focused {
            let ca = style::caret_alpha(self.time - self.caret_moved);
            if ca > 0.0 {
                let before = format!("{}{}", &text[..cut], preedit);
                let cx = tx + p.measure(&before, font::BODY, Weight::Semibold);
                p.rect(Layer::Overlay, [cx.min(clip[0] + clip[2]), cy - 10.0, 2.0, 20.0], [1.0; 4], style::with_alpha(pal.tint, ca));
            }
            // keep the query in step with the field (explore searches after a pause; installed filters at once)
            if explore {
                self.mods.typed(text, self.time);
            } else {
                self.mods.installed_query = text;
            }
        }
    }

    /// A category's icon and colour (the tiles' and chips' artwork, our own icons).
    /// A category's tile symbol and colour. Every category has its own symbol (2026-12-13, 「小圖示不要重複」: the
    /// resource-pack and shader categories all fell back to the puzzle piece, and three mod categories shared the
    /// sparkles) and its own iOS system colour (same day, 「為啥顏色都灰色」: they had all fallen back to the dark grey
    /// too) — no two tiles on one page share either; 實用 / 工具 keep the gear's grey (the Settings app's own colour).
    /// The same id on two pages (原版風格, 寫實 for packs and shaders) keeps one look.
    fn category_look(id: Option<&str>) -> (Icon, [f32; 4]) {
        const DARK: [f32; 4] = [0.388, 0.388, 0.4, 1.0];
        const GRAY: [f32; 4] = [0.557, 0.557, 0.576, 1.0];
        const ORANGE: [f32; 4] = [1.0, 0.584, 0.0, 1.0];
        const PINK: [f32; 4] = [1.0, 0.176, 0.333, 1.0];
        const RED: [f32; 4] = [1.0, 0.231, 0.188, 1.0];
        const GREEN: [f32; 4] = [0.204, 0.78, 0.349, 1.0];
        const MINT: [f32; 4] = [0.0, 0.78, 0.745, 1.0];
        const TEAL: [f32; 4] = [0.188, 0.69, 0.78, 1.0];
        const CYAN: [f32; 4] = [0.196, 0.678, 0.902, 1.0];
        const BLUE: [f32; 4] = [0.0, 0.478, 1.0, 1.0];
        const INDIGO: [f32; 4] = [0.345, 0.337, 0.839, 1.0];
        const PURPLE: [f32; 4] = [0.686, 0.322, 0.871, 1.0];
        const BROWN: [f32; 4] = [0.635, 0.518, 0.369, 1.0];
        match id {
            None => (Icon::Grid, GRAY),
            // 模組
            Some("optimization") => (Icon::Bolt, ORANGE),
            Some("utility") => (Icon::Gear, GRAY),
            Some("decoration") => (Icon::Sparkles, PINK),
            Some("adventure") => (Icon::Compass, GREEN),
            Some("technology") => (Icon::Chip, BLUE),
            Some("magic") => (Icon::Wand, PURPLE),
            Some("worldgen") => (Icon::Mountain, TEAL),
            Some("mobs") => (Icon::Paw, BROWN),
            Some("storage") => (Icon::Folder, INDIGO),
            Some("food") => (Icon::ForkKnife, RED),
            Some("equipment") => (Icon::Shield, CYAN),
            Some("transportation") => (Icon::Cart, MINT),
            Some("social") => (Icon::People, ORANGE),
            Some("library") => (Icon::Books, BROWN),
            // 資源包（和光影共用的兩個：原版風格、寫實）
            Some("vanilla-like") => (Icon::CubeFill, GREEN),
            Some("realistic") => (Icon::Camera, BLUE),
            Some("simplistic") => (Icon::Shapes, TEAL),
            Some("combat") => (Icon::Swords, RED),
            Some("themed") => (Icon::Palette, PURPLE),
            Some("tweaks") => (Icon::Sliders, ORANGE),
            Some("16x") => (Icon::Pixels(3), INDIGO),
            Some("32x") => (Icon::Pixels(4), CYAN),
            Some("64x") => (Icon::Pixels(5), BROWN),
            // 光影
            Some("semi-realistic") => (Icon::HalfCircle, INDIGO),
            Some("fantasy") => (Icon::MoonStars, PURPLE),
            Some("cartoon") => (Icon::Smiley, PINK),
            Some("potato") => (Icon::Laptop, BROWN),
            Some("low") => (Icon::Gauge(0), MINT),
            Some("medium") => (Icon::Gauge(1), ORANGE),
            Some("high") => (Icon::Gauge(2), RED),
            _ => (Icon::Puzzle, DARK),
        }
    }

    /// The height the categories take at minimize amount `m`: rows of 92 pt tiles (B) or one 44 pt row (C).
    fn cats_height(&self, m: f32) -> f32 {
        let n = super::mods::categories(self.mods.kind).len().min(8);
        let rows = n.div_ceil(4).max(1) as f32;
        let b = 92.0 * rows + 12.0 * (rows - 1.0);
        b + (44.0 - b) * m
    }

    /// Categories, B+C: at rest Apple Music's coloured tiles (B); as the page scrolls down every tile folds into Mail's
    /// icon button (C: 44 pt circles, the chosen one a capsule with its name) and the order joins the row as a circle;
    /// scrolling up opens them again. Once the block reaches the inline title it stays there and the list scrolls
    /// under it.
    fn explore_cats(&mut self, p: &mut Painter, x: f32, w: f32, y_cats: f32, m: f32) {
        const PIN: f32 = 64.0;
        let pal = self.pal;
        let cats = super::mods::categories(self.mods.kind);
        let n = cats.len().min(8);
        let (gap, th) = (12.0, 92.0);
        let tw = (w - gap * 3.0) / 4.0;
        let top = y_cats.max(PIN);
        // pinned, the block floats over the list, drawn above the glass so the row's chips can be glass buttons like
        // the navigation bar's; in place, it is drawn with the page. `under`: how far the list has gone under it
        let pinned = y_cats < PIN;
        let under = ((PIN - y_cats) / 12.0).clamp(0.0, 1.0);
        let layer = if pinned { Layer::Overlay } else { Layer::Content };
        // the blur behind the inline title stays as high as on every other page (the player's call); only while the
        // tiles are open over the list (scrolling up) does it reach down behind them, and it folds back with them
        if pinned && m < 0.999 {
            let s = self.scroll[self.page()].value;
            let a = ((s - 30.0) / 14.0).clamp(0.0, 1.0);
            let solid = 40.0 + (top + self.cats_height(0.0) + 6.0 - 40.0) * (1.0 - m) * under;
            p.frost(solid, solid + 20.0, a, if pal.light { -0.45 } else { 0.35 });
        }
        // C over the list: every chip is glass (the chosen one keeps its colour on it)
        let glass = m * under;
        let sel = self.mods.category.clone();
        let off = if pal.light { [0.4627, 0.4627, 0.502, 0.12] } else { [0.4627, 0.4627, 0.502, 0.24] };
        let off = style::with_alpha(off, off[3] * (1.0 - glass));
        let white = [1.0, 1.0, 1.0, 1.0];
        let items: Vec<(Option<&str>, &str)> = std::iter::once((None, "全部")).chain(cats.iter().take(n).map(|(i, nm)| (Some(*i), *nm))).collect();
        // C: circles 10 apart, the chosen one a capsule with its name
        let mut c_rects = Vec::with_capacity(items.len());
        let mut cx = x;
        for (id, name) in &items {
            let on = sel.as_deref() == *id;
            let cw = if on { 16.0 + 20.0 + 8.0 + p.measure(name, 15.0, Weight::Semibold) + 18.0 } else { 44.0 };
            c_rects.push([cx, top, cw, 44.0]);
            cx += cw + 10.0;
        }
        for (i, (id, name)) in items.iter().enumerate() {
            let on = sel.as_deref() == *id;
            let (icon, col) = Self::category_look(*id);
            let rc = c_rects[i];
            // "全部" has no tile: it comes in with the row
            let (rb, a) = if i == 0 {
                (rc, m)
            } else {
                let k = i - 1;
                ([x + (tw + gap) * (k % 4) as f32, top + (th + gap) * (k / 4) as f32, tw, th], 1.0)
            };
            if a < 0.01 {
                continue;
            }
            let r = bar::lerp4(rb, rc, m);
            let radius = 14.0 + 8.0 * m;
            // a glass chip presses like the other capsules: its fill, icon and name grow with it
            let xf = (glass > 0.01).then(|| self.glass_lens(p, Hit::ModChip(i as u8), Material::bar(r[3], p.light), r, glass * a));
            let map = |q: [f32; 2]| xf.map_or(q, |x| x.at(q[0] - r[0], q[1] - r[1]));
            let ks = xf.map_or(1.0, |x| x.s());
            let rr = xf.map_or(r, |x| x.rect());
            let fill = style::mix(col, if on { col } else { off }, m);
            p.rect(layer, rr, [radius * ks; 4], with_a(fill, a));
            // the icon: the tile's top right → the circle's centre (the capsule's start when chosen)
            let ic = if on { [rc[0] + 26.0, rc[1] + 22.0] } else { [rc[0] + 22.0, rc[1] + 22.0] };
            let (ipos, isize, icol) = if i == 0 {
                (ic, 19.0, if on { white } else { col })
            } else {
                let ib = [rb[0] + rb[2] - 26.0, rb[1] + 26.0];
                (bar::lerp2(ib, ic, m), 30.0 - 11.0 * m, style::mix([1.0, 1.0, 1.0, 0.9], if on { white } else { col }, m))
            };
            p.icon(layer, icon, map(ipos), isize * ks, with_a(icol, a));
            // the name: the tile's bottom left; the chosen one moves into its capsule, the others fade
            let lb = [rb[0] + 14.0, rb[1] + th - 32.0];
            if on {
                let lc = [rc[0] + 44.0, rc[1] + 13.0];
                let (lp, ls) = if i == 0 { (lc, 15.0) } else { (bar::lerp2(lb, lc, m), 17.0 - 2.0 * m) };
                let lp = map(lp);
                let mut t = label(*name, lp[0], lp[1], ls * ks, if m > 0.5 { Weight::Semibold } else { Weight::Bold }, with_a(white, a), Align::Left);
                t.clip = Some(rr);
                p.text(layer, t);
            } else if i > 0 && m < 0.4 {
                p.text(layer, label(*name, lb[0], lb[1], 17.0, Weight::Bold, with_a(white, 1.0 - m / 0.4), Align::Left));
            }
            // the chosen tile (B) carries a check
            if on && i > 0 && m < 0.99 {
                let c = [rb[0] + 24.0, rb[1] + 24.0];
                p.rect(layer, [c[0] - 11.0, c[1] - 11.0, 22.0, 22.0], [11.0; 4], with_a(white, 1.0 - m));
                p.icon(layer, Icon::Check, c, 13.0, with_a(col, 1.0 - m));
            }
            if a > 0.5 {
                p.hit(Hit::ModChip(i as u8), r);
            }
        }
        // the order (C): a circle at the end of the row
        if m > 0.01 {
            let r = [x + w - 44.0, top, 44.0, 44.0];
            let morphing = self.menu.as_ref().is_some_and(|mm| mm.trigger_hit == Some(Hit::ModSortRow));
            // its glass becomes the menu (iOS morphs the button into it): none while the menu is out
            let xf = (glass > 0.01 && !morphing).then(|| self.glass_lens(p, Hit::ModSortRow, Material::bar(r[3], p.light), r, glass));
            let rr = xf.map_or(r, |x| x.rect());
            p.rect(layer, rr, [rr[3] * 0.5; 4], with_a(off, m));
            if !morphing {
                let ic = xf.map_or([r[0] + 22.0, r[1] + 22.0], |x| x.at(22.0, 22.0));
                p.icon(layer, Icon::Sort, ic, 19.0 * xf.map_or(1.0, |x| x.s()), with_a(pal.tint, m));
            }
            if m > 0.5 {
                p.hit(Hit::ModSortRow, r);
                let tc = TriggerContent {
                    text: String::new(),
                    text_at: [0.0, 0.0],
                    size: font::BODY,
                    weight: Weight::Regular,
                    color: pal.tint,
                    icon: Some((Icon::Sort, [22.0, 22.0], 19.0, pal.tint)),
                };
                self.triggers.push((Hit::ModSortRow, r, tc));
            }
        }
    }

    /// Explore's results as App Store lockups in two columns (one on a narrow window): no grouped list.
    fn explore_results(&mut self, p: &mut Painter, x: f32, w: f32, mut y: f32, snap: &crate::core::Snapshot) -> f32 {
        let pal = self.pal;
        if let Some(e) = self.mods.error.clone() {
            y += 20.0;
            p.icon(Layer::Content, Icon::Warning, [x + w * 0.5, y + 14.0], 26.0, TILE_ORANGE);
            let mut t = label(&e, x + w * 0.5, y + 36.0, font::BODY, Weight::Regular, pal.secondary, Align::Center);
            t.max_width = w - 40.0;
            p.text(Layer::Content, t);
            let bt = "再試一次";
            let bw = p.measure(bt, 15.0, Weight::Bold) + 32.0;
            let br = [x + (w - bw) * 0.5, y + 66.0, bw, 30.0];
            p.rect(Layer::Content, br, [15.0; 4], if pal.light { [0.4627, 0.4627, 0.502, 0.12] } else { [0.4627, 0.4627, 0.502, 0.24] });
            p.text(Layer::Content, label(bt, br[0] + bw * 0.5, br[1] + 6.0, 15.0, Weight::Bold, pal.tint, Align::Center));
            p.hit(Hit::ModRetry, br);
            return y + 120.0;
        }
        if self.mods.hits.is_empty() {
            return if self.mods.loading {
                self.loading_state(p, x, w, y, "搜尋中…")
            } else {
                self.empty_state(p, x, w, y, Some(Icon::Search), "沒有結果", "換個關鍵字或分類試試")
            };
        }
        let installed: std::collections::BTreeSet<&str> = snap.installed_projects.iter().map(|s| s.as_str()).collect();
        let busy: Vec<(&str, f32)> = snap
            .mod_ops
            .iter()
            .filter(|o| !o.key.is_empty())
            .map(|o| {
                (
                    o.key.as_str(),
                    if o.total > 0 {
                        o.done as f32 / o.total as f32
                    } else if o.queued {
                        0.0
                    } else {
                        0.05
                    },
                )
            })
            .collect();
        let hits = self.mods.hits.clone();
        let cols = if w >= 560.0 { 2 } else { 1 };
        let gap = 28.0;
        let cw = (w - gap * (cols as f32 - 1.0)) / cols as f32;
        let lh = 84.0;
        let rows = hits.len().div_ceil(cols);
        let wh = self.size[1];
        for (i, h) in hits.iter().enumerate() {
            let (col, row) = (i % cols, i / cols);
            let r = [x + (cw + gap) * col as f32, y + lh * row as f32, cw, lh];
            if r[1] > wh + 20.0 || r[1] + lh < -20.0 {
                continue;
            }
            let state = if let Some((_, f)) = busy.iter().find(|(k, _)| *k == h.project) {
                format!("{}%", (f * 100.0) as u32)
            } else if installed.contains(h.project.as_str()) {
                "已安裝".into()
            } else {
                "取得".into()
            };
            self.lockup(p, r, i, h, &state, row + 1 < rows);
        }
        y += lh * rows as f32;
        let foot = format!("{} 個結果，資料來自 Modrinth", self.mods.total);
        p.text(Layer::Content, label(&foot, x + w * 0.5, y + 14.0, font::FOOTNOTE, Weight::Regular, pal.secondary, Align::Center));
        y += 40.0;
        // the next page once the end of the list comes into view
        if y < self.size[1] + 200.0 {
            if let Some(c) = self.mods.more() {
                self.send(c);
            }
        }
        if self.mods.loading {
            // more results on the way: a medium spinner where the list ends
            self.spinner(p, Layer::Content, [x + w * 0.5, y + 10.0], 20.0);
            y += 28.0;
        }
        y
    }

    /// One result as an App Store lockup: the icon (continuous corners, 22.37 % of its side), the name, what it is, who
    /// made it and its downloads, and Get. Hover / press light a rounded highlight behind it.
    fn lockup(&mut self, p: &mut Painter, r: [f32; 4], i: usize, h: &crate::core::SearchHit, state: &str, sep: bool) {
        let desc = self.mods.translated.get(&h.description).cloned().flatten().unwrap_or_else(|| h.description.clone());
        let meta = format!("{} · {}次下載", h.author, super::mods::count_text(h.downloads));
        let pic = h.icon.clone().map(crate::core::IconSrc::Url);
        self.lockup_item(p, r, Hit::ModHitRow(i as u16), pic, Icon::Cube, [&h.title, &desc, &meta], Some((state, Hit::ModGet(i as u16))), sep);
    }

    /// An App Store lockup: a 60 pt picture (or `fallback` on gray), a title and two lines, a trailing button.
    #[allow(clippy::too_many_arguments)]
    fn lockup_item(
        &mut self,
        p: &mut Painter,
        r: [f32; 4],
        hit: Hit,
        pic: Option<crate::core::IconSrc>,
        fallback: Icon,
        lines: [&str; 3],
        button: Option<(&str, Hit)>,
        sep: bool,
    ) {
        let pal = self.pal;
        let hovered = self.hover == Some(hit) && self.down.is_none();
        let hv = self.anim(Key::Hover(hit), (hovered as u8) as f32, spring::DEFAULT);
        let pressed = self.down == Some(hit) && inside(r, self.pointer);
        let hl = if pressed { 1.0 } else { 0.6 * hv };
        if hl > 0.01 {
            p.rect(Layer::Content, [r[0] - 10.0, r[1] + 3.0, r[2] + 20.0, r[3] - 6.0], [18.0; 4], with_a(pal.fill, hl));
        }
        p.hit(hit, r);
        let is = 60.0;
        let ir = [r[0], r[1] + (r[3] - is) * 0.5, is, is];
        let rad = is * 0.2237;
        let pictured = pic.is_some_and(|src| p.picture(Layer::Content, ir, &src, rad, 1.0));
        if !pictured {
            p.rect(Layer::Content, ir, [rad; 4], TILE_GRAY);
            p.icon(Layer::Content, fallback, [ir[0] + is * 0.5, ir[1] + is * 0.5], 30.0, [1.0, 1.0, 1.0, 1.0]);
        }
        let right = r[0] + r[2];
        let used = match button {
            Some((state, h)) => self.get_button(p, state, h, right, r[1] + r[3] * 0.5),
            None => 0.0,
        };
        let tx = ir[0] + is + 12.0;
        let maxw = (right - used - 6.0 - tx).max(40.0);
        for (text, size, weight, color, ty) in [
            (lines[0], font::BODY, Weight::Semibold, pal.label, r[1] + 15.0),
            (lines[1], font::FOOTNOTE, Weight::Regular, pal.secondary, r[1] + 35.0),
            (lines[2], font::FOOTNOTE, Weight::Regular, pal.tertiary, r[1] + 52.0),
        ] {
            let line = p.fit_line(text, size, weight, maxw);
            p.text(Layer::Content, label(&line, tx, ty, size, weight, color, Align::Left));
        }
        if sep {
            p.rect(Layer::Content, [tx, r[1] + r[3] - 0.5, right - tx, 0.5], [0.0; 4], pal.separator);
        }
    }

    /// App Store's Get button: 取得 / 更新 in a 30 pt capsule, a ring that fills while it downloads, or a plain state;
    /// right-aligned at `right`, centred on `cy`. Returns the width it takes.
    fn get_button(&mut self, p: &mut Painter, state: &str, h: Hit, right: f32, cy: f32) -> f32 {
        let pal = self.pal;
        if let Some(pct) = state.strip_suffix('%').and_then(|v| v.parse::<f32>().ok()) {
            let c = [right - 15.0, cy];
            p.ring(Layer::Content, [c[0] - 13.0, c[1] - 13.0, 26.0, 26.0], 13.0, 2.5, style::with_alpha(pal.secondary, 0.35));
            let a = (pct / 100.0).clamp(0.0, 1.0);
            let steps = (a * 48.0).ceil() as usize;
            for k in 0..steps {
                let t = k as f32 / 48.0 * std::f32::consts::TAU - std::f32::consts::FRAC_PI_2;
                p.rect(Layer::Content, [c[0] + 11.75 * t.cos() - 1.25, c[1] + 11.75 * t.sin() - 1.25, 2.5, 2.5], [1.25; 4], pal.tint);
            }
            p.rect(Layer::Content, [c[0] - 4.0, c[1] - 4.0, 8.0, 8.0], [1.5; 4], pal.tint);
            p.hit(h, [c[0] - 18.0, c[1] - 18.0, 36.0, 36.0]);
            40.0
        } else if matches!(state, "取得" | "更新" | "備份" | "加入" | "下載" | "開始") {
            let tw = p.measure(state, 15.0, Weight::Bold) + 32.0;
            let br = [right - tw, cy - 15.0, tw, 30.0];
            let pressed = self.down == Some(h) && inside(br, self.pointer);
            let fill =
                if pal.light { [0.4627, 0.4627, 0.502, if pressed { 0.24 } else { 0.12 }] } else { [0.4627, 0.4627, 0.502, if pressed { 0.36 } else { 0.24 }] };
            p.rect(Layer::Content, br, [15.0; 4], fill);
            p.text(Layer::Content, label(state, br[0] + tw * 0.5, br[1] + (30.0 - 18.0) * 0.5, 15.0, Weight::Bold, pal.tint, Align::Center));
            p.hit(h, br);
            tw + 8.0
        } else {
            p.text(Layer::Content, label(state, right, cy - font::BODY_LINE * 0.5, font::FOOTNOTE, Weight::Regular, pal.secondary, Align::Right));
            p.measure(state, font::FOOTNOTE, Weight::Regular) + 8.0
        }
    }

    // ---------------------------------------------------------------- 世界

    /// The 世界 tab: the worlds in the shared saves folder (存檔), the player's servers (伺服器) and screenshots (截圖).
    fn page_world(&mut self, p: &mut Painter) {
        // asked for when the tab first shows (the core lists again after a backup or restore)
        if !self.world.loaded && !self.world.waiting {
            self.world.waiting = true;
            self.send(Command::GameContent);
        }
        let sub = if self.world.loaded {
            format!("{} 個存檔 · {} 個伺服器 · {} 張截圖", self.world.worlds.len(), self.world.servers.len(), self.world.shots.len())
        } else {
            "讀取中…".into()
        };
        let (x, w, y) = self.page_head(p, "世界", Some(&sub));
        // refresh: a 44 pt navigation item at the end of the large title's row (rK1 nav)
        let rb = [x + w - 44.0, Self::nav_item_y(TOP - self.scroll[4].value), 44.0, 44.0];
        let xf = self.glass_button(p, Hit::WorldRefresh, Material::bar(44.0, p.light), rb);
        p.icon(Layer::Overlay, Icon::Refresh, xf.at(22.0, 22.0), 18.0 * xf.s(), xf.ink);
        let sw = (3.0 * 110.0f32).min(w);
        let mut y = self.segmented(p, [x + (w - sw) * 0.5, y + 2.0, sw, 32.0], &["存檔", "伺服器", "截圖"], self.world.tab as usize, 2, Hit::WorldTab) + 14.0;
        y = match self.world.tab {
            0 => self.world_saves(p, x, w, y),
            1 => self.world_servers(p, x, w, y),
            _ => self.world_shots(p, x, w, y),
        };
        self.page_top(p, "世界");
        self.page_end(y);
    }

    /// Start the game in `wd`: with the version that last saved it when the launcher has that version (a world opened by
    /// a newer version is upgraded for good), otherwise with the one selected.
    fn play_world(&mut self, wd: &crate::core::worlds::World) {
        let snap = self.snap.clone();
        if !wd.version.is_empty() && wd.version != snap.settings.version && snap.versions.iter().any(|v| v.id == wd.version) {
            let mut s = snap.settings.clone();
            s.version = wd.version.clone();
            self.snap.settings.version = wd.version.clone();
            self.send(Command::SetSettings(s));
        }
        self.send(Command::PlayWorld(wd.folder.clone()));
        self.select_page(0);
    }

    #[allow(clippy::too_many_arguments)]
    fn world_empty(&mut self, p: &mut Painter, x: f32, w: f32, y: f32, icon: Icon, title: &str, secondary: &str) -> f32 {
        if self.world.loaded {
            self.empty_state(p, x, w, y, Some(icon), title, secondary)
        } else {
            self.loading_state(p, x, w, y, "讀取中…")
        }
    }

    /// UIActivityIndicatorView (rA1 pixels): 16 frames over 0.8 s, stepped, in secondaryLabel; the large style's
    /// proportions above 28 pt.
    fn spinner(&mut self, p: &mut Painter, layer: Layer, c: [f32; 2], size: f32) {
        self.spinning = true;
        let frame = ((self.time / 0.05).floor() as i64).rem_euclid(16) as u8;
        let n = frame | if size > 28.0 { 16 } else { 0 };
        let s = self.pal.secondary;
        p.icon(layer, Icon::Spinner(n), c, size, [s[0], s[1], s[2], 1.0]);
    }

    /// UIContentUnavailableConfiguration.loading (rK1 misc): a 32 pt spinner, its text (Subhead 12, secondaryLabel)
    /// 8 pt below. Returns the y below it.
    fn loading_state(&mut self, p: &mut Painter, x: f32, w: f32, y: f32, text: &str) -> f32 {
        let cx = x + w * 0.5;
        let top = y + 32.0;
        self.spinner(p, Layer::Content, [cx, top + 16.0], 32.0);
        let mut t = label(text, cx, top + 32.0 + 8.0, font::FOOTNOTE, Weight::Regular, self.pal.secondary, Align::Center);
        t.line_height = font::FOOTNOTE_LINE;
        p.text(Layer::Content, t);
        top + 32.0 + 8.0 + font::FOOTNOTE_LINE + 32.0
    }

    /// UIContentUnavailableConfiguration as iOS 26 lays it out (rK1 misc): the symbol (41.33 pt, 58.33 × 43.33 box),
    /// its title 15 pt below in Emphasized Title 2 (19 pt bold, labelColor), the secondary text 3 pt under that in
    /// Subhead 12 (secondaryLabel). Loading: just the secondary text (its spinner is not drawn: not read yet).
    /// Returns the y below it.
    #[expect(clippy::too_many_arguments, reason = "an empty state is placed in its column with its three parts")]
    fn empty_state(&mut self, p: &mut Painter, x: f32, w: f32, y: f32, icon: Option<Icon>, title: &str, secondary: &str) -> f32 {
        let pal = self.pal;
        let cx = x + w * 0.5;
        let mut yy = y + 32.0;
        if let Some(i) = icon {
            p.icon(Layer::Content, i, [cx, yy + 43.333 * 0.5], 41.333, pal.secondary);
            yy += 43.333 + 15.0;
        }
        if !title.is_empty() {
            let mut t = label(title, cx, yy, 19.0, Weight::Bold, pal.label, Align::Center);
            t.line_height = 23.0;
            p.text(Layer::Content, t);
            yy += 23.0 + 3.0;
        }
        if !secondary.is_empty() {
            let mut t = label(secondary, cx, yy, font::FOOTNOTE, Weight::Regular, pal.secondary, Align::Center);
            t.line_height = font::FOOTNOTE_LINE;
            t.max_width = (w - 64.0).max(100.0);
            t.lines = 3;
            p.text(Layer::Content, t);
            yy += font::FOOTNOTE_LINE;
        }
        yy + 32.0
    }

    fn world_saves(&mut self, p: &mut Painter, x: f32, w: f32, y: f32) -> f32 {
        let worlds = self.world.worlds.clone();
        if worlds.is_empty() {
            return self.world_empty(p, x, w, y, Icon::Globe, "還沒有存檔", "在遊戲的「單人遊戲」建立一個世界");
        }
        let now = crate::core::util::now_secs();
        let (cols, gap, lh) = (if w >= 560.0 { 2 } else { 1 }, 28.0, 84.0);
        let cw = (w - gap * (cols as f32 - 1.0)) / cols as f32;
        let rows = worlds.len().div_ceil(cols);
        for (i, wd) in worlds.iter().enumerate() {
            let r = [x + (cw + gap) * (i % cols) as f32, y + lh * (i / cols) as f32, cw, lh];
            if r[1] > self.size[1] + 20.0 || r[1] + lh < -20.0 {
                continue;
            }
            let version = if wd.version.is_empty() { "版本不明".to_string() } else { wd.version.clone() };
            let l2 = format!("{} · {} · {}", super::world::mode_name(wd.mode, wd.hardcore), version, super::mods::ago_text(wd.last_played, now));
            let l3 = if wd.backups.is_empty() {
                super::world::size_text(wd.size)
            } else {
                format!("{} · {} 份備份", super::world::size_text(wd.size), wd.backups.len())
            };
            let button = if wd.in_use { "遊戲中" } else { "開始" };
            self.lockup_item(
                p,
                r,
                Hit::WorldRow(i as u16),
                wd.icon.clone().map(crate::core::IconSrc::File),
                Icon::Globe,
                [&wd.name, &l2, &l3],
                Some((button, Hit::WorldBackup(i as u16))),
                i / cols + 1 < rows,
            );
        }
        y + lh * rows as f32 + 24.0
    }

    fn world_servers(&mut self, p: &mut Painter, x: f32, w: f32, y: f32) -> f32 {
        let servers = self.world.servers.clone();
        if servers.is_empty() {
            return self.world_empty(p, x, w, y, Icon::Server, "還沒有伺服器", "在遊戲的「多人遊戲」加入後會出現在這裡");
        }
        let (cols, gap, lh) = (if w >= 560.0 { 2 } else { 1 }, 28.0, 84.0);
        let cw = (w - gap * (cols as f32 - 1.0)) / cols as f32;
        let rows = servers.len().div_ceil(cols);
        for (i, (name, addr)) in servers.iter().enumerate() {
            let r = [x + (cw + gap) * (i % cols) as f32, y + lh * (i / cols) as f32, cw, lh];
            if r[1] > self.size[1] + 20.0 || r[1] + lh < -20.0 {
                continue;
            }
            let (l2, l3) = match self.world.status.get(addr) {
                None => ("連線中…".to_string(), addr.clone()),
                Some(Ok(s)) => {
                    let motd = if s.motd.is_empty() { addr.clone() } else { s.motd.clone() };
                    let ver = if s.version.is_empty() { String::new() } else { format!(" · {}", s.version) };
                    (motd, format!("{}/{} 人 · {} ms{ver}", s.online, s.max, s.latency_ms))
                }
                Some(Err(e)) => (e.clone(), addr.clone()),
            };
            self.lockup_item(
                p,
                r,
                Hit::ServerJoin(i as u16),
                Some(crate::core::IconSrc::Server(addr.clone())),
                Icon::Server,
                [name, &l2, &l3],
                Some(("加入", Hit::ServerJoin(i as u16))),
                i / cols + 1 < rows,
            );
        }
        y + lh * rows as f32 + 24.0
    }

    /// Photos' grid: square thumbnails, 4 pt apart, about 120 pt across.
    fn world_shots(&mut self, p: &mut Painter, x: f32, w: f32, y: f32) -> f32 {
        let shots = self.world.shots.clone();
        if shots.is_empty() {
            return self.world_empty(p, x, w, y, Icon::Display, "還沒有截圖", "遊戲裡按 F2");
        }
        let gap = 4.0;
        let cols = ((w + gap) / 124.0).floor().max(3.0) as usize;
        let cell = (w - gap * (cols as f32 - 1.0)) / cols as f32;
        let off = if self.pal.light { [0.4627, 0.4627, 0.502, 0.12] } else { [0.4627, 0.4627, 0.502, 0.24] };
        for (i, (path, _)) in shots.iter().enumerate() {
            let r = [x + (cell + gap) * (i % cols) as f32, y + (cell + gap) * (i / cols) as f32, cell, cell];
            if r[1] > self.size[1] + 20.0 || r[1] + cell < -20.0 {
                continue;
            }
            if !p.picture(Layer::Content, r, &crate::core::IconSrc::File(path.clone()), 6.0, 1.0) {
                p.rect(Layer::Content, r, [6.0; 4], off);
            }
            p.hit(Hit::ShotOpen(i as u16), r);
        }
        y + (cell + gap) * shots.len().div_ceil(cols) as f32 + 24.0
    }

    // ---------------------------------------------------------------- 連機

    /// 連機: everything for playing with friends. Join a friend's address (on the clipboard or typed), open one of your
    /// worlds to friends (the game opens it already shared and shows its 邀請朋友 sheet), LAN worlds heard on this
    /// network, and the 26.3 connection mods. The game keeps the online-mode login check on: only genuine accounts (and
    /// Bedrock players with an Xbox account, through Floodgate) get in.
    fn page_connect(&mut self, p: &mut Painter) {
        let pal = self.pal;
        if !self.connect.asked {
            self.connect.asked = true;
            self.send(Command::Connect);
        }
        if !self.world.loaded && !self.world.waiting {
            self.world.waiting = true;
            self.send(Command::GameContent);
        }
        // the clipboard, once a second while the page shows
        let now = std::time::Instant::now();
        if self.connect.clip_at.is_none_or(|t| now.duration_since(t).as_secs_f32() >= 1.0) {
            self.connect.clip_at = Some(now);
            self.connect.clip = crate::platform::clipboard_text().map(|t| t.trim().to_owned()).filter(|t| super::looks_like_address(t)).unwrap_or_default();
        }
        let (x, w, y) = self.page_head(p, "連機", Some("加入朋友的世界，或把你的世界開放給朋友"));
        // 加入朋友
        let clip = self.connect.clip.clone();
        let join_rows = vec![
            if clip.is_empty() {
                Row::new("從剪貼簿加入").icon(Icon::People, TILE_BLUE).sub("先拷貝朋友傳給你的網址", pal.secondary)
            } else {
                let what = if clip.ends_with(".e4mc.link") { "朋友的世界（e4mc 中繼）" } else { "剪貼簿裡的位址" };
                Row::new(format!("加入 {clip}")).icon(Icon::People, TILE_BLUE).sub(what, pal.secondary).acc(Acc::Chevron).hit(Hit::ConnectClip)
            },
            Row::new("輸入位址…").icon(Icon::Plus, TILE_GRAY).acc(Acc::Chevron).hit(Hit::ConnectType),
        ];
        let mut y = self.section(
            p,
            x,
            w,
            y,
            Some("加入朋友"),
            join_rows,
            Some("朋友在他的世界按「邀請朋友」後會拿到一個網址（xxx.e4mc.link），傳給你就能加入。只有正版帳號能進入。"),
        );
        // 開放世界給朋友
        let worlds = self.world.worlds.clone();
        let now_s = crate::core::util::now_secs();
        let mut host_rows = Vec::new();
        if !self.world.loaded {
            host_rows.push(Row::new("讀取中…"));
        } else if worlds.is_empty() {
            host_rows.push(Row::new("還沒有存檔").sub("在遊戲的「單人遊戲」建立一個世界", pal.secondary));
        } else {
            for (i, wd) in worlds.iter().take(4).enumerate() {
                let version = if wd.version.is_empty() { "版本不明".to_string() } else { wd.version.clone() };
                let sub = format!("{} · {} · {}", super::world::mode_name(wd.mode, wd.hardcore), version, super::mods::ago_text(wd.last_played, now_s));
                let row = Row::new(&wd.name).icon(Icon::Globe, TILE_GREEN).sub(sub, pal.secondary).picture(wd.icon.clone().map(crate::core::IconSrc::File));
                host_rows.push(if wd.in_use { row.acc(Acc::Value("遊戲中".into())) } else { row.acc(Acc::Chevron).hit(Hit::ConnectHost(i as u16)) });
            }
            host_rows.push(Row::new("所有世界…").acc(Acc::Chevron).hit(Hit::ConnectAllWorlds));
        }
        y = self.section(
            p,
            x,
            w,
            y,
            Some("開放世界給朋友"),
            host_rows,
            Some("遊戲會直接進入這個世界、開放給朋友，並顯示要傳給朋友的網址（Java 版）和基岩版的位址。朋友加入時，啟動器會自動切到和你相同的版本。"),
        );
        // 區域網路
        let lan = self.connect.lan.clone();
        let lan_rows: Vec<Row> = if lan.is_empty() {
            vec![Row::new("正在尋找同一個網路的世界…")]
        } else {
            lan.iter()
                .enumerate()
                .map(|(i, (name, addr))| {
                    Row::new(name).icon(Icon::Server, TILE_TEAL).sub(addr.clone(), pal.secondary).acc(Acc::Chevron).hit(Hit::ConnectLan(i as u16))
                })
                .collect()
        };
        y = self.section(p, x, w, y, Some("區域網路"), lan_rows, Some("同一個網路裡、已經開放給朋友的世界會自動出現在這裡。"));
        // 連機模組
        let mod_rows: Vec<Row> = self
            .connect
            .mods
            .iter()
            .map(|(name, what, ver)| {
                let (icon, tile) = match name.as_str() {
                    "e4mc" => (Icon::Globe, TILE_INDIGO),
                    "Geyser" => (Icon::Server, TILE_ORANGE),
                    _ => (Icon::Person, TILE_GREEN),
                };
                let v = if ver.is_empty() { "沒有安裝".to_string() } else { ver.clone() };
                Row::new(name).icon(icon, tile).sub(what.clone(), pal.secondary).acc(Acc::Value(v))
            })
            .collect();
        if !mod_rows.is_empty() {
            y = self.section(
                p,
                x,
                w,
                y,
                Some("連機模組"),
                mod_rows,
                Some("這三個模組由推薦組合安裝。基岩版（手機、主機、Windows）的朋友：你開放世界後，用遊戲裡邀請畫面上的位址在基岩版的「伺服器」分頁新增伺服器。同一個網路的朋友第一次連進來時，Windows 防火牆會詢問，請按「允許存取」。"),
            );
        }
        self.page_top(p, "連機");
        self.page_end(y);
    }

    /// Switch the selected version to `v` when the launcher has it (as a world's version or 26.3 for e4mc worlds).
    fn use_version(&mut self, v: &str) {
        if self.snap.settings.version != v && self.snap.versions.iter().any(|x| x.id == v) {
            let mut s = self.snap.settings.clone();
            s.version = v.to_owned();
            self.snap.settings.version = v.to_owned();
            self.send(Command::SetSettings(s));
        }
    }

    /// Join a friend: the core asks their world which version it runs first and starts that one.
    fn join_friend(&mut self, addr: String) {
        self.send(Command::JoinFriend(addr));
        self.select_page(0);
    }

    /// Open `wd` to friends: its own version (like 開始), straight into the world, shared once it loads.
    fn host_world(&mut self, wd: &crate::core::worlds::World) {
        if !wd.version.is_empty() {
            let v = wd.version.clone();
            self.use_version(&v);
        }
        self.send(Command::HostWorld(wd.folder.clone()));
        self.select_page(0);
    }

    // ---------------------------------------------------------------- Accounts

    /// 帳號: the vertical account bar on the left (avatars; the names grow out while the pointer is over it) and the
    /// account opened from it — its look, the editor — or, before one is opened, how to and the ways to add one.
    fn page_accounts(&mut self, p: &mut Painter) {
        let snap = self.snap.clone();
        // the column keeps clear of the bar (and the window controls above it)
        let clear = super::chrome::controls_rest_right().max(ACCOUNT_BAR_X + ACCOUNT_BAR_W) + 16.0;
        let (x, w, mut y) = self.page_head_clear(p, "帳號", None, clear);
        // every account's look (faces for the bar, capes, skins; an offline name gets the game's default skin), once
        for a in &snap.accounts {
            if self.looks_asked.insert(a.id.clone()) {
                self.send(Command::AccountLook(a.id.clone()));
            }
        }
        // an opened account that is gone (removed) closes
        if self.account_open.as_ref().is_some_and(|id| !snap.accounts.iter().any(|a| &a.id == id)) {
            self.account_open = None;
        }
        match self.account_open.clone().and_then(|id| snap.accounts.iter().find(|a| a.id == id).cloned()) {
            Some(a) => y = self.account_detail(p, x, w, y, &a),
            None => {
                if !snap.accounts.is_empty() {
                    y = self.empty_state(
                        p,
                        x,
                        w,
                        y,
                        Some(Icon::PersonCircle),
                        "選一個帳號",
                        "左邊是你的帳號，滑鼠移過去會顯示名字。點一下帳號就會用它來玩，也會打開它的外觀。",
                    );
                }
                let rows = vec![
                    Row::new("新增 Microsoft 帳號").icon(Icon::Key, TILE_BLUE).acc(Acc::Chevron).hit(Hit::AddMicrosoft),
                    Row::new("使用離線名稱").icon(Icon::Person, TILE_GRAY).acc(Acc::Chevron).hit(Hit::AddOffline),
                ];
                y = self.section(
                    p,
                    x,
                    w,
                    y,
                    Some("新增帳號"),
                    rows,
                    Some("Microsoft 帳號可以進正版伺服器；離線名稱只能玩單人或離線伺服器。登入資料只用 Windows 加密存在這台電腦。"),
                );
            }
        }
        self.page_top(p, "帳號");
        self.page_end(y);
        self.account_bar(p, &snap.accounts);
    }

    /// The vertical account bar: the bottom tab bar turned on its side at the window's left edge (under the window
    /// controls, on their 22 pt edge) — the same platter glass, the chosen account on the same resting selection
    /// capsule, and the same motion (tabbar.rs, read on Clock's bar): a press lifts the capsule into a clear lens and the
    /// platter flexes toward the finger, a drag carries the lens along the bar, the release lands it on the nearest
    /// account and opens it. Every account's face, and 新增帳號 at the end. While the pointer is over it, it grows out to
    /// the right over the page with the names (the tab bar's minimize spring, rT1; the names fade in over its last half).
    fn account_bar(&mut self, p: &mut Painter, accounts: &[crate::core::AccountInfo]) {
        let pal = self.pal;
        let n = accounts.len();
        let h = ACCOUNT_BAR_PAD * 2.0 + (n + 1) as f32 * ACCOUNT_ITEM;
        // the tabs: one per account, down the bar (bar-local: along = down, across = right)
        let centres: Vec<f32> = (0..n.max(1)).map(|i| ACCOUNT_BAR_PAD + (i as f32 + 0.5) * ACCOUNT_ITEM).collect();
        self.account_bar.set_layout(crate::tabbar::Layout { centres, size: [h, ACCOUNT_BAR_W], rest: [ACCOUNT_SELECTION, ACCOUNT_SELECTION] });
        // the selection rests on the opened account, else the one that plays (a link elsewhere glides it there)
        let want =
            self.account_open.as_ref().and_then(|id| accounts.iter().position(|a| &a.id == id)).or_else(|| accounts.iter().position(|a| a.active)).unwrap_or(0);
        if want != self.account_bar.selected && !self.account_bar.is_touching() {
            self.account_bar.select(want);
        }
        let sub = |a: &crate::core::AccountInfo| -> (&'static str, bool) {
            match (a.needs_login, a.active, a.kind) {
                (true, _, _) => ("需要重新登入", true),
                (false, true, _) => ("使用中", false),
                (false, false, AccountKind::Microsoft) => ("Microsoft 帳號", false),
                (false, false, AccountKind::Offline) => ("離線名稱", false),
            }
        };
        let mut names = p.measure("新增帳號", font::BODY, Weight::Semibold);
        for a in accounts {
            names = names.max(p.measure(&a.name, font::BODY, Weight::Semibold)).max(p.measure(sub(a).0, font::FOOTNOTE, Weight::Regular));
        }
        let open_w = (ACCOUNT_BAR_W + names + 20.0).clamp(150.0, 300.0);
        // over it (as it stands now), holding its lens, or its 新增帳號 menu open: grown out
        let e_now = self.val(Key::AccountBar, 0.0).clamp(0.0, 1.0);
        let r_now = [ACCOUNT_BAR_X, ACCOUNT_BAR_Y, ACCOUNT_BAR_W + (open_w - ACCOUNT_BAR_W) * e_now, h];
        let menu_from_bar = self.menu.as_ref().is_some_and(|m| !m.closing && m.trigger_hit == Some(Hit::AccountAdd));
        let over = menu_from_bar || self.account_bar.is_touching() || (!self.modal() && inside(r_now, self.pointer));
        let e = self.anim(Key::AccountBar, if over { 1.0 } else { 0.0 }, spring::BAR_MINIMIZE);
        let bw = ACCOUNT_BAR_W + (open_w - ACCOUNT_BAR_W) * e.max(0.0);
        let r = [ACCOUNT_BAR_X, ACCOUNT_BAR_Y, bw, h];
        self.account_bar_rect = r;
        self.account_tabs_rect = [r[0], r[1] + ACCOUNT_BAR_PAD, bw, n as f32 * ACCOUNT_ITEM];
        let st = self.account_bar.state();
        let scale = p.scale;
        // the platter's flex (lift, the finger's stretch and drift): the lens and the content go with it. Along the bar
        // is the window's y, across it the window's x
        let [s_along, s_across] = st.platter_scale;
        let [d_along, d_across] = st.platter_drift;
        let ps = (s_along + s_across) * 0.5;
        let c0 = [r[0] + bw * 0.5 + d_across, r[1] + h * 0.5 + d_along];
        let map = |along: f32, across: f32| [c0[0] + (across - bw * 0.5) * s_across, c0[1] + (along - h * 0.5) * s_along];
        // the platter: the bottom bar's glass, its face following the luma behind it
        let face = self.glass_face(super::LookKey::Hit(Hit::AccountBar), crate::glass::Adaptive::Bar, r, ACCOUNT_BAR_W, scale);
        let look = face.look;
        let mut mat = Material::CLOCK_TAB_BAR.with_face(&face, ACCOUNT_BAR_W);
        if look >= 0.5 {
            mat.vibrant = Material::TAB_BAR_LIGHT.vibrant;
        }
        let (pw, ph) = (bw * s_across, h * s_along);
        let radius = ACCOUNT_BAR_W * 0.5 * ps;
        p.sc().glass.push(mat.to_gpu(&Shape::new(pw, ph, radius), [c0[0] * scale, c0[1] * scale], 1.0));
        let (ink, ink2) = Ui::glass_ink(look);
        p.hit(Hit::AccountBar, r);
        // the selection: at rest the bottom bar's capsule (its layer beneath, blurred and colour-matrixed), lifted the
        // clear lens; grown out, it spans the row
        let lens_c = map(st.lens_centre[0], bw * 0.5);
        let lens_half = [(st.lens_size[1] + (bw - ACCOUNT_BAR_W)) * s_across * 0.5, st.lens_size[0] * s_along * 0.5];
        let lens_r = lens_half[0].min(lens_half[1]);
        if n > 0 && st.selection_opacity > 0.001 {
            let capture_px_per_pt = 0.25 * 3.0;
            let lod = (scale / capture_px_per_pt).max(1.0).log2() + 2.0f32.log2();
            let (cd, cl) = (super::bar::luma_rows(1.116, -0.158, 0.135), super::bar::luma_rows(1.2, -0.07, -0.2));
            let cm: [[f32; 4]; 3] = std::array::from_fn(|i| super::bar::lerp4(cd[i], cl[i], look));
            p.sc().pills.push(crate::scene::PillGpu {
                rect: [lens_c[0] * scale, lens_c[1] * scale, lens_half[0], lens_half[1]],
                shape: [lens_r, lod, st.selection_opacity, 0.0],
                cm0: cm[0],
                cm1: cm[1],
                cm2: cm[2],
            });
        }
        if n > 0 && st.lift > 0.001 {
            let lens = Material::lens_gpu(st.lift, &Shape::new(lens_half[0] * 2.0, lens_half[1] * 2.0, lens_r), [lens_c[0] * scale, lens_c[1] * scale]);
            // the bottom bar's own lens (still landing) keeps the one lens slot; this one joins the glass then
            if self.tabbar.state().lift > 0.001 {
                p.sc().glass.push(lens);
            } else {
                p.sc().lens = Some(lens);
            }
        }
        // BigGlow over the platter and LittleGlow under the finger (the bottom bar's: 0.845 / 0.284 of the press)
        if st.big_glow > 0.0005 || st.glow.as_ref().is_some_and(|g| g.opacity > 0.0005) {
            let (ca, cb) = (15.0 + (2.727 - 15.0) * look, -5.0 + (-0.91 + 5.0) * look);
            let little = match &st.glow {
                Some(g) => {
                    let c = map(g.centre[0], g.centre[1]);
                    [c[0] * scale, c[1] * scale, super::bar::GLOW_SIGMA * g.scale * ps, g.opacity * super::bar::GLOW_PEAK]
                }
                None => [0.0; 4],
            };
            p.sc().flex_glows.push([[c0[0] * scale, c0[1] * scale, pw * 0.5, ph * 0.5], [0.0; 4], [radius, 0.0, st.big_glow, 0.0], little, [ca, cb, 0.0, 0.0]]);
        }
        // the accounts and 新增帳號: faces on the bar's spine, names to their right once it grows out
        let names_a = ((e - 0.5) / 0.5).clamp(0.0, 1.0);
        let clip = Some([c0[0] - pw * 0.5, c0[1] - ph * 0.5, pw, ph]);
        for i in 0..=n {
            let along = ACCOUNT_BAR_PAD + (i as f32 + 0.5) * ACCOUNT_ITEM;
            let a = accounts.get(i);
            // the face under the lens grows with its lift, as the bottom bar's icons do inside it
            let cover = if a.is_some() { (1.0 - (along - st.lens_centre[0]).abs() / ACCOUNT_ITEM).clamp(0.0, 1.0) } else { 0.0 };
            let k = ps * (1.0 + crate::tabbar::BUTTON_LIFT * st.lift * cover);
            let c = map(along, ACCOUNT_BAR_W * 0.5);
            let side = ACCOUNT_AVATAR * k;
            let av = [c[0] - side * 0.5, c[1] - side * 0.5, side, side];
            let row = [r[0] + 6.0, r[1] + along - ACCOUNT_ITEM * 0.5 + 2.0, bw - 12.0, ACCOUNT_ITEM - 4.0];
            let chosen = a.is_some() && i == self.account_bar.selected;
            let (title, subtitle, warn) = match a {
                Some(a) => {
                    let src = crate::core::IconSrc::Face(a.id.clone());
                    if !p.picture(Layer::Overlay, av, &src, side * 0.5, 1.0) {
                        p.rect(Layer::Overlay, av, [side * 0.5; 4], TILE_GRAY);
                        p.icon(Layer::Overlay, Icon::Person, c, 20.0 * k, [1.0, 1.0, 1.0, 1.0]);
                    }
                    // one that has to sign in again: a red dot on its face
                    if a.needs_login {
                        let d = [av[0] + av[2] - 10.0 * k, av[1] + av[3] - 10.0 * k, 12.0 * k, 12.0 * k];
                        p.rect(Layer::Overlay, [d[0] - 1.5 * k, d[1] - 1.5 * k, d[2] + 3.0 * k, d[3] + 3.0 * k], [7.5 * k; 4], pal.cell);
                        p.rect(Layer::Overlay, d, [6.0 * k; 4], pal.red);
                    }
                    let (st_text, warn) = sub(a);
                    p.hit(Hit::AccountRow(i as u16), row);
                    (a.name.clone(), st_text, warn)
                }
                None => {
                    let pressed = self.down == Some(Hit::AccountAdd) && inside(row, self.pointer);
                    p.rect(Layer::Overlay, av, [side * 0.5; 4], style::with_alpha(ink, if pressed { 0.2 } else { 0.12 }));
                    p.icon(Layer::Overlay, Icon::Plus, c, 18.0 * k, ink);
                    p.hit(Hit::AccountAdd, row);
                    ("新增帳號".to_string(), "", false)
                }
            };
            if names_a > 0.002 {
                // the chosen account's name in the accent, as the bottom bar's selected tab
                let name_c = if chosen { pal.tint } else { ink };
                let t0 = map(along, ACCOUNT_BAR_W + 2.0);
                let ty = if subtitle.is_empty() { t0[1] - font::BODY_LINE * 0.5 * ps } else { t0[1] - 16.5 * ps };
                let mut t = label(&title, t0[0], ty, font::BODY * ps, Weight::Semibold, style::with_alpha(name_c, name_c[3] * names_a), Align::Left);
                t.line_height = font::BODY_LINE * ps;
                t.clip = clip;
                p.text(Layer::Overlay, t);
                if !subtitle.is_empty() {
                    let sc = if warn { pal.red } else { ink2 };
                    let mut t =
                        label(subtitle, t0[0], t0[1] + 2.0 * ps, font::FOOTNOTE * ps, Weight::Regular, style::with_alpha(sc, sc[3] * names_a), Align::Left);
                    t.line_height = font::FOOTNOTE_LINE * ps;
                    t.clip = clip;
                    p.text(Layer::Overlay, t);
                }
            }
        }
    }

    /// Open account `i` from the bar (a release on it, a click, Enter): its page shows, and it plays from now on —
    /// unless it has to sign in again first.
    pub(super) fn open_account(&mut self, i: usize) {
        let Some(a) = self.snap.accounts.get(i).cloned() else { return };
        self.account_open = Some(a.id.clone());
        if !a.needs_login && !a.active {
            for b in &mut self.snap.accounts {
                b.active = b.id == a.id;
            }
            self.send(Command::SelectAccount(a.id.clone()));
        }
        // the page starts at its top for the account just opened
        self.scroll[2].target = 0.0;
    }

    /// An account opened from the bar: its face, name and what it is (iOS Settings' account header), its look on the 3D
    /// model with the editor, and removing it from this PC.
    fn account_detail(&mut self, p: &mut Painter, x: f32, w: f32, y: f32, a: &crate::core::AccountInfo) -> f32 {
        let pal = self.pal;
        let cx = x + w * 0.5;
        let mut y = y + 4.0;
        let side = 72.0;
        let fr = [cx - side * 0.5, y, side, side];
        if !p.picture(Layer::Content, fr, &crate::core::IconSrc::Face(a.id.clone()), side * 0.5, 1.0) {
            p.rect(Layer::Content, fr, [side * 0.5; 4], TILE_GRAY);
            p.icon(Layer::Content, Icon::Person, [cx, y + side * 0.5], 40.0, [1.0, 1.0, 1.0, 1.0]);
        }
        y += side + 10.0;
        let mut t = label(&a.name, cx, y, 22.0, Weight::Bold, pal.label, Align::Center);
        t.line_height = 27.0;
        p.text(Layer::Content, t);
        y += 27.0 + 2.0;
        let kind = if a.kind == AccountKind::Microsoft { "Microsoft 帳號" } else { "離線名稱" };
        let (state, sc) = match (a.needs_login, a.active) {
            (true, _) => (format!("{kind} · 需要重新登入"), pal.red),
            (false, true) => (format!("{kind} · 用這個帳號玩"), pal.secondary),
            (false, false) => (kind.to_string(), pal.secondary),
        };
        let mut t = label(&state, cx, y, font::FOOTNOTE, Weight::Regular, sc, Align::Center);
        t.line_height = font::FOOTNOTE_LINE;
        p.text(Layer::Content, t);
        y += font::FOOTNOTE_LINE;
        if a.needs_login {
            let rows = vec![Row::new("重新登入").icon(Icon::Key, TILE_BLUE).acc(Acc::Chevron).hit(Hit::AddMicrosoft)];
            y = self.section(p, x, w, y, None, rows, Some("登入過期了：重新登入同一個 Microsoft 帳號後就能玩，也能換外觀。"));
        }
        y = self.skin_sections(p, x, w, y, a);
        let i = self.snap.accounts.iter().position(|b| b.id == a.id).unwrap_or(0);
        let rows = vec![Row::new("移除這個帳號").icon(Icon::Trash, TILE_RED).hit(Hit::AccountRemove(i as u16))];
        self.section(p, x, w, y, None, rows, Some("只會從這台電腦移除登入資料，不會影響帳號本身。"))
    }

    /// A section header as `section` draws one, at `y`; returns the y below it.
    fn header(&mut self, p: &mut Painter, x: f32, y: f32, text: &str) -> f32 {
        // after a footer the header is 38 tall with its label 16 down (UITableView, rK1); otherwise 48 / 26
        let after_footer = (y - self.list_footer_end).abs() < 0.01;
        let y = y + if after_footer { list::HEADER_GAP - 10.0 } else { list::HEADER_GAP };
        p.text(Layer::Content, label(text, x + 16.0, y + list::HEADER_TEXT_Y, font::BODY, Weight::Bold, self.pal.secondary, Align::Left));
        y + list::HEADER
    }

    /// A section footer as `section` draws one, at `y`; returns the y below it.
    fn footer(&mut self, p: &mut Painter, x: f32, w: f32, y: f32, f: &str) -> f32 {
        let mut t = label(f, x + 16.0, y + 6.0, font::FOOTNOTE, Weight::Regular, self.pal.secondary, Align::Left);
        t.line_height = font::FOOTNOTE_LINE;
        t.max_width = w - 32.0;
        t.lines = 3;
        p.text(Layer::Content, t);
        let y = y + list::FOOTER + if f.chars().count() > 46 { font::FOOTNOTE_LINE } else { 0.0 };
        self.list_footer_end = y;
        y
    }

    /// 帳號 → 外觀: the active account's skin on the 3D model (dragged to turn it; a tap on a part picks it), then the
    /// editor — a part, a picture pasted onto its faces, its outer layer, the arms, undo — and saving: a PNG, or (a
    /// Microsoft account) the account's own skin after the player confirms.
    fn skin_sections(&mut self, p: &mut Painter, x: f32, w: f32, y: f32, acc: &crate::core::AccountInfo) -> f32 {
        use crate::core::skin_edit::Part;
        let pal = self.pal;
        let microsoft = acc.kind == AccountKind::Microsoft;
        self.skin.show(&acc.id, self.time);
        // nothing came (an offline name with no game installed, no network and no copy): the editor's own blank figure
        if self.skin.texture().is_none() && self.time - self.skin.shown_at > 6.0 {
            self.skin.use_blank();
        }
        let mut y = self.header(p, x, y, "外觀");
        // the card: the model stands in it, its shadow under the feet
        let ch = (w * 0.56).clamp(280.0, 380.0);
        let card = [x, y, w, ch];
        p.rect(Layer::Content, card, [list::RADIUS; 4], pal.cell);
        let view = [x, y + 8.0, w, ch - 16.0];
        self.skin.rect = view;
        // S1MP1E_SKINLOG=<csv> (devtools): the model's turn and tilt every frame, for checking the motion frame by frame
        if let Some(path) = crate::dev::var("S1MP1E_SKINLOG") {
            let line = format!("{:.4},{:.5},{:.5},{}\n", self.time, self.skin.yaw, self.skin.pitch, self.skin.dragging() as u8);
            if let Ok(mut f) = std::fs::OpenOptions::new().create(true).append(true).open(path) {
                let _ = std::io::Write::write_all(&mut f, line.as_bytes());
            }
        }
        match self.skin.texture() {
            Some(texture) => {
                let flash = self.val(Key::SkinFlash, 0.0).clamp(0.0, 1.0);
                let pose = self.skin.pose((flash > 0.001).then_some((self.skin.part.index() as u8, flash)));
                let (feet, texel) = crate::skin3d::feet(&pose, [view[2], view[3]]);
                let (fx, fy) = (view[0] + feet[0], view[1] + feet[1]);
                let rw = 17.0 * texel;
                let rh = rw * (0.16 + 0.5 * pose.pitch.sin().max(0.0));
                p.shadow(Layer::Content, [fx - rw * 0.5, fy - rh * 0.5, rw, rh], rh * 0.5, texel * 1.4, [0.0, 0.0, 0.0, if pal.light { 0.14 } else { 0.3 }]);
                p.scene.skin = Some(crate::scene::SkinView {
                    rect: view,
                    pose,
                    texture,
                    generation: self.skin.generation,
                    tint: [pal.tint[0], pal.tint[1], pal.tint[2], 0.38],
                    opacity: 1.0,
                });
            }
            None => {
                self.spinner(p, Layer::Content, [x + w * 0.5, y + ch * 0.5 - 10.0], 20.0);
                p.text(Layer::Content, label("正在讀取外觀…", x + w * 0.5, y + ch * 0.5 + 16.0, font::FOOTNOTE, Weight::Regular, pal.secondary, Align::Center));
            }
        }
        // what the model wears: the arms, and whether it is not the account's own skin any more
        let arms = if self.skin.slim() { "纖細手臂" } else { "標準手臂" };
        let caption = if self.skin.changed() { format!("{arms} · 已修改") } else { arms.to_string() };
        p.text(Layer::Content, label(&caption, x + 16.0, y + ch - 28.0, font::FOOTNOTE, Weight::Regular, pal.secondary, Align::Left));
        p.hit(Hit::SkinView, card);
        // turned away from rest: a glass button in the card's corner brings it back (a nav bar item's 44 pt bar glass)
        let away = self.skin.texture().is_some() && self.skin.away();
        let appear = self.anim(Key::SkinHome, if away { 1.0 } else { 0.0 }, spring::DEFAULT).clamp(0.0, 1.0);
        if appear > 0.002 {
            let r = [x + w - 44.0 - 14.0, y + 14.0, 44.0, 44.0];
            let xf = self.flex_glass(p, Hit::SkinHome, Material::bar(44.0, p.light), r, appear);
            p.icon(Layer::Overlay, Icon::Refresh, xf.at(22.0, 22.0), 18.0 * xf.s(), style::with_alpha(xf.ink, xf.ink[3] * appear));
            if appear > 0.5 {
                p.hit(Hit::SkinHome, r);
            }
        }
        y += ch;
        y = self.footer(p, x, w, y, "拖曳可以轉動人物，點一下身體部位就會選取它。");

        // the editor: a part, then what goes onto it
        y = self.header(p, x, y, "用圖片改部位");
        let names: Vec<&str> = Part::ALL.iter().map(|q| q.name()).collect();
        y = self.segmented(p, [x, y, w, 32.0], &names, self.skin.part.index(), 3, Hit::SkinPart) - 8.0;
        let part = self.skin.part;
        let target = if self.skin.outer { part.outer_name() } else { part.name() };
        let has_outer = self.skin.texture().is_some_and(|t| crate::core::skin_edit::has_outer(&t, part, self.skin.slim()));
        let rows = vec![
            Row::new("選擇圖片…")
                .icon(Icon::Folder, TILE_BLUE)
                .sub(format!("貼到{target}，也可以把圖片拖進視窗"), pal.secondary)
                .acc(Acc::Chevron)
                .hit(Hit::SkinPicture),
            Row::new(format!("貼到{}", part.outer_name())).icon(Icon::Sparkles, TILE_INDIGO).acc(Acc::Switch(Hit::SkinOuterSwitch, self.skin.outer)),
            Row::new("貼法").icon(Icon::Cube, TILE_ORANGE).acc(Acc::Menu(self.skin.paste.name().into())).hit(Hit::SkinPasteRow),
            Row::new(format!("清除{}", part.outer_name())).icon(Icon::Trash, TILE_RED).disabled(!has_outer).hit(Hit::SkinClearOuter),
        ];
        y = self.section(
            p,
            x,
            w,
            y,
            None,
            rows,
            Some("圖片照每一面的形狀從中間裁切，縮成外觀的像素；本體透明的地方保留原本的顏色。選另一個外觀檔，就只換這個部位。"),
        );
        let rows = vec![
            Row::new("顯示外層").icon(Icon::Person, TILE_GRAY).acc(Acc::Switch(Hit::SkinShowOuter, self.skin.show_outer)),
            Row::new("手臂").icon(Icon::Person, TILE_GREEN).acc(Acc::Menu(if self.skin.slim() { "纖細" } else { "標準" }.into())).hit(Hit::SkinArmsRow),
            Row::new("復原").icon(Icon::Undo, TILE_BLUE).disabled(!self.skin.can_undo()).hit(Hit::SkinUndo),
            Row::new("還原成帳號的外觀").icon(Icon::Refresh, TILE_GRAY).disabled(!self.skin.changed()).hit(Hit::SkinReset),
        ];
        y = self.section(p, x, w, y, None, rows, None);

        // saving
        let mut rows = vec![
            Row::new("存成 PNG…").icon(Icon::Download, TILE_BLUE).acc(Acc::Chevron).hit(Hit::SkinSave),
            Row::new("載入外觀檔…").icon(Icon::Doc, TILE_ORANGE).acc(Acc::Chevron).hit(Hit::SkinPick),
        ];
        let footer = if microsoft && !acc.needs_login {
            let changed = self.skin.changed();
            rows.push(
                Row::new("套用到帳號…")
                    .icon(Icon::Check, TILE_GREEN)
                    .sub(if changed { "上傳到 Mojang，換成這個外觀" } else { "這就是帳號現在的外觀" }, pal.secondary)
                    .disabled(!changed)
                    .hit(Hit::SkinUpload),
            );
            let capes = self.looks.get(&acc.id).map(|l| l.0.clone()).unwrap_or_default();
            if !capes.is_empty() {
                let cape = capes.iter().find(|c| c.active).map_or("不顯示".to_string(), |c| c.alias.clone());
                rows.push(Row::new("披風").icon(Icon::Sparkles, TILE_INDIGO).acc(Acc::Menu(cape)).hit(Hit::CapeRow));
            }
            "套用前會再確認一次；外觀上傳到 Mojang 後，遊戲裡大約一分鐘內換好。"
        } else if microsoft {
            "重新登入這個帳號後就能套用到帳號。改好的外觀也可以存成 PNG。"
        } else {
            "離線名稱穿的是遊戲的預設外觀，不能上傳；改好的外觀可以存成 PNG。"
        };
        self.section(p, x, w, y, Some("儲存"), rows, Some(footer))
    }

    /// Paste a picture file onto the skin editor's part (chosen, or dropped on the account page).
    pub(super) fn skin_apply_file(&mut self, path: &std::path::Path) {
        match crate::core::skin_edit::load_picture(path) {
            Ok(pic) => match self.skin.apply(&pic) {
                Some(done) => {
                    self.skin.last_picture = path.file_name().map(|n| n.to_string_lossy().into_owned());
                    self.skin_flash();
                    self.notice(Level::Info, "外觀".into(), format!("{done}。還沒上傳：可以存成 PNG，或套用到帳號。"), None);
                }
                None => self.notice(Level::Info, "外觀還在讀取".into(), "等人物出現後再貼一次。".into(), None),
            },
            Err(e) => self.notice(Level::Warning, "無法使用這張圖片".into(), format!("{e:#}"), None),
        }
    }

    /// A tap on the model's card: the part under it is picked; beside the model, it turns back to rest.
    pub(super) fn skin_tap(&mut self, at: [f32; 2]) {
        let r = self.skin.rect;
        let pose = self.skin.pose(None);
        match crate::skin3d::pick(&pose, [r[2], r[3]], [at[0] - r[0], at[1] - r[1]]) {
            Some(i) => {
                self.skin.part = crate::core::skin_edit::Part::from_index(i as usize);
                self.skin_flash();
            }
            None => self.skin.go_home(),
        }
    }

    /// The chosen part lights up in the accent colour, holds, then fades on Settings' cell-highlight spring (rK1:
    /// response 0.3, ratio 1).
    fn skin_flash(&mut self) {
        self.anims.insert(Key::SkinFlash, crate::motion::Spring::new(1.0, spring::LIST.0, spring::LIST.1));
        self.schedule(Key::SkinFlash, 1.0, 0.45, 0.0, spring::LIST, 0.0);
    }

    // ---------------------------------------------------------------- Settings

    fn page_settings(&mut self, p: &mut Painter) {
        if !self.knives_checked {
            self.knives_checked = true;
            self.send(Command::KnivesCheck);
        }
        let snap = self.snap.clone();
        let st = &snap.settings;
        let (x, w, mut y) = self.page_head(p, "設定", None);
        let mem = self.memory_drag.unwrap_or(st.memory_mb);
        let graphics = match st.graphics {
            GraphicsApi::Default => "由遊戲決定",
            GraphicsApi::OpenGl => "OpenGL",
            GraphicsApi::Vulkan => "Vulkan",
        };
        let appearance = match st.appearance {
            crate::core::Appearance::Auto => "自動",
            crate::core::Appearance::Light => "淺色",
            crate::core::Appearance::Dark => "深色",
        };
        let priority = match st.priority {
            crate::core::Priority::Normal => "一般",
            crate::core::Priority::AboveNormal => "高於一般",
            crate::core::Priority::High => "高",
        };
        let resolution = match st.resolution {
            None => "由遊戲決定".to_string(),
            Some([w, h]) => format!("{w} × {h}"),
        };
        let after = match st.after_launch {
            AfterLaunch::Keep => "保持開啟",
            AfterLaunch::Hide => "縮到最小",
            AfterLaunch::Close => "關閉啟動器",
        };
        // memory row + slider cell
        let rows = vec![
            // its title and value are drawn by the slider (they are its end items: past an end they move with the track)
            Row::new("").icon(Icon::Memory, TILE_GREEN),
            Row::new("圖形 API").icon(Icon::Display, TILE_BLUE).acc(Acc::Menu(graphics.into())).hit(Hit::GraphicsRow),
            Row::new("開始遊戲後").icon(Icon::Play, TILE_ORANGE).acc(Acc::Menu(after.into())).hit(Hit::AfterLaunchRow),
            Row::new("效能套件").icon(Icon::Sparkles, TILE_INDIGO).acc(Acc::Switch(Hit::PerfSwitch, st.perf_pack)),
            Row::new("高效能顯示卡").icon(Icon::Display, TILE_TEAL).acc(Acc::Switch(Hit::GpuSwitch, st.gpu_high_performance)),
            Row::new("遊戲優先順序").icon(Icon::Sort, TILE_RED).acc(Acc::Menu(priority.into())).hit(Hit::PriorityRow),
            Row::new("視窗大小").icon(Icon::Display, TILE_BLUE).acc(Acc::Menu(resolution)).hit(Hit::ResolutionRow),
            Row::new("Discord 狀態").icon(Icon::Person, TILE_INDIGO).acc(Acc::Switch(Hit::DiscordSwitch, st.discord)),
            Row::new("無邊框全螢幕提醒").icon(Icon::Display, TILE_ORANGE).acc(Acc::Switch(Hit::FullscreenSwitch, st.fullscreen_check)),
            Row::new("外觀").icon(Icon::Display, TILE_GRAY).acc(Acc::Menu(appearance.into())).hit(Hit::AppearanceRow),
            Row::new("強調色").icon(Icon::Sparkles, TILE_BLUE).acc(Acc::Menu(accent_name(st.accent).into())).hit(Hit::AccentRow),
            Row::new("降低透明度").icon(Icon::Display, TILE_GRAY).acc(Acc::Switch(Hit::ReduceSwitch, st.reduce_transparency)),
        ];
        let header_y = y;
        y = self.section(
            p,
            x,
            w,
            y,
            Some("遊戲"),
            rows,
            Some("圖形 API 只對 26.x 有效。效能套件是 S1mp1e 量測過的模組與 Java 參數。高效能顯示卡會在 Windows 的圖形設定裡讓遊戲用獨立顯示卡。"),
        );
        // the slider lives in the memory cell's lower half: draw it over the first row
        let first_row_y = header_y + list::HEADER_GAP + list::HEADER;
        self.draw_memory_slider(p, x, w, first_row_y, mem);

        let rows = vec![
            Row::new("液態玻璃").icon(Icon::Sparkles, TILE_ORANGE).acc(Acc::Switch(Hit::GlassSwitch, st.glass)),
            Row::new("遊戲內選單按鍵")
                .icon(Icon::Key, TILE_INDIGO)
                .acc(Acc::Menu(crate::core::modules_cfg::label(snap.menu_key.unwrap_or(crate::core::modules_cfg::DEFAULT_KEY))))
                .hit(Hit::MenuKeyRow),
            {
                // the CS2 knife pack: download, update, or its module's switch
                let k = &snap.knives;
                let row = Row::new("CS2 刀模組").icon(Icon::Sparkles, TILE_RED);
                match (k.busy, k.installed, k.latest) {
                    (Some(f), _, _) => row.sub("下載中…", self.pal.secondary).acc(Acc::Get(format!("{}%", (f * 100.0) as u32), Hit::KnivesGet)),
                    (None, None, _) => row.sub("26.4、26.3、26.2、1.8.9 的刀模組模型", self.pal.secondary).acc(Acc::Get("下載".into(), Hit::KnivesGet)),
                    (None, Some(v), Some(l)) if l > v => {
                        row.sub(format!("第 {v} 版，有第 {l} 版"), self.pal.secondary).acc(Acc::Get("更新".into(), Hit::KnivesGet))
                    }
                    (None, Some(v), _) => row.sub(format!("第 {v} 版"), self.pal.secondary).acc(Acc::Switch(Hit::KnivesSwitch, k.enabled)),
                }
            },
            Row::new("模組更新含測試版").icon(Icon::UpdateCircle, TILE_BLUE).acc(Acc::Switch(Hit::BetaSwitch, st.mod_betas)),
            Row::new("翻譯模組簡介").icon(Icon::Doc, TILE_GRAY).acc(Acc::Switch(Hit::TranslateSwitch, st.translate)),
        ];
        y = self.section(p, x, w, y, Some("模組"), rows, Some("關掉液態玻璃會把 S1mp1e 模組暫時移開，其他模組照常載入。翻譯會把模組簡介送到 Google 翻譯。"));

        let java = match &st.java {
            JavaChoice::Auto => "自動".to_owned(),
            JavaChoice::Custom(path) => path.file_name().map_or("自訂".into(), |n| n.to_string_lossy().into_owned()),
        };
        let jvm = if st.jvm_args.trim().is_empty() {
            "無".to_owned()
        } else {
            st.jvm_args.chars().take(18).collect::<String>() + if st.jvm_args.chars().count() > 18 { "…" } else { "" }
        };
        let rows = vec![
            Row::new("Java").icon(Icon::Terminal, TILE_GRAY).acc(Acc::Menu(java)).hit(Hit::JavaRow),
            Row::new("JVM 參數").icon(Icon::Terminal, TILE_GRAY).acc(Acc::ValueChevron(jvm)).hit(Hit::JvmField),
        ];
        y = self.section(p, x, w, y, Some("Java"), rows, Some("「自動」使用 Mojang 為這個版本指定的 Java，最不容易出錯。"));

        let dir = snap.game_dir.display().to_string();
        let short =
            if dir.chars().count() > 34 { format!("…{}", dir.chars().rev().take(32).collect::<String>().chars().rev().collect::<String>()) } else { dir };
        let rows = vec![
            Row::new("遊戲資料夾").icon(Icon::Folder, TILE_BLUE).acc(Acc::ValueChevron(short)).hit(Hit::GameDirRow),
            Row::new("打開遊戲資料夾").icon(Icon::Folder, TILE_TEAL).acc(Acc::Chevron).hit(Hit::OpenGameDir),
            Row::new("從其他版本搬移遊戲設定").icon(Icon::Share, TILE_INDIGO).acc(Acc::Chevron).hit(Hit::MoveSettingsRow),
        ];
        y = self.section(p, x, w, y, Some("資料夾"), rows, None);

        let fonts = format!("{} · {}", p.fonts.latin, p.fonts.han.trim_start_matches('.'));
        let version_row = match &snap.update {
            Some((v, _, Some(f))) => Row::new("版本")
                .icon(Icon::Cube, TILE_GRAY)
                .sub(format!("正在下載 {v}…"), self.pal.secondary)
                .acc(Acc::Get(format!("{}%", (f * 100.0) as u32), Hit::UpdateGet)),
            Some((v, _, None)) => Row::new("版本")
                .icon(Icon::Cube, TILE_GRAY)
                .sub(format!("{} → {v}", snap.launcher_version), self.pal.secondary)
                .acc(Acc::Get("更新".into(), Hit::UpdateGet)),
            None => Row::new("版本").icon(Icon::Cube, TILE_GRAY).acc(Acc::Value(snap.launcher_version.clone())),
        };
        let rows = vec![
            version_row,
            Row::new("注意事項").icon(Icon::Sparkles, TILE_ORANGE).acc(Acc::Chevron).hit(Hit::TipsRow),
            Row::new("檢查更新").icon(Icon::Refresh, TILE_BLUE).acc(Acc::Chevron).hit(Hit::UpdateCheck),
            Row::new("字型").icon(Icon::Doc, TILE_GRAY).acc(Acc::Value(fonts)),
            Row::new("記錄檔").icon(Icon::Doc, TILE_RED).acc(Acc::Chevron).hit(Hit::LogRow),
            Row::new("開放原始碼授權").icon(Icon::Doc, TILE_GRAY).acc(Acc::Chevron).hit(Hit::NoticesRow),
        ];
        y = self.section(
            p,
            x,
            w,
            y,
            Some("關於"),
            rows,
            Some("記錄檔與當機報告打開前都會先去除登入資料。S1mp1e 不是 Minecraft 官方產品，未經 Mojang 或 Microsoft 認可，也與它們沒有關聯。"),
        );
        self.page_top(p, "設定");
        self.page_end(y);
    }

    /// The memory slider (UISlider read values) drawn in the memory row: track 6 r3 from the label to the value.
    fn draw_memory_slider(&mut self, p: &mut Painter, x: f32, w: f32, row_y: f32, mem: u32) {
        let pal = self.pal;
        let max = self.snap.max_memory_mb.max(2048) as f32;
        // while dragged the thumb follows the pointer continuously (the value snaps to 512 MB)
        // while dragged the knob follows the finger continuously; let go, it glides to the snapped value (no jump)
        let t_mem = ((mem as f32 - 1024.0) / (max - 1024.0)).clamp(0.0, 1.0);
        let t = if self.slider_drag { self.slider_t } else { self.anim(Key::SliderPos, t_mem, (0.3, 1.0)) };
        let over = if self.slider_drag { self.slider_over } else { self.anim(Key::SliderOver, 0.0, style::slider::RETURN) };
        let left = x + list::ICON_TEXT_X + 70.0;
        let right = x + w - list::TRAIL - 64.0;
        let tw = (right - left).max(60.0);
        let cy = row_y + list::ROW * 0.5;
        let k = style::slider::KNOB;
        let held = self.slider_drag;
        // knob → lens 57.33 × 37 on the same lift / land springs as the switch (read)
        let lift = self.val(Key::Press(Hit::MemorySlider), 0.0).clamp(-0.2, 1.2);
        let _ = held;
        let kx = left + k[0] * 0.5 + (tw - k[0]) * t + over;
        // UISlider read: past an end the track lengthens by E = 0.643 × overshoot, its far end staying with the thumb
        // (the near end moves 0.354 × overshoot), and thins to 6 − 0.456 E; the fill is the thumb's centre, tapering to 0
        // over the first ~6 pt and reaching the end over the last ~6 pt
        let e = 0.643 * over.abs();
        let th = (6.0 - 0.456 * e).max(2.0);
        // (rL7: past the max the far end moved 6.81 with the thumb's 7.0, the near end 2.43, the length 4.38)
        let (tl, tr) = if over > 0.0 {
            (left + 0.354 * over, left + tw + 0.354 * over + e)
        } else if over < 0.0 {
            (left + 0.354 * over - e, left + tw + 0.354 * over)
        } else {
            (left, left + tw)
        };
        p.rect(Layer::Content, [tl, cy - th * 0.5, tr - tl, th], [th * 0.5; 4], pal.slider_track);
        // the row's title and value stand at the track's ends like UISlider's minimum / maximum value images, and move
        // with the ends when it is pulled past them (iOS lab rL9: the images follow the ends to 0.01 pt)
        let ty = row_y + (list::ROW - font::BODY_LINE) * 0.5;
        p.text(Layer::Content, label("記憶體", x + list::ICON_TEXT_X + (tl - left), ty, font::BODY, Weight::Regular, pal.label, Align::Left));
        p.text(Layer::Content, label(gb(mem), x + w - list::TRAIL + (tr - (left + tw)), ty, font::BODY, Weight::Regular, pal.secondary, Align::Right));
        let travel = kx - (left + k[0] * 0.5);
        let span = tw - k[0];
        // the fill tapers to 0 over the first 6 pt; over the last 6 pt its tail runs ahead of the knob to the track's end,
        // following on a critically damped 0.077 s spring (iOS lab rL4)
        let tail_target = if travel > span - 6.0 { (tr - kx) * ((travel - (span - 6.0)) / 6.0).clamp(0.0, 1.0) } else { 0.0 };
        let tail = self.anim(Key::SliderFill, tail_target, (0.077, 1.0)).max(0.0);
        let fill_end = if travel < 6.0 { left + travel.max(0.0) / 6.0 * (k[0] * 0.5 + 6.0) } else { (kx + tail).min(tr) };
        p.rect(Layer::Content, [tl, cy - th * 0.5, (fill_end - tl).max(0.0), th], [th * 0.5; 4], pal.slider_fill);
        let l = style::slider::LENS;
        // the lens's jelly (iOS lab rL5): the stretch follows the CHANGE of the knob's speed — K (v − v_slow) through a
        // 2nd-order filter, v_slow the speed low-passed over 0.116 s — so a steady drag leaves the lens round; the area is
        // kept (y = 1 / x) and the trailing side stretches (the lens slides back by 0.174 of its width per unit)
        let mut jelly = 0.0;
        if self.slider_drag || lift.abs() > 0.001 || self.slider_jelly.s.abs() > 1e-4 || self.slider_jelly.v.abs() > 1e-3 {
            let dt = self.last_dt;
            let v = self.slider_jelly_prev.map_or(0.0, |px| (kx - px) / dt);
            self.slider_jelly_prev = Some(kx);
            self.slider_vslow += (v - self.slider_vslow) * (1.0 - (-dt / spring::SLIDER_JELLY_TAU).exp());
            let target = spring::SLIDER_JELLY_K * (v - self.slider_vslow);
            let n = (dt / crate::motion::STEP).ceil().max(1.0);
            for _ in 0..n as u32 {
                self.slider_jelly.step(target, spring::SLIDER_JELLY.0, spring::SLIDER_JELLY.1, dt / n);
            }
            jelly = self.slider_jelly.s.clamp(-0.3, 0.3);
        } else {
            self.slider_jelly_prev = None;
            self.slider_vslow = 0.0;
        }
        let bw = k[0] + (l[0] - k[0]) * lift;
        let kw = bw * (1.0 + jelly);
        let kh = (k[1] + (l[1] - k[1]) * lift) / (1.0 + jelly);
        let lx = kx - spring::SLIDER_JELLY_SHIFT * bw * jelly;
        let rest = (1.0 - lift).clamp(0.0, 1.0);
        // the resting knob's shadow, soft (CALayer opacity 0.14, radius 5, offset (0, 1))
        let sh = style::slider::SHADOW;
        p.shadow(Layer::Content, [lx - kw * 0.5, cy - kh * 0.5 + sh[2], kw, kh], kh * 0.5, sh[1], [0.0, 0.0, 0.0, sh[0] * rest]);
        p.rect(Layer::Content, [lx - kw * 0.5, cy - kh * 0.5, kw, kh], [kh * 0.5; 4], [1.0, 1.0, 1.0, rest]);
        if lift > 0.01 {
            // the slider's own lens (the Brightness slider's, read from iOS's glass uniforms): clear centre, blurred rim,
            // the track under it lensed, and the lens's innerShadowView inside it (rL5: opacity 0.12, offset (0, 7),
            // radius 3, each × the lift) over the glass
            p.scene.glass.push(Material::slider_lens_gpu(lift.min(1.0), &Shape::capsule(kw, kh), [lx * p.scale, cy * p.scale], style::slider::LENS_WARP));
            let ls = style::slider::LIFT_SHADOW;
            let lf = lift.clamp(0.0, 1.2);
            p.inner_shadow(Layer::Overlay, [lx - kw * 0.5, cy - kh * 0.5, kw, kh], kh * 0.5, ls[2] * lf, (ls[1] * lf).max(0.3), [0.0, 0.0, 0.0, ls[0] * lf]);
        }
        self.slider_knob_pt = [kx, cy];
        ctrl_log(&format!(
            "slider,{:.5},{:.3},{:.3},{:.3},{:.3},{:.4},{:.4},{:.3},{:.3},{:.3},{:.3}",
            self.time,
            kx - left,
            cy,
            kw,
            kh,
            (1.0 - lift).clamp(0.0, 1.0),
            lift,
            tl - left,
            tr - left,
            th,
            fill_end - left
        ));
        p.hit(Hit::MemorySlider, [left - 4.0, cy - 18.0, tw + 8.0, 36.0]);
    }

    // ---------------------------------------------------------------- menu

    /// The iOS 26 button → menu morph, from the per-frame read of the home-screen Edit menu (glass-live-values.md,
    /// "Edit button -> menu morph, complete per-frame model"; the close refitted 2026-12-05 on iOS's frame clock, and
    /// its layer tree read mid-morph): two glass shapes in one SDF, blended by a smooth-union radius. The trigger
    /// shrinks to a 7 pt dot that ends inside the menu; the menu grows out of a 14 pt disc at the trigger's centre.
    /// Content cross-fades inside both shapes: the rows (a portal of the list, opacity p, blur 4·(1 − p)) and the
    /// trigger's own content (opacity 1 − p, blur 4·p), each pinned to the top of its shape and scaled with it; the
    /// list view's own shrink-and-fade on close is hidden behind that portal, so it is not drawn.
    fn draw_menu(&mut self, p: &mut Painter) {
        let pal = self.pal;
        self.menu_box = None;
        // the trigger moves with its page (a fast scroll while the menu closes back into it): the morph goes with it.
        // Its size too: a pick that changed what it shows resized it (a row's value button, the version capsule's
        // title), and UIKit's dismissal ends in the button as it is now, its new title already in it. Its own box: a
        // list row's value button (self.triggers), else its hit rectangle (open_menu starts from the same one).
        if let Some(m) = &mut self.menu {
            let now = m.trigger_hit.and_then(|th| {
                self.triggers
                    .iter()
                    .rev()
                    .find(|(x, _, _)| *x == th)
                    .map(|(_, r, _)| *r)
                    .or_else(|| p.hits.iter().rev().find(|(x, _)| *x == th).map(|(_, r)| *r))
            });
            if let (Some(r), Some(seen)) = (now, m.trigger_seen) {
                for i in 0..4 {
                    m.anchor[i] += r[i] - seen[i];
                }
            }
            if now.is_some() {
                m.trigger_seen = now;
            }
        }
        let Some(m) = &self.menu else { return };
        let (kind, anchor, items, selected, up, closing) = (m.kind, m.anchor, m.items.clone(), m.selected, m.up, m.closing);
        let (glass_trigger, scrolled_at) = (m.glass_trigger, m.scrolled_at);
        // the trigger's content as its row draws it THIS frame (a pick has already changed it: iOS shows the new value
        // shrinking back into the button), else as it was when the menu opened (the glass capsules keep theirs, updated
        // by menu_pick)
        let trigger =
            m.trigger_hit.and_then(|th| self.triggers.iter().rev().find(|(x, _, _)| *x == th).map(|(_, _, tc)| tc.clone())).or_else(|| m.trigger.clone());
        let t_open = self.time - m.opened_at;
        let t_close = self.time - m.closed_at;
        let [w, h] = self.size;
        // every spring of the morph was scheduled when it opened / began closing (open_menu, close_menu): read them
        let pm = self.val(Key::MenuMorph, if closing { 0.0 } else { 1.0 });
        let row = MENU_ROW;
        let strip = |s: &str| s.trim_start_matches("✓ ").trim_start_matches("! ").trim_start_matches("~ ").to_owned();
        let widest = items.iter().map(|s| p.measure(&strip(s), font::BODY, Weight::Regular)).fold(0.0, f32::max);
        let force_w = self.menu.as_ref().and_then(|m| m.force_w);
        // UIKit's menus (rK1 btnmenu / ctxmenu): at least 250 wide; text 28 pt in, or 59 behind a leading check / image
        // column when any row has one (the Edit menu's icon column), 28 pt clear at the end
        let check_col = selected.is_some() || items.iter().any(|s| s.starts_with("✓ "));
        let text_x = if force_w.is_some() {
            59.0
        } else if check_col {
            40.667
        } else {
            28.0
        };
        let mw = force_w.unwrap_or((widest + text_x + 28.0).max(250.0));
        // a "—" item is a group separator (9 pt), the others are rows; "✓ " / "! " / "~ " mark checked / destructive /
        // unavailable (dimmed, not pickable) items
        let height_of = |it: &String| if it == "—" { 9.0 } else { row };
        let tops: Vec<f32> = items
            .iter()
            .scan(0.0f32, |acc, it| {
                let t = *acc;
                *acc += height_of(it);
                Some(t)
            })
            .collect();
        let content_h: f32 = items.iter().map(height_of).sum();
        let full = MENU_PAD + content_h + MENU_PAD;
        // a menu taller than the room it has scrolls (UIMenu does the same); the version picker's shows five rows
        let room = if up { anchor[1] - 15.0 - 12.0 } else { h - (anchor[1] + anchor[3] + 15.0) - 12.0 };
        let most = if kind == MenuKind::Version { MENU_PAD + VERSION_MENU_ROWS * row + MENU_PAD } else { f32::MAX };
        let mh = full.min(most).min(room.max(row * 3.0 + 2.0 * MENU_PAD));
        let scroll_max = (full - mh).max(0.0);
        if let Some(m) = &mut self.menu {
            m.scroll_max = scroll_max;
            m.scroll = m.scroll.clamp(0.0, scroll_max);
            m.scroll_to = m.scroll_to.clamp(0.0, scroll_max);
        }
        let scroll = self.menu.as_ref().map_or(0.0, |m| m.scroll);
        // layout: 15 pt beyond the trigger's far edge; horizontally the way UIMenu attaches to its source — a trigger
        // in the left third keeps the menu's leading edge 2.33 pt before its own (the home screen's Edit button), one in
        // the right third its trailing edge 2.33 pt past its own, one in the middle is centred under it. `sx` mirrors the
        // trigger's path into the menu the same way.
        let tcx = anchor[0] + anchor[2] * 0.5;
        let sx = if tcx < w / 3.0 {
            1.0
        } else if tcx > w * 2.0 / 3.0 {
            -1.0
        } else {
            0.0
        };
        let mx_want = if sx > 0.0 {
            anchor[0] - 2.33
        } else if sx < 0.0 {
            anchor[0] + anchor[2] + 2.33 - mw
        } else {
            tcx - mw * 0.5
        };
        let mx = mx_want.clamp(12.0, w - 12.0 - mw);
        let my = if up { (anchor[1] - 15.0 - mh).max(12.0) } else { (anchor[1] + anchor[3] + 15.0).min(h - 12.0 - mh) };
        let dir = if up { -1.0 } else { 1.0 };
        let (bcx, bcy) = (anchor[0] + anchor[2] * 0.5, anchor[1] + anchor[3] * 0.5);
        let (mcx, mcy) = (mx + mw * 0.5, my + mh * 0.5);

        // menu centre y on its own spring: open [0.53, 0.27] (drops below the straight path); close [0.82, 0.42]
        // 5 ms in, pushed away from the trigger first
        let py = if closing { self.val(Key::MenuY, 0.0) } else { crate::motion::sample_curve(&spring::MENU_Y_OPEN, t_open).0 };
        // corner (unscaled): open R 159 → 32 [0.75, 0.36] after 61 ms; close R = 32 + (w/2 − 32)·(1 − p), at most a
        // circle (read: exactly linear in p, held at 125 = 250/2 while p dips below 0)
        let r_cap = if closing { (32.0 + (mw * 0.5 - 32.0) * (1.0 - pm)).min(mw * 0.5) } else { self.val(Key::MenuR, 32.0) };
        // trigger width 66 → 28 (here: its own width → its height) [1.0, 0.19] after 14 ms; on p when closing
        let bw0 = anchor[2];
        let bh0 = anchor[3];
        let bwp = bw0 + (bh0 - bw0) * if closing { pm } else { self.val(Key::MenuBtnW, 1.0) };
        // trigger centre: an open ends it inside the menu at (+22, +49), x [0.75, 0.372], y on p; a close picks the dot
        // up on the menu's top edge (+21.7, half height + 15 − 0.42) and brings x / y back on their own springs
        let bx = self.val(Key::MenuBtnX, if closing { 0.0 } else { 1.0 });
        let b_c = if closing {
            let by = self.val(Key::MenuBtnY, 0.0);
            [bcx + sx * 21.7 * bx, bcy + dir * (bh0 * 0.5 + 15.0 - 0.42) * by]
        } else {
            [bcx + sx * 22.0 * bx, bcy + dir * 49.0 * pm]
        };
        // the trigger shape's scale: open from its press scale on its own spring (MenuBtnS); close in step with p
        let b_scale = if closing { 1.0 + (0.25 - 1.0) * pm.clamp(-0.1, 1.1) } else { self.val(Key::MenuBtnS, 0.25) };
        let b_half = [bwp * 0.5 * b_scale, bh0 * 0.5 * b_scale];
        // menu: unscaled box mw × lerp(mw, mh, p), scaled 14/mw → 1, centre x linear in p
        let s_m = (14.0 / mw) + (1.0 - 14.0 / mw) * pm;
        let mh_u = mw + (mh - mw) * pm.clamp(-0.1, 1.1);
        let m_half = [mw * 0.5 * s_m, mh_u * 0.5 * s_m];
        let mut m_c = [bcx + (mcx - bcx) * pm, bcy + (mcy - bcy) * py];
        // the centre's own spring swings past the end (read: up to 32 pt); keep the shape inside the window
        m_c[1] = m_c[1].clamp(6.0 + m_half[1], (h - 6.0 - m_half[1]).max(6.0 + m_half[1]));
        let m_radius = (mh_u * 0.5).min(r_cap) * s_m;
        // held inside the open menu, the whole list view stretches toward the finger and is dragged along (rA8: no lift;
        // 170 pt past the menu it is 1.023 × as tall and 2.9 pt along — drift = height × k); let go it springs back on
        // (0.6, 0.5) from wherever it is (FlexPress::stretch, the menu spec)
        let (fkx, fky, fdx, fdy) =
            self.flex.iter().rev().find(|f| f.menu).map_or((0.0, 0.0, 0.0, 0.0), |f| (f.stretch[0].x, f.stretch[1].x, f.stretch[2].x, f.stretch[3].x));
        let (fsx, fsy) = (1.0 + fkx - fky, 1.0 - fkx + fky);
        let m_half = [m_half[0] * fsx, m_half[1] * fsy];
        m_c = [m_c[0] + fdx, m_c[1] + fdy];
        let m_radius = m_radius * fsx.min(fsy);
        // the rows and the trigger's content scale with it
        let s_m = s_m * (fsx + fsy) * 0.5;
        // smooth-union radius (CASDFLayer.gaussianRadius): toward 20 at once, sent back to 0 148 ms into an open /
        // 44 ms into a close (critically damped both ways)
        let smooth = self.val(Key::MenuSmooth, 0.0);

        // one glass element: the menu shape with the trigger shape unioned in
        // from the trigger's own glass to the menu's (the Edit capsule in the iOS read; the version picker is search-bar glass)
        let bar_trigger = self.menu.as_ref().and_then(|m| m.trigger_hit).is_some_and(|t| {
            matches!(t, Hit::AccountChip | Hit::Stop | Hit::ModMore | Hit::ModSelect | Hit::WorldRefresh | Hit::ModSortRow | Hit::ModChip(_) | Hit::ModBar(_))
        });
        let from = if self.menu.as_ref().is_some_and(|m| m.force_w.is_some()) {
            Material::EDIT_CAPSULE
        } else {
            let (kind, base) = if bar_trigger {
                (crate::glass::Adaptive::Bar, Material::bar(bh0, p.light))
            } else {
                (crate::glass::Adaptive::Button, Material::regular(bh0, p.light))
            };
            match self.menu.as_ref().and_then(|m| m.trigger_hit) {
                Some(t) => {
                    let face = self.glass_face(super::LookKey::Hit(t), kind, anchor, bh0, p.scale);
                    base.with_face(&face, bh0)
                }
                None => base,
            }
        };
        let mat = if glass_trigger { Material::lerp(&from, &Material::EDIT_MENU, pm.clamp(0.0, 1.0)) } else { Material::EDIT_MENU };
        let appear = if glass_trigger { 1.0 } else { pm.clamp(0.0, 1.0) };
        let mut g = mat.to_gpu(&Shape::new(m_half[0] * 2.0, m_half[1] * 2.0, m_radius), [m_c[0] * p.scale, m_c[1] * p.scale], appear);
        let off = [b_c[0] - m_c[0], b_c[1] - m_c[1]];
        g.morph = [off[0], off[1], b_half[0], b_half[1]];
        g.morph2 = [b_half[1], smooth.max(0.5), if pm < 0.999 || closing { 1.0 } else { 0.0 }, 0.0];
        // the quad must cover the trigger shape too
        let reach = (off[0].abs() + b_half[0] - m_half[0]).max(off[1].abs() + b_half[1] - m_half[1]).max(0.0);
        g.shape[3] = g.shape[3].max(reach + 4.0);
        p.sc().glass.push(g);

        if !closing {
            p.hit(Hit::MenuScrim, [0.0, 0.0, w, h]);
            p.hit(Hit::MenuCard, [mx, my, mw, mh]);
        }
        let m_box = [m_c[0] - m_half[0], m_c[1] - m_half[1], m_half[0] * 2.0, m_half[1] * 2.0];
        let b_box = [b_c[0] - b_half[0], b_c[1] - b_half[1], b_half[0] * 2.0, b_half[1] * 2.0];
        self.menu_box = (!closing).then_some([mx, my, mw, mh]);
        // a press inside the menu lights it under the finger (the menu variant), carried with the menu's shape; the
        // lights are the glass's own layers, so a glass that melts away (a plain trigger's menu closing) takes them along
        for f in self.flex.iter().filter(|f| f.menu) {
            let rel = f.glow_rel();
            let (kx, ky) = (m_half[0] * 2.0 / mw.max(1.0), m_half[1] * 2.0 / mh.max(1.0));
            let at = [m_c[0] + rel[0] * kx, m_c[1] + rel[1] * ky];
            let mut g = f.glow_gpu(self.time, (m_c, m_half, m_radius), at, ky, p.scale, p.light);
            g[2][2] *= appear;
            g[3][3] *= appear;
            p.sc().flex_glows.push(g);
        }
        // the press's lights are the trigger's own sublayers: they ride on its shape as it shrinks into the menu,
        // scaled with it (from its lifted size when it opened) and clipped to it
        if let Some(th) = self.menu.as_ref().and_then(|m| m.trigger_hit) {
            let k0 = self.menu.as_ref().map_or(1.0, |m| m.press_scale).max(0.01);
            let (kx, ky) = (bwp / bw0.max(1.0) * b_scale / k0, b_scale / k0);
            for f in self.flex.iter().filter(|f| f.hit == th) {
                let rel = f.glow_rel();
                let at = [b_c[0] + rel[0] * kx, b_c[1] + rel[1] * ky];
                let mut g = f.glow_gpu(self.time, (b_c, b_half, b_half[0].min(b_half[1])), at, ky, p.scale, p.light);
                g[2][2] *= appear;
                g[3][3] *= appear;
                p.sc().flex_glows.push(g);
            }
        }
        // test only: one line per frame of the shapes, in the iOS Edit menu's coordinates (trigger centre at 70, 30)
        if let Some(path) = crate::dev::var("S1MP1E_MENULOG") {
            use std::io::Write;
            let (ox, oy) = (bcx - 70.0, bcy - 30.0);
            if let Ok(mut f) = std::fs::OpenOptions::new().create(true).append(true).open(path) {
                let _ = writeln!(
                    f,
                    "{},{},{:.5},{:.3},{:.3},{:.3},{:.3},{:.3},{:.3},{:.3},{:.3},{:.3},{:.3},{:.4},{:.4}",
                    closing as u8,
                    if closing { t_close } else { t_open },
                    pm,
                    m_c[0] - ox,
                    m_c[1] - oy,
                    m_half[0],
                    m_half[1],
                    m_radius,
                    b_c[0] - ox,
                    b_c[1] - oy,
                    b_half[0],
                    b_half[1],
                    smooth,
                    s_m,
                    b_scale
                );
            }
        }
        let blur = spring::MENU_CONTENT_BLUR;
        let rows_a = pm.clamp(0.0, 1.0);
        let lab_a = (1.0 - pm).clamp(0.0, 1.0);
        // the trigger's content (opacity 1 − p, blur 4·p), pinned to the top of each shape: in the trigger shape scaled
        // with its width (k = width / rest width, ×0.25…1), across the menu shape stretched to its width (mw / rest width)
        // a pop-up button's release highlight keeps fading inside the morph (the morph shows the button's own content)
        let trig_hl = self.menu.as_ref().and_then(|m| m.trigger_hit).map_or(0.0, |h| self.popup_highlight(h, false));
        if let Some(tc) = trigger.as_ref().filter(|_| lab_a > 0.002) {
            let tcol = style::mix(tc.color, [1.0, 1.0, 1.0, tc.color[3]], 0.2 * trig_hl);
            let kb = (bwp / bw0) * b_scale;
            let km = (mw / bw0) * s_m;
            // a glass trigger's label is a portal of its glass (iOS: SBHEditButton's background view), stretched over the
            // menu shape too; a plain trigger (a row's value) has no glass to carry it: its menu melts away as it closes
            // and a copy stretched over it would float over the page, sharp and cut by the shape (「縮回去的時候 在菜單上
            // 的字體會留在上面」) — it comes back in the trigger shape only
            let shapes = [(kb, [b_c[0], b_box[1]], b_box), (km, [m_c[0], m_box[1]], m_box)];
            for &(k, top_centre, bounds) in &shapes[..if glass_trigger { 2 } else { 1 }] {
                if k * tc.size < 1.5 {
                    continue;
                }
                let layer = p.group(blur * pm.max(0.0) * k, lab_a, bounds);
                let at = |u: f32, v: f32| [top_centre[0] + k * (u - bw0 * 0.5), top_centre[1] + k * v];
                let o = at(tc.text_at[0], tc.text_at[1]);
                let mut t = label(&tc.text, o[0], o[1], tc.size * k, tc.weight, tcol, Align::Left);
                t.line_height = tc.size * 17.0 / 14.0 * k;
                t.clip = Some(bounds);
                p.text(layer, t);
                if let Some((icon, c, size, color)) = tc.icon {
                    let ic = if trig_hl > 0.0 { style::mix(color, [1.0, 1.0, 1.0, color[3]], 0.2 * trig_hl) } else { color };
                    p.icon(layer, icon, at(c[0], c[1]), size * k, ic);
                }
            }
        }
        if rows_a < 0.002 {
            return;
        }
        // the rows (opacity p, blur 4·(1 − p) in their own space), pinned to the top of the menu shape, scaled with it
        let layer = p.group(blur * (1.0 - pm).max(0.0) * s_m, rows_a, m_box);
        let top = m_box[1];
        let left = m_box[0];
        let clip = [left, top + 4.0 * s_m, m_box[2], (m_box[3] - 8.0 * s_m).max(0.0)];
        // the pointer highlight follows between rows (iPadOS pointer: tracking 0.85 / 0.2) and fades with hover
        let hovered = match self.hover {
            Some(Hit::MenuItem(i)) if !closing => Some(i as usize),
            _ => None,
        };
        let hy = self.anim(Key::MenuHover, hovered.map_or(0.0, |i| i as f32), (0.2, 0.85));
        let hon = self.anim(Key::MenuHoverOn, hovered.is_some() as u8 as f32, spring::DEFAULT);
        if hon > 0.01 {
            let i0 = (hy.floor() as usize).min(tops.len().saturating_sub(1));
            let i1 = (i0 + 1).min(tops.len().saturating_sub(1));
            let ty = tops.get(i0).copied().unwrap_or(0.0) + (tops.get(i1).copied().unwrap_or(0.0) - tops.get(i0).copied().unwrap_or(0.0)) * hy.fract();
            let ry = top + (10.0 + ty - scroll) * s_m;
            // the menu's highlight capsule (rA2: _UIVisualEffectContentView 230 × 35.67 in a 250 pt menu, inset 10, radius
            // 17.83, a vibrant matrix c' ≈ 1.09c − 0.11·luma + 0.12 over the menu glass): about +0.12 on the glass under it
            let rr = [left + 10.0 * s_m, ry.max(clip[1]), (mw - 20.0) * s_m, (row * s_m).min(clip[1] + clip[3] - ry.max(clip[1])).max(0.0)];
            let lift = if pal.light { 0.6 } else { 0.16 };
            p.rect(layer, rr, [row * 0.5 * s_m; 4], [1.0, 1.0, 1.0, lift * hon]);
        }
        for (i, it) in items.iter().enumerate() {
            let ry = top + (10.0 + tops[i] - scroll) * s_m;
            if it == "—" {
                let sy = ry + 4.5 * s_m;
                if sy > clip[1] && sy < clip[1] + clip[3] {
                    p.rect(layer, [left + 24.0 * s_m, sy, (mw - 48.0) * s_m, 0.5 * s_m], [0.0; 4], pal.separator);
                }
                continue;
            }
            let rh = row * s_m;
            if ry + rh < clip[1] || ry > clip[1] + clip[3] {
                continue;
            }
            // a row partly scrolled out shows as strongly as the part of it still in, so rows slip away softly
            let part = (((ry + rh).min(clip[1] + clip[3]) - ry.max(clip[1])) / rh).clamp(0.0, 1.0);
            let off = it.starts_with("~ ");
            let (checked, red, text) = if let Some(t) = it.strip_prefix("✓ ") {
                (true, false, t)
            } else if let Some(t) = it.strip_prefix("! ") {
                (false, true, t)
            } else if let Some(t) = it.strip_prefix("~ ") {
                (false, false, t)
            } else {
                (false, false, it.as_str())
            };
            // the check is not clipped like the text: it has faded out by the time its 16 pt reach the edge
            let clear = 1.0 - (row - 16.0) * 0.5 / row;
            let check_a = ((part - clear) / (1.0 - clear)).clamp(0.0, 1.0);
            if (selected == Some(i) || checked) && check_a > 0.0 {
                // the menu's checkmark image is 11.67 × 10 (rA2), 0.7 of the table's 16.67 × 15.33 (drawn at 18)
                p.icon(layer, Icon::Check, [left + 25.5 * s_m, ry + rh * 0.5], 12.6 * s_m, style::with_alpha(pal.label, check_a * 0.96));
            }
            let mut t = label(
                text,
                left + text_x * s_m,
                ry + (row - font::BODY_LINE) * 0.5 * s_m,
                font::BODY * s_m,
                Weight::Regular,
                style::with_alpha(
                    if red {
                        pal.red
                    } else if off {
                        pal.tertiary
                    } else {
                        pal.label
                    },
                    part,
                ),
                Align::Left,
            );
            t.line_height = 17.0 * s_m;
            t.clip = Some(clip);
            p.text(layer, t);
            let visible = [left + 6.0, ry.max(clip[1]), mw - 12.0, (ry + rh).min(clip[1] + clip[3]) - ry.max(clip[1])];
            if !closing && pm > 0.6 && visible[3] > 4.0 && !off {
                p.hit(Hit::MenuItem(i as u16), visible);
            }
        }
        // the scroll indicator (UIScrollView's 3 pt bar on the trailing side, kept 22 pt from the ends so it stays
        // inside the round corners): on opening, while the rows move and 0.7 s after, then it fades over 0.5 s
        let since = self.time - scrolled_at;
        let shown = if since < 0.7 { 1.0 } else { (1.0 - (since - 0.7) / 0.5).max(0.0) };
        if scroll_max > 0.5 && shown > 0.0 {
            let inset = 22.0;
            let track = mh - 2.0 * inset;
            let len = (track * mh / full).clamp(18.0_f32.min(track), track);
            let y = inset + (track - len) * (scroll / scroll_max).clamp(0.0, 1.0);
            let bar = [left + (mw - 10.0) * s_m, top + y * s_m, 3.0 * s_m, len * s_m];
            p.rect(layer, bar, [1.5 * s_m; 4], style::with_alpha(pal.label, 0.35 * shown));
        }
    }

    // ---------------------------------------------------------------- sheets

    fn draw_sheet(&mut self, p: &mut Painter) {
        let pal = self.pal;
        let Some(sheet) = &self.sheet else { return };
        let kind = sheet.kind.clone();
        let closing = sheet.closing;
        let [w, h] = self.size;
        // UIKit sheet presentation (rS1, Clock Add Alarm): slides up from below the screen on a critically damped
        // spring of response 0.335 (per-frame fit, 0.96 pt rms over 793 pt); the dimming view behind it is black at
        // 0.2, faded on a critically damped spring of response 0.2667 (CASpringAnimation stiffness 555.03, damping 47.12)
        // questions, confirmations and one-line inputs are iOS alerts (ui/alert.rs), the rest are sheets
        let is_alert = Ui::is_alert(&kind);
        let ps = if is_alert { 1.0 } else { self.anim(Key::SheetIn, if closing { 0.0 } else { 1.0 }, spring::SHEET) };
        let a = 1.0f32;
        if !is_alert {
            let dim = self.anim(Key::SheetDim, if closing { 0.0 } else { 1.0 }, spring::SHEET_DIM).clamp(0.0, 1.0);
            p.rect(Layer::Content, [0.0, 0.0, w, h], [0.0; 4], [0.0, 0.0, 0.0, 0.2 * dim]);
            if !closing {
                p.hit(Hit::SheetScrim, [0.0, 0.0, w, h]);
            }
        }
        if matches!(kind, SheetKind::Tips) {
            self.draw_tips(p, ps, closing);
            return;
        }
        let (title, body, buttons, field): (String, String, Vec<SheetButton>, Option<&str>) = match &kind {
            SheetKind::Tips => (String::new(), String::new(), Vec::new(), None),
            SheetKind::Login { code: None, error: None } => {
                ("登入 Microsoft".into(), "正在向 Microsoft 取得登入代碼…".into(), vec![("取消".into(), pal.label, false)], None)
            }
            SheetKind::Login { error: Some(e), .. } => {
                ("登入失敗".into(), e.clone(), vec![("關閉".into(), pal.label, false), ("再試一次".into(), pal.tint, true)], None)
            }
            SheetKind::Login { code: Some((c, uri)), .. } => (
                "登入 Microsoft".into(),
                format!("在瀏覽器打開 {uri}，輸入下面的代碼。完成後這裡會自動關閉。\n\n{c}"),
                vec![("取消".into(), pal.label, false), ("複製代碼並打開".into(), pal.tint, true)],
                None,
            ),
            SheetKind::Offline => (
                "使用離線名稱".into(),
                "3 到 16 個英文字母、數字或底線。離線名稱不能進正版伺服器。".into(),
                vec![("取消".into(), pal.label, false), ("加入".into(), pal.tint, true)],
                Some("名稱"),
            ),
            SheetKind::JoinAddress => (
                "加入朋友".into(),
                "貼上朋友傳給你的網址（例如 xxx.jp.e4mc.link），或區域網路的 IP:連接埠。".into(),
                vec![("取消".into(), pal.label, false), ("加入".into(), pal.tint, true)],
                Some("網址"),
            ),
            SheetKind::ProfileName => (
                "儲存為方案".into(),
                "記下現在開著哪些模組，之後在「…」選單一鍵切換（像 PvP、生存各一套）。".into(),
                vec![("取消".into(), pal.label, false), ("儲存".into(), pal.tint, true)],
                Some("方案名稱"),
            ),
            SheetKind::Remove { name, .. } => (
                format!("移除「{name}」？"),
                "這台電腦上的登入資料會被刪除，之後需要重新登入。".into(),
                vec![("取消".into(), pal.label, false), ("移除".into(), pal.red, true)],
                None,
            ),
            SheetKind::JvmArgs => (
                "JVM 參數".into(),
                "額外的 Java 參數，用空白分隔。記憶體請用「記憶體」設定。".into(),
                vec![("取消".into(), pal.label, false), ("儲存".into(), pal.tint, true)],
                Some("例如 -XX:+UseZGC"),
            ),
            SheetKind::JavaPath => (
                "自訂 Java".into(),
                "javaw.exe 的完整路徑。版本不合時會自動改用 Mojang 的 Java。".into(),
                vec![("取消".into(), pal.label, false), ("儲存".into(), pal.tint, true)],
                Some("C:\\…\\bin\\javaw.exe"),
            ),
            SheetKind::ModDetail(file) => {
                let (t, b, btns) = self.mod_detail(file);
                (t, b, btns, None)
            }
            SheetKind::WorldDetail(folder) => {
                let (t, b, btns) = self.world_detail(folder);
                (t, b, btns, None)
            }
            SheetKind::ProjectDetail(id) => {
                let (t, b, btns) = self.project_detail(id);
                (t, b, btns, None)
            }
            SheetKind::Ask(a) => {
                let mut b = vec![("取消".into(), pal.label, false)];
                if let Some((t, _)) = &a.alt {
                    b.push((t.clone(), pal.label, false));
                }
                b.push((a.ok.clone(), if a.destructive { pal.red } else { pal.tint }, true));
                (a.title.clone(), a.body.clone(), b, None)
            }
        };
        if is_alert {
            let (message, code) = match body.split_once("\n\n") {
                Some((b, c)) if matches!(kind, SheetKind::Login { code: Some(_), .. }) => (b.to_owned(), Some(c.to_owned())),
                _ => (body.clone(), None),
            };
            let actions = buttons.iter().enumerate().map(|(i, (t, c, _))| (t.clone(), *c == pal.red, i == 0)).collect();
            let content = super::alert::AlertContent { title, message, code, actions, field: field.map(str::to_owned) };
            self.draw_alert(p, &content, closing);
            return;
        }
        let sw = 380.0f32.min(w - 48.0);
        let body_lines = body.chars().count() as f32 / 26.0 + body.matches('\n').count() as f32;
        let code_h = if matches!(kind, SheetKind::Login { code: Some(_), .. }) { 36.0 } else { 0.0 };
        let column = buttons.len() > 3;
        let buttons_h = if column { buttons.len() as f32 * 44.0 + (buttons.len() as f32 - 1.0) * 8.0 } else { 44.0 };
        let max_lines =
            if matches!(kind, SheetKind::ModDetail(_) | SheetKind::ProjectDetail(_) | SheetKind::WorldDetail(_) | SheetKind::Ask(_)) { 16.0 } else { 6.0 };
        let body_lines = body_lines.min(max_lines);
        let sh = 22.0 + 24.0 + 10.0 + 20.0 * body_lines.ceil().max(1.0) + code_h + if field.is_some() { 52.0 } else { 0.0 } + 20.0 + buttons_h + 22.0;
        let sh = sh.min(h - 40.0);
        // a centred form sheet (iPad idiom) travels up from just below the window
        let rest_y = h * 0.5 - 20.0;
        let start_y = h + sh * 0.5 + 12.0;
        let (cx, cy) = (w * 0.5, start_y + (rest_y - start_y) * ps);
        let r = [cx - sw * 0.5, cy - sh * 0.5, sw, sh];
        // an iOS 26 sheet: opaque systemBackground, corners 38 (rK1 nav sheet, rS1)
        p.rect(Layer::Overlay, r, [38.0; 4], if pal.light { [1.0, 1.0, 1.0, 1.0] } else { [0.0, 0.0, 0.0, 1.0] });
        if !closing {
            p.hit(Hit::SheetCard, r);
        }
        let fade = |c: [f32; 4]| style::with_alpha(c, a);
        let mut y = r[1] + 22.0;
        p.text(Layer::Overlay, label(&title, r[0] + 24.0, y, font::TITLE3, Weight::Semibold, fade(pal.label), Align::Left));
        y += 24.0 + 10.0;
        let (body_text, code) = match body.split_once("\n\n") {
            Some((b, c)) if code_h > 0.0 => (b.to_owned(), Some(c.to_owned())),
            _ => (body.clone(), None),
        };
        let mut t = label(&body_text, r[0] + 24.0, y, font::BODY, Weight::Regular, fade(pal.secondary), Align::Left);
        t.max_width = sw - 48.0;
        t.lines = max_lines as u32;
        t.line_height = 20.0;
        p.text(Layer::Overlay, t);
        y += 20.0 * (body_text.chars().count() as f32 / 26.0).ceil().max(1.0);
        if let Some(c) = code {
            y += 8.0;
            p.text(Layer::Overlay, label(&c, r[0] + sw * 0.5, y, 28.0, Weight::Semibold, fade(pal.label), Align::Center));
            y += code_h;
        }
        if let Some(ph) = field {
            y += 12.0;
            let fr = [r[0] + 24.0, y, sw - 48.0, 36.0];
            p.rect(Layer::Overlay, fr, [10.0; 4], fade(pal.field));
            if let Some(f) = &self.field {
                let shown = if f.text.is_empty() { (ph.to_owned(), pal.tertiary) } else { (f.text.clone(), pal.label) };
                let mut tt = label(&shown.0, fr[0] + 12.0, fr[1] + 9.5, font::BODY, Weight::Regular, fade(shown.1), Align::Left);
                tt.clip = Some([fr[0] + 8.0, fr[1], fr[2] - 16.0, fr[3]]);
                p.text(Layer::Overlay, tt);
                // caret (UITextCursorView's blink)
                let ca = if self.down.is_some() { 1.0 } else { style::caret_alpha(self.time - self.caret_moved) };
                if ca > 0.0 {
                    let before = &f.text[..f.caret.min(f.text.len())];
                    let cxp = fr[0] + 12.0 + p.measure(before, font::BODY, Weight::Regular);
                    p.rect(Layer::Overlay, [cxp.min(fr[0] + fr[2] - 10.0), fr[1] + 8.0, 2.0, 20.0], [1.0; 4], fade(style::with_alpha(pal.tint, ca)));
                }
                if let Some(e) = &f.error {
                    p.text(Layer::Overlay, label(e, fr[0] + 4.0, fr[1] + 40.0, font::FOOTNOTE, Weight::Regular, fade(pal.red), Align::Left));
                }
            }
            p.hit(Hit::SheetField, fr);
            y += 52.0;
        }
        // buttons: equal capsules across the bottom (more than three: a column of full-width capsules)
        let by = r[1] + sh - 22.0 - buttons_h;
        let n = buttons.len() as f32;
        let gap = 12.0;
        let bw = if column { sw - 48.0 } else { (sw - 48.0 - gap * (n - 1.0)) / n };
        for (i, (txt, c, primary)) in buttons.iter().enumerate() {
            let br = if column { [r[0] + 24.0, by + 52.0 * i as f32, bw, 44.0] } else { [r[0] + 24.0 + (bw + gap) * i as f32, by, bw, 44.0] };
            let hot = self.hover == Some(Hit::SheetButton(i as u8));
            let pressed = self.down == Some(Hit::SheetButton(i as u8)) && inside(br, self.pointer);
            let lift = if pressed {
                0.1
            } else if hot {
                0.06
            } else {
                0.0
            };
            let solid = *primary && *c == pal.tint;
            let fill = if solid {
                style::mix(*c, [1.0, 1.0, 1.0, 1.0], lift)
            } else if *primary {
                style::with_alpha(*c, 0.22 + lift)
            } else {
                [1.0, 1.0, 1.0, 0.1 + lift]
            };
            p.rect(Layer::Overlay, br, [22.0; 4], fade(fill));
            let tc = if solid { [1.0, 1.0, 1.0, 1.0] } else { *c };
            p.text(
                Layer::Overlay,
                label(txt, br[0] + bw * 0.5, br[1] + 13.0, font::BODY, if *primary { Weight::Semibold } else { Weight::Regular }, fade(tc), Align::Center),
            );
            if !closing {
                p.hit(Hit::SheetButton(i as u8), br);
            }
        }
        let _ = y;
    }

    // ---------------------------------------------------------------- 注意事項

    /// 注意事項 (TIPS_VERSION 1): icon, its tile, a title and what to do. `key` names the in-game menu key.
    fn tips(key: &str) -> Vec<(Icon, [f32; 4], &'static str, String)> {
        vec![
            (
                Icon::Key,
                TILE_BLUE,
                "用美式英文鍵盤玩",
                "中文輸入法會把按鍵當成打字（注音按 Shift 蹲下時還會切回中文）。到 Windows「設定 → 時間與語言 → 語言」加入「英文（美國）」，玩之前按 Win + 空白鍵切到 ENG。"
                    .into(),
            ),
            (
                Icon::Sparkles,
                TILE_ORANGE,
                "光影",
                format!(
                    "遊戲裡按{key} 打開 S1mp1e 選單，在「視覺」打開「寫實光影」（Vulkan、OpenGL 都能用）。想用別人做的光影包：在「模組」頁安裝 Iris，並把「設定 → 圖形 API」改成 OpenGL。"
                ),
            ),
            (
                Icon::Gear,
                TILE_GREEN,
                "啟動器的優化開關",
                "都在「設定 → 遊戲」：「效能套件」是 S1mp1e 量測過的優化模組和 Java 參數，建議開著；筆電請打開「高效能顯示卡」；「圖形 API」選 Vulkan 通常最順。".into(),
            ),
            (
                Icon::People,
                TILE_INDIGO,
                "和朋友連機",
                "在「連機」分頁把世界開放給朋友，把遊戲顯示的網址傳給他們；朋友在「連機」分頁貼上網址就能加入（只限正版帳號）。".into(),
            ),
        ]
    }

    /// The 注意事項 sheet, iOS "welcome" layout: a bold title, one row per tip (a tile, a semibold title, the text), a
    /// footnote saying where to find them again, one 知道了 capsule. Same spring and glass as the other sheets, plus a
    /// veil inside the card (dark mode black, light mode white) so four paragraphs stay readable over a bright
    /// background and cover the page's own top-layer text (the start page's play capsule), which the glass cannot.
    /// The card stays above the start page's play capsule and the tab bar (bottom 156 pt) when the window is tall enough.
    fn draw_tips(&mut self, p: &mut Painter, ps: f32, closing: bool) {
        // OnBoardingKit's welcome sheet (OBWelcomeController, read in rA1): title Emphasized Title 2 (19 pt bold,
        // labelColor) with its detail under it (Body 14, secondaryLabel), then the bulleted items — each a symbol in a
        // 40 × 37.67 box 4 pt in, its title (Emphasized Body 14 bold) and description (Body 14, secondaryLabel, 18 pt
        // lines) 58 pt in, the description 19.33 under the title, items one after another — and the bold tray button:
        // a 52 pt capsule (radius 26) across the column, its title 14 bold, white on the tint
        let pal = self.pal;
        let [w, h] = self.size;
        let key = crate::core::modules_cfg::label(self.snap.menu_key.unwrap_or(crate::core::modules_cfg::DEFAULT_KEY));
        let tips = Self::tips(&key);
        let sw = 560.0f32.min(w - 48.0);
        const PAD: f32 = 26.0;
        const TEXT_X: f32 = 58.0;
        const LINE: f32 = 18.0;
        const DESC_Y: f32 = 19.333;
        let col = sw - PAD * 2.0;
        let tw = col - TEXT_X;
        let detail = "之後可以在「設定 → 關於 → 注意事項」再看一次。";
        let detail_lines = (p.measure(detail, font::BODY, Weight::Regular) / col).ceil().max(1.0);
        // CJK wraps at any character: a line count from the measured width is close enough
        let rows: Vec<f32> = tips
            .iter()
            .map(|(_, _, _, b)| {
                let lines = (p.measure(b, font::BODY, Weight::Regular) * 1.03 / tw).ceil().max(1.0);
                DESC_Y + lines * LINE
            })
            .collect();
        let head = 23.0 + 23.0 * detail_lines;
        let tray = 24.0 + 52.0 + 38.0;
        let sh = (PAD + head + 24.0 + rows.iter().sum::<f32>() + tray).min(h - 40.0);
        // the start page's play capsule and the tab bar are drawn after the sheets: stay above them (bottom 156 pt),
        // centred when the window is tall enough, never above the window's top
        let rest_y = (h * 0.5).min(h - 156.0 - sh * 0.5).max(16.0 + sh * 0.5);
        let start_y = h + sh * 0.5 + 12.0;
        let (cx, cy) = (w * 0.5, start_y + (rest_y - start_y) * ps);
        let r = [cx - sw * 0.5, cy - sh * 0.5, sw, sh];
        // an iOS 26 sheet: opaque systemBackground, corners 38 (rK1 nav sheet, rS1)
        p.rect(Layer::Overlay, r, [38.0; 4], if pal.light { [1.0, 1.0, 1.0, 1.0] } else { [0.0, 0.0, 0.0, 1.0] });
        if !closing {
            p.hit(Hit::SheetCard, r);
        }
        let x0 = r[0] + PAD;
        let mut y = r[1] + PAD;
        let mut t = label("注意事項", x0, y, 19.0, Weight::Bold, pal.label, Align::Left);
        t.line_height = 23.0;
        p.text(Layer::Overlay, t);
        y += 23.0;
        let mut d = label(detail, x0, y, font::BODY, Weight::Regular, pal.secondary, Align::Left);
        d.line_height = 23.0;
        d.max_width = col;
        d.lines = 3;
        p.text(Layer::Overlay, d);
        y += 23.0 * detail_lines + 24.0;
        for ((icon, tile, title, body), rh) in tips.iter().zip(rows.iter()) {
            // the bullet's symbol in its colour, centred in its 40 × 37.67 box
            p.icon(Layer::Overlay, *icon, [x0 + 4.0 + 20.0, y + 1.333 + 37.667 * 0.5], 22.0, *tile);
            let mut tt = label(*title, x0 + TEXT_X, y, font::BODY, Weight::Bold, pal.label, Align::Left);
            tt.line_height = 17.0;
            p.text(Layer::Overlay, tt);
            let mut t = label(body, x0 + TEXT_X, y + DESC_Y, font::BODY, Weight::Regular, pal.secondary, Align::Left);
            t.max_width = tw;
            t.lines = 8;
            t.line_height = LINE;
            p.text(Layer::Overlay, t);
            y += rh;
        }
        // the bold tray button
        let br = [x0, r[1] + sh - 38.0 - 52.0, col, 52.0];
        let hot = self.hover == Some(Hit::SheetButton(0));
        let pressed = self.down == Some(Hit::SheetButton(0)) && inside(br, self.pointer);
        // its press light is not read yet: a little white over the tint
        let lift = if pressed {
            0.1
        } else if hot {
            0.06
        } else {
            0.0
        };
        p.rect(Layer::Overlay, br, [26.0; 4], style::mix(pal.tint, [1.0, 1.0, 1.0, 1.0], lift));
        let mut bt = label("知道了", br[0] + br[2] * 0.5, br[1] + (52.0 - 17.0) * 0.5, font::BODY, Weight::Bold, [1.0, 1.0, 1.0, 1.0], Align::Center);
        bt.line_height = 17.0;
        p.text(Layer::Overlay, bt);
        if !closing {
            p.hit(Hit::SheetButton(0), br);
        }
    }

    // ---------------------------------------------------------------- notices

    fn draw_notices(&mut self, p: &mut Painter) {
        let pal = self.pal;
        let [w, _] = self.size;
        let ids: Vec<(u16, Level, String, String, Option<String>, bool)> =
            self.notices.iter().map(|n| (n.id, n.level, n.title.clone(), n.detail.clone(), n.action.as_ref().map(|a| a.0.clone()), n.closing)).collect();
        let mut y = 84.0;
        for (id, level, title, detail, action, closing) in ids {
            let a =
                self.anim_from(Key::Notice(id), 0.0, if closing { 0.0 } else { 1.0 }, if closing { spring::BLUR_OUT } else { spring::BLUR_IN }).clamp(0.0, 1.0);
            let nw = 460.0f32.min(w - 48.0);
            let lines = (detail.chars().count() as f32 / 34.0).ceil().clamp(1.0, 3.0);
            let nh = 20.0 + 18.0 + 17.0 * lines + if action.is_some() { 40.0 } else { 0.0 } + 16.0;
            let r = [(w - nw) * 0.5, y - 12.0 * (1.0 - a), nw, nh];
            p.scene.glass.push(Material::EDIT_MENU.to_gpu(&Shape::new(nw, nh, 26.0), [(r[0] + nw * 0.5) * p.scale, (r[1] + nh * 0.5) * p.scale], a.max(0.02)));
            let (icon, ic) = match level {
                Level::Error => (Icon::Warning, pal.red),
                Level::Warning => (Icon::Warning, pal.warning),
                Level::Info => (Icon::Check, pal.switch_on),
            };
            let fade = |c: [f32; 4]| style::with_alpha(c, a);
            p.icon(Layer::Overlay, icon, [r[0] + 30.0, r[1] + 30.0], 22.0, fade(ic));
            p.text(Layer::Overlay, label(&title, r[0] + 52.0, r[1] + 19.0, font::BODY, Weight::Semibold, fade(pal.label), Align::Left));
            let mut d = label(&detail, r[0] + 52.0, r[1] + 39.0, font::FOOTNOTE, Weight::Regular, fade(pal.secondary), Align::Left);
            d.max_width = nw - 52.0 - 44.0;
            d.lines = 3;
            d.line_height = 17.0;
            p.text(Layer::Overlay, d);
            let close = [r[0] + nw - 44.0, r[1] + 10.0, 32.0, 32.0];
            if self.hover == Some(Hit::NoticeClose(id)) {
                p.rect(Layer::Overlay, close, [16.0; 4], fade([1.0, 1.0, 1.0, 0.1]));
            }
            p.icon(Layer::Overlay, Icon::Xmark, [close[0] + 16.0, close[1] + 16.0], 14.0, fade(pal.secondary));
            if !closing {
                p.hit(Hit::NoticeClose(id), close);
            }
            if let Some(act) = action {
                let br = [r[0] + 52.0, r[1] + nh - 16.0 - 32.0, p.measure(&act, font::BODY, Weight::Semibold) + 32.0, 32.0];
                p.rect(Layer::Overlay, br, [16.0; 4], fade(style::with_alpha(pal.tint, 0.22)));
                p.text(Layer::Overlay, label(&act, br[0] + br[2] * 0.5, br[1] + 7.5, font::BODY, Weight::Semibold, fade(pal.tint), Align::Center));
                if !closing {
                    p.hit(Hit::NoticeAction(id), br);
                }
            }
            y += nh + 10.0;
        }
    }

    // ---------------------------------------------------------------- clicks

    pub(super) fn click(&mut self, h: Hit) {
        let snap = self.snap.clone();
        match h {
            Hit::WinClose | Hit::WinMinimize | Hit::WinZoom => self.window_button(h),
            // 最近更新 is only dragged and wheeled
            // a widget stack with one entry takes no drag: a click opens it (a drag's tap opens it in pointer_up)
            Hit::NewsStack => self.open_news(),
            Hit::NewsClose => self.close_news(),
            Hit::NewsView => {}
            Hit::Play => {
                if snap.accounts.is_empty() {
                    self.select_page(2);
                    self.notice(Level::Warning, "先新增帳號".into(), "登入 Microsoft 或使用離線名稱後就能開始遊戲。".into(), None);
                } else {
                    self.send(Command::Play);
                }
            }
            Hit::Stop => {
                if matches!(snap.game, GameState::Running { .. }) {
                    self.send(Command::StopGame);
                } else {
                    self.send(Command::Cancel);
                }
            }
            // the account chip on 開始遊戲: the account that plays, opened
            Hit::AccountChip => {
                self.account_open = snap.accounts.iter().find(|a| a.active).map(|a| a.id.clone());
                self.select_page(2);
            }
            Hit::BackdropCapsule => {
                let anchor = self.anchor_of(Hit::BackdropCapsule);
                // the capsule's content as backdrop_capsule draws it (the version picker's layout)
                let pal = self.pal;
                let tc = TriggerContent {
                    text: self.backdrop.label(self.bg_hour()),
                    text_at: [16.0, (anchor[3] - font::BODY_LINE) * 0.5],
                    size: font::BODY,
                    weight: Weight::Semibold,
                    color: pal.label,
                    icon: Some((Icon::UpDown, [anchor[2] - 20.0, anchor[3] * 0.5], 15.0, pal.secondary)),
                };
                let items = self.backdrop_menu();
                self.open_menu(MenuKind::Backdrop, anchor, items, None, true, true, Some(tc), Some(Hit::BackdropCapsule));
            }
            Hit::VersionCapsule => {
                let items: Vec<String> = snap.versions.iter().map(|v| if v.installed { v.label() } else { format!("{}（未安裝）", v.label()) }).collect();
                let sel = snap.versions.iter().position(|v| v.id == snap.settings.version);
                let anchor = self.anchor_of(Hit::VersionCapsule);
                let label = snap.versions.iter().find(|v| v.id == snap.settings.version).map_or(String::new(), |v| v.label());
                // the picker's content as page_play draws it: label 16 pt in, centred; chevrons 20 pt from the end
                let pal = self.pal;
                let tc = TriggerContent {
                    text: label,
                    text_at: [16.0, (anchor[3] - font::BODY_LINE) * 0.5],
                    size: font::BODY,
                    weight: Weight::Semibold,
                    color: pal.label,
                    icon: Some((Icon::UpDown, [anchor[2] - 20.0, anchor[3] * 0.5], 15.0, pal.secondary)),
                };
                self.open_menu(MenuKind::Version, anchor, items, sel, true, true, Some(tc), Some(Hit::VersionCapsule));
            }
            Hit::GraphicsRow => {
                let sel = match snap.settings.graphics {
                    GraphicsApi::Default => 0,
                    GraphicsApi::OpenGl => 1,
                    GraphicsApi::Vulkan => 2,
                };
                let (a, tc) = self.trigger_of(h);
                self.open_menu(MenuKind::Graphics, a, vec!["由遊戲決定".into(), "OpenGL".into(), "Vulkan".into()], Some(sel), false, false, tc, Some(h));
            }
            Hit::AfterLaunchRow => {
                let sel = match snap.settings.after_launch {
                    AfterLaunch::Keep => 0,
                    AfterLaunch::Hide => 1,
                    AfterLaunch::Close => 2,
                };
                let (a, tc) = self.trigger_of(h);
                self.open_menu(MenuKind::AfterLaunch, a, vec!["保持開啟".into(), "縮到最小".into(), "關閉啟動器".into()], Some(sel), false, false, tc, Some(h));
            }
            Hit::AppearanceRow => {
                let sel = match snap.settings.appearance {
                    crate::core::Appearance::Auto => 0,
                    crate::core::Appearance::Light => 1,
                    crate::core::Appearance::Dark => 2,
                };
                let (a, tc) = self.trigger_of(h);
                self.open_menu(MenuKind::Appearance, a, vec!["自動".into(), "淺色".into(), "深色".into()], Some(sel), false, false, tc, Some(h));
            }
            Hit::PriorityRow => {
                let sel = match snap.settings.priority {
                    crate::core::Priority::Normal => 0,
                    crate::core::Priority::AboveNormal => 1,
                    crate::core::Priority::High => 2,
                };
                let (a, tc) = self.trigger_of(h);
                self.open_menu(MenuKind::Priority, a, vec!["一般".into(), "高於一般".into(), "高".into()], Some(sel), false, false, tc, Some(h));
            }
            Hit::ResolutionRow => {
                const SIZES: [Option<[u32; 2]>; 5] = [None, Some([1280, 720]), Some([1600, 900]), Some([1920, 1080]), Some([2560, 1440])];
                let sel = SIZES.iter().position(|s| *s == snap.settings.resolution);
                let items = SIZES.iter().map(|s| s.map_or("由遊戲決定".to_string(), |[w, h]| format!("{w} × {h}"))).collect();
                let (a, tc) = self.trigger_of(h);
                self.open_menu(MenuKind::Resolution, a, items, sel, false, false, tc, Some(h));
            }
            Hit::AccentRow => {
                use crate::core::Accent as A;
                const ALL: [A; 6] = [A::Blue, A::Purple, A::Pink, A::Orange, A::Green, A::Graphite];
                let sel = ALL.iter().position(|a| *a == snap.settings.accent);
                let (a, tc) = self.trigger_of(h);
                self.open_menu(MenuKind::Accent, a, ALL.iter().map(|x| accent_name(*x).to_string()).collect(), sel, false, false, tc, Some(h));
            }
            Hit::GlassSwitch | Hit::BetaSwitch | Hit::TranslateSwitch | Hit::DiscordSwitch | Hit::ReduceSwitch | Hit::FullscreenSwitch => {
                let mut s = snap.settings.clone();
                match h {
                    Hit::FullscreenSwitch => s.fullscreen_check = !s.fullscreen_check,
                    Hit::ReduceSwitch => s.reduce_transparency = !s.reduce_transparency,
                    Hit::GlassSwitch => s.glass = !s.glass,
                    Hit::DiscordSwitch => s.discord = !s.discord,
                    Hit::BetaSwitch => s.mod_betas = !s.mod_betas,
                    _ => s.translate = !s.translate,
                }
                self.snap.settings = s.clone();
                self.send(Command::SetSettings(s));
            }
            Hit::GpuSwitch => {
                let mut s = snap.settings.clone();
                s.gpu_high_performance = !s.gpu_high_performance;
                self.snap.settings.gpu_high_performance = s.gpu_high_performance;
                self.send(Command::SetSettings(s));
            }
            Hit::JavaRow => {
                let sel = if matches!(snap.settings.java, JavaChoice::Auto) { 0 } else { 1 };
                let (a, tc) = self.trigger_of(h);
                self.open_menu(MenuKind::Java, a, vec!["自動".into(), "自訂…".into()], Some(sel), false, false, tc, Some(h));
            }
            Hit::MenuItem(i) => self.menu_pick(i as usize),
            Hit::MenuScrim => self.close_menu(),
            Hit::PerfSwitch => {
                let mut s = snap.settings.clone();
                s.perf_pack = !s.perf_pack;
                self.snap.settings.perf_pack = s.perf_pack;
                self.send(Command::SetSettings(s));
            }
            Hit::ModSwitch(i) => {
                if let Some(m) = snap.mods.get(i as usize) {
                    if let Some(mm) = self.snap.mods.get_mut(i as usize) {
                        mm.enabled = !m.enabled;
                    }
                    self.send(Command::SetModEnabled { file: m.file.clone(), enabled: !m.enabled });
                }
            }
            Hit::OpenMods => self.send(Command::Open(Place::ModsDir)),
            Hit::ModTab(i) => {
                let t = if i == 0 { super::mods::Tab::Installed } else { super::mods::Tab::Explore };
                if self.mods.tab != t {
                    self.mods.tab = t;
                    self.mods.end_select();
                    self.field = None;
                    if t == super::mods::Tab::Explore && self.mods.hits.is_empty() && !self.mods.loading {
                        let c = self.mods.search();
                        self.send(c);
                    }
                }
            }
            Hit::ModSelect => {
                if self.mods.selecting {
                    self.mods.end_select();
                } else {
                    self.mods.selecting = true;
                    self.field = None;
                }
            }
            Hit::ModMore => self.open_mods_menu(),
            Hit::ModRow(i) => {
                if let Some(m) = snap.mods.get(i as usize) {
                    if self.mods.selecting {
                        self.mods.toggle_select(&m.file);
                    } else {
                        self.open_sheet(SheetKind::ModDetail(m.file.clone()));
                        if let Some(d) = m.description.clone() {
                            if snap.settings.translate && !self.mods.translated.contains_key(&d) {
                                self.mods.translated.insert(d.clone(), None);
                                self.send(Command::Translate(d));
                            }
                        }
                    }
                }
            }
            Hit::ModUpdateAll => self.send(Command::UpdateMods { files: Vec::new(), unlock: false }),
            Hit::ModProblemsRow => self.mods.filter = super::mods::Filter::Problems,
            Hit::ModShowAll => {
                self.mods.filter = super::mods::Filter::All;
                self.mods.installed_query.clear();
            }
            Hit::ModTool(k) => match k {
                0 => self.send(Command::DedupeMods),
                1 => self.send(Command::UndoMods),
                2 => {
                    let (a, tc) = self.trigger_of(h);
                    self.mods.menu = snap.copy_sources.iter().map(|(v, _)| super::mods::MenuAct::CopyFrom(v.clone())).collect();
                    let items = snap.copy_sources.iter().map(|(v, n)| format!("從 {v} 補齊（{n} 個）")).collect();
                    self.open_menu(MenuKind::ModCopyFrom, a, items, None, false, false, tc, Some(h));
                }
                3 => {
                    let files = crate::platform::pick_files("匯入模組或整合包", "模組、整合包、資源包、光影", "*.jar;*.mrpack;*.zip");
                    if !files.is_empty() {
                        self.send(Command::ImportFiles(files));
                    }
                }
                4 | 5 => {
                    if let Some(folder) = crate::platform::pick_folder("選擇匯出的位置") {
                        self.send(Command::ExportMods { full: k == 5, folder });
                    }
                }
                6 => self.send(Command::ShareCode),
                7 => match crate::platform::clipboard_text() {
                    Some(t) if t.contains("S1MP1E-") => self.send(Command::ApplyShareCode(t)),
                    _ => self.notice(Level::Info, "剪貼簿裡沒有分享碼".into(), "先複製朋友給你的 S1MP1E- 開頭的分享碼。".into(), None),
                },
                8 => self.send(Command::CheckModUpdates { force: true }),
                _ => {}
            },
            Hit::ModKindSeg(i) => {
                let k = [crate::core::ModKind::Mod, crate::core::ModKind::ResourcePack, crate::core::ModKind::Shader][(i as usize).min(2)];
                if k != self.mods.kind {
                    self.mods.kind = k;
                    self.mods.category = None;
                    let c = self.mods.search();
                    self.send(c);
                }
            }
            Hit::ModChip(i) => {
                // 0 = all, then the kind's categories in order (chips, tiles and icon buttons share the numbering)
                let cats = super::mods::categories(self.mods.kind);
                let pick = if i == 0 { None } else { cats.get(i as usize - 1).map(|(id, _)| id.to_string()) };
                if i == 0 || pick.is_some() {
                    self.mods.category = if self.mods.category == pick { None } else { pick };
                    let c = self.mods.search();
                    self.send(c);
                }
            }
            Hit::WorldTab(i) => self.world.tab = i,
            Hit::InstallOnly => self.send(Command::InstallVersion),
            Hit::MoveSettingsRow => {
                let items: Vec<String> = snap.versions.iter().filter(|v| v.installed && v.id != snap.settings.version).map(|v| v.label()).collect();
                if items.is_empty() {
                    self.notice(Level::Info, "沒有其他版本".into(), "先玩過其他版本，才有設定可以搬過來。".into(), None);
                } else {
                    let (a, tc) = self.trigger_of(h);
                    self.open_menu(MenuKind::MoveFrom, a, items, None, false, false, tc, Some(h));
                }
            }
            // the skin editor (ui/skin.rs)
            Hit::SkinView | Hit::SkinHome => self.skin.go_home(),
            Hit::SkinPart(i) => {
                self.skin.part = crate::core::skin_edit::Part::from_index(i as usize);
                self.skin_flash();
            }
            Hit::SkinPicture => {
                let pattern = crate::core::skin_edit::PICTURE_PATTERNS;
                if let Some(file) = crate::platform::pick_files("選擇要貼上的圖片", "圖片", pattern).into_iter().next() {
                    self.skin_apply_file(&file);
                }
            }
            Hit::SkinOuterSwitch => self.skin.outer = !self.skin.outer,
            Hit::SkinShowOuter => self.skin.show_outer = !self.skin.show_outer,
            Hit::SkinPasteRow => {
                use crate::core::skin_edit::Paste;
                let sel = Paste::ALL.iter().position(|x| *x == self.skin.paste);
                let (a, tc) = self.trigger_of(h);
                self.open_menu(MenuKind::SkinPaste, a, Paste::ALL.iter().map(|x| x.name().to_string()).collect(), sel, false, false, tc, Some(h));
            }
            Hit::SkinArmsRow => {
                let (a, tc) = self.trigger_of(h);
                let items = vec!["標準（4 像素寬）".to_string(), "纖細（3 像素寬）".to_string()];
                self.open_menu(MenuKind::SkinArms, a, items, Some(self.skin.slim() as usize), false, false, tc, Some(h));
            }
            Hit::SkinClearOuter => {
                if self.skin.clear_outer() {
                    self.skin_flash();
                }
            }
            Hit::SkinUndo => {
                if self.skin.undo() {
                    self.skin_flash();
                }
            }
            Hit::SkinReset => self.skin.reset(),
            Hit::SkinSave => {
                if let Some(png) = self.skin.png() {
                    let who = snap.accounts.iter().find(|a| a.active).map_or("skin".to_string(), |a| a.name.clone());
                    let name: String = who.chars().filter(|c| c.is_ascii_alphanumeric() || *c == '_').collect();
                    if let Some(path) = crate::platform::save_file("存成 PNG", "PNG 圖片", "*.png", &format!("{name}-skin.png"), "png") {
                        match std::fs::write(&path, &png) {
                            Ok(()) => self.notice(Level::Info, "外觀已存成 PNG".into(), path.display().to_string(), None),
                            Err(e) => self.notice(Level::Warning, "無法存檔".into(), e.to_string(), None),
                        }
                    }
                }
            }
            Hit::SkinPick => {
                if let Some(file) = crate::platform::pick_files("載入外觀檔", "外觀（64×64 PNG）", "*.png").into_iter().next() {
                    match crate::core::skin_edit::load_picture(&file) {
                        Ok(crate::core::skin_edit::Picture { skin: Some((skin, slim)), .. }) => {
                            self.skin.load_whole(skin, slim);
                            self.notice(Level::Info, "外觀".into(), "已載入這個外觀檔。還沒上傳：可以再改，或套用到帳號。".into(), None);
                        }
                        Ok(_) => self.notice(
                            Level::Info,
                            "這不是外觀檔".into(),
                            "外觀檔是 64×64 或 64×32 的 PNG。一般圖片請用「選擇圖片…」貼到部位上。".into(),
                            None,
                        ),
                        Err(e) => self.notice(Level::Warning, "無法讀取外觀檔".into(), format!("{e:#}"), None),
                    }
                }
            }
            Hit::SkinUpload => {
                let Some(a) = snap.accounts.iter().find(|a| a.active && a.kind == AccountKind::Microsoft && !a.needs_login) else { return };
                let Some(png) = self.skin.png() else { return };
                let slim = self.skin.slim();
                let arms = if slim { "纖細" } else { "標準" };
                // never without the player's yes: the account's skin is what everyone sees in game
                self.open_sheet(SheetKind::Ask(Box::new(crate::core::Ask {
                    title: "套用到帳號？".into(),
                    body: format!("{} 的外觀會換成這個並上傳到 Mojang，遊戲和伺服器大約一分鐘內會看到。手臂是{arms}款。", a.name),
                    ok: "套用".into(),
                    destructive: false,
                    then: Command::SetSkin { id: a.id.clone(), png, slim },
                    cancel: None,
                    alt: None,
                })));
            }
            Hit::CapeRow => {
                if let Some(a) = snap.accounts.iter().find(|a| a.active) {
                    let capes = self.looks.get(&a.id).map(|l| l.0.clone()).unwrap_or_default();
                    let mut items: Vec<String> = capes.iter().map(|c| c.alias.clone()).collect();
                    items.push("不顯示".into());
                    let sel = capes.iter().position(|c| c.active).or(Some(capes.len()));
                    let (an, tc) = self.trigger_of(h);
                    self.open_menu(MenuKind::Cape, an, items, sel, false, false, tc, Some(h));
                }
            }
            Hit::UpdateCheck => self.send(Command::CheckUpdate { manual: true }),
            Hit::UpdateGet => {
                if snap.update.as_ref().is_some_and(|u| u.2.is_none()) {
                    self.send(Command::InstallUpdate);
                }
            }
            Hit::KnivesGet => {
                if snap.knives.busy.is_none() {
                    self.snap.knives.busy = Some(0.0);
                    self.send(Command::KnivesInstall);
                }
            }
            Hit::KnivesSwitch => {
                self.snap.knives.enabled = !snap.knives.enabled;
                self.send(Command::KnivesEnable(!snap.knives.enabled));
            }
            Hit::MenuKeyRow => {
                use crate::core::modules_cfg::{DEFAULT_KEY, KEYS};
                let now = snap.menu_key.unwrap_or(DEFAULT_KEY);
                let sel = KEYS.iter().position(|(_, c)| *c == now);
                let items = KEYS.iter().map(|(l, _)| l.to_string()).collect();
                let (a, tc) = self.trigger_of(h);
                self.open_menu(MenuKind::MenuKey, a, items, sel, false, false, tc, Some(h));
            }
            Hit::WorldRefresh => {
                self.world.loaded = false;
                self.world.waiting = true;
                self.send(Command::GameContent);
            }
            Hit::WorldBackup(i) => {
                if let Some(wd) = self.world.worlds.get(i as usize).cloned() {
                    if wd.in_use {
                        self.notice(Level::Info, "世界正在使用".into(), format!("「{}」在遊戲裡開著。", wd.name), None);
                    } else if snap.accounts.is_empty() {
                        self.select_page(2);
                        self.notice(Level::Warning, "先新增帳號".into(), "登入 Microsoft 或使用離線名稱後就能開始遊戲。".into(), None);
                    } else {
                        self.play_world(&wd);
                    }
                }
            }
            Hit::WorldRow(i) => {
                if let Some(wd) = self.world.worlds.get(i as usize).cloned() {
                    self.open_sheet(SheetKind::WorldDetail(wd.folder.clone()));
                }
            }
            Hit::ServerJoin(i) => {
                if let Some((_, addr)) = self.world.servers.get(i as usize).cloned() {
                    if snap.accounts.is_empty() {
                        self.select_page(2);
                        self.notice(Level::Warning, "先新增帳號".into(), "登入 Microsoft 或使用離線名稱後就能加入伺服器。".into(), None);
                    } else {
                        self.send(Command::JoinServer(addr));
                        self.select_page(0);
                    }
                }
            }
            Hit::ShotOpen(i) => {
                if let Some((path, _)) = self.world.shots.get(i as usize).cloned() {
                    self.send(Command::Open(Place::Picture(path)));
                }
            }
            Hit::ModSortRow => {
                use crate::core::ModSort;
                let (a, tc) = self.trigger_of(h);
                let all = [ModSort::Relevance, ModSort::Downloads, ModSort::Newest, ModSort::Updated];
                self.mods.menu = all.iter().map(|s| super::mods::MenuAct::Sort(*s)).collect();
                let items = all.iter().map(|s| super::mods::sort_name(*s).to_string()).collect();
                let sel = all.iter().position(|s| *s == self.mods.sort);
                self.open_menu(MenuKind::ModSort, a, items, sel, false, false, tc, Some(h));
            }
            Hit::ModRetry => {
                let c = self.mods.search();
                self.send(c);
            }
            Hit::ModHitRow(i) => {
                if let Some(hit) = self.mods.hits.get(i as usize).cloned() {
                    self.mods.project = None;
                    self.mods.detail = Some(hit.project.clone());
                    self.send(Command::ProjectDetails(hit.project.clone()));
                    self.open_sheet(SheetKind::ProjectDetail(hit.project.clone()));
                    if snap.settings.translate && !self.mods.translated.contains_key(&hit.description) {
                        self.mods.translated.insert(hit.description.clone(), None);
                        self.send(Command::Translate(hit.description.clone()));
                    }
                }
            }
            Hit::ModGet(i) => {
                if let Some(hit) = self.mods.hits.get(i as usize).cloned() {
                    let busy = snap.mod_ops.iter().any(|o| o.key == hit.project);
                    if !busy && !snap.installed_projects.contains(&hit.project) {
                        self.send(Command::InstallProject { kind: self.mods.kind, project: hit.project, title: hit.title, version: None, unlock: false });
                    }
                }
            }
            Hit::ModBar(k) => {
                let files = self.mods.selection(&snap.mods);
                if files.is_empty() && k != 9 {
                    return;
                }
                match k {
                    0 | 1 => {
                        for f in &files {
                            if let Some(m) = snap.mods.iter().find(|m| &m.file == f) {
                                if m.enabled != (k == 0) && !(k == 1 && m.required) {
                                    self.send(Command::SetModEnabled { file: f.clone(), enabled: k == 0 });
                                }
                            }
                        }
                        self.mods.end_select();
                    }
                    2 => {
                        let ups: Vec<String> = files.iter().filter(|f| snap.mods.iter().any(|m| &m.file == *f && m.update.is_some())).cloned().collect();
                        if ups.is_empty() {
                            self.notice(Level::Info, "選取的模組沒有更新".into(), String::new(), None);
                        } else {
                            self.send(Command::UpdateMods { files: ups, unlock: false });
                            self.mods.end_select();
                        }
                    }
                    3 => {
                        let n = files.len();
                        let ask = crate::core::Ask {
                            title: format!("刪除 {n} 個模組？"),
                            body: "可以在「工具」裡按「復原上一個變更」改回來。".into(),
                            ok: "刪除".into(),
                            destructive: true,
                            then: Command::DeleteMods { files, force: false },
                            cancel: None,
                            alt: None,
                        };
                        self.open_sheet(SheetKind::Ask(Box::new(ask)));
                        self.mods.end_select();
                    }
                    _ => {}
                }
            }
            Hit::ModSearch => {
                // focus the field with the part's own text
                let text = if self.mods.tab == super::mods::Tab::Explore { self.mods.explore_query.clone() } else { self.mods.installed_query.clone() };
                let caret = text.len();
                self.field = Some(Field { hit: Hit::ModSearch, text, caret, error: None });
            }
            Hit::ModSearchClear => {
                if let Some(f) = &mut self.field {
                    f.text.clear();
                    f.caret = 0;
                }
                if self.mods.tab == super::mods::Tab::Explore {
                    self.mods.typed(String::new(), self.time);
                } else {
                    self.mods.installed_query.clear();
                }
            }
            Hit::OpenGameDir => self.send(Command::Open(Place::GameDir)),
            Hit::LogRow => self.send(Command::Open(Place::LatestLog)),
            Hit::NoticesRow => self.send(Command::Open(Place::Notices)),
            Hit::GameDirRow => {
                if matches!(snap.game, GameState::Preparing { .. } | GameState::Running { .. }) {
                    self.notice(Level::Info, "遊戲進行中".into(), "等遊戲結束後再更換遊戲資料夾。".into(), None);
                } else if let Some(dir) = crate::platform::pick_folder("選擇遊戲資料夾") {
                    // an empty folder, or one with a game in it; anything else is asked about first
                    let empty = std::fs::read_dir(&dir).map(|mut r| r.next().is_none()).unwrap_or(true);
                    let looks = ["versions", "saves", "options.txt", "launcher_profiles.json"].iter().any(|n| dir.join(n).exists());
                    let mut s = snap.settings.clone();
                    s.game_dir = Some(dir.clone());
                    if empty || looks {
                        self.send(Command::SetSettings(s));
                    } else {
                        let ask = crate::core::Ask {
                            title: "這不像遊戲資料夾".into(),
                            body: format!("{} 裡沒有 versions、saves 或 options.txt。遊戲的檔案會放進這個資料夾，仍要使用嗎？", dir.display()),
                            ok: "仍要使用".into(),
                            destructive: false,
                            then: Command::SetSettings(s),
                            cancel: None,
                            alt: None,
                        };
                        self.open_sheet(SheetKind::Ask(Box::new(ask)));
                    }
                }
            }
            Hit::JvmField => self.open_sheet(SheetKind::JvmArgs),
            // the account bar (keyboard, scripts): open the account; the selection glides there without a lift, as a tab
            // chosen by a link does
            Hit::AccountRow(i) => {
                self.account_bar.select(i as usize);
                self.open_account(i as usize);
            }
            Hit::AccountAdd => {
                let a = self.anchor_of(h);
                self.open_menu(MenuKind::AddAccount, a, vec!["新增 Microsoft 帳號".into(), "使用離線名稱".into()], None, false, false, None, Some(h));
            }
            Hit::AccountBar => {}
            Hit::AccountRemove(i) => {
                if let Some(a) = snap.accounts.get(i as usize) {
                    self.open_sheet(SheetKind::Remove { index: i as usize, name: a.name.clone() });
                }
            }
            Hit::AddMicrosoft => {
                self.open_sheet(SheetKind::Login { code: None, error: None });
                self.send(Command::LoginMicrosoft);
            }
            Hit::AddOffline => self.open_sheet(SheetKind::Offline),
            Hit::ConnectClip => {
                let a = self.connect.clip.clone();
                if !a.is_empty() {
                    self.join_friend(a);
                }
            }
            Hit::ConnectType => self.open_sheet(SheetKind::JoinAddress),
            Hit::ConnectHost(i) => {
                if let Some(wd) = self.world.worlds.get(i as usize).cloned() {
                    self.host_world(&wd);
                }
            }
            Hit::ConnectAllWorlds => self.select_page(4),
            Hit::TipsRow => self.open_sheet(SheetKind::Tips),
            Hit::PromoCard => self.use_version(PROMO_VERSION),
            Hit::PromoClose => {
                let mut s = self.snap.settings.clone();
                s.promo_closed = PROMO_VERSION.to_owned();
                self.snap.settings.promo_closed = s.promo_closed.clone();
                self.send(Command::SetSettings(s));
            }
            Hit::ConnectLan(i) => {
                if let Some((_, a)) = self.connect.lan.get(i as usize).cloned() {
                    self.join_friend(a);
                }
            }
            Hit::SheetScrim => {
                // tapping outside a sheet does nothing on a confirmation; it cancels the others
                if !matches!(self.sheet.as_ref().map(|s| &s.kind), Some(SheetKind::Remove { .. }) | Some(SheetKind::Ask(_))) {
                    self.close_sheet();
                }
            }
            Hit::SheetField => {
                if let Some(f) = &mut self.field {
                    f.caret = f.text.len();
                }
            }
            Hit::SheetButton(i) => {
                let primary = i > 0 || matches!(self.sheet.as_ref().map(|s| &s.kind), Some(SheetKind::Login { code: None, error: None }));
                if i == 0 && !matches!(self.sheet.as_ref().map(|s| &s.kind), Some(SheetKind::Login { code: None, error: None })) {
                    if let Some(Sheet { kind: SheetKind::Ask(a), .. }) = &self.sheet {
                        if let Some(c) = a.cancel.clone() {
                            self.send(c);
                        }
                    }
                    self.close_sheet();
                } else if matches!(
                    self.sheet.as_ref().map(|s| &s.kind),
                    Some(SheetKind::ModDetail(_)) | Some(SheetKind::ProjectDetail(_)) | Some(SheetKind::WorldDetail(_))
                ) {
                    match self.mods.sheet_acts.get(i as usize).cloned() {
                        Some(super::mods::SheetAct::Cmd(c)) => self.send(c),
                        Some(super::mods::SheetAct::Url(u)) => crate::platform::open_url(&u),
                        _ => {}
                    }
                    self.close_sheet();
                } else if let Some(alt) =
                    self.sheet.as_ref().and_then(|s| if let SheetKind::Ask(a) = &s.kind { a.alt.clone() } else { None }).filter(|_| i == 1)
                {
                    // a question's second answer ("仍要啟動")
                    self.send(alt.1);
                    self.close_sheet();
                } else if primary {
                    self.submit_sheet();
                }
            }
            Hit::NoticeClose(id) => {
                if let Some(n) = self.notices.iter_mut().find(|n| n.id == id) {
                    n.closing = true;
                }
            }
            Hit::NoticeAction(id) => {
                if let Some(n) = self.notices.iter_mut().find(|n| n.id == id) {
                    n.closing = true;
                    if let Some((_, c)) = n.action.clone() {
                        self.send(c);
                    }
                }
            }
            Hit::MemorySlider | Hit::MenuCard | Hit::SheetCard => {}
        }
    }

    /// Test only: where a scripted pointer event lands (pt): "perf" the performance-pack switch, "slider" the memory
    /// slider's knob, "graphics" the graphics row's trailing value.
    pub fn debug_point(&self, what: &str) -> Option<[f32; 2]> {
        let centre = |r: [f32; 4]| [r[0] + r[2] * 0.5, r[1] + r[3] * 0.5];
        match what {
            "perf" => self.hits.iter().find(|(h, _)| *h == Hit::PerfSwitch).map(|(_, r)| centre(*r)),
            "slider" => Some(self.slider_knob_pt),
            // a point on the slider's track 80 pt from its knob (towards the track's middle): a press there does nothing
            "slider-off" => self.hits.iter().find(|(h, _)| *h == Hit::MemorySlider).map(|(_, r)| {
                let k = self.slider_knob_pt;
                [if k[0] < r[0] + r[2] * 0.5 { k[0] + 80.0 } else { k[0] - 80.0 }, k[1]]
            }),
            "graphics" => self.triggers.iter().find(|(h, _, _)| *h == Hit::GraphicsRow).map(|(_, r, _)| centre(*r)),
            // the title bar's zoom (green) button
            "zoom" => self.hits.iter().find(|(h, _)| *h == Hit::WinZoom).map(|(_, r)| centre(*r)),
            // glass capsules (UIFlexInteraction presses)
            "play" | "account" | "version" | "backdrop" | "stop" | "more" | "select" | "refresh" | "sort" => {
                let h = match what {
                    "play" => Hit::Play,
                    "account" => Hit::AccountChip,
                    "version" => Hit::VersionCapsule,
                    "backdrop" => Hit::BackdropCapsule,
                    "stop" => Hit::Stop,
                    "more" => Hit::ModMore,
                    "select" => Hit::ModSelect,
                    "refresh" => Hit::WorldRefresh,
                    _ => Hit::ModSortRow,
                };
                self.hits.iter().rev().find(|(x, _)| *x == h).map(|(_, r)| centre(*r))
            }
            // the tab bar's middle (its platter's flex: press, drag, merge with the accessory)
            "tabbar" => {
                let o = super::bar::origin(self.size[0], self.size[1]);
                Some([o[0] + crate::tabbar::SIZE[0] * 0.5, o[1] + crate::tabbar::SIZE[1] * 0.5])
            }
            // an open alert ("alertcard": its middle; "alertbtn0", …: an action)
            "alertcard" => self.hits.iter().rev().find(|(x, _)| *x == Hit::SheetCard).map(|(_, r)| centre(*r)),
            s if s.starts_with("alertbtn") => {
                let i: u8 = s["alertbtn".len()..].parse().ok()?;
                self.hits.iter().rev().find(|(x, _)| *x == Hit::SheetButton(i)).map(|(_, r)| centre(*r))
            }
            // a select-mode toolbar item ("modbar0" … "modbar3")
            s if s.starts_with("modbar") => {
                let i: u8 = s["modbar".len()..].parse().ok()?;
                self.hits.iter().rev().find(|(x, _)| *x == Hit::ModBar(i)).map(|(_, r)| centre(*r))
            }
            // the Mods page's status cards: "modcard0" the problems card, "modcard1" the updates card
            "modcard0" => self.hits.iter().rev().find(|(x, _)| *x == Hit::ModProblemsRow).map(|(_, r)| centre(*r)),
            "modcard1" => self.hits.iter().rev().find(|(x, _)| *x == Hit::ModUpdateAll).map(|(_, r)| centre(*r)),
            // 最近更新: the widget stack's middle
            "news" => self.hits.iter().rev().find(|(x, _)| *x == Hit::NewsStack).map(|(_, r)| centre(*r)),
            // the Mods page's 已安裝 / 探索 segments
            "modtab0" => self.hits.iter().rev().find(|(x, _)| *x == Hit::ModTab(0)).map(|(_, r)| centre(*r)),
            "modtab1" => self.hits.iter().rev().find(|(x, _)| *x == Hit::ModTab(1)).map(|(_, r)| centre(*r)),
            // the 3D skin: its middle, a point on the card beside the model, a part on the model ("skinat0" … "skinat5"),
            // the editor's part segments ("skinpart0" … "skinpart5")
            "skin" => Some(centre(self.skin.rect)),
            // the account bar: its middle at rest, an account's face ("account0", …), 新增帳號
            "accountbar" => Some([ACCOUNT_BAR_X + ACCOUNT_BAR_W * 0.5, ACCOUNT_BAR_Y + 30.0]),
            "accountadd" => self.hits.iter().rev().find(|(x, _)| *x == Hit::AccountAdd).map(|(_, r)| centre(*r)),
            s if s.starts_with("account") && s["account".len()..].parse::<u16>().is_ok() => {
                let i: u16 = s["account".len()..].parse().ok()?;
                self.hits.iter().rev().find(|(x, _)| *x == Hit::AccountRow(i)).map(|(_, r)| centre(*r))
            }
            "skinhome" => self.hits.iter().rev().find(|(x, _)| *x == Hit::SkinHome).map(|(_, r)| centre(*r)),
            "skinbg" => Some([self.skin.rect[0] + 40.0, self.skin.rect[1] + self.skin.rect[3] * 0.5]),
            s if s.starts_with("skinat") => {
                let i: usize = s["skinat".len()..].parse().ok()?;
                let r = self.skin.rect;
                let at = crate::skin3d::locate(&self.skin.pose(None), [r[2], r[3]], crate::core::skin_edit::Part::from_index(i));
                Some([r[0] + at[0], r[1] + at[1]])
            }
            s if s.starts_with("skinpart") => {
                let i: u8 = s["skinpart".len()..].parse().ok()?;
                self.hits.iter().rev().find(|(x, _)| *x == Hit::SkinPart(i)).map(|(_, r)| centre(*r))
            }
            // a row of the open menu ("menurow1"), for presses inside the menu
            s if s.starts_with("menurow") => {
                let i: u16 = s["menurow".len()..].parse().ok()?;
                self.hits.iter().rev().find(|(x, _)| *x == Hit::MenuItem(i)).map(|(_, r)| centre(*r))
            }
            _ => None,
        }
    }

    /// A row's pop-up trigger as drawn this frame (its value + chevrons), or its trailing 140 pt when it is not one.
    fn trigger_of(&self, h: Hit) -> ([f32; 4], Option<TriggerContent>) {
        match self.triggers.iter().find(|(x, _, _)| *x == h) {
            Some((_, r, tc)) => (*r, Some(tc.clone())),
            None => (Self::row_trigger(self.anchor_of(h)), None),
        }
    }

    /// The pull-down trigger inside a list row: its trailing value, 28 pt tall.
    fn row_trigger(a: [f32; 4]) -> [f32; 4] {
        [a[0] + a[2] - list::TRAIL - 140.0, a[1] + (a[3] - 28.0) * 0.5, 140.0, 28.0]
    }

    /// Test hook (S1MP1E_OPEN): open a menu or sheet as if clicked.
    pub fn debug_open(&mut self, what: &str) {
        match what {
            "version" => self.click(Hit::VersionCapsule),
            "tips" => self.open_sheet(SheetKind::Tips),
            "backdrop" => self.click(Hit::BackdropCapsule),
            // pick a background by its row in the picker's menu (S1MP1E_OPEN=backdrop-pick:<row>, rows as backdrop_menu)
            s if s.starts_with("backdrop-pick:") => {
                if let Ok(i) = s["backdrop-pick:".len()..].parse::<usize>() {
                    let items = self.backdrop_menu();
                    self.open_menu(MenuKind::Backdrop, self.anchor_of(Hit::BackdropCapsule), items, None, true, true, None, Some(Hit::BackdropCapsule));
                    self.menu_pick(i);
                }
            }
            // press and hold the version capsule (UIFlexInteraction), let go later with "release-version"
            "press-version" => {
                let a = self.anchor_of(Hit::VersionCapsule);
                self.pointer_down([a[0] + a[2] * 0.5, a[1] + a[3] * 0.5]);
            }
            "release-version" => {
                let a = self.anchor_of(Hit::VersionCapsule);
                self.pointer_up([a[0] + a[2] * 0.5, a[1] + a[3] * 0.5]);
            }
            // the pointer resting over something (no press): "hover:<what>[:<dx>[:<dy>]]"; "hover-away" leaves the window
            s if s.starts_with("hover:") => {
                let mut parts = s["hover:".len()..].split(':');
                let target = parts.next().unwrap_or("");
                let dx: f32 = parts.next().and_then(|v| v.parse().ok()).unwrap_or(0.0);
                let dy: f32 = parts.next().and_then(|v| v.parse().ok()).unwrap_or(0.0);
                if let Some(pt) = self.debug_point(target) {
                    self.pointer_move([pt[0] + dx, pt[1] + dy]);
                }
            }
            "hover-away" => self.pointer_move([-100.0, -100.0]),
            // open an account from the bar ("account-open:1"), as a click on it
            s if s.starts_with("account-open:") => {
                if let Ok(i) = s["account-open:".len()..].parse::<u16>() {
                    self.click(Hit::AccountRow(i));
                }
            }
            // scripted pointer events on settings controls: "down:<what>", "up:<what>", "move:<what>:<dx>[:<dy>]"
            s if s.starts_with("down:") || s.starts_with("up:") || s.starts_with("move:") => {
                let mut parts = s.split(':');
                let verb = parts.next().unwrap_or("");
                let target = parts.next().unwrap_or("");
                let dx: f32 = parts.next().and_then(|v| v.parse().ok()).unwrap_or(0.0);
                let dy: f32 = parts.next().and_then(|v| v.parse().ok()).unwrap_or(0.0);
                let from = if verb == "down" { None } else { self.debug_from };
                if let Some(pt) = from.or_else(|| self.debug_point(target)) {
                    if verb == "down" {
                        self.debug_from = Some(pt);
                    }
                    let pt = [pt[0] + dx, pt[1] + dy];
                    match verb {
                        "down" => self.pointer_down(pt),
                        "up" => self.pointer_up(pt),
                        _ => self.pointer_move(pt),
                    }
                }
            }
            // iOS's home-screen Edit menu: a 66 × 28 capsule and a 250 pt menu of four rows (test geometry)
            "editmenu" => {
                let items = vec!["編輯主畫面".to_string(), "編輯頁面".into(), "自訂".into(), "加入小工具".into()];
                let tc =
                    TriggerContent {
                        text: "編輯".into(), text_at: [19.0, 5.5], size: font::BODY, weight: Weight::Semibold, color: self.pal.label, icon: None
                    };
                self.open_menu(MenuKind::Version, [137.0, 116.0, 66.0, 28.0], items, None, false, true, Some(tc), Some(Hit::VersionCapsule));
                if let Some(m) = &mut self.menu {
                    m.force_w = Some(250.0);
                }
            }
            // 最近更新 opened: close it as Esc does
            "news-close" => self.close_news(),
            // the skin editor (S1MP1E_FAKE has no core: nothing is uploaded): paste a picture file, pick a part, paste onto
            // the outer layer, how to paste, arms, undo, reset, hide the outer layer, load a whole skin, the upload question
            s if s.starts_with("skin-apply:") => self.skin_apply_file(std::path::Path::new(&s["skin-apply:".len()..])),
            s if s.starts_with("skin-load:") => {
                if let Ok(crate::core::skin_edit::Picture { skin: Some((skin, slim)), .. }) =
                    crate::core::skin_edit::load_picture(std::path::Path::new(&s["skin-load:".len()..]))
                {
                    self.skin.load_whole(skin, slim);
                }
            }
            s if s.starts_with("skin-part:") => {
                if let Ok(i) = s["skin-part:".len()..].parse::<u8>() {
                    self.click(Hit::SkinPart(i));
                }
            }
            s if s.starts_with("skin-paste:") => {
                if let Ok(i) = s["skin-paste:".len()..].parse::<usize>() {
                    self.skin.paste = crate::core::skin_edit::Paste::ALL[i.min(2)];
                }
            }
            s if s.starts_with("skin-slim:") => self.skin.set_slim(&s["skin-slim:".len()..] == "1"),
            "skin-outer" => self.skin.outer = !self.skin.outer,
            "skin-hideouter" => self.skin.show_outer = false,
            "skin-undo" => self.click(Hit::SkinUndo),
            "skin-reset" => self.click(Hit::SkinReset),
            "skin-clear" => self.click(Hit::SkinClearOuter),
            "skin-upload" => self.click(Hit::SkinUpload),
            "skin-home" => self.skin.go_home(),
            // the model turned / tilted to an angle (degrees), at rest
            s if s.starts_with("skin-yaw:") => self.skin.yaw = s["skin-yaw:".len()..].parse::<f32>().unwrap_or(0.0).to_radians(),
            s if s.starts_with("skin-pitch:") => self.skin.pitch = s["skin-pitch:".len()..].parse::<f32>().unwrap_or(0.0).to_radians(),
            // files held over the window on the page shown (the account page: pictures go onto the skin)
            "drop-here" => self.drop_hover = true,
            "graphics" => self.click(Hit::GraphicsRow),
            "priority" => self.click(Hit::PriorityRow),
            // the window as if another one were active: the title bar's controls go quiet
            "inactive" => self.window_active = false,
            // a mouse wheel turned by n notches ("wheel:-3" = three towards the user), or a touchpad's n pt ("pixels:-40")
            s if s.starts_with("wheel:") || s.starts_with("pixels:") => {
                let (kind, n) = s.split_once(':').unwrap_or(("", ""));
                let n: f32 = n.parse().unwrap_or(0.0);
                if kind == "wheel" {
                    self.wheel_lines(n);
                } else {
                    self.wheel(n);
                }
            }
            "login" => self.open_sheet(SheetKind::Login { code: Some(("ABCD-EFGH".into(), "https://www.microsoft.com/link".into())), error: None }),
            "offline" => self.open_sheet(SheetKind::Offline),
            // the Mods page's states (S1MP1E_FAKE): explore results, select mode, a detail sheet, the search field
            "explore" | "project" | "explore-down" | "explore-up" | "explore-nudge" => {
                use crate::core::SearchHit;
                self.select_page(1);
                self.mods.tab = super::mods::Tab::Explore;
                let mk = |p: &str, t: &str, a: &str, d: &str, n: u64| SearchHit {
                    project: p.into(),
                    slug: t.to_lowercase(),
                    title: t.into(),
                    author: a.into(),
                    description: d.into(),
                    downloads: n,
                    ..Default::default()
                };
                self.mods.hits = vec![
                    mk("AANobbMI", "Sodium", "jellysquid3", "The fastest and most compatible rendering optimization mod for Minecraft.", 98_000_000),
                    mk(
                        "YL57xq9U",
                        "Iris Shaders",
                        "coderbot",
                        "A modern shader pack loader for Minecraft intended to be compatible with existing OptiFine shader packs",
                        61_000_000,
                    ),
                    mk("gvQqBUqZ", "Lithium", "jellysquid3", "No-compromises game logic optimization mod", 52_000_000),
                    mk("1bokaNcj", "Xaero's Minimap", "thexaero", "Displays the world map around you on the screen.", 30_500_000),
                    mk("mOgUt4GM", "Mod Menu", "Prospector", "Adds a mod menu to view the list of mods you have installed.", 75_000_000),
                ];
                self.mods.total = 1234;
                self.snap.installed_projects = vec!["AANobbMI".into(), "gvQqBUqZ".into()];
                if let Some(c) = crate::dev::var("S1MP1E_EXPLORE_CAT") {
                    self.mods.category = Some(c);
                }
                // S1MP1E_EXPLORE_KIND=pack|shader: the resource-pack / shader categories
                match crate::dev::var("S1MP1E_EXPLORE_KIND").as_deref() {
                    Some("pack") => self.mods.kind = crate::core::ModKind::ResourcePack,
                    Some("shader") => self.mods.kind = crate::core::ModKind::Shader,
                    _ => {}
                }
                if what.starts_with("explore-") {
                    let base = self.mods.hits.clone();
                    for k in 0..3 {
                        for h in &base {
                            let mut h = h.clone();
                            h.project = format!("{}{k}", h.project);
                            self.mods.hits.push(h);
                        }
                    }
                    let at = if what == "explore-nudge" { 40.0 } else { 360.0 };
                    self.scroll[1].max = 5000.0;
                    self.scroll[1].target = at;
                    self.scroll[1].value = at;
                    self.bar_min = what != "explore-up";
                    self.cats_min = self.bar_min;
                }
                if what == "project" {
                    self.mods.project = Some(crate::core::ProjectView {
                        project: "YL57xq9U".into(),
                        slug: "iris".into(),
                        title: "Iris Shaders".into(),
                        description: "A modern shader pack loader for Minecraft intended to be compatible with existing OptiFine shader packs".into(),
                        downloads: 61_000_000,
                        followers: 21_000,
                        versions: vec![crate::core::VersionLite {
                            id: "v1".into(),
                            number: "1.9.6+mc26.3".into(),
                            kind: "release".into(),
                            ..Default::default()
                        }],
                        dependencies: vec![("Sodium".into(), "required".into())],
                        ..Default::default()
                    });
                    self.open_sheet(SheetKind::ProjectDetail("YL57xq9U".into()));
                }
            }
            // the 世界 tab with sample content (S1MP1E_FAKE has no core to list the real ones): world-0|1|2 = segment
            w if w.starts_with("world") => {
                use crate::core::servers::Status;
                use crate::core::worlds::World;
                self.select_page(4);
                let now = crate::core::util::now_secs();
                let mk = |folder: &str, name: &str, mode: u8, ver: &str, ago: u64, gb: f64, backups: usize| World {
                    folder: folder.into(),
                    name: name.into(),
                    mode,
                    version: ver.into(),
                    last_played: now - ago,
                    size: (gb * 1073741824.0) as u64,
                    backups: (0..backups).map(|k| (std::path::PathBuf::from(format!("b{k}.zip")), now - 86400 * (k as u64 + 1), 1)).collect(),
                    ..Default::default()
                };
                self.world.worlds = vec![
                    mk("New World", "生存島", 0, "26.3", 3600, 1.4, 2),
                    mk("Creative", "建築練習", 1, "1.21.1", 86400 * 3, 0.35, 0),
                    mk("Skyblock", "空島", 0, "1.8.9", 86400 * 40, 0.08, 1),
                ];
                self.world.servers = vec![
                    ("Hypixel".into(), "mc.hypixel.net".into()),
                    ("朋友的伺服器".into(), "play.example.net:25570".into()),
                    ("本機測試".into(), "localhost".into()),
                ];
                self.world.status.insert(
                    "mc.hypixel.net".into(),
                    Ok(Status {
                        online: 31245,
                        max: 200000,
                        motd: "Hypixel Network [1.8-1.21] SKYBLOCK 0.21".into(),
                        version: "Requires MC 1.8 / 1.21".into(),
                        latency_ms: 182,
                        favicon: None,
                    }),
                );
                self.world.status.insert("localhost".into(), Err("連不上伺服器".into()));
                self.world.shots = (0..14).map(|k| (std::path::PathBuf::from(format!("C:/shots/{k}.png")), now - k * 3600)).collect();
                self.world.loaded = true;
                self.world.tab = w.strip_prefix("world-").and_then(|t| t.parse().ok()).unwrap_or(0);
                if w == "world-sheet" {
                    self.open_sheet(SheetKind::WorldDetail("New World".into()));
                }
            }
            // appearance checks: an accent (index), Reduce Transparency
            w if w.starts_with("accent:") => {
                use crate::core::Accent as A;
                let i: usize = w[7..].parse().unwrap_or(0);
                self.snap.settings.accent = [A::Blue, A::Purple, A::Pink, A::Orange, A::Green, A::Graphite][i.min(5)];
            }
            "reduce" => self.snap.settings.reduce_transparency = true,
            "select" => {
                self.select_page(1);
                self.mods.selecting = true;
                for f in ["sodium-0.9.3.jar", "xaeros-minimap.jar"] {
                    self.mods.selected.insert(f.into());
                }
            }
            "moddetail" => {
                self.select_page(1);
                self.open_sheet(SheetKind::ModDetail("sodium-0.9.3.jar".into()));
            }
            "drop" => {
                self.select_page(1);
                self.drop_hover = true;
            }
            "search" => {
                self.select_page(1);
                self.field = Some(Field { hit: Hit::ModSearch, text: "sod".into(), caret: 3, error: None });
                self.preedit = "ㄧㄡˊ".into();
            }
            "remove" => self.open_sheet(SheetKind::Remove { index: 1, name: "Alex".into() }),
            "notice" => self.notice(
                Level::Error,
                "遊戲當掉了".into(),
                "Sodium 0.9.3 與目前的玻璃模組不相容。已幫你停用這個模組，可以再試一次。".into(),
                Some(("查看報告".into(), Command::Refresh)),
            ),
            _ => {}
        }
    }

    fn menu_pick(&mut self, i: usize) {
        let Some(m) = &self.menu else { return };
        let kind = m.kind;
        if kind == MenuKind::Backdrop {
            use super::backdrop::{Scene, TIMES};
            let mut sel = self.backdrop;
            match i {
                0 => sel.scene = Scene::Lake,
                1 => sel.scene = Scene::Vanilla,
                3..=7 => sel.time = TIMES[i - 3],
                _ => return,
            }
            self.close_menu();
            if sel != self.backdrop {
                self.set_backdrop(sel, true);
            }
            // the capsule's new label goes back into it with the morph
            let text = self.backdrop.label(self.bg_hour());
            if let Some(tc) = self.menu.as_mut().and_then(|m| m.trigger.as_mut()) {
                tc.text = text;
            }
            return;
        }
        let snap = self.snap.clone();
        let mut s = snap.settings.clone();
        match kind {
            // handled above
            MenuKind::Backdrop => return,
            MenuKind::Version => {
                if let Some(v) = snap.versions.get(i) {
                    s.version = v.id.clone();
                    self.snap.settings.version = v.id.clone();
                    // the capsule's new label goes back into it with the morph (iOS: the title changes on the pick)
                    if let Some(tc) = self.menu.as_mut().and_then(|m| m.trigger.as_mut()) {
                        tc.text = v.label();
                    }
                }
            }
            MenuKind::Graphics => s.graphics = [GraphicsApi::Default, GraphicsApi::OpenGl, GraphicsApi::Vulkan][i.min(2)],
            MenuKind::AfterLaunch => s.after_launch = [AfterLaunch::Keep, AfterLaunch::Hide, AfterLaunch::Close][i.min(2)],
            MenuKind::MoveFrom => {
                let others: Vec<String> = snap.versions.iter().filter(|v| v.installed && v.id != snap.settings.version).map(|v| v.id.clone()).collect();
                if let Some(from) = others.get(i).cloned() {
                    let cur = snap.settings.version.clone();
                    let all: Vec<String> = snap.versions.iter().filter(|v| v.installed && v.id != from).map(|v| v.id.clone()).collect();
                    let ask = crate::core::Ask {
                        title: format!("搬移 {from} 的遊戲設定？"),
                        body: "按鍵、畫面、聲音等設定會套用過去；1.12.2 以前和 1.13 以後的按鍵寫法不同，會自動轉換。原本的設定留在 options.txt.bak。".into(),
                        ok: format!("套用到 {cur}"),
                        destructive: false,
                        then: Command::MoveSettings { from: from.clone(), to: vec![cur] },
                        cancel: None,
                        alt: Some(("套用到所有版本".into(), Command::MoveSettings { from, to: all })),
                    };
                    self.close_menu();
                    self.open_sheet(SheetKind::Ask(Box::new(ask)));
                    return;
                }
                self.close_menu();
                return;
            }
            MenuKind::Cape => {
                if let Some(a) = snap.accounts.iter().find(|a| a.active) {
                    let capes = self.looks.get(&a.id).map(|l| l.0.clone()).unwrap_or_default();
                    let cape = capes.get(i).map(|c| c.id.clone());
                    if let Some(l) = self.looks.get_mut(&a.id) {
                        for (k, c) in l.0.iter_mut().enumerate() {
                            c.active = Some(k) == (i < capes.len()).then_some(i);
                        }
                    }
                    self.send(Command::SetCape { id: a.id.clone(), cape });
                }
                self.close_menu();
                return;
            }
            MenuKind::SkinPaste => {
                self.skin.paste = crate::core::skin_edit::Paste::ALL[i.min(2)];
                self.close_menu();
                return;
            }
            MenuKind::SkinArms => {
                self.skin.set_slim(i == 1);
                self.close_menu();
                return;
            }
            MenuKind::AddAccount => {
                self.close_menu();
                self.click(if i == 0 { Hit::AddMicrosoft } else { Hit::AddOffline });
                return;
            }
            MenuKind::MenuKey => {
                if let Some((_, code)) = crate::core::modules_cfg::KEYS.get(i) {
                    self.snap.menu_key = Some(*code);
                    self.send(Command::SetMenuKey(*code));
                }
                self.close_menu();
                return;
            }
            MenuKind::Accent => {
                use crate::core::Accent as A;
                s.accent = [A::Blue, A::Purple, A::Pink, A::Orange, A::Green, A::Graphite][i.min(5)];
            }
            MenuKind::Resolution => {
                s.resolution = [None, Some([1280, 720]), Some([1600, 900]), Some([1920, 1080]), Some([2560, 1440])][i.min(4)];
            }
            MenuKind::Priority => s.priority = [crate::core::Priority::Normal, crate::core::Priority::AboveNormal, crate::core::Priority::High][i.min(2)],
            MenuKind::Appearance => s.appearance = [crate::core::Appearance::Auto, crate::core::Appearance::Light, crate::core::Appearance::Dark][i.min(2)],
            MenuKind::Java => {
                if i == 0 {
                    s.java = JavaChoice::Auto;
                } else {
                    self.close_menu();
                    self.open_sheet(SheetKind::JavaPath);
                    return;
                }
            }
            MenuKind::ModMore | MenuKind::ModSort | MenuKind::ModCopyFrom => {
                use super::mods::MenuAct;
                let act = self.mods.menu.get(i).cloned();
                match act {
                    Some(MenuAct::Filter(f)) => self.mods.filter = f,
                    Some(MenuAct::Order(o)) => self.mods.order = o,
                    Some(MenuAct::AllOn) => self.send(Command::SetAllMods(true)),
                    Some(MenuAct::AllOff) => self.send(Command::SetAllMods(false)),
                    Some(MenuAct::Dedupe) => self.send(Command::DedupeMods),
                    Some(MenuAct::CheckUpdates) => self.send(Command::CheckModUpdates { force: true }),
                    Some(MenuAct::Sort(x)) => {
                        if self.mods.sort != x {
                            self.mods.sort = x;
                            let c = self.mods.search();
                            self.send(c);
                        }
                    }
                    Some(MenuAct::CopyFrom(v)) => self.send(Command::CopyModsFrom(v)),
                    Some(MenuAct::Refresh) => {
                        let c = self.mods.search();
                        self.send(c);
                    }
                    Some(MenuAct::ApplyProfile(n)) => self.send(Command::ApplyModProfile(n)),
                    Some(MenuAct::DeleteProfile(n)) => self.send(Command::DeleteModProfile(n)),
                    Some(MenuAct::SaveProfile) => {
                        self.close_menu();
                        self.open_sheet(SheetKind::ProfileName);
                        return;
                    }
                    Some(MenuAct::Separator) | None => return,
                }
                self.close_menu();
                return;
            }
        }
        self.snap.settings = s.clone();
        self.send(Command::SetSettings(s));
        self.close_menu();
    }

    pub(super) fn submit_sheet(&mut self) {
        let Some(sheet) = &self.sheet else { return };
        let kind = sheet.kind.clone();
        match kind {
            // Return on the 注意事項 = 知道了
            SheetKind::Tips => self.close_sheet(),
            SheetKind::Login { code: Some((c, uri)), error: None } => {
                crate::platform::set_clipboard_text(&c);
                crate::platform::open_url(&uri);
            }
            SheetKind::Login { error: Some(_), .. } => {
                if let Some(Sheet { kind: SheetKind::Login { code, error }, .. }) = &mut self.sheet {
                    *code = None;
                    *error = None;
                }
                self.send(Command::LoginMicrosoft);
            }
            SheetKind::Login { .. } => self.close_sheet(),
            SheetKind::ProfileName => {
                let name = self.field.as_ref().map_or(String::new(), |f| f.text.trim().to_owned());
                if crate::core::modprofiles::clean_name(&name).is_some() {
                    self.send(Command::SaveModProfile(name));
                    self.close_sheet();
                } else if let Some(f) = &mut self.field {
                    f.error = Some("名稱要 1 到 30 個字".into());
                }
            }
            SheetKind::JoinAddress => {
                let addr = self.field.as_ref().map_or(String::new(), |f| f.text.trim().to_owned());
                if super::looks_like_address(&addr) {
                    self.close_sheet();
                    self.join_friend(addr);
                } else if let Some(f) = &mut self.field {
                    f.error = Some("像 xxx.e4mc.link 或 192.168.0.5:25565 這樣的位址".into());
                }
            }
            SheetKind::Offline => {
                let name = self.field.as_ref().map_or(String::new(), |f| f.text.trim().to_owned());
                let ok = (3..=16).contains(&name.len()) && name.chars().all(|c| c.is_ascii_alphanumeric() || c == '_');
                if ok {
                    self.send(Command::AddOffline(name));
                    self.close_sheet();
                } else if let Some(f) = &mut self.field {
                    f.error = Some("只能用 3 到 16 個英文字母、數字或底線".into());
                }
            }
            SheetKind::Remove { index, .. } => {
                if let Some(a) = self.snap.accounts.get(index) {
                    self.send(Command::RemoveAccount(a.id.clone()));
                }
                self.close_sheet();
            }
            SheetKind::Ask(a) => {
                self.send(a.then.clone());
                self.close_sheet();
            }
            // Enter on a detail sheet: its first button
            SheetKind::ModDetail(_) | SheetKind::ProjectDetail(_) | SheetKind::WorldDetail(_) => {
                match self.mods.sheet_acts.first().cloned() {
                    Some(super::mods::SheetAct::Cmd(c)) => self.send(c),
                    Some(super::mods::SheetAct::Url(u)) => crate::platform::open_url(&u),
                    _ => {}
                }
                self.close_sheet();
            }
            SheetKind::JvmArgs => {
                let t = self.field.as_ref().map_or(String::new(), |f| f.text.trim().to_owned());
                if t.contains("-Xmx") || t.contains("-Xms") {
                    if let Some(f) = &mut self.field {
                        f.error = Some("記憶體請用「記憶體」設定，不要寫 -Xmx / -Xms".into());
                    }
                    return;
                }
                let mut s = self.snap.settings.clone();
                s.jvm_args = t;
                self.snap.settings = s.clone();
                self.send(Command::SetSettings(s));
                self.close_sheet();
            }
            SheetKind::JavaPath => {
                let t = self.field.as_ref().map_or(String::new(), |f| f.text.trim().trim_matches('"').to_owned());
                let path = std::path::PathBuf::from(&t);
                let name_ok = path.file_name().is_some_and(|n| n.eq_ignore_ascii_case("javaw.exe") || n.eq_ignore_ascii_case("java.exe"));
                if !name_ok || !path.is_file() {
                    if let Some(f) = &mut self.field {
                        f.error = Some("找不到這個 javaw.exe".into());
                    }
                    return;
                }
                let mut s = self.snap.settings.clone();
                s.java = JavaChoice::Custom(path);
                self.snap.settings = s.clone();
                self.send(Command::SetSettings(s));
                self.close_sheet();
            }
        }
    }
}

/// A colour under the button's highlight filters at amount `h`: saturation ×(1 + 0.6h) about its luma, then
/// brightness +0.1h (CAFilter colorSaturate / colorBrightness).
fn accent_name(a: crate::core::Accent) -> &'static str {
    use crate::core::Accent as A;
    match a {
        A::Blue => "藍色",
        A::Purple => "紫色",
        A::Pink => "粉紅色",
        A::Orange => "橙色",
        A::Green => "綠色",
        A::Graphite => "石墨",
    }
}

/// Time played as the Play page says it: "35 分鐘", "12 小時 5 分", "130 小時".
fn played_text(secs: u64) -> String {
    let (h, m) = (secs / 3600, secs % 3600 / 60);
    match (h, m) {
        (0, m) => format!("{m} 分鐘"),
        (h, _) if h >= 100 => format!("{h} 小時"),
        (h, 0) => format!("{h} 小時"),
        (h, m) => format!("{h} 小時 {m} 分"),
    }
}

/// `c` with its alpha scaled by `a`.
fn with_a(c: [f32; 4], a: f32) -> [f32; 4] {
    [c[0], c[1], c[2], c[3] * a]
}

fn highlighted(c: [f32; 4], h: f32) -> [f32; 4] {
    if h <= 0.0 {
        return c;
    }
    let l = 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2];
    let k = 1.0 + (spring::HIGHLIGHT_SATURATION - 1.0) * h;
    let b = spring::HIGHLIGHT_BRIGHTNESS * h;
    let f = |x: f32| (l + (x - l) * k + b).clamp(0.0, 1.0);
    [f(c[0]), f(c[1]), f(c[2]), c[3]]
}

/// Test only (S1MP1E_CTRLLOG=<csv>): one line per frame for a control.
fn ctrl_log(line: &str) {
    if let Some(path) = crate::dev::var("S1MP1E_CTRLLOG") {
        use std::io::Write;
        if let Ok(mut f) = std::fs::OpenOptions::new().create(true).append(true).open(path) {
            let _ = writeln!(f, "{line}");
        }
    }
}

/// One page of 最近更新 at `page` (pt) scaled by `s` (the stack shrinks pages as they move), its text clipped to `vis`:
/// a small widget's layout — a header in the accent with the date, the title on up to two lines, then as many lines
/// of the text as the square holds.
#[allow(clippy::too_many_arguments)]
pub(super) fn news_page(p: &mut Painter, layer: Layer, pal: &style::Palette, item: &crate::core::NewsItem, page: [f32; 4], s: f32, vis: [f32; 4], alpha: f32) {
    let [w, _] = super::stack::SIZE;
    let pad = 16.0;
    let at = |u: f32, v: f32| [page[0] + u * s, page[1] + v * s];
    let put = |p: &mut Painter, content: &str, u: f32, v: f32, size: f32, weight: Weight, color: [f32; 4], align: Align, maxw: f32, lines: u32| {
        let o = at(u, v);
        let mut t = label(content, o[0], o[1], size * s, weight, style::with_alpha(color, color[3] * alpha), align);
        t.line_height = (size * 1.21 + 1.0) * s;
        t.max_width = maxw * s;
        t.lines = lines;
        t.clip = Some(vis);
        p.text(layer, t);
    };
    let date = super::news_view::date_label(&item.date);
    let inner = w - 2.0 * pad;
    // the entry's symbol in its colour where an iOS widget keeps its glyph (the stack's name is under the widget)
    let ink = super::news_view::entry_color(&item.color, pal.light);
    p.icon_clipped(layer, super::news_view::entry_icon(&item.icon), at(pad + 9.0, pad + 8.5), 18.0 * s, style::with_alpha(ink, alpha), vis);
    put(p, &date, w - pad, pad, 13.0, Weight::Regular, pal.secondary, Align::Right, inner * 0.5, 1);
    // the title wraps to a second line when it needs one; the text takes the rest of the square
    let title_lines = if p.measure(&item.title, 17.0, Weight::Semibold) > inner { 2u32 } else { 1 };
    let title_y = pad + 22.0;
    put(p, &item.title, pad, title_y, 17.0, Weight::Semibold, pal.label, Align::Left, inner, title_lines);
    let body_y = title_y + title_lines as f32 * (17.0 * 1.21 + 1.0) + 4.0;
    // 162.667 pt: a two-line title leaves three lines of text above the bottom margin, a one-line title four
    let body_lines = 5 - title_lines;
    let body = fit_lines(p, &item.body, 13.0, Weight::Regular, inner, body_lines);
    put(p, &body, pad, body_y, 13.0, Weight::Regular, pal.secondary, Align::Left, inner, body_lines);
}

/// `text` cut to fit `lines` lines of `maxw` pt, with an ellipsis when it had to be cut (a widget's truncated text);
/// a wrapped line rarely fills its last half character, so each line is taken that much shorter.
fn fit_lines(p: &mut Painter, text: &str, size: f32, weight: Weight, maxw: f32, lines: u32) -> String {
    let cap = (maxw - size * 0.6).max(size) * lines.max(1) as f32;
    if p.measure(text, size, weight) <= cap {
        return text.to_string();
    }
    let chars: Vec<char> = text.chars().collect();
    let cut = |n: usize| chars[..n].iter().collect::<String>().trim_end().to_string() + "…";
    let (mut lo, mut hi) = (0usize, chars.len());
    while lo < hi {
        let mid = (lo + hi).div_ceil(2);
        if p.measure(&cut(mid), size, weight) <= cap {
            lo = mid;
        } else {
            hi = mid - 1;
        }
    }
    cut(lo)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// No two categories on one Explore page share a tile symbol (「小圖示不要重複」), and none falls back to the puzzle;
    /// the tiles a page shows (the first 8) have different colours and none is the fallback grey (「為啥顏色都灰色」).
    #[test]
    fn category_symbols_do_not_repeat() {
        use crate::core::ModKind;
        let fallback = Ui::category_look(Some("no such category")).1;
        for kind in [ModKind::Mod, ModKind::ResourcePack, ModKind::Shader] {
            let mut seen = std::collections::HashSet::new();
            seen.insert(Ui::category_look(None).0);
            let mut colours: Vec<[u32; 4]> = Vec::new();
            for (k, (id, name)) in super::super::mods::categories(kind).iter().enumerate() {
                let (icon, col) = Ui::category_look(Some(id));
                assert_ne!(icon, Icon::Puzzle, "{name} has no symbol of its own");
                assert!(seen.insert(icon), "{name} repeats {icon:?}");
                if k < 8 {
                    assert_ne!(col, fallback, "{name} is the fallback grey");
                    let key = col.map(f32::to_bits);
                    assert!(!colours.contains(&key), "{name} repeats a colour on its page");
                    colours.push(key);
                }
            }
        }
    }
}
