//! iOS 26 values the UI is built from. Every number has its source; "read" = taken from the user's iOS with the
//! read-only probe (C:\ios26pm\logs\settings-ui-2026-11-15.md, clock-tabbar-2026-12-04.md, glass-live-values.md);
//! the user's iOS runs Dynamic Type xSmall, so text and row sizes are the xSmall ones.

/// One appearance's colours (straight alpha, sRGB 0…1). The UI copies the active one each frame.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Palette {
    pub light: bool,
    pub label: [f32; 4],
    pub secondary: [f32; 4],
    pub tertiary: [f32; 4],
    pub cell: [f32; 4],
    pub cell_hover: [f32; 4],
    pub cell_pressed: [f32; 4],
    pub separator: [f32; 4],
    /// the accent: iOS Settings' tint, systemBlue (Clock is orange only because orange is Clock's own accent)
    pub tint: [f32; 4],
    /// warnings keep their semantic colour: systemOrange
    pub warning: [f32; 4],
    pub red: [f32; 4],
    pub switch_on: [f32; 4],
    pub switch_off: [f32; 4],
    pub slider_fill: [f32; 4],
    pub slider_track: [f32; 4],
    pub field: [f32; 4],
    /// veil over the background image on list pages (systemGroupedBackground at partial opacity)
    pub page_veil: [f32; 4],
    /// fills of sheet buttons and hover highlights inside glass
    pub fill: [f32; 4],
}

pub const DARK: Palette = Palette {
    light: false,
    label: [1.0, 1.0, 1.0, 1.0],
    secondary: [0.9216, 0.9216, 0.9608, 0.6],
    tertiary: [0.9216, 0.9216, 0.9608, 0.298],
    cell: [0.1098, 0.1098, 0.1177, 1.0],
    // systemGray5 / systemGray4 (dark)
    cell_hover: [0.1726, 0.1726, 0.1804, 1.0],
    cell_pressed: [0.2275, 0.2275, 0.2353, 1.0],
    separator: [0.3294, 0.3294, 0.3451, 0.5],
    // systemBlue / systemOrange (dark), read from the user's iOS (probe colour table, rL3 2026-12-05)
    tint: [0.0, 0.56863, 1.0, 1.0],
    warning: [1.0, 0.5726, 0.1882, 1.0],
    red: [1.0, 0.2588, 0.2706, 1.0],
    switch_on: [0.1882, 0.8196, 0.3451, 1.0],
    switch_off: [0.922, 0.922, 0.961, 0.298],
    slider_fill: [0.0, 0.5686, 1.0, 1.0],
    slider_track: [1.0, 1.0, 1.0, 0.1],
    field: [0.4627, 0.4627, 0.502, 0.24],
    page_veil: [0.0, 0.0, 0.0, 0.62],
    fill: [0.4627, 0.4627, 0.502, 0.32],
};

/// Light appearance (probe v17 colour table + the light Settings / Phone reads, 2026-12-05).
pub const LIGHT: Palette = Palette {
    light: true,
    label: [0.0, 0.0, 0.0, 1.0],
    secondary: [0.2353, 0.2353, 0.2627, 0.6],
    tertiary: [0.2353, 0.2353, 0.2627, 0.298],
    cell: [1.0, 1.0, 1.0, 1.0],
    // systemGray6 / systemGray4 (light)
    cell_hover: [0.949, 0.949, 0.9686, 1.0],
    cell_pressed: [0.8196, 0.8196, 0.8392, 1.0],
    separator: [0.2353, 0.2353, 0.2627, 0.12],
    // systemBlue / systemOrange (light)
    tint: [0.0, 0.53333, 1.0, 1.0],
    warning: [1.0, 0.5529, 0.1569, 1.0],
    red: [1.0, 0.2196, 0.2353, 1.0],
    switch_on: [0.2039, 0.7804, 0.349, 1.0],
    switch_off: [0.2353, 0.2353, 0.2627, 0.298],
    slider_fill: [0.0, 0.5333, 1.0, 1.0],
    slider_track: [0.0, 0.0, 0.0, 0.1],
    field: [0.4627, 0.4627, 0.502, 0.12],
    // systemGroupedBackground (light) over the background image
    page_veil: [0.949, 0.949, 0.9686, 0.86],
    fill: [0.4706, 0.4706, 0.502, 0.16],
};

/// Type sizes at Dynamic Type xSmall (read: Body 14, Large Title 31, Title3 17, footnote 12, tab label 10).
pub mod font {
    pub const LARGE_TITLE: f32 = 31.0;
    pub const TITLE3: f32 = 17.0;
    pub const BODY: f32 = 14.0;
    pub const BODY_LINE: f32 = 17.0;
    pub const FOOTNOTE: f32 = 12.0;
}

