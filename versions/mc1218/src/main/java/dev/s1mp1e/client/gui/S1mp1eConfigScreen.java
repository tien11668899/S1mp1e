package dev.s1mp1e.client.gui;

import com.seagull.liquidglass.client.render.ScreenTransition;
import com.seagull.liquidglass.client.animation.Fade;
import dev.s1mp1e.client.LayoutEditable;
import dev.s1mp1e.client.Module;
import dev.s1mp1e.client.ModuleManager;
import dev.s1mp1e.client.S1mp1eConfig;
import dev.s1mp1e.client.Setting;
import dev.s1mp1e.client.gui.widget.ToggleWidget;
import dev.s1mp1e.client.gui.widget.Widget;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import dev.s1mp1e.client.input.Input;
import dev.s1mp1e.client.input.CharacterEvent;
import dev.s1mp1e.client.input.KeyEvent;
import dev.s1mp1e.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * In-game liquid-glass config screen — 26.2 port of the mc1211 screen.
 *
 * <p>26.2 changes (layout, tuning and behaviour are otherwise identical to mc1211):
 * <ul>
 *   <li>{@code render(DrawContext)} → {@link #render}; vanilla now extracts the blurred background
 *       itself (in the stratum before ours), so there is no renderBackground / flush / backdrop re-grab here —
 *       the glass pipeline's backdrop is grabbed once per frame by {@code GuiRendererGrabMixin}.</li>
 *   <li>input arrives as {@link MouseButtonEvent} / {@link KeyEvent} / {@link CharacterEvent} records and is
 *       unpacked to the same ints the widgets used before;</li>
 *   <li>{@code shouldPause → isPauseScreen}, {@code close → onClose}, {@code client → minecraft.gui}.</li>
 * </ul>
 */
public final class S1mp1eConfigScreen extends Screen {

    private static final String[] TABS = { "Combat", "HUD", "Visual" };
    private static final String[] TAB_LABELS = { "戰鬥", "HUD", "視覺" };

    // --- Apple-style 4pt spacing grid: every inset/gap/size is a multiple of GRID ---
    private static final float GRID = 4f;    // base unit
    private static final float PAD  = 12f;   // 3·GRID  content inset from a panel/column edge
    private static final float GAP  = 8f;    // 2·GRID  gap between sibling sections
    private static final float HAIR = 4f;    // 1·GRID  fine inset (row edge / hairline offset)
    private static final float RAIL_W    = 160f; // 40·GRID  left module-rail width
    private static final float TAB_H     = 28f;  // 7·GRID
    private static final float CHIP_H    = 18f;   // header chips (smaller so the header spacing reads right)
    private static final float LABEL_COL = 96f;  // 24·GRID  setting-name column width
    private static final float ROW_MOD = 32f, ROW_SET = 28f;   // 8·GRID / 7·GRID
    private static final float TOGGLE_W = 40f, TOGGLE_H = 18f;  // track ~2.25:1 (wide/flat, matched to the iOS-26 clips)
    private static final float ROW_PILL_M = 6f;                // module-row highlight margin (uniform L/R + inter-row gap)
    private static final float TAB_PILL_H = 20f;               // highlight pill height (centred in the 28px tab row)

    private final Fade openFade = new Fade(0f, 150f);
    private final Fade pageFade = new Fade(1f, 130f);   // content cross-fade on tab switch
    private final Fade detailFade = new Fade(1f, 120f); // detail cross-fade on MODULE switch (name + settings + 編輯排版)
    private Module pendingSelect = null;                // module to select once the detail has faded out
    private final Anim tabSlide = new Anim(0f);
    private final Anim selSlide = new Anim(0f);
    private int tab = 0;
    private int pendingTab = -1;                        // tab to apply once the page has faded out
    private boolean closing;                            // close fade-out in progress
    private final List<Module> modules = new ArrayList<Module>();
    private final List<ToggleWidget> moduleToggles = new ArrayList<ToggleWidget>();
    private Module selected;
    private final List<Widget> settingWidgets = new ArrayList<Widget>();
    /** The settings that actually have a visible row, parallel to {@link #settingWidgets} (hidden
     *  settings are skipped, so this is NOT the same as {@code selected.settings}). */
    private final List<Setting> shownSettings = new ArrayList<Setting>();
    private float modScroll, setScroll, modScrollTarget, setScrollTarget;
    private long lastScrollNanos;

    private float px0, py0, px1, py1, railX1, listY0, listY1, detailX0, setY0, setY1;
    private final float[][] tabRect = new float[TABS.length][4];
    private final float[][] modRowRect = new float[64][4];
    private final float[] resetAllRect = new float[4];
    private final float[] editHudRect  = new float[4];
    private final float[] layoutRect   = new float[4];   // "編輯排版" — only for LayoutEditable modules

    /** Module to open on (its category tab + its detail page); consumed by the first {@link #init()}. */
    private Module initialFocus;

    public S1mp1eConfigScreen() { super(Component.literal("S1mp1e")); }

    /** Opens straight onto {@code focus}: its category tab selected and its settings shown (deep link). */
    public S1mp1eConfigScreen(Module focus) { this(); this.initialFocus = focus; }

    @Override protected void init() {
        // Opened by a screen switch that is cross-dissolving: be complete underneath the dissolve from the first frame
        // (fading in here too would show the background through both). Otherwise (resize, no dissolve) fade in.
        if (ScreenOpenFade.held()) { openFade.snap(1f); } else { openFade.snap(0f); openFade.to(1f); }
        Module focus = initialFocus;
        initialFocus = null;   // only the first init (a resize re-runs init and must keep the user's place)
        int focusTab = focus == null ? -1 : categoryIndex(focus.category);
        if (focusTab >= 0) { tab = focusTab; tabSlide.snap(focusTab); applySelect(focus); }
        rebuildTab();
        if (focusTab >= 0) {   // scroll the rail so the focused row is in view
            layout();
            int idx = modules.indexOf(focus);
            float view = listY1 - listY0;
            if (idx >= 0) modScroll = modScrollTarget = clampScroll((idx + 1) * ROW_MOD - view, modules.size() * ROW_MOD, view);
        }
    }

    private static int categoryIndex(String category) {
        for (int i = 0; i < TABS.length; i++) if (TABS[i].equalsIgnoreCase(category)) return i;
        return -1;
    }
    @Override public boolean isPauseScreen() { return true; }

    private void rebuildTab() {
        modules.clear(); moduleToggles.clear();
        modules.addAll(ModuleManager.byCategory(TABS[tab]));
        for (Module m : modules) moduleToggles.add(ToggleWidget.forModule(m));
        // tab switch already cross-fades the whole page (pageFade) — swap the detail immediately, no extra fade.
        if (selected == null || !modules.contains(selected)) applySelect(modules.isEmpty() ? null : modules.get(0));
        selSlide.snap(Math.max(0, modules.indexOf(selected)));
        detailFade.snap(1f); pendingSelect = null;
        modScroll = modScrollTarget = 0;
    }

    /** Public entry: slides the left pill immediately, cross-fades the RIGHT detail when the module changes. */
    private void selectModule(Module m) {
        if (m == null) { applySelect(null); detailFade.snap(1f); pendingSelect = null; return; }
        int idx = modules.indexOf(m);
        if (idx >= 0) selSlide.to(idx);                 // left highlight slides to the new row right away
        if (selected == null || m == selected) {        // first pick / re-pick: no fade
            applySelect(m); detailFade.snap(1f); pendingSelect = null;
        } else {
            pendingSelect = m; detailFade.to(0f);        // fade the detail out; render() swaps once faded
        }
    }

    /** Actually swap the detail content (settings widgets) to module {@code m}. */
    private void applySelect(Module m) {
        selected = m;
        settingWidgets.clear();
        shownSettings.clear();
        if (m != null) for (Setting s : m.settings) {
            if (s.hidden) continue;   // persisted but not shown (e.g. per-key Keystrokes positions)
            Widget w = SettingWidgets.forSetting(s);
            if (w != null) { settingWidgets.add(w); shownSettings.add(s); }
        }
        setScroll = setScrollTarget = 0;
    }

    private void easeScroll() {
        long now = net.minecraft.Util.getNanos();
        float dt = lastScrollNanos == 0L ? 0f : (now - lastScrollNanos) / 1.0e9f;
        lastScrollNanos = now;
        if (dt > 0.1f) dt = 0.1f;
        float k = 1f - (float) Math.exp(-dt / 0.09f);
        modScroll += (modScrollTarget - modScroll) * k;
        setScroll += (setScrollTarget - setScroll) * k;
        if (Math.abs(modScrollTarget - modScroll) < 0.25f) modScroll = modScrollTarget;
        if (Math.abs(setScrollTarget - setScroll) < 0.25f) setScroll = setScrollTarget;
    }

    private static float clampScroll(float v, float content, float view) {
        float max = Math.max(0f, content - view);
        return v < 0 ? 0 : (v > max ? max : v);
    }

    private void layout() {
        float pw = Math.min(470f, width - 40f), ph = Math.min(300f, height - 40f);
        px0 = (width - pw) / 2f; py0 = (height - ph) / 2f; px1 = px0 + pw; py1 = py0 + ph;
        railX1 = px0 + RAIL_W;

        // tabs span the rail, PAD inset each side, PAD below the panel top
        float tabY = py0 + PAD, tw = (railX1 - px0 - 2f * PAD) / TABS.length;
        for (int i = 0; i < TABS.length; i++) {
            float tx0 = px0 + PAD + i * tw;
            tabRect[i][0] = tx0; tabRect[i][1] = tabY; tabRect[i][2] = tx0 + tw; tabRect[i][3] = tabY + TAB_H;
        }
        listY0 = tabY + TAB_H + GAP; listY1 = py1 - PAD;
        for (int i = 0; i < modules.size() && i < modRowRect.length; i++) {
            float r0 = listY0 - modScroll + i * ROW_MOD, r1 = r0 + ROW_MOD;   // full pitch cell (content centres at r0+16)
            modRowRect[i][0] = px0 + HAIR; modRowRect[i][1] = r0; modRowRect[i][2] = railX1 - HAIR; modRowRect[i][3] = r1;
            float cy = (r0 + r1) / 2f;
            // toggle pulled in by ROW_PILL_M so its right edge sits inside the highlight pill (aligns with the tab band)
            moduleToggles.get(i).setBounds(railX1 - PAD - ROW_PILL_M - TOGGLE_W, cy - TOGGLE_H / 2f, railX1 - PAD - ROW_PILL_M, cy + TOGGLE_H / 2f);
        }

        detailX0 = railX1 + PAD;
        // detail header row: chips CENTRED in the same TAB_H band as the left tabs (so header + tabs are same height)
        float chipY = py0 + PAD + (TAB_H - CHIP_H) / 2f;
        resetAllRect[0] = px1 - PAD - chipW("重置全部"); resetAllRect[1] = chipY; resetAllRect[2] = px1 - PAD; resetAllRect[3] = chipY + CHIP_H;
        editHudRect[0] = resetAllRect[0] - GAP - chipW("編輯 HUD"); editHudRect[1] = resetAllRect[1]; editHudRect[2] = resetAllRect[0] - GAP; editHudRect[3] = resetAllRect[3];
        layoutRect[0] = editHudRect[0] - GAP - chipW("編輯排版"); layoutRect[1] = editHudRect[1]; layoutRect[2] = editHudRect[0] - GAP; layoutRect[3] = editHudRect[3];
        // detail list starts level with the module list (both = tabs bottom + GAP) so the two dividers line up
        setY0 = py0 + PAD + TAB_H + GAP; setY1 = py1 - PAD;
        for (int i = 0; i < settingWidgets.size(); i++) {
            Widget w = settingWidgets.get(i);
            float r0 = setY0 - setScroll + i * ROW_SET, r1 = r0 + ROW_SET;
            if (w instanceof ToggleWidget) {
                float cy = (r0 + r1) / 2f;
                w.setBounds(px1 - PAD - TOGGLE_W, cy - TOGGLE_H / 2f, px1 - PAD, cy + TOGGLE_H / 2f);
            } else {
                w.setBounds(detailX0 + LABEL_COL, r0 + GRID + 1f, px1 - PAD, r1 - GRID - 1f);
            }
        }
    }

    private float chipW(String s) { return GlassWidgets.strW(s) + 12f; }

    @Override public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        // Close fade-out: onClose() starts the fade; once it reaches 0 we actually dismiss.
        if (closing) {
            if (openFade.value() <= 0.02f) { super.onClose(); return; }
        } else {
            openFade.to(1f);
        }
        // Tab page cross-fade: swap the tab only once the old page has faded out, then fade in.
        if (pendingTab >= 0 && pageFade.value() <= 0.05f) {
            tab = pendingTab; pendingTab = -1; rebuildTab(); pageFade.to(1f);
        }
        float a  = Math.max(0.001f, openFade.value());
        float pa = a * pageFade.value();   // page-content alpha (dips during a tab switch)
        // module cross-fade: swap the detail once it's faded out, then fade it back in.
        if (pendingSelect != null && detailFade.value() <= 0.05f) {
            applySelect(pendingSelect); pendingSelect = null; detailFade.to(1f);
        }
        float da = pa * detailFade.value();   // detail alpha (name + settings + 編輯排版; shared chips stay at pa)
        // (26.2: vanilla already extracted the blurred background in the previous stratum.)
        GlassWidgets.resetScissorMirror();
        easeScroll();
        layout();

        // corner capped at the small-window size (14 px): the size-relative 0.19 corner grew too round fullscreen
        GlassWidgets.panel(g, px0, py0, px1, py1, a, Math.min(14.0F, Math.min(px1 - px0, py1 - py0) * 0.0475F), 0.16F);
        // a is openFade 0..1 (a FLOAT) — must scale to a 0..255 alpha byte, else
        // round(a*0.15) is 0 for all a and the dividers never render.
        int div = (Math.round(a * 0.15f * 255f) << 24) | 0xFFFFFF;
        GlassWidgets.fill(g, railX1, py0 + PAD, railX1 + 1, py1 - PAD, div);            // vertical rail
        GlassWidgets.fill(g, px0 + PAD, listY0 - GAP, railX1 - PAD, listY0 - GAP + 1, div); // under tabs
        GlassWidgets.fill(g, detailX0, setY0 - GAP, px1 - PAD, setY0 - GAP + 1, div);       // under detail title

        // tabs — sliding highlight (a pill vertically CENTRED in the tab row, not the
        // full row height, so it doesn't sit low against the divider) + label cross-fade
        float tw = tabRect[0][2] - tabRect[0][0];
        float tp = tabSlide.value();
        float hx0 = tabRect[0][0] + tp * tw;
        float tcy = (tabRect[0][1] + tabRect[0][3]) / 2f;
        GlassWidgets.capsule(g, hx0 + 2, tcy - TAB_PILL_H / 2f, hx0 + tw - 2, tcy + TAB_PILL_H / 2f, 1f, 0.6f, a, true);
        for (int i = 0; i < TABS.length; i++) {
            float[] r = tabRect[i];
            float prox = Math.max(0f, 1f - Math.abs(tp - i));
            GlassWidgets.label(g, TAB_LABELS[i], r[0] + (r[2] - r[0] - GlassWidgets.strW(TAB_LABELS[i])) / 2f,
                    (r[1] + r[3]) / 2f - GlassWidgets.fontH() / 2f, lerpRGB(0x9A9AA0, 0xFFFFFF, prox), a);
        }

        // module list (scissor-clipped, sliding selection highlight) — content at pa so
        // the whole page cross-fades on a tab switch
        GlassWidgets.enableScissor(g, (int) px0, (int) listY0, (int) railX1, (int) listY1);
        float sp = selSlide.value();
        if (!modules.isEmpty()) {
            // Pill centred in the pitch cell with a UNIFORM margin: left/right = ROW_PILL_M
            // and inter-row gap = ROW_PILL_M (height = ROW_MOD - M, inset M/2 top+bottom),
            // so the spacing looks the same horizontally and vertically, and it stays
            // centred on the row's label/toggle (cell centre).
            float rowTop = listY0 - modScroll + sp * ROW_MOD;
            float sr0 = rowTop + ROW_PILL_M / 2f, sr1 = rowTop + ROW_MOD - ROW_PILL_M / 2f;
            // pill L/R aligned with the tab band (px0+PAD .. railX1-PAD), same as the tabs above
            GlassWidgets.capsule(g, px0 + PAD, sr0, railX1 - PAD, sr1, 0.4f, 0.5f, pa, true);
        }
        int rows = Math.min(modules.size(), modRowRect.length);
        for (int i = 0; i < rows; i++) {
            float[] r = modRowRect[i];
            Module m = modules.get(i);
            float prox = Math.max(0f, 1f - Math.abs(sp - i));
            // text pulled in by ROW_PILL_M so it sits inside the pill (which aligns with the tab band)
            GlassWidgets.label(g, Lang.module(m.name), px0 + PAD + ROW_PILL_M, (r[1] + r[3]) / 2f - GlassWidgets.fontH() / 2f,
                    lerpRGB(0xE0E0E6, 0xFFFFFF, prox), pa);
            moduleToggles.get(i).draw(g, mouseX, mouseY, delta, pa);
        }
        GlassWidgets.disableScissor(g);

        // detail (page content at pa)
        if (selected != null) {
            GlassWidgets.label(g, Lang.module(selected.name), detailX0,
                    py0 + PAD + TAB_H / 2f - GlassWidgets.fontH() / 2f, 0xF5F5F7, da);
            // shared header chips persist (drawn at pa) so they don't flicker when the module changes...
            drawChip(g, "重置全部", resetAllRect, mouseX, mouseY, pa, 0xFFFFFF);
            drawChip(g, "編輯 HUD", editHudRect, mouseX, mouseY, pa, 0x0A84FF);
            // ...but 編輯排版 is module-specific, so it fades in/out with the detail (da).
            if (selected instanceof LayoutEditable) drawChip(g, "編輯排版", layoutRect, mouseX, mouseY, da, 0x30D158);
            GlassWidgets.enableScissor(g, (int) detailX0, (int) setY0, (int) (px1 - PAD), (int) setY1);
            for (int i = 0; i < settingWidgets.size(); i++) {
                Setting s = shownSettings.get(i);
                Widget w = settingWidgets.get(i);
                float cy = (w.y0 + w.y1) / 2f;
                GlassWidgets.label(g, Lang.setting(s.name), detailX0, cy - GlassWidgets.fontH() / 2f, 0xC7C7CC, da);
                w.draw(g, mouseX, mouseY, delta, da);
            }
            GlassWidgets.disableScissor(g);
        }

        // iOS-26 scroll-edge over each list's top/bottom; each end fades in with how far
        // that end can still scroll. (26.2: dim-only — see GlassWidgets.scrollEdges.)
        // EXT = 2× the panel corner radius (~14) so the fade band matches the panel corner.
        final float EXT = 28f;
        float modMax = Math.max(0f, modules.size() * ROW_MOD - (listY1 - listY0));
        GlassWidgets.scrollEdges(g, px0 + HAIR, listY0, railX1 - HAIR, listY1, EXT,
                                 modScroll / EXT, (modMax - modScroll) / EXT, a);
        if (selected != null) {
            float setMax = Math.max(0f, settingWidgets.size() * ROW_SET - (setY1 - setY0));
            GlassWidgets.scrollEdges(g, detailX0, setY0, px1 - PAD, setY1, EXT,
                                     setScroll / EXT, (setMax - setScroll) / EXT, a);
        }

        // widget overlays (colour picker popup) LAST + unclipped, in their own stratum so they sit on top.
        if (selected != null) {
            g.nextStratum();
            for (Widget w : settingWidgets) w.drawOverlay(g, mouseX, mouseY, da);
        }
    }

    private void drawChip(GuiGraphics g, String text, float[] r, int mx, int my, float a, int rgb) {
        boolean hover = GlassWidgets.inside(mx, my, r[0], r[1], r[2], r[3]);
        GlassWidgets.capsule(g, r[0], r[1], r[2], r[3], 0.5f, hover ? 0.7f : 0.3f, a, true);
        GlassWidgets.label(g, text, r[0] + (r[2] - r[0] - GlassWidgets.strW(text)) / 2f,
                (r[1] + r[3]) / 2f - GlassWidgets.fontH() / 2f, rgb, a);
    }

    @Override public boolean mouseClicked(double mouseX, double mouseY, int button) {
        MouseButtonEvent event = Input.mouse(mouseX, mouseY, button); boolean doubleClick = false;
        try {
            return s1mp1e$routeClick(event, doubleClick);
        } finally {
            for (Widget w : settingWidgets) w.clickDispatched();
        }
    }

    private boolean s1mp1e$routeClick(MouseButtonEvent event, boolean doubleClick) {
        int mx = (int) event.x(), my = (int) event.y(), btn = event.button();
        layout();
        // Commit/close any text-editing widget (slider type-in) when clicking off it.
        for (Widget w : settingWidgets)
            if (w.editing() && !w.captures() && !GlassWidgets.inside(mx, my, w.x0, w.y0, w.x1, w.y1)) w.loseFocus();
        for (Widget w : settingWidgets) if (w.captures()) { w.mouseClickedPrecise(event.x(), event.y(), btn); return true; }
        for (Widget w : moduleToggles) if (w.captures()) { w.mouseClickedPrecise(event.x(), event.y(), btn); return true; }
        // Tab switch: slide the highlight now, but fade the page out first — render()
        // swaps to the new tab once pageFade hits 0, then fades it back in.
        for (int i = 0; i < TABS.length; i++) if (hit(tabRect[i], mx, my)) {
            if (i != tab && pendingTab != i) { tabSlide.to(i); pendingTab = i; pageFade.to(0f); }
            return true;
        }
        if (GlassWidgets.inside(mx, my, px0, listY0, railX1, listY1)) {
            int rows = Math.min(modules.size(), modRowRect.length);
            for (int i = 0; i < rows; i++) {
                if (moduleToggles.get(i).mouseClickedPrecise(event.x(), event.y(), btn)) return true;
                if (hit(modRowRect[i], mx, my)) { selectModule(modules.get(i)); return true; }
            }
            return true;
        }
        if (selected != null) {
            if (selected instanceof LayoutEditable && hit(layoutRect, mx, my)) {
                this.minecraft.setScreen(((LayoutEditable) selected).openLayoutEditor()); return true;
            }
            if (hit(editHudRect, mx, my)) { this.minecraft.setScreen(new S1mp1eHudEditScreen()); return true; }
            if (hit(resetAllRect, mx, my)) { for (Setting s : selected.settings) s.reset(); S1mp1eConfig.save(); return true; }
            if (GlassWidgets.inside(mx, my, detailX0, setY0, px1 - PAD, setY1)) {
                for (Widget w : settingWidgets) if (w.mouseClickedPrecise(event.x(), event.y(), btn)) return true;
                return true;
            }
        }
        return super.mouseClicked(event.x(), event.y(), event.button());
    }

    @Override public boolean mouseDragged(double mouseX, double mouseY, int button, double dx, double dy) {
        MouseButtonEvent event = Input.mouse(mouseX, mouseY, button);
        for (Widget w : settingWidgets) w.mouseDraggedPrecise(event.x(), event.y(), event.button());
        for (Widget w : moduleToggles) w.mouseDraggedPrecise(event.x(), event.y(), event.button());
        return true;
    }

    @Override public boolean mouseReleased(double mouseX, double mouseY, int button) {
        MouseButtonEvent event = Input.mouse(mouseX, mouseY, button);
        for (Widget w : settingWidgets) w.mouseReleased(event.button());
        for (Widget w : moduleToggles) w.mouseReleased(event.button());
        return super.mouseReleased(event.x(), event.y(), event.button());
    }

    @Override public boolean mouseScrolled(double mxd, double myd, double dx, double dy) {
        int mx = (int) mxd, my = (int) myd;
        float step = (float) (-dy * ROW_SET);
        if (GlassWidgets.inside(mx, my, px0, listY0, railX1, listY1)) {
            modScrollTarget = clampScroll(modScrollTarget + step, modules.size() * ROW_MOD, listY1 - listY0);
        } else if (selected != null) {
            setScrollTarget = clampScroll(setScrollTarget + step, settingWidgets.size() * ROW_SET, setY1 - setY0);
        }
        return true;
    }

    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        KeyEvent event = Input.key(key, scanCode, modifiers);
        int keyCode = event.key();
        // A widget in text/picker edit mode gets first dibs (Enter/Esc/Backspace) so ESC
        // closes the editor instead of the whole screen.
        for (Widget w : settingWidgets) if (w.editing() && w.keyPressed(keyCode)) return true;
        if (event.isEscape() || keyCode == S1mp1eConfig.getMenuKey()) { this.onClose(); return true; }
        return super.keyPressed(event.key(), event.scancode(), event.modifiers());
    }

    @Override public boolean charTyped(char typed, int modifiers) {
        CharacterEvent event = Input.character(typed, modifiers);
        int cp = event.codepoint();
        if (Character.isBmpCodePoint(cp)) {
            char chr = (char) cp;
            for (Widget w : settingWidgets) if (w.editing() && w.charTyped(chr)) return true;
        }
        return super.charTyped((char) event.codepoint(), event.modifiers());
    }

    // Don't dismiss instantly — start the fade-out; render() calls super.onClose() once
    // openFade reaches 0 (the close animation).
    @Override public void onClose() {
        if (closing) return;
        S1mp1eConfig.save();
        // With the screen cross-dissolve available, switch now: the dissolve fades this (still complete) screen into
        // whatever is behind. Fading out first would dip to the bare background and then pop the next screen in.
        if (ScreenTransition.canDissolve()) { super.onClose(); return; }
        closing = true;
        openFade.to(0f);
    }

    private boolean hit(float[] r, int mx, int my) { return GlassWidgets.inside(mx, my, r[0], r[1], r[2], r[3]); }

    private static int lerpRGB(int c0, int c1, float t) {
        int r = (int) (((c0 >> 16) & 255) + (((c1 >> 16) & 255) - ((c0 >> 16) & 255)) * t);
        int g = (int) (((c0 >> 8) & 255) + (((c1 >> 8) & 255) - ((c0 >> 8) & 255)) * t);
        int b = (int) ((c0 & 255) + ((c1 & 255) - (c0 & 255)) * t);
        return (r << 16) | (g << 8) | b;
    }
}
