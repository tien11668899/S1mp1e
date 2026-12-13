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

    /** Where the text starts (pt): the check column only when the menu has checks. */
    private final float textX;
    private int hover = -1;
    private final Motion.Spring hoverY = new Motion.Spring(Ios.TAB_TRACK, 0f);
    private final Motion.Spring hoverA = new Motion.Spring(Ios.QUICK, 0f);
    private final Motion.Clock clock = new Motion.Clock();
    private boolean hoverPlaced;
    // a press held inside the open menu (UIKit's menu flex, rA2 / rA8): where it began (GUI px), the list view's stretch
    // kx, ky and drift x, y on the menu spec's springs (held: tracking 0.625 / 0.262; let go: 0.5 / 0.6), its LittleGlow
    private boolean held;
    private float px0, py0;
    private final com.seagull.liquidglass.client.animation.IosSpring[] flex = {
            new com.seagull.liquidglass.client.animation.IosSpring(0f, 0.625f, 0.262f), new com.seagull.liquidglass.client.animation.IosSpring(0f, 0.625f, 0.262f),
            new com.seagull.liquidglass.client.animation.IosSpring(0f, 0.625f, 0.262f), new com.seagull.liquidglass.client.animation.IosSpring(0f, 0.625f, 0.262f)};
    private final com.seagull.liquidglass.client.animation.IosSpring glow = new com.seagull.liquidglass.client.animation.IosSpring(0f, 1f, 0.1f);
    private final com.seagull.liquidglass.client.animation.IosSpring glowX = new com.seagull.liquidglass.client.animation.IosSpring(0f, 1f, 0.1f);
    private final com.seagull.liquidglass.client.animation.IosSpring glowY = new com.seagull.liquidglass.client.animation.IosSpring(0f, 1f, 0.1f);
    private long flexNs;
    /** DevShot: the pointer the menu sees (GUI px) and whether the left button counts as held; null = the real ones. */
    public static double[] testPointer;
    public static Boolean testDown;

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
        // size: iOS's 250 pt, wider when a label needs it (text at 28 pt, or 40.67 with the check column; 28 pt trailing)
        float need = 0f;
        for (String l : labels) need = Math.max(need, GlassWidgets.strW(l));
        this.textX = selected >= 0 ? IosSpec.MENU_TEXT_X_CHECK : IosSpec.MENU_TEXT_X;
        float w = Math.max(px(IosSpec.MENU_W), px(textX + IosSpec.MENU_TRAILING) + need);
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
        boolean anyCheck = false;
        if (checked != null) for (boolean c : checked) anyCheck |= c;
        this.textX = anyCheck ? IosSpec.MENU_TEXT_X_CHECK : IosSpec.MENU_TEXT_X;
        float w = Math.max(px(IosSpec.MENU_W), px(textX + IosSpec.MENU_TRAILING) + need);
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

    /** Close into the trigger where it is each frame (it resizes when a pick changes what it shows): see
     *  {@link MorphPopover#follow}. */
    public PullDownMenu follow(java.util.function.Supplier<float[]> box) {
        pop.follow(box);
        return this;
    }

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

    /**
     * A press while the menu is up. Inside the open menu it is held (UIKit's menu): the row under the pointer is picked
     * when it ends ({@link #render} sees the button come up), off the menu that picks nothing and keeps it open. A press
     * outside dismisses the menu. Always consumed.
     */
    public boolean mouseClicked(double mx, double my) {
        if (!pop.visible()) return false;
        if (!pop.closing() && pop.progress() > 0.5f && mx >= pop.left() && mx < pop.left() + pop.width()
                && my >= pop.top() && my < pop.top() + pop.height()) {
            held = true;
            px0 = (float) mx;
            py0 = (float) my;
            for (com.seagull.liquidglass.client.animation.IosSpring s : flex) s.behavior(0.625f, 0.262f);
            glow.behavior(1f, 0.1f);
            glow.setTarget(1f);
            glowX.snap((float) mx);
            glowY.snap((float) my);
            return true;
        }
        close();
        return true;
    }

    /** The held press ends at (mx, my): the row there is picked; the stretch springs back on (0.6, 0.5). */
    private void letGo(double mx, double my, boolean pick) {
        held = false;
        for (com.seagull.liquidglass.client.animation.IosSpring s : flex) {
            s.behavior(0.5f, 0.6f);
            s.setTarget(0f);
        }
        glow.behavior(1f, 0.5f);
        glow.setTarget(0f);
        if (!pick || pop.closing()) return;
        int i = rowAt(mx, my);
        if (i >= 0) {
            onPick.accept(i);
            close();
        }
    }

    /** The menu's flex this frame: the held press's targets from the pointer, the springs stepped, handed to the morph. */
    private void stepFlex(int mx, int my) {
        boolean down = testDown != null ? testDown : ((com.seagull.liquidglass.client.mixin.MouseHandlerAccessor)
                net.minecraft.client.Minecraft.getInstance().mouseHandler).s1mp1e$activeButton() != null;
        if (testPointer != null) {
            mx = (int) Math.round(testPointer[0]);
            my = (int) Math.round(testPointer[1]);
        }
        if (held && !down) letGo(mx, my, true);
        long now = net.minecraft.util.Util.getNanos();
        float dt = flexNs == 0L ? 0f : Math.min(0.1f, (now - flexNs) / 1.0e9f);
        flexNs = now;
        if (held) {
            // updateFlex with the menu spec (threshold 6000, no lift): k = ((|t| - |t_in|) + 40 |t_in| / size) / 6000
            float u = px(1f), w = pop.width(), h = pop.height();
            float tx = (mx - px0) / u, ty = (my - py0) / u;
            float ix = (Math.max(pop.left(), Math.min(pop.left() + w, mx)) - px0) / u;
            float iy = (Math.max(pop.top(), Math.min(pop.top() + h, my)) - py0) / u;
            float kMax = 1f - Ios.FLEX_MIN_SCALE;
            float kx = tx == 0f ? 0f : Math.min(kMax, ((Math.abs(tx) - Math.abs(ix)) + 40f * Math.abs(ix) / Math.max(1f, w / u)) / 6000f);
            float ky = ty == 0f ? 0f : Math.min(kMax, ((Math.abs(ty) - Math.abs(iy)) + 40f * Math.abs(iy) / Math.max(1f, h / u)) / 6000f);
            flex[0].setTarget(kx);
            flex[1].setTarget(ky);
            flex[2].setTarget(w * kx * Math.signum(tx));
            flex[3].setTarget(h * ky * Math.signum(ty));
            glowX.setTarget(Math.max(pop.left(), Math.min(pop.left() + w, mx)));
            glowY.setTarget(Math.max(pop.top(), Math.min(pop.top() + h, my)));
        }
        for (com.seagull.liquidglass.client.animation.IosSpring s : flex) s.update(dt);
        glow.update(dt);
        glowX.update(dt);
        glowY.update(dt);
        float kx = flex[0].value(), ky = flex[1].value();
        pop.setFlex(1f + kx - ky, 1f - kx + ky, flex[2].value(), flex[3].value());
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

    /** DevShot: the open menu's box (x0, y0, x1, y1, GUI px). */
    public float[] boxForTest() {
        return new float[] {pop.left(), pop.top(), pop.left() + pop.width(), pop.top() + pop.height()};
    }

    /** Dev/tests: pick row {@code i} the way a release on it does (the pick, then the close). */
    public void pickForTest(int i) {
        if (!pop.visible() || pop.closing()) return;
        onPick.accept(i);
        close();
    }

    /** Dev/tests: the centre of row {@code i} once the menu is open, GUI px. */
    public double[] rowCenter(int i) {
        return new double[] {pop.left() + pop.width() * 0.5, pop.top() + px(IosSpec.MENU_INSET_V) + rowTop(i) + rowH(i) * 0.5};
    }

    /** Draw this frame: the merged glass and the content above it (a promoted top stratum). */
    public void render(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        if (testPointer != null) {
            mouseX = (int) Math.round(testPointer[0]);
            mouseY = (int) Math.round(testPointer[1]);
        }
        stepFlex(mouseX, mouseY);
        if (!pop.begin(g)) return;
        float p = pop.progress();
        float la = 1f - p;   // the trigger's label, inside the trigger shape
        if (la > 0.01f && triggerPainter != null) triggerPainter.paint(g, pop.triggerX(), pop.triggerY(), pop.triggerScale(), la);
        if (p > 0.01f && pop.beginContent(g)) {
            drawRows(g, p, mouseX, mouseY);
            pop.endContent(g);
        }
        // the held press's LittleGlow (the menu variant: 160 pt across at 0.5, following the pointer), clipped to the menu
        float gl = Math.max(0f, Math.min(1f, glow.value()));
        if (gl > 0.001f && !pop.closing()) {
            float u = px(1f);
            dev.s1mp1e.client.title.TitleWidgets.flexLight(g, glowX.value(), glowY.value(), 1.127f * 80f * u, 0.5f * 0.3935f * gl * p,
                    pop.left(), pop.top(), pop.left() + pop.width(), pop.top() + pop.height());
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
            // the menu's highlight capsule (rA2): inset 10 pt, the row's full height, about +0.12 on the glass under it
            float hy = hoverY.x, padX = px(IosSpec.MENU_HIGHLIGHT_INSET);
            GlassWidgets.fillRound(g, padX, hy, w - padX, hy + rowH,
                    ((int) (hoverA.x * p * IosSpec.MENU_HIGHLIGHT_A * 255f) << 24) | 0xFFFFFF, rowH / 2f);
        }
        float a = p * IosSpec.MENU_LABEL_ALPHA;
        float fh = GlassWidgets.fontH();
        for (int i = 0; i < labels.length; i++) {
            String it = labels[i];
            float ry = inset + rowTop(i), rh = rowH(i), cy = ry + rh / 2f;
            if (it.equals("—")) {
                // separator (dark): 545458 at 0.5, 0.5 pt (at least one screen pixel), inset 24 pt (rK1)
                float onePx = 1f / (float) net.minecraft.client.Minecraft.getInstance().getWindow().getGuiScale();
                float sh = Math.max(px(0.5f), onePx), si = px(IosSpec.MENU_SEPARATOR_INSET);
                GlassWidgets.fillRound(g, si, cy - sh / 2f, w - si, cy + sh / 2f, ((int) (p * 0.5f * 255f) << 24) | 0x545458, 0f);
                continue;
            }
            boolean off = it.startsWith("~ "), red = it.startsWith("! ");
            // unavailable: tertiaryLabel (EBEBF5 at 0.298); destructive: systemRed (dark, read: FF4245)
            float la = off ? p * 0.298f : a;
            int rgb = off ? 0xEBEBF5 : red ? 0xFF4245 : 0xFFFFFF;
            if (i == selected || (checked != null && i < checked.length && checked[i])) {
                float cs = px(IosSpec.MENU_CHECK_W), cx = px(IosSpec.MENU_CHECK_CX);
                SfIcons.drawGlyph(g, "checkmark", cx - cs / 2f, cy - cs / 2f, cx + cs / 2f, cy + cs / 2f,
                        ((int) (la * 255f) << 24) | 0xFFFFFF);
            }
            GlassFont.draw(g, strip(it), px(textX), cy - fh / 2f, rgb, la, false);
        }
    }
}
