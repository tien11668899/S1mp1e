package dev.s1mp1e.client.gui.ios;

import com.seagull.liquidglass.client.animation.Ios;

/**
 * The iOS 26 Settings / menu numbers the config screen is built from, every one READ from the user's iOS 26.6.2
 * (ios26rt) on 2026-11-15, not measured from screenshots: SwiftUI's own view-debug data, the CALayer tree, UIKit's
 * UICornerConfiguration / UIBackgroundConfiguration and the glass filters (data sheet:
 * C:\ios26pm\logs\settings-ui-2026-11-15.md; menu morph: glass-live-values.md). Lengths in iOS points.
 *
 * <p>That iOS runs the smallest Dynamic Type size (Body 14 pt, Large Title 31 pt), so its body text maps to the game's
 * 9 px font: {@link #U} GUI pixels per point. Colours are dark mode (Settings' own values).
 */
public final class IosSpec {
    private IosSpec() {}

    /** GUI pixels per iOS point: the 14 pt body text of that iOS is the 9 px game font. */
    public static final float U = 9f / 14f;

    public static float px(float pt) { return pt * U; }

    // ---- inset grouped list (Settings) ----
    /** Section inset from the column edges. */
    public static final float LIST_INSET = 16f;
    /** Section corner radius: the cells' UICornerConfiguration fixed(26), continuous curve. */
    public static final float SECTION_RADIUS = 26f;
    /** Row height (minHeight 49) and its padding 15 / 16 / 15 / 16. */
    public static final float ROW_H = 49f, ROW_PAD_X = 16f;
    /** Text start with an icon (icon slot 20.67 + spacing 16) and the 29 pt icon at x 12. */
    public static final float TEXT_X_ICON = 52.67f, ICON = 29f, ICON_X = 12f;
    /** Separator: 1 pt, from the text start to 16 pt before the cell's right edge. */
    public static final float SEPARATOR_H = 1f, SEPARATOR_RIGHT = 16f;
    /** Section gap without a header. */
    public static final float SECTION_GAP = 35f;
    /** Section header (EmphasizedBody bold): row 30.67, text at +8.67, the cell 5 pt below; 17.33 above it. */
    public static final float HEADER_H = 30.67f, HEADER_TEXT_Y = 8.67f, HEADER_ABOVE = 17.33f, HEADER_TEXT_X = 16f;
    /** Disclosure chevron: chevron.forward 9 x 12.33 in a 12.33 slot, 16 pt from the cell's right edge. */
    public static final float CHEVRON_W = 9f, CHEVRON_H = 12.33f, CHEVRON_RIGHT = 16f;
    /** Large title (EmphasizedTitle0 bold) 31 pt over the 14 pt body; title area 52 pt. */
    public static final float LARGE_TITLE_SCALE = 31f / 14f, LARGE_TITLE_H = 52f;
    /** Nav-bar glass buttons: 44 pt (the back button is a 44 x 44 glass circle, radius 22). */
    public static final float BAR_BUTTON = 44f;
    /** Search field: 38 pt tall text field in a glass capsule; magnifying glass 20.67 x 19.33 at 13; text at 41.67. */
    public static final float SEARCH_H = 38f, SEARCH_ICON_W = 20.67f, SEARCH_ICON_H = 19.33f, SEARCH_ICON_X = 13f, SEARCH_TEXT_X = 41.67f;

    // ---- sidebar (a UICollectionLayoutListConfiguration .sidebar list in the user's iOS, read 2026-11-28) ----
    /** Sidebar cells span the column inset by 16 on both sides (the search field's inset): 39 pt tall with text only
     *  (41 with a 23 pt icon), the text 16 pt inside the cell. */
    public static final float SIDEBAR_ROW_H = 39f, SIDEBAR_TEXT_X = 16f;
    /** Outline disclosure: chevron 9 x 12.33, its right edge 17.67 pt inside the cell's right edge. */
    public static final float SIDEBAR_CHEVRON_RIGHT = 17.67f;
    /** Prominent section header: EmphasizedTitle3 (17 pt) with insets 10 / 16 / 10 / 16. */
    public static final float SIDEBAR_HEADER_H = 10f + 20.67f + 10f, SIDEBAR_HEADER_PT = 17f;
    /** List insert / delete: UIKit's CASpringAnimation mass 1, stiffness 438.65, damping 41.89 (response 0.3 s, no
     *  bounce). Inserted cells fade 0 -> 1 in place, the section's background grows downward (its top fixed) and the
     *  cells below move down on the same spring; deleted cells fade out the same way. */
    public static final Ios.Spec LIST_UPDATE = new Ios.Spec(1.0f, 0.3f);

