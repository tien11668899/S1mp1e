package dev.s1mp1e.client.gui.ios;

import com.seagull.liquidglass.client.animation.Ios;
import com.seagull.liquidglass.client.render.SfIcons;
import dev.s1mp1e.client.gui.GlassFont;
import dev.s1mp1e.client.gui.GlassWidgets;
import dev.s1mp1e.client.gui.Motion;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import java.util.function.IntConsumer;

import static dev.s1mp1e.client.gui.ios.IosSpec.px;

/**
 * An iOS 26 pull-down menu: a {@link MorphPopover} (the measured button -> menu morph) holding one row per item, with the
 * check mark on the current one and a platter under the pointer; the rows fade in as the menu grows, the trigger's label
 * fades out. One instance per open menu; the screen calls {@link #render} every frame while {@link #visible()} and routes
 * the mouse and Esc to it first. Render thread only.
 */
public final class PullDownMenu {

    /** Draws the trigger's label centred at (cx, cy), scaled by k, at alpha a (the button's own drawing). */
    public interface TriggerPainter { void paint(GuiGraphicsExtractor g, float cx, float cy, float k, float a); }

    private final String[] labels;
    private final int selected;
    /** Grouped menus ({@link #sections}): a check on each of these, every row's top / height (pt). */
    private boolean[] checked;
    private float[] tops, heights;
    private final IntConsumer onPick;
    private final TriggerPainter triggerPainter;
    private final MorphPopover pop;

    private int hover = -1;
    private final Motion.Spring hoverY = new Motion.Spring(Ios.TAB_TRACK, 0f);
    private final Motion.Spring hoverA = new Motion.Spring(Ios.QUICK, 0f);
    private final Motion.Clock clock = new Motion.Clock();
    private boolean hoverPlaced;

    /**
     * @param labels         the items, top to bottom
     * @param selected       the item with the check mark (-1 for none)
     * @param tx0            trigger box (GUI px)
     * @param triggerPainter draws the trigger's label (the morph draws it while the menu covers the trigger)
     * @param screenW        screen size, to keep the menu on screen (it opens upward when there is no room below)
     */
    public PullDownMenu(String[] labels, int selected, IntConsumer onPick, float tx0, float ty0, float tx1, float ty1,
                        TriggerPainter triggerPainter, float screenW, float screenH) {
        this.labels = labels;
        this.selected = selected;
        this.onPick = onPick;
        this.triggerPainter = triggerPainter;
        // size: iOS's 250 pt, wider when a label needs it (label at 58 pt, 16 pt trailing)
        float need = 0f;
        for (String l : labels) need = Math.max(need, GlassWidgets.strW(l));
        float w = Math.max(px(IosSpec.MENU_W), px(IosSpec.MENU_LABEL_X + IosSpec.MENU_TRAILING) + need);
        float h = px(2f * IosSpec.MENU_INSET_V + labels.length * IosSpec.MENU_ROW);
        pop = new MorphPopover(tx0, ty0, tx1, ty1, w, h, px(IosSpec.MENU_RADIUS), screenW, screenH);
    }

    /**
     * A menu in groups, as the launcher's (the title screen's background picker): "—" is a group separator (9 pt, a
     * 0.5 pt line inset 16 pt), "~ 文字" an item that cannot be picked now (tertiaryLabel), "! 文字" a destructive one
     * (systemRed); {@code checked} marks the chosen ones (one per group).
     */
    public static PullDownMenu sections(String[] items, boolean[] checked, IntConsumer onPick, float tx0, float ty0,
                                        float tx1, float ty1, TriggerPainter painter, float screenW, float screenH) {
        float[] tops = new float[items.length], heights = new float[items.length];
        float y = 0f, need = 0f;
        for (int i = 0; i < items.length; i++) {
            String it = items[i];
            heights[i] = it.equals("—") ? 9f : IosSpec.MENU_ROW;
            tops[i] = y;
            y += heights[i];
            need = Math.max(need, GlassWidgets.strW(strip(it)));
        }
        return new PullDownMenu(items, checked, tops, heights, y, need, onPick, tx0, ty0, tx1, ty1, painter, screenW, screenH);
    }

    private PullDownMenu(String[] items, boolean[] checked, float[] tops, float[] heights, float contentPt, float need,
                         IntConsumer onPick, float tx0, float ty0, float tx1, float ty1, TriggerPainter painter, float screenW, float screenH) {
        this.labels = items;
        this.selected = -1;
        this.onPick = onPick;
        this.triggerPainter = painter;
        this.checked = checked;
        this.tops = tops;
        this.heights = heights;
        float w = Math.max(px(IosSpec.MENU_W), px(IosSpec.MENU_LABEL_X + IosSpec.MENU_TRAILING) + need);
        float h = px(2f * IosSpec.MENU_INSET_V + contentPt);
        pop = new MorphPopover(tx0, ty0, tx1, ty1, w, h, px(IosSpec.MENU_RADIUS), screenW, screenH);
    }

    private static String strip(String s) {
        return s.startsWith("~ ") || s.startsWith("! ") ? s.substring(2) : s;
    }

    private boolean pickable(int i) {
        String it = labels[i];
        return !it.equals("—") && !it.startsWith("~ ");
    }

    private float rowTop(int i) {
        return tops != null ? px(tops[i]) : i * px(IosSpec.MENU_ROW);
    }

    private float rowH(int i) {
        return heights != null ? px(heights[i]) : px(IosSpec.MENU_ROW);
    }

    /** The trigger is a glass capsule: the morph starts and ends as its glass (the launcher's glass_trigger). */
    public PullDownMenu glassTrigger() {
        pop.triggerGlass = 1f;
        return this;
    }

    /** True until a close has finished. */
    public boolean visible() { return pop.visible(); }

