package dev.s1mp1e.client.gui.ios;

import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;

import com.seagull.liquidglass.client.animation.Ios;
import dev.s1mp1e.client.gui.GlassFont;
import dev.s1mp1e.client.gui.GlassWidgets;
import dev.s1mp1e.client.title.TabPage;
import dev.s1mp1e.client.title.TitleWidgets;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

/**
 * UIAlertController's {@code .alert} as iOS 26 draws it (the launcher's ui/alert.rs; read in the component catalog, probe
 * v27 rK1 alert1–3, v29/v30 rA1/rA2, 2026-12-09/10), for vanilla's confirm, alert and disconnected screens:
 * <ul>
 *   <li>320 pt wide, centred, corner 34, the alert glass; behind it black at 0.48.</li>
 *   <li>Title Headline 17 (semibold) and message Subhead 15 (secondaryLabel), leading-aligned, 30 pt in from each side:
 *       the title 22 pt down (line 20.33), the message 28 pt below the title's top (line 18), the header ending 4.33
 *       under it.</li>
 *   <li>Actions are 48 pt capsules filled with tertiarySystemFill, titles Body 17 semibold in labelColor (a destructive
 *       one in systemRed), 16 pt in from the sides, 16 pt under the header and above the bottom: two side by side (8
 *       apart, cancel on the left), one or three and more stacked (8 apart, cancel last).</li>
 *   <li>It comes in scaled 1.2 → 1 while it and the dimming fade in (one critically damped spring, response 0.2749).</li>
 * </ul>
 * The screen's own buttons stay the clickable things: moved to where the actions are drawn and made invisible (alpha
 * 0); its text widgets are hidden and their text drawn here.
 */
public final class IosAlert {
    private IosAlert() {
    }

    static final float WIDTH = 320f, SIDE = 30f, TOP = 22f, TITLE_LINE = 20.333f, TITLE_TO_MESSAGE = 28f, MESSAGE_LINE = 18f,
            HEADER_END = 4.333f, BUTTON = 48f, GAP = 8f, PAD = 16f, DIM = 0.48f, RADIUS = 34f, TITLE_PT = 17f, MESSAGE_PT = 15f;
    static final Ios.Spec APPEAR = new Ios.Spec(1.0f, 0.2749f);
    static final int LABEL = 0xFFFFFF, SECONDARY = 0xEBEBF5, RED = 0xFF4245, FILL = 0x767680;
    static final float SECONDARY_A = 0.6f, FILL_A = 0.24f;

    /** One paragraph of the message, in its own colour (-1: secondaryLabel). */
    public record Paragraph(String text, int rgb) {
    }

    /** One screen's alert. */
    public static final class State {
        final String title;
        final List<Paragraph> message;
        final List<Button> buttons;
        final boolean[] destructive;
        final int cancel;
        long openNs;
        // laid out (GUI px)
        float x0, y0, w, h, inner, headerH;
        List<String> titleLines = List.of();
        List<String[]> messageLines = new ArrayList<>();
        float[][] actionBoxes = new float[0][];
        /** each action's pressed dim (0 … 1: its fill to 0.4) and when it was last stepped */
        float[] dim = new float[0];
        long dimNs;
        // the whole alert's UIFlexInteraction (rA8): its spec by size, the press (GUI px) and its springs; the stretch is
        // kx, ky and the drift x, y (GUI px)
        Ios.Flex spec;
        boolean held;
        float px0, py0;
        final com.seagull.liquidglass.client.animation.IosSpring lift = new com.seagull.liquidglass.client.animation.IosSpring(0f, 0.625f, 0.3f);
        final com.seagull.liquidglass.client.animation.IosSpring[] stretch = {
                new com.seagull.liquidglass.client.animation.IosSpring(0f, 0.625f, 0.3f), new com.seagull.liquidglass.client.animation.IosSpring(0f, 0.625f, 0.3f),
                new com.seagull.liquidglass.client.animation.IosSpring(0f, 0.625f, 0.3f), new com.seagull.liquidglass.client.animation.IosSpring(0f, 0.625f, 0.3f)};
        final com.seagull.liquidglass.client.animation.IosSpring glow = new com.seagull.liquidglass.client.animation.IosSpring(0f, 1f, 0.1f);
        final com.seagull.liquidglass.client.animation.IosSpring spread = new com.seagull.liquidglass.client.animation.IosSpring(1f, 1f, 0.5f);
        final com.seagull.liquidglass.client.animation.IosSpring gx = new com.seagull.liquidglass.client.animation.IosSpring(0f, 1f, 0.1f);
        final com.seagull.liquidglass.client.animation.IosSpring gy = new com.seagull.liquidglass.client.animation.IosSpring(0f, 1f, 0.1f);
        long flexNs;

