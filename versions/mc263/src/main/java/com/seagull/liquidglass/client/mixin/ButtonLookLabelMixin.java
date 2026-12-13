package com.seagull.liquidglass.client.mixin;

import net.minecraft.client.gui.ActiveTextCollector;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * A vanilla button's label in its glass's look (UIKit flips the glass and the content on it together over a very bright
 * backdrop, GlassGroups.look): unstyled text white -> black, a disabled button's grey -> the light look's; text that
 * carries its own colour keeps it.
 */
@Mixin({AbstractButton.class})
public abstract class ButtonLookLabelMixin {
   @Redirect(
      method = {"extractDefaultLabel"},
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/gui/components/AbstractButton;extractScrollingStringOverContents(Lnet/minecraft/client/gui/ActiveTextCollector;Lnet/minecraft/network/chat/Component;I)V"
      ),
      require = 0
   )
   private void lg$lookLabel(AbstractButton self, ActiveTextCollector text, Component message, int margin) {
      float look = com.seagull.liquidglass.client.render.GlassGroups.look(self);
      if (look > 0.001F) {
         int dark = self.active ? 0xFFFFFF : 0xA0A0A0;
         int light = self.active ? 0x000000 : 0x8E8E93;
         int r = Math.round(((dark >> 16) & 255) + (((light >> 16) & 255) - ((dark >> 16) & 255)) * look);
         int gg = Math.round(((dark >> 8) & 255) + (((light >> 8) & 255) - ((dark >> 8) & 255)) * look);
         int b = Math.round((dark & 255) + ((light & 255) - (dark & 255)) * look);
         int rgb = (r << 16) | (gg << 8) | b;
         message = Component.empty().append(message).withStyle(st -> st.getColor() == null ? st.withColor(rgb) : st);
      }
      ((AbstractButtonInvoker) self).lg$extractScrollingStringOverContents(text, message, margin);
   }
}
