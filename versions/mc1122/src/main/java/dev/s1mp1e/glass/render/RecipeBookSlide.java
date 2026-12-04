package dev.s1mp1e.glass.render;

import java.lang.ref.WeakReference;

/**
 * The recipe book slides out from BEHIND the inventory instead of popping in, and slides back behind it when closed;
 * the inventory glides to its new left edge instead of jumping. The 1.12.2 port of 26.3's {@code RecipeBookSlide}
 * (via mc1132's immediate-mode port). One critically damped spring drives everything (~0.35 s settle).
 *
 * <p>1.12.2 flow. The recipe button's {@code actionPerformed} (GuiInventory / GuiCrafting) calls
 * {@code initVisuals}, {@code toggleVisibility} and then sets {@code guiLeft} to the book's new layout — ~77 px in one
 * go. {@link dev.s1mp1e.glass.hook.RecipeBookGlideHandler} reports the screen's real {@code guiLeft} and the book's
 * visibility at every {@code DrawScreenEvent.Pre} ({@link #observe}); a move that comes WITH a visibility flip is a
 * toggle and starts the glide (a move without one — a resize — jumps, like vanilla), then the handler overrides
 * {@code guiLeft} with {@link #animatedX} for the frame. Everything the inventory draws reads that field, so the glass
 * panel, slots, items, labels, player preview and ghost recipe move as one.
 *
 * <p>"Behind": 1.12.2 draws the inventory's glass panel first (BackgroundDrawnEvent, inside
 * {@code drawDefaultBackground}), then the book, then the slots and items. So the book's render is bracketed
 * ({@code RecipeBookHook.slideBegin/slideEnd}, spliced into {@code GuiRecipeBook.render}) with a model-view translate
 * of {@link #bookShift} and a clip ({@link GuiAmbient}) at the inventory's animated left edge: the book travels from
 * under the inventory's closed position to its open place and only the part that has cleared the inventory's edge is
 * drawn. Closing reverses, and {@link #closing} keeps the book drawing for the length of the slide although vanilla
 * already marked it hidden. Narrow windows (the book overlays the inventory, {@code guiLeft} never moves) are not slid.
 *
 * <p>Differences from 26.3, both 1.12.2-specific: the progress is frozen once per frame at {@link #observe}, so the
 * clip edge and the overridden {@code guiLeft} always agree to the pixel; and a toggle during a glide reverses from the
 * current position instead of jumping to the far end first. Render thread only; one recipe screen at a time; the
 * screen and book are held weakly (a closed inventory must not keep its world alive).
 */
public final class RecipeBookSlide {
    private RecipeBookSlide() {}

    private static final float W = 14.0F;             // ~0.35 s settle (26.2's value)

    /** The category tab column sticks out this far left of the book body's x origin. */
    private static final int TAB_W = 30;

    /** On an opening the cascade waits for most of the slide-out. */
    private static final long CASCADE_DELAY_NS = 120_000_000L;

    /** Dev only (DevShot): slow motion. */
    public static float timeScale = 1.0F;

    private static boolean active;
    private static boolean opening;
    private static long startNs;
    private static int leftClosed, leftOpen;
    /** Openness at the start and at the end of the running glide (0 = closed, 1 = open). */
    private static float fromOpen, toOpen = 1F;
    private static WeakReference<Object> component = new WeakReference<Object>(null);
    /** This frame's spring progress, frozen by {@link #observe}. */
    private static float frameP = 1F;

    // ---- per-frame detection ----
    private static WeakReference<Object> seenScreen = new WeakReference<Object>(null);
    private static int seenX;
    private static boolean seenVisible;

    /**
     * Report a recipe screen's real {@code guiLeft} and its book's visibility for this frame (DrawScreenEvent.Pre);
     * starts the glide on a toggle, advances it and freezes this frame's progress. Returns true when the book was
     * opened since the last frame of the same screen (wide or narrow layout).
     */
    public static boolean observe(Object screen, Object book, int x, boolean visible) {
        if (screen != seenScreen.get()) {
            seenScreen = new WeakReference<Object>(screen);
            seenX = x;
            seenVisible = visible;
            cancel();
            return false;
        }
        boolean opened = visible && !seenVisible;
        if (x != seenX) {
            if (visible != seenVisible) start(seenX, x, visible, book);
            else cancel();                       // moved for another reason (resize): jump like vanilla
        } else if (visible != seenVisible && active) {
            cancel();                            // toggled without moving (narrow window): pop like vanilla
        }
        seenX = x;
        seenVisible = visible;
        update();
        return opened;
    }

    private static void start(int leftFrom, int leftTo, boolean isOpening, Object book) {
        // a toggle during a glide reverses from where the book and inventory are now
        float cur = (active && component.get() == book) ? openness() : (isOpening ? 0F : 1F);
        opening = isOpening;
        leftClosed = isOpening ? leftFrom : leftTo;
        leftOpen = isOpening ? leftTo : leftFrom;
        fromOpen = cur;
        toOpen = isOpening ? 1F : 0F;
        component = new WeakReference<Object>(book);
        startNs = System.nanoTime();
        active = true;
        frameP = 0F;
    }

    public static void cancel() {
        active = false;
        frameP = 1F;
    }

    private static float progress() {
        float t = (System.nanoTime() - startNs) / 1.0e9F * timeScale;
        if (t <= 0F) return 0F;
        float p = 1F - (1F + W * t) * (float) Math.exp(-W * t);
        return p >= 0.998F ? 1F : p;
    }

    /** Advance and freeze this frame's progress; returns whether a glide is in progress this frame. */
    public static boolean update() {
        if (!active) return false;
        frameP = progress();
        if (frameP >= 1F) { cancel(); return false; }
        return true;
    }

    public static boolean active() { return active; }

    public static boolean isOpening() { return opening; }

    /** 0 = the book is hidden behind the inventory, 1 = fully open. */
    public static float openness() {
        if (!active) return toOpen;
        return fromOpen + (toOpen - fromOpen) * frameP;
    }

    /** Is {@code book} sliding (so its render must be shifted + clipped this frame)? */
    public static boolean slides(Object book) {
        return active && book != null && component.get() == book;
    }

    /** Is {@code book} still sliding shut (so it must keep drawing although vanilla already hid it)? */
    public static boolean closing(Object book) {
        return active && !opening && book != null && component.get() == book;
    }

    /**
     * Horizontal offset for the whole book this frame. Closed, the book (tab column included) lies exactly under the
     * inventory's closed panel — its left edge at the inventory's closed left edge — so the inventory covers it
     * completely; opening, it slides left out from underneath to its open place while the inventory glides right.
     */
    public static float bookShift(int bookOpenX) {
        if (!active) return 0F;
        return (1F - openness()) * (leftClosed + TAB_W - bookOpenX);
    }

    /** The inventory's animated left edge (screen x) this frame. */
    public static int animatedX() {
        return Math.round(leftClosed + (leftOpen - leftClosed) * openness());
    }

    /** When a cascade scheduled now should start: after most of the slide-out on an opening, else now. */
    public static long cascadeBase() {
        long now = System.nanoTime();
        if (active && opening) return Math.max(now, startNs + delayNs());
        return now;
    }

    /** Cascade start for a page filled right BEFORE the book opens (1.12.2 fills it before toggling). */
    public static long openingCascadeBase() {
        return System.nanoTime() + delayNs();
    }

    private static long delayNs() {
        return (long) (CASCADE_DELAY_NS / Math.max(0.01F, timeScale));
    }
}
