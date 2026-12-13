package dev.s1mp1e.client.real.vox;

import dev.s1mp1e.client.real.RealBlockClass;
import dev.s1mp1e.client.real.sodium.GrassTint;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import org.jspecify.annotations.Nullable;

/**
 * S1mp1e 體素遠景：一根區塊柱（16 x 世界高 x 16）→ 第 0 級的區段（{@link VoxSection}）。
 * <p>
 * 用的是區塊的副本（{@link Copy}：方塊、生態域、光照各區段複製一份——在渲染執行緒上做，很快），之後在世界執行緒上慢慢算：
 * 方塊的種類、露出來的格子的光（露出那一面外面那格的光）、生態域的色調（草、樹葉、水；和近處的磚一樣烘進大片的深淺變化）。
 * 背景生成的區塊（{@link VoxGen}）沒有光照：天空光照柱子估（頭上沒東西 15、在樹冠下 12、在懸崖下 6、水下每格少 1）。
 */
final class VoxChunk {
    private VoxChunk() {
    }

    /** 一根區塊柱的副本（任何執行緒都能讀）。 */
    static final class Copy {
        final int cx, cz, minSy, count;
        final LevelChunkSection[] sections;   // null = 全空
        final DataLayer[] sky, block;          // null = 沒有光照資料（背景生成）或這一段沒有
        final boolean lit;
        final byte src;

        Copy(int cx, int cz, int minSy, LevelChunkSection[] sections, DataLayer[] sky, DataLayer[] block, boolean lit, byte src) {
            this.cx = cx;
            this.cz = cz;
            this.minSy = minSy;
            this.count = sections.length;
            this.sections = sections;
            this.sky = sky;
            this.block = block;
            this.lit = lit;
            this.src = src;
        }

        BlockState state(int x, int y, int z) {
            int si = (y >> 4) - minSy;
            if (si < 0 || si >= count || x < 0 || x > 15 || z < 0 || z > 15) return Blocks.AIR.defaultBlockState();
            LevelChunkSection s = sections[si];
            return s == null ? Blocks.AIR.defaultBlockState() : s.getBlockState(x, y & 15, z);
        }

        Holder<Biome> biome(int x, int y, int z) {
            int si = (y >> 4) - minSy;
            if (si < 0) si = 0;
            if (si >= count) si = count - 1;
            for (int d = 0; d < count; d++) {
                int i = si - d >= 0 ? si - d : si + d;
                if (i < 0 || i >= count) continue;
                LevelChunkSection s = sections[i];
                // 26.3：區段的生態域是 4x4x4 一格（quart 座標 0..3）
                if (s != null) return s.getNoiseBiome((x & 15) >> 2, (i == si ? y & 15 : (i < si ? 15 : 0)) >> 2, (z & 15) >> 2);
            }
            return null;
        }
    }

    /** 渲染執行緒：一根已經載入的區塊柱的副本；沒有東西 = null。 */
    static Copy copyLoaded(ChunkAccess chunk, LevelLightEngine light, byte src) {
        LevelChunkSection[] secs = chunk.getSections();
        int minSy = chunk.getMinSectionY();
        LevelChunkSection[] out = new LevelChunkSection[secs.length];
        DataLayer[] sky = new DataLayer[secs.length], blk = new DataLayer[secs.length];
        boolean any = false;
        LayerLightEventListener skyL = light == null ? null : light.getLayerListener(LightLayer.SKY);
        LayerLightEventListener blkL = light == null ? null : light.getLayerListener(LightLayer.BLOCK);
        int cx = chunk.getPos().x(), cz = chunk.getPos().z();
        for (int i = 0; i < secs.length; i++) {
            LevelChunkSection s = secs[i];
            if (s == null || s.hasOnlyAir()) continue;
            out[i] = s.copy();
            any = true;
        }
        if (!any) return null;
        if (skyL != null) {
            // 光照：每一段（含上下各一段，露出來的面外面那格可能在隔壁段）
            for (int i = 0; i < secs.length; i++) {
                SectionPos sp = SectionPos.of(cx, minSy + i, cz);
                DataLayer a = skyL.getDataLayerData(sp), b = blkL.getDataLayerData(sp);
                if (a != null) sky[i] = a.copy();
                if (b != null) blk[i] = b.copy();
            }
        }
        return new Copy(cx, cz, minSy, out, sky, blk, skyL != null, src);
    }