        State(String title, List<Paragraph> message, List<Button> buttons, boolean[] destructive, int cancel) {
            this.title = title;
            this.message = message;
            this.buttons = buttons;
            this.destructive = destructive;
            this.cancel = cancel;
            this.openNs = net.minecraft.util.Util.getNanos();
        }
    }

    private static final WeakHashMap<Screen, State> STATES = new WeakHashMap<>();

    static float u() {
        return IosSpec.U;
    }

    /** True for a button that deletes or removes something (iOS draws its title in systemRed). */
    public static boolean destructive(Component c) {
        if (c != null && c.getContents() instanceof TranslatableContents t) {
            String k = t.getKey().toLowerCase(java.util.Locale.ROOT);
            return k.contains("delete") || k.contains("remove");
        }
        return false;
    }

    /**
     * Turn the screen into an alert: remember its text, hide the text widgets, move the buttons. {@code cancel}: the
     * index (in {@code buttons}) of the cancelling action, or -1.
     */
    public static void adopt(Screen screen, Component title, List<Paragraph> message, List<Button> buttons, int cancel,
                             List<? extends AbstractWidget> hide) {
        if (buttons.isEmpty()) return;
        boolean[] destructive = new boolean[buttons.size()];
        for (int i = 0; i < buttons.size(); i++) destructive[i] = i != cancel && destructive(buttons.get(i).getMessage());
        State st = new State(title.getString(), message, buttons, destructive, cancel);
        State old = STATES.get(screen);
        if (old != null) st.openNs = old.openNs;   // re-init (a resize): no new appearance
        STATES.put(screen, st);
        for (AbstractWidget w : hide) w.setVisible(false);
        layout(screen, st);
    }

    /** Lay out again (the screen was resized). */
    public static void relayout(Screen screen) {
        State st = STATES.get(screen);
        if (st != null) layout(screen, st);
    }

    /** DevShot: the pointer the alert sees (GUI px) and whether the left button counts as held; null = the real ones. */
    public static float[] testPointer;
    public static Boolean testDown;

    /** DevShot: press / let go on the open alert screen at (x, y) GUI px, as the mouse would. */
    public static boolean pressForTest(Screen screen, float x, float y, boolean down) {
        testPointer = new float[] {x, y};
        net.minecraft.client.input.MouseButtonEvent e = new net.minecraft.client.input.MouseButtonEvent(x, y,
                new net.minecraft.client.input.MouseButtonInfo(dev.s1mp1e.client.KeyCodes.sdlButton(0), 0));
        testDown = down;
        return down ? press(screen, e) : release(screen, e);
    }

    /** DevShot: the centre of action i of the open alert (GUI px), or null. */
    public static float[] actionCentreForTest(Screen screen, int i) {
        State st = STATES.get(screen);
        if (st == null || i >= st.actionBoxes.length || st.actionBoxes[i] == null) return null;
        float[] r = st.actionBoxes[i];
        return new float[] {(r[0] + r[2]) / 2f, (r[1] + r[3]) / 2f};
    }

    public static boolean active(Screen screen) {
        return STATES.containsKey(screen);
    }

    /**
     * The left button went down on an alert screen: the press is the alert's — UIAlertController acts on release (rA8),
     * so vanilla's buttons under the actions must not fire now. The whole alert starts its flex.
     */
    public static boolean press(Screen screen, net.minecraft.client.input.MouseButtonEvent e) {
        State st = STATES.get(screen);
        if (st == null || dev.s1mp1e.client.KeyCodes.legacyButton(e.button()) != 0) return false;
        float u = u();
        st.spec = Ios.Flex.forButton(st.w / u, st.h / u);
        st.held = true;
        st.px0 = (float) e.x();
        st.py0 = (float) e.y();
        Ios.Spec tr = st.spec.tracking;
        st.lift.behavior(tr.damping, tr.response);
        st.lift.setTarget(1f);
        for (com.seagull.liquidglass.client.animation.IosSpring s : st.stretch) s.behavior(tr.damping, tr.response);
        st.glow.behavior(1f, 0.1f);
        st.glow.setTarget(1f);
        st.spread.snap(1f);
        float cx = st.x0 + st.w / 2f, cy = st.y0 + st.h / 2f;
        st.gx.snap(st.px0 - cx);
        st.gy.snap(st.py0 - cy);
        return true;
    }

