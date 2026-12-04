package dev.s1mp1e.glass;

import dev.s1mp1e.glass.hook.GlassHudHandler;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLInitializationEvent;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

/**
 * S1mp1e Client — 1.8.9 line. A port of LiquidGlass26 onto MC 1.8.9.
 *
 * <p>This is a UI mod, not a utility client: it replaces vanilla's flat GUI
 * chrome with the liquid-glass treatment (Snell refraction, dispersion,
 * Fresnel rim, drop shadow, measured Apple springs) and nothing else.
 */
@Mod(modid = S1mp1eGlass.MODID, name = "S1mp1e Client", version = S1mp1eGlass.VERSION,
     clientSideOnly = true)
public final class S1mp1eGlass {

    public static final String MODID   = "s1mp1e";
    public static final String VERSION = "0.1.0";

    @Mod.EventHandler
    @SideOnly(Side.CLIENT)
    public void preInit(FMLPreInitializationEvent e) {
        System.out.println("[S1mp1e] preInit — liquid glass " + VERSION);
    }

    @Mod.EventHandler
    @SideOnly(Side.CLIENT)
    public void init(FMLInitializationEvent e) {
        // 26.3 perf experiments, on the main (render) thread; both stay off unless their environment variable is set.
        // Guarded here too: CoreIsolation links against JNA.
        try { dev.s1mp1e.client.perf.CoreIsolation.start(); } catch (Throwable t) { System.out.println("[S1mp1e] core isolation unavailable: " + t); }
        try { dev.s1mp1e.client.perf.ThreadPriorities.start(); } catch (Throwable ignored) { }
        MinecraftForge.EVENT_BUS.register(new GlassHudHandler());
        // NameTags "Refract": tags captured in EntityRenderer.drawNameplate (GlassExtrasTransformer) are drawn as
        // refracting glass in the HUD pass, right after GlassHudHandler grabbed the world-only backdrop.
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.glass.hook.NameTagGlass());
        // TNT fuse labels over lit TNT (projected at RenderWorldLastEvent, drawn in the HUD pass with the name tags)
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.glass.hook.TntCountdown());
        // the glass cape: cloth stepped and drawn at RenderWorldLastEvent (after the world, before the hand)
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.client.cape.GlassCape.Hook());
        // In-world blur behind non-container screens (pause menu, Options). Registered
        // BEFORE the container handler so containers still keep their own gradient.
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.glass.hook.GlassMenuBlurHandler());
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.glass.hook.GlassContainerHandler());
        // The book page on glass (26.3 BookGlassMixin; ported from mc189's GlassScreenHandler)
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.glass.hook.GlassScreenHandler());
        // Feature (F): the status-effect list as one glass strip, drawn before the
        // tooltip (R1). Registered AFTER the container handler so its LOW-priority
        // BackgroundDrawnEvent handler reuses the container's fresh grab (R4).
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.glass.hook.GlassEffectHandler());
        // Wave 3: the inventory glides when the recipe book opens/closes (DrawScreenEvent Pre/Post at HIGHEST; the
        // book's slide + the recipe cascade are coremod splices into GuiRecipeBook / GuiButtonRecipe / RecipeBookPage).
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.glass.hook.RecipeBookGlideHandler());
        // R1 + group 5: the frame's top layer (RenderTickEvent END, after the toasts): the glass tooltip recorded in
        // the screen pass, its fade-out ghost, and the screen cross-dissolve snapshot. Replaces GlassTooltipHandler
        // (whose overlay-time ghost pass did not run over the title screen and sat under the toasts).
        dev.s1mp1e.glass.ui.GlassTooltip.deferEnabled = true;
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.glass.hook.GlassTopLayer());
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.glass.hook.GlassItemNameHandler());
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.glass.hook.GlassScreenFadeHandler());
        // group 10: the brand intro, once per session before the first title screen
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.glass.hook.BrandIntroHandler());
        // group 7: the chat input fades out (bar ghost + text lifting off) when chat closes
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.glass.hook.ChatCloseHook());
        // BATCH B (G3): the multi-bar boss health bar, redrawn per bar on Forge's per-bar BossInfo
        // event (blue capsule fill + concentric true-capsule glass). Reuses the overlay-head grab (R4).
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.glass.hook.GlassBossBar());
        // BATCH B (H1): Block Outline module — recolour/re-width the vanilla selection box + optional
        // fill, driven by Forge's DrawBlockHighlightEvent (fires only when looking at a block).
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.glass.hook.BlockOutlineHook());
        System.out.println("[S1mp1e] glass handlers registered");

        // Bring up the combat/QoL module subsystem. Must happen at FMLInitialization --
        // Minecraft.gameDir is populated by now, which the config loader needs.
        dev.s1mp1e.client.ModuleManager.init();

        // Forge-event half of the camera modules (SteadyFOV FOV multiplier, Zoom FOV
        // ease + lazy look-scale fallback, Fullbright render-tick fallback). The ASM
        // half is CameraTransformer/CameraHooks. Registered once, after init() so every
        // module the handlers read already exists (mc189 registration order).
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.client.CameraEvents());

        // Chinese input fix: the IME off in the world, on in text boxes (Forge events; this build has no mixins).
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.client.ImeEvents());

        // Forge-event side of the modules ported from 26.3 by way of mc189o (ToggleSprint's latches, Freelook's
        // per-frame step, the minimap): mc189o drives them from Minecraft.tick / GameRenderer.render, here from
        // ClientTickEvent END and RenderTickEvent START.
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.client.ModuleEvents());

        // One central per-frame HUD dispatch (the 1.12.2 counterpart of mc1211's
        // HudRenderCallback): iterates the modules and calls renderHud() on each enabled
        // HudRenderer at Post(TEXT), so HUD modules never self-subscribe to the overlay
        // event. It also cancels vanilla's POTION_ICONS while PotionHUD replaces them.
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.client.HudRenderDispatcher());

        // One rebindable key per module, listed under "S1mp1e" in vanilla's
        // Controls screen. Registered after init() so every module exists.
        dev.s1mp1e.client.KeybindHandler keys = new dev.s1mp1e.client.KeybindHandler();
        keys.register();
        MinecraftForge.EVENT_BUS.register(keys);

        // DEV screenshot harness + coremod audit. Registered unconditionally but completely inert
        // unless the S1MP1E_SHOT / S1MP1E_AUDIT environment variables are set (a normal run only
        // pays a cheap early return per frame). Driven from RenderTickEvent.END.
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.client.DevShot());
    }
}
