package dev.s1mp1e.glass.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.widget.ScrollableWidget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Smooth (eased) wheel and arrow-key scrolling for the multi-line text areas ({@code ScrollableWidget}: the multi-line
 * edit box of the report screens, the telemetry event list, scrolling text), which {@code ListMotionMixin} (lists only)
 * did not cover; 26.3's {@code ScrollAreaSmoothMixin} smooths every scroll area. Same design: the single
 * {@code setScrollY} of {@code mouseScrolled} (offset 22, javap) and of {@code keyPressed} (offset 66, the up/down arrows)
 * becomes a target, notches keep adding to it, and the real scroll eases toward it once per frame at the head of
 * {@code renderButton} (1.20.1's name; τ ≈ 85 ms, no overshoot). Rendering and hit-testing read the one real scroll value, so a click
 * mid-glide lands on what is drawn. Any other {@code setScrollY} (scrollbar drag, the edit box following its cursor)
 * cancels the glide.
 */
@Mixin(ScrollableWidget.class)
public abstract class TextAreaSmoothScrollMixin {

    @Unique private static final double S1MP1E_SCROLL_TAU = 0.085;

    @Shadow protected abstract double getScrollY();
    @Shadow protected abstract void setScrollY(double scrollY);
    @Shadow protected abstract int getMaxScrollY();

    @Unique private double s1mp1e$scrollTarget = Double.NaN;
    @Unique private long s1mp1e$scrollNs;
    @Unique private boolean s1mp1e$stepping;

    @WrapOperation(method = "mouseScrolled", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/widget/ScrollableWidget;setScrollY(D)V"))
    private void s1mp1e$wheel(ScrollableWidget self, double requested, Operation<Void> original) {
        s1mp1e$glideTo(requested);
    }

    @WrapOperation(method = "keyPressed", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/widget/ScrollableWidget;setScrollY(D)V"))
    private void s1mp1e$keyboard(ScrollableWidget self, double requested, Operation<Void> original) {
        s1mp1e$glideTo(requested);
    }

    /** Any direct set that is not our own step (scrollbar drag, cursor follow, clamp) cancels the glide. */
    @Inject(method = "setScrollY", at = @At("HEAD"))
    private void s1mp1e$externalSet(double scrollY, CallbackInfo ci) {
        if (!s1mp1e$stepping) { s1mp1e$scrollTarget = Double.NaN; s1mp1e$scrollNs = 0L; }
    }

    @Unique
    private void s1mp1e$glideTo(double requested) {
        double cur = getScrollY();
        double base = Double.isNaN(s1mp1e$scrollTarget) ? cur : s1mp1e$scrollTarget;
        double t = base + (requested - cur);
        if (Double.isNaN(s1mp1e$scrollTarget)) s1mp1e$scrollNs = System.nanoTime();
        s1mp1e$scrollTarget = Math.max(0.0, Math.min(getMaxScrollY(), t));
    }

    /** Step the pending scroll once per frame, before the area draws / hit-tests this frame. */
    @Inject(method = "renderButton", at = @At("HEAD"))
    private void s1mp1e$stepScroll(DrawContext context, int mouseX, int mouseY, float delta, CallbackInfo ci) {
        if (Double.isNaN(s1mp1e$scrollTarget)) return;
        long now = System.nanoTime();
        double dt = s1mp1e$scrollNs == 0L ? 1.0 / 60.0 : Math.min(0.05, (now - s1mp1e$scrollNs) / 1.0e9);
        s1mp1e$scrollNs = now;
        double tgt = Math.max(0.0, Math.min(getMaxScrollY(), s1mp1e$scrollTarget));
        double cur = getScrollY();
        double next = cur + (tgt - cur) * (1.0 - Math.exp(-dt / S1MP1E_SCROLL_TAU));
        boolean done = Math.abs(tgt - next) < 0.35;
        if (done) next = tgt;
        s1mp1e$stepping = true;
        try {
            setScrollY(next);
        } finally {
            s1mp1e$stepping = false;
        }
        if (done) { s1mp1e$scrollTarget = Double.NaN; s1mp1e$scrollNs = 0L; }
    }
}
