package dev.s1mp1e.glass.mixin;

import net.minecraft.client.sound.SoundManager;
import net.minecraft.client.sound.SoundSystem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The CS2 knife's sounds stream onto the game's own OpenAL sources: the sound system behind the sound manager. */
@Mixin(SoundManager.class)
public interface SoundManagerAccessor {
    @Accessor("soundSystem")
    SoundSystem s1mp1e$soundSystem();
}
