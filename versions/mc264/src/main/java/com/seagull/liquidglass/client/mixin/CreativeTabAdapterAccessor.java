package com.seagull.liquidglass.client.mixin;

import net.minecraft.world.item.CreativeModeTab;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 26.4's creative tab buttons hold their tab through this private adapter: the glass band needs its row and column. */
@Mixin(targets = "net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen$CreativeModeTabAdapter")
public interface CreativeTabAdapterAccessor {
   @Accessor("tab")
   CreativeModeTab liquidglass$tab();
}
