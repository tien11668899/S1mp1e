package dev.s1mp1e.client.mixin;

import java.util.Map;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemCooldowns;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** {@link dev.s1mp1e.client.module.CooldownsModule}: the player's running cooldowns (group → start/end tick). */
@Mixin(ItemCooldowns.class)
public interface ItemCooldownsAccessor {
    /** Values are {@code ItemCooldowns$CooldownInstance}, read through {@link CooldownInstanceAccessor}. */
    @Accessor("cooldowns") Map<ResourceLocation, ?> s1mp1e$cooldowns();
    @Accessor("tickCount") int s1mp1e$tickCount();
}
