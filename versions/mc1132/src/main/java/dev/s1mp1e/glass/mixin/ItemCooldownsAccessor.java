package dev.s1mp1e.glass.mixin;

import java.util.Map;
import net.minecraft.class_2686;
import net.minecraft.item.Item;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * {@link dev.s1mp1e.client.module.CooldownsModule}: the player's running cooldowns (item → entry) and the manager's tick.
 * 1.13.2's ItemCooldownManager is unnamed here ({@code class_2686}); {@code field_12306} is its map, {@code field_12307}
 * its tick (javap: getCooldownProgress reads both).
 */
@Mixin(class_2686.class)
public interface ItemCooldownsAccessor {
    /** Values are {@code class_2686$class_2687} entries, read through {@link CooldownInstanceAccessor}. */
    @Accessor("field_12306") Map<Item, ?> s1mp1e$cooldowns();
    @Accessor("field_12307") int s1mp1e$tickCount();
}
