package dev.s1mp1e.client.gui.widget;

import dev.s1mp1e.client.S1mp1eConfig;
import dev.s1mp1e.client.Setting;
import dev.s1mp1e.client.gui.GlassWidgets;
import dev.s1mp1e.client.gui.GuiAlpha;
import dev.s1mp1e.client.gui.ios.IosSpec;
import dev.s1mp1e.client.gui.ios.MorphPopover;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import static dev.s1mp1e.client.gui.ios.IosSpec.px;

/**
 * COLOR setting: an iOS colour well (a ring around the colour) that opens an HSV picker (saturation / value square,
 * hue bar, alpha bar) in a glass panel growing out of the well with the measured iOS button -> panel morph
 * ({@link MorphPopover}, the pull-down menus' morph) and shrinking back into it on close. The picker draws in
 * {@link #drawOverlay}, which the screen calls OUTSIDE the list scissor and in a later stratum, so it is never clipped
 * and always on top; it captures the mouse while open. The SV square is drawn as per-column vertical gradients
 * ({@code fillGradient} is vertical-only); hue / alpha are thin solid strips. Its content fades in with the morph.
 */
public final class ColorWidget extends Widget {
    private final Setting s;
    private MorphPopover pop;
    private int grab = 0;   // 0 none, 1 SV, 2 hue, 3 alpha
    private float H, S, V, A;

    private static final float PW = 108f, SVH = 64f, BARH = 12f, PAD = 7f;
    private static final float PANEL_W = PW + 2f * PAD, PANEL_H = 4f * PAD + SVH + 2f * BARH;

    public ColorWidget(Setting s) { this.s = s; }

    private boolean open() { return pop != null && !pop.closing(); }

    private float wellD() { return Math.max(4f, y1 - y0); }

    @Override public void draw(GuiGraphicsExtractor g, int mouseX, int mouseY, float pt, float alphaF) {
        // an iOS colour well: a ring around the colour circle, at the right edge of the row
        int a = Math.round(alphaF * 255f);
        float d = wellD(), cx = x1 - d / 2f, cy = (y0 + y1) / 2f, r = d / 2f;
        boolean on = open();
        GlassWidgets.fillRound(g, cx - r, cy - r, cx + r, cy + r, (Math.round(a * (on ? 0.95f : 0.45f)) << 24) | (on ? 0x0091FF : 0xFFFFFF), r);
        float gap = Math.max(1.5f, d * 0.12f);
        GlassWidgets.fillRound(g, cx - r + gap * 0.6f, cy - r + gap * 0.6f, cx + r - gap * 0.6f, cy + r - gap * 0.6f, (a << 24) | 0x1C1C1E, r - gap * 0.6f);
        int cur = s.colorValue;
        int ca = (cur >>> 24) & 0xFF; if (ca == 0) ca = 255;
        float ri = r - gap;
        GlassWidgets.fillRound(g, cx - ri, cy - ri, cx + ri, cy + ri, (Math.round(ca * alphaF) << 24) | (cur & 0xFFFFFF), ri);
    }

    @Override public void drawOverlay(GuiGraphicsExtractor g, int mouseX, int mouseY, float alphaF) {
        if (pop == null) return;
        if (!pop.begin(g)) { pop = null; grab = 0; return; }
        float p = pop.progress();
        if (p > 0.01f && pop.beginContent(g)) {
            GuiAlpha.push(Math.min(1f, p) * alphaF);
            try { drawPicker(g); } finally { GuiAlpha.pop(); }
            pop.endContent(g);
        }
        pop.end(g);
    }

    /** The picker in the panel's own coordinates (0..PANEL_W, 0..PANEL_H). */
    private void drawPicker(GuiGraphicsExtractor g) {
        float px = PAD, py = PAD;
        // --- SV square (x = saturation, y = value; per-column vertical gradient) ---
        float svy0 = py, svy1 = py + SVH;
        int STEP = 2;
        for (int i = 0; i < PW; i += STEP) {
            float sat = i / PW;
            int top = 0xFF000000 | hsvRgb(H, sat, 1f);
            GlassWidgets.gradientV(g, px + i, svy0, Math.min(px + i + STEP, px + PW), svy1, top, 0xFF000000);
        }
        // SV marker: a white ring around the colour
        float mx0 = px + S * PW, my0 = svy1 - V * SVH;
        GlassWidgets.fillRound(g, mx0 - 4f, my0 - 4f, mx0 + 4f, my0 + 4f, 0xFFFFFFFF, 4f);
        GlassWidgets.fillRound(g, mx0 - 2.5f, my0 - 2.5f, mx0 + 2.5f, my0 + 2.5f, 0xFF000000 | hsvRgb(H, S, V), 2.5f);

        // --- hue bar ---
        float hy0 = svy1 + PAD, hy1 = hy0 + BARH;
        for (int i = 0; i < PW; i += STEP) {
            int c = 0xFF000000 | hsvRgb(i / PW, 1f, 1f);
            GlassWidgets.fill(g, px + i, hy0, Math.min(px + i + STEP, px + PW), hy1, c);
        }
        thumb(g, px + H * PW, (hy0 + hy1) / 2f, 0xFF000000 | hsvRgb(H, 1f, 1f));

        // --- alpha bar (checker + the colour ramped in alpha) ---
        float ay0 = hy1 + PAD, ay1 = ay0 + BARH;
        int rgb = hsvRgb(H, S, V);
        for (int i = 0; i < PW; i += STEP) {
            boolean chk = ((int) (i / 6) % 2) == 0;
            GlassWidgets.fill(g, px + i, ay0, Math.min(px + i + STEP, px + PW), ay1, chk ? 0xFF808080 : 0xFF545454);
            int al = Math.round(i / PW * 255f);
            GlassWidgets.fill(g, px + i, ay0, Math.min(px + i + STEP, px + PW), ay1, (al << 24) | rgb);
        }
        thumb(g, px + A * PW, (ay0 + ay1) / 2f, (Math.round(A * 255f) << 24) | rgb);
    }

