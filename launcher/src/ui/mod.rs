//! The UI: input → state → one `Scene` per frame. Retained state (springs, scroll, menus, sheets) lives in `Ui`;
//! everything else is rebuilt every frame from the core's latest `Snapshot`, so the screen never disagrees with it.
//! Hit regions are recorded while drawing and used for the next input event.

mod alert;
pub mod backdrop;
pub mod bar;
mod chrome;
pub mod flex;
pub mod icons;
pub mod images;
pub mod mods;
pub mod news_view;
mod pages;
pub mod skin;
pub mod stack;
pub mod style;
pub mod world;

use crate::core::{Command, Event, LoginEvent, Snapshot};
use crate::motion::Spring;
use crate::render::text::Fonts;
use crate::scene::{Align, RectGpu, Scene, SpriteGpu, Text, Weight};
use crate::tabbar::TabBar;
use icons::{Icon, IconAtlas};
use std::collections::HashMap;

/// What a luma-following glass is known by from frame to frame (its look and face carry over).
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum LookKey {
    Hit(Hit),
    TabBar,
    TitleBar,
}

/// One luma-following glass: its look by iOS's hysteresis and its face on springs (crate::glass::Face).
pub struct LookState {
    light: bool,
    /// a luma sample has been seen (the first one is taken at once, not animated to)
    sampled: bool,
    last_target: [f32; crate::glass::Face::N],
    /// targets waiting out the ~80 ms iOS takes to react to a new backdrop
    pending: std::collections::VecDeque<(f32, [f32; crate::glass::Face::N])>,
    springs: [Spring; crate::glass::Face::N],
    seen: f32,
}

impl LookState {
    fn busy(&self) -> bool {
        !self.pending.is_empty() || self.springs.iter().any(|s| !s.settled(1e-4))
    }
}

/// The face of a luma-following glass moves ~80 ms after its backdrop changed (rA5); the readback itself is a frame or
/// two late, so the wait here is a little shorter.
const LOOK_DELAY: f32 = 0.065;
/// …on a critically damped 0.5 s spring (rA5: response 0.50, damping 1.0, rms 0.003 over the flip)
const LOOK_SPRING: (f32, f32) = (0.5, 1.0);

/// Everything that can be pressed.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum Hit {
    Play,
    /// 最近更新: the widget stack on 開始遊戲 (ui/stack.rs), dragged or wheeled through; a tap opens it full screen
    NewsStack,
    /// 最近更新 opened full screen (ui/news_view.rs): the page itself, and its close button
    NewsView,
    NewsClose,
    Stop,
    VersionCapsule,
    /// the background picker (scene / time of day), bottom right of 開始遊戲
    BackdropCapsule,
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
    /// 帳號: an account on the vertical account bar (opens it and plays with it), the bar's own glass, its 新增帳號
    AccountRow(u16),
    AccountBar,
    AccountAdd,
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
    /// 連機: join the address on the clipboard, type one, host a world (its index in the world list), all worlds,
    /// join a LAN world
    ConnectClip,
    ConnectType,
    ConnectHost(u16),
    ConnectAllWorlds,
    ConnectLan(u16),
    /// 設定 → 關於 → 注意事項
    TipsRow,
    /// the update card on 開始遊戲 (switch to the newer version) and its close button
    PromoCard,
    PromoClose,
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
    /// 帳號 → 外觀: load a whole skin file into the editor
    SkinPick,
    CapeRow,
    MoveSettingsRow,
    /// the 3D skin's card (dragged to turn it, a tap picks the part under it)
    SkinView,
    /// the editor: a part (its segment), pick a picture, paste onto the outer layer, show the outer layer, how to paste,
    /// clear the part's outer layer, the arms, undo, back to the account's skin, save as PNG, put it on the account
    SkinPart(u8),
    /// the glass button over the model that turns it back to rest (shown once it is turned away)
    SkinHome,
    SkinPicture,
    SkinOuterSwitch,
    SkinShowOuter,
    SkinPasteRow,
    SkinClearOuter,
    SkinArmsRow,
    SkinUndo,
    SkinReset,
    SkinSave,
    SkinUpload,
}

