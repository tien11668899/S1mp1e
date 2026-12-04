package dev.s1mp1e.client.waypoint;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.level.storage.LevelResource;

/**
 * 路徑點的存放（Xaero 小地圖最常用的那一塊，照它的行為自己做）：每個單人世界／每台伺服器一個 JSON 檔
 * （{@code <遊戲資料夾>/s1mp1e/waypoints/<世界>.json}），裡面不分維度一起存，用的時候照現在的維度挑。
 *
 * <ul>
 *   <li>家：每個維度一個（設新的家，舊的家變回一般路徑點）。</li>
 *   <li>死亡點：死掉的那一刻記下位置；之前的死亡點改名「舊的死亡地點」，最多留 {@link #OLD_DEATHS} 個。</li>
 *   <li>臨時點：走到 4 格內就自動刪掉。</li>
 * </ul>
 * 只在渲染執行緒用（遊戲刻、HUD、畫面）。存檔是小檔案，改了就立刻寫（先寫暫存檔再換名，不會寫壞）。
 */
public final class Waypoints {
    private Waypoints() {}

    private static final int OLD_DEATHS = 3;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private static String key;          // 目前載入的世界
    private static Path file;
    private static final List<Waypoint> ALL = new ArrayList<Waypoint>();
    private static final List<Waypoint> HERE = new ArrayList<Waypoint>();   // 這個維度的（每刻更新）
    private static String hereDim = "";
    private static boolean wasDead;
    private static int nextColour;
    /** 每次改動 +1（畫面拿來判斷要不要重建）。 */
    public static int version;

    // ------------------------------------------------------------------------------------------------ 世界

    /** 這個世界的名字：單人 = 存檔資料夾，多人 = 伺服器位址。沒有世界時 null。 */
    static String worldKey(Minecraft mc) {
        try {
            if (mc.hasSingleplayerServer() && mc.getSingleplayerServer() != null) {
                Path root = mc.getSingleplayerServer().getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
                Path name = root.getFileName();
                return "sp_" + (name != null ? name.toString() : mc.getSingleplayerServer().getWorldData().getLevelName());
            }
            ServerData sd = mc.getCurrentServer();
            if (sd != null && sd.ip != null) return "mp_" + sd.ip;
        } catch (Throwable ignored) {}
        return mc.level != null ? "unknown" : null;
    }

    /** 這個世界的名字（地圖存檔也照它分資料夾）。 */
    public static String worldKeyOf(Minecraft mc) { return worldKey(mc); }

    public static String dimOf(Minecraft mc) {
        return mc.level == null ? "" : mc.level.dimension().identifier().toString();
    }

    /** 每個遊戲刻：換了世界就載入那個世界的路徑點；死亡點、臨時點、這個維度的清單。 */
    public static void tick(Minecraft mc) {
        String k = mc.level == null ? null : worldKey(mc);
        if (k == null) {
            if (key != null) { key = null; file = null; ALL.clear(); HERE.clear(); version++; }
            wasDead = false;
            return;
        }
        if (!k.equals(key)) load(mc, k);
        LocalPlayer p = mc.player;
        String dim = dimOf(mc);
        if (p != null) {
            boolean dead = p.isDeadOrDying();
            if (dead && !wasDead) onDeath(p, dim);
            wasDead = dead;
            // 臨時點：離開過 8 格以上、再走回 4 格內才刪（標在腳邊的不會一放下就消失）
            boolean removed = false;
            for (int i = ALL.size() - 1; i >= 0; i--) {
                Waypoint w = ALL.get(i);
                if (w.kind != Waypoint.Kind.TEMP || !dim.equals(w.dim)) continue;
                double hx = Math.abs(w.x + 0.5 - p.getX()), hz = Math.abs(w.z + 0.5 - p.getZ());
                if (Math.max(hx, hz) > 8.0) w.armed = true;
                else if (w.armed && hx < 4.0 && hz < 4.0 && Math.abs(w.y - p.getY()) < 8.0) { ALL.remove(i); removed = true; }
            }
            if (removed) changed();
        }
        if (!dim.equals(hereDim)) { hereDim = dim; refreshHere(); }
    }