    /** This frame's morph progress (0 = the trigger, 1 = the open menu). */
    public float progress() { return pop.progress(); }

    /** Advance the morph to this frame now (before the screen draws its widgets): see {@link MorphPopover#update}. */
    public void update() { pop.update(); }

    /** This frame's trigger shape (x0, y0, x1, y1, GUI px): where the morph has the trigger's glass right now. */
    public float[] triggerBox() {
        float w = pop.triggerW() / 2f, h = pop.triggerH() / 2f;
        return new float[] {pop.triggerX() - w, pop.triggerY() - h, pop.triggerX() + w, pop.triggerY() + h};
    }

    /** True while the morph draws the trigger (the cell must not draw its own trigger then). */
    public boolean coversTrigger() { return pop.visible(); }

    public boolean closing() { return pop.closing(); }

    /** Start closing (from wherever the morph is). */
    public void close() { pop.close(); }

    /** A click while the menu is up: picks an item (and closes) or dismisses. Always consumed. */
    public boolean mouseClicked(double mx, double my) {
        if (!pop.visible()) return false;
        if (!pop.closing() && pop.progress() > 0.5f) {
            int i = rowAt(mx, my);
            if (i >= 0) {
                onPick.accept(i);
                close();
                return true;
            }
        }
        close();
        return true;
    }

    private int rowAt(double mx, double my) {
        float left = pop.left(), top = pop.top();
        if (mx < left || mx >= left + pop.width() || my < top || my >= top + pop.height()) return -1;
        if (tops == null) {
            int i = (int) Math.floor((my - top - px(IosSpec.MENU_INSET_V)) / px(IosSpec.MENU_ROW));
            return i >= 0 && i < labels.length ? i : -1;
        }
        double y = my - top - px(IosSpec.MENU_INSET_V);
        for (int i = 0; i < labels.length; i++) {
            if (y >= rowTop(i) && y < rowTop(i) + rowH(i)) return pickable(i) ? i : -1;
        }
        return -1;
    }

    /** Dev/tests: the centre of row {@code i} once the menu is open, GUI px. */
    public double[] rowCenter(int i) {
        return new double[] {pop.left() + pop.width() * 0.5, pop.top() + px(IosSpec.MENU_INSET_V) + rowTop(i) + rowH(i) * 0.5};
    }

    /** Draw this frame: the merged glass and the content above it (a promoted top stratum). */
    public void render(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        if (!pop.begin(g)) return;
        float p = pop.progress();
        float la = 1f - p;   // the trigger's label, inside the trigger shape
        if (la > 0.01f && triggerPainter != null) triggerPainter.paint(g, pop.triggerX(), pop.triggerY(), pop.triggerScale(), la);
        if (p > 0.01f && pop.beginContent(g)) {
            drawRows(g, p, mouseX, mouseY);
            pop.endContent(g);
        }
        pop.end(g);
    }

    private void drawRows(GuiGraphicsExtractor g, float p, int mx, int my) {
        float dt = clock.tick();
        float rowH = px(IosSpec.MENU_ROW), inset = px(IosSpec.MENU_INSET_V), w = pop.width();
        // pointer highlight (settled menu only): a platter under the row, gliding between rows
        int h = pop.settled() ? rowAt(mx, my) : -1;
        if (h >= 0) {
            float target = inset + rowTop(h);
            if (!hoverPlaced || hover < 0) { hoverY.snap(target); hoverPlaced = true; }
            hoverY.retarget(target);
            hoverA.retarget(1f);
            hover = h;
        } else {
            hoverA.retarget(0f);
        }
        hoverY.update(dt);
        hoverA.update(dt);
        if (hoverA.x > 0.01f) {
            float hy = hoverY.x, padX = px(6f), padY = px(2f);
            GlassWidgets.fillRound(g, padX, hy + padY, w - padX, hy + rowH - padY, ((int) (hoverA.x * p * 0.10f * 255f) << 24) | 0xFFFFFF,
                    (rowH - 2f * padY) / 2f);
        }
        float a = p * IosSpec.MENU_LABEL_ALPHA;
        float fh = GlassWidgets.fontH();
        for (int i = 0; i < labels.length; i++) {
            String it = labels[i];
            float ry = inset + rowTop(i), rh = rowH(i), cy = ry + rh / 2f;
            if (it.equals("—")) {
                // separator (dark): 545458 at 0.5, 0.5 pt (at least one screen pixel), inset 16 pt
                float onePx = 1f / (float) net.minecraft.client.Minecraft.getInstance().getWindow().getGuiScale();
                float sh = Math.max(px(0.5f), onePx);
                GlassWidgets.fillRound(g, px(16f), cy - sh / 2f, w - px(16f), cy + sh / 2f, ((int) (p * 0.5f * 255f) << 24) | 0x545458, 0f);
                continue;
            }
            boolean off = it.startsWith("~ "), red = it.startsWith("! ");
            // unavailable: tertiaryLabel (EBEBF5 at 0.298); destructive: systemRed (dark, read: FF4245)
            float la = off ? p * 0.298f : a;
            int rgb = off ? 0xEBEBF5 : red ? 0xFF4245 : 0xFFFFFF;
            if (i == selected || (checked != null && i < checked.length && checked[i])) {
                float cs = px(13f), cx = px(IosSpec.MENU_ICON_CX);
                SfIcons.drawGlyph(g, "checkmark", cx - cs / 2f, cy - cs / 2f, cx + cs / 2f, cy + cs / 2f,
                        ((int) (la * 255f) << 24) | 0xFFFFFF);
            }
            GlassFont.draw(g, strip(it), px(IosSpec.MENU_LABEL_X), cy - fh / 2f, rgb, la, false);
        }
    }
}
