package dev.s1mp1e.glass.mixin;

import net.minecraft.client.sound.Channel;
import net.minecraft.client.sound.SoundSystem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The sound system's source pool and whether it is started, for the CS2 knife's sounds ({@code KnifeSounds}). */
@Mixin(SoundSystem.class)
public interface SoundSystemAccessor {
    @Accessor("channel") Channel s1mp1e$channel();
    @Accessor("started") boolean s1mp1e$started();
}
