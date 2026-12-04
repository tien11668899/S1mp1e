package dev.s1mp1e.glass.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The package-private {@code ItemCooldownManager$Entry} record's ticks (see {@link ItemCooldownsAccessor}). */
@Mixin(targets = "net.minecraft.entity.player.ItemCooldownManager$Entry")
public interface CooldownInstanceAccessor {
    @Accessor("startTick") int s1mp1e$startTime();
    @Accessor("endTick") int s1mp1e$endTime();
}
