package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.gui.LiquidLoader;
import dev.s1mp1e.client.gui.LoadingCard;
import net.minecraft.client.gui.screen.ConnectScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.text.Text;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Connecting screen in the {@link LoadingCard} look: pure black, the {@link LiquidLoader} drop above the status line
 * (vanilla's, centred at height/2 - 50) and that line in the quiet grey. The cancel button stays its own glass button.
 *
 * <p>1.14.4–1.15.2 (verified with javap on both): {@code ConnectScreen.render(int, int, float)} calls {@code renderBackground()}
 * itself, then draws the status line with the inherited {@code drawCenteredString(TextRenderer, String, III)}, then
 * {@code super.render} (the button). {@code ConnectScreen} does not override {@code renderBackground}, so this mixin adds
 * the override and paints black there; the drop is drawn right after that call, under the text that follows.
 */
@Mixin(ConnectScreen.class)
public abstract class ConnectScreenGlassMixin extends Screen {
   protected ConnectScreenGlassMixin(Text title) {
      super(title);
   }

   @Override
   public void renderBackground() {
      LoadingCard.black(this.width, this.height);
   }

   @Inject(method = "render", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/screen/ConnectScreen;renderBackground()V",
         shift = At.Shift.AFTER))
   private void s1mp1e$drop(int mouseX, int mouseY, float delta, CallbackInfo ci) {
      LiquidLoader.draw(this, this.width / 2.0F, this.height / 2 - 50 - LiquidLoader.RISE, -1.0F);
   }

   @ModifyArg(method = "render", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/screen/ConnectScreen;drawCenteredString(Lnet/minecraft/client/font/TextRenderer;Ljava/lang/String;III)V"),
         index = 4)
   private int s1mp1e$statusGrey(int color) {
      return LoadingCard.TEXT_ARGB;
   }
}
