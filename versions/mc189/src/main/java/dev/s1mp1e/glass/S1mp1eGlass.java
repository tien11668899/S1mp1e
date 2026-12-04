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
        // NameTags "Refract": tags captured in Render.renderLivingLabel (GlassExtrasTransformer) are drawn as refracting
        // glass in the HUD pass, right after GlassHudHandler grabbed the world-only backdrop.
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.glass.hook.NameTagGlass());
        // TNT fuse labels over lit TNT (projected at RenderWorldLastEvent, drawn in the HUD pass with the name tags)
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.glass.hook.TntCountdown());
        // the glass cape: cloth stepped and drawn at RenderWorldLastEvent (after the world, before the hand)
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.client.cape.GlassCape.Hook());
        // In-world blur behind non-container screens (pause menu, Options). Registered
        // BEFORE the container handler so containers still keep their own gradient.
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.glass.hook.GlassMenuBlurHandler());
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.glass.hook.GlassContainerHandler());
        // Glass for the remaining non-container screens (book) — feature A.
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.glass.hook.GlassScreenHandler());
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.glass.hook.GlassTooltipHandler());
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.glass.hook.GlassItemNameHandler());
        // Feature H1 — Block Outline re-skin. Listens for Forge's DrawBlockHighlightEvent
        // (fired only when the player is already looking at a block); inert unless the module
        // is enabled. Pure recolour/width of the outline vanilla already draws — fair-play.
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.glass.hook.BlockOutlineHook());
        // Buttons are now fully replaced by the ASM ButtonHook (drawButton head
        // splice), so the old DrawScreenEvent.Pre under-painter is gone — keeping
        // it double-composited every capsule and advanced the slider springs twice.
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.glass.hook.GlassScreenFadeHandler());
        // 每幀最上層：畫面切換的快照交叉淡化（GlassScreenFadeHandler 只負責觸發）。
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.glass.hook.GlassTopLayer());
        // 第 7 組：關掉聊天時，輸入框玻璃淡出、打到一半的字往上飄走。
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.glass.hook.ChatCloseHook());
        // 第 10 組：每次啟動第一次顯示標題畫面之前，先播 S1mp1e 品牌開場（純黑底）。
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.glass.hook.BrandIntroHandler());
        System.out.println("[S1mp1e] glass handlers registered");

        // Bring up the combat/QoL module subsystem. Must happen at FMLInitialization --
        // Minecraft.mcDataDir is populated by now, which the config loader needs.
        dev.s1mp1e.client.ModuleManager.init();

        // Forge-event side of the camera modules (SteadyFOV FOV clamp + the Fullbright
        // render-tick fallback). Registered after ModuleManager.init() so every module
        // the handlers read already exists.
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.client.CameraEvents());

        // Chinese input fix: the IME off in the world, on in text boxes (Forge events; this build has no mixins).
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.client.ImeEvents());

        // One central per-frame HUD dispatch (the 1.8.9 counterpart of mc1211's
        // HudRenderCallback): iterates the modules and calls renderHud() on each enabled
        // HudRenderer, so HUD modules no longer self-subscribe to the overlay event.
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.client.HudRenderDispatcher());

        // One rebindable key per module, listed under "S1mp1e" in vanilla's
        // Controls screen. Registered after init() so every module exists.
        dev.s1mp1e.client.KeybindHandler keys = new dev.s1mp1e.client.KeybindHandler();
        keys.register();
        MinecraftForge.EVENT_BUS.register(keys);

        // DEV screenshot harness driver (RenderTickEvent END). Completely inert unless the
        // S1MP1E_SHOT / S1MP1E_AUDIT environment variables are set, so it is harmless in a
        // normal launcher build; it ships in the jar and only wakes up under those vars.
        MinecraftForge.EVENT_BUS.register(new dev.s1mp1e.client.DevShotDriver());
    }
}
