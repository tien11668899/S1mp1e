package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.gui.LiquidLoader;
import dev.s1mp1e.client.gui.LoadingCard;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.ProgressScreen;
import net.minecraft.client.gui.screen.Screen;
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
 * <p>1.20.1 (verified with javap): {@code ProgressScreen.render} calls {@code renderBackground(DrawContext)} itself, then
 * draws both lines with {@code drawCenteredTextWithShadow(TextRenderer, Text, III)}, then {@code super.render}. It does
 * not override {@code renderBackground}, so this mixin adds the override and paints black there. On the {@code done}
 * frame vanilla returns before drawing anything, so neither the drop nor the black shows.
 */
@Mixin(ProgressScreen.class)
public abstract class ProgressScreenGlassMixin extends Screen {
   protected ProgressScreenGlassMixin(Text title) {
      super(title);
   }

   @Override
   public void renderBackground(DrawContext ctx) {
      LoadingCard.black(ctx, this.width, this.height);
   }

   @Inject(method = "render", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/screen/ProgressScreen;renderBackground(Lnet/minecraft/client/gui/DrawContext;)V",
         shift = At.Shift.AFTER))
   private void s1mp1e$drop(DrawContext ctx, int mouseX, int mouseY, float delta, CallbackInfo ci) {
      LiquidLoader.draw(ctx, this, this.width / 2.0F, 70.0F - LiquidLoader.RISE, -1.0F);
   }

   @ModifyArg(method = "render", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/DrawContext;drawCenteredTextWithShadow(Lnet/minecraft/client/font/TextRenderer;Lnet/minecraft/text/Text;III)V"),
         index = 4)
   private int s1mp1e$textGrey(int color) {
      return LoadingCard.TEXT_ARGB;
   }
}