    /** The left button came up: the action under the pointer acts (off the alert none does); the alert springs back. */
    public static boolean release(Screen screen, net.minecraft.client.input.MouseButtonEvent e) {
        State st = STATES.get(screen);
        if (st == null || !st.held || dev.s1mp1e.client.KeyCodes.legacyButton(e.button()) != 0) return false;
        letGo(st);
        double mx = e.x(), my = e.y();
        for (int i = 0; i < st.buttons.size() && i < st.actionBoxes.length; i++) {
            float[] r = st.actionBoxes[i];
            Button b = st.buttons.get(i);
            if (r != null && b.active && b.isVisible() && mx >= r[0] && mx < r[2] && my >= r[1] && my < r[3]) {
                b.onPress(e);
                break;
            }
        }
        return true;
    }

    /** The press ends: the flex springs back on the spec's scale spring, the lights spread and fade. */
    private static void letGo(State st) {
        st.held = false;
        if (st.spec == null) return;
        Ios.Spec sc = st.spec.scale;
        st.lift.behavior(sc.damping, sc.response);
        st.lift.setTarget(0f);
        for (com.seagull.liquidglass.client.animation.IosSpring s : st.stretch) {
            s.behavior(sc.damping, sc.response);
            s.setTarget(0f);
        }
        st.glow.behavior(1f, 0.5f);
        st.glow.setTarget(0f);
        st.spread.behavior(1f, 0.5f);
        st.spread.setTarget(4f);
    }

    /** Lines of a text at a width (its own line breaks kept; CJK breaks anywhere, Latin at spaces). */
    static List<String> wrap(String text, GlassFont.Size size, float pt, float width) {
        List<String> out = new ArrayList<>();
        for (String para : text.split("\n", -1)) {
            String rest = para;
            while (!rest.isEmpty()) {
                if (TabPage.textW(size, rest, pt) <= width) {
                    out.add(rest);
                    break;
                }
                int n = 1;
                while (n < rest.length() && TabPage.textW(size, rest.substring(0, n + 1), pt) <= width) n++;
                int cut = n;
                int space = rest.lastIndexOf(' ', n);
                if (space > 0 && n < rest.length() && rest.charAt(n) != ' ' && rest.charAt(n - 1) < 0x2E80) cut = space;
                out.add(rest.substring(0, cut).stripTrailing());
                rest = rest.substring(cut).stripLeading();
            }
            if (para.isEmpty()) out.add("");
        }
        return out;
    }

