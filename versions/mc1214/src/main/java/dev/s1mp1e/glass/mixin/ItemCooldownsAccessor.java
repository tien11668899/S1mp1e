package dev.s1mp1e.glass.mixin;

import java.util.Map;
import net.minecraft.entity.player.ItemCooldownManager;
import net.minecraft.util.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** {@link dev.s1mp1e.client.module.CooldownsModule}: the player's running cooldowns (group → start/end tick). */
@Mixin(ItemCooldownManager.class)
public interface ItemCooldownsAccessor {
    /** Values are {@code ItemCooldownManager$Entry}, read through {@link CooldownInstanceAccessor}. */
    @Accessor("entries") Map<Identifier, ?> s1mp1e$cooldowns();
    @Accessor("tick") int s1mp1e$tickCount();
}
