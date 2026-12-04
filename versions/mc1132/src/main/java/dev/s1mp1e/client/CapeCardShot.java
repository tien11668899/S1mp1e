package dev.s1mp1e.client;

import com.mojang.authlib.GameProfile;
import dev.s1mp1e.client.cape.GlassCape;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.player.ClientPlayerEntity;
import net.minecraft.entity.player.OtherClientPlayerEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.entity.player.ServerPlayerEntity;
import net.minecraft.util.math.BlockPos;

/**
 * DevShot modes "cape", "card" and "capecard" (S1MP1E_SHOT_MODE), the port of 26.3's {@code DevShot.stepCape} /
 * {@code stepCard}. Self-contained like {@link MblurShot}; only {@link DevShot#capture} is borrowed.
 * <ul>
 *   <li>cape: GlassCape on, third person: idle from behind, walking, a 20-block fall, landed, the mouse turning,
 *       jumping, front, sneaking, module off, with a per-frame trace of the drawn chain (cape-trace.csv). A bright
 *       wall ahead gives the glass something to bend past the body.</li>
 *   <li>card: the crosshair on stone (empty hand, then a pickaxe), on half-grown wheat, on a cow, on another player
 *       (a client-only fake), who is then hurt; then on the sky (the card stays 3 s, then fades out).</li>
 *   <li>capecard: the cape run, then the card run 40 blocks away (one launch for both features).</li>
 * </ul>
 */
final class CapeCardShot {
    private CapeCardShot() {}

    private static boolean started;
    private static int frames, part, stage, burst;
    private static long t0, lastNanos, lastShot;
    private static PrintWriter trace;
    private static OtherClientPlayerEntity fake;
    private static boolean shot, shot2;
    private static BlockPos base;

    /** One frame; true once the run is over. */
    static boolean step(MinecraftClient c, String mode, File outDir) {
        ClientPlayerEntity player = c.player;
        if (player == null || c.inGameHud == null) { say("no player"); return true; }
        try { if (c.currentScreen instanceof net.minecraft.client.gui.screen.GameMenuScreen) c.setScreen(null); } catch (Throwable ignored) {}
        if (!started) {
            started = true;
            part = "card".equals(mode) ? 1 : 0;
            frames = 0;
        }
        frames++;   // 1 on each part's first frame
        if (part == 0) {
            if (cape(c, player, outDir)) {
                if (!"capecard".equals(mode)) return true;
                part = 1;
                frames = 0;   // the card's first frame is the next one
            }
            return false;
        }
        return card(c, player);
    }

    // ---- glass cape ----

    private static boolean cape(MinecraftClient c, ClientPlayerEntity player, File outDir) {
        Module cape = ModuleManager.byName("GlassCape");
        if (cape == null) { say("no GlassCape module"); return true; }
        long now = System.nanoTime();
        if (frames == 1) {
            stage = 0;
            t0 = now;
            Module wings = ModuleManager.byName("DragonWings");
            if (wings != null) wings.setEnabled(false);
            cape.setEnabled(true);
            pcmd(c, "gamemode creative");
            pcmd(c, "time set noon");
            pcmd(c, "weather clear");
            pcmd(c, "clear @s");   // the throwaway devshot world: nothing hiding the back
            // a normal (not flat) test world: clear the stage, the fall column included, and lay a floor
            pcmd(c, "fill ~-6 ~ ~-8 ~6 ~24 ~8 minecraft:air");
            pcmd(c, "fill ~-6 ~-1 ~-8 ~6 ~-1 ~8 minecraft:grass_block");
            pcmd(c, "tp @s ~ ~ ~ 0 12");
            // facing +Z after the tp: +X is to the left
            pcmd(c, "fill ~-4 ~ ~6 ~4 ~4 ~6 minecraft:white_concrete");
            pcmd(c, "fill ~-4 ~ ~6 ~-2 ~4 ~6 minecraft:light_blue_concrete");
            pcmd(c, "fill ~2 ~ ~6 ~4 ~4 ~6 minecraft:orange_concrete");
            pcmd(c, "fill ~-1 ~2 ~6 ~1 ~4 ~6 minecraft:magenta_concrete");
            c.options.perspective = 1;   // third person, behind
            openTrace(outDir);
            return false;
        }
        double secs = (now - t0) / 1e9;
        double fdt = lastNanos == 0L ? 0.0 : (now - lastNanos) / 1e9;
        lastNanos = now;
        switch (stage) {
            case 0: if (secs > 3.5) { DevShot.capture(c, "cape-01-back-idle.png"); next(now, 1);
                        pcmd(c, "tp @s ~ ~ ~-5"); }   // back up (re-hangs the cape): room to walk toward the wall
                    break;
            case 1: if (secs > 0.6) { next(now, 2); tag("walk"); DevShot.pressKey(c.options.forwardKey, true); } break;
            case 2: if (secs > 1.3) { DevShot.capture(c, "cape-02-walking.png"); next(now, 3); tag("stop");
                        DevShot.pressKey(c.options.forwardKey, false); }
                    break;
            case 3: if (secs > 0.8) { next(now, 4); tag("fall"); pcmd(c, "tp @s ~ ~20 ~"); } break;
            case 4: if (secs > 1.0 && burst == 0) { DevShot.capture(c, "cape-03-falling.png"); burst = 1; }
                    if (secs > 0.5 && player.onGround) { burst = 0; next(now, 5); tag("landed"); }
                    break;
            // after landing: three shots at least 40 ms apart by the frame clock
            case 5: if (secs > 1.5 && burst < 3 && now - lastShot > 40_000_000L) {
                        DevShot.capture(c, "cape-04-landed-" + burst + ".png"); burst++; lastShot = now; }
                    if (secs > 2.5) { burst = 0; next(now, 6); tag("turn"); }
                    break;
            case 6: { float d = (float) (180.0 * fdt);   // the mouse turning 180°/s (as changeLookDirection does it)
                      player.yaw += d;
                      player.prevYaw += d; }
                    if (secs > 1.0) { next(now, 7); tag("idle2"); }
                    break;
            case 7: if (secs > 1.0) { next(now, 8); tag("jump"); DevShot.pressKey(c.options.jumpKey, true); } break;
            case 8: if (secs > 1.5) { next(now, 9); tag("idle3"); DevShot.pressKey(c.options.jumpKey, false); } break;
            case 9: if (secs > 1.5) { DevShot.capture(c, "cape-05-rest.png"); next(now, 10); tag("front");
                        c.options.perspective = 2; }   // third person, in front
                    break;
            case 10: if (secs > 1.0) { DevShot.capture(c, "cape-06-front.png"); next(now, 11); tag("sneak");
                        c.options.perspective = 1;   // third person, behind
                        DevShot.pressKey(c.options.sneakKey, true); }
                    break;
            case 11: if (secs > 1.2) { DevShot.capture(c, "cape-07-sneak.png"); next(now, 12); tag("off");
                        DevShot.pressKey(c.options.sneakKey, false); cape.setEnabled(false); }
                    break;
            case 12: if (secs > 0.8) { DevShot.capture(c, "cape-08-module-off.png"); next(now, 13);
                        c.options.perspective = 0; closeTrace(); }
                    break;
            // capecard: the card scene 40 blocks away
            case 13: if (secs > 0.5) { pcmd(c, "tp @s ~40 ~ ~ 0 0"); next(now, 14); } break;
            default: if (secs > 0.6) return true; break;
        }
        return false;
    }

