package dev.s1mp1e.client.gui.widget;

import com.seagull.liquidglass.client.render.SfIcons;
import dev.s1mp1e.client.S1mp1eConfig;
import dev.s1mp1e.client.Setting;
import dev.s1mp1e.client.gui.GlassFont;
import dev.s1mp1e.client.gui.GlassWidgets;
import dev.s1mp1e.client.gui.Lang;
import dev.s1mp1e.client.gui.ios.IosSpec;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import static dev.s1mp1e.client.gui.ios.IosSpec.px;

/**
 * A choice as an iOS 26 pull-down button in a list cell: the current value in secondary-label grey with the up/down
 * chevrons after it, right-aligned in the cell. A click asks the screen to open the menu ({@link #takeMenuRequest})
 * — the menu grows out of this button with the measured iOS morph (dev.s1mp1e.client.gui.ios.PullDownMenu) and hides
 * the button while it covers it ({@link #hidden}). The choices come from a {@link Model}: a MODE {@link Setting} of the
 * S1mp1e config, or any other list (the Sodium settings' enums).
 */
public final class PullDownWidget extends Widget {

    /** The choices and the current one. */
    public interface Model {
        String[] labels();
        int selected();
        void pick(int index);
    }

    /** The S1mp1e MODE setting behind this button, or null for another model. */
    public final Setting setting;
    private final Model model;
    /** Set by the screen while a menu grown from this button is up (the morph draws the label meanwhile). */
    public boolean hidden;
    private boolean wantsMenu;

    public PullDownWidget(final Setting s) {
        this.setting = s;
        this.model = new Model() {
            @Override public String[] labels() {
                String[] out = new String[s.modes.length];
                for (int i = 0; i < out.length; i++) out[i] = Lang.mode(s.modes[i]);
                return out;
            }
            @Override public int selected() {
                for (int i = 0; i < s.modes.length; i++) if (s.modes[i].equals(s.modeValue)) return i;
                return -1;
            }
            @Override public void pick(int i) {
                if (i >= 0 && i < s.modes.length) { s.setMode(s.modes[i]); S1mp1eConfig.save(); }
            }
        };
    }

    public PullDownWidget(Model model) {
        this.setting = null;
        this.model = model;
    }

    public String valueText() {
        String[] l = model.labels();
        int i = model.selected();
        return i >= 0 && i < l.length ? l[i] : "";
    }

    public String[] itemLabels() { return model.labels(); }

    public int selectedIndex() { return model.selected(); }

    /** A menu row was picked. */
    public void pick(int index) { model.pick(index); }

    private float chevronW() { return px(9f); }

    /** The button's box (text + chevrons + an 8 pt margin around), 28 pt tall, centred in the row. */
    public float[] triggerBox() {
        float tw = GlassWidgets.strW(valueText()) + px(4f) + chevronW();
        float cy = (y0 + y1) / 2f, hh = px(28f) / 2f;
        return new float[] { x1 - tw - px(8f), cy - hh, x1 + px(8f), cy + hh };
    }

    @Override public void draw(GuiGraphicsExtractor g, int mouseX, int mouseY, float pt, float alpha) {
        if (hidden || alpha <= 0.01f) return;
        float[] b = triggerBox();
        paintLabel(g, (b[0] + b[2]) / 2f, (y0 + y1) / 2f, 1f, alpha);
    }

    /** The value and the up/down chevrons, centred at (cx, cy) and scaled by k — the button's look, also used by the menu
     *  morph while the menu covers the button. */
    public void paintLabel(GuiGraphicsExtractor g, float cx, float cy, float k, float alpha) {
        String v = valueText();
        float cw = chevronW(), fh = GlassWidgets.fontH(), tw = GlassWidgets.strW(v) + px(4f) + cw;
        int sec = IosSpec.SECONDARY_LABEL;
        float a = alpha * ((sec >>> 24) / 255f);
        int argb = ((int) (a * 255f) << 24) | (sec & 0xFFFFFF);
        g.pose().pushMatrix();
        if (Math.abs(k - 1f) < 0.002f) {
            // at rest: the origin on the physical pixel grid (the text then sits on whole GUI px from it); a fractional
            // origin resamples the glyphs and blurs them
            float gs = Math.max(1, net.minecraft.client.Minecraft.getInstance().getWindow().getGuiScale());
            g.pose().translate(Math.round(cx * gs) / gs, Math.round(cy * gs) / gs);
        } else {
            g.pose().translate(cx, cy);
        }
        g.pose().scale(k, k);
        float x0 = -tw / 2f;
        GlassFont.draw(g, v, x0, -fh / 2f, sec & 0xFFFFFF, a, false);
        // chevron.up.chevron.down: the two halves stacked
        float chh = px(5.5f), xr = tw / 2f;
        SfIcons.drawGlyph(g, "chevron.up", xr - cw, -chh - px(0.5f), xr, -px(0.5f), argb);
        SfIcons.drawGlyph(g, "chevron.down", xr - cw, px(0.5f), xr, chh + px(0.5f), argb);
        g.pose().popMatrix();
    }

    @Override public boolean mouseClicked(int mx, int my, int btn) {
        float[] b = triggerBox();
        if (btn != 0 || mx < b[0] || mx >= b[2] || my < y0 || my >= y1) return false;
        wantsMenu = true;
        return true;
    }

    /** True once after a click on the button: the screen opens the menu and clears it. */
    public boolean takeMenuRequest() {
        boolean w = wantsMenu;
        wantsMenu = false;
        return w;
    }

    @Override public void clickDispatched() { }
}