    private static void load(Minecraft mc, String k) {
        key = k;
        ALL.clear();
        String safe = k.replaceAll("[^\\p{L}\\p{N}._-]", "_");
        file = mc.gameDirectory.toPath().resolve("s1mp1e").resolve("waypoints").resolve(safe + ".json");
        if (Files.isRegularFile(file)) {
            try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                List<Waypoint> list = GSON.fromJson(r, new TypeToken<List<Waypoint>>() {}.getType());
                if (list != null) for (Waypoint w : list) if (w != null && w.dim != null && w.kind != null) ALL.add(w);
            } catch (Throwable t) {
                System.out.println("[S1mp1e] waypoints: could not read " + file.getFileName() + ": " + t);
            }
        }
        nextColour = ALL.size();
        hereDim = "";
        refreshHere();
    }

    private static void save() {
        if (file == null) return;
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                GSON.toJson(ALL, w);
            }
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException e) {
            System.out.println("[S1mp1e] waypoints: could not save: " + e);
        }
    }

    private static void refreshHere() {
        HERE.clear();
        for (Waypoint w : ALL) if (w.dim.equals(hereDim)) HERE.add(w);
    }

    /** 改了一個路徑點（名稱、座標、顏色、顯示…）之後呼叫：存檔、更新清單。 */
    public static void changed() {
        refreshHere();
        version++;
        save();
    }

    // ------------------------------------------------------------------------------------------------ 讀

    /** 這個維度的路徑點（不要改這個清單；改路徑點本身後呼叫 {@link #changed}）。 */
    public static List<Waypoint> here() { return HERE; }

    /** 這個世界所有維度的路徑點。 */
    public static List<Waypoint> all() { return ALL; }

    public static boolean loaded() { return key != null; }

    /** 這個維度的家（沒有就 null）。 */
    public static Waypoint home() {
        for (Waypoint w : HERE) if (w.kind == Waypoint.Kind.HOME) return w;
        return null;
    }

    // ------------------------------------------------------------------------------------------------ 寫

    public static Waypoint add(String name, int x, int y, int z, Waypoint.Kind kind) {
        if (key == null) return null;
        int colour = kind == Waypoint.Kind.HOME ? Waypoint.HOME_COLOUR : kind == Waypoint.Kind.DEATH ? Waypoint.DEATH_COLOUR
                : kind == Waypoint.Kind.TEMP ? Waypoint.TEMP_COLOUR : nextNormalColour();
        if (kind == Waypoint.Kind.HOME) demoteHome();
        Waypoint w = new Waypoint(name, x, y, z, hereDim, colour, kind);
        ALL.add(w);
        changed();
        return w;
    }

    /** 一般路徑點輪流用的顏色：跳過家的綠色（死亡點的紅色不在色盤裡），一眼分得出來。 */
    private static int nextNormalColour() {
        for (int i = 0; i < Waypoint.COLOURS.length; i++) {
            int c = Waypoint.COLOURS[Math.floorMod(nextColour++, Waypoint.COLOURS.length)];
            if (c != Waypoint.HOME_COLOUR) return c;
        }
        return Waypoint.COLOURS[0];
    }

    /** 新的一般路徑點，在玩家腳下：「路徑點 3」這樣的名字。 */
    public static Waypoint addHere(Minecraft mc) {
        LocalPlayer p = mc.player;
        if (p == null) return null;
        int n = 1;
        for (Waypoint w : HERE) if (w.kind == Waypoint.Kind.NORMAL) n++;
        return add("路徑點 " + n, p.getBlockX(), p.getBlockY(), p.getBlockZ(), Waypoint.Kind.NORMAL);
    }

    /** 這一點設為這個維度的家（原本的家變回一般路徑點）。 */
    public static Waypoint setHome(int x, int y, int z) {
        Waypoint old = home();
        if (old != null) { old.x = x; old.y = y; old.z = z; changed(); return old; }
        return add("家", x, y, z, Waypoint.Kind.HOME);
    }

    /** 把一個現有的路徑點設成家。 */
    public static void makeHome(Waypoint w) {
        if (w.kind == Waypoint.Kind.HOME) return;
        demoteHome();
        w.kind = Waypoint.Kind.HOME;
        w.colour = Waypoint.HOME_COLOUR;
        changed();
    }

    private static void demoteHome() {
        for (Waypoint w : ALL) {
            if (w.kind == Waypoint.Kind.HOME && w.dim.equals(hereDim)) {
                w.kind = Waypoint.Kind.NORMAL;
                if ("家".equals(w.name)) w.name = "舊的家";
                w.colour = Waypoint.COLOURS[0];
            }
        }
    }

    public static void remove(Waypoint w) {
        if (ALL.remove(w)) changed();
    }

    /** 快速臨時點：準星指著的方塊上方（看不到方塊就在腳下），走到就消失。只留一個。 */
    public static Waypoint addTemp(Minecraft mc) {
        LocalPlayer p = mc.player;
        if (p == null || key == null) return null;
        int x = p.getBlockX(), y = p.getBlockY(), z = p.getBlockZ();
        try {
            net.minecraft.world.phys.HitResult hit = p.pick(256.0, 1.0F, false);
            if (hit instanceof net.minecraft.world.phys.BlockHitResult bh && hit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK) {
                x = bh.getBlockPos().getX();
                y = bh.getBlockPos().getY() + 1;
                z = bh.getBlockPos().getZ();
            }
        } catch (Throwable ignored) {}
        ALL.removeIf(w -> w.kind == Waypoint.Kind.TEMP && w.dim.equals(hereDim));
        return add("臨時點", x, y, z, Waypoint.Kind.TEMP);
    }

    /** 在指定位置放臨時點（全螢幕地圖的右鍵選單）；只留一個。 */
    public static Waypoint addTempAt(int x, int y, int z) {
        if (key == null) return null;
        ALL.removeIf(w -> w.kind == Waypoint.Kind.TEMP && w.dim.equals(hereDim));
        return add("臨時點", x, y, z, Waypoint.Kind.TEMP);
    }

    /** 死掉的那一刻：記下這裡；之前的死亡點改名，最多留幾個。 */
    private static void onDeath(LocalPlayer p, String dim) {
        if (key == null) return;
        List<Waypoint> deaths = new ArrayList<Waypoint>();
        for (Waypoint w : ALL) if (w.kind == Waypoint.Kind.DEATH) deaths.add(w);
        for (Waypoint w : deaths) if ("最近的死亡地點".equals(w.name)) w.name = "舊的死亡地點";
        deaths.sort((a, b) -> Long.compare(b.created, a.created));
        for (int i = OLD_DEATHS; i < deaths.size(); i++) ALL.remove(deaths.get(i));
        String keep = hereDim;
        hereDim = dim;
        add("最近的死亡地點", p.getBlockX(), p.getBlockY(), p.getBlockZ(), Waypoint.Kind.DEATH);
        hereDim = keep;
        refreshHere();
    }
}