/// Inset grouped list (read).
pub mod list {
    /// cell height on a general page
    pub const ROW: f32 = 50.0;
    /// section corner radius (continuous), only on a section's first and last row
    pub const RADIUS: f32 = 26.0;
    /// label inset without / with a 29 pt icon
    pub const TEXT_X: f32 = 16.0;
    pub const ICON_TEXT_X: f32 = 52.67;
    pub const ICON: f32 = 29.0;
    pub const ICON_X: f32 = 12.0;
    /// trailing inset of the chevron / accessories
    pub const TRAIL: f32 = 16.0;
    /// gap between sections without a title
    pub const GAP: f32 = 35.0;
    /// section header: row 30.67, text at x 32 (cell + 16) and +8.67, 17.33 below the previous section
    pub const HEADER: f32 = 30.67;
    pub const HEADER_TEXT_Y: f32 = 8.67;
    pub const HEADER_GAP: f32 = 17.33;
    /// footer row 26.33, footnote 12
    pub const FOOTER: f32 = 26.33;
}

/// UISwitch (read): 63 × 28 r14, knob 37 × 24 inset 2, travel 22; lens 58 × 38.33 while held.
pub mod switch {
    pub const SIZE: [f32; 2] = [63.0, 28.0];
    pub const KNOB: [f32; 2] = [37.0, 24.0];
    pub const LENS: [f32; 2] = [58.0, 38.333];
    pub const TRAVEL: f32 = 22.0;
    /// trailing inset in a cell
    pub const TRAIL: f32 = 14.0;
}

/// UISlider (read): track 6 r3, knob 37 × 24, lens ×1.55 = 57.35 × 37.2 while held (rL3, settled values).
/// Past an end (rL4): the knob follows a stiff rubber band — a finger 47 pt past the end puts the knob only 4 pt past
/// (UIScrollView's curve with a dimension of 5.2 pt) — and springs back critically damped in ~0.27 s (response 0.4).
pub mod slider {
    pub const RUBBER_DIM: f32 = 5.2;
    pub const RETURN: (f32, f32) = (0.4, 1.0);
    pub const KNOB: [f32; 2] = [37.0, 24.0];
    pub const LENS: [f32; 2] = [57.35, 37.2];
}