    // ---- controls ----
    /** UISwitch 63 x 28 (corner 14), knob 37 x 24 inset 2, 14 pt from the cell's right edge. */
    public static final float SWITCH_W = 63f, SWITCH_H = 28f, SWITCH_RIGHT = 14f, SWITCH_KNOB_W = 37f, SWITCH_KNOB_H = 24f;
    /**
     * UISwitch, read frame by frame on 2026-11-28 (presentation modifiers of its _UILiquidLensView and knob layers):
     * <ul>
     *   <li>finger down: the knob becomes the glass lens, 58 x 38.33, on the lift spring (0.625 / 0.27) kicked with
     *       18 / s; the white fill fades as 1 - lift (it peaks at 1.12: the knob balloons to 60.6 x 40.1);</li>
     *   <li>finger up: the value flips and the knob travels on a critically damped 0.3 s spring; the track colour
     *       (CA "SwitchWellPosition") follows on its own spring, 0.68 s to on and 0.4 s to off, never during a drag;</li>
     *   <li>the lens returns to the knob on (0.70 / 0.485), at the finger up but no sooner than 0.18 s after it went
     *       down;</li>
     *   <li>the lens is stretched along x by 1 + 0.000184 x the knob's speed (pt / s, signed) through a 0.2 / 0.5 spring.</li>
     * </ul>
     */
    public static final float SWITCH_LENS_W = 58f, SWITCH_LENS_H = 38.333f, SWITCH_LIFT_KICK = 18f, SWITCH_MIN_LIFT = 0.18f;
    public static final Ios.Spec SWITCH_UNLIFT = new Ios.Spec(0.70f, 0.485f);
    public static final Ios.Spec SWITCH_WELL_ON = new Ios.Spec(1.0f, 0.68f), SWITCH_WELL_OFF = new Ios.Spec(1.0f, 0.40f);
    /** Dragged past an end the switch's knob follows UIScrollView's rubber band over this dimension (pt; iOS lab rL9:
     *  3.1 / 4.6 / 5.8 / 6.5 pt past with the finger 8 / 14 / 20 / 26 pt past); the track does not stretch. */
    public static final float SWITCH_RUBBER = 12f;
    /** Held and dragged, the switch's well turns once the finger is this far past the far end (pt). iOS lab rN3, per
     *  frame: the finger stopped 1 / 2 / 4 pt past — no turn until it was let go; pushed on to 8 / 16 / 30 pt past at
     *  38 / 48 / 65 pt/s — turned with the finger 4.8 / 6.5 / 7.5 pt past, the moment iOS's knob (which trails the finger
     *  by ~0.1 s) reached the end. Our knob does not trail, so the rule is on the finger. */
    public static final float SWITCH_WELL_FLIP_PAST = 4.5f;
    public static final Ios.Spec LENS_JELLY = new Ios.Spec(0.20f, 0.50f);
    public static final float LENS_JELLY_GAIN = 0.000184f;
    /** The slider lens's jelly (iOS lab rL5, 2026-12-11: three drags, the x-scale fitted to 0.0075 rms): the stretch follows
     *  the CHANGE of the knob's speed — gain x (v - v_slow), v_slow the speed low-passed over SLIDER_JELLY_TAU s — through a
     *  spring (damping 0.384, response 0.508), so a steady drag leaves the lens round; x 1 + s, y 1 / (1 + s), and the lens
     *  slides back SLIDER_JELLY_SHIFT of its width per unit of s (its trailing side stretches). */
    public static final Ios.Spec SLIDER_JELLY = new Ios.Spec(0.384f, 0.508f);
    public static final float SLIDER_JELLY_GAIN = 0.000474f, SLIDER_JELLY_TAU = 0.116f, SLIDER_JELLY_SHIFT = 0.174f;
    /** The slider's lens drops this long after the release (rL5), not sooner than SWITCH_MIN_LIFT after the press. */
    public static final float SLIDER_UNLIFT_DELAY = 0.036f;
    /** Slider: track 6 pt (corner 3), knob 37 x 24 with a 0.14 / 5 pt / (0, 1) shadow. */
    public static final float SLIDER_TRACK_H = 6f, SLIDER_KNOB_W = 37f, SLIDER_KNOB_H = 24f;
    /**
     * UISlider, read frame by frame on 2026-11-28: held, the knob is a 57.33 x 37 lens (same lift spring and kick as the
     * switch). Pulled past an end the thumb rubber-bands (UIScrollView's curve, 15 pt) and the TRACK goes with it: it
     * lengthens by 0.643 x the thumb's overshoot (its far end stays with the thumb, its near end moves 0.354 x the
     * overshoot) and thins, h = 6 - 0.456 x the lengthening (corner h / 2); the lens is squeezed 0.3 % per pt. Let go,
     * all of it returns on the thumb's 0.5 s spring. The fill reaches the lens centre, shrinking to nothing over the
     * first 6 pt of travel and reaching the track's end over the last 6 pt.
     */
    public static final float SLIDER_LENS_W = 57.333f, SLIDER_LENS_H = 37f, SLIDER_RUBBER = 15f,   /* rL7: 7 pt past (still going) with the finger at most 50 pt past */ SLIDER_STRETCH = 0.643f,
            SLIDER_NEAR_END = 0.354f, SLIDER_THIN = 0.456f, SLIDER_SQUEEZE = 0.003f, SLIDER_FILL_TAPER = 6f;

