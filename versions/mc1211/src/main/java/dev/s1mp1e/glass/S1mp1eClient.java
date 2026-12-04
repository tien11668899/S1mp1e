package dev.s1mp1e.glass;

import dev.s1mp1e.client.HudBounds;
import dev.s1mp1e.client.HudRenderer;
import dev.s1mp1e.client.Module;
import dev.s1mp1e.client.ModuleManager;
import dev.s1mp1e.client.S1mp1eConfig;
import dev.s1mp1e.client.hud.HudFade;
import dev.s1mp1e.client.gui.S1mp1eConfigScreen;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.util.InputUtil;

/**
 * Fabric client entrypoint. Glass render layer is shared; this also builds the
 * S1mp1e client modules and opens the in-game config screen on the menu key
 * (default RightShift, GLFW 344; rebindable — stored in modules.json).
 */
public final class S1mp1eClient implements ClientModInitializer {
    public static final String MODID = "s1mp1e";

    private boolean menuWasDown;
    /** Require the menu key to be seen RELEASED once before the first open is allowed. GLFW can
     *  report a key still "pressed" from before the window took focus (e.g. a modifier held while
     *  launching), which used to auto-open the config a few seconds after entering a world. */
    private boolean menuArmed;
    /** Set by {@code MenuKeyEventMixin} when a menu-key PRESS arrives with no screen open; consumed (always) by the next
     *  tick, so a tap shorter than a tick, which the state poll below can miss, still opens the menu (26.3 parity). */
    public static volatile boolean menuKeyEvent;

