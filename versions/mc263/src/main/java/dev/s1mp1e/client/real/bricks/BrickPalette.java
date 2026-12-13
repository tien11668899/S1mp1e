package dev.s1mp1e.client.real.bricks;

import dev.s1mp1e.client.real.RealBlockClass;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.PathBlock;
import net.minecraft.world.level.block.FarmlandBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * S1mp1e Real 體素磚（{@link Bricks}）：每種方塊狀態在磚裡算不算實心、三種面（頂、側、底）各用貼圖集上的哪一格貼圖。
 * 實心 = 整格不透明的方塊、樹葉（遠景本來就畫成實心樹葉）、台階、半磚、草徑、耕地、4 層以上的雪——遠處一格只有兩三個像素，
 * 半格高的差別看不出來，算成空的反而屋頂、階梯會破洞。其他（水、岩漿、花草、玻璃、柵欄、火把…）在磚裡是空的：水和岩漿照舊由
 * Sodium 的半透明那一層畫，細小的東西在這個距離不到一個像素。
 * <p>
 * 一筆 4 個 int：[0] 頂面、[1] 側面、[2] 底面 = 貼圖格（貼圖集像素座標 / 16：x 12 位 | y 12 位 &lt;&lt; 12）| 吃生態域顏色 &lt;&lt; 24；
 * [3] = 方塊類別（RealBlockClass，5 位）| 自發光 &lt;&lt; 8 | 樹葉 &lt;&lt; 12。地形著色器（terrain.fsh 的 REAL_BRICK）照貼圖格
 * 用世界座標鋪貼圖（和合併過的面同一套），所以只認 16 x 16、對齊 16 的貼圖（原版都是）。
 */
public final class BrickPalette {
    private BrickPalette() {
    }

    /** 不是實心（磚裡是空的）。 */
    static final int[] NONE = new int[0];
    private static volatile boolean loggedGrass;
    private static final ConcurrentHashMap<BlockState, int[]> CACHE = new ConcurrentHashMap<>();

    /** 資源重新載入（貼圖集重排）時清掉。 */
    public static void clear() {
        CACHE.clear();
        AVG.clear();
    }

    // ------------------------------------------------------------------------------------------------ 遠處的平均色（體素遠景）

    private static final ConcurrentHashMap<BlockState, int[]> AVG = new ConcurrentHashMap<>();

    /**
     * 體素遠景（real.vox）：三種面（頂、側、底）的貼圖在遠處的顏色（sRGB 0xRRGGBB，還沒乘生態域的色調）——取原版上傳到貼圖集的
     * mip 4（16 x 16 的貼圖剩 1 x 1：GPU 在遠處取樣到的就是它），沒有那麼多層就自己平均（線性空間）。不是實心 = 空陣列。
     * 遠處一格體素是好幾個方塊：降級時照這個顏色平均（{@code VoxMip}），而不是挑一種方塊代表整格（以前森林在遠處變成一格葉子、
     * 一格草的棋盤格）。
     */
    public static int[] publicAvg(BlockState st) {
        if (st == null) return NONE;
        int[] e = AVG.get(st);
        if (e == null) {
            e = computeAvg(st);
            AVG.put(st, e);
        }
        return e;
    }

    private static int[] computeAvg(BlockState st) {
        try {
            if (of(st).length == 0) return NONE;
            BlockStateModel model = Minecraft.getInstance().getModelManager().getBlockStateModelSet().get(st);
            if (model == null) return NONE;
            List<BlockStateModelPart> parts = new ArrayList<>();
            model.collectParts(RandomSource.create(42L), parts);
            TextureAtlasSprite top = sprite(parts, Direction.UP), side = sprite(parts, Direction.NORTH), bot = sprite(parts, Direction.DOWN);
            if (side == null) side = sprite(parts, Direction.EAST);
            if (top == null) top = side != null ? side : bot;
            if (side == null) side = top;
            if (bot == null) bot = side;
            if (top == null) return NONE;
            return new int[] {average(top), average(side), average(bot)};
        } catch (Throwable t) {
            return NONE;
        }
    }