    private static void layout(Screen screen, State st) {
        float u = u();
        st.w = Math.min(WIDTH * u, screen.width - 20f);
        st.inner = st.w - 2f * SIDE * u;
        st.titleLines = wrap(st.title, GlassFont.Size.HEADER, TITLE_PT, st.inner);
        if (st.titleLines.size() > 3) st.titleLines = st.titleLines.subList(0, 3);
        st.messageLines = new ArrayList<>();
        int lines = 0;
        for (Paragraph p : st.message) {
            for (String l : wrap(p.text(), GlassFont.Size.BODY, MESSAGE_PT, st.inner)) {
                if (lines++ >= 12) break;
                st.messageLines.add(new String[] {l, Integer.toString(p.rgb())});
            }
        }
        float header = TOP + TITLE_LINE * (Math.max(1, st.titleLines.size()) - 1)
                + (st.messageLines.isEmpty() ? TITLE_LINE : TITLE_TO_MESSAGE + MESSAGE_LINE * st.messageLines.size()) + HEADER_END;
        st.headerH = header;
        int n = st.buttons.size();
        boolean stacked = n != 2;
        float buttonsH = stacked ? n * BUTTON + (n - 1) * GAP : BUTTON;
        float hPt = header + PAD + buttonsH + PAD;
        st.h = Math.min(hPt * u, screen.height - 24f);
        st.x0 = (screen.width - st.w) / 2f;
        st.y0 = (screen.height - st.h) / 2f;
        // the actions: cancel left of two, last of a column
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) order[i] = i;
        if (st.cancel >= 0) {
            List<Integer> l = new ArrayList<>(List.of(order));
            l.remove(Integer.valueOf(st.cancel));
            if (stacked) l.add(st.cancel);
            else l.add(0, st.cancel);
            order = l.toArray(new Integer[0]);
        }
        float bw = stacked ? st.w - 2f * PAD * u : (st.w - 2f * PAD * u - GAP * u) / 2f;
        float top = st.y0 + (header + PAD) * u;
        st.actionBoxes = new float[n][];
        for (int slot = 0; slot < n; slot++) {
            int i = order[slot];
            float bx = stacked ? st.x0 + PAD * u : st.x0 + PAD * u + (bw + GAP * u) * slot;
            float by = stacked ? top + (BUTTON + GAP) * u * slot : top;
            st.actionBoxes[i] = new float[] {bx, by, bx + bw, by + BUTTON * u};
            Button b = st.buttons.get(i);
            b.setRectangle(Math.max(1, Math.round(bw)), Math.max(1, Math.round(BUTTON * u)), Math.round(bx), Math.round(by));
            b.setAlpha(0f);
        }
    }

    /** Draw the alert over what the screen drew: the dimming, the glass, the text and the actions. */
    public static void draw(Screen screen, GuiGraphicsExtractor g, int mx, int my) {
        State st = STATES.get(screen);
        if (st == null) return;
        float u = u();
        float t = (net.minecraft.util.Util.getNanos() - st.openNs) / 1.0e9f;
        float a = Ios.progress(APPEAR, t);
        float k = 1.2f - 0.2f * a;
        GlassWidgets.fill(g, 0f, 0f, screen.width, screen.height, TitleWidgets.argb(0x000000, DIM * a));
        float cx = st.x0 + st.w / 2f, cy = st.y0 + st.h / 2f;
        // the whole alert's flex (rA8): held, the pointer stretches it toward itself and drags it along
        // (k = ((|t| - |t_in|) + 40 |t_in| / size) / threshold per axis, drift = size k), on the tracking spring
        boolean leftHeld = testDown != null ? testDown : ((com.seagull.liquidglass.client.mixin.MouseHandlerAccessor)
                net.minecraft.client.Minecraft.getInstance().mouseHandler).s1mp1e$activeButton() != null;
        if (testPointer != null) {
            mx = Math.round(testPointer[0]);
            my = Math.round(testPointer[1]);
        }
        if (st.held && !leftHeld) letGo(st);   // the release went elsewhere (outside the window)
        long fNs = net.minecraft.util.Util.getNanos();
        float fdt = st.flexNs == 0L ? 0f : Math.min(0.1f, (fNs - st.flexNs) / 1.0e9f);
        st.flexNs = fNs;
        if (st.held) {
            float wPt = st.w / u, hPt = st.h / u;
            float thr = Math.max(wPt, hPt) < 120f ? 2000f : 6000f + 18000f * Math.max(0f, Math.min(1f, (Math.min(wPt, hPt) - 44f) / 116f));
            float tx = (mx - st.px0) / u, ty = (my - st.py0) / u;
            float ix = (Math.max(st.x0, Math.min(st.x0 + st.w, mx)) - st.px0) / u, iy = (Math.max(st.y0, Math.min(st.y0 + st.h, my)) - st.py0) / u;
            float kMax = 1f - Ios.FLEX_MIN_SCALE;
            float fkx = tx == 0f ? 0f : Math.min(kMax, ((Math.abs(tx) - Math.abs(ix)) + 40f * Math.abs(ix) / Math.max(1f, wPt)) / thr);
            float fky = ty == 0f ? 0f : Math.min(kMax, ((Math.abs(ty) - Math.abs(iy)) + 40f * Math.abs(iy) / Math.max(1f, hPt)) / thr);
            st.stretch[0].setTarget(fkx);
            st.stretch[1].setTarget(fky);
            st.stretch[2].setTarget(st.w * fkx * Math.signum(tx));
            st.stretch[3].setTarget(st.h * fky * Math.signum(ty));
            st.gx.setTarget(Math.max(-st.w / 2f, Math.min(st.w / 2f, mx - cx)));
            st.gy.setTarget(Math.max(-st.h / 2f, Math.min(st.h / 2f, my - cy)));
        }
        st.lift.update(fdt);
        for (com.seagull.liquidglass.client.animation.IosSpring s : st.stretch) s.update(fdt);
        st.glow.update(fdt);
        st.spread.update(fdt);
        st.gx.update(fdt);
        st.gy.update(fdt);
        float liftK = st.spec != null ? st.spec.liftScale() - 1f : 0f, q = st.lift.value();
        float sx = 1f + liftK * q + st.stretch[0].value() - st.stretch[1].value();
        float sy = 1f + liftK * q - st.stretch[0].value() + st.stretch[1].value();
        g.pose().pushMatrix();
        g.pose().translate(cx + st.stretch[2].value(), cy + st.stretch[3].value());
        g.pose().scale(k * sx, k * sy);
        g.pose().translate(-cx, -cy);
        // the alert's own glass (ios_glass.glsl kind 3: black 0.2 / white 0.6 with a black fill 0.4)
        GlassWidgets.panel(g, st.x0, st.y0, st.x0 + st.w, st.y0 + st.h, a, RADIUS * u, 0f,
                com.seagull.liquidglass.client.render.IosMaterial.PLATTERS_DARK);
        // its lights (BigGlow by its spec, LittleGlow min(1.5 h, 160) pt across under the pointer), clipped to it
        float gl = Math.max(0f, Math.min(1f, st.glow.value()));
        if (st.spec != null && gl > 0.001f) {
            float big = st.spec.bigGlow * gl;
            if (big > 0.001f) GlassWidgets.fillRound(g, st.x0, st.y0, st.x0 + st.w, st.y0 + st.h, TitleWidgets.argb(0xFFFFFF, 0.06f * big * a), RADIUS * u);
            float radius = Math.min(0.75f * st.h, 80f * u);
            TitleWidgets.flexLight(g, cx + st.gx.value(), cy + st.gy.value(), 1.127f * radius * Math.max(1f, st.spread.value()),
                    st.spec.littleGlow * gl * 0.3935f * a, st.x0, st.y0, st.x0 + st.w, st.y0 + st.h);
        }
        float y = st.y0 + TOP * u;
        for (String l : st.titleLines) {
            TabPage.text(g, GlassFont.Size.HEADER, l, st.x0 + SIDE * u, y, TITLE_PT, LABEL, a);
            y += TITLE_LINE * u;
        }
        if (!st.messageLines.isEmpty()) {
            y = st.y0 + (TOP + TITLE_LINE * (Math.max(1, st.titleLines.size()) - 1) + TITLE_TO_MESSAGE) * u;
            for (String[] l : st.messageLines) {
                int rgb = Integer.parseInt(l[1]);
                TabPage.text(g, GlassFont.Size.BODY, l[0], st.x0 + SIDE * u, y, MESSAGE_PT, rgb < 0 ? SECONDARY : rgb, rgb < 0 ? a * SECONDARY_A : a);
                y += MESSAGE_LINE * u;
            }
        }
        // UIAlertController's press (rA8, 2026-12-11): the action under the finger dims its fill to 0.4 in ~0.1 s
        // (_UIAlertControllerFilledBackgroundView); a pointer resting on one without a press brightens it a little
        boolean pressing = st.held;
        if (st.dim.length != st.buttons.size()) st.dim = new float[st.buttons.size()];
        long nowNs = net.minecraft.util.Util.getNanos();
        float ddt = st.dimNs == 0L ? 0f : Math.min(0.1f, (nowNs - st.dimNs) / 1.0e9f);
        st.dimNs = nowNs;
        float dk = 1f - (float) Math.exp(-ddt / 0.035f);
        for (int i = 0; i < st.buttons.size(); i++) {
            float[] r = st.actionBoxes[i];
            if (r == null) continue;
            Button b = st.buttons.get(i);
            boolean over = b.active && mx >= r[0] && mx < r[2] && my >= r[1] && my < r[3];
            st.dim[i] += ((pressing && over ? 1f : 0f) - st.dim[i]) * dk;
            float lift = over && !pressing ? 0.05f : 0f;
            GlassWidgets.fillRound(g, r[0], r[1], r[2], r[3], TitleWidgets.argb(FILL, FILL_A * a * (1f - 0.6f * st.dim[i])), (r[3] - r[1]) / 2f);
            if (lift > 0f) GlassWidgets.fillRound(g, r[0], r[1], r[2], r[3], TitleWidgets.argb(0xFFFFFF, lift * a), (r[3] - r[1]) / 2f);
            int rgb = st.destructive[i] ? RED : LABEL;
            float ta = a * (b.active ? 1f : 0.298f);
            TitleWidgets.textCentered(g, GlassFont.Size.HEADER, b.getMessage().getString(), (r[0] + r[2]) / 2f, (r[1] + r[3]) / 2f,
                    TITLE_PT, u, rgb, ta);
        }
        g.pose().popMatrix();
    }
}