/// Keys of retained springs.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum Key {
    /// 最近更新 opened: 0 in its widget, 1 full screen, and its corner's own progress (ui/news_view.rs)
    NewsZoom,
    NewsCorner,
    /// the tab bar's minimize amount (0 expanded, 1 minimized) and the bottom accessory's presence
    BarMin,
    /// explore's categories: 0 tiles (B), 1 icon row (C)
    CatsMin,
    Accessory,
    Press(Hit),
    /// an alert action's pressed dim (UIAlertController: its fill to 0.4)
    AlertDim(u8),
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
    MenuHover,
    MenuHoverOn,
    SheetIn,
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
    /// the update card on 開始遊戲 (0 gone … 1 shown)
    Promo,
    /// the 3D skin's chosen part lit up after it was picked or changed (1 → 0)
    SkinFlash,
    /// the 3D skin's "back to rest" button (0 hidden … 1 shown)
    SkinHome,
    /// 帳號's vertical account bar: 0 avatars only … 1 grown out with the names (the pointer is over it)
    AccountBar,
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
    /// drawing into the modal layer (`begin_modal`)
    pub modal: bool,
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
    /// The scene being drawn into: the page's, or once `begin_modal` was called, the modal layer's.
    pub fn sc(&mut self) -> &mut Scene {
        if self.modal {
            self.scene.modal.get_or_insert_with(Default::default)
        } else {
            &mut *self.scene
        }
    }

    /// From here on everything is drawn over the finished page (menus, sheets, alerts): their glass sees the page,
    /// its text included, and anything on their Content layer (the dimming) lies between the two.
    pub fn begin_modal(&mut self) {
        self.modal = true;
        self.sc();
    }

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
            Layer::Content => self.sc().content_sprites.push(g),
            Layer::Top => self.sc().top_sprites.push(g),
            Layer::Overlay => self.sc().overlay_sprites.push(g),
            Layer::Group(i) => {
                if let Some(gr) = self.sc().groups.get_mut(i as usize) {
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
            Layer::Content => self.sc().content_sprites.push(g),
            Layer::Top => self.sc().top_sprites.push(g),
            Layer::Overlay => self.sc().overlay_sprites.push(g),
            Layer::Group(i) => {
                if let Some(gr) = self.sc().groups.get_mut(i as usize) {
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
        if let Some(b) = self.sc().frost.iter_mut().find(|b| (b[1] >= b[0]) == top) {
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
        if self.sc().frost.len() < 2 {
            self.sc().frost.push([solid, fade, opacity, dim]);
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

    /// A soft shadow: the rounded rectangle blurred by a Gaussian of `sigma` pt (CALayer's shadowRadius), in `color`.
    pub fn shadow(&mut self, layer: Layer, r: [f32; 4], radius: f32, sigma: f32, color: [f32; 4]) {
        if color[3] <= 0.0005 || r[2] <= 0.0 || r[3] <= 0.0 {
            return;
        }
        let s = self.scale;
        let g = RectGpu {
            rect: [(r[0] + r[2] * 0.5) * s, (r[1] + r[3] * 0.5) * s, r[2] * 0.5, r[3] * 0.5],
            radii: [radius; 4],
            color,
            extra: [1.0, -sigma.max(0.05), 0.0, 0.0],
        };
        self.push_rect(layer, g);
    }

    /// An inner shadow (a lens's innerShadowView): inside the rounded rectangle, the region outside it moved down by `dy`
    /// pt and blurred by a Gaussian of `sigma` pt, in `color` — dark along the top edge.
    pub fn inner_shadow(&mut self, layer: Layer, r: [f32; 4], radius: f32, dy: f32, sigma: f32, color: [f32; 4]) {
        if color[3] <= 0.0005 || r[2] <= 0.0 || r[3] <= 0.0 {
            return;
        }
        let s = self.scale;
        let g = RectGpu {
            rect: [(r[0] + r[2] * 0.5) * s, (r[1] + r[3] * 0.5) * s, r[2] * 0.5, r[3] * 0.5],
            radii: [radius, dy, sigma.max(0.05), 0.0],
            color,
            extra: [1.0, 0.0, 0.0, 2.0],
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
        self.icon_in(layer, icon, centre, size, color, None);
    }

    /// `icon`, only its part inside `clip` (pt): a widget page sliding out of its clip takes its symbol with it.
    pub fn icon_clipped(&mut self, layer: Layer, icon: Icon, centre: [f32; 2], size: f32, color: [f32; 4], clip: [f32; 4]) {
        self.icon_in(layer, icon, centre, size, color, Some(clip));
    }

    fn icon_in(&mut self, layer: Layer, icon: Icon, centre: [f32; 2], size: f32, color: [f32; 4], clip: Option<[f32; 4]>) {
        if color[3] <= 0.0005 {
            return;
        }
        let s = self.scale;
        let e = self.atlas.get(icon, size * s);
        let px = e.size as f32;
        // icons in a morphing group move continuously (no pixel snapping)
        let (x, y) = (centre[0] * s - px * 0.5, centre[1] * s - px * 0.5);
        let (x, y) = if matches!(layer, Layer::Group(_)) { (x, y) } else { (x.round(), y.round()) };
        let mut g = SpriteGpu { rect: [x, y, px, px], uv: e.uv, color };
        if let Some(c) = clip {
            // the visible box in pixels, and the same share of the icon's cell in the atlas
            let (x0, y0) = (x.max(c[0] * s), y.max(c[1] * s));
            let (x1, y1) = ((x + px).min((c[0] + c[2]) * s), (y + px).min((c[1] + c[3]) * s));
            if x1 - x0 < 0.5 || y1 - y0 < 0.5 {
                return;
            }
            let (du, dv) = ((e.uv[2] - e.uv[0]) / px, (e.uv[3] - e.uv[1]) / px);
            g.rect = [x0, y0, x1 - x0, y1 - y0];
            g.uv = [e.uv[0] + du * (x0 - x), e.uv[1] + dv * (y0 - y), e.uv[0] + du * (x1 - x), e.uv[1] + dv * (y1 - y)];
        }
        match layer {
            Layer::Content => self.sc().content_sprites.push(g),
            Layer::Top => self.sc().top_sprites.push(g),
            Layer::Overlay => self.sc().overlay_sprites.push(g),
            Layer::Group(i) => {
                if let Some(gr) = self.sc().groups.get_mut(i as usize) {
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
            Layer::Content => self.sc().content_texts.push(t),
            Layer::Top => self.sc().top_texts.push(t),
            Layer::Overlay => self.sc().texts.push(t),
            Layer::Group(i) => {
                if let Some(gr) = self.sc().groups.get_mut(i as usize) {
                    gr.texts.push(t)
                }
            }
        }
    }

    fn push_rect(&mut self, layer: Layer, g: RectGpu) {
        match layer {
            Layer::Content => self.sc().content_rects.push(g),
            Layer::Top => self.sc().top_rects.push(g),
            Layer::Overlay => self.sc().overlay_rects.push(g),
            Layer::Group(i) => {
                if let Some(gr) = self.sc().groups.get_mut(i as usize) {
                    gr.rects.push(g)
                }
            }
        }
    }

    /// A new blur group: what is drawn into the returned layer is blurred by `blur` pt (Gaussian sigma) and faded to
    /// `opacity` as one layer, and stays inside `bounds` (x, y, w, h pt). Past MAX_GROUPS it falls back to the overlay.
    pub fn group(&mut self, blur: f32, opacity: f32, bounds: [f32; 4]) -> Layer {
        if self.sc().groups.len() >= crate::scene::MAX_GROUPS {
            return Layer::Overlay;
        }
        self.sc().groups.push(crate::scene::BlurGroup { blur: blur.max(0.0), opacity: opacity.clamp(0.0, 1.0), bounds, ..Default::default() });
        Layer::Group((self.sc().groups.len() - 1) as u8)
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

    /// A widget's rim light (a CHUISSolariumEffectView's CASDFKeyFillHighlightEffect through its vibrant matrix): a 1-pt
    /// band inside the rounded rectangle, lit where the edge faces the global light or away from it.
    pub fn rim(&mut self, layer: Layer, r: [f32; 4], radius: f32, amount: f32, color: [f32; 4]) {
        if amount <= 0.0005 || r[2] <= 0.0 || r[3] <= 0.0 {
            return;
        }
        crate::glass::global_light::mark_used();
        let gl = crate::glass::global_light::current();
        let s = self.scale;
        let g = RectGpu {
            rect: [(r[0] + r[2] * 0.5) * s, (r[1] + r[3] * 0.5) * s, r[2] * 0.5, r[3] * 0.5],
            radii: [radius, gl.angle.cos(), gl.angle.sin(), amount * gl.opacity.clamp(0.0, 1.0)],
            color,
            extra: [1.0, 0.0, 0.0, 3.0],
        };
        self.push_rect(layer, g);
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

/// The background panorama's turn: Minecraft's title screen turns 0.1° a tick, 2° a second (radians per second).
pub const BG_SPIN: f32 = 2.0 * std::f32::consts::PI / 180.0;

/// UIProgressView setProgress(animated:): CABasicAnimation of the fill, 0.35 s, linear (rK1 controls).
pub const PROGRESS_TWEEN: f32 = 0.35;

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
    /// that control's own box when last seen (a list row's value button, else its hit rectangle): `anchor` moves and
    /// resizes with it (its page scrolls while the menu closes; a pick changed what it shows)
    pub trigger_seen: Option<[f32; 4]>,
    /// the trigger shape's scale when it opened (the capsule's lift)
    pub press_scale: f32,
    /// test only (S1MP1E_OPEN=editmenu): the menu's width, to rebuild iOS's Edit menu geometry exactly
    pub force_w: Option<f32>,
}

/// A glass capsule pressed the iOS way (`flex`): where the touch began, the lights' press amount, LittleGlow following
/// the pointer and dissipating; kept after the release until the lights have faded.
#[derive(Clone, Debug)]
pub struct FlexPress {
    pub hit: Hit,
    /// what was pressed, when the touch began (window pt)
    pub rect: [f32; 4],
    pub spec: flex::Spec,
    /// where the touch began
    pub start: [f32; 2],
    /// LittleGlow's centre (window pt, as the page stood at the touch), on its tracking spring
    pub gx: crate::motion::Spring,
    pub gy: crate::motion::Spring,
    /// the lights' press amount (0 … 1)
    pub amount: crate::motion::Spring,
    /// LittleGlow's dissipation m (0 … 1): it grows ×(1 + m) and dims by m/2
    pub m: crate::motion::Spring,
    /// let go: LittleGlow's scale on its way to ×4 (the release time is in `released`)
    pub spread: crate::motion::Spring,
    /// let go: when, and LittleGlow's scale then
    pub released: Option<(f32, f32)>,
    /// LittleGlow's diameter (pt): 1.5 × the shorter side, 160 in a menu
    pub glow_d: f32,
    /// pressed inside an open menu (the menu variant)
    pub menu: bool,
    /// the finger's stretch and drift (kx, ky, drift x, drift y pt) as drawn: on the spec's tracking spring toward
    /// `updateFlex`'s target while held, back to none on its scale spring once let go — from wherever they are, as
    /// UIKit animates the whole transform (a stretch dropped at once made the release jump)
    pub stretch: [crate::motion::Spring; 4],
    /// the lift of a press that carries its own (the whole alert): 0 → 1 on the spec's tracking spring, back on its scale
    /// spring once let go (glass buttons keep theirs in `Key::Press`)
    pub lift: crate::motion::Spring,
}

impl FlexPress {
    fn new(hit: Hit, rect: [f32; 4], start: [f32; 2]) -> Self {
        Self::with_spec(hit, rect, start, flex::spec(rect[2], rect[3]), 2.0 * flex::GLOW_RADIUS * rect[2].min(rect[3]), false)
    }

    fn with_spec(hit: Hit, rect: [f32; 4], start: [f32; 2], spec: flex::Spec, glow_d: f32, menu: bool) -> Self {
        use crate::motion::Spring;
        let mut amount = Spring::new(0.0, flex::GLOW_IN.0, flex::GLOW_IN.1);
        amount.target = 1.0;
        FlexPress {
            hit,
            rect,
            spec,
            start,
            gx: Spring::new(start[0], flex::GLOW_FOLLOW.0, flex::GLOW_FOLLOW.1),
            gy: Spring::new(start[1], flex::GLOW_FOLLOW.0, flex::GLOW_FOLLOW.1),
            amount,
            m: Spring::new(0.0, flex::DISSIPATE.0, flex::DISSIPATE.1),
            spread: Spring::new(1.0, flex::GLOW_OUT.0, flex::GLOW_OUT.1),
            released: None,
            glow_d,
            menu,
            stretch: [0.0; 4].map(|x| Spring::new(x, spec.track.0, spec.track.1)),
            lift: Spring::new(0.0, spec.track.0, spec.track.1),
        }
    }

    fn release(&mut self, now: f32) {
        if self.released.is_some() {
            return;
        }
        let s0 = self.glow_scale(now);
        self.released = Some((now, s0));
        self.spread = crate::motion::Spring::new(s0, flex::GLOW_OUT.0, flex::GLOW_OUT.1);
        self.spread.target = 4.0;
        let (x, v) = (self.amount.x, self.amount.v);
        self.amount = crate::motion::Spring::new(x, flex::GLOW_OUT.0, flex::GLOW_OUT.1);
        self.amount.v = v;
        self.amount.target = 0.0;
        for st in self.stretch.iter_mut().chain(std::iter::once(&mut self.lift)) {
            st.retune(self.spec.settle.0, self.spec.settle.1);
            st.target = 0.0;
        }
    }

    /// LittleGlow's scale now: 1 + m while held; let go, it springs to ×4.
    pub fn glow_scale(&self, _now: f32) -> f32 {
        match self.released {
            Some(_) => self.spread.x,
            None => 1.0 + self.m.x.clamp(0.0, 1.0),
        }
    }

    /// LittleGlow's centre from the centre of what was pressed, as it stood at the touch (pt), kept inside it.
    pub fn glow_rel(&self) -> [f32; 2] {
        let (hw, hh) = (self.rect[2] * 0.5, self.rect[3] * 0.5);
        [(self.gx.x - (self.rect[0] + hw)).clamp(-hw, hw), (self.gy.x - (self.rect[1] + hh)).clamp(-hh, hh)]
    }

    /// The lights for the vibrant pass, clipped to `clip` (centre pt, half size pt, corner radius pt), LittleGlow at
    /// `at` (pt), `k` the pressed view's scale since the press (the glows are its sublayers).
    pub fn glow_gpu(&self, now: f32, clip: ([f32; 2], [f32; 2], f32), at: [f32; 2], k: f32, scale: f32, light: bool) -> [[f32; 4]; 5] {
        let a = self.amount.x.clamp(0.0, 1.0);
        let m = self.m.x.clamp(0.0, 1.0);
        let little = self.spec.little * a * (1.0 - 0.5 * m);
        let sigma = 1.127 * 0.5 * self.glow_d * self.glow_scale(now) * k;
        // LittleGlow's vibrantColorMatrix: dark a 15 b −5, light a 2.727 b −0.91 (the tab bar's, read on iOS)
        let (ca, cb) = if light { (2.727, -0.91) } else { (15.0, -5.0) };
        let (c, half, r) = clip;
        [
            [c[0] * scale, c[1] * scale, half[0], half[1]],
            [0.0; 4],
            [r, 0.0, self.spec.big * a, 0.0],
            [at[0] * scale, at[1] * scale, sigma, little * 0.3935],
            [ca, cb, 0.0, 0.0],
        ]
    }

    fn settled(&self) -> bool {
        self.released.is_some()
            && self.amount.x < 0.002
            && self.amount.target == 0.0
            && self.stretch[0].settled(1e-4)
            && self.stretch[1].settled(1e-4)
            && self.stretch[2].settled(0.01)
            && self.stretch[3].settled(0.01)
            && self.lift.settled(1e-4)
    }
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
    /// the background picker: scenes, then times of day
    Backdrop,
    /// the Mods page's "…" menu, its sort / category pop-ups and "從其他版本補齊"
    ModMore,
    ModSort,
    ModCopyFrom,
    /// the skin editor's pop-ups: how a picture is pasted, the arms
    SkinPaste,
    SkinArms,
    /// the account bar's 新增帳號: Microsoft or an offline name
    AddAccount,
}

/// Segmented controls the UI has (by group: the Mods page's parts and kinds, the 世界 tab, the skin editor's parts).
pub const SEGMENTED: usize = 4;

/// Which page each tab of the bar shows, in the bar's order (pages keep their numbers: 0 開始遊戲, 1 模組, 2 帳號,
/// 3 設定, 4 世界, 5 連機).
pub const SLOT_PAGE: [usize; 6] = [0, 4, 5, 1, 2, 3];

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
    /// 連機: type a friend's address to join
    JoinAddress,
    /// 注意事項: keyboard, shaders, the launcher's performance switches, playing with friends
    Tips,
}

/// The 注意事項's version: bump it when they change, so every player sees them once more.
pub const TIPS_VERSION: u32 = 1;

/// The 連機 page: LAN worlds heard on this network (name, "ip:port"), the 26.3 connection mods (mod, what for,
/// version or ""), the friend address on the clipboard (read once a second while the page shows).
#[derive(Default)]
pub struct ConnectState {
    pub asked: bool,
    pub lan: Vec<(String, String)>,
    pub mods: Vec<(String, String, String)>,
    pub clip: String,
    pub clip_at: Option<std::time::Instant>,
}

/// A friend's address as people paste it: a host name or IP with an optional port, nothing else.
pub fn looks_like_address(s: &str) -> bool {
    !s.is_empty()
        && s.len() <= 253
        && (s.contains('.') || s.contains(':'))
        && s.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | ':' | '[' | ']' | '_'))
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
    /// the 連機 page
    pub connect: ConnectState,
    /// the core's first snapshot was checked for unseen 注意事項
    pub tips_checked: bool,
    /// the newest knife pack was asked for (once, when 設定 first shows)
    pub knives_checked: bool,
    /// accounts whose look was asked for, and what came back: capes, slim
    pub looks_asked: std::collections::HashSet<String>,
    pub looks: std::collections::HashMap<String, (Vec<crate::core::skins::Cape>, bool)>,
    /// the account page's 3D skin and its editor
    pub skin: skin::SkinEditor,
    /// the account opened from the account bar (its id): its page — look, editor — shows only once one is opened
    pub account_open: Option<String>,
    /// the account bar's selection: the bottom tab bar's own motion (tabbar.rs) along the vertical bar — the resting
    /// capsule under the chosen account, the lens a press lifts, drags and lands; whether the finger has it now
    pub account_bar: TabBar,
    account_bar_drag: bool,
    /// the account bar's platter as last drawn, and the part of it that holds the accounts (window pt)
    pub account_bar_rect: [f32; 4],
    account_tabs_rect: [f32; 4],
    /// a picture dropped on the account page: pasted onto the editor's part at the next frame
    skin_drop: Option<std::path::PathBuf>,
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
    scroll: [Scroll; 6],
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
    /// glass capsules pressed the iOS way (`flex`): the one held, and released ones until their lights have faded
    pub flex: Vec<FlexPress>,
    /// 最近更新: the widget stack's pages and their motion (ui/stack.rs)
    pub stack: stack::Stack,
    /// 最近更新 opened full screen from the widget (a tap on it)
    pub news_open: Option<news_view::NewsOpen>,
    /// wheel travel not yet turned into a page of the stack
    stack_wheel: f32,
    /// the glass group (iOS glass container: id, smoothness pt) the glass buttons drawn now join (`flex_glass`)
    pub glass_group: Option<(u32, f32)>,
    /// test hooks: where the last scripted press went down (moves and the release are relative to it)
    pub debug_from: Option<[f32; 2]>,
    /// where the last list footer ended this frame (a header right after it is UITableView's shorter one)
    pub list_footer_end: f32,
    /// the open menu's box this frame (window pt): a press inside it lights it (the menu variant)
    pub menu_box: Option<[f32; 4]>,
    /// the page backdrop's luma, read back from the GPU (luma-following glass)
    pub luma: Option<crate::glass::LumaMap>,
    glass_looks: HashMap<LookKey, LookState>,
    /// when the text caret last moved (its blink restarts there), and what it was then
    pub caret_moved: f32,
    caret_key: Option<(Hit, String, usize, String)>,
    /// UIProgressView's animated setProgress: a 0.35 s linear tween (from, to, start time)
    pub progress_tween: (f32, f32, f32),
    /// a spinner was drawn this frame (the window keeps drawing)
    pub spinning: bool,
    /// iOS 26's global light, turned by the cursor: menus, sheets, notices and the promo card (glass with global light)
    /// carry their highlight round as it turns
    pub global_light: crate::glass::global_light::GlobalLight,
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
    /// the background: what the picker chose, what is shown (scene, the time of day it resolved to), a load the app
    /// should start (what, cross-fade), the panorama's turn (radians), whether it stands still (software drawing),
    /// the hour 跟著時間 last resolved with and when that was looked at
    pub backdrop: backdrop::Selection,
    pub backdrop_shown: (backdrop::Scene, Option<backdrop::Time>),
    pub backdrop_want: Option<((backdrop::Scene, Option<backdrop::Time>), bool)>,
    pub bg_yaw: f32,
    pub bg_still: bool,
    bg_hour: u32,
    bg_hour_at: f32,
    /// the press on a window control began once they had grown, so its release may act (chrome.rs)
    window_armed: bool,
    /// lens controls land no sooner than 0.18 s after the press (switch / slider read): hit → (press time, released)
    lifts: HashMap<Hit, (f32, bool)>,
    /// a switch knob being dragged: (switch, pointer x at press, knob travel 0…1 at press, moved)
    switch_drag: Option<(Hit, f32, f32, bool)>,
    /// knob travel 0…1 while dragged (drawn instead of the value; past an end on the rubber band)
    pub switch_knob: f32,
    /// the well's colour while a switch is dragged (iOS labs rL9, rN3: it turns once the finger is 4.5 pt past the far
    /// end, not at the middle, on the well's springs)
    switch_well: bool,
    /// lens x-scale jelly of the pressed switch (signed knob speed through damping 0.20 / response 0.5)
    pub jelly: crate::motion::Filter2,
    /// the switch the jelly belongs to (the last one pressed): only it runs and shows it — every switch on a page
    /// stepping the one filter fed it the gaps between their knobs as speed, and the others jiggled
    pub jelly_owner: Option<Hit>,
    /// each segmented control's selection lens: its stretch filter and where it was last frame (pt)
    pub seg_jelly: [crate::motion::Filter2; SEGMENTED],
    seg_prev: [Option<f32>; SEGMENTED],
    /// the segmented lenses' speed low-passed (their jelly follows the speed's change, as every UIKit lens: rL5)
    seg_vslow: [f32; SEGMENTED],
    /// a segmented control's selection being slid by its lens: (group, pointer x − lens centre at the press)
    seg_drag: Option<(u8, f32)>,
    /// the slid lens's centre now (pt; past the end segments on the rubber band)
    seg_drag_x: f32,
    /// each segmented control's rect and segment count as last drawn (the slide maps the pointer with them)
    pub seg_geom: [([f32; 4], usize); SEGMENTED],
    /// a pressed segment's label dimming (group, segment) → (from, to, start time, duration): iOS dims the label of a
    /// segment that is not selected to 0.4 while it is held (CABasicAnimation 0.47 s, curve (0.25, 0.1, 0.25, 1), rN1)
    seg_dim: HashMap<(u8, u8), (f32, f32, f32, f32)>,
    /// the switch lens's speed low-passed
    jelly_vslow: f32,
    /// the slider knob's lens stretch and its last position
    pub slider_jelly: crate::motion::Filter2,
    slider_jelly_prev: Option<f32>,
    /// the knob's speed low-passed (the slider lens's jelly follows the speed's change: style::spring::SLIDER_JELLY)
    pub slider_vslow: f32,
    /// when the slider was let go (its lens drops SLIDER_UNLIFT_DELAY later)
    slider_up_at: f32,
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
        let backdrop = backdrop::load(None);
        let bg_hour = backdrop::local_hour();
        Ui {
            backdrop,
            backdrop_shown: backdrop.shown(bg_hour),
            backdrop_want: None,
            bg_yaw: 0.0,
            bg_still: false,
            bg_hour,
            bg_hour_at: 0.0,
            tabbar: TabBar::new(slot_of(page)),
            snap: Snapshot::default(),
            images: images::ImageAtlas::default(),
            mods: mods::ModsState::default(),
            world: world::WorldState::default(),
            connect: ConnectState::default(),
            tips_checked: false,
            knives_checked: false,
            looks_asked: Default::default(),
            looks: Default::default(),
            skin: skin::SkinEditor::default(),
            skin_drop: None,
            account_open: None,
            account_bar: TabBar::with_layout(0, crate::tabbar::Layout { centres: vec![34.0], size: [120.0, 56.0], rest: [48.0, 48.0] }),
            account_bar_drag: false,
            account_bar_rect: [0.0; 4],
            account_tabs_rect: [0.0; 4],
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
            flex: Vec::new(),
            stack: stack::Stack::default(),
            news_open: None,
            stack_wheel: 0.0,
            glass_group: None,
            debug_from: None,
            list_footer_end: f32::NAN,
            menu_box: None,
            caret_moved: 0.0,
            caret_key: None,
            luma: None,
            glass_looks: HashMap::new(),
            progress_tween: (0.0, 0.0, f32::NEG_INFINITY),
            spinning: false,
            global_light: Default::default(),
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
            switch_well: false,
            jelly: crate::motion::Filter2::default(),
            jelly_owner: None,
            jelly_prev: None,
            seg_jelly: Default::default(),
            seg_prev: [None; SEGMENTED],
            seg_vslow: [0.0; SEGMENTED],
            seg_drag: None,
            seg_drag_x: 0.0,
            seg_geom: [([0.0; 4], 0); SEGMENTED],
            seg_dim: HashMap::new(),
            jelly_vslow: 0.0,
            slider_jelly: crate::motion::Filter2::default(),
            slider_jelly_prev: None,
            slider_vslow: 0.0,
            slider_up_at: 0.0,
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
                    // 注意事項: once per TIPS_VERSION, on the core's first snapshot (screenshots' sample snapshot never comes here)
                    if !self.tips_checked && self.sheet.is_none() {
                        self.tips_checked = true;
                        if self.snap.settings.tips_seen < TIPS_VERSION {
                            self.open_sheet(SheetKind::Tips);
                            let mut st = self.snap.settings.clone();
                            st.tips_seen = TIPS_VERSION;
                            self.snap.settings.tips_seen = TIPS_VERSION;
                            self.send(Command::SetSettings(st));
                        }
                    }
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
            Event::LanWorlds(list) => self.connect.lan = list,
            Event::ConnectMods(mods) => self.connect.mods = mods,
            Event::Exit => self.window.push(WindowAction::Close),
            Event::Look { id, capes, slim } => {
                self.looks.insert(id, (capes, slim));
            }
            Event::Skin { id, png, slim } => {
                // an account without a face of its own (an offline name) wears its skin's face on the account bar
                let src = crate::core::IconSrc::Face(id.clone());
                if self.images.get(&src).is_none() {
                    if let Some(rgba) = crate::core::skins::face(&png, 96) {
                        self.images.insert(src, std::sync::Arc::new(rgba), 96);
                    }
                }
                self.skin.received(id, png, slim)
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
        // the global light; with Windows' animations off it stays where a still iPhone keeps it
        if self.reduce_motion {
            self.global_light.settle();
        } else {
            self.global_light.advance(dt);
        }
        // the panorama turns like Minecraft's title screen (2° a second); 跟著時間 looks at the clock now and then
        if self.bg_spinning() {
            self.bg_yaw = (self.bg_yaw + BG_SPIN * dt) % std::f32::consts::TAU;
        }
        if self.time - self.bg_hour_at > 20.0 {
            self.bg_hour_at = self.time;
            let h = backdrop::local_hour();
            if h != self.bg_hour {
                self.bg_hour = h;
                self.refresh_backdrop(true);
            }
        }
        self.last_dt = dt.max(1e-4);
        self.tabbar.advance(if self.reduce_motion { 5.0 } else { dt });
        self.account_bar.advance(if self.reduce_motion { 5.0 } else { dt });
        let steps = crate::motion::steps_for(&mut self.step_acc, dt);
        let now = self.time;
        self.stack.advance(dt, steps, now, self.reduce_motion);
        self.skin.advance(dt, steps, self.reduce_motion);
        if let Some(n) = &mut self.news_open {
            let k = 1.0 - (-dt / style::SCROLL_TAU).exp();
            let sc = &mut n.scroll;
            sc.value += (sc.target - sc.value) * k;
            if (sc.value - sc.target).abs() < 0.05 {
                sc.value = sc.target;
            }
        }
        let due: Vec<Hit> = self
            .lifts
            .iter()
            .filter(|(h, (t0, up))| {
                *up && if **h == Hit::MemorySlider {
                    // the slider's lens lifted at once; it drops 36 ms after the release, not sooner than 0.18 s in
                    now - t0 >= style::spring::LENS_MIN_HOLD && now - self.slider_up_at >= style::spring::SLIDER_UNLIFT_DELAY
                } else {
                    now - t0 >= style::spring::LENS_LIFT_DELAY + style::spring::LENS_MIN_HOLD
                }
            })
            .map(|(h, _)| *h)
            .collect();
        for h in due {
            self.lifts.remove(&h);
            self.anim(Key::Press(h), 0.0, style::spring::LENS_UNLIFT);
        }
        let reduce = self.reduce_motion;
        let ptr = self.pointer;
        for f in &mut self.flex {
            if f.released.is_none() {
                let t = flex::target(&f.spec, f.rect, f.start, ptr);
                for (st, x) in f.stretch.iter_mut().zip(t) {
                    st.target = x;
                }
            }
            let [s0, s1, s2, s3] = &mut f.stretch;
            for s in [&mut f.gx, &mut f.gy, &mut f.amount, &mut f.m, &mut f.spread, s0, s1, s2, s3, &mut f.lift] {
                if reduce || s.settled(1e-4) {
                    s.x = s.target;
                    s.v = 0.0;
                    continue;
                }
                for _ in 0..steps {
                    s.step(crate::motion::STEP);
                }
            }
        }
        self.flex.retain(|f| !f.settled());
        // luma-following glass: targets that have waited long enough, then the springs
        for st in self.glass_looks.values_mut() {
            while st.pending.front().is_some_and(|(due, _)| *due <= now) {
                if let Some((_, t)) = st.pending.pop_front() {
                    for (s, x) in st.springs.iter_mut().zip(t) {
                        s.target = x;
                    }
                }
            }
            for s in &mut st.springs {
                if reduce || s.settled(1e-4) {
                    s.x = s.target;
                    s.v = 0.0;
                    continue;
                }
                for _ in 0..steps {
                    s.step(crate::motion::STEP);
                }
            }
        }
        self.glass_looks.retain(|_, st| now - st.seen < 2.0);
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
    /// The face of a luma-following glass at `r` (window pt; `scale` px per pt) this frame. Its look follows iOS's
    /// hysteresis (DesignLibrary AdaptiveGlassHysteresis: dark mode → the light look above m 0.9, back below 0.6; light
    /// mode → the dark look below 0.2, back above 0.5; read 11-08 and confirmed in rA1 / rA2), and every value moves on a
    /// critically damped 0.5 s spring about 80 ms after the backdrop changed (rA5). `h`: its resting height.
    pub fn glass_face(&mut self, key: LookKey, kind: crate::glass::Adaptive, r: [f32; 4], h: f32, scale: f32) -> crate::glass::Face {
        use crate::glass::Face;
        let now = self.time;
        let mode_light = self.light();
        let mut m = self.luma.as_ref().and_then(|l| l.mean([r[0] * scale, r[1] * scale, r[2] * scale, r[3] * scale])).map(|l| l * 30.0 / 31.0);
        // test hook (devtools): S1MP1E_LUMA=<luma> or <before>,<after>@<seconds> stands in for the backdrop
        if let Some(v) = crate::dev::var("S1MP1E_LUMA") {
            let (vals, at) = v.split_once('@').map_or((v.as_str(), f32::MAX), |(a, t)| (a, t.parse().unwrap_or(f32::MAX)));
            let mut it = vals.split(',').filter_map(|x| x.trim().parse::<f32>().ok());
            let a = it.next().unwrap_or(0.0);
            let b = it.next().unwrap_or(a);
            m = Some(if now < at { a } else { b } * 30.0 / 31.0);
        }
        let fresh = |m: f32, light: bool| Face::of(kind, light, m, h).to_array();
        let st = self.glass_looks.entry(key).or_insert_with(|| {
            let m0 = m.unwrap_or(if mode_light { 1.0 } else { 0.0 });
            let light = if mode_light { m0 >= 0.2 } else { m0 > 0.9 };
            let t = fresh(m0, light);
            LookState {
                light,
                sampled: m.is_some(),
                last_target: t,
                pending: std::collections::VecDeque::new(),
                springs: t.map(|x| Spring::new(x, LOOK_SPRING.0, LOOK_SPRING.1)),
                seen: now,
            }
        });
        st.seen = now;
        if let Some(m) = m {
            st.light = if mode_light {
                if st.light {
                    m >= 0.2
                } else {
                    m > 0.5
                }
            } else if st.light {
                m >= 0.6
            } else {
                m > 0.9
            };
            let t = fresh(m, st.light);
            if !st.sampled {
                // the first sample is where it starts
                st.sampled = true;
                st.light = if mode_light { m >= 0.2 } else { m > 0.9 };
                let t = fresh(m, st.light);
                for (s, x) in st.springs.iter_mut().zip(t) {
                    *s = Spring::new(x, LOOK_SPRING.0, LOOK_SPRING.1);
                }
                st.last_target = t;
                st.pending.clear();
            } else if t.iter().zip(st.last_target).any(|(a, b)| (a - b).abs() > 2e-3) {
                st.last_target = t;
                st.pending.push_back((now + LOOK_DELAY, t));
                while st.pending.len() > 8 {
                    st.pending.pop_front();
                }
            }
        }
        Face::from_array(st.springs.each_ref().map(|s| s.x))
    }

    /// The content colours on a glass of this look (0 dark … 1 light): label and secondary label.
    pub fn glass_ink(look: f32) -> ([f32; 4], [f32; 4]) {
        let mix = |a: [f32; 4], b: [f32; 4]| std::array::from_fn(|i| a[i] + (b[i] - a[i]) * look.clamp(0.0, 1.0));
        (mix(style::DARK.label, style::LIGHT.label), mix(style::DARK.secondary, style::LIGHT.secondary))
    }

    pub fn animating(&self) -> bool {
        self.tabbar.animating()
            || self.account_bar.animating()
            || self.stack.animating(self.time)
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
            || (self.global_light.animating() && crate::glass::global_light::used())
            || !self.flex.is_empty()
            || self.glass_looks.values().any(|l| l.busy())
            || self.time - self.progress_tween.2 < PROGRESS_TWEEN
            || self.spinning
            || self.skin.animating()
    }

    /// The background panorama turns by itself (not on software drawing, not with Windows' animations off).
    pub fn bg_spinning(&self) -> bool {
        !self.bg_still && !self.reduce_motion
    }

    /// The snow falling over the background: the lake scene is a snowy one (not when it stands still: falling flakes
    /// frozen in place read as specks), dimmer by night.
    pub fn bg_snow(&self) -> crate::render::Snow {
        let (scene, time) = self.backdrop_shown;
        if scene != backdrop::Scene::Lake || !self.bg_spinning() {
            return crate::render::Snow::default();
        }
        let brightness = match time {
            Some(backdrop::Time::Night) => 0.42,
            Some(backdrop::Time::Dusk) => 0.82,
            Some(backdrop::Time::Dawn) => 0.86,
            _ => 0.97,
        };
        crate::render::Snow { amount: 1.0, time: self.time, brightness }
    }

    /// The hour 跟著時間 resolves with.
    pub fn bg_hour(&self) -> u32 {
        self.bg_hour
    }

    /// A new background choice (the picker, or the game changed it): kept, saved for the game when `save`, and the
    /// panorama it shows asked for with a cross-fade.
    pub fn set_backdrop(&mut self, sel: backdrop::Selection, save: bool) {
        self.backdrop = sel;
        if save {
            if let Err(e) = backdrop::save(self.snap.settings.game_dir.as_deref(), sel) {
                self.send(Command::Note(format!("背景設定沒有存給遊戲：{e}")));
            }
        }
        self.refresh_backdrop(true);
    }

    fn refresh_backdrop(&mut self, fade: bool) {
        let want = self.backdrop.shown(self.bg_hour);
        if want != self.backdrop_shown {
            self.backdrop_shown = want;
            self.backdrop_want = Some((want, fade));
        }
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
        crate::glass::global_light::begin_frame();
        self.pal = if self.light() { style::LIGHT } else { style::DARK };
        self.pal.tint = style::accent(self.snap.settings.accent, self.pal.light);
        // UISlider's filled track is the tint
        self.pal.slider_fill = self.pal.tint;
        crate::glass::REDUCE_TRANSPARENCY.store(self.snap.settings.reduce_transparency, std::sync::atomic::Ordering::Relaxed);
        // the caret's blink restarts whenever it moves (text, position or composing text changed)
        let key = self.field.as_ref().map(|f| (f.hit, f.text.clone(), f.caret, self.preedit.clone()));
        if key != self.caret_key {
            self.caret_key = key;
            self.caret_moved = self.time;
        }
        let mut scene = Scene {
            time: self.time,
            bg_yaw: self.bg_yaw,
            bg_snow: self.bg_snow(),
            light: self.light(),
            image_uploads: self.images.frame(),
            ..Scene::default()
        };
        // the next question once the sheet in front of it is gone
        if self.sheet.is_none() {
            if let Some(a) = self.asks.pop_front() {
                self.open_sheet(SheetKind::Ask(a));
            }
        }
        // a picture dropped on the account page goes onto the skin editor's part
        if let Some(path) = self.skin_drop.take() {
            self.skin_apply_file(&path);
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
        self.list_footer_end = f32::NAN;
        self.spinning = false;
        let light = self.pal.light;
        let mut images = std::mem::take(&mut self.images);
        let mut p = Painter {
            scene: &mut scene,
            modal: false,
            scale: self.scale,
            atlas,
            fonts,
            hits,
            light,
            images: &mut images,
            wanted: Vec::new(),
            tint: self.pal.tint,
        };
        self.draw(&mut p);
        // the page's own scroll indicator stays on the page; the focus ring and the window buttons go over everything
        let modal = p.modal;
        p.modal = false;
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
            // _UIScrollViewScrollIndicator (read): 3 pt from the edge, r 1.5; white 50 % dark, black 35 % light
            let c = if self.pal.light { [0.0, 0.0, 0.0, 0.35 * a] } else { [1.0, 1.0, 1.0, 0.5 * a] };
            p.rect(Layer::Overlay, [self.size[0] - 6.0, y, 3.0, len], [1.5; 4], c);
        }
        p.modal = modal;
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
        // glass under a presented sheet goes flat (iOS rA1 sheetover); alerts and menus are not read for this
        let covered = match &self.sheet {
            Some(sh) if !Self::is_alert(&sh.kind) => self.val(Key::SheetIn, 0.0).clamp(0.0, 1.0),
            _ => 0.0,
        };
        if covered > 0.0 {
            for g in &mut p.scene.glass {
                g.morph2[3] = covered;
            }
        }
        let screen = [self.size[0] * self.scale, self.size[1] * self.scale, self.scale, 0.0];
        let (time, light) = (p.scene.time, p.scene.light);
        if let Some(m) = p.scene.modal.as_mut() {
            m.time = time;
            m.light = light;
            m.vibrant.screen = screen;
        }
        let scenes: Vec<&mut Scene> = match p.scene.modal.as_deref_mut() {
            Some(m) => vec![m],
            None => Vec::new(),
        };
        for sc in scenes {
            Self::upload_glows(sc, screen);
        }
        Self::upload_glows(p.scene, screen);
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

    /// A scene's pressed-capsule lights into its vibrant pass (which needs the window size even without a tab bar).
    fn upload_glows(sc: &mut Scene, screen: [f32; 4]) {
        let glows = std::mem::take(&mut sc.flex_glows);
        let n = glows.len().min(crate::scene::FLEX_GLOWS);
        if n > 0 && sc.vibrant.screen[2] == 0.0 {
            sc.vibrant.screen = screen;
        }
        for (i, g) in glows.iter().take(n).enumerate() {
            sc.vibrant.flex[i * 5..i * 5 + 5].copy_from_slice(g);
        }
        sc.vibrant.flex_n = [n as f32, 0.0, 0.0, 0.0];
    }

    /// Sheet kinds drawn as iOS alerts (ui/alert.rs).
    pub fn is_alert(kind: &SheetKind) -> bool {
        matches!(
            kind,
            SheetKind::Login { .. }
                | SheetKind::Offline
                | SheetKind::JoinAddress
                | SheetKind::ProfileName
                | SheetKind::Remove { .. }
                | SheetKind::JvmArgs
                | SheetKind::JavaPath
                | SheetKind::Ask(_)
        )
    }

    fn modal(&self) -> bool {
        self.sheet.is_some() || self.menu.as_ref().is_some_and(|m| !m.closing) || self.news_open.is_some()
    }

    fn hit_at(&self, pt: [f32; 2]) -> Option<Hit> {
        self.hits.iter().rev().find(|(_, r)| inside(*r, pt)).map(|(h, _)| *h)
    }

    pub fn pointer_move(&mut self, pt: [f32; 2]) {
        for f in self.flex.iter_mut().filter(|f| f.released.is_none()) {
            f.gx.target = pt[0];
            f.gy.target = pt[1];
            if (pt[0] - f.start[0]).hypot(pt[1] - f.start[1]) >= f.spec.dissipation {
                f.m.target = 1.0;
            }
        }
        // the cursor turns the global light (not the jump to (-100, -100) when it leaves the window)
        if pt[0] > -50.0 && pt[1] > -50.0 {
            self.global_light.cursor(pt, self.size[1]);
        }
        self.pointer = pt;
        if self.bar_drag {
            let o = bar::origin(self.size[0], self.size[1]);
            self.tabbar.drag_at([pt[0] - o[0], pt[1] - o[1]]);
            return;
        }
        if self.account_bar_drag {
            // the vertical bar's along is the window's y, its across the window's x
            let r = self.account_bar_rect;
            self.account_bar.drag_at([pt[1] - r[1], pt[0] - r[0]]);
            return;
        }
        if self.stack.dragging() {
            self.stack.drag_to(pt[1], self.time);
            return;
        }
        if self.skin.dragging() {
            self.skin.drag_to(pt, self.time);
            return;
        }
        if self.slider_drag {
            self.slide_memory(pt[0] - self.slider_grab);
            return;
        }
        if let Some((g, grab)) = self.seg_drag {
            // the lens follows the finger; past the first / last segment on the rubber band (iOS lab rL10)
            let (r, n) = self.seg_geom[g as usize];
            let seg_w = r[2] / n.max(1) as f32;
            let (lo, hi) = (r[0] + seg_w * 0.5, r[0] + seg_w * (n.max(1) as f32 - 0.5));
            let raw = pt[0] - grab;
            let c = raw.clamp(lo, hi);
            let past = raw - c;
            let dim = style::segment::RUBBER_DIM;
            self.seg_drag_x = c + past.signum() * (1.0 - 1.0 / (past.abs() * 0.55 / dim + 1.0)) * dim;
            return;
        }
        if let Some((h, x0, k0, moved)) = self.switch_drag {
            let dx = pt[0] - x0;
            if moved || dx.abs() > 3.0 {
                self.switch_drag = Some((h, x0, k0, true));
                let travel = style::switch::TRAVEL;
                let raw = k0 + dx / travel;
                // past an end the knob follows the rubber band (UIScrollView's curve over 12 pt, iOS lab rL9)
                let past = (raw - raw.clamp(0.0, 1.0)) * travel;
                let dim = style::switch::RUBBER_DIM;
                let over = past.signum() * (1.0 - 1.0 / (past.abs() * 0.55 / dim + 1.0)) * dim;
                self.switch_knob = raw.clamp(0.0, 1.0) + over / travel;
                // the well turns once the finger is 4.5 pt past the far end (rN3; not at the middle, not at the end)
                let flip = style::switch::WELL_FLIP_PAST / travel;
                if raw >= 1.0 + flip {
                    self.switch_well = true;
                } else if raw <= -flip {
                    self.switch_well = false;
                }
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
        // select mode on the Mods page puts its toolbar where the tab bar was: the bar is not there to be pressed
        let bar_shown = !(self.page() == 1 && self.mods.selecting);
        if !self.modal() && bar_shown {
            if self.bar_m() > 0.5 {
                // the minimized bar: a tap on its circle opens it again (the accessory goes back above it)
                if inside(bar::circle(self.size[0], self.size[1]), pt) {
                    self.bar_min = false;
                    return;
                }
            } else if let Some(x) = bar::contains(self.size[0], self.size[1], pt) {
                self.tabbar.press_at([x, pt[1] - bar::origin(self.size[0], self.size[1])[1]]);
                self.bar_drag = true;
                return;
            }
        }
        // 帳號's vertical bar: the finger takes its selection lens, exactly as on the bottom bar (新增帳號 is a button)
        if !self.modal() && self.page() == 2 && inside(self.account_tabs_rect, pt) && hit != Some(Hit::AccountAdd) {
            let r = self.account_bar_rect;
            self.account_bar.press_at([pt[1] - r[1], pt[0] - r[0]]);
            self.account_bar_drag = true;
            return;
        }
        // 最近更新: the finger takes the stack's pages
        if hit == Some(Hit::NewsStack) && !self.modal() {
            self.stack.press(pt[1], self.time);
            self.down = hit;
            return;
        }
        // the 3D skin: the finger takes the model (a tap is told apart when it lets go)
        if hit == Some(Hit::SkinView) && !self.modal() {
            self.skin.press(pt, self.time);
            self.down = hit;
            return;
        }
        // a slider is dragged by its knob only (UISlider): a press elsewhere on its track does nothing
        let hit = if hit == Some(Hit::MemorySlider) && (pt[0] - self.slider_knob_pt[0]).abs() > style::slider::KNOB[0] * 0.5 + 10.0 { None } else { hit };
        self.down = hit;
        self.window_press(hit);
        if let Some(h) = hit.filter(|h| Self::is_flex(*h)) {
            // UIFlexInteraction: lift, BigGlow, LittleGlow under the finger (flex.rs)
            use style::spring as sp;
            self.schedule(Key::Press(h), 0.0, sp::FLEX_PRESS_DELAY, 1.0, sp::FLEX_PRESS, 0.0);
            let now = self.time;
            for f in &mut self.flex {
                f.release(now);
            }
            if self.flex.len() >= crate::scene::FLEX_GLOWS {
                self.flex.remove(0);
            }
            // a window button presses the controls' whole capsule
            let rect = if matches!(h, Hit::WinClose | Hit::WinMinimize | Hit::WinZoom) { self.controls_rect() } else { self.anchor_of(h) };
            let mut f = FlexPress::new(h, rect, pt);
            // pressed again before it had settled: the stretch goes on from where it is
            if let Some(old) = self.flex.iter().rev().find(|o| o.hit == h) {
                for (n, o) in f.stretch.iter_mut().zip(&old.stretch) {
                    n.x = o.x;
                    n.v = o.v;
                }
            }
            self.flex.push(f);
            self.flex_hl = Some((h, self.time, None));
            return;
        }
        // a press inside an open menu: the menu variant's LittleGlow under the finger (and the row logic as before)
        if let Some(mb) = self.menu_box.filter(|mb| inside(*mb, pt) && self.menu.as_ref().is_some_and(|m| !m.closing)) {
            let now = self.time;
            for f in &mut self.flex {
                f.release(now);
            }
            if self.flex.len() >= crate::scene::FLEX_GLOWS {
                self.flex.remove(0);
            }
            self.flex.push(FlexPress::with_spec(Hit::MenuCard, mb, pt, flex::MENU, flex::MENU_GLOW, true));
        }
        // a press on an alert: the whole alert is one UIFlexInteraction (rA8: spec of its 320 × h — lift ×1.015, BigGlow
        // 0.066, LittleGlow 0.207 — LittleGlow 160 across, drifting and stretching toward the finger)
        if matches!(hit, Some(Hit::SheetButton(_)) | Some(Hit::SheetCard)) && self.sheet.as_ref().is_some_and(|s| Self::is_alert(&s.kind) && !s.closing) {
            let r = self.anchor_of(Hit::SheetCard);
            let now = self.time;
            for f in &mut self.flex {
                f.release(now);
            }
            if self.flex.len() >= crate::scene::FLEX_GLOWS {
                self.flex.remove(0);
            }
            let mut f = FlexPress::with_spec(Hit::SheetCard, r, pt, flex::spec(r[2], r[3]), (1.5 * r[3]).min(160.0), false);
            f.lift.target = 1.0;
            self.flex.push(f);
        }
        // a segment that is not the selected one: held, only its label dims (rN1: no lift, the lens stays where it is,
        // a drag from it moves nothing); the choice is made when it is let go
        if let Some((g, i)) = hit.and_then(Self::segment_of).filter(|(g, i)| *i as usize != self.segment_selected(*g)) {
            self.seg_dim_to(g, i, 0.4, 0.47);
            return;
        }
        if let Some(h) = hit {
            // the lift starts from rest (a new spring would otherwise start at its target and the knob jump up) ~40 ms
            // after the touch is handled, as UIKit's lens does (iOS lab rL3: 27–53 ms, mean 40)
            use style::spring as sp;
            // (the slider's starts within a frame of the touch: rL5)
            let delay = if h == Hit::MemorySlider { 0.0 } else { sp::LENS_LIFT_DELAY };
            self.schedule(Key::Press(h), 0.0, delay, 1.0, sp::LENS_LIFT, sp::LENS_LIFT_V0);
            self.lifts.insert(h, (self.time, false));
            if h == Hit::MemorySlider {
                self.slider_vslow = 0.0;
                // the knob keeps its offset from the finger (it does not jump under it)
                self.slider_grab = pt[0] - self.slider_knob_pt[0];
                self.slider_drag = true;
                self.slide_memory(pt[0] - self.slider_grab);
            }
            // the selected segment's lens can be slid (iOS 26 UISegmentedControl)
            if let Some((g, i)) = Self::segment_of(h) {
                let (r, n) = self.seg_geom[g as usize];
                if n > 0 && i as usize == self.segment_selected(g) {
                    let seg_w = r[2] / n as f32;
                    let cx = r[0] + seg_w * (self.val(Key::Segment(g), i as f32) + 0.5);
                    self.seg_drag = Some((g, pt[0] - cx));
                    self.seg_drag_x = cx;
                }
            }
            if Self::is_switch(h) {
                let on = self.switch_value(h);
                self.switch_drag = Some((h, pt[0], on as u8 as f32, false));
                self.switch_knob = on as u8 as f32;
                self.switch_well = on;
                self.jelly = crate::motion::Filter2::default();
                self.jelly_prev = None;
                self.jelly_owner = Some(h);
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
                | Hit::SkinPasteRow
                | Hit::SkinArmsRow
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
        matches!(
            h,
            Hit::VersionCapsule
                | Hit::BackdropCapsule
                | Hit::AccountChip
                | Hit::NewsClose
                | Hit::WinClose
                | Hit::WinMinimize
                | Hit::WinZoom
                | Hit::Play
                | Hit::Stop
                | Hit::ModMore
                | Hit::ModSelect
                | Hit::WorldRefresh
                | Hit::ModChip(_)
                | Hit::ModSortRow
                | Hit::ModBar(_)
                // the Mods page's status cards, pressed like buttons
                | Hit::ModProblemsRow
                | Hit::ModUpdateAll
                | Hit::SkinHome
        )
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

    /// A segmented control's segment: (group, index).
    pub fn segment_of(h: Hit) -> Option<(u8, u8)> {
        match h {
            Hit::ModTab(i) => Some((0, i)),
            Hit::ModKindSeg(i) => Some((1, i)),
            Hit::WorldTab(i) => Some((2, i)),
            Hit::SkinPart(i) => Some((3, i)),
            _ => None,
        }
    }

    pub fn segment_hit(g: u8, i: u8) -> Hit {
        match g {
            0 => Hit::ModTab(i),
            1 => Hit::ModKindSeg(i),
            3 => Hit::SkinPart(i),
            _ => Hit::WorldTab(i),
        }
    }

    /// Dim a segment's label to `to` over `dur` s on the (0.25, 0.1, 0.25, 1) curve, from where it is now.
    fn seg_dim_to(&mut self, g: u8, i: u8, to: f32, dur: f32) {
        let from = self.seg_label_alpha(g, i);
        self.seg_dim.insert((g, i), (from, to, self.time, dur));
    }

    /// A segment's label opacity now (1 unless it is held or coming back).
    pub fn seg_label_alpha(&self, g: u8, i: u8) -> f32 {
        let Some(&(from, to, t0, dur)) = self.seg_dim.get(&(g, i)) else { return 1.0 };
        let u = ((self.time - t0) / dur.max(1e-3)).clamp(0.0, 1.0);
        from + (to - from) * crate::motion::cubic_bezier(0.25, 0.1, 0.25, 1.0, u)
    }

    /// The centre of a segmented control's lens while it is slid (None when this group's is not).
    pub fn seg_drag_at(&self, g: u8) -> Option<f32> {
        self.seg_drag.filter(|d| d.0 == g).map(|_| self.seg_drag_x)
    }

    /// The selected segment of a segmented control.
    pub fn segment_selected(&self, g: u8) -> usize {
        match g {
            0 => self.mods.tab as usize,
            1 => match self.mods.kind {
                crate::core::ModKind::Mod => 0,
                crate::core::ModKind::ResourcePack => 1,
                crate::core::ModKind::Shader => 2,
            },
            3 => self.skin.part.index(),
            _ => self.world.tab as usize,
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
                | Hit::SkinOuterSwitch
                | Hit::SkinShowOuter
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
            Hit::SkinOuterSwitch => self.skin.outer,
            Hit::SkinShowOuter => self.skin.show_outer,
            _ => false,
        }
    }

    pub fn pointer_up(&mut self, pt: [f32; 2]) {
        self.pointer = pt;
        if self.stack.dragging() {
            self.stack.drag_to(pt[1], self.time);
            let tap = self.stack.release(self.time);
            self.down = None;
            // a tap (nothing scrolled) opens it, as a widget's tap opens its app
            if tap && self.hit_at(pt) == Some(Hit::NewsStack) {
                self.open_news();
            }
            return;
        }
        if self.account_bar_drag {
            self.account_bar_drag = false;
            let r = self.account_bar_rect;
            self.account_bar.drag_at([pt[1] - r[1], pt[0] - r[0]]);
            // the account the lens lands on opens (and plays), as a tab is chosen
            let i = self.account_bar.release();
            self.open_account(i);
            return;
        }
        if self.skin.dragging() {
            let tap = self.skin.release(pt, self.time);
            self.down = None;
            if let Some(at) = tap {
                self.skin_tap(at);
            }
            return;
        }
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
            self.slider_up_at = self.time;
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
        // the lights fade (LittleGlow spreads to ×4 as they do)
        let now = self.time;
        for f in &mut self.flex {
            f.release(now);
        }
        if let Some(h) = down.filter(|h| Self::is_popup_row(*h)) {
            self.popup_release = Some((h, self.time));
        }
        if let Some(h) = down.filter(|h| Self::is_flex(*h)) {
            use style::spring as sp;
            self.schedule(Key::Press(h), 0.0, 0.0, 0.0, sp::FLEX_RELEASE, 0.0);
            if let Some(hl) = &mut self.flex_hl {
                hl.2 = Some(self.time);
            }
            if self.hit_at(pt) == Some(h) {
                self.click(h);
            }
            return;
        }
        // an alert's actions (UIAlertController, rA8): the press slides between them with the finger; the one under it
        // when let go acts, off the alert none does
        if matches!(down, Some(Hit::SheetButton(_)) | Some(Hit::SheetCard)) && self.sheet.as_ref().is_some_and(|s| Self::is_alert(&s.kind)) {
            if let Some(l) = down.and_then(|h| self.lifts.get_mut(&h)) {
                l.1 = true;
            }
            if let Some(Hit::SheetButton(j)) = self.hit_at(pt) {
                self.click(Hit::SheetButton(j));
            }
            return;
        }
        if let Some(h) = down {
            if let Some(l) = self.lifts.get_mut(&h) {
                l.1 = true;
            }
            if let Some((g, _)) = self.seg_drag.take() {
                // let go: the segment under the lens is chosen; the lens lands there from where it was (its spring goes
                // on from that point, at rest)
                let (r, n) = self.seg_geom[g as usize];
                let seg_w = r[2] / n.max(1) as f32;
                let at = (self.seg_drag_x - r[0]) / seg_w - 0.5;
                let pick = at.round().clamp(0.0, n.max(1) as f32 - 1.0) as u8;
                if let Some(s) = self.anims.get_mut(&Key::Segment(g)) {
                    s.x = at;
                    s.v = 0.0;
                    s.target = pick as f32;
                }
                if pick as usize != self.segment_selected(g) {
                    self.click(Self::segment_hit(g, pick));
                }
                return;
            }
            if let Some((sh, _, _, moved)) = self.switch_drag.take() {
                // iOS's release rule (rN1–rN4, every case read): let go, the value flips — wherever the knob was dragged
                // (to 30 %, to the far end and back, a 5 pt nudge) and wherever the finger is (160 / 220 / 300 / 450 pt
                // below the switch, 250 pt to its right, 120 pt above: a UISwitch has no "outside")
                let now_on = self.switch_value(sh);
                let want = !now_on;
                if moved {
                    // the knob continues from where it was dropped, at rest, toward its side (its old target would pull
                    // it the wrong way for a frame before the redraw retargets it)
                    if let Some(s) = self.anims.get_mut(&Key::Switch(sh)) {
                        s.x = self.switch_knob;
                        s.v = 0.0;
                        s.target = want as u8 as f32;
                    }
                }
                if want != now_on {
                    self.click(sh);
                }
                return;
            }
            // a segment that was not selected: let go on it, it is chosen — its label comes back to full opacity and
            // the selection slides there, lifting into the lens on the way (rN1: up ~0.2 s, landed by ~0.45 s)
            if let Some((g, i)) = Self::segment_of(h).filter(|(g, i)| *i as usize != self.segment_selected(*g)) {
                self.seg_dim_to(g, i, 1.0, 0.2);
                if self.hit_at(pt) == Some(h) {
                    self.click(h);
                    use style::spring as sp;
                    self.schedule(Key::Press(h), 0.0, 0.0, 1.0, sp::LENS_LIFT, sp::LENS_LIFT_V0);
                    self.lifts.insert(h, (self.time - sp::LENS_LIFT_DELAY, true));
                }
                return;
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
        // 最近更新 opened: the wheel scrolls it
        if let Some(n) = self.news_open.as_mut().filter(|n| !n.closing) {
            n.scroll.target = (n.scroll.target - dy).clamp(0.0, n.scroll.max);
            return;
        }
        if self.modal() {
            return;
        }
        // 最近更新 under the pointer: the wheel turns its pages, one a notch (a touchpad's points add up to a page)
        if self.hit_at(self.pointer) == Some(Hit::NewsStack) {
            if self.stack_wheel * dy < 0.0 {
                self.stack_wheel = 0.0;
            }
            self.stack_wheel += dy;
            if self.stack_wheel.abs() >= WHEEL_LINE * 0.5 {
                // wheel down (dy < 0: the page scrolls up) shows the next entry
                self.stack.step_page(if self.stack_wheel < 0.0 { 1 } else { -1 }, self.time);
                self.stack_wheel = 0.0;
            }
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
                } else if self.news_open.as_ref().is_some_and(|n| !n.closing) {
                    self.close_news();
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
        // on the account page a picture goes onto the skin (the first of several); everything else is installed
        if self.skin_drop_target() && crate::core::skin_edit::is_picture_path(&path) {
            if self.skin_drop.is_none() {
                self.skin_drop = Some(path);
            }
            return;
        }
        self.drop_batch.push(path);
    }

    /// The 3D skin under the pointer: Some(true) while it is being turned, Some(false) when the pointer is over it.
    pub fn skin_cursor(&self) -> Option<bool> {
        if self.skin.dragging() {
            return Some(true);
        }
        (!self.modal() && self.hit_at(self.pointer) == Some(Hit::SkinView)).then_some(false)
    }

    /// Pictures dropped now go onto the skin editor (the account page with a skin to edit).
    pub fn skin_drop_target(&self) -> bool {
        self.page() == 2 && self.skin.texture().is_some()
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

    /// 最近更新, full screen: grows out of the widget, scrolled to the entry it showed.
    pub fn open_news(&mut self) {
        if self.news_open.is_some() || self.snap.news.is_empty() {
            return;
        }
        let Some((_, from)) = self.hits.iter().rev().find(|(h, _)| *h == Hit::NewsStack).copied() else { return };
        let entry = self.stack.entry(self.stack.shown_page()).min(self.snap.news.len() - 1);
        self.news_open = Some(news_view::NewsOpen::new(entry, from));
        self.anims.remove(&Key::NewsZoom);
        self.anims.remove(&Key::NewsCorner);
        self.anim_from(Key::NewsZoom, 0.0, 1.0, news_view::OPEN);
        self.schedule(Key::NewsCorner, 0.0, news_view::CORNER_DELAY, 1.0, news_view::OPEN, 0.0);
        self.focus = None;
    }

    /// Back into the widget.
    pub fn close_news(&mut self) {
        let Some(n) = &mut self.news_open else { return };
        n.closing = true;
        // the corner heads back with the card at once (its delayed start, if still waiting, is dropped)
        self.schedule(Key::NewsCorner, 0.0, 0.0, 0.0, news_view::CLOSE, 0.0);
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
            SheetKind::JoinAddress => {
                let t = self.connect.clip.clone();
                Some(Field { hit: Hit::SheetField, caret: t.len(), text: t, error: None })
            }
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
        let press = match (glass_trigger, trigger_hit) {
            (true, Some(h)) => self.val(Key::Press(h), 0.0),
            _ => 0.0,
        };
        let lift = flex::lift_scale(&flex::spec(anchor[2], anchor[3]), anchor[2], anchor[3]);
        let ps = 1.0 + (lift - 1.0) * press;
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
            // the trigger's own box (draw_menu follows it): a list row's value button, else its hit rectangle
            trigger_seen: trigger_hit.and_then(|h| {
                self.triggers
                    .iter()
                    .rev()
                    .find(|(x, _, _)| *x == h)
                    .map(|(_, r, _)| *r)
                    .or_else(|| self.hits.iter().rev().find(|(x, _)| *x == h).map(|(_, r)| *r))
            }),
            press_scale: ps,
            force_w: None,
        });
    }

    /// What Tab moves through, in drawing order: inside an open sheet or menu only its own controls.
    fn focusable(&self) -> Vec<Hit> {
        let modal_sheet = self.sheet.as_ref().is_some_and(|s| !s.closing);
        let modal_menu = self.menu.as_ref().is_some_and(|m| !m.closing);
        // 最近更新 opened full screen: only its close button (and what lies over it) takes the keyboard
        let news = self.news_open.is_some() && !modal_sheet && !modal_menu;
        let mut out = Vec::new();
        for (h, _) in &self.hits {
            let ok = match h {
                Hit::MenuScrim | Hit::SheetScrim | Hit::MenuCard | Hit::SheetCard | Hit::NewsView | Hit::AccountBar => false,
                Hit::SheetButton(_) | Hit::SheetField => modal_sheet,
                Hit::MenuItem(_) => modal_menu,
                Hit::NewsClose | Hit::WinClose | Hit::WinMinimize | Hit::WinZoom => !modal_sheet && !modal_menu,
                _ => !modal_sheet && !modal_menu && !news,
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

    /// 最近更新: a tap on the widget opens it full screen (the page under it takes no clicks then), the wheel scrolls
    /// it, Esc sends it back into the widget, and once it is there the widget is drawn again.
    #[test]
    fn a_tap_on_the_widget_opens_the_updates_and_esc_puts_them_back() {
        let mut fonts = Fonts::new();
        let mut atlas = IconAtlas::new();
        let mut ui = Ui::new(0);
        ui.size = [1180.0, 760.0];
        ui.scale = 1.0;
        let run = |ui: &mut Ui, fonts: &mut Fonts, atlas: &mut IconAtlas, frames: u32| {
            for _ in 0..frames {
                ui.advance(1.0 / 120.0);
                let _ = ui.frame(fonts, atlas);
            }
        };
        run(&mut ui, &mut fonts, &mut atlas, 2);
        let stack = ui.anchor_of(Hit::NewsStack);
        assert!(stack[2] > 100.0, "the widget is on 開始遊戲");
        let c = [stack[0] + stack[2] * 0.5, stack[1] + stack[3] * 0.5];
        ui.pointer_down(c);
        run(&mut ui, &mut fonts, &mut atlas, 3);
        ui.pointer_up(c);
        assert!(ui.news_open.is_some(), "a tap opens it");
        run(&mut ui, &mut fonts, &mut atlas, 120);
        assert!((ui.val(Key::NewsZoom, 0.0) - 1.0).abs() < 1e-3, "full screen within a second");
        let play = ui.anchor_of(Hit::Play);
        assert_eq!(ui.hit_at([play[0] + play[2] * 0.5, play[1] + play[3] * 0.5]), Some(Hit::NewsView), "Play is covered");
        ui.wheel(-200.0);
        run(&mut ui, &mut fonts, &mut atlas, 60);
        assert!(ui.news_open.as_ref().is_some_and(|n| n.scroll.value > 100.0), "the wheel scrolls it");
        assert!(ui.key(&winit::keyboard::Key::Named(winit::keyboard::NamedKey::Escape), false));
        run(&mut ui, &mut fonts, &mut atlas, 150);
        assert!(ui.news_open.is_none(), "back in the widget");
        assert!(!ui.modal(), "and the page takes clicks again");
    }

    /// 帳號: the account bar shows the accounts' faces; an account's look (the 3D skin, the editor) shows only once it
    /// is opened from the bar, and opening one plays with it; the bar grows out while the pointer is over it and goes
    /// back once it leaves.
    #[test]
    fn the_account_bar_opens_accounts_and_grows_under_the_pointer() {
        use crate::core::{AccountInfo, AccountKind};
        let mut fonts = Fonts::new();
        let mut atlas = IconAtlas::new();
        let mut ui = Ui::new(2);
        ui.size = [1180.0, 760.0];
        ui.scale = 1.0;
        let acc = |id: &str, name: &str, kind, active| AccountInfo { id: id.into(), name: name.into(), kind, active, needs_login: false };
        ui.snap.accounts = vec![acc("a", "Steve", AccountKind::Microsoft, true), acc("offline:Alex", "Alex", AccountKind::Offline, false)];
        let skin = image::RgbaImage::from_fn(64, 64, |_, _| image::Rgba([90, 90, 90, 255]));
        let png = std::sync::Arc::new(crate::core::skin_edit::encode_png(&skin).unwrap_or_default());
        ui.on_core(vec![Event::Skin { id: "offline:Alex".into(), png, slim: false }]);
        let run = |ui: &mut Ui, fonts: &mut Fonts, atlas: &mut IconAtlas, frames: u32| {
            for _ in 0..frames {
                ui.advance(1.0 / 120.0);
                let _ = ui.frame(fonts, atlas);
            }
        };
        run(&mut ui, &mut fonts, &mut atlas, 2);
        let has = |ui: &Ui, h: Hit| ui.hits.iter().any(|(x, _)| *x == h);
        assert!(has(&ui, Hit::AccountRow(0)) && has(&ui, Hit::AccountRow(1)) && has(&ui, Hit::AccountAdd), "both accounts and 新增帳號 on the bar");
        assert!(!has(&ui, Hit::SkinView), "no look before an account is opened");
        assert!(ui.images.get(&crate::core::IconSrc::Face("offline:Alex".into())).is_some(), "an offline name's face from its skin");
        // the pointer over the bar: it grows out; away: back
        let bar = ui.anchor_of(Hit::AccountBar);
        ui.pointer_move([bar[0] + 20.0, bar[1] + 30.0]);
        run(&mut ui, &mut fonts, &mut atlas, 90);
        let grown = ui.anchor_of(Hit::AccountBar);
        assert!(grown[2] > bar[2] + 60.0, "grown out: {} → {}", bar[2], grown[2]);
        ui.pointer_move([900.0, 600.0]);
        run(&mut ui, &mut fonts, &mut atlas, 90);
        assert!((ui.anchor_of(Hit::AccountBar)[2] - bar[2]).abs() < 0.5, "back to its faces");
        // the selection rests on the account that plays, as the bottom bar's on its tab
        assert_eq!(ui.account_bar.selected, 0);
        // pressed on Steve and dragged down to Alex: the lens lifts, follows, and lands on Alex when let go
        let steve = ui.anchor_of(Hit::AccountRow(0));
        let alex = ui.anchor_of(Hit::AccountRow(1));
        let (s_c, a_c) = ([steve[0] + steve[2] * 0.5, steve[1] + steve[3] * 0.5], [alex[0] + alex[2] * 0.5, alex[1] + alex[3] * 0.5]);
        ui.pointer_down(s_c);
        run(&mut ui, &mut fonts, &mut atlas, 48);
        assert!(ui.account_bar.state().lift > 0.9, "lifted into the lens: {}", ui.account_bar.state().lift);
        for k in 1..=30 {
            ui.pointer_move([s_c[0], s_c[1] + (a_c[1] - s_c[1]) * k as f32 / 30.0]);
            run(&mut ui, &mut fonts, &mut atlas, 2);
        }
        let lens = ui.account_bar.state().lens_centre[0] + ui.account_bar_rect[1];
        assert!((lens - a_c[1]).abs() < 6.0, "the lens follows the finger: {lens} vs {}", a_c[1]);
        ui.pointer_up(a_c);
        assert_eq!(ui.account_open.as_deref(), Some("offline:Alex"));
        assert_eq!(ui.account_bar.selected, 1);
        run(&mut ui, &mut fonts, &mut atlas, 240);
        assert!(ui.account_bar.state().lift < 0.01 && !ui.account_bar.animating(), "landed");
        assert!(ui.take_commands().contains(&Command::SelectAccount("offline:Alex".into())));
        assert!(ui.snap.accounts[1].active && !ui.snap.accounts[0].active);
        run(&mut ui, &mut fonts, &mut atlas, 2);
        assert!(has(&ui, Hit::SkinView) && has(&ui, Hit::AccountRemove(1)), "its look and its remove row");
    }
}
