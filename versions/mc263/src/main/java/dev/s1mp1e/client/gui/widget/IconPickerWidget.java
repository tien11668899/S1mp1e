package dev.s1mp1e.client.gui.widget;

import com.seagull.liquidglass.client.mixin.GuiGraphicsExtractorAccessor;
import com.seagull.liquidglass.client.render.GlassPipeline;
import com.seagull.liquidglass.client.render.RoundRectRenderState;
import dev.s1mp1e.client.gui.GlassFont;
import dev.s1mp1e.client.gui.GlassWidgets;
import dev.s1mp1e.client.waypoint.WaypointIcons;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import static dev.s1mp1e.client.gui.ios.IosSpec.px;

/**
 * 路徑點的圖示選擇（iOS「提醒事項」選清單圖示那種一格格的圓）：一列放 {@code perRow} 個圓，每個圓裡一個圖示
 * （{@link WaypointIcons}）。選中的那個填路徑點自己的顏色、外面一圈白邊；其他的是深灰底。點一下就換。
 * 一列只放得下幾個，所以 WaypointScreen 用好幾列（{@code from} .. {@code to}）排滿；這一列的寬度是整個儲存格（{@link #wide}）。
 */
public final class IconPickerWidget extends Widget {

    public interface Model {
        /** 現在用的圖示 id。 */
        String selected();
        void pick(String id);
        /** 路徑點的顏色（選中的圓填這個）。 */
        int colour();
        /** 「字」那一格要寫的字（名稱的第一個字）。 */
        String letter();
    }

    private final Model model;
    private final int from, to, perRow;
    private int hover = -1;

    public IconPickerWidget(Model model, int from, int to, int perRow) {
        this.model = model;
        this.from = from;
        this.to = Math.min(to, WaypointIcons.IDS.length);
        this.perRow = perRow;
    }

    @Override public boolean wide() { return true; }

    private float slotW() { return (x1 - x0) / perRow; }

    private float diameter() { return Math.min(Math.min(slotW() * 0.78F, (y1 - y0) * 1.05F), px(30F)); }

    private int slotAt(int mx, int my) {
        if (my < y0 - px(2F) || my >= y1 + px(2F) || mx < x0 || mx >= x1) return -1;
        int i = from + (int) ((mx - x0) / slotW());
        return i < to ? i : -1;
    }

    private void circle(GuiGraphicsExtractor g, float cx, float cy, float r, int argb) {
        if (GlassPipeline.ensureReady() && GlassPipeline.roundUsable()) {
            ((GuiGraphicsExtractorAccessor) g).liquidglass$guiRenderState().addGuiElement(new RoundRectRenderState(
                    GlassPipeline.round(), g.pose(), cx - r, cy - r, cx + r, cy + r, r, argb, null));
        } else {
            g.fill(Math.round(cx - r), Math.round(cy - r), Math.round(cx + r), Math.round(cy + r), argb);
        }
    }

    @Override public void draw(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta, float alpha) {
        if (alpha <= 0.01F) return;
        hover = slotAt(mouseX, mouseY);
        String sel = model.selected();
        float sw = slotW(), d = diameter(), r = d / 2F, cy = (y0 + y1) / 2F;
        int a = Math.round(alpha * 255F);
        for (int i = from; i < to; i++) {
            float cx = x0 + sw * (i - from + 0.5F);
            String id = WaypointIcons.IDS[i];
            boolean on = id.equals(sel);
            boolean hov = i == hover;
            if (on) {
                // 選中：外面一圈白邊、中間隔一道深色的縫（iOS 的選取圈）
                circle(g, cx, cy, r + px(3F), (a << 24) | 0xFFFFFF);
                circle(g, cx, cy, r + px(1.5F), (a << 24) | 0x1C1C1E);
            }
            int fill = on ? (model.colour() & 0xFFFFFF) : hov ? 0x48484A : 0x3A3A3C;
            circle(g, cx, cy, r, (a << 24) | fill);
            int ia = Math.round(alpha * (on || hov ? 255F : 215F));
            int ic = on ? WaypointIcons.onColour(model.colour()) & 0xFFFFFF : 0xFFFFFF;   // 很淺的底（白）上用深色
            if ("letter".equals(id)) {
                String s = model.letter();
                float fh = GlassWidgets.fontH();
                GlassFont.draw(g, s, cx - GlassFont.width(s) / 2F, cy - fh / 2F, ic, ia / 255F, false);
            } else {
                WaypointIcons.drawIcon(g, id, cx, cy, d * 0.56F, (ia << 24) | ic);
            }
        }
    }

    @Override public boolean mouseClicked(int mx, int my, int btn) {
        if (btn != 0) return false;
        int i = slotAt(mx, my);
        if (i < 0) return false;
        model.pick(WaypointIcons.IDS[i]);
        return true;
    }

    /** 滑鼠下的那一格的名稱（列的提示文字用）。 */
    public String hoverName() {
        return hover >= 0 ? WaypointIcons.NAMES[hover] : null;
    }
}
