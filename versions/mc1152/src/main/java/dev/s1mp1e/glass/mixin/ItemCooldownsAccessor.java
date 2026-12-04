package dev.s1mp1e.glass.mixin;

import java.util.Map;
import net.minecraft.item.Item;
import net.minecraft.entity.player.ItemCooldownManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** {@link dev.s1mp1e.client.module.CooldownsModule}: the player's running cooldowns (item → start/end tick; per item before 1.21.2). */
@Mixin(ItemCooldownManager.class)
public interface ItemCooldownsAccessor {
    /** Values are {@code ItemCooldownManager$Entry}, read through {@link CooldownInstanceAccessor}. */
    @Accessor("entries") Map<Item, ?> s1mp1e$cooldowns();
    @Accessor("tick") int s1mp1e$tickCount();
}
