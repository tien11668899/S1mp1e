//! The UI: input → state → one `Scene` per frame. Retained state (springs, scroll, menus, sheets) lives in `Ui`;
//! everything else is rebuilt every frame from the core's latest `Snapshot`, so the screen never disagrees with it.
//! Hit regions are recorded while drawing and used for the next input event.

pub mod bar;
mod chrome;
pub mod icons;
pub mod images;
pub mod mods;
mod pages;
pub mod style;
pub mod world;

use crate::core::{Command, Event, LoginEvent, Snapshot};
use crate::motion::Spring;
use crate::render::text::Fonts;
use crate::scene::{Align, RectGpu, Scene, SpriteGpu, Text, Weight};
use crate::tabbar::TabBar;
use icons::{Icon, IconAtlas};
use std::collections::HashMap;

/// Everything that can be pressed.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum Hit {
    Play,
    Stop,
    VersionCapsule,
    AccountChip,
    MenuItem(u16),
    MenuScrim,
    /// the menu's own body (padding between rows): absorbs clicks
    MenuCard,
    SheetScrim,
    /// the sheet's own body: absorbs clicks so only the scrim cancels
    SheetCard,
    /// the title bar's window buttons (close, minimize, zoom)
    WinClose,
    WinMinimize,
    WinZoom,
    SheetButton(u8),
    SheetField,
    AccountRow(u16),
    AccountRemove(u16),
    AddMicrosoft,
    AddOffline,
    ModSwitch(u16),
    OpenMods,
    MemorySlider,
    GraphicsRow,
    AfterLaunchRow,
    AppearanceRow,
    PerfSwitch,
    PriorityRow,
    GpuSwitch,
    ResolutionRow,
    AccentRow,
    ReduceSwitch,
    FullscreenSwitch,
    GlassSwitch,
    BetaSwitch,
    TranslateSwitch,
    JavaRow,
    JvmField,
    GameDirRow,
    OpenGameDir,
    LogRow,
    NoticesRow,
    NoticeClose(u16),
    NoticeAction(u16),
    /// the Mods page's search field and its clear button
    ModSearch,
    ModSearchClear,
    /// the Mods page: its parts, the top buttons, rows and tools
    ModTab(u8),
    ModSelect,
    ModMore,
    ModRow(u16),
    ModUpdateAll,
    ModProblemsRow,
    ModShowAll,
    ModTool(u8),
    ModKindSeg(u8),
    ModSortRow,
    ModRetry,
    ModHitRow(u16),
    ModGet(u16),
    /// the select-mode toolbar's buttons
    ModBar(u8),
    /// a category chip / tile (0 = all)
    ModChip(u8),
    /// the 世界 tab: its segments, a world, its backup button, a server's join button, a screenshot, refresh
    WorldTab(u8),
    WorldRow(u16),
    WorldBackup(u16),
    ServerJoin(u16),
    ShotOpen(u16),
    WorldRefresh,
    /// 開始遊戲: download the selected version without starting it
    InstallOnly,
    MenuKeyRow,
    KnivesGet,
    KnivesSwitch,
    UpdateCheck,
    UpdateGet,
    DiscordSwitch,
    SkinPick,
    CapeRow,
    MoveSettingsRow,
}

/// Keys of retained springs.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum Key {
    /// the tab bar's minimize amount (0 expanded, 1 minimized) and the bottom accessory's presence
    BarMin,
    /// explore's categories: 0 tiles (B), 1 icon row (C)
    CatsMin,
    Accessory,
    Press(Hit),
    Hover(Hit),
    Switch(Hit),
    Well(Hit),
    Dim,
    MenuMorph,
    MenuY,
    MenuR,
    MenuBtnW,
    MenuBtnX,
    MenuBtnY,
    MenuSmooth,
    /// the trigger shape's scale while a menu opens (from the press scale to 0.25)
    MenuBtnS,
    /// a list cell's pressed highlight (1 while held; fades on Settings' cell spring, response 0.3, ratio 1)
    CellPress(Hit),
    /// UIFlexInteraction on a capsule button: its little glow's opacity and its release spread (0 → 1)
    FlexGlow(Hit),
    FlexSpread(Hit),
    MenuHover,
    MenuHoverOn,
    SheetIn,
    Progress,
    Notice(u16),
    SliderOver,
    /// the slider knob gliding to its snapped value after a drag; the fill's tail past the knob near the max
    SliderPos,
    SliderFill,
    SheetDim,
    /// a segmented control's selection position (by control)
    Segment(u8),
    /// the drop overlay
    DropHover,
    /// the title bar's window controls: grown around macOS's buttons (0 … 1), and in the active window's look
    WinGrow,
    WinActive,
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Layer {
    /// page content under the glass
    Content,
    /// page content over the rest of the page content (pinned headers), still under the glass
    Top,
    /// on top of everything
    Overlay,
    /// a blur group (Painter::group): blurred and faded as one layer, over the overlay
    Group(u8),
}

/// Collects one frame.
pub struct Painter<'a> {
    pub scene: &'a mut Scene,
    pub scale: f32,
    pub atlas: &'a mut IconAtlas,
    pub fonts: &'a mut Fonts,
    pub hits: Vec<(Hit, [f32; 4])>,
    /// light appearance in effect
    pub light: bool,
    /// pictures (mod and project icons)
    pub images: &'a mut images::ImageAtlas,
    /// pictures drawn this frame that the core has to deliver first
    pub wanted: Vec<crate::core::IconSrc>,
    /// the accent in effect (the selected tab's colour)
    pub tint: [f32; 4],
}

