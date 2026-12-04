package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.gui.LiquidLoader;
import dev.s1mp1e.client.gui.LoadingCard;
import dev.s1mp1e.glass.render.GlassProgram;
import net.minecraft.client.font.MultilineText;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawableHelper;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.TaskScreen;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.text.Text;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Waiting screen ({@code TaskScreen} — Mojang's {@code GenericWaitingScreen}) in the {@link LoadingCard} look: pure
 * black, the title (vanilla's, at y 80) in the quiet grey with the {@link LiquidLoader} drop above it while the task
 * runs, and the result description one {@link LoadingCard#GAP} under the title once there is one.
 *
 * <p>Vanilla 1.19.2 (verified with javap on {@code render}): {@code renderBackground(MatrixStack)}, the title centred at
 * y 80, then EITHER the "o O o" loading dots at y 120 (while there is no description yet) OR the wrapped description at
 * y 120, then {@code super.render} (the button); the text goes through the inherited static {@code drawCenteredText}
 * (referenced through TaskScreen). The dots are dropped in favour of the drop; the description moves up to the row
 * under the title. {@code TaskScreen} does not override {@code renderBackground}, so this mixin adds the override and
 * paints black there.
 */
@Mixin(TaskScreen.class)
public abstract class TaskScreenGlassMixin extends Screen {
    @Unique private static final float TITLE_Y = 80.0f;
    @Shadow private MultilineText description;

    protected TaskScreenGlassMixin(Text title) {
        super(title);
    }

    /** Top of the row under the title (the first description line). */
    @Unique
    private static float s1mp1e$rowTop() {
        return TITLE_Y + LoadingCard.TEXT_H + LoadingCard.GAP;
    }

    @Override
    public void renderBackground(MatrixStack matrices) {
        LoadingCard.black(matrices, this.width, this.height);
    }

    @Inject(method = "render", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/screen/TaskScreen;renderBackground(Lnet/minecraft/client/util/math/MatrixStack;)V",
            shift = At.Shift.AFTER))
    private void s1mp1e$drop(MatrixStack matrices, int mouseX, int mouseY, float delta, CallbackInfo ci) {
        if (this.description == null) LiquidLoader.draw(matrices, this, this.width / 2.0f, TITLE_Y - LiquidLoader.RISE, -1.0f);
    }

    @ModifyArg(method = "render", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/screen/TaskScreen;drawCenteredText(Lnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/font/TextRenderer;Lnet/minecraft/text/Text;III)V"),
            index = 5)
    private int s1mp1e$titleGrey(int color) {
        return LoadingCard.TEXT_ARGB;
    }

    /** The "o O o" dots: replaced by the drop (kept when the drop's program is unavailable). */
    @Redirect(method = "render", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/screen/TaskScreen;drawCenteredText(Lnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/font/TextRenderer;Ljava/lang/String;III)V"))
    private void s1mp1e$noDots(MatrixStack matrices, TextRenderer font, String text, int x, int y, int color) {
        if (!(GlassProgram.ensureReady() && GlassProgram.liquidUsable())) DrawableHelper.drawCenteredText(matrices, font, text, x, y, color);
    }

    /** Description on the row under the title instead of vanilla's y 120. */
    @ModifyArg(method = "render", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/font/MultilineText;drawCenterWithShadow(Lnet/minecraft/client/util/math/MatrixStack;II)I"),
            index = 2)
    private int s1mp1e$descriptionY(int y) {
        return (int) s1mp1e$rowTop();
    }
}
