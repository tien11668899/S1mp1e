package dev.s1mp1e.client;

import dev.s1mp1e.client.module.FreelookModule;
import dev.s1mp1e.client.module.MinimapModule;
import dev.s1mp1e.client.module.ToggleSprintModule;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;

/**
 * Forge-event side of the modules ported from 26.3 by way of mc189o (1.12.2 line). mc189o drives these from its
 * {@code MinecraftMixin} at the tail of {@code Minecraft.tick} and from {@code FreelookCameraMixin} at the head of
 * {@code GameRenderer.render}; on Forge the same points are {@link TickEvent.ClientTickEvent} END (posted once at the
 * end of {@code Minecraft.runTick}, after the keyboard was read and the player moved) and
 * {@link TickEvent.RenderTickEvent} START (posted by {@code Minecraft.runGameLoop} right before
 * {@code EntityRenderer.updateCameraAndRender}).
 *
 * <ul>
 *   <li><b>ToggleSprint</b>: the press edges of the sprint / sneak keys flip their latches (tick).</li>
 *   <li><b>Freelook</b>: the per-frame step before the camera is set up (render tick), and the reset when the world
 *       is left mid-freelook (tick).</li>
 *   <li><b>Minimap</b>: the full-screen map key, and freeing the map texture after the switch-off fade or when the
 *       world is left (tick). Its chunk and block updates come from a listener on the client world
 *       ({@code MinimapData}), not from here.</li>
 * </ul>
 *
 * <p>Every call is guarded on its own, so one module failing never stops the others. Registered once on
 * {@code MinecraftForge.EVENT_BUS} from {@code S1mp1eGlass.init}, after {@code ModuleManager.init()}.
 */
public final class ModuleEvents {

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent e) {
        if (e.phase != TickEvent.Phase.END) return;
        try {
            ToggleSprintModule.tick();
        } catch (Throwable t) {
            // never take the tick down for a toggle
        }
        try {
            FreelookModule.tick();
        } catch (Throwable t) {
            // never-throw
        }
        try {
            MinimapModule.tick();
        } catch (Throwable t) {
            // never-throw
        }
    }

    @SubscribeEvent
    public void onRenderTick(TickEvent.RenderTickEvent e) {
        if (e.phase != TickEvent.Phase.START) return;
        try {
            FreelookModule.frame();
        } catch (Throwable t) {
            // never take the frame down for the camera
        }
    }
}
