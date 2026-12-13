package dev.s1mp1e.client.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The package-private {@code ItemCooldowns$CooldownInstance} record's ticks (see {@link ItemCooldownsAccessor}). */
@Mixin(targets = "net.minecraft.world.item.ItemCooldowns$CooldownInstance")
public interface CooldownInstanceAccessor {
    @Accessor("startTime") int s1mp1e$startTime();
    @Accessor("endTime") int s1mp1e$endTime();
}