impl Painter<'_> {
    /// A picture the UI made itself and put in the atlas: the top-left `px` square of its slot, drawn at `r` with
    /// `opacity`. Returns false when it is not in the atlas.
    pub fn picture_part(&mut self, layer: Layer, r: [f32; 4], src: &crate::core::IconSrc, px: u32, opacity: f32) -> bool {
        let Some(uv) = self.images.get(src) else { return false };
        if opacity <= 0.0005 {
            return true;
        }
        let side = images::SIZE as f32;
        let uv = [uv[0], uv[1], uv[0] + px as f32 / side, uv[1] + px as f32 / side];
        let s = self.scale;
        let g = SpriteGpu { rect: [r[0] * s, r[1] * s, r[2] * s, r[3] * s], uv, color: [0.0, 0.0, 0.0, opacity] };
        match layer {
            Layer::Content => self.scene.content_sprites.push(g),
            Layer::Top => self.scene.top_sprites.push(g),
            Layer::Overlay => self.scene.overlay_sprites.push(g),
            Layer::Group(i) => {
                if let Some(gr) = self.scene.groups.get_mut(i as usize) {
                    gr.sprites.push(g)
                }
            }
        }
        true
    }

    /// The launcher's own icon in `r` (pt, square), for this appearance: made at the exact pixel size the first time
    /// it is drawn there, and drawn on whole pixels so it stays sharp.
    pub fn app_icon(&mut self, layer: Layer, r: [f32; 4]) {
        let s = self.scale;
        let px = (r[2] * s).round().clamp(1.0, images::ICON as f32) as u32;
        let src = crate::core::IconSrc::AppIcon { dark: !self.light, px };
        if self.images.get(&src).is_none() {
            if let Some(rgba) = images::app_icon(!self.light, px) {
                self.images.insert(src.clone(), std::sync::Arc::new(rgba), images::ICON);
            }
        }
        let side = px as f32 / s;
        self.picture_part(layer, [(r[0] * s).round() / s, (r[1] * s).round() / s, side, side], &src, px, 1.0);
    }

    /// A picture (mod / project icon) in `r` (pt) with continuous corners of `radius` pt. Returns false (and asks
    /// the core for it) when it is not loaded yet: the caller draws a placeholder.
    pub fn picture(&mut self, layer: Layer, r: [f32; 4], src: &crate::core::IconSrc, radius: f32, opacity: f32) -> bool {
        let Some(uv) = self.images.get(src) else {
            if self.images.want(src) {
                self.wanted.push(src.clone());
            }
            return false;
        };
        if opacity <= 0.0005 {
            return true;
        }
        let s = self.scale;
        let g = SpriteGpu { rect: [r[0] * s, r[1] * s, r[2] * s, r[3] * s], uv, color: [radius * s, 0.0, 0.0, opacity] };
        match layer {
            Layer::Content => self.scene.content_sprites.push(g),
            Layer::Top => self.scene.top_sprites.push(g),
            Layer::Overlay => self.scene.overlay_sprites.push(g),
            Layer::Group(i) => {
                if let Some(gr) = self.scene.groups.get_mut(i as usize) {
                    gr.sprites.push(g)
                }
            }
        }
        true
    }

    /// Rounded rectangle at (x, y, w, h) points, radii top-left, top-right, bottom-right, bottom-left.
    pub fn rect(&mut self, layer: Layer, r: [f32; 4], radii: [f32; 4], color: [f32; 4]) {
        if color[3] <= 0.0005 || r[2] <= 0.0 || r[3] <= 0.0 {
            return;
        }
        let s = self.scale;
        let g = RectGpu { rect: [(r[0] + r[2] * 0.5) * s, (r[1] + r[3] * 0.5) * s, r[2] * 0.5, r[3] * 0.5], radii, color, extra: [1.0, 0.0, 0.0, 0.0] };
        self.push_rect(layer, g);
    }

    /// iOS's scroll edge: the page between the window's edge and `solid` (pt) blurred, fading out by `fade` — a top edge
    /// has `fade` below `solid`, a bottom edge above. `dim` > 0 darkens, < 0 lightens. Bands on the same edge merge.
    pub fn frost(&mut self, solid: f32, fade: f32, opacity: f32, dim: f32) {
        if opacity <= 0.002 {
            return;
        }
        let top = fade >= solid;
        if let Some(b) = self.scene.frost.iter_mut().find(|b| (b[1] >= b[0]) == top) {
            if top {
                b[0] = b[0].max(solid);
                b[1] = b[1].max(fade);
            } else {
                b[0] = b[0].min(solid);
                b[1] = b[1].min(fade);
            }
            b[2] = b[2].max(opacity);
            return;
        }
        if self.scene.frost.len() < 2 {
            self.scene.frost.push([solid, fade, opacity, dim]);
        }
    }

    /// `text` cut to fit `maxw` pt on one line, with an ellipsis when it had to be cut.
    pub fn fit_line(&mut self, text: &str, size: f32, weight: crate::scene::Weight, maxw: f32) -> String {
        if self.measure(text, size, weight) <= maxw {
            return text.to_string();
        }
        let chars: Vec<char> = text.chars().collect();
        let cut = |n: usize| chars[..n].iter().collect::<String>().trim_end().to_string() + "…";
        let (mut lo, mut hi) = (0usize, chars.len());
        while lo < hi {
            let mid = (lo + hi).div_ceil(2);
            if self.measure(&cut(mid), size, weight) <= maxw {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        cut(lo)
    }

    /// UIFlexInteraction's little glow: a white Gaussian (sigma pt) centred at `centre`, seen only inside the capsule
    /// `r` (x, y, w, h pt), at `alpha`.
    pub fn capsule_glow(&mut self, layer: Layer, r: [f32; 4], centre: [f32; 2], sigma: f32, color: [f32; 4], alpha: f32) {
        if alpha <= 0.0005 || r[2] <= 0.0 || r[3] <= 0.0 {
            return;
        }
        let s = self.scale;
        let c = [r[0] + r[2] * 0.5, r[1] + r[3] * 0.5];
        let g = RectGpu {
            rect: [c[0] * s, c[1] * s, r[2] * 0.5, r[3] * 0.5],
            radii: [centre[0] - c[0], centre[1] - c[1], sigma, 0.0],
            color,
            extra: [alpha, 0.0, 0.0, 1.0],
        };
        self.push_rect(layer, g);
    }

    /// An outline (keyboard focus ring).
    pub fn ring(&mut self, layer: Layer, r: [f32; 4], radius: f32, width: f32, color: [f32; 4]) {
        let s = self.scale;
        let g = RectGpu {
            rect: [(r[0] + r[2] * 0.5) * s, (r[1] + r[3] * 0.5) * s, r[2] * 0.5, r[3] * 0.5],
            radii: [radius; 4],
            color,
            extra: [1.0, width, 0.0, 0.0],
        };
        self.push_rect(layer, g);
    }

    pub fn icon(&mut self, layer: Layer, icon: Icon, centre: [f32; 2], size: f32, color: [f32; 4]) {
        if color[3] <= 0.0005 {
            return;
        }
        let s = self.scale;
        let e = self.atlas.get(icon, size * s);
        let px = e.size as f32;
        // icons in a morphing group move continuously (no pixel snapping)
        let (x, y) = (centre[0] * s - px * 0.5, centre[1] * s - px * 0.5);
        let (x, y) = if matches!(layer, Layer::Group(_)) { (x, y) } else { (x.round(), y.round()) };
        let g = SpriteGpu { rect: [x, y, px, px], uv: e.uv, color };
        match layer {
            Layer::Content => self.scene.content_sprites.push(g),
            Layer::Top => self.scene.top_sprites.push(g),
            Layer::Overlay => self.scene.overlay_sprites.push(g),
            Layer::Group(i) => {
                if let Some(gr) = self.scene.groups.get_mut(i as usize) {
                    gr.sprites.push(g)
                }
            }
        }
    }

    pub fn text(&mut self, layer: Layer, t: Text) {
        if t.color[3] == 0 || t.content.is_empty() {
            return;
        }
        match layer {
            Layer::Content => self.scene.content_texts.push(t),
            Layer::Top => self.scene.top_texts.push(t),
            Layer::Overlay => self.scene.texts.push(t),
            Layer::Group(i) => {
                if let Some(gr) = self.scene.groups.get_mut(i as usize) {
                    gr.texts.push(t)
                }
            }
        }
    }

    fn push_rect(&mut self, layer: Layer, g: RectGpu) {
        match layer {
            Layer::Content => self.scene.content_rects.push(g),
            Layer::Top => self.scene.top_rects.push(g),
            Layer::Overlay => self.scene.overlay_rects.push(g),
            Layer::Group(i) => {
                if let Some(gr) = self.scene.groups.get_mut(i as usize) {
                    gr.rects.push(g)
                }
            }
        }
    }

    /// A new blur group: what is drawn into the returned layer is blurred by `blur` pt (Gaussian sigma) and faded to
    /// `opacity` as one layer, and stays inside `bounds` (x, y, w, h pt). Past MAX_GROUPS it falls back to the overlay.
    pub fn group(&mut self, blur: f32, opacity: f32, bounds: [f32; 4]) -> Layer {
        if self.scene.groups.len() >= crate::scene::MAX_GROUPS {
            return Layer::Overlay;
        }
        self.scene.groups.push(crate::scene::BlurGroup { blur: blur.max(0.0), opacity: opacity.clamp(0.0, 1.0), bounds, ..Default::default() });
        Layer::Group((self.scene.groups.len() - 1) as u8)
    }

    /// Text over the background image: a soft dark copy one point lower keeps it legible on bright skies.
    pub fn text_on_image(&mut self, layer: Layer, t: Text) {
        let mut sh = t.clone();
        sh.y += 1.0;
        sh.color = [0, 0, 0, (t.color[3] as f32 * 0.45) as u8];
        self.text(layer, sh);
        self.text(layer, t);
    }

    pub fn hit(&mut self, hit: Hit, r: [f32; 4]) {
        self.hits.push((hit, r));
    }

    pub fn measure(&mut self, s: &str, size: f32, weight: Weight) -> f32 {
        self.fonts.measure(s, size, weight)
    }
}

/// A line of text: `size` pt, `color`, top-left (or centre / right per `align`) at x, y.
pub fn label(content: impl Into<String>, x: f32, y: f32, size: f32, weight: Weight, color: [f32; 4], align: Align) -> Text {
    Text { content: content.into(), x, y, size, line_height: (size * 1.21).round(), weight, color: style::rgba8(color), align, ..Text::default() }
}

pub fn inside(r: [f32; 4], p: [f32; 2]) -> bool {
    p[0] >= r[0] && p[0] <= r[0] + r[2] && p[1] >= r[1] && p[1] <= r[1] + r[3]
}

/// A menu row's height (pt) and the 10 pt above the first and below the last (iOS's menus).
pub const MENU_ROW: f32 = 35.67;
pub const MENU_PAD: f32 = 10.0;
/// The version picker's menu shows this many rows at most; the rest scroll.
pub const VERSION_MENU_ROWS: f32 = 5.0;
/// A mouse wheel's notch (one line) on a page (pt); in a menu it is one row.
const WHEEL_LINE: f32 = 48.0;
/// This long after the last scroll input (s) the version picker's rows settle on a row boundary.
const MENU_SNAP_AFTER: f32 = 0.12;

/// A popup menu anchored on a control (the iOS Edit-menu morph).
pub struct Menu {
    pub kind: MenuKind,
    /// trigger rectangle (window pt)
    pub anchor: [f32; 4],
    pub items: Vec<String>,
    pub selected: Option<usize>,
    pub closing: bool,
    /// open upward (the version picker sits near the bottom)
    pub up: bool,
    /// rows scrolled out of view at the top (pt) and the most that can be; `scroll` glides to `scroll_to` (where the
    /// wheel sends it) the way the pages' scrolling does
    pub scroll: f32,
    pub scroll_to: f32,
    pub scroll_max: f32,
    /// when the rows last moved (its scroll indicator shows then; set on opening, so a menu that scrolls says so)
    pub scrolled_at: f32,
    /// when it opened / started closing (the morph's springs start at measured delays)
    pub opened_at: f32,
    pub closed_at: f32,
    /// the trigger is a glass capsule (its material morphs into the menu's), not a plain label in a row
    pub glass_trigger: bool,
    /// what the trigger shows (its text and icon), drawn inside both shapes while they cross-fade
    pub trigger: Option<TriggerContent>,
    /// the control that opened it (its own drawing gives way to the morph)
    pub trigger_hit: Option<Hit>,
    /// test only (S1MP1E_OPEN=editmenu): the menu's width, to rebuild iOS's Edit menu geometry exactly
    pub force_w: Option<f32>,
}

/// A menu trigger's content, laid out relative to the trigger's top-left (pt): the morph carries it into the menu.
#[derive(Clone, Debug, PartialEq)]
pub struct TriggerContent {
    pub text: String,
    pub text_at: [f32; 2],
    pub size: f32,
    pub weight: Weight,
    pub color: [f32; 4],
    /// icon, its centre, size, colour
    pub icon: Option<(Icon, [f32; 2], f32, [f32; 4])>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum MenuKind {
    Version,
    Graphics,
    AfterLaunch,
    Java,
    Appearance,
    Priority,
    Resolution,
    Accent,
    MenuKey,
    Cape,
    MoveFrom,
    /// the Mods page's "…" menu, its sort / category pop-ups and "從其他版本補齊"
    ModMore,
    ModSort,
    ModCopyFrom,
}

/// Which page each tab of the bar shows, in the bar's order (pages keep their numbers: 0 開始遊戲, 1 模組, 2 帳號,
/// 3 設定, 4 世界).
pub const SLOT_PAGE: [usize; 5] = [0, 4, 1, 2, 3];

/// The bar's tab that shows `page`.
pub fn slot_of(page: usize) -> usize {
    SLOT_PAGE.iter().position(|p| *p == page).unwrap_or(0)
}

/// A centred glass sheet.
pub struct Sheet {
    pub kind: SheetKind,
    pub closing: bool,
}

#[derive(Clone, Debug, PartialEq)]
pub enum SheetKind {
    /// Microsoft sign-in: waiting for the code, then showing it
    Login { code: Option<(String, String)>, error: Option<String> },
    /// offline name entry
    Offline,
    /// confirm removing an account
    Remove { index: usize, name: String },
    /// a free-text JVM arguments editor
    JvmArgs,
    /// a custom java.exe path
    JavaPath,
    /// a question from the core (confirm a mod change, unlock a mod, …)
    Ask(Box<crate::core::Ask>),
    /// an installed mod (its file) and what can be done with it
    ModDetail(String),
    /// a Modrinth project (its id) from the explore list
    ProjectDetail(String),
    /// name the mods that are on now as a profile
    ProfileName,
    /// a world (its folder) and what can be done with it
    WorldDetail(String),
}

/// A focused single-line text field.
pub struct Field {
    pub hit: Hit,
    pub text: String,
    pub caret: usize,
    pub error: Option<String>,
}

pub struct Notice {
    pub id: u16,
    pub level: crate::core::Level,
    pub title: String,
    pub detail: String,
    pub action: Option<(String, Command)>,
    pub closing: bool,
    /// when it appeared (information closes by itself after 6 s; warnings and errors stay)
    pub born: f32,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum WindowAction {
    Minimize,
    /// back from the taskbar and in front (the game the launcher hid for has ended)
    Restore,
    /// hide now, quit once nothing is being prepared or running (開始遊戲後 = 關閉, the updater)
    Close,
    /// the red window button: quit now, like the system close button
    Quit,
    /// the green window button: maximize, or back
    ToggleMaximize,
}

pub struct Scroll {
    pub target: f32,
    pub value: f32,
    pub max: f32,
}

pub struct Ui {
    pub tabbar: TabBar,
    pub snap: Snapshot,
    /// mod and project pictures
    pub images: images::ImageAtlas,
    /// the Mods page
    pub mods: mods::ModsState,
    pub world: world::WorldState,
    /// the newest knife pack was asked for (once, when 設定 first shows)
    pub knives_checked: bool,
    /// accounts whose look was asked for, and what came back: capes, slim
    pub looks_asked: std::collections::HashSet<String>,
    pub looks: std::collections::HashMap<String, (Vec<crate::core::skins::Cape>, bool)>,
    /// an input method's composing text (shown at the caret, not yet in the field)
    pub preedit: String,
    /// files are being dragged over the window
    pub drop_hover: bool,
    /// files dropped this frame (sent to the core together)
    drop_batch: Vec<std::path::PathBuf>,
    /// questions from the core waiting for the sheet in front of them to close
    asks: std::collections::VecDeque<Box<crate::core::Ask>>,
    /// window size in points, pixels per point
    pub size: [f32; 2],
    pub scale: f32,
    pub time: f32,
    /// time not yet integrated by the springs (less than one STEP)
    step_acc: f32,
    /// a flex button's highlight: which, when it was pressed, when it was let go
    pub flex_hl: Option<(Hit, f32, Option<f32>)>,
    /// a pop-up row's button let go: which, when (its highlight fades back over 0.25 s)
    pub popup_release: Option<(Hit, f32)>,
    pointer: [f32; 2],
    down: Option<Hit>,
    hover: Option<Hit>,
    bar_drag: bool,
    slider_drag: bool,
    hits: Vec<(Hit, [f32; 4])>,
    anims: HashMap<Key, Spring>,
    scroll: [Scroll; 5],
    pub menu: Option<Menu>,
    pub sheet: Option<Sheet>,
    pub field: Option<Field>,
    pub notices: Vec<Notice>,
    next_notice: u16,
    commands: Vec<Command>,
    window: Vec<WindowAction>,
    /// pending slider value while dragging (MB)
    memory_drag: Option<u32>,
    /// the game state seen last frame (to act once on transitions)
    was_running: bool,
    /// keyboard focus (shown only after keyboard use, like :focus-visible)
    pub focus: Option<Hit>,
    focus_visible: bool,
    /// Windows "Show animations" is off: springs land at once (iOS Reduce Motion replaces motion with fades)
    pub reduce_motion: bool,
    /// seconds since the last scroll (the indicator fades after it)
    scrolled_at: f32,
    /// the tab bar minimized (tabBarMinimizeBehavior .onScrollDown): only on the Mods page, where the search accessory
    /// is; scrolling down sets it, scrolling up or reaching the top clears it
    pub bar_min: bool,
    /// explore's categories folded into the icon row: set by scrolling down, cleared only by scrolling up (or reaching
    /// the top) — never by the tab bar's own taps or a page switch
    pub cats_min: bool,
    shift: bool,
    /// the active appearance's colours
    pub pal: style::Palette,
    /// Windows' app theme is light (Appearance::Auto follows it)
    pub system_light: bool,
    /// the window is the active one (the title bar's controls are grey otherwise, as on macOS and iPadOS)
    pub window_active: bool,
    /// the press on a window control began once they had grown, so its release may act (chrome.rs)
    window_armed: bool,
    /// lens controls land no sooner than 0.18 s after the press (switch / slider read): hit → (press time, released)
    lifts: HashMap<Hit, (f32, bool)>,
    /// a switch knob being dragged: (switch, pointer x at press, knob travel 0…1 at press, moved)
    switch_drag: Option<(Hit, f32, f32, bool)>,
    /// knob travel 0…1 while dragged (drawn instead of the value)
    pub switch_knob: f32,
    /// lens x-scale jelly of the pressed switch (signed knob speed through damping 0.20 / response 0.5)
    pub jelly: crate::motion::Filter2,
    /// the slider knob's lens stretch and its last position
    pub slider_jelly: crate::motion::Filter2,
    slider_jelly_prev: Option<f32>,
    jelly_prev: Option<f32>,
    /// the last frame's length (s), for per-frame filters drawn with the frame
    pub last_dt: f32,
    /// pop-up triggers drawn this frame in list rows: the row, the trigger's rectangle, its content
    pub triggers: Vec<(Hit, [f32; 4], TriggerContent)>,
    /// where the memory slider's knob is (pt): presses start a drag only on it
    pub slider_knob_pt: [f32; 2],
    /// the finger's offset from the knob's centre while dragging it
    slider_grab: f32,
    /// slider thumb while dragged: continuous position 0…1 and how far past an end it is pulled (pt, signed)
    pub slider_t: f32,
    pub slider_over: f32,
}

impl Ui {
    pub fn new(page: usize) -> Self {
        Ui {
            tabbar: TabBar::new(slot_of(page)),
            snap: Snapshot::default(),
            images: images::ImageAtlas::default(),
            mods: mods::ModsState::default(),
            world: world::WorldState::default(),
            knives_checked: false,
            looks_asked: Default::default(),
            looks: Default::default(),
            preedit: String::new(),
            drop_hover: false,
            drop_batch: Vec::new(),
            asks: std::collections::VecDeque::new(),
            size: [1180.0, 760.0],
            scale: 1.0,
            time: 0.0,
            step_acc: 0.0,
            flex_hl: None,
            popup_release: None,
            pointer: [-1.0, -1.0],
            down: None,
            hover: None,
            bar_drag: false,
            slider_drag: false,
            hits: Vec::new(),
            anims: HashMap::new(),
            scroll: std::array::from_fn(|_| Scroll { target: 0.0, value: 0.0, max: 0.0 }),
            menu: None,
            sheet: None,
            field: None,
            notices: Vec::new(),
            next_notice: 1,
            commands: Vec::new(),
            window: Vec::new(),
            memory_drag: None,
            was_running: false,
            focus: None,
            focus_visible: false,
            reduce_motion: crate::platform::reduce_motion(),
            scrolled_at: -10.0,
            bar_min: false,
            cats_min: false,
            shift: false,
            pal: style::DARK,
            system_light: false,
            window_active: true,
            window_armed: false,
            lifts: HashMap::new(),
            switch_drag: None,
            switch_knob: 0.0,
            jelly: crate::motion::Filter2::default(),
            jelly_prev: None,
            slider_jelly: crate::motion::Filter2::default(),
            slider_jelly_prev: None,
            last_dt: 1.0 / 120.0,
            triggers: Vec::new(),
            slider_knob_pt: [0.0; 2],
            slider_grab: 0.0,
            slider_t: 0.0,
            slider_over: 0.0,
        }
    }

    /// The page on show (0 開始遊戲, 1 模組, 2 帳號, 3 設定, 4 世界).
    pub fn page(&self) -> usize {
        SLOT_PAGE[self.tabbar.selected.min(SLOT_PAGE.len() - 1)]
    }

    /// Show `page` (moves the bar's selection to its tab).
    pub fn select_page(&mut self, page: usize) {
        self.tabbar.select(slot_of(page));
    }

    pub fn pointer(&self) -> [f32; 2] {
        self.pointer
    }

    pub fn take_commands(&mut self) -> Vec<Command> {
        std::mem::take(&mut self.commands)
    }

    pub fn take_window_actions(&mut self) -> Vec<WindowAction> {
        std::mem::take(&mut self.window)
    }

    pub fn send(&mut self, c: Command) {
        self.commands.push(c);
    }

    /// Apply events from the core.
    pub fn on_core(&mut self, events: Vec<Event>) {
        for e in events {
            match e {
                Event::Snapshot(s) => {
                    let running = matches!(s.game, crate::core::GameState::Running { .. });
                    if running && !self.was_running {
                        match s.settings.after_launch {
                            crate::core::AfterLaunch::Keep => {}
                            crate::core::AfterLaunch::Hide => self.window.push(WindowAction::Minimize),
                            crate::core::AfterLaunch::Close => self.window.push(WindowAction::Close),
                        }
                    }
                    // the launcher hid itself for the game: when the game ends (or crashes) it comes back
                    if !running && self.was_running && s.settings.after_launch == crate::core::AfterLaunch::Hide {
                        self.window.push(WindowAction::Restore);
                    }
                    self.was_running = running;
                    // a game that ended badly gets one notice, with its (redacted) report one click away
                    if let crate::core::GameState::Exited { outcome, summary, report } = &s.game {
                        let fresh = !matches!(&self.snap.game, crate::core::GameState::Exited { .. });
                        use crate::core::Outcome as O;
                        if fresh && !matches!(outcome, O::Normal | O::Stopped) {
                            let title = match outcome {
                                O::JvmFailed => "Java 沒有啟動",
                                O::LoaderError => "模組載入失敗",
                                O::OutOfMemory => "記憶體不足",
                                O::NativeCrash => "遊戲崩潰（Java）",
                                _ => "遊戲當掉了",
                            };
                            let action = report.clone().map(|p| ("查看報告".to_owned(), Command::Open(crate::core::Place::Report(p))));
                            self.notice(crate::core::Level::Error, title.into(), summary.clone(), action);
                        }
                    }
                    self.snap = *s;
                }
                Event::Login(l) => match l {
                    LoginEvent::Code { user_code, verification_uri, .. } => {
                        if let Some(Sheet { kind: SheetKind::Login { code, error }, .. }) = &mut self.sheet {
                            *code = Some((user_code, verification_uri));
                            *error = None;
                        }
                    }
                    LoginEvent::Done { .. } => {
                        if let Some(s) = &mut self.sheet {
                            if matches!(s.kind, SheetKind::Login { .. }) {
                                s.closing = true;
                            }
                        }
                    }
                    LoginEvent::Failed { message } => {
                        if let Some(Sheet { kind: SheetKind::Login { error, .. }, .. }) = &mut self.sheet {
                            *error = Some(message);
                        }
                    }
                },
                Event::Notice { level, title, detail } => self.notice(level, title, detail, None),
                // the Mods page's events (search results, project details, icons, questions)
                other => self.on_mod_event(other),
            }
        }
    }

    /// Mods-page events; filled in by the Mods page.
    fn on_mod_event(&mut self, e: Event) {
        match e {
            Event::Ask(a) => {
                if self.sheet.is_some() {
                    self.asks.push_back(a);
                } else {
                    self.open_sheet(SheetKind::Ask(a));
                }
            }
            Event::Icon { src, rgba, size } => self.images.insert(src, rgba, size),
            Event::ModResults { query, hits, total, append, error } => {
                self.mods.results(query, hits, total, append, error);
            }
            Event::ModProject(p) => {
                // only the project whose sheet is open: a late answer for one the player already left is dropped
                if self.mods.detail.as_deref() == Some(p.project.as_str()) {
                    self.mods.project = Some(*p);
                }
            }
            Event::Translated { source, text } => {
                self.mods.translated.insert(source.clone(), Some(text.unwrap_or(source)));
            }
            Event::CopyText { text, notice } => {
                crate::platform::set_clipboard_text(&text);
                self.notice(crate::core::Level::Info, "已複製".into(), notice, None);
            }
            Event::GameContent { worlds, servers, shots } => {
                let w = &mut self.world;
                // a fresh server list is pinged once
                let new_servers = servers != w.servers || !w.loaded;
                w.worlds = worlds;
                w.servers = servers;
                w.shots = shots;
                w.waiting = false;
                w.loaded = true;
                if new_servers && !w.servers.is_empty() {
                    w.status.clear();
                    self.send(Command::PingServers);
                }
            }
            Event::ServerStatus { addr, status } => {
                self.world.status.insert(addr, status);
            }
            Event::Exit => self.window.push(WindowAction::Close),
            Event::Look { id, capes, slim } => {
                self.looks.insert(id, (capes, slim));
            }
            _ => {}
        }
    }

    pub fn notice(&mut self, level: crate::core::Level, title: String, detail: String, action: Option<(String, Command)>) {
        let id = self.next_notice;
        self.next_notice = self.next_notice.wrapping_add(1).max(1);
        self.notices.push(Notice { id, level, title, detail, action, closing: false, born: self.time });
        if self.notices.len() > 3 {
            self.notices.remove(0);
        }
    }

    /// The spring at `key` heading for `target` (created at the target, so it starts still).
    pub fn anim(&mut self, key: Key, target: f32, spec: (f32, f32)) -> f32 {
        let s = self.anims.entry(key).or_insert_with(|| Spring::new(target, spec.0, spec.1));
        if (s.target - target).abs() > 1e-6 {
            s.retune(spec.0, spec.1);
            s.target = target;
        }
        s.x
    }

    /// Like `anim`, but starts from `from` the first time.
    pub fn anim_from(&mut self, key: Key, from: f32, target: f32, spec: (f32, f32)) -> f32 {
        self.anims.entry(key).or_insert_with(|| Spring::new(from, spec.0, spec.1));
        self.anim(key, target, spec)
    }

    /// The current value of a spring (or `default` when it does not exist); never retargets.
    pub fn val(&self, key: Key, default: f32) -> f32 {
        self.anims.get(&key).map_or(default, |s| s.x)
    }

    /// Start (or keep) the spring `key` at `from`, then schedule it toward `target` after `delay` s with `v0`.
    #[allow(clippy::too_many_arguments)]
    pub fn schedule(&mut self, key: Key, from: f32, delay: f32, target: f32, spec: (f32, f32), v0: f32) {
        self.anims.entry(key).or_insert_with(|| Spring::new(from, spec.0, spec.1)).schedule(delay, target, spec.0, spec.1, v0);
    }

    pub fn advance(&mut self, dt: f32) {
        self.time += dt;
        self.last_dt = dt.max(1e-4);
        self.tabbar.advance(if self.reduce_motion { 5.0 } else { dt });
        let steps = crate::motion::steps_for(&mut self.step_acc, dt);
        let now = self.time;
        let due: Vec<Hit> = self
            .lifts
            .iter()
            .filter(|(_, (t0, up))| *up && now - t0 >= style::spring::LENS_LIFT_DELAY + style::spring::LENS_MIN_HOLD)
            .map(|(h, _)| *h)
            .collect();
        for h in due {
            self.lifts.remove(&h);
            self.anim(Key::Press(h), 0.0, style::spring::LENS_UNLIFT);
        }
        let reduce = self.reduce_motion;
        for s in self.anims.values_mut() {
            if reduce || s.settled(1e-4) {
                s.x = s.target;
                s.v = 0.0;
                continue;
            }
            for _ in 0..steps {
                s.step(crate::motion::STEP);
            }
        }
        let k = 1.0 - (-dt / style::SCROLL_TAU).exp();
        for sc in &mut self.scroll {
            sc.target = sc.target.clamp(0.0, sc.max);
            sc.value += (sc.target - sc.value) * k;
            if (sc.value - sc.target).abs() < 0.05 {
                sc.value = sc.target;
            }
        }
        if let Some(m) = &mut self.menu {
            // the version picker comes to rest on whole rows: once a touchpad has stopped moving it, it glides on to
            // the nearest (a wheel moves it a row at a time)
            if m.kind == MenuKind::Version && !m.closing && now - m.scrolled_at > MENU_SNAP_AFTER {
                m.scroll_to = (m.scroll_to / MENU_ROW).round() * MENU_ROW;
            }
            m.scroll_to = m.scroll_to.clamp(0.0, m.scroll_max);
            m.scroll += (m.scroll_to - m.scroll) * if reduce { 1.0 } else { k };
            if (m.scroll - m.scroll_to).abs() < 0.05 {
                m.scroll = m.scroll_to;
            }
        }
        // drop finished menus, sheets and notices; a menu stays until every part of its morph has come to rest (its
        // last frames are the trigger at rest, drawn the same way as the trigger itself, so nothing jumps)
        let menu_done = self.menu.as_ref().is_some_and(|m| m.closing)
            && [Key::MenuMorph, Key::MenuY, Key::MenuBtnX, Key::MenuBtnY, Key::MenuSmooth].iter().all(|k| self.anims.get(k).is_none_or(|s| s.settled(5e-4)));
        if menu_done {
            self.menu = None;
            for k in [Key::MenuMorph, Key::MenuY, Key::MenuR, Key::MenuBtnW, Key::MenuBtnX, Key::MenuBtnY, Key::MenuSmooth, Key::MenuBtnS] {
                self.anims.remove(&k);
            }
        }
        if self.sheet.as_ref().is_some_and(|m| m.closing) && self.anims.get(&Key::SheetIn).is_some_and(|s| s.x < 0.002 && s.target == 0.0) {
            self.sheet = None;
            self.anims.remove(&Key::SheetIn);
        }
        let now = self.time;
        for n in &mut self.notices {
            if n.level == crate::core::Level::Info && now - n.born > 6.0 {
                n.closing = true;
            }
        }
        let anims = &self.anims;
        self.notices.retain(|n| !(n.closing && anims.get(&Key::Notice(n.id)).is_some_and(|s| s.x < 0.02)));
        // Explore's search goes out once typing has paused
        if let Some(c) = self.mods.tick(now) {
            self.send(c);
        }
    }

    /// The renderer was made again (Windows' software renderer took over): the pictures the old one held are made
    /// and asked of the core again.
    pub fn gpu_reset(&mut self) {
        self.images = images::ImageAtlas::default();
    }

    /// Anything still moving (keep drawing).
    pub fn animating(&self) -> bool {
        self.tabbar.animating()
            || self.anims.values().any(|s| !s.settled(1e-4))
            || self.scroll.iter().any(|s| (s.value - s.target).abs() > 0.01)
            || self.field.is_some()
            || self.mods.waiting()
            || !self.lifts.is_empty()
            || self.switch_drag.is_some()
            || self.time - self.scrolled_at < 1.3
            || self.menu.as_ref().is_some_and(|m| (m.scroll - m.scroll_to).abs() > 0.01 || (m.scroll_max > 0.5 && self.time - m.scrolled_at < 1.3))
            || self.notices.iter().any(|n| n.level == crate::core::Level::Info)
            || matches!(self.snap.game, crate::core::GameState::Preparing { .. })
    }

    /// Light appearance in effect.
    pub fn light(&self) -> bool {
        match self.snap.settings.appearance {
            crate::core::Appearance::Auto => self.system_light,
            crate::core::Appearance::Light => true,
            crate::core::Appearance::Dark => false,
        }
    }

    pub fn frame(&mut self, fonts: &mut Fonts, atlas: &mut IconAtlas) -> Scene {
        self.pal = if self.light() { style::LIGHT } else { style::DARK };
        self.pal.tint = style::accent(self.snap.settings.accent, self.pal.light);
        // UISlider's filled track is the tint
        self.pal.slider_fill = self.pal.tint;
        crate::glass::REDUCE_TRANSPARENCY.store(self.snap.settings.reduce_transparency, std::sync::atomic::Ordering::Relaxed);
        let mut scene = Scene { time: self.time, light: self.light(), image_uploads: self.images.frame(), ..Scene::default() };
        // the next question once the sheet in front of it is gone
        if self.sheet.is_none() {
            if let Some(a) = self.asks.pop_front() {
                self.open_sheet(SheetKind::Ask(a));
            }
        }
        // dropped files: installed into the selected version, the Mods page shows what happens
        if !self.drop_batch.is_empty() {
            let files = std::mem::take(&mut self.drop_batch);
            self.send(Command::ImportFiles(files));
            self.select_page(1);
        }
        let mut hits = std::mem::take(&mut self.hits);
        hits.clear();
        self.triggers.clear();
        let light = self.pal.light;
        let mut images = std::mem::take(&mut self.images);
        let mut p = Painter { scene: &mut scene, scale: self.scale, atlas, fonts, hits, light, images: &mut images, wanted: Vec::new(), tint: self.pal.tint };
        self.draw(&mut p);
        // scroll indicator (UIScrollView: 3 pt capsule at the right edge while scrolling, then it fades)
        let page = self.page();
        let sc = &self.scroll[page];
        let since = self.time - self.scrolled_at;
        if sc.max > 0.5 && since < 1.2 {
            let a = if since < 0.7 { 1.0 } else { 1.0 - (since - 0.7) / 0.5 };
            let view = self.size[1] - 99.0 - 20.0;
            let total = view + sc.max;
            let len = (view * view / total).max(36.0);
            let y = 20.0 + (view - len) * (sc.value / sc.max).clamp(0.0, 1.0);
            p.rect(Layer::Overlay, [self.size[0] - 7.0, y, 3.0, len], [1.5; 4], [1.0, 1.0, 1.0, 0.35 * a]);
        }
        if self.focus_visible {
            if let Some(f) = self.focus {
                if let Some((_, r)) = p.hits.iter().rev().find(|(h, _)| *h == f) {
                    let r = [r[0] - 3.0, r[1] - 3.0, r[2] + 6.0, r[3] + 6.0];
                    let radius = (r[3] * 0.5).min(16.0);
                    p.ring(Layer::Overlay, r, radius, 2.0, self.pal.tint);
                }
            }
        }
        // the title bar's window buttons, above everything
        self.draw_window_buttons(&mut p);
        self.hits = p.hits;
        // a menu's rows glide under a still pointer when the wheel scrolls them: what it is over follows the rows
        if self.menu.as_ref().is_some_and(|m| !m.closing) && self.down.is_none() {
            self.hover = self.hit_at(self.pointer);
        }
        for src in std::mem::take(&mut p.wanted) {
            self.send(Command::Icon(src));
        }
        self.images = images;
        scene
    }

    fn modal(&self) -> bool {
        self.sheet.is_some() || self.menu.as_ref().is_some_and(|m| !m.closing)
    }

    fn hit_at(&self, pt: [f32; 2]) -> Option<Hit> {
        self.hits.iter().rev().find(|(_, r)| inside(*r, pt)).map(|(h, _)| *h)
    }

    pub fn pointer_move(&mut self, pt: [f32; 2]) {
        self.pointer = pt;
        if self.bar_drag {
            self.tabbar.drag(bar::local_x(self.size[0], self.size[1], pt));
            return;
        }
        if self.slider_drag {
            self.slide_memory(pt[0] - self.slider_grab);
            return;
        }
        if let Some((h, x0, k0, moved)) = self.switch_drag {
            let dx = pt[0] - x0;
            if moved || dx.abs() > 3.0 {
                self.switch_drag = Some((h, x0, k0, true));
                self.switch_knob = (k0 + dx / style::switch::TRAVEL).clamp(0.0, 1.0);
            }
            return;
        }
        self.hover = self.hit_at(pt);
    }

    pub fn pointer_down(&mut self, pt: [f32; 2]) {
        self.pointer = pt;
        self.focus_visible = false;
        let hit = self.hit_at(pt);
        if let Some(f) = &self.field {
            if hit != Some(f.hit) && hit != Some(Hit::SheetField) {
                // clicking elsewhere ends editing without committing unless it is a sheet button
                if !matches!(hit, Some(Hit::SheetButton(_)) | Some(Hit::SheetCard)) {
                    self.field = None;
                }
            }
        }
        if !self.modal() {
            if self.bar_m() > 0.5 {
                // the minimized bar: a tap on its circle opens it again (the accessory goes back above it)
                if inside(bar::circle(self.size[0], self.size[1]), pt) {
                    self.bar_min = false;
                    return;
                }
            } else if let Some(x) = bar::contains(self.size[0], self.size[1], pt) {
                self.tabbar.press(x);
                self.bar_drag = true;
                return;
            }
        }
        // a slider is dragged by its knob only (UISlider): a press elsewhere on its track does nothing
        let hit = if hit == Some(Hit::MemorySlider) && (pt[0] - self.slider_knob_pt[0]).abs() > style::slider::KNOB[0] * 0.5 + 10.0 { None } else { hit };
        self.down = hit;
        self.window_press(hit);
        if let Some(h) = hit.filter(|h| Self::is_flex(*h)) {
            // UIFlexInteraction (the Edit capsule): grow, glow, highlight
            use style::spring as sp;
            self.schedule(Key::Press(h), 0.0, sp::FLEX_PRESS_DELAY, 1.0, sp::FLEX_PRESS, 0.0);
            self.anims.insert(Key::FlexGlow(h), crate::motion::Spring::new(0.0, sp::FLEX_GLOW_IN.0, sp::FLEX_GLOW_IN.1));
            self.schedule(Key::FlexGlow(h), 0.0, sp::FLEX_GLOW_DELAY, 1.0, sp::FLEX_GLOW_IN, 0.0);
            self.anims.insert(Key::FlexSpread(h), crate::motion::Spring::new(0.0, sp::FLEX_SPREAD.0, sp::FLEX_SPREAD.1));
            self.flex_hl = Some((h, self.time, None));
            return;
        }
        if let Some(h) = hit {
            // the lift starts from rest (a new spring would otherwise start at its target and the knob jump up) ~40 ms
            // after the touch is handled, as UIKit's lens does (iOS lab rL3: 27–53 ms, mean 40)
            use style::spring as sp;
            self.schedule(Key::Press(h), 0.0, sp::LENS_LIFT_DELAY, 1.0, sp::LENS_LIFT, sp::LENS_LIFT_V0);
            self.lifts.insert(h, (self.time, false));
            if h == Hit::MemorySlider {
                // the knob keeps its offset from the finger (it does not jump under it)
                self.slider_grab = pt[0] - self.slider_knob_pt[0];
                self.slider_drag = true;
                self.slide_memory(pt[0] - self.slider_grab);
            }
            if Self::is_switch(h) {
                let on = self.switch_value(h);
                self.switch_drag = Some((h, pt[0], on as u8 as f32, false));
                self.switch_knob = on as u8 as f32;
                self.jelly = crate::motion::Filter2::default();
                self.jelly_prev = None;
            }
        }
    }

    /// Rows whose trailing pop-up button is what a press highlights (iOS plain pop-up UIButton: its title and
    /// chevrons brighten 20 % toward white while pressed — no cell highlight — and fade back over 0.25 s).
    pub fn is_popup_row(h: Hit) -> bool {
        matches!(
            h,
            Hit::GraphicsRow
                | Hit::AfterLaunchRow
                | Hit::AppearanceRow
                | Hit::JavaRow
                | Hit::PriorityRow
                | Hit::ResolutionRow
                | Hit::MenuKeyRow
                | Hit::AccentRow
        )
    }

    /// A pop-up row's highlight now (0…1): 1 while `held`, then 1 → 0 over 0.25 s easeInEaseOut after the release.
    pub fn popup_highlight(&self, h: Hit, held: bool) -> f32 {
        if held {
            return 1.0;
        }
        match self.popup_release {
            Some((hh, at)) if hh == h => 1.0 - crate::motion::ease_in_out(((self.time - at) / 0.25).clamp(0.0, 1.0)),
            _ => 0.0,
        }
    }

    /// Buttons pressed the way iOS presses the home screen's Edit capsule (UIFlexInteraction).
    pub fn is_flex(h: Hit) -> bool {
        matches!(h, Hit::VersionCapsule)
    }

    /// The flex button's highlight amount now (0…1): on 130 ms into a held press, faded out easeInEaseOut over 0.3 s
    /// after it ends.
    pub fn highlight(&self, h: Hit) -> f32 {
        use style::spring as sp;
        let Some((hh, down, up)) = self.flex_hl else { return 0.0 };
        if hh != h {
            return 0.0;
        }
        let on_at = down + sp::HIGHLIGHT_DELAY;
        match up {
            None => (self.time >= on_at) as u8 as f32,
            Some(u) => {
                // a click shorter than the delay is highlighted from its release
                let from = u.max(on_at.min(u));
                let t = ((self.time - from) / sp::HIGHLIGHT_FADE).clamp(0.0, 1.0);
                1.0 - crate::motion::ease_in_out(t)
            }
        }
    }

    pub fn is_switch(h: Hit) -> bool {
        matches!(
            h,
            Hit::PerfSwitch
                | Hit::GpuSwitch
                | Hit::GlassSwitch
                | Hit::BetaSwitch
                | Hit::TranslateSwitch
                | Hit::KnivesSwitch
                | Hit::DiscordSwitch
                | Hit::ReduceSwitch
                | Hit::FullscreenSwitch
                | Hit::ModSwitch(_)
        )
    }

    pub fn switch_value(&self, h: Hit) -> bool {
        match h {
            Hit::PerfSwitch => self.snap.settings.perf_pack,
            Hit::GpuSwitch => self.snap.settings.gpu_high_performance,
            Hit::GlassSwitch => self.snap.settings.glass,
            Hit::BetaSwitch => self.snap.settings.mod_betas,
            Hit::TranslateSwitch => self.snap.settings.translate,
            Hit::KnivesSwitch => self.snap.knives.enabled,
            Hit::DiscordSwitch => self.snap.settings.discord,
            Hit::ReduceSwitch => self.snap.settings.reduce_transparency,
            Hit::FullscreenSwitch => self.snap.settings.fullscreen_check,
            Hit::ModSwitch(i) => self.snap.mods.get(i as usize).is_some_and(|m| m.enabled),
            _ => false,
        }
    }

    pub fn pointer_up(&mut self, pt: [f32; 2]) {
        self.pointer = pt;
        if self.bar_drag {
            self.bar_drag = false;
            let before = self.tabbar.selected;
            let after = self.tabbar.release();
            if before != after {
                self.menu = None;
                self.anims.remove(&Key::MenuMorph);
            }
            return;
        }
        if self.slider_drag {
            self.slider_drag = false;
            // the knob glides from where it was let go to the snapped value
            self.anims.insert(Key::SliderPos, crate::motion::Spring::new(self.slider_t, 0.3, 1.0));
            let over = self.slider_over;
            self.slider_over = 0.0;
            self.anims.remove(&Key::SliderOver);
            self.anim_from(Key::SliderOver, over, 0.0, style::slider::RETURN);
            if let Some(mb) = self.memory_drag.take() {
                let mut s = self.snap.settings.clone();
                s.memory_mb = mb;
                self.snap.settings.memory_mb = mb;
                self.send(Command::SetSettings(s));
            }
        }
        let down = self.down.take();
        if let Some(h) = down.filter(|h| Self::is_popup_row(*h)) {
            self.popup_release = Some((h, self.time));
        }
        if let Some(h) = down.filter(|h| Self::is_flex(*h)) {
            use style::spring as sp;
            self.schedule(Key::Press(h), 0.0, 0.0, 0.0, sp::FLEX_RELEASE, 0.0);
            self.schedule(Key::FlexSpread(h), 0.0, sp::FLEX_SPREAD_DELAY, 1.0, sp::FLEX_SPREAD, 0.0);
            if let Some(hl) = &mut self.flex_hl {
                hl.2 = Some(self.time);
            }
            if self.hit_at(pt) == Some(h) {
                self.click(h);
            }
            return;
        }
        if let Some(h) = down {
            if let Some(l) = self.lifts.get_mut(&h) {
                l.1 = true;
            }
            if let Some((sh, _, _, moved)) = self.switch_drag.take() {
                if moved {
                    // a drag: the value is the side the knob was let go on
                    let want = self.switch_knob > 0.5;
                    // the knob continues from where it was dropped, at rest, toward the side it was let go on (its old
                    // target would pull it the wrong way for a frame before the redraw retargets it)
                    if let Some(s) = self.anims.get_mut(&Key::Switch(sh)) {
                        s.x = self.switch_knob;
                        s.v = 0.0;
                        s.target = want as u8 as f32;
                    }
                    if want != self.switch_value(sh) {
                        self.click(sh);
                    }
                    return;
                }
            }
            if self.hit_at(pt) == Some(h) {
                self.click(h);
            }
        }
    }

    /// A mouse wheel turned by `lines` notches: a row each in an open menu (it comes to rest on whole rows), 48 pt on a
    /// page.
    pub fn wheel_lines(&mut self, lines: f32) {
        if self.menu.as_ref().is_some_and(|m| !m.closing) {
            self.wheel(lines * MENU_ROW);
        } else {
            self.wheel(lines * WHEEL_LINE);
        }
    }

    /// Scroll by `dy` pt (a touchpad's pixels, or the wheel's notches turned into points): the open menu's rows, or
    /// the page. Either glides there (advance).
    pub fn wheel(&mut self, dy: f32) {
        let now = self.time;
        if let Some(m) = self.menu.as_mut().filter(|m| !m.closing) {
            m.scroll_to = (m.scroll_to - dy).clamp(0.0, m.scroll_max);
            m.scrolled_at = now;
            return;
        }
        if self.modal() {
            return;
        }
        let page = self.page();
        let sc = &mut self.scroll[page];
        let before = sc.target;
        sc.target = (sc.target - dy).clamp(0.0, sc.max);
        let moved = sc.target - before;
        let at_top = sc.target <= 0.5;
        self.scrolled_at = self.time;
        // Music's tab bar (read rT1): scrolling down minimizes it and the accessory slides into its row; scrolling up
        // brings both back
        if page == 1 {
            if moved > 0.5 {
                self.bar_min = true;
                self.cats_min = true;
            } else if moved < -0.5 || at_top {
                self.bar_min = false;
                self.cats_min = false;
            }
        }
    }

    /// How far the tab bar is minimized right now (0..1).
    pub fn bar_m(&self) -> f32 {
        self.anims.get(&Key::BarMin).map_or(0.0, |s| s.x).clamp(0.0, 1.0)
    }

    /// Keyboard: returns true when the key was used.
    pub fn key(&mut self, key: &winit::keyboard::Key, ctrl: bool) -> bool {
        use winit::keyboard::{Key as K, NamedKey as N};
        // the Mods page's search field: Enter searches at once, Escape leaves the field
        if self.field.as_ref().is_some_and(|f| f.hit == Hit::ModSearch) {
            match key {
                K::Named(N::Enter) => {
                    if self.mods.tab == mods::Tab::Explore {
                        let c = self.mods.search();
                        self.send(c);
                    }
                    return true;
                }
                K::Named(N::Escape) => {
                    self.field = None;
                    self.preedit.clear();
                    return true;
                }
                _ => {}
            }
        }
        if let Some(f) = &mut self.field {
            match key {
                K::Named(N::Backspace) => {
                    if f.caret > 0 {
                        let i = f.text[..f.caret].char_indices().last().map_or(0, |(i, _)| i);
                        f.text.replace_range(i..f.caret, "");
                        f.caret = i;
                    }
                }
                K::Named(N::Delete) => {
                    if f.caret < f.text.len() {
                        let n = f.text[f.caret..].chars().next().map_or(0, char::len_utf8);
                        f.text.replace_range(f.caret..f.caret + n, "");
                    }
                }
                K::Named(N::ArrowLeft) => f.caret = f.text[..f.caret].char_indices().last().map_or(0, |(i, _)| i),
                K::Named(N::ArrowRight) => f.caret = (f.caret + f.text[f.caret..].chars().next().map_or(0, char::len_utf8)).min(f.text.len()),
                K::Named(N::Home) => f.caret = 0,
                K::Named(N::End) => f.caret = f.text.len(),
                K::Named(N::Enter) => self.submit_sheet(),
                K::Named(N::Escape) => self.close_sheet(),
                K::Character(c) if ctrl && c.as_str().eq_ignore_ascii_case("v") => {
                    if let Some(t) = crate::platform::clipboard_text() {
                        let t: String = t.chars().filter(|c| !c.is_control()).collect();
                        f.text.insert_str(f.caret, &t);
                        f.caret += t.len();
                    }
                }
                _ => return false,
            }
            if let Some(f) = &mut self.field {
                f.error = None;
            }
            return true;
        }
        match key {
            K::Named(N::Tab) => {
                let order: Vec<Hit> = self.focusable();
                if !order.is_empty() {
                    let i = self.focus.and_then(|f| order.iter().position(|h| *h == f));
                    let n = order.len();
                    let next = match (i, self.shift) {
                        (None, false) => 0,
                        (None, true) => n - 1,
                        (Some(i), false) => (i + 1) % n,
                        (Some(i), true) => (i + n - 1) % n,
                    };
                    self.focus = Some(order[next]);
                    self.focus_visible = true;
                }
                true
            }
            K::Named(N::Enter) | K::Named(N::Space) if self.focus_visible => {
                if let Some(h) = self.focus {
                    self.click(h);
                }
                true
            }
            K::Named(N::ArrowLeft) | K::Named(N::ArrowRight) if self.focus_visible && self.focus == Some(Hit::MemorySlider) => {
                let step: i64 = if matches!(key, K::Named(N::ArrowRight)) { 512 } else { -512 };
                let max = self.snap.max_memory_mb.max(2048) as i64;
                let mb = (self.snap.settings.memory_mb as i64 + step).clamp(1024, max) as u32;
                let mut s = self.snap.settings.clone();
                s.memory_mb = mb;
                self.snap.settings.memory_mb = mb;
                self.send(Command::SetSettings(s));
                true
            }
            K::Named(N::Escape) => {
                if self.menu.is_some() {
                    self.close_menu();
                } else if self.sheet.is_some() {
                    self.close_sheet();
                } else {
                    return false;
                }
                true
            }
            _ => false,
        }
    }

    /// A file dropped on the window (several arrive one after another; they are installed together).
    pub fn file_dropped(&mut self, path: std::path::PathBuf) {
        self.drop_hover = false;
        self.drop_batch.push(path);
    }

    /// Where the focused text field's caret is (pt), for the input method's candidate window.
    pub fn ime_rect(&self) -> Option<[f32; 4]> {
        let f = self.field.as_ref()?;
        let (_, r) = self.hits.iter().rev().find(|(h, _)| *h == f.hit)?;
        Some([r[0] + 12.0, r[1], r[2].min(200.0), r[3]])
    }

    pub fn text_input(&mut self, s: &str) {
        if let Some(f) = &mut self.field {
            for ch in s.chars().filter(|c| !c.is_control()) {
                if f.text.chars().count() >= 400 {
                    break;
                }
                f.text.insert(f.caret, ch);
                f.caret += ch.len_utf8();
            }
            f.error = None;
        }
    }

    fn slide_memory(&mut self, x: f32) {
        let Some((_, r)) = self.hits.iter().rev().find(|(h, _)| *h == Hit::MemorySlider) else { return };
        // the hit rect is the track grown by 4 pt each side
        let r = [r[0] + 4.0, r[1], r[2] - 8.0, r[3]];
        let knob = style::slider::KNOB[0];
        let raw = (x - r[0] - knob * 0.5) / (r[2] - knob);
        let t = raw.clamp(0.0, 1.0);
        // past an end the thumb follows a stiff rubber band (UIScrollView's curve, c 0.55, over 5.2 pt: iOS lab rL4)
        let past = (raw - t) * (r[2] - knob);
        let dim = style::slider::RUBBER_DIM;
        self.slider_over = past.signum() * (1.0 - 1.0 / (past.abs() * 0.55 / dim + 1.0)) * dim;
        self.slider_t = t;
        let max = self.snap.max_memory_mb.max(2048);
        let mb = 1024.0 + t * (max as f32 - 1024.0);
        // snap to 512 MB steps, as the old launcher's players are used to
        let mb = ((mb / 512.0).round() * 512.0).clamp(1024.0, max as f32) as u32;
        self.memory_drag = Some(mb);
    }

    pub fn close_menu(&mut self) {
        let now = self.time;
        if let Some(m) = &mut self.menu {
            if m.closing {
                return;
            }
            m.closing = true;
            m.closed_at = now;
            let t_open = now - m.opened_at;
            use style::spring as sp;
            // main progress: exactly a spring of response 0.49, damping 0.80 on iOS's frame clock (dips to −0.015)
            self.schedule(Key::MenuMorph, 1.0, 0.0, 0.0, sp::MENU_CLOSE, 0.0);
            // the menu's centre y carries on from the opening curve where it is (value and speed); 5.2 ms in it leaves,
            // pushed away from the trigger first
            let (q, dq) = crate::motion::sample_curve(&sp::MENU_Y_OPEN, t_open);
            let mut y = crate::motion::Spring::new(q, sp::MENU_Y_CLOSE.0, sp::MENU_Y_CLOSE.1);
            y.v = dq;
            self.anims.insert(Key::MenuY, y);
            self.schedule(Key::MenuY, q, sp::MENU_Y_CLOSE_DELAY, 0.0, sp::MENU_Y_CLOSE, sp::MENU_Y_CLOSE_V0);
            // the trigger's centre, picked up on the menu's top edge: x 1.5 ms in, y 3.7 ms in
            self.schedule(Key::MenuBtnX, 1.0, 0.0015, 0.0, sp::MENU_BTN_X_CLOSE, 0.0);
            self.anims.insert(Key::MenuBtnY, crate::motion::Spring::new(1.0, sp::MENU_BTN_Y_CLOSE.0, sp::MENU_BTN_Y_CLOSE.1));
            self.schedule(Key::MenuBtnY, 1.0, 0.0037, 0.0, sp::MENU_BTN_Y_CLOSE, 0.0);
            // smooth-union radius: toward 20.6 at once, back to 0 62 ms in
            self.schedule(Key::MenuSmooth, 0.0, 0.0, sp::MENU_SMOOTH_PEAK, sp::MENU_SMOOTH_RISE, 0.0);
            if let Some(s) = self.anims.get_mut(&Key::MenuSmooth) {
                s.schedule(sp::MENU_SMOOTH_FALL_AT, 0.0, sp::MENU_SMOOTH_FALL.0, sp::MENU_SMOOTH_FALL.1, 0.0);
            }
        }
    }

    pub fn close_sheet(&mut self) {
        if let Some(s) = &mut self.sheet {
            if matches!(s.kind, SheetKind::Login { .. }) {
                self.commands.push(Command::CancelLogin);
            }
            s.closing = true;
            self.field = None;
            self.anim(Key::SheetIn, 0.0, style::spring::SHEET);
            self.anim(Key::SheetDim, 0.0, style::spring::SHEET_DIM);
        }
    }

    pub fn open_sheet(&mut self, kind: SheetKind) {
        self.field = match &kind {
            SheetKind::Offline | SheetKind::ProfileName => Some(Field { hit: Hit::SheetField, text: String::new(), caret: 0, error: None }),
            SheetKind::JvmArgs => {
                let t = self.snap.settings.jvm_args.clone();
                Some(Field { hit: Hit::SheetField, caret: t.len(), text: t, error: None })
            }
            SheetKind::JavaPath => {
                let t = match &self.snap.settings.java {
                    crate::core::JavaChoice::Custom(p) => p.display().to_string(),
                    crate::core::JavaChoice::Auto => String::new(),
                };
                Some(Field { hit: Hit::SheetField, caret: t.len(), text: t, error: None })
            }
            _ => None,
        };
        self.anims.remove(&Key::SheetIn);
        self.anims.remove(&Key::SheetDim);
        self.anim_from(Key::SheetIn, 0.0, 1.0, style::spring::SHEET);
        self.anim_from(Key::SheetDim, 0.0, 1.0, style::spring::SHEET_DIM);
        self.sheet = Some(Sheet { kind, closing: false });
    }

    #[allow(clippy::too_many_arguments)]
    #[allow(clippy::too_many_arguments)]
    fn open_menu(
        &mut self,
        kind: MenuKind,
        anchor: [f32; 4],
        items: Vec<String>,
        selected: Option<usize>,
        up: bool,
        glass_trigger: bool,
        trigger: Option<TriggerContent>,
        trigger_hit: Option<Hit>,
    ) {
        for k in [
            Key::MenuMorph,
            Key::MenuY,
            Key::MenuR,
            Key::MenuBtnW,
            Key::MenuBtnX,
            Key::MenuBtnY,
            Key::MenuSmooth,
            Key::MenuBtnS,
            Key::MenuHover,
            Key::MenuHoverOn,
        ] {
            self.anims.remove(&k);
        }
        use style::spring as sp;
        // main progress p: open [damping 0.75, response 0.334] (peaks 1.028)
        self.schedule(Key::MenuMorph, 0.0, 0.0, 1.0, sp::MENU_OPEN, 0.0);
        // menu centre y: the measured curve (MENU_Y_OPEN, read in draw_menu), not a spring
        // corner R, trigger width and trigger x (style::spring, "opening"); x left 18.9 ms before the progress
        self.schedule(Key::MenuR, sp::MENU_R_OPEN_FROM, sp::MENU_R_OPEN_DELAY, 32.0, sp::MENU_R_OPEN, 0.0);
        self.schedule(Key::MenuBtnW, 0.0, sp::MENU_BTN_W_OPEN_DELAY, 1.0, sp::MENU_BTN_W_OPEN, 0.0);
        self.schedule(Key::MenuBtnX, 0.0, 0.0, 1.0, sp::MENU_BTN_X_OPEN, 0.0);
        if let Some(s) = self.anims.get_mut(&Key::MenuBtnX) {
            for _ in 0..(sp::MENU_BTN_X_OPEN_LEAD / crate::motion::STEP).round() as u32 {
                s.step(crate::motion::STEP);
            }
        }
        // the trigger shape's scale: from its press scale (a flex capsule held down) to 0.25, 11 ms after the progress
        let press = if glass_trigger { self.val(Key::Press(Hit::VersionCapsule), 0.0) } else { 0.0 };
        let ps = 1.0 + sp::FLEX_GROW / anchor[2].max(1.0) * press;
        self.anims.insert(Key::MenuBtnS, crate::motion::Spring::new(ps, sp::MENU_BTN_SCALE_OPEN.0, sp::MENU_BTN_SCALE_OPEN.1));
        self.schedule(Key::MenuBtnS, ps, sp::MENU_BTN_SCALE_OPEN_DELAY, 0.25, sp::MENU_BTN_SCALE_OPEN, 0.0);
        // smooth-union radius: 20 from the start, sent back to 0 148 ms in
        self.anims.insert(Key::MenuSmooth, crate::motion::Spring::new(20.0, sp::MENU_SMOOTH_FALL.0, sp::MENU_SMOOTH_FALL.1));
        self.schedule(Key::MenuSmooth, 20.0, sp::MENU_SMOOTH_FALL_OPEN_AT, 0.0, sp::MENU_SMOOTH_FALL, 0.0);
        // open with the selected row in view (the version picker's in the middle of its five, on a row boundary)
        let lead = if kind == MenuKind::Version { (VERSION_MENU_ROWS - 1.0) * 0.5 * MENU_ROW } else { 120.0 };
        let scroll = selected.map_or(0.0, |i| (i as f32 * MENU_ROW - lead).max(0.0));
        let now = self.time;
        self.menu = Some(Menu {
            kind,
            anchor,
            items,
            selected,
            closing: false,
            up,
            scroll,
            scroll_to: scroll,
            scroll_max: f32::MAX,
            scrolled_at: now,
            opened_at: now,
            closed_at: now,
            glass_trigger,
            trigger,
            trigger_hit,
            force_w: None,
        });
    }

    /// What Tab moves through, in drawing order: inside an open sheet or menu only its own controls.
    fn focusable(&self) -> Vec<Hit> {
        let modal_sheet = self.sheet.as_ref().is_some_and(|s| !s.closing);
        let modal_menu = self.menu.as_ref().is_some_and(|m| !m.closing);
        let mut out = Vec::new();
        for (h, _) in &self.hits {
            let ok = match h {
                Hit::MenuScrim | Hit::SheetScrim | Hit::MenuCard | Hit::SheetCard => false,
                Hit::SheetButton(_) | Hit::SheetField => modal_sheet,
                Hit::MenuItem(_) => modal_menu,
                _ => !modal_sheet && !modal_menu,
            };
            if ok && !out.contains(h) {
                out.push(*h);
            }
        }
        out
    }

    pub fn set_shift(&mut self, shift: bool) {
        self.shift = shift;
    }

    fn anchor_of(&self, h: Hit) -> [f32; 4] {
        self.hits.iter().rev().find(|(x, _)| *x == h).map_or([0.0; 4], |(_, r)| *r)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn step(ui: &mut Ui, frames: u32) {
        for _ in 0..frames {
            ui.advance(1.0 / 120.0);
        }
    }

    fn scroll(ui: &Ui) -> f32 {
        ui.menu.as_ref().map_or(f32::NAN, |m| m.scroll)
    }

    /// The version picker's menu: a wheel notch moves it a row and it glides there (no jump); a touchpad's points
    /// move it freely and, once they stop, it settles on the nearest row; it never goes past either end.
    #[test]
    fn version_menu_scrolls_by_rows_and_rests_on_them() {
        let mut ui = Ui::new(0);
        let items: Vec<String> = (0..16).map(|i| format!("1.{i}")).collect();
        ui.open_menu(MenuKind::Version, [200.0, 600.0, 160.0, 48.0], items, Some(0), true, true, None, Some(Hit::VersionCapsule));
        // what draw_menu works out: five rows show, the other eleven scroll
        if let Some(m) = &mut ui.menu {
            m.scroll_max = 11.0 * MENU_ROW;
        }
        assert_eq!(scroll(&ui), 0.0, "opens with the selected first row in view");
        ui.wheel_lines(-3.0);
        step(&mut ui, 1);
        let s = scroll(&ui);
        assert!(s > 0.0 && s < 3.0 * MENU_ROW, "glides, does not jump: {s}");
        step(&mut ui, 120);
        assert!((scroll(&ui) - 3.0 * MENU_ROW).abs() < 0.01, "three notches, three rows: {}", scroll(&ui));
        // a touchpad: 40 pt, then nothing — 40 pt past row 3 is nearest row 4
        ui.wheel(-40.0);
        step(&mut ui, 120);
        assert!((scroll(&ui) - 4.0 * MENU_ROW).abs() < 0.01, "rests on a row: {}", scroll(&ui));
        ui.wheel_lines(-50.0);
        step(&mut ui, 240);
        assert!((scroll(&ui) - 11.0 * MENU_ROW).abs() < 0.01, "stops at the last row: {}", scroll(&ui));
        ui.wheel_lines(50.0);
        step(&mut ui, 240);
        assert!(scroll(&ui).abs() < 0.01, "and at the first: {}", scroll(&ui));
    }
}
