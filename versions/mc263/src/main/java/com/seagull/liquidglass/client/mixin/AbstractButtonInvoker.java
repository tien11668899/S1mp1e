package com.seagull.liquidglass.client.mixin;

import net.minecraft.client.gui.ActiveTextCollector;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** AbstractWidget's protected label drawing, for ButtonLookLabelMixin. */
@Mixin({AbstractWidget.class})
public interface AbstractButtonInvoker {
   @Invoker("extractScrollingStringOverContents")
   void lg$extractScrollingStringOverContents(ActiveTextCollector text, Component message, int margin);
}
