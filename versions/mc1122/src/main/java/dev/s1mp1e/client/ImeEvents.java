package dev.s1mp1e.client;

import net.minecraftforge.client.event.GuiOpenEvent;
import net.minecraftforge.client.event.GuiScreenEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;

/**
 * Forge side of {@link Ime}: settle the IME when a screen closes (before the first key in the world), once a new screen
 * has initialised (its text box is focused by then), after every key and click inside a screen (focus moves, the chat
 * line becomes a command), and once per client tick for anything else.
 */
public final class ImeEvents {
    @SubscribeEvent
    public void onOpen(GuiOpenEvent e) {
        Ime.opening(e.getGui());
    }

    @SubscribeEvent
    public void onInit(GuiScreenEvent.InitGuiEvent.Post e) {
        Ime.update();
    }

    @SubscribeEvent
    public void onKey(GuiScreenEvent.KeyboardInputEvent.Post e) {
        Ime.update();
    }

    @SubscribeEvent
    public void onMouse(GuiScreenEvent.MouseInputEvent.Post e) {
        Ime.update();
    }

    @SubscribeEvent
    public void onTick(TickEvent.ClientTickEvent e) {
        if (e.phase == TickEvent.Phase.START) Ime.update();
    }
}