    // ---- colours (dark mode, ARGB) ----
    /** tableCellGroupedBackgroundColor (0.110, 0.110, 0.118). */
    public static final int CELL_BG = 0xFF1C1C1E;
    /** labelColor (white) and secondaryLabelColor (0.922, 0.922, 0.961, 0.6); tertiary at 0.3. */
    public static final int LABEL = 0xFFFFFFFF, SECONDARY_LABEL = 0x99EBEBF5, TERTIARY_LABEL = 0x4DEBEBF5;
    /** separatorColor (0.329, 0.329, 0.345, 0.5). */
    public static final int SEPARATOR = 0x80545458;
    /** Switch track off (0.922, 0.922, 0.961, 0.298) and on (0.188, 0.82, 0.345). */
    public static final int SWITCH_OFF = 0x4CEBEBF5, SWITCH_ON = 0xFF30D158;
    /** Slider track (1, 1, 1, 0.1) and fill = the app tint (0, 0.569, 1). */
    public static final int SLIDER_TRACK = 0x1AFFFFFF, TINT = 0xFF0091FF;
    /** systemRed（深色，和上面的 systemGreen 同一套）：破壞性的動作列、衝突的按鍵。 */
    /** systemRed (dark), read from the user's iOS colour table (launcher style.rs, rL3 2026-12-05). */
    public static final int RED = 0xFFFF4245;

