package dev.s1mp1e.client.real.vox;

import dev.s1mp1e.client.real.RealBlockClass;
import dev.s1mp1e.client.real.bricks.BrickPalette;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;

/**
 * S1mp1e 體素遠景：一個世界（維度）裡用到的方塊狀態 ↔ 編號。編號只在這個世界裡有意義，跟著體素資料一起存（states.txt，
 * 一行一個狀態，第 n 行 = 編號 n），換了模組、版本，名字讀回來還是同一個方塊；讀不回來的變成空氣（位置保留，編號不會錯開）。
 * <p>
 * 每個編號有一個「種類」：{@link #AIR}（空氣、花草、火把…遠處看不到的細東西）、{@link #SOLID}（實心、樹葉、台階、岩漿…
 * 和近處的體素磚同一套規則：{@link BrickPalette}）、{@link #WATER}（水、水裡的海草海帶）。給 GPU 的那筆（{@link #entry}）
 * 和 BrickPalette 同一個版面，多了水、岩漿、「草方塊那種頂面染色、側面是泥土」的旗標。
 */
final class VoxPalette {
    static final byte AIR = 0, SOLID = 1, WATER = 2;
    /** entry[3] 的旗標：水、岩漿、頂面染色而側面是底圖（草方塊：粗的體素側面混一點頂面的顏色）。 */
    static final int F_WATER = 1 << 13, F_LAVA = 1 << 14, F_GRASSY = 1 << 15;

    private final Object lock = new Object();
    private volatile BlockState[] states = new BlockState[256];
    private volatile byte[] kinds = new byte[256];
    private volatile int[][] entries = new int[256][];
    private volatile int size = 1;
    private final ConcurrentHashMap<BlockState, Integer> ids = new ConcurrentHashMap<>();
    private final Path file;
    private int saved = 1;
    /** 備用的實心狀態（石頭）：粗的體素需要一個樣子、底下的格子又都沒記錄時用。 */
    final int stone;
    final int water;

    /** file = null：不存（測試）。 */
    VoxPalette(Path file) {
        this.file = file;
        states[0] = Blocks.AIR.defaultBlockState();
        kinds[0] = AIR;
        if (file != null) load(file);
        stone = id(Blocks.STONE.defaultBlockState());
        water = id(Blocks.WATER.defaultBlockState());
    }

    int size() {
        return size;
    }

    int id(BlockState s) {
        if (s == null || s.isAir()) return 0;
        Integer i = ids.get(s);
        if (i != null) return i;
        synchronized (lock) {
            i = ids.get(s);
            if (i != null) return i;
            int n = size;
            put(n, s);
            size = n + 1;
            return n;
        }
    }

    private void put(int n, BlockState s) {
        if (n >= states.length) {
            int cap = Math.max(n + 1, states.length * 2);
            states = java.util.Arrays.copyOf(states, cap);
            kinds = java.util.Arrays.copyOf(kinds, cap);
            entries = java.util.Arrays.copyOf(entries, cap);
        }
        states[n] = s;
        kinds[n] = kindOf(s);
        if (!s.isAir()) ids.putIfAbsent(s, n);
    }

    byte kind(int id) {
        byte[] k = kinds;
        return id > 0 && id < size && id < k.length ? k[id] : AIR;
    }

    BlockState state(int id) {
        BlockState[] s = states;
        return id > 0 && id < size && id < s.length && s[id] != null ? s[id] : Blocks.AIR.defaultBlockState();
    }

    /** 給 GPU 的那一筆（4 個 int，BrickPalette 的版面 + 旗標）。 */
    int[] entry(int id) {
        int[][] e = entries;
        if (id < e.length && e[id] != null) return e[id];
        int[] v = compute(state(id), kind(id));
        synchronized (lock) {
            int[][] cur = entries;
            if (id < cur.length) cur[id] = v;
        }
        return v;
    }

    private volatile int[][] avgs = new int[256][];
    private static final int[] AIR_AVG = {0x808080, 0x808080, 0x808080};
    private static final int[] WATER_AVG = {0x3F76E4, 0x3F76E4, 0x3F76E4};
    private static final int[] LAVA_AVG = {0xCF4F0F, 0xCF4F0F, 0xCF4F0F};

