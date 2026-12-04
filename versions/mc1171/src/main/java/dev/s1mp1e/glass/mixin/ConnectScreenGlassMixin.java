package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.gui.LiquidLoader;
import dev.s1mp1e.client.gui.LoadingCard;
import net.minecraft.client.gui.screen.ConnectScreen;   // pre-1.20.2 package
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.util.math.MatrixStack;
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
 * <p>1.17.1 (verified with javap, as 1.18.2): {@code ConnectScreen.render} calls {@code renderBackground(MatrixStack)} itself, then
 * draws the status line with the inherited static {@code drawCenteredText} (referenced through ConnectScreen), then
 * {@code super.render} (the button). {@code ConnectScreen} does not override {@code renderBackground}, so this mixin adds
 * the override and paints black there; the drop is drawn right after that call, under the text that follows.
 */
@Mixin(ConnectScreen.class)
public abstract class ConnectScreenGlassMixin extends Screen {
   protected ConnectScreenGlassMixin(Text title) {
      super(title);
   }

   @Override
   public void renderBackground(MatrixStack matrices) {
      LoadingCard.black(matrices, this.width, this.height);
   }

   @Inject(method = "render", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/screen/ConnectScreen;renderBackground(Lnet/minecraft/client/util/math/MatrixStack;)V",
         shift = At.Shift.AFTER))
   private void s1mp1e$drop(MatrixStack matrices, int mouseX, int mouseY, float delta, CallbackInfo ci) {
      LiquidLoader.draw(matrices, this, this.width / 2.0F, this.height / 2 - 50 - LiquidLoader.RISE, -1.0F);
   }

   @ModifyArg(method = "render", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/screen/ConnectScreen;drawCenteredText(Lnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/font/TextRenderer;Lnet/minecraft/text/Text;III)V"),
         index = 5)
   private int s1mp1e$statusGrey(int color) {
      return LoadingCard.TEXT_ARGB;
   }
}
