package dev.s1mp1e.client.gui;

/**
 * Smooth (eased) wheel scrolling for the scrolling widgets that are not lists — multi-line edit boxes, scrolling text
 * and the telemetry event list ({@code ScrollableWidget} subclasses): 26.3's {@code SmoothScrollHost}, which covers
 * every scroll area there. The wheel sets a target ({@link #s1mp1e$glideTo}) that the real scroll amount eases toward,
 * one step per rendered frame ({@link #s1mp1e$stepScroll}, called from {@code ScrollStepMixin} at
 * {@code ClickableWidget.render} HEAD). Lists keep their own glide ({@code ListMotionMixin}).
 */
public interface SmoothScrollHost {
    /** Aim the scroll at {@code requested} (the amount vanilla's wheel would have set) instead of jumping there. */
    void s1mp1e$glideTo(double requested);

    /** One eased step toward the target, if a glide is pending. Render thread, once per frame before drawing. */
    void s1mp1e$stepScroll();
}
