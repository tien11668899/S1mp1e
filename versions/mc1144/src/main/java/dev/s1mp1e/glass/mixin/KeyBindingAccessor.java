package dev.s1mp1e.glass.mixin;

import net.minecraft.client.options.KeyBinding;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The physical key state ({@code KeyBinding.pressed}), read by ToggleSprint's latch without its own OR-in. */
@Mixin(KeyBinding.class)
public interface KeyBindingAccessor {
    @Accessor("pressed")
    boolean s1mp1e$rawPressed();
}
