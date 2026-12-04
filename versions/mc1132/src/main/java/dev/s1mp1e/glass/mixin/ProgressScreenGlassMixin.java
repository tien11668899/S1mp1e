package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.gui.LiquidLoader;
import dev.s1mp1e.client.gui.LoadingCard;
import net.minecraft.client.gui.screen.ProgressScreen;
import net.minecraft.client.gui.screen.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Progress screen (level conversion / save, and world entry on 1.13.2) in the {@link LoadingCard} look: pure black, the
 * {@link LiquidLoader} drop above the title (vanilla's, at y 70) and the title and task/percent line (y 90, drawn by
 * vanilla only once there is a task and a non-zero progress) in the quiet grey. The percentage stays in that text line;
 * the drop keeps spinning. On the world-entry instance the seamless brand loop plays instead (below).
 *
 * <p>1.13.2 (verified with javap, as 1.14.4–1.15.2): {@code ProgressScreen.render(int, int, float)} calls
 * {@code renderBackground()} itself, then draws both lines with the inherited {@code drawCenteredString(TextRenderer,
 * String, III)}, then {@code super.render}. It does not override {@code renderBackground}, so this mixin adds the
 * override and paints black there. On the {@code done} frame vanilla returns before drawing anything.
 */
@Mixin(ProgressScreen.class)
public abstract class ProgressScreenGlassMixin extends Screen {
   /** 1.13.2 world entry: {@code System.nanoTime()} of the first loop frame on this screen. */
   @org.spongepowered.asm.mixin.Unique private long s1mp1e$loopStart;

   protected ProgressScreenGlassMixin() {
      super();
   }

   /**
    * World entry (1.13.2). There is no {@code LevelLoadingScreen} yet: singleplayer world loading shows this screen
    * (opened by {@code startIntegratedServer}, see {@code BootIntroMixin}) and it stays up until the client has joined.
    * On that one instance the vanilla screen is replaced by the seamless brand loop on pure black, exactly as the
    * 1.14+ {@code LevelLoadingScreenGlassMixin} does; any other progress screen keeps the black + drop look below.
    */
   @Inject(method = "render", at = @At("HEAD"), cancellable = true)
   private void s1mp1e$worldEntryLoop(int mouseX, int mouseY, float delta, CallbackInfo ci) {
      if ((Object) this != dev.s1mp1e.client.gui.BrandIntro.worldEntryScreen) {
         return;
      }
      if (!dev.s1mp1e.client.gui.BrandIntro.ready(dev.s1mp1e.client.gui.BrandIntro.MODE_LOOP)) {
         dev.s1mp1e.client.gui.BrandIntro.worldEntryLoopShown = false;
         return;   // pipeline/strip not up - leave the black + drop look below
      }
      long now = System.nanoTime();
      if (this.s1mp1e$loopStart == 0L) {
         this.s1mp1e$loopStart = now;
         dev.s1mp1e.client.gui.BrandIntro.worldEntryFrames = 0;
         dev.s1mp1e.client.gui.BrandIntro.worldEntryFirstNs = now;
      }
      dev.s1mp1e.client.gui.BrandIntro.worldEntryFrames++;
      dev.s1mp1e.client.gui.BrandIntro.worldEntryLastNs = now;
      net.minecraft.client.gui.DrawableHelper.fill(0, 0, this.width, this.height, 0xFF000000);
      dev.s1mp1e.glass.render.GuiFlush.flush();
      dev.s1mp1e.client.gui.BrandIntro.draw((float) ((now - this.s1mp1e$loopStart) / 1.0E9),
            dev.s1mp1e.client.gui.BrandIntro.MODE_LOOP, 1.0F);
      dev.s1mp1e.client.gui.BrandIntro.worldEntryLoopShown = true;
      ci.cancel();
   }

   @Override
   public void renderBackground() {
      LoadingCard.black(this.width, this.height);
   }

   @Inject(method = "render", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/screen/ProgressScreen;renderBackground()V",
         shift = At.Shift.AFTER))
   private void s1mp1e$drop(int mouseX, int mouseY, float delta, CallbackInfo ci) {
      LiquidLoader.draw(this, this.width / 2.0F, 70.0F - LiquidLoader.RISE, -1.0F);
   }

   @ModifyArg(method = "render", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/screen/ProgressScreen;drawCenteredString(Lnet/minecraft/client/font/TextRenderer;Ljava/lang/String;III)V"),
         index = 4)
   private int s1mp1e$textGrey(int color) {
      return LoadingCard.TEXT_ARGB;
   }
}
