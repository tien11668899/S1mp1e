package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.gui.LiquidLoader;
import dev.s1mp1e.client.gui.LoadingCard;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.DownloadingTerrainScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.text.Text;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * "Loading terrain…" after joining a server, in the {@link LoadingCard} look: pure black, the {@link LiquidLoader} drop
 * above the line (vanilla's, at height/2 - 50) and the line in the quiet grey, so the join reads as one black screen
 * from the connect screen to the world.
 *
 * <p>1.21.1–1.21.5 (verified with javap): {@code renderBackground} switches on the world-entry reason (OTHER = the blurred,
 * darkened panorama; NETHER_PORTAL / END_PORTAL = the portal art of a dimension change). Only OTHER, the join, gets
 * the black; a portal trip keeps vanilla's portal background and text.
 */
@Mixin(DownloadingTerrainScreen.class)
public abstract class DownloadingTerrainScreenGlassMixin extends Screen {
   @Shadow @Final private DownloadingTerrainScreen.WorldEntryReason worldEntryReason;

   protected DownloadingTerrainScreenGlassMixin(Text title) {
      super(title);
   }

   @Unique
   private boolean s1mp1e$joining() {
      return this.worldEntryReason == DownloadingTerrainScreen.WorldEntryReason.OTHER;
   }

   @Inject(method = "renderBackground", at = @At("HEAD"), cancellable = true)
   private void s1mp1e$black(DrawContext ctx, int mouseX, int mouseY, float delta, CallbackInfo ci) {
      if (!s1mp1e$joining()) return;
      LoadingCard.black(ctx, this.width, this.height);
      ci.cancel();
   }

   @Inject(method = "render", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/screen/Screen;render(Lnet/minecraft/client/gui/DrawContext;IIF)V",
         shift = At.Shift.AFTER))
   private void s1mp1e$drop(DrawContext ctx, int mouseX, int mouseY, float delta, CallbackInfo ci) {
      if (s1mp1e$joining()) LiquidLoader.draw(ctx, this, this.width / 2.0F, this.height / 2 - 50 - LiquidLoader.RISE, -1.0F);
   }

   @ModifyArg(method = "render", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/DrawContext;drawCenteredTextWithShadow(Lnet/minecraft/client/font/TextRenderer;Lnet/minecraft/text/Text;III)V"),
         index = 4)
   private int s1mp1e$textGrey(int color) {
      return s1mp1e$joining() ? LoadingCard.TEXT_ARGB : color;
   }
}
