package dev.s1mp1e.glass.mixin;

import net.minecraft.client.sound.Channel;
import net.minecraft.client.sound.SoundSystem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * The CS2 knife's sounds ({@code KnifeSounds}): the sound system's {@link Channel} (it creates, ticks and releases the
 * OpenAL sources) and whether the sound system has started (nothing is pushed onto a library that is not up yet).
 */
@Mixin(SoundSystem.class)
public interface SoundSystemAccessor {
    @Accessor("channel")
    Channel s1mp1e$channel();

    @Accessor("started")
    boolean s1mp1e$started();
}
