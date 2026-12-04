package dev.s1mp1e.glass.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * A cooldown entry's two ticks (start and end, unnamed in 1.13.2's mappings: {@code field_17199} / {@code field_17200}).
 * The caller takes the larger as the end, so it never depends on which is which.
 */
@Mixin(targets = "net.minecraft.class_2686$class_2687")
public interface CooldownInstanceAccessor {
    @Accessor("field_17199") int s1mp1e$tickA();
    @Accessor("field_17200") int s1mp1e$tickB();
}
