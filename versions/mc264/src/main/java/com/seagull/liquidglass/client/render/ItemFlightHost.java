package com.seagull.liquidglass.client.render;

import net.minecraft.world.inventory.Slot;

/**
 * A container screen with item flights ({@code ItemFlightMixin}): since 26.4 every slot draws itself (a
 * {@code SlotWidget}), so a slot asks its screen whether an item is still flying toward it and it must stay empty.
 */
public interface ItemFlightHost {
   boolean liquidglass$flightHides(Slot slot);
}
