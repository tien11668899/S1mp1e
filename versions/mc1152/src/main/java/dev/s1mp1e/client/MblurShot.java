package dev.s1mp1e.client;

import dev.s1mp1e.glass.render.MotionBlur;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.server.MinecraftServer;

import java.util.Locale;

/**
 * DevShot mode "mblur" (S1MP1E_SHOT_MODE=mblur), the port of 26.3's {@code DevShot.stepMblur}: MotionBlur off / on
 * while the camera turns, settle, teleport, cost. Shots: still / turning with the blur off, turning at strength 0.5
 * and 0.9 (the HUD must stay sharp), still again at 0.9 (must match the still-off shot: no trail left behind), and two
 * frames after a 40-block teleport (no smear). Then the cost: mean frame time while turning, blur off vs on, with the
 * frame cap lifted (put back after; vsync is already off in the harness). Self-contained like {@link CombatShot}; only
 * {@link DevShot#capture} is borrowed.
 */
final class MblurShot {
    private MblurShot() {}

    private static int frames, stage, count;
    private static long t0, lastNs, sumNs;
    private static float yaw;
    private static double offMs;
    private static int oldFps = -1;

    /** One frame; true once the run is over. */
    static boolean step(MinecraftClient c) {
        ClientPlayerEntity player = c.player;
        Module m = ModuleManager.byName("MotionBlur");
        Setting strength = m == null ? null : m.setting("Blur strength");
        if (player == null || m == null || strength == null) { say("no player or no MotionBlur module"); return true; }
        try { c.getToastManager().clear(); } catch (Throwable ignored) {}
        long now = System.nanoTime();
        if (frames++ == 0) {
            stage = 0;
            t0 = now;
            yaw = 0.0F;
            m.setEnabled(false);
            strength.doubleValue = 0.5D;
            cmd(c, "gamemode creative @p");
            cmd(c, "time set noon");
            cmd(c, "execute as @p at @s run tp @s ~ ~ ~ 0 10");
            return false;
        }
        boolean turning = stage == 1 || stage == 2 || stage == 3 || stage == 6 || stage == 7;
        if (turning) {
            yaw += 4.0F;   // per frame: a fast flick at any frame rate
            player.yaw = yaw;
            player.prevYaw = yaw;
        }
        if (stage == 6 || stage == 7) {   // cost: frame time after a 0.5 s warm-up
            if (now - t0 > 500_000_000L && lastNs != 0L) { sumNs += now - lastNs; count++; }
            lastNs = now;
        }
        double secs = (now - t0) / 1e9;
        switch (stage) {
            case 0: if (secs > 3.0) { DevShot.capture(c, "mb-01-still-off.png"); next(now, 1); } break;
            case 1: if (secs > 0.5) { DevShot.capture(c, "mb-02-turn-off.png"); next(now, 2); m.setEnabled(true); } break;
            case 2: if (secs > 0.5) { DevShot.capture(c, "mb-03-turn-on-50.png"); next(now, 3); strength.doubleValue = 0.9D; } break;
            case 3: if (secs > 0.5) { DevShot.capture(c, "mb-04-turn-on-90.png"); next(now, 4); } break;
            case 4: if (secs > 1.5) {
                        DevShot.capture(c, "mb-05-still-on-90.png");
                        next(now, 5);
                        cmd(c, "execute as @p at @s run tp @s ~40 ~ ~");
                    } break;
            case 5: if (secs > 0.12) {
                        DevShot.capture(c, "mb-06-after-teleport.png");
                        say("history " + (MotionBlur.halfFloat() ? "RGBA16F" : "RGBA8"));
                        next(now, 6);
                        strength.doubleValue = 0.5D;
                        m.setEnabled(false);
                        try {
                            oldFps = c.options.maxFps;
                            c.options.maxFps = 260;   // 260 = unlimited
                            c.getWindow().setFramerateLimit(260);
                        } catch (Throwable t) { say("frame cap: " + t); }
                    } break;
            case 6: if (secs > 3.5) { offMs = count == 0 ? 0.0D : sumNs / 1e6 / count; next(now, 7); m.setEnabled(true); } break;
            case 7: if (secs > 3.5) {
                        double onMs = count == 0 ? 0.0D : sumNs / 1e6 / count;
                        say(String.format(Locale.ROOT, "frame ms off=%.3f on=%.3f (fps %.0f -> %.0f, cost %.3f ms)",
                                offMs, onMs, offMs > 0 ? 1000.0 / offMs : 0.0, onMs > 0 ? 1000.0 / onMs : 0.0, onMs - offMs));
                        m.setEnabled(false);
                        try {
                            if (oldFps > 0) {
                                c.options.maxFps = oldFps;
                                c.getWindow().setFramerateLimit(oldFps);
                            }
                        } catch (Throwable t) { say("frame cap restore: " + t); }
                        next(now, 8);
                    } break;
            default: if (secs > 0.5) return true; break;
        }
        return false;
    }

    private static void next(long now, int s) { stage = s; t0 = now; lastNs = 0L; sumNs = 0L; count = 0; }

    private static void say(String s) { System.out.println("[S1mp1e][DevShot] mblur " + s); }

    private static void cmd(MinecraftClient c, final String command) {
        final MinecraftServer server = c.getServer();
        if (server == null) return;
        server.execute(() -> {
            try { server.getCommandManager().execute(server.getCommandSource().withSilent(), command); } catch (Throwable t) { say("command " + command + ": " + t); }
        });
    }
}
