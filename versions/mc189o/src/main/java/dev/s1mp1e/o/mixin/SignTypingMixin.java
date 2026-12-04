package dev.s1mp1e.o.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.s1mp1e.o.glass.render.TypingAnim;
import net.minecraft.block.entity.SignBlockEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screen.inventory.menu.SignEditScreen;
import net.minecraft.client.render.TextRenderer;
import net.minecraft.client.render.block.entity.SignRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.lang.ref.WeakReference;

/**
 * Sign editing gets the same typing feel as text boxes (26.3 {@code SignTypingMixin}): while the sign-edit screen shows a
 * sign, each of its four centred lines is drawn by its own {@link TypingAnim} in centred-label mode (new glyphs
 * rise / sharpen / fade in, deleted ones float away, the line re-centres by gliding), and the edited line gets the Apple
 * system-blue capsule caret with a smooth blink instead of vanilla's blinking "{@code > text <}" markers. 1.8.9 draws the
 * sign through {@code SignRenderer.render} (javap, Feather): per line {@code TextRenderer.draw(s, -width/2, j*10 - 20, 0)}
 * — once in the edited-line branch (s = "> " + text + " <") and once otherwise; the line index is recovered from y.
 * Signs in the world, and any line whose animation threw, stay vanilla.
 */
@Mixin(SignRenderer.class)
public abstract class SignTypingMixin {
    @Unique private static final TypingAnim[] S1MP1E_LINES = new TypingAnim[4];
    @Unique private static WeakReference<SignBlockEntity> s1mp1e$sign = new WeakReference<SignBlockEntity>(null);
    /** The edited row while the edit screen shows the sign being rendered now, -2 when it does not. */
    @Unique private static int s1mp1e$row = -2;

    @Inject(method = "render(Lnet/minecraft/block/entity/SignBlockEntity;DDDFI)V", at = @At("HEAD"))
    private void s1mp1e$editing(SignBlockEntity sign, double x, double y, double z, float tickDelta, int progress,
                                CallbackInfo ci) {
        s1mp1e$row = -2;
        try {
            Minecraft mc = Minecraft.getInstance();
            if (!(mc.screen instanceof SignEditScreen)) return;
            SignEditScreenAccessor screen = (SignEditScreenAccessor) mc.screen;
            if (screen.s1mp1e$sign() != sign) return;
            if (s1mp1e$sign.get() != sign) {   // a new sign: fresh animations
                s1mp1e$sign = new WeakReference<SignBlockEntity>(sign);
                for (int i = 0; i < S1MP1E_LINES.length; i++) S1MP1E_LINES[i] = null;
            }
            s1mp1e$row = screen.s1mp1e$row();
        } catch (Throwable ignored) {
            s1mp1e$row = -2;
        }
    }

    @WrapOperation(method = "render(Lnet/minecraft/block/entity/SignBlockEntity;DDDFI)V", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/TextRenderer;draw(Ljava/lang/String;III)I"))
    private int s1mp1e$line(TextRenderer font, String s, int x, int y, int color, Operation<Integer> op) {
        if (s1mp1e$row == -2 || s == null) return op.call(font, s, x, y, color);
        int line = Math.round((y + 20) / 10f);   // vanilla: y = line * 10 - 4 * 5
        if (line < 0 || line >= S1MP1E_LINES.length) return op.call(font, s, x, y, color);
        TypingAnim anim = S1MP1E_LINES[line];
        if (anim == null) S1MP1E_LINES[line] = anim = new TypingAnim();
        if (anim.broken) return op.call(font, s, x, y, color);
        String text = s;
        if (text.startsWith("> ") && text.endsWith(" <") && text.length() >= 4) {
            text = text.substring(2, text.length() - 2);   // vanilla's blinking edit markers: the caret replaces them
        }
        try {
            anim.extractLabel(font, text, text, 0, y, -10000, 10000, color, false);
            if (line == s1mp1e$row) anim.drawLabelCaret(text.length(), y);   // 1.8.9 signs type at the end only
            return x + font.getWidth(text);
        } catch (Throwable t) {
            anim.broken = true;
            return op.call(font, s, x, y, color);
        }
    }
}
