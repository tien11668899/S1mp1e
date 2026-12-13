package com.seagull.liquidglass.client.mixin;

import java.util.List;
import net.minecraft.client.gui.components.inventory.SlotGroup;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin({AbstractContainerScreen.class})
public interface AbstractContainerScreenAccessor {
   @Accessor("leftPos")
   int liquidglass$leftPos();

   @Accessor("leftPos")
   void liquidglass$setLeftPos(int value);

   @Accessor("topPos")
   int liquidglass$topPos();

   @Accessor("imageWidth")
   int liquidglass$imageWidth();

   @Accessor("imageHeight")
   int liquidglass$imageHeight();

   /** 26.4: the slots are widgets in these groups, placed from leftPos when the screen lays out. */
   @Accessor("slotGroups")
   List<SlotGroup> liquidglass$slotGroups();
}