    private static void openTrace(File outDir) {
        try {
            trace = new PrintWriter(new BufferedWriter(new FileWriter(new File(outDir, "cape-trace.csv"))));
            GlassCape.traceTo(trace);
            tag("idle");
        } catch (Throwable t) {
            say("cape trace unavailable: " + t);
        }
    }

    private static void tag(String tag) { GlassCape.traceTag(tag); }

    private static void closeTrace() {
        GlassCape.traceTo(null);
        if (trace != null) trace.close();
        trace = null;
    }

    // ---- target card ----

    private static boolean card(MinecraftClient c, ClientPlayerEntity player) {
        Module card = ModuleManager.byName("TargetCard");
        if (card == null) { say("no TargetCard module"); return true; }
        long now = System.nanoTime();
        if (frames == 1) {
            stage = 0;
            t0 = now;
            card.setEnabled(true);
            pcmd(c, "gamemode creative");
            pcmd(c, "time set noon");
            pcmd(c, "weather clear");
            pcmd(c, "clear @s");
            // a normal (not flat) test world: clear the scene and lay a floor (the setblocks below come after)
            pcmd(c, "fill ~-5 ~ ~-2 ~6 ~6 ~8 minecraft:air");
            pcmd(c, "fill ~-5 ~-1 ~-2 ~6 ~-1 ~8 minecraft:grass_block");
            base = new BlockPos(player.x, player.y, player.z);
            int x = base.getX(), y = base.getY(), z = base.getZ();
            pcmd(c, String.format(Locale.ROOT, "setblock %d %d %d minecraft:stone", x, y, z + 2));
            pcmd(c, String.format(Locale.ROOT, "setblock %d %d %d minecraft:farmland", x + 3, y - 1, z + 2));
            pcmd(c, String.format(Locale.ROOT, "setblock %d %d %d minecraft:wheat[age=4]", x + 3, y, z + 2));
            // 1.13.2 clips the entity pick at the last air block the block ray crossed (the old ray tracer), so the cow
            // and the player stand closer than on the later lines (inside 3 blocks of the eye)
            pcmd(c, String.format(Locale.ROOT, "summon minecraft:cow %.1f %d %.1f {NoAI:1b,Rotation:[90f,0f]}", x - 1.5, y, z + 2.5));
            aim(c, x + 0.5, y + 0.5, z + 2.5);   // the stone
            return false;
        }
        double secs = (now - t0) / 1e9;
        int x = base.getX(), y = base.getY(), z = base.getZ();
        switch (stage) {
            case 0: if (secs > 3.0) { DevShot.capture(c, "card-01-stone-hand.png"); next(now, 1);
                        pcmd(c, "replaceitem entity @s weapon.mainhand minecraft:diamond_pickaxe"); }   // 1.13.2: no "item"
                    break;
            case 1: if (secs > 0.8) { DevShot.capture(c, "card-02-stone-pickaxe.png"); next(now, 2);
                        aim(c, x + 3.5, y + 0.25, z + 2.5); }   // the wheat
                    break;
            case 2: if (secs > 0.8) { DevShot.capture(c, "card-03-wheat.png"); next(now, 3);
                        aim(c, x - 1.5, y + 0.75, z + 2.5); }   // the cow
                    break;
            case 3: if (secs > 0.8) { DevShot.capture(c, "card-04-cow.png"); next(now, 4);
                        // another player (client-only, default skin), facing us, clear of the stone and the wheat
                        OtherClientPlayerEntity rp = fake(c, "S1mp1e_Test", 1.0, 2.6);
                        if (rp != null) { rp.yaw = 180F; rp.prevYaw = 180F; rp.setHeadYaw(180F); rp.bodyYaw = 180F; rp.prevBodyYaw = 180F; }
                        fake = rp;
                        aim(c, x + 1.5, y + 1.2, z + 3.1); }
                    break;
            // full health, then hurt to 13 (6.5 hearts): mid-glide and settled; then the crosshair leaves (the sky):
            // the card stays 3 s, then fades
            case 4: if (secs > 0.8) { DevShot.capture(c, "card-05-player.png"); next(now, 5); } break;
            // the hurt comes well after that shot: writing a PNG stalls the next frame ~50 ms, and a capture copies the
            // frame before it
            case 5: if (secs > 0.4) { if (fake != null) fake.setHealth(13F); next(now, 6); shot = false; shot2 = false; } break;
            case 6: if (!shot && secs > 0.04) { DevShot.capture(c, "card-06-hurt-40ms.png"); shot = true; }
                    if (!shot2 && secs > 0.12) { DevShot.capture(c, "card-07-hurt-120ms.png"); shot2 = true; }
                    if (secs > 0.7) { DevShot.capture(c, "card-08-hurt.png"); next(now, 7); shot = false;
                        pcmd(c, String.format(Locale.ROOT, "tp @s %.1f %d %.1f 0 -40", x + 0.5, y, z + 0.5)); }
                    break;
            case 7: if (!shot && secs > 1.5) { DevShot.capture(c, "card-09-left-1.5s.png"); shot = true; }
                    if (secs > 3.6) { DevShot.capture(c, "card-10-left-3.6s.png"); next(now, 8); }
                    break;
            default: if (secs > 0.3) return true; break;
        }
        return false;
    }