    /** 背景生成的區塊（ProtoChunk，生成的執行緒上）：沒有光照。 */
    static Copy ofGenerated(ChunkAccess chunk) {
        LevelChunkSection[] secs = chunk.getSections();
        LevelChunkSection[] out = new LevelChunkSection[secs.length];
        boolean any = false;
        for (int i = 0; i < secs.length; i++) {
            LevelChunkSection s = secs[i];
            if (s == null || s.hasOnlyAir()) continue;
            out[i] = s;
            any = true;
        }
        if (!any) return null;
        return new Copy(chunk.getPos().x(), chunk.getPos().z(), chunk.getMinSectionY(), out, null, null, false, VoxSection.SRC_GEN);
    }

    // ------------------------------------------------------------------------------------------------ 算

    private static final int[] DX = {0, 0, -1, 1, 0, 0}, DY = {1, -1, 0, 0, 0, 0}, DZ = {0, 0, 0, 0, -1, 1};

    private static final class Scratch {
        final byte[] kind;
        final int[] id;
        final int[] top = new int[256];        // 每欄最高的「擋天空」方塊（實心、水、樹葉）的 y；沒有 = MIN
        final int[] solidTop = new int[256];   // 每欄最高的實心（不含樹葉、水）
        final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        final TintGetter tint = new TintGetter();

        Scratch(int height) {
            kind = new byte[height * 256];
            id = new int[height * 256];
        }
    }

    private static final ThreadLocal<Scratch> SCRATCH = new ThreadLocal<>();