    // ---- the button -> menu morph (home-screen Edit menu, measured frame by frame) ----
    /** Menu: 250 wide, rows 35.67, 10 pt top / bottom inset, label at x 58, icon column centred at 37.25, corner 32. */
    public static final float MENU_W = 250f, MENU_ROW = 35.67f, MENU_INSET_V = 10f, MENU_LABEL_X = 58f, MENU_ICON_CX = 37.25f,
            MENU_RADIUS = 32f, MENU_TRAILING = 28f;
    /** UIButton pull-down rows (rK1 btnmenu / rA2 2026-12-10): the text at +28 with no check column, at +40.67 when the
     *  menu has checks — the checkmark (11.67 x 10) centred at +25.5; the trailing margin 28; group separators inset 24;
     *  the pointer highlight a capsule inset 10, the row's full height, about +0.12 on the glass under it. */
    public static final float MENU_TEXT_X = 28f, MENU_TEXT_X_CHECK = 40.67f, MENU_CHECK_CX = 25.5f, MENU_CHECK_W = 11.67f,
            MENU_SEPARATOR_INSET = 24f, MENU_HIGHLIGHT_INSET = 10f, MENU_HIGHLIGHT_A = 0.16f;
    /** Label at labelColor x 0.96. */
    public static final float MENU_LABEL_ALPHA = 0.96f;
    /** The menu's top sits 15 pt below the trigger, its near edge 2.33 pt outside the trigger's. */
    public static final float MENU_GAP = 15f, MENU_EDGE_OUT = 2.33f;
    /** Main progress p: open [0.75, 0.334], close [0.80, 0.495]. */
    public static final Ios.Spec MENU_OPEN = new Ios.Spec(0.75f, 0.334f), MENU_CLOSE = new Ios.Spec(0.80f, 0.495f);
    /** Menu centre y: open [0.53, 0.27]; close [0.845, 0.395] 42 ms late. */
    public static final Ios.Spec MENU_OPEN_Y = new Ios.Spec(0.53f, 0.27f), MENU_CLOSE_Y = new Ios.Spec(0.845f, 0.395f);
    public static final float MENU_CLOSE_Y_DELAY = 0.042f;
    /** Menu corner on open: R from 159.1 / 250 of the width down to 32 [0.75, 0.36], 61 ms late. */
    public static final Ios.Spec MENU_OPEN_CORNER = new Ios.Spec(0.75f, 0.36f);
    public static final float MENU_OPEN_CORNER_DELAY = 0.061f, MENU_OPEN_CORNER_START = 159.1f / 250f;
    /** Trigger width on open [1.0, 0.19] 14 ms late; trigger x open [0.75, 0.372] 19 ms early. */
    public static final Ios.Spec MENU_OPEN_TRIGGER_W = new Ios.Spec(1.0f, 0.19f), MENU_OPEN_TRIGGER_X = new Ios.Spec(0.75f, 0.372f);
    public static final float MENU_OPEN_TRIGGER_W_DELAY = 0.014f, MENU_OPEN_TRIGGER_X_DELAY = -0.019f;
    /** Trigger on close: x [0.82, 0.45] 2 ms late, y [0.745, 0.39] 4 ms late. */
    public static final Ios.Spec MENU_CLOSE_TRIGGER_X = new Ios.Spec(0.82f, 0.45f), MENU_CLOSE_TRIGGER_Y = new Ios.Spec(0.745f, 0.39f);
    public static final float MENU_CLOSE_TRIGGER_X_DELAY = 0.002f, MENU_CLOSE_TRIGGER_Y_DELAY = 0.004f;
    /** The height follows p one frame (12 ms) late. */
    public static final float MENU_BOUNDS_LAG = 0.012f;
    /** Merge radius (CASDFLayer.gaussianRadius): to 20 pt critically damped in 0.08 s (10 ms early), held 148 ms
     *  (open) / 72 ms (close), then down [1.0, 0.42]. */
    public static final float MENU_SMOOTH = 20f, MENU_SMOOTH_RISE_DELAY = -0.01f, MENU_SMOOTH_HOLD_OPEN = 0.148f, MENU_SMOOTH_HOLD_CLOSE = 0.072f;
    public static final Ios.Spec MENU_SMOOTH_RISE = new Ios.Spec(1.0f, 0.08f), MENU_SMOOTH_FALL = new Ios.Spec(1.0f, 0.42f);
    /** The menu starts as a 14 pt disc at the trigger's centre; the trigger ends as a 0.25 dot 20 pt inside the menu,
     *  22 / 66 of its width right of its centre; a close from the settled menu picks it up 0.4 pt outside the edge. */
    public static final float MENU_DISC = 14f, MENU_DOT_SCALE = 0.25f, MENU_DOT_RIGHT = 22f / 66f, MENU_DOT_INSIDE = 20f,
            MENU_DOT_PICKUP = -0.4f;
}