    /** Stand on the base block's centre and look at a point (yaw 0 = +Z, pitch down positive). */
    private static void aim(MinecraftClient c, double tx, double ty, double tz) {
        double ex = base.getX() + 0.5, ey = base.getY() + 1.62, ez = base.getZ() + 0.5;
        double dx = tx - ex, dy = ty - ey, dz = tz - ez;
        double yaw = Math.toDegrees(Math.atan2(-dx, dz));
        double pitch = Math.toDegrees(-Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        pcmd(c, String.format(Locale.ROOT, "tp @s %.3f %d %.3f %.2f %.2f", ex, base.getY(), ez, yaw, pitch));
    }

    /** A client-only player at (dx, dz) from the player, on the same height (the target card's player test). */
    private static OtherClientPlayerEntity fake(MinecraftClient c, String name, double dx, double dz) {
        try {
            OtherClientPlayerEntity rp = new OtherClientPlayerEntity(c.world,
                    new GameProfile(UUID.nameUUIDFromBytes(("mm-" + name).getBytes()), name));
            int id = -0x5EED0000 - Math.floorMod(name.hashCode(), 0xFFFF);   // client-only id, far from server ids
            rp.setEntityId(id);
            rp.refreshPositionAndAngles(c.player.x + dx, c.player.y, c.player.z + dz, 0f, 0f);   // (sets the previous and render positions too)
            c.world.addEntity(id, rp);
            return rp;
        } catch (Throwable t) { say("fake player " + name + ": " + t); return null; }
    }

    private static void next(long now, int s) { stage = s; t0 = now; }

    private static void say(String s) { System.out.println("[S1mp1e][DevShot] capecard " + s); }

    /** A command as the player (so @s and ~ mean the player), silent, on the integrated server thread. */
    private static void pcmd(MinecraftClient c, final String cmd) {
        try {
            final MinecraftServer server = c.getServer();
            if (server == null) return;
            server.submit(() -> {
                if (server.getPlayerManager().getPlayers().isEmpty()) return;
                ServerPlayerEntity sp = (ServerPlayerEntity) server.getPlayerManager().getPlayers().get(0);
                // getCommandManager().execute(sp.getCommandSource().withSilent(), cmd)
                try { server.method_2971().method_17519(sp.method_15582().method_17448(), cmd); }
                catch (Throwable t) { say("cmd '" + cmd + "' failed: " + t); }
            });
        } catch (Throwable t) { say("cmd '" + cmd + "' failed: " + t); }
    }
}
