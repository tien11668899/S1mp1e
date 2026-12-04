package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.glass.render.TypingAnim;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.EditBox;
import net.minecraft.client.gui.widget.EditBoxWidget;
import net.minecraft.client.gui.widget.ScrollableWidget;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.List;

/**
 * Multi-line edit boxes ({@link EditBoxWidget}: the report comment box, …) type like the text box: glyphs rise /
 * sharpen / fade in, deleted ones float away, word-wrap moves glide in 2-D, and the caret is the gliding Apple capsule —
 * {@link TypingAnim#extractMultiline}, as 26.x's {@code MultiLineTypingMixin} does for its {@code MultiLineEditBox}
 * (the book &amp; quill page has its own hook here, {@code BookEditTypingMixin}). 1.21.2 / 1.21.3 (javap):
 * {@code renderContents} draws the placeholder, then per line {@code drawTextWithShadow(TextRenderer, String, x, y,
 * 0xFFE0E0E0)} (before / after the caret), the caret as a {@code fill} bar inside the text or a {@code "_"} at its
 * end, then the selection; the text starts at ({@code getX() + getPadding()}, {@code getY() + getPadding()}) — 1.21.4
 * moved it to {@code getTextX() / getTextY()} of a new {@code ScrollableTextFieldWidget}. While the animated renderer is
 * healthy the vanilla line text and both caret forms are no-ops; placeholder and selection stay vanilla. Any failure
 * falls back to vanilla for good. Extends the target's superclass only to reach its protected getters.
 */
@Mixin(EditBoxWidget.class)
public abstract class EditBoxWidgetTypingMixin extends ScrollableWidget {

    private EditBoxWidgetTypingMixin() {
        super(0, 0, 0, 0, null);
    }

    @Shadow @Final private EditBox editBox;
    @Shadow @Final private TextRenderer textRenderer;

    @Unique private TypingAnim s1mp1e$anim;
    @Unique private static java.lang.reflect.Method s1mp1e$begin, s1mp1e$end;

    @Unique
    private boolean s1mp1e$animated() {
        return s1mp1e$anim != null && !s1mp1e$anim.broken;
    }

    @Inject(method = "renderContents", at = @At(value = "INVOKE", ordinal = 0,
            target = "Lnet/minecraft/client/gui/EditBox;getLines()Ljava/lang/Iterable;"))
    private void s1mp1e$drawAnimated(DrawContext g, int mouseX, int mouseY, float delta, CallbackInfo ci) {
        if (s1mp1e$anim == null) s1mp1e$anim = new TypingAnim();
        if (s1mp1e$anim.broken) return;
        try {
            // EditBox.Substring is a protected record (int beginIndex, int endIndex): read its two components by
            // position, which holds under any mapping (by-name reflection would not survive intermediary names)
            List<int[]> lines = new ArrayList<>();
            Iterable<?> views = this.editBox.getLines();
            for (Object v : views) {
                if (s1mp1e$begin == null) {
                    java.lang.reflect.RecordComponent[] rc = v.getClass().getRecordComponents();
                    s1mp1e$begin = rc[0].getAccessor();
                    s1mp1e$end = rc[1].getAccessor();
                    s1mp1e$begin.setAccessible(true);
                    s1mp1e$end.setAccessible(true);
                }
                lines.add(new int[]{(Integer) s1mp1e$begin.invoke(v), (Integer) s1mp1e$end.invoke(v)});
            }
            s1mp1e$anim.extractMultiline(g, this.textRenderer, this.editBox.getText(), lines, this.getX() + this.getPadding(), this.getY() + this.getPadding(),
                    this.textRenderer.fontHeight, 0xFFE0E0E0, true, this.editBox.getCursor(),
                    this.editBox.getCurrentLineIndex(), this.isFocused());
        } catch (Throwable t) {
            s1mp1e$anim.broken = true;
            System.out.println("[S1mp1e] multi-line typing animation disabled: " + t);
        }
    }

    /** The per-line text and the {@code "_"} end caret. */
    @Redirect(method = "renderContents", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/DrawContext;drawTextWithShadow(Lnet/minecraft/client/font/TextRenderer;Ljava/lang/String;III)I"))
    private int s1mp1e$vanillaText(DrawContext g, TextRenderer font, String text, int x, int y, int color) {
        return s1mp1e$animated() ? x : g.drawTextWithShadow(font, text, x, y, color);
    }

    /** The insert caret bar (the only fill of renderContents; the selection is drawn by drawSelection). */
    @Redirect(method = "renderContents", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/DrawContext;fill(IIIII)V"))
    private void s1mp1e$vanillaCaret(DrawContext g, int x0, int y0, int x1, int y1, int color) {
        if (!s1mp1e$animated()) g.fill(x0, y0, x1, y1, color);
    }
}
