package dev.s1mp1e.glass.mixin;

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
 * Smooth (eased) scrolling for the scrolling widgets that are not lists — multi-line edit boxes, scrolling text, the
 * telemetry event list: the part of 26.3's {@code ScrollAreaSmoothMixin} this line did not have yet (its lists already
 * glide through {@code ListMotionMixin}; on 1.21.2-1.21.3 the lists are {@code EntryListWidget}s with their own wheel
 * handler, and {@code ScrollableWidget} is only the text areas). Vanilla's {@code mouseScrolled} jumps straight to
 * {@code scrollY - amount * deltaYPerScroll}; that single {@code setScrollY} becomes a target, notches keep adding to it
 * (a fast flick travels further), and the real scroll eases toward it one step per frame (τ ≈ 85 ms, no overshoot) from
 * {@code ScrollStepMixin}. Rendering and hit-testing read the one real scroll amount. Any other {@code setScrollY}
 * (scrollbar drag, the caret kept in view, clamping) cancels the glide, so every non-wheel path keeps vanilla's exact
 * behaviour.
 */
@Mixin(ScrollableWidget.class)
public abstract class ScrollableWidgetSmoothMixin implements SmoothScrollHost {
    @Unique private static final double S1MP1E_TAU = 0.085;

    @Shadow protected abstract double getScrollY();
    @Shadow protected abstract void setScrollY(double scrollY);
    @Shadow protected abstract int getMaxScrollY();

    @Unique private double s1mp1e$target = Double.NaN;
    @Unique private long s1mp1e$lastNs;
    @Unique private boolean s1mp1e$stepping;

    @Redirect(method = "mouseScrolled",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/widget/ScrollableWidget;setScrollY(D)V"))
    private void s1mp1e$wheel(ScrollableWidget self, double requested) {
        s1mp1e$glideTo(requested);
    }

    /** A direct set that is not our own step cancels the glide (drag, caret in view, clamping). */
    @Inject(method = "setScrollY", at = @At("HEAD"))
    private void s1mp1e$externalSet(double scrollY, CallbackInfo ci) {
        if (!s1mp1e$stepping) {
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
        if (Double.isNaN(s1mp1e$target)) return;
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