/// Springs as (response s, damping ratio). Sources: CA animation objects and per-frame fits from the user's iOS
/// (settings-ui-2026-11-15.md 2026-11-28 section; ios26-liquid-glass-internals).
pub mod spring {
    /// UIView.animate(springDuration:) default
    pub const DEFAULT: (f32, f32) = (0.5, 1.0);
    /// list insert / delete: stiffness 438.65 damping 41.89 (response 0.3, ratio 1)
    pub const LIST: (f32, f32) = (0.3, 1.0);
    /// the tab bar minimizing / expanding with its bottom accessory (tabBarMinimizeBehavior .onScrollDown, lab rT1):
    /// CASpringAnimation mass 1, stiffness 341.0237, damping 36.93365 (response 0.3402, ratio 1)
    pub const BAR_MINIMIZE: (f32, f32) = (0.3402, 1.0);
    /// a segmented control's selection gliding to the tapped segment (not read yet: lab rG1 holds the frames)
    pub const SEGMENT: (f32, f32) = (0.35, 0.82);
    /// the lens's stretch with the knob's signed speed: x-scale 1 + K·v through a 2nd-order filter, y-scale 2 − x-scale.
    /// Fitted to the iOS switch (rL3 tap / hold-release / drag: 0.959 / 0.955 / 1.020 against 0.936 / 0.959 / 1.017,
    /// 0.011 rms); the slider's own reads (rL4) are too distorted by the emulator's queued touches to fit separately.
    pub const JELLY_K: f32 = 0.000263;
    pub const JELLY: (f32, f32) = (0.421, 0.213);
    /// switch knob travel (critically damped, response 0.300)
    pub const SWITCH_TRAVEL: (f32, f32) = (0.3, 1.0);
    /// switch well colour: to ON stiffness 85.377 (response 0.68), to OFF 246.74 (0.4), ratio 1
    pub const WELL_ON: (f32, f32) = (0.68, 1.0);
    pub const WELL_OFF: (f32, f32) = (0.4, 1.0);
    /// lens lift (switch, slider): damping 0.62 response 0.27, initial velocity +18 /s
    pub const LENS_LIFT: (f32, f32) = (0.27, 0.62);
    pub const LENS_LIFT_V0: f32 = 18.0;
    /// the lens starts lifting this long after the touch is handled (switch / slider in the iOS lab, rL3)
    pub const LENS_LIFT_DELAY: f32 = 0.04;
    /// lens back to knob: damping 0.70 response 0.485, not sooner than 0.18 s after the press
    pub const LENS_UNLIFT: (f32, f32) = (0.485, 0.70);
    pub const LENS_MIN_HOLD: f32 = 0.18;
    /// Edit-menu morph (C:\ios26pm\logs\menu-morph-2026-11-15, refitted 2026-12-05 on the display's target
    /// timestamps, where the close's main progress is a spring to within 1e-5): main progress open / close
    pub const MENU_OPEN: (f32, f32) = (0.330, 0.761);
    pub const MENU_CLOSE: (f32, f32) = (0.49, 0.80);
    /// opening: the menu's centre y as a fraction of the way from the trigger's centre to its own, per frame of the
    /// display clock (two opens read identical values frame for frame; no spring, with or without a push, fits them
    /// better than 1.5 pt). Overshoots 13 % at 162 ms, undershoots 0.4 % at 410 ms.
    pub const MENU_Y_OPEN: [(f32, f32); 37] = [
        (0.0000, 0.00000),
        (0.0348, 0.18360),
        (0.0615, 0.55695),
        (0.0782, 0.76696),
        (0.0949, 0.91691),
        (0.1115, 1.02296),
        (0.1282, 1.08844),
        (0.1449, 1.12117),
        (0.1615, 1.13022),
        (0.1782, 1.12396),
        (0.1949, 1.10911),
        (0.2114, 1.09054),
        (0.2282, 1.06745),
        (0.2449, 1.05192),
        (0.2615, 1.03862),
        (0.2782, 1.02611),
        (0.2949, 1.01629),
        (0.3115, 1.00888),
        (0.3280, 1.00351),
        (0.3449, 0.99992),
        (0.3615, 0.99761),
        (0.3782, 0.99631),
        (0.3949, 0.99574),
        (0.4115, 0.99569),
        (0.4282, 0.99596),
        (0.4449, 0.99641),
        (0.4615, 0.99696),
        (0.4782, 0.99753),
        (0.4949, 0.99807),
        (0.5115, 0.99855),
        (0.5282, 0.99897),
        (0.5449, 0.99930),
        (0.5615, 0.99956),
        (0.5782, 0.99976),
        (0.5949, 0.99991),
        (0.6115, 1.00001),
        (0.7500, 1.00000),
    ];
    /// closing: the menu's centre y leaves 5.2 ms in on its own spring with a push away from the trigger of 7.05 of its
    /// distance per second (it sinks ~9 pt before rising; one fit for three closes: 0.32–0.53 pt rms)
    pub const MENU_Y_CLOSE: (f32, f32) = (0.4234, 0.821);
    pub const MENU_Y_CLOSE_V0: f32 = 7.05;
    pub const MENU_Y_CLOSE_DELAY: f32 = 0.0052;
    /// closing: the trigger's centre returns from the menu's top edge, x 1.5 ms and y 3.7 ms in (0.1 pt rms)
    pub const MENU_BTN_X_CLOSE: (f32, f32) = (0.45, 0.814);
    pub const MENU_BTN_Y_CLOSE: (f32, f32) = (0.392, 0.738);
    /// the shapes' smooth-union radius on close: rises toward 20.6 (response 0.081, ratio 0.97) and is sent back to 0
    /// (critically damped, 0.418 s) 62 ms in (one fit for three closes: 0.10–0.21 rms); an open starts it at 20 and
    /// sends it back 148 ms in
    pub const MENU_SMOOTH_RISE: (f32, f32) = (0.081, 0.97);
    pub const MENU_SMOOTH_PEAK: f32 = 20.6;
    pub const MENU_SMOOTH_FALL: (f32, f32) = (0.418, 1.0);
    pub const MENU_SMOOTH_FALL_AT: f32 = 0.062;
    /// content blur at the ends of the cross-fade (gaussianBlur inputRadius 4 in the content's own space)
    pub const MENU_CONTENT_BLUR: f32 = 4.0;
    /// opening (two opens refitted on the display clock, 2026-12-05): the trigger shape's scale goes from its press
    /// scale to 0.25 8.4 ms in (response 0.315, ratio 0.762; 0.01 rms; a long press from 1.2574 read 0.337 / 0.759);
    /// its width 66 → its height 20.7 ms in, heavily overdamped (0.048, 3.0: 0.09 pt rms); its centre x leaves 18.9 ms
    /// before the progress (0.377, 0.749); the corner R 159 → 32 66 ms in (0.347, 0.746: 0.02 pt rms); the
    /// smooth-union radius is sent back to 0 141 ms in
    pub const MENU_BTN_SCALE_OPEN: (f32, f32) = (0.315, 0.762);
    pub const MENU_BTN_SCALE_OPEN_DELAY: f32 = 0.0084;
    pub const MENU_BTN_W_OPEN: (f32, f32) = (0.048, 3.0);
    pub const MENU_BTN_W_OPEN_DELAY: f32 = 0.0207;
    pub const MENU_BTN_X_OPEN: (f32, f32) = (0.377, 0.749);
    pub const MENU_BTN_X_OPEN_LEAD: f32 = 0.0189;
    pub const MENU_R_OPEN: (f32, f32) = (0.347, 0.746);
    pub const MENU_R_OPEN_FROM: f32 = 159.07;
    pub const MENU_R_OPEN_DELAY: f32 = 0.0661;
    pub const MENU_SMOOTH_FALL_OPEN_AT: f32 = 0.141;