    /**
     * 三種面（頂、側、底）在遠處的顏色（sRGB 0xRRGGBB，還沒乘生態域的色調；BrickPalette.publicAvg：貼圖的 mip 4）。
     * 降級時照它平均（VoxMip）。
     */
    int[] avg(int id) {
        int[][] a = avgs;
        if (id < a.length && a[id] != null) return a[id];
        BlockState st = state(id);
        byte k = kind(id);
        int[] v;
        if (k == AIR) v = AIR_AVG;
        else if (k == WATER) v = WATER_AVG;
        else {
            v = BrickPalette.publicAvg(st);
            if (v.length == 0) {
                FluidState f = st.getFluidState();
                v = !f.isEmpty() && f.is(FluidTags.LAVA) ? LAVA_AVG : AIR_AVG;
            }
        }
        synchronized (lock) {
            int[][] cur = avgs;
            if (id >= cur.length) {
                cur = java.util.Arrays.copyOf(cur, Math.max(id + 1, cur.length * 2));
                avgs = cur;
            }
            cur[id] = v;
        }
        return v;
    }

    private static final int[] AIR_ENTRY = {0, 0, 0, 0};

    private static int[] compute(BlockState s, byte kind) {
        if (kind == AIR) return AIR_ENTRY;
        if (kind == WATER) return new int[] {0, 0, 0, RealBlockClass.WATER | F_WATER};
        int[] e = BrickPalette.publicOf(s);
        if (e.length == 0) {
            FluidState f = s.getFluidState();
            if (!f.isEmpty() && f.is(FluidTags.LAVA)) return new int[] {0, 0, 0, RealBlockClass.LAVA | (15 << 8) | F_LAVA};
            return new int[] {0, 0, 0, 0};
        }
        int[] v = e.clone();
        // 頂面吃生態域的顏色、側面不吃：草方塊、菌絲（遠處一格體素的側面是好幾格的坡，多半看到的是草）
        if ((v[0] & (1 << 24)) != 0 && (v[1] & (1 << 24)) == 0 && (v[3] & (1 << 12)) == 0) v[3] |= F_GRASSY;
        return v;
    }

    /** 方塊的種類：實心（和近處體素磚同一套）、水、岩漿（當實心畫）、其他 = 空氣。 */
    static byte kindOf(BlockState s) {
        if (s == null || s.isAir()) return AIR;
        try {
            if (BrickPalette.publicOf(s).length != 0) return SOLID;
            FluidState f = s.getFluidState();
            if (!f.isEmpty()) {
                if (f.is(FluidTags.WATER)) return WATER;
                if (f.is(FluidTags.LAVA)) return SOLID;
            }
        } catch (Throwable t) {
            return AIR;
        }
        return AIR;
    }

    // ------------------------------------------------------------------------------------------------ 存檔

    private void load(Path f) {
        if (!Files.isRegularFile(f)) return;
        List<String> lines = new ArrayList<>();
        try (BufferedReader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
            String l;
            while ((l = r.readLine()) != null) lines.add(l);
        } catch (Throwable t) {
            return;
        }
        synchronized (lock) {
            // 第 0 行是空氣；之後照順序（讀不回來的狀態佔住編號、當空氣）
            for (int i = 1; i < lines.size(); i++) put(i, parse(lines.get(i)));
            size = Math.max(1, lines.size());
            saved = size;
        }
    }

    /** 新加的編號寫進 states.txt（世界執行緒，偶爾）。 */
    void save() {
        if (file == null) return;
        List<String> add = new ArrayList<>();
        int upTo;
        synchronized (lock) {
            if (saved >= size) return;
            upTo = size;
            for (int i = saved; i < upTo; i++) add.add(serialize(states[i]));
        }
        try {
            boolean fresh = !Files.isRegularFile(file) || Files.size(file) == 0L;
            try (BufferedWriter w = Files.newBufferedWriter(file, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                if (fresh && saved == 1) {
                    w.write("minecraft:air");
                    w.newLine();
                }
                for (String s : add) {
                    w.write(s);
                    w.newLine();
                }
            }
            synchronized (lock) {
                saved = upTo;
            }
        } catch (Throwable ignored) {
        }
    }

    private static String serialize(BlockState s) {
        try {
            return s == null || s.isAir() ? "minecraft:air" : BlockStateParser.serialize(s);
        } catch (Throwable t) {
            return "minecraft:air";
        }
    }

    private static BlockState parse(String line) {
        try {
            return BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, line.trim(), false).blockState();
        } catch (Throwable t) {
            return Blocks.AIR.defaultBlockState();
        }
    }
}