    /** A bar's thumb: a white ring with the picked colour inside. */
    private static void thumb(GuiGraphicsExtractor g, float x, float cy, int argb) {
        float r = BARH / 2f + 1f;
        GlassWidgets.fillRound(g, x - r, cy - r, x + r, cy + r, 0xFFFFFFFF, r);
        GlassWidgets.fillRound(g, x - r + 1.5f, cy - r + 1.5f, x + r - 1.5f, cy + r - 1.5f, argb, r - 1.5f);
    }

    private void syncFromSetting() {
        int cur = s.colorValue;
        int al = (cur >>> 24) & 0xFF; if (al == 0) al = 255;
        A = al / 255f;
        float[] hsv = rgbHsv(cur & 0xFFFFFF);
        H = hsv[0]; S = hsv[1]; V = hsv[2];
    }
    private void writeBack() {
        int rgb = hsvRgb(H, S, V);
        s.colorValue = (Math.round(A * 255f) << 24) | rgb;
        S1mp1eConfig.save();
    }

    private void openPicker() {
        syncFromSetting();
        float d = wellD(), cx = x1 - d / 2f, cy = (y0 + y1) / 2f;
        Minecraft mc = Minecraft.getInstance();
        pop = new MorphPopover(cx - d / 2f, cy - d / 2f, cx + d / 2f, cy + d / 2f, PANEL_W, PANEL_H, px(IosSpec.SECTION_RADIUS) * 0.75f,
                mc.getWindow().getGuiScaledWidth(), mc.getWindow().getGuiScaledHeight());
        grab = 0;
    }

    private void closePicker() {
        if (pop != null) pop.close();
        grab = 0;
    }

    @Override public boolean mouseClicked(int mx, int my, int btn) {
        if (btn != 0) return false;
        float d = wellD();
        boolean onWell = mx >= x1 - d && mx <= x1 && my >= y0 && my < y1;
        if (!open()) {
            if (onWell) { openPicker(); return true; }
            return false;
        }
        if (onWell) { closePicker(); return true; }   // the well toggles the picker
        float lx = mx - pop.left(), ly = my - pop.top();
        float svy0 = PAD, svy1 = PAD + SVH, hy0 = svy1 + PAD, hy1 = hy0 + BARH, ay0 = hy1 + PAD, ay1 = ay0 + BARH;
        boolean inX = lx >= PAD - 3f && lx <= PAD + PW + 3f;
        if (pop.progress() > 0.5f) {
            if (inX && ly >= svy0 && ly <= svy1) { grab = 1; applyGrab(mx, my); return true; }
            if (inX && ly >= hy0 - 2f && ly <= hy1 + 2f) { grab = 2; applyGrab(mx, my); return true; }
            if (inX && ly >= ay0 - 2f && ly <= ay1 + 2f) { grab = 3; applyGrab(mx, my); return true; }
        }
        // a click outside the panel closes it
        if (lx < 0 || lx > PANEL_W || ly < 0 || ly > PANEL_H) closePicker();
        return true;
    }
    private void applyGrab(int mx, int my) {
        if (pop == null) return;
        float lx = mx - pop.left(), ly = my - pop.top();
        float c = Math.max(0f, Math.min(1f, (lx - PAD) / PW));
        if (grab == 1) { S = c; V = Math.max(0f, Math.min(1f, 1f - (ly - PAD) / SVH)); }
        else if (grab == 2) H = c;
        else if (grab == 3) A = c;
        writeBack();
    }
    @Override public void mouseDragged(int mx, int my, int btn) { if (open() && grab != 0) applyGrab(mx, my); }
    @Override public void mouseReleased() { grab = 0; }

    @Override public boolean captures() { return open(); }
    @Override public boolean editing() { return open(); }
    @Override public void loseFocus() { closePicker(); }
    @Override public boolean keyPressed(int keyCode) {
        if (open() && keyCode == com.mojang.blaze3d.platform.InputConstants.KEY_ESCAPE) { closePicker(); return true; }
        return false;
    }

    // ---- HSV <-> RGB ----
    private static int hsvRgb(float h, float s, float v) {
        float r, g, b;
        int i = (int) (h * 6f) % 6; if (i < 0) i += 6;
        float f = h * 6f - (float) Math.floor(h * 6f);
        float p = v * (1 - s), q = v * (1 - f * s), t = v * (1 - (1 - f) * s);
        switch (i) {
            case 0: r = v; g = t; b = p; break;
            case 1: r = q; g = v; b = p; break;
            case 2: r = p; g = v; b = t; break;
            case 3: r = p; g = q; b = v; break;
            case 4: r = t; g = p; b = v; break;
            default: r = v; g = p; b = q;
        }
        return (Math.round(r * 255f) << 16) | (Math.round(g * 255f) << 8) | Math.round(b * 255f);
    }
    private static float[] rgbHsv(int rgb) {
        float r = ((rgb >> 16) & 0xFF) / 255f, g = ((rgb >> 8) & 0xFF) / 255f, b = (rgb & 0xFF) / 255f;
        float max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b)), d = max - min;
        float h = 0f;
        if (d > 1e-5f) {
            if (max == r) h = ((g - b) / d) % 6f;
            else if (max == g) h = (b - r) / d + 2f;
            else h = (r - g) / d + 4f;
            h /= 6f; if (h < 0) h += 1f;
        }
        float sv = max <= 0f ? 0f : d / max;
        return new float[] { h, sv, max };
    }
}