    /// UIFlexInteraction on the home screen's Edit capsule (read 2026-12-05, rM9): pressing scales the whole capsule,
    /// glass and content, by 17 pt of its width (66 → 1.2574), critically damped (response 0.17) from 37 ms after the
    /// touch; a little glow (a 42 pt view: shadow radius 21) fades in 1 pt above its centre, critically damped (0.12)
    /// from 28 ms; on release the glow spreads ×3.78 while it fades (critically damped 0.44, 75 ms after) and the
    /// content springs back (response 0.37, ratio 0.4: it dips to 0.93 before settling)
    pub const FLEX_GROW: f32 = 17.0;
    pub const FLEX_PRESS: (f32, f32) = (0.17, 1.0);
    pub const FLEX_PRESS_DELAY: f32 = 0.037;
    pub const FLEX_RELEASE: (f32, f32) = (0.37, 0.4);
    pub const FLEX_GLOW_IN: (f32, f32) = (0.12, 1.0);
    pub const FLEX_GLOW_DELAY: f32 = 0.028;
    pub const FLEX_GLOW_RADIUS: f32 = 21.0;
    pub const FLEX_SPREAD: (f32, f32) = (0.44, 1.0);
    pub const FLEX_SPREAD_DELAY: f32 = 0.075;
    pub const FLEX_SPREAD_SCALE: f32 = 3.78;
    /// the button's highlight filters: brightness +0.1 and saturation ×1.6, set 130 ms into a held press (iOS delays
    /// the touch inside the home screen's scroll view) and faded out over 0.3 s easeInEaseOut once it ends
    pub const HIGHLIGHT_BRIGHTNESS: f32 = 0.1;
    pub const HIGHLIGHT_SATURATION: f32 = 1.6;
    pub const HIGHLIGHT_DELAY: f32 = 0.13;
    pub const HIGHLIGHT_FADE: f32 = 0.3;
    /// content blur in / out (Edit-menu read)
    pub const BLUR_IN: (f32, f32) = (0.3, 1.0);
    pub const BLUR_OUT: (f32, f32) = (0.45, 0.8);
    /// sheet presentation slide (rS1 per-frame fit: damping 1.02, response 0.335) and its dimming fade (CA spring
    /// stiffness 555.03 damping 47.12: response 0.2667, ratio 1)
    pub const SHEET: (f32, f32) = (0.335, 1.0);
    pub const SHEET_DIM: (f32, f32) = (0.2667, 1.0);
}

/// UIScrollView deceleration "fast": 0.99 per ms (time constant 0.0995 s), used for wheel scrolling.
pub const SCROLL_TAU: f32 = 0.0995;

pub fn rgba8(c: [f32; 4]) -> [u8; 4] {
    [(c[0] * 255.0).round() as u8, (c[1] * 255.0).round() as u8, (c[2] * 255.0).round() as u8, (c[3] * 255.0).round() as u8]
}

/// An accent as iOS draws its system colour (dark, light).
pub fn accent(a: crate::core::Accent, light: bool) -> [f32; 4] {
    use crate::core::Accent as A;
    let (d, l) = match a {
        A::Blue => (DARK.tint, LIGHT.tint),
        A::Purple => ([0.749, 0.353, 0.949, 1.0], [0.686, 0.322, 0.871, 1.0]),
        A::Pink => ([1.0, 0.216, 0.373, 1.0], [1.0, 0.176, 0.333, 1.0]),
        A::Orange => ([1.0, 0.573, 0.188, 1.0], [1.0, 0.553, 0.157, 1.0]),
        A::Green => ([0.188, 0.82, 0.345, 1.0], [0.204, 0.78, 0.349, 1.0]),
        A::Graphite => ([0.557, 0.557, 0.576, 1.0], [0.557, 0.557, 0.576, 1.0]),
    };
    if light {
        l
    } else {
        d
    }
}

pub fn with_alpha(c: [f32; 4], a: f32) -> [f32; 4] {
    [c[0], c[1], c[2], c[3] * a]
}

pub fn mix(a: [f32; 4], b: [f32; 4], t: f32) -> [f32; 4] {
    [a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, a[2] + (b[2] - a[2]) * t, a[3] + (b[3] - a[3]) * t]
}
