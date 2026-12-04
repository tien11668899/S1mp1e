package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.gui.ListScrollGlide;
import dev.s1mp1e.client.gui.SmoothScrollHost;
import net.minecraft.client.gui.widget.ScrollableWidget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 1.21.4 half of {@code ListMotionMixin}'s smooth scrolling. 1.21.2 moved {@code mouseScrolled} and
 * {@code setScrollY} (1.21.1: {@code EntryListWidget.setScrollAmount}) up into {@code ScrollableWidget}, which every
 * list and multi-line text box extends. The wheel's single {@code setScrollY} is handed to the list's glide, and any
 * other set reports in so it can cancel the glide.
 *
 * <p>Widgets that are not lists ({@link ListScrollGlide}) — multi-line edit boxes, scrolling text, the telemetry event
 * list — get the rest of 26.3's {@code ScrollAreaSmoothMixin} here ({@link SmoothScrollHost}): the wheel sets a target,
 * notches keep adding to it, and the real scroll eases toward it one step per frame (τ ≈ 85 ms, no overshoot) from
 * {@code ScrollStepMixin}; any other {@code setScrollY} (scrollbar drag, the caret kept in view, clamping) cancels the
 * glide, so every non-wheel path keeps vanilla's exact behaviour.
 */
@Mixin(ScrollableWidget.class)
public abstract class ScrollableWidgetGlideMixin implements SmoothScrollHost {
    @Unique private static final double S1MP1E_TAU = 0.085;

    @Shadow public abstract double getScrollY();
    @Shadow public abstract void setScrollY(double scrollY);
    @Shadow public abstract int getMaxScrollY();

    @Unique private double s1mp1e$target = Double.NaN;
    @Unique private long s1mp1e$lastNs;
    @Unique private boolean s1mp1e$stepping;

    @Redirect(method = "mouseScrolled",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/widget/ScrollableWidget;setScrollY(D)V"))
    private void s1mp1e$wheel(ScrollableWidget self, double requested) {
        if (self instanceof ListScrollGlide glide) glide.s1mp1e$glideTo(requested);
        else s1mp1e$glideTo(requested);
    }

    @Inject(method = "setScrollY", at = @At("HEAD"))
    private void s1mp1e$externalSet(double amount, CallbackInfo ci) {
        if ((Object) this instanceof ListScrollGlide glide) glide.s1mp1e$beforeSet();
        else if (!s1mp1e$stepping) {
            s1mp1e$target = Double.NaN;
            s1mp1e$lastNs = 0L;
        }
    }

    @Override
    public void s1mp1e$glideTo(double requested) {
        double cur = getScrollY();
        double base = Double.isNaN(s1mp1e$target) ? cur : s1mp1e$target;
        if (Double.isNaN(s1mp1e$target)) s1mp1e$lastNs = System.nanoTime();
        s1mp1e$target = Math.max(0.0, Math.min(getMaxScrollY(), base + (requested - cur)));
    }

    @Override
    public void s1mp1e$stepScroll() {
        if (Double.isNaN(s1mp1e$target)) return;   // never set on a list: those glide through ListMotionMixin
        long now = System.nanoTime();
        double dt = s1mp1e$lastNs == 0L ? 1.0 / 60.0 : Math.min(0.05, (now - s1mp1e$lastNs) / 1.0e9);
        s1mp1e$lastNs = now;
        double tgt = Math.max(0.0, Math.min(getMaxScrollY(), s1mp1e$target));
        double cur = getScrollY();
        double next = cur + (tgt - cur) * (1.0 - Math.exp(-dt / S1MP1E_TAU));
        boolean done = Math.abs(tgt - next) < 0.35;
        if (done) next = tgt;
        s1mp1e$stepping = true;
        try {
            setScrollY(next);
        } finally {
            s1mp1e$stepping = false;
        }
        if (done) {
            s1mp1e$target = Double.NaN;
            s1mp1e$lastNs = 0L;
        }
    }
}
