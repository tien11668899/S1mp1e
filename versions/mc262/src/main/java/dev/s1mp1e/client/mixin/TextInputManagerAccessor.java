package dev.s1mp1e.client.mixin;

import com.mojang.blaze3d.platform.TextInputManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** {@link dev.s1mp1e.client.Ime}: the player's remembered IME state, put back when the next text box takes focus. */
@Mixin(TextInputManager.class)
public interface TextInputManagerAccessor {
    @Accessor("imeRequested") void s1mp1e$setImeRequested(boolean requested);
}