    /** 和 {@link #face} 同一個挑法：先找貼著那一面的、不染色的底圖優先。 */
    private static TextureAtlasSprite sprite(List<BlockStateModelPart> parts, Direction dir) {
        TextureAtlasSprite tinted = null;
        for (int pass = 0; pass < 2; pass++) {
            for (BlockStateModelPart p : parts) {
                List<BakedQuad> quads = p.getQuads(pass == 0 ? dir : null);
                if (quads == null) continue;
                for (BakedQuad q : quads) {
                    if (q.direction() != dir) continue;
                    TextureAtlasSprite s = q.materialInfo().sprite();
                    if (s == null) continue;
                    if (!q.materialInfo().isTinted()) return s;
                    if (tinted == null) tinted = s;
                }
            }
            if (tinted != null) return tinted;
        }
        return null;
    }

    private static final float[] TO_LIN = new float[256];

    static {
        for (int i = 0; i < 256; i++) {
            double c = i / 255.0;
            TO_LIN[i] = (float) (c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4));
        }
    }

    private static int toSrgb8(double lin) {
        lin = Math.max(0.0, Math.min(1.0, lin));
        double c = lin <= 0.0031308 ? lin * 12.92 : 1.055 * Math.pow(lin, 1.0 / 2.4) - 0.055;
        return (int) Math.round(c * 255.0);
    }

    /** 一張貼圖（第一格動畫）在 mip 4 的平均色（sRGB 0xRRGGBB）。 */
    private static int average(TextureAtlasSprite s) {
        net.minecraft.client.renderer.texture.SpriteContents c = s.contents();
        com.mojang.blaze3d.platform.NativeImage[] mips = null;
        try {
            mips = ((dev.s1mp1e.client.mixin.SpriteContentsAccessor) (Object) c).s1mp1e$byMipLevel();
        } catch (Throwable ignored) {
        }
        com.mojang.blaze3d.platform.NativeImage img;
        int lvl;
        if (mips != null && mips.length > 0 && mips[mips.length - 1] != null) {
            lvl = Math.min(4, mips.length - 1);
            img = mips[lvl];
        } else {
            lvl = 0;
            img = ((dev.s1mp1e.client.mixin.SpriteContentsAccessor) (Object) c).s1mp1e$originalImage();
        }
        int w = Math.max(1, c.width() >> lvl), h = Math.max(1, c.height() >> lvl);
        w = Math.min(w, img.getWidth());
        h = Math.min(h, img.getHeight());
        double r = 0, g = 0, b = 0;
        int n = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int p = img.getPixel(x, y);
                r += TO_LIN[(p >> 16) & 0xFF];
                g += TO_LIN[(p >> 8) & 0xFF];
                b += TO_LIN[p & 0xFF];
                n++;
            }
        }
        if (n == 0) return 0x808080;
        return (toSrgb8(r / n) << 16) | (toSrgb8(g / n) << 8) | toSrgb8(b / n);
    }

    /** 除錯：快取裡草方塊的那一筆和現在重算的一不一樣（貼圖集重排過，快取就舊了）。 */
    public static String checkStale() {
        BlockState g = net.minecraft.world.level.block.Blocks.GRASS_BLOCK.defaultBlockState();
        int[] cached = CACHE.get(g), now = compute(g);
        if (cached == null) return "grass not cached";
        return java.util.Arrays.equals(cached, now) ? "grass palette current" : "grass palette STALE: cached " + java.util.Arrays.toString(cached) + " now " + java.util.Arrays.toString(now);
    }

    /** 體素遠景（real.vox）用：同一份快取。空陣列 = 不是實心。 */
    public static int[] publicOf(BlockState st) {
        return of(st);
    }

    static int[] of(BlockState st) {
        if (st == null) return NONE;
        int[] e = CACHE.get(st);
        if (e == null) {
            e = compute(st);
            CACHE.put(st, e);
        }
        return e;
    }

    private static int[] compute(BlockState st) {
        try {
            if (st.isAir()) return NONE;
            Block b = st.getBlock();
            boolean leaves = b instanceof LeavesBlock;
            boolean solid = st.isSolidRender() || leaves || b instanceof StairBlock || b instanceof SlabBlock
                    || b instanceof PathBlock || b instanceof FarmlandBlock
                    || (b instanceof SnowLayerBlock && st.getValue(SnowLayerBlock.LAYERS) >= 4);
            if (!solid) return NONE;
            BlockStateModel model = Minecraft.getInstance().getModelManager().getBlockStateModelSet().get(st);
            if (model == null) return NONE;
            List<BlockStateModelPart> parts = new ArrayList<>();
            model.collectParts(RandomSource.create(42L), parts);
            int top = face(parts, Direction.UP), side = face(parts, Direction.NORTH), bot = face(parts, Direction.DOWN);
            if (side < 0) side = face(parts, Direction.EAST);
            if (top < 0 && side < 0 && bot < 0) return NONE;
            if (top < 0) top = side >= 0 ? side : bot;
            if (side < 0) side = top;
            if (bot < 0) bot = side;
            if (st.getBlock() == net.minecraft.world.level.block.Blocks.GRASS_BLOCK && !loggedGrass) {
                loggedGrass = true;
                StringBuilder sb = new StringBuilder("[S1mp1e] Real: brick palette grass_block:");
                for (Direction dir : new Direction[] {Direction.UP, Direction.NORTH, Direction.DOWN}) {
                    for (int pass = 0; pass < 2; pass++) {
                        for (BlockStateModelPart p : parts) {
                            List<BakedQuad> qs = p.getQuads(pass == 0 ? dir : null);
                            if (qs == null) continue;
                            for (BakedQuad q : qs) {
                                if (q.direction() != dir) continue;
                                sb.append(' ').append(dir).append(pass == 0 ? "/c " : "/u ").append(q.materialInfo().sprite().contents().name())
                                        .append('[').append(q.materialInfo().sprite().atlasLocation()).append(']')
                                        .append(q.materialInfo().isTinted() ? "(t)" : "").append('@').append(q.materialInfo().sprite().getX()).append(',').append(q.materialInfo().sprite().getY())
                                        .append(" uv ").append(q.materialInfo().sprite().getU0()).append(',').append(q.materialInfo().sprite().getV0())
                                        .append("..").append(q.materialInfo().sprite().getU1()).append(',').append(q.materialInfo().sprite().getV1())
                                        .append(" quad uv0 ").append(Float.intBitsToFloat((int) q.packedUV0())).append(',').append(Float.intBitsToFloat((int) (q.packedUV0() >>> 32)))
                                        .append(" size ").append(q.materialInfo().sprite().contents().width()).append('x').append(q.materialInfo().sprite().contents().height());
                            }
                        }
                    }
                }
                sb.append(" -> top ").append(Integer.toHexString(top)).append(" side ").append(Integer.toHexString(side)).append(" bot ").append(Integer.toHexString(bot));
                System.out.println(sb);
            }
            int cls = RealBlockClass.classOf(st) & 31;
            int em = Math.min(15, st.getLightEmission());
            return new int[] {top, side, bot, cls | (em << 8) | (leaves ? 1 << 12 : 0)};
        } catch (Throwable t) {
            return NONE;
        }
    }

    /**
     * 貼圖格：貼圖內容的左上角（貼圖集像素 / 16）。26.3 的貼圖集每張貼圖外面有 16 像素的邊框（mip、各向異性用；getX/getY 是
     * 含邊框的位置），內容從 u0/v0 開始——以前用 getX/getY，取到邊框：草方塊側面的左上角邊框是複製出來的草邊，整面變綠
     */
    private static int cellOf(TextureAtlasSprite s) {
        float du = s.getU1() - s.getU0(), dv = s.getV1() - s.getV0();
        int w = s.contents().width(), h = s.contents().height();
        int x = du > 0.0F ? Math.round(s.getU0() * (w / du)) : s.getX(), y = dv > 0.0F ? Math.round(s.getV0() * (h / dv)) : s.getY();
        return ((x >> 4) & 0xFFF) | (((y >> 4) & 0xFFF) << 12);
    }

    /**
     * 朝 dir 的面（先找貼著那一面、會被剔除的，再找不剔除的）：貼圖格 | 吃生態域顏色 &lt;&lt; 24；沒有 = -1。同一面有好幾層時
     * 用不染色的底圖（草方塊的側面 = 泥土底圖 + 染綠的草邊覆蓋層：遠處看是泥土色，覆蓋層只有上緣一條）。
     */
    private static int face(List<BlockStateModelPart> parts, Direction dir) {
        int tinted = -1;
        for (int pass = 0; pass < 2; pass++) {
            for (BlockStateModelPart p : parts) {
                List<BakedQuad> quads = p.getQuads(pass == 0 ? dir : null);
                if (quads == null) continue;
                for (BakedQuad q : quads) {
                    if (q.direction() != dir) continue;
                    TextureAtlasSprite s = q.materialInfo().sprite();
                    if (s == null) continue;
                    int cell = cellOf(s);
                    if (!q.materialInfo().isTinted()) return cell;
                    if (tinted < 0) tinted = cell | (1 << 24);
                }
            }
            if (tinted >= 0) return tinted;
        }
        return -1;
    }
}
