package dev.s1mp1e.client.real.bricks;

import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import net.caffeinemc.mods.sodium.client.util.iterator.ByteIterator;

/**
 * Sodium 組實心、鏤空兩層的繪製清單時：體素磚接手的區塊不吐出來，網格不畫。這個區域的接手遮罩（{@link Bricks#regionMask}，
 * 256 位元）在建構時拿一次，之後每個區塊一個位元測試。
 */
public final class BrickFilter implements ByteIterator {
    private final ByteIterator src;
    private final long[] mask;
    private int next = -1;

    private BrickFilter(ByteIterator src, long[] mask) {
        this.src = src;
        this.mask = mask;
    }

    /** 這個區域沒有磚接手時直接回傳原本的走訪器。 */
    public static ByteIterator wrap(ByteIterator src, RenderRegion region) {
        long[] m = Bricks.regionMask(region.getChunkX(), region.getChunkY(), region.getChunkZ(), region);
        return m == null ? src : new BrickFilter(src, m);
    }

    @Override
    public boolean hasNext() {
        while (next < 0 && src.hasNext()) {
            int i = src.nextByteAsInt();
            if ((mask[i >>> 6] & (1L << (i & 63))) == 0L) next = i;
        }
        return next >= 0;
    }

    @Override
    public int nextByteAsInt() {
        if (!hasNext()) throw new java.util.NoSuchElementException();
        int i = next;
        next = -1;
        return i;
    }
}