    /**
     * 第 0 級的區段（索引 = 區段 y − minSy；全是空氣 = null）。在世界執行緒或生成的執行緒上。
     */
    static VoxSection[] build(Copy c, VoxPalette pal) {
        int height = c.count * 16;
        Scratch s = SCRATCH.get();
        if (s == null || s.kind.length != height * 256) {
            s = new Scratch(height);
            SCRATCH.set(s);
        }
        byte[] kind = s.kind;
        int[] id = s.id;
        java.util.Arrays.fill(kind, (byte) 0);
        java.util.Arrays.fill(id, 0);
        java.util.Arrays.fill(s.top, Integer.MIN_VALUE);
        java.util.Arrays.fill(s.solidTop, Integer.MIN_VALUE);
        int minY = c.minSy << 4;
        // 1) 方塊 → 編號、種類（整根柱子）。相鄰的方塊大多一樣（石頭）：記住上一個，不必每格查一次表
        BlockState lastSt = null;
        int lastId = 0;
        byte lastKind = VoxPalette.AIR;
        boolean lastLeaves = false;
        for (int si = 0; si < c.count; si++) {
            LevelChunkSection sec = c.sections[si];
            if (sec == null) continue;
            for (int ly = 0; ly < 16; ly++) {
                int y = (si << 4) + ly;
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        BlockState st = sec.getBlockState(x, ly, z);
                        if (st.isAir()) continue;
                        if (st != lastSt) {
                            lastSt = st;
                            lastId = pal.id(st);
                            lastKind = pal.kind(lastId);
                            lastLeaves = lastKind == VoxPalette.SOLID && (pal.entry(lastId)[3] & (1 << 12)) != 0;
                        }
                        int i = lastId;
                        byte k = lastKind;
                        if (k == VoxPalette.AIR) continue;
                        int idx = (y << 8) | (z << 4) | x;
                        kind[idx] = k;
                        id[idx] = i;
                        int col = (z << 4) | x;
                        s.top[col] = Math.max(s.top[col], y);
                        if (k == VoxPalette.SOLID && !lastLeaves) s.solidTop[col] = Math.max(s.solidTop[col], y);
                    }
                }
            }
        }
        // 2) 每一段：露出來的格子算光、色調
        VoxSection[] out = new VoxSection[c.count];
        VoxSection.Dense d = new VoxSection.Dense();
        BlockColors colors = Minecraft.getInstance().getBlockColors();
        s.tint.copy = c;
        GrassTint.beginTask(c.cx, c.cz, true, false);
        try {
            for (int si = 0; si < c.count; si++) {
                if (c.sections[si] == null) continue;
                d.clear();
                d.src = c.src;
                boolean any = false;
                for (int v = 0; v < 4096; v++) {
                    int idx = (si << 12) | v;
                    byte k = kind[idx];
                    if (k == VoxPalette.AIR) continue;
                    any = true;
                    d.kind[v] = k;
                    d.id[v] = id[idx];
                }
                if (!any) continue;
                for (int v = 0; v < 4096; v++) {
                    byte k = d.kind[v];
                    if (k == VoxPalette.AIR) continue;
                    int x = v & 15, ly = v >>> 8, z = (v >>> 4) & 15, y = (si << 4) + ly;
                    // 和 VoxSection.fromDense 同一個規則：只有會被記下來的格子才要光與色調
                    boolean edge = x == 0 || x == 15 || ly == 0 || ly == 15 || z == 0 || z == 15;
                    int bestSky = -1, bestBlk = 0;
                    for (int f = 0; f < 6; f++) {
                        int nx = x + DX[f], ny = y + DY[f], nz = z + DZ[f];
                        if (nx < 0 || nx > 15 || nz < 0 || nz > 15 || ny < 0 || ny >= height) continue;
                        byte nk = kind[(ny << 8) | (nz << 4) | nx];
                        boolean open = k == VoxPalette.SOLID ? nk != VoxPalette.SOLID : nk == VoxPalette.AIR;
                        if (!open) continue;
                        edge = true;
                        int sky = skyAt(c, s, nx, ny, nz, minY), blk = blockAt(c, nx, ny, nz);
                        if (sky > bestSky) bestSky = sky;
                        if (blk > bestBlk) bestBlk = blk;
                    }
                    if (!edge) continue;
                    if (bestSky < 0) bestSky = y + 1 < height ? skyAt(c, s, x, y + 1, z, minY) : 15;
                    d.light[v] = (byte) ((bestSky << 4) | bestBlk);
                    d.tint[v] = tintOf(pal, d.id[v], k, c, s, colors, x, y + minY, z);
                    d.look[v] = k == VoxPalette.SOLID ? aoLook(kind, height, x, y, z) : bedLook(kind, id, height, x, y, z, pal);
                }
                out[si] = VoxSection.fromDense(d, pal);
            }
        } finally {
            GrassTint.endTask();
            RealBlockClass.beginBlock(null);
            s.tint.copy = null;
        }
        return out;
    }

    /** 這格擋不擋原版平滑光照的角落陰影（實心、樹葉；區塊柱外面當成空的）。 */
    private static boolean occ(byte[] kind, int height, int x, int y, int z) {
        if (x < 0 || x > 15 || z < 0 || z > 15 || y < 0 || y >= height) return false;
        return kind[(y << 8) | (z << 4) | x] == VoxPalette.SOLID;
    }

    /** 原版平滑光照的一個角：兩邊、斜角各擋不擋（兩邊都擋時斜角也算擋）→ 亮度（1.0、0.8、0.6、0.4）。 */
    private static float corner(boolean s1, boolean s2, boolean c) {
        int n = (s1 ? 1 : 0) + (s2 ? 1 : 0) + (s1 && s2 || c ? 1 : 0);
        return 1.0F - 0.2F * n;
    }

    /**
     * 一個露出來的實心方塊的樣子（2026-12-13）：頂面、露出來的側面的角落陰影（原版平滑光照：一面四個角的平均，近處的地形也有這個——
     * 遠景沒有的話樹冠、牆腳、地形的稜線比近處亮、平），填滿 15。
     */
    private static int aoLook(byte[] kind, int height, int x, int y, int z) {
        float top = 1.0F;
        if (!occ(kind, height, x, y + 1, z)) {
            int yy = y + 1;
            boolean xm = occ(kind, height, x - 1, yy, z), xp = occ(kind, height, x + 1, yy, z), zm = occ(kind, height, x, yy, z - 1), zp = occ(kind, height, x, yy, z + 1);
            top = 0.25F * (corner(xm, zm, occ(kind, height, x - 1, yy, z - 1)) + corner(xp, zm, occ(kind, height, x + 1, yy, z - 1))
                    + corner(xm, zp, occ(kind, height, x - 1, yy, z + 1)) + corner(xp, zp, occ(kind, height, x + 1, yy, z + 1)));
        }
        float side = 0.0F;
        int ns = 0;
        for (int f = 0; f < 4; f++) {
            int dx = f == 0 ? -1 : f == 1 ? 1 : 0, dz = f == 2 ? -1 : f == 3 ? 1 : 0;
            int fx = x + dx, fz = z + dz;
            if (occ(kind, height, fx, y, fz)) continue;
            // 這一面前面那一層：面內的兩個軸是 y 和另一個水平軸
            int ax = dz != 0 ? 1 : 0, az = dx != 0 ? 1 : 0;
            boolean um = occ(kind, height, fx - ax, y, fz - az), up = occ(kind, height, fx + ax, y, fz + az);
            boolean vm = occ(kind, height, fx, y - 1, fz), vp = occ(kind, height, fx, y + 1, fz);
            side += 0.25F * (corner(um, vm, occ(kind, height, fx - ax, y - 1, fz - az)) + corner(up, vm, occ(kind, height, fx + ax, y - 1, fz + az))
                    + corner(um, vp, occ(kind, height, fx - ax, y + 1, fz - az)) + corner(up, vp, occ(kind, height, fx + ax, y + 1, fz + az)));
            ns++;
        }
        side = ns == 0 ? 1.0F : side / ns;
        return VoxSection.look(0, Math.round(top * 15.0F), Math.round(side * 15.0F), 15, 7, false);
    }

    /**
     * 水格子的樣子（2026-12-13）：往下找到的第一個實心方塊（海床）在遠處的頂面顏色（低 16 位，RGB565）+ LOOK_AVG 旗標（= 有海床顏色）。
     * 遠處的水照它畫水底（以前著色器沿著視線往下找，原生 4K 要 0.23 ms；以前更早是一律當沙）。32 格內沒有實心 = 只有預設。
     */
    private static int bedLook(byte[] kind, int[] id, int height, int x, int y, int z, VoxPalette pal) {
        for (int yy = y - 1; yy >= 0 && yy >= y - 32; yy--) {
            int idx = (yy << 8) | (z << 4) | x;
            byte k = kind[idx];
            if (k == VoxPalette.WATER) continue;
            if (k != VoxPalette.SOLID) break;
            short c = VoxCoarse.avg(pal, id[idx], 0, (short) 0);
            return VoxSection.LOOK_DEFAULT | (c & 0xFFFF) | VoxSection.LOOK_AVG;
        }
        return VoxSection.LOOK_DEFAULT;
    }

    /** 天空光（0..15）：有光照資料讀資料，沒有就照柱子估。y：柱子裡的高度（0 = 最底下那段的底）。 */
    private static int skyAt(Copy c, Scratch s, int x, int y, int z, int minY) {
        if (c.lit) {
            int si = y >> 4;
            DataLayer l = si >= 0 && si < c.count ? c.sky[si] : null;
            if (l != null) return l.get(x, y & 15, z);
            // 這一段沒有天空光資料：往上找第一段有的，讀它最底下那層；都沒有 = 開放的天空
            for (int up = si + 1; up < c.count; up++) {
                DataLayer u = c.sky[up];
                if (u != null) return u.get(x, 0, z);
            }
            return 15;
        }
        int col = (z << 4) | x;
        if (y > s.top[col]) return 15;
        if (y > s.solidTop[col]) {
            // 在樹冠或水面底下
            int w = 0;
            for (int yy = y + 1; yy <= s.top[col] && w < 16; yy++) if (s.kind[(yy << 8) | col] == VoxPalette.WATER) w++;
            return w > 0 ? Math.max(0, 15 - w) : 12;
        }
        return 6;
    }

    private static int blockAt(Copy c, int x, int y, int z) {
        if (!c.lit) return 0;
        int si = y >> 4;
        DataLayer l = si >= 0 && si < c.count ? c.block[si] : null;
        return l == null ? 0 : l.get(x, y & 15, z);
    }

    /** 生態域的色調（RGB565，0 = 沒有）：和原版一樣問方塊的染色來源，生態域的顏色從這根柱子的資料讀（不混隔壁）。 */
    private static short tintOf(VoxPalette pal, int id, byte kind, Copy c, Scratch s, BlockColors colors, int x, int y, int z) {
        int[] e = pal.entry(id);
        boolean tinted = kind == VoxPalette.WATER || ((e[0] | e[1] | e[2]) & (1 << 24)) != 0;
        if (!tinted) return 0;
        BlockState st = pal.state(id);
        int rgb;
        try {
            if (kind == VoxPalette.WATER) {
                Holder<Biome> b = c.biome(x, y, z);
                rgb = b == null ? 0x3F76E4 : b.value().getWaterColor();
            } else {
                BlockTintSource src = colors.getTintSource(st, 0);
                if (src == null) return 0;
                s.pos.set((c.cx << 4) + x, y, (c.cz << 4) + z);
                rgb = src.colorInWorld(st, s.tint, s.pos);
            }
        } catch (Throwable t) {
            return 0;
        }
        int abgr = 0xFF000000 | ((rgb & 0xFF) << 16) | (rgb & 0xFF00) | ((rgb >> 16) & 0xFF);
        if (kind != VoxPalette.WATER) {
            RealBlockClass.beginBlock(st);
            abgr = GrassTint.apply(abgr, x + 0.5F, z + 0.5F);
        }
        int r = abgr & 0xFF, g = (abgr >> 8) & 0xFF, b = (abgr >> 16) & 0xFF;
        int t = ((r >> 3) << 11) | ((g >> 2) << 5) | (b >> 3);
        return (short) (t == 0 ? 1 : t);
    }

    /** 給原版染色來源問生態域顏色用的最小世界：只認這根柱子的生態域（不混隔壁），方塊照副本。 */
    private static final class TintGetter implements BlockAndTintGetter {
        Copy copy;

        @Override
        public CardinalLighting cardinalLighting() {
            return CardinalLighting.DEFAULT;
        }

        @Override
        public LevelLightEngine getLightEngine() {
            return LevelLightEngine.EMPTY;
        }

        @Override
        public int getBlockTint(BlockPos pos, ColorResolver color) {
            Copy c = copy;
            Holder<Biome> b = c == null ? null : c.biome(pos.getX() & 15, pos.getY(), pos.getZ() & 15);
            if (b == null) return 0x7FB238;
            return color.getColor(b.value(), pos.getX(), pos.getZ());
        }

        @Override
        public @Nullable BlockEntity getBlockEntity(BlockPos pos) {
            return null;
        }

        @Override
        public BlockState getBlockState(BlockPos pos) {
            Copy c = copy;
            if (c == null || (pos.getX() >> 4) != c.cx || (pos.getZ() >> 4) != c.cz) return Blocks.AIR.defaultBlockState();
            return c.state(pos.getX() & 15, pos.getY(), pos.getZ() & 15);
        }

        @Override
        public FluidState getFluidState(BlockPos pos) {
            return getBlockState(pos).getFluidState();
        }

        @Override
        public int getHeight() {
            Copy c = copy;
            return c == null ? 384 : c.count * 16;
        }

        @Override
        public int getMinY() {
            Copy c = copy;
            return c == null ? -64 : c.minSy << 4;
        }
    }
}
