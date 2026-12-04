package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.gui.LiquidLoader;
import dev.s1mp1e.client.gui.LoadingCard;
import net.minecraft.client.gui.screen.ProgressScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.text.Text;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Progress screen (level conversion / save) in the {@link LoadingCard} look: pure black, the {@link LiquidLoader} drop
 * above the title (vanilla's, at y 70) and the title and task/percent line (y 90, drawn by vanilla only once there is a
 * task and a non-zero progress) in the quiet grey. The percentage stays in that text line; the drop keeps spinning.
 *
 * <p>1.17.1 (verified with javap, as 1.18.2): {@code ProgressScreen.render} calls {@code renderBackground(MatrixStack)} itself, then
 * draws both lines with the inherited static {@code drawCenteredText(MatrixStack, TextRenderer, Text, III)} (referenced
 * through ProgressScreen), then {@code super.render}. It does not override {@code renderBackground}, so this mixin adds
 * the override and paints black there. On the {@code done} frame vanilla returns before drawing anything.
 */
@Mixin(ProgressScreen.class)
public abstract class ProgressScreenGlassMixin extends Screen {
   protected ProgressScreenGlassMixin(Text title) {
      super(title);
   }

   @Override
   public void renderBackground(MatrixStack matrices) {
      LoadingCard.black(matrices, this.width, this.height);
   }

   @Inject(method = "render", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/screen/ProgressScreen;renderBackground(Lnet/minecraft/client/util/math/MatrixStack;)V",
         shift = At.Shift.AFTER))
   private void s1mp1e$drop(MatrixStack matrices, int mouseX, int mouseY, float delta, CallbackInfo ci) {
      LiquidLoader.draw(matrices, this, this.width / 2.0F, 70.0F - LiquidLoader.RISE, -1.0F);
   }

   @ModifyArg(method = "render", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/screen/ProgressScreen;drawCenteredText(Lnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/font/TextRenderer;Lnet/minecraft/text/Text;III)V"),
         index = 5)
   private int s1mp1e$textGrey(int color) {
      return LoadingCard.TEXT_ARGB;
   }
}