    @Override
    public void onInitializeClient() {
        System.out.println("[S1mp1e] client init — liquid glass 0.1.0 (1.21.1 Fabric)");
        // Essential compat fallback if our preLaunch ran before Essential's loader put it on the classpath
        dev.s1mp1e.glass.compat.essential.EssentialPreLaunch.retry();
        // 26.3's opt-in render-thread experiments (env S1MP1E_CORE_ISOLATION / S1MP1E_BG_PRIORITY; never throw)
        dev.s1mp1e.client.perf.CoreIsolation.start();
        dev.s1mp1e.client.perf.ThreadPriorities.start();

        // DEV ONLY (set by `runClient` via -Ds1mp1e.preloadMixinTargets=true, never in production): load the
        // widget classes our GUI mixins target right away, so a broken injection (defaultRequire 1) fails at launch
        // instead of the first time a menu opens.
        if (Boolean.getBoolean("s1mp1e.preloadMixinTargets")) {
            for (String target : new String[] {
                    "net.minecraft.client.gui.widget.ClickableWidget",
                    "net.minecraft.client.gui.tab.TabManager",
                    "net.minecraft.client.gui.screen.TaskScreen",
                    "net.minecraft.client.gui.screen.ChatInputSuggestor",
                    "net.minecraft.client.gui.screen.ChatInputSuggestor$SuggestionWindow",
                    "net.minecraft.client.gui.screen.multiplayer.MultiplayerServerListWidget$ServerEntry",
                    "net.minecraft.client.gui.DrawContext",
                    "net.minecraft.client.gui.widget.EntryListWidget",
                    "net.minecraft.client.gui.screen.advancement.AdvancementsScreen",
                    "net.minecraft.client.gui.screen.ingame.CreativeInventoryScreen",
                    "net.minecraft.client.gui.widget.SliderWidget",
                    "net.minecraft.client.option.KeyBinding",
                    // BATCH A new targets — keep this list current so a broken injection fails at launch, not later.
                    "net.minecraft.client.gui.screen.ingame.HandledScreen",
                    "net.minecraft.client.gui.screen.ingame.AbstractInventoryScreen",
                    "net.minecraft.client.gui.screen.ingame.CreativeInventoryScreen",
                    "net.minecraft.client.gui.screen.advancement.AdvancementsScreen",
                    "net.minecraft.client.gui.screen.ingame.BookScreen",
                    // BATCH A stage 2 — list-screen glass + scrollbar + glide targets.
                    "net.minecraft.client.gui.screen.ingame.StonecutterScreen",
                    "net.minecraft.client.gui.screen.ingame.LoomScreen",
                    "net.minecraft.client.gui.screen.ingame.MerchantScreen",
                    // BATCH B — HUD overlay (G) + module (H) targets.
                    "net.minecraft.client.gui.hud.InGameHud",
                    "net.minecraft.client.gui.hud.ChatHud",
                    "net.minecraft.client.gui.screen.ChatScreen",
                    "net.minecraft.client.gui.hud.PlayerListHud",
                    "net.minecraft.client.gui.hud.BossBarHud",
                    "net.minecraft.client.toast.AdvancementToast",
                    "net.minecraft.client.toast.RecipeToast",
                    "net.minecraft.client.toast.SystemToast",
                    "net.minecraft.client.toast.TutorialToast",
                    "net.minecraft.client.render.entity.EntityRenderer",
                    "net.minecraft.client.render.WorldRenderer",
                    // Verify pass — A stats/social/book-edit, list chrome, outline line-width phase.
                    "net.minecraft.client.gui.screen.Screen",
                    "net.minecraft.client.gui.screen.StatsScreen",
                    "net.minecraft.client.gui.widget.EntryListWidget",
                    "net.minecraft.client.gui.screen.multiplayer.SocialInteractionsScreen",
                    "net.minecraft.client.gui.screen.ingame.BookEditScreen",
                    "net.minecraft.client.render.RenderPhase$LineWidth",
                    "net.minecraft.client.gui.DrawContext",
                    "net.minecraft.client.render.GameRenderer",
                    // PORT batch — intro/loading/menu/HUD/recipe targets.
                    "net.minecraft.client.gui.screen.SplashOverlay",
                    "net.minecraft.client.gui.screen.world.LevelLoadingScreen",
                    "net.minecraft.client.gui.screen.ProgressScreen",
                    "net.minecraft.client.gui.screen.multiplayer.ConnectScreen",
                    "net.minecraft.client.gui.widget.TabButtonWidget",
                    "net.minecraft.client.gui.widget.PressableWidget",
                    "net.minecraft.client.gui.screen.world.WorldListWidget",
                    "net.minecraft.client.gui.widget.TextFieldWidget",
                    "net.minecraft.client.gui.screen.ingame.AbstractSignEditScreen",
                    "net.minecraft.client.gui.screen.recipebook.RecipeBookWidget",
                    "net.minecraft.client.gui.screen.recipebook.RecipeBookResults",
                    "net.minecraft.client.gui.screen.recipebook.AnimatedResultButton",
                    "net.minecraft.client.gui.widget.TexturedButtonWidget" }) {
                try {
                    Class.forName(target, true, S1mp1eClient.class.getClassLoader());
                    System.out.println("[S1mp1e] mixin target preload OK: " + target);
                } catch (Throwable t) {
                    System.out.println("[S1mp1e] mixin target preload FAILED: " + target + " -> " + t);
                    t.printStackTrace();
                }
            }
        }

        // PORT CHECK (env S1MP1E_MIXIN_AUDIT=1, set only by hand for a test run; the launcher passes env through): apply
        // every mixin of every config now. This jar also runs on 1.21 (install.rs GLASS_SHARED); a target that differs
        // there fails here, at start-up, with the offending mixin in the log, instead of when its screen first opens.
        if ("1".equals(System.getenv("S1MP1E_MIXIN_AUDIT"))) {
            try {
                org.spongepowered.asm.mixin.MixinEnvironment.getCurrentEnvironment().audit();
                System.out.println("[S1mp1e] mixin audit: every target loaded");
            } catch (Throwable t) {
                System.out.println("[S1mp1e] mixin audit FAILED: " + t);
                t.printStackTrace();
            }
        }

        // Build modules + load saved config (guarded internally; never throws).
        try { ModuleManager.init(); } catch (Throwable t) { System.out.println("[S1mp1e] module init failed: " + t); }

        // HUD modules paint here, once per frame. Each module guards itself (F1 /
        // no player), and a throw in one is swallowed so it never kills the HUD pass.
        //
        // NOTE: HudRenderCallback is @Deprecated as of 1.21 (Fabric API moved the HUD to a
        // LayeredDrawer and prefers HudLayerRegistrationCallback). It still fires after the
        // whole HUD in fabric-api 0.116, so our info HUD modules (FPS/coords/keystrokes) draw
        // on top and read correctly; the only downside is these overlays are not a true HUD
        // layer, so a mid-fade vanilla element (toast/title) could momentarily sit above them.
        // We keep HudRenderCallback for parity with the approved 1.20.1 build (which uses the
        // identical registration); migrating only this version would risk changing the approved
        // HUD layering with no measured benefit. Revisit together across versions if it matters.
        // The 1.21.1 equivalent of 26.2's HudDriverMixin: VISIBILITY (not the raw enabled flag) decides drawing, so a
        // module switched on fades in and one switched off keeps drawing while it fades out. Each module is scaled about
        // its own HudBounds centre (0.85 -> 1 ease-out) and HudFade.alpha is published for the draw helpers (HudText /
        // HudGlass / Silhouette) to multiply. The scale is applied through the ctx MatrixStack, which carries text,
        // fills and item icons; the raw-GL liquid-glass backgrounds (drawn under the identity RenderSystem model-view
        // in the HUD pass) can't follow that matrix, so they only alpha-fade — see the per-module notes. Each module
        // runs in its own matrix push/pop inside a try/catch, so one that throws or leaves the stack unbalanced can't
        // shift the next, and HudFade.alpha is always restored to 1.
        HudRenderCallback.EVENT.register((ctx, tickCounter) -> {
            MinecraftClient c = MinecraftClient.getInstance();
            if (c.player == null) return;
            // Glass name-tag plates (NameTags module, Glass mode): the labels were captured + cancelled in world space
            // this frame; draw the refractive glass + text here, over the world backdrop grabbed at InGameHud HEAD. A
            // no-op when nothing was captured (Vanilla / Off / module off), so it costs nothing in those modes.
            try { dev.s1mp1e.client.gui.NameTagGlass.render(ctx); } catch (Throwable ignored) {}
            // TNT fuse labels: the same world-space glass, the same layer
            try { dev.s1mp1e.client.gui.TntCountdown.render(ctx); } catch (Throwable ignored) {}
            for (Module m : ModuleManager.all()) {
                if (!(m instanceof HudRenderer)) continue;
                float vis = HudFade.visibility(m, m.enabled);
                if (vis <= 0.004f) continue;
                ctx.getMatrices().push();
                try {
                    if (vis < 1f && m instanceof HudBounds hb) {
                        float s = HudFade.SCALE_FROM + (1f - HudFade.SCALE_FROM) * HudFade.easeOut(vis);
                        float cx = hb.hudX() + hb.hudW() * 0.5f, cy = hb.hudY() + hb.hudH() * 0.5f;
                        ctx.getMatrices().translate(cx, cy, 0f);
                        ctx.getMatrices().scale(s, s, 1f);
                        ctx.getMatrices().translate(-cx, -cy, 0f);
                    }
                    HudFade.alpha = vis;
                    ((HudRenderer) m).renderHud(ctx);
                } catch (Throwable t) {
                    /* one bad module never breaks the HUD */
                } finally {
                    HudFade.alpha = 1f;
                    ctx.getMatrices().pop();
                }
            }
        });

        // Edge-detected menu-open poll: opens from menus too (currentScreen == null gate).
        // Guards against a spurious open at startup: the window must be focused, and the key must
        // have been observed released at least once (menuArmed) so a stale GLFW "pressed" state
        // carried over from launch can't fire it.
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client == null || client.getWindow() == null) return;
            dev.s1mp1e.client.module.ToggleSprintModule.tick();
            dev.s1mp1e.client.module.FreelookModule.tick();
            dev.s1mp1e.client.module.MinimapModule.tick();
            int mk = S1mp1eConfig.getMenuKey();
            boolean down = mk > 0
                    && client.isWindowFocused()
                    && InputUtil.isKeyPressed(client.getWindow().getHandle(), mk);
            boolean event = menuKeyEvent;
            menuKeyEvent = false;   // always consumed: a press must never linger into a later tick
            if (!down) menuArmed = true;   // released -> real presses from now on are intentional
            if ((event || (menuArmed && down && !menuWasDown)) && client.currentScreen == null) {
                client.setScreen(new S1mp1eConfigScreen());
            }
            menuWasDown = down;
        });
    }
}
