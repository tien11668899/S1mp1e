package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.S1mp1eConfig;
import dev.s1mp1e.glass.S1mp1eClient;
import net.minecraft.client.Keyboard;
import net.minecraft.client.MinecraftClient;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Event side of the menu key (26.3's {@code MenuKeyEventMixin}, on GLFW): a PRESS of the configured menu key with no
 * screen open raises {@link S1mp1eClient#menuKeyEvent}, and the client-tick poll opens the config screen. The poll alone
 * reads the key's state 20 times a second, so a quick tap between two ticks could be missed.
 *
 * <p>Only while no screen is open: with a screen up the press belongs to it (the config screen closes on the menu key,
 * and a flag raised here would reopen it on the next tick). {@code Keyboard.onKey(long, int, int, int, int)} is the
 * GLFW key callback; HEAD sees every key event before vanilla dispatches it.
 */
@Mixin(Keyboard.class)
public abstract class MenuKeyEventMixin {
    @Inject(method = "onKey(JIIII)V", at = @At("HEAD"))
    private void s1mp1e$menuKeyEvent(long window, int key, int scancode, int action, int modifiers, CallbackInfo ci) {
        try {
            if (action != GLFW.GLFW_PRESS) return;   // not release (0) or repeat (2)
            int want = S1mp1eConfig.getMenuKey();
            if (want <= 0 || key != want) return;
            MinecraftClient mc = MinecraftClient.getInstance();
            if (mc == null || mc.currentScreen != null || mc.getWindow() == null || window != mc.getWindow().getHandle()) return;
            S1mp1eClient.menuKeyEvent = true;
        } catch (Throwable ignored) {
            // never break key handling
        }
    }
}
