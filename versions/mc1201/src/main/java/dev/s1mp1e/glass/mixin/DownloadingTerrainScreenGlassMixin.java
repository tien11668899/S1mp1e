package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.gui.LiquidLoader;
import dev.s1mp1e.client.gui.LoadingCard;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.DownloadingTerrainScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.text.Text;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * "Loading terrain…" after joining a server or changing dimension, in the {@link LoadingCard} look: pure black, the
 * {@link LiquidLoader} drop above the line (vanilla's, at height/2 - 50) and the line in the quiet grey, so the join reads
 * as one black screen from the connect screen to the world.
 *
 * <p>1.20.1 (verified with javap): {@code render} calls the inherited {@code renderBackgroundTexture(DrawContext)} (the
 * dirt; 1.20.1 has no portal backgrounds yet), then the line, then {@code super.render}. This mixin adds the override
 * and paints black there; the drop is drawn right after that call.
 */
@Mixin(DownloadingTerrainScreen.class)
public abstract class DownloadingTerrainScreenGlassMixin extends Screen {
   protected DownloadingTerrainScreenGlassMixin(Text title) {
      super(title);
   }

   @Override
   public void renderBackgroundTexture(DrawContext ctx) {
      LoadingCard.black(ctx, this.width, this.height);
   }

   @Inject(method = "render", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/screen/DownloadingTerrainScreen;renderBackgroundTexture(Lnet/minecraft/client/gui/DrawContext;)V",
         shift = At.Shift.AFTER))
   private void s1mp1e$drop(DrawContext ctx, int mouseX, int mouseY, float delta, CallbackInfo ci) {
      LiquidLoader.draw(ctx, this, this.width / 2.0F, this.height / 2 - 50 - LiquidLoader.RISE, -1.0F);
   }

   @ModifyArg(method = "render", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/DrawContext;drawCenteredTextWithShadow(Lnet/minecraft/client/font/TextRenderer;Lnet/minecraft/text/Text;III)V"),
         index = 4)
   private int s1mp1e$textGrey(int color) {
      return LoadingCard.TEXT_ARGB;
   }
}
