package dev.s1mp1e.client.real.vox;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * S1mp1e 體素遠景的存檔：每一級、每 32 x 32 個區段柱一個檔案（{@code L<級>/r.<rx>.<rz>.vox}），只往後面加紀錄
 * （{@code 魔數, 鍵, 長度, 壓縮的內容, CRC}）；同一個區段的新紀錄蓋過舊的（長度 0 = 刪掉）。打開時從頭讀一遍建索引，
 * 尾巴壞掉（當機寫一半）的地方截掉。死掉的位元組比活的多時整個重寫一次。
 * <p>
 * 只在世界執行緒（{@link VoxWorld}）上用，不加鎖。
 */
final class VoxDisk {
    static final int REGION = 32;
    private static final int MAGIC = 0x56585331;   // "VXS1"
    private final Path dir;
    private final Long2ObjectOpenHashMap<Region> open = new Long2ObjectOpenHashMap<>();
    private final Deflater deflater = new Deflater(4);
    private final Inflater inflater = new Inflater();
    private final CRC32 crc = new CRC32();
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream(16384);
    private byte[] packed = new byte[1 << 16];
    private byte[] unpacked = new byte[1 << 16];
    private boolean broken;

    VoxDisk(Path dir) {
        this.dir = dir;
    }

    private static final class Region {
        final Path file;
        FileChannel ch;
        final Long2LongOpenHashMap index = new Long2LongOpenHashMap();   // 鍵 → 位置 << 24 | 長度
        long live, dead, end;

        Region(Path file) {
            this.file = file;
            index.defaultReturnValue(-1L);
        }
    }

    static long key(int sx, int sy, int sz) {
        return ((long) sx & 0x3FFFFFL) | (((long) sz & 0x3FFFFFL) << 22) | (((long) sy & 0xFFFFFL) << 44);
    }

    static int keyX(long k) {
        return (int) (k << 42 >> 42);
    }

    static int keyZ(long k) {
        return (int) (k << 20 >> 42);
    }

    static int keyY(long k) {
        return (int) (k >> 44);
    }

    private static long regionKey(int level, int rx, int rz) {
        return ((long) level << 56) ^ (((long) rx & 0xFFFFFFFL) << 28) ^ ((long) rz & 0xFFFFFFFL);
    }

    private Region region(int level, int rx, int rz) {
        long rk = regionKey(level, rx, rz);
        Region r = open.get(rk);
        if (r != null) return r;
        r = new Region(dir.resolve("L" + level).resolve("r." + rx + "." + rz + ".vox"));
        open.put(rk, r);
        if (Files.isRegularFile(r.file)) scan(r);
        // 同時開著的檔案別太多（Windows 的檔案代碼）：關掉最早的那些
        if (open.size() > 96) closeSome(rk);
        return r;
    }

    private void closeSome(long keep) {
        int n = 0;
        List<Long> drop = new ArrayList<>();
        for (Long2ObjectOpenHashMap.Entry<Region> e : open.long2ObjectEntrySet()) {
            if (e.getLongKey() == keep) continue;
            drop.add(e.getLongKey());
            if (++n >= 32) break;
        }
        for (long k : drop) {
            Region r = open.remove(k);
            closeChannel(r);
        }
    }

    private static void closeChannel(Region r) {
        if (r != null && r.ch != null) {
            try {
                r.ch.close();
            } catch (IOException ignored) {
            }
            r.ch = null;
        }
    }

    private FileChannel channel(Region r) throws IOException {
        if (r.ch == null) {
            Files.createDirectories(r.file.getParent());
            r.ch = FileChannel.open(r.file, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
        }
        return r.ch;
    }

    /** 從頭讀一遍：每筆紀錄的位置；壞掉的尾巴截掉。 */
    private void scan(Region r) {
        try {
            FileChannel ch = channel(r);
            long size = ch.size(), pos = 0L;
            ByteBuffer head = ByteBuffer.allocate(16), tail = ByteBuffer.allocate(4);
            while (pos + 16 <= size) {
                head.clear();
                if (ch.read(head, pos) != 16) break;
                head.flip();
                if (head.getInt() != MAGIC) break;
                long k = head.getLong();
                int len = head.getInt();
                if (len < 0 || pos + 16 + len + 4 > size) break;
                long old = r.index.get(k);
                if (old >= 0L) {
                    r.dead += 20 + (old & 0xFFFFFFL);
                    r.live -= 20 + (old & 0xFFFFFFL);
                }
                if (len == 0) {
                    r.index.remove(k);
                    r.dead += 20;
                } else {
                    r.index.put(k, ((pos + 16) << 24) | len);
                    r.live += 20 + len;
                }
                pos += 16 + len + 4;
            }
            r.end = pos;
            if (pos < size) ch.truncate(pos);
        } catch (IOException e) {
            r.index.clear();
            r.end = 0L;
        }
    }

    /** 這一級、這個區域裡有資料的區段（鍵）。 */
    long[] keys(int level, int rx, int rz) {
        if (broken) return new long[0];
        Region r = region(level, rx, rz);
        return r.index.keySet().toLongArray();
    }

    VoxSection read(int level, int sx, int sy, int sz) {
        byte[] raw = readRaw(level, sx, sy, sz);
        if (raw == null) return null;
        try {
            return VoxSection.read(new DataInputStream(new ByteArrayInputStream(raw)));
        } catch (Throwable t) {
            return null;
        }
    }

    /** 一筆紀錄解壓後的內容（區段、或區域的區塊狀態表）；沒有 = null。 */
    byte[] readRaw(int level, int sx, int sy, int sz) {
        if (broken) return null;
        Region r = region(level, Math.floorDiv(sx, REGION), Math.floorDiv(sz, REGION));
        long at = r.index.get(key(sx, sy, sz));
        if (at < 0L) return null;
        long pos = at >>> 24;
        int len = (int) (at & 0xFFFFFFL);
        try {
            FileChannel ch = channel(r);
            if (packed.length < len) packed = new byte[Math.max(len, packed.length * 2)];
            ByteBuffer bb = ByteBuffer.wrap(packed, 0, len);
            while (bb.hasRemaining()) if (ch.read(bb, pos + bb.position()) < 0) return null;
            inflater.reset();
            inflater.setInput(packed, 0, len);
            int n = 0;
            while (!inflater.finished()) {
                if (n == unpacked.length) unpacked = java.util.Arrays.copyOf(unpacked, unpacked.length * 2);
                int got = inflater.inflate(unpacked, n, unpacked.length - n);
                if (got == 0 && (inflater.needsInput() || inflater.needsDictionary())) break;
                n += got;
            }
            return java.util.Arrays.copyOf(unpacked, n);
        } catch (Throwable t) {
            return null;
        }
    }

    /** s = null：刪掉。 */
    void write(int level, int sx, int sy, int sz, VoxSection s) {
        if (s == null) {
            writeRaw(level, sx, sy, sz, null);
            return;
        }
        try {
            bytes.reset();
            s.write(new DataOutputStream(bytes));
        } catch (IOException e) {
            return;
        }
        writeRaw(level, sx, sy, sz, bytes.toByteArray());
    }

    /** 任意內容的一筆紀錄（raw = null：刪掉）。 */
    void writeRaw(int level, int sx, int sy, int sz, byte[] raw) {
        if (broken) return;
        Region r = region(level, Math.floorDiv(sx, REGION), Math.floorDiv(sz, REGION));
        long k = key(sx, sy, sz);
        try {
            int len = 0;
            if (raw != null) {
                deflater.reset();
                deflater.setInput(raw);
                deflater.finish();
                len = 0;
                while (!deflater.finished()) {
                    if (len == packed.length) packed = java.util.Arrays.copyOf(packed, packed.length * 2);
                    len += deflater.deflate(packed, len, packed.length - len);
                }
            } else if (r.index.get(k) < 0L) {
                return;                                   // 本來就沒有
            }
            FileChannel ch = channel(r);
            ByteBuffer out = ByteBuffer.allocate(16 + len + 4);
            out.putInt(MAGIC).putLong(k).putInt(len);
            out.put(packed, 0, len);
            crc.reset();
            crc.update(packed, 0, len);
            out.putInt((int) crc.getValue());
            out.flip();
            long pos = r.end;
            while (out.hasRemaining()) pos += ch.write(out, pos);
            long old = r.index.get(k);
            if (old >= 0L) {
                r.dead += 20 + (old & 0xFFFFFFL);
                r.live -= 20 + (old & 0xFFFFFFL);
            }
            if (len == 0) {
                r.index.remove(k);
                r.dead += 20;
            } else {
                r.index.put(k, ((r.end + 16) << 24) | len);
                r.live += 20 + len;
            }
            r.end = pos;
            if (r.dead > r.live && r.end > (4L << 20)) compact(r);
        } catch (Throwable t) {
            broken = true;
            System.out.println("[S1mp1e] Real: voxel far terrain store failed (" + r.file.getFileName() + "): " + t);
        }
    }

    /** 只留活的紀錄，重寫成新檔再換掉。 */
    private void compact(Region r) throws IOException {
        Path tmp = r.file.resolveSibling(r.file.getFileName() + ".tmp");
        FileChannel src = channel(r);
        Long2LongOpenHashMap fresh = new Long2LongOpenHashMap();
        fresh.defaultReturnValue(-1L);
        long pos = 0L;
        try (FileChannel dst = FileChannel.open(tmp, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            for (Long2LongOpenHashMap.Entry e : r.index.long2LongEntrySet()) {
                long at = e.getLongValue();
                int len = (int) (at & 0xFFFFFFL);
                ByteBuffer rec = ByteBuffer.allocate(16 + len + 4);
                long from = (at >>> 24) - 16;
                while (rec.hasRemaining()) if (src.read(rec, from + rec.position()) < 0) throw new IOException("short read");
                rec.flip();
                while (rec.hasRemaining()) dst.write(rec, pos + rec.position());
                fresh.put(e.getLongKey(), ((pos + 16) << 24) | len);
                pos += 16 + len + 4;
            }
            dst.force(false);
        }
        closeChannel(r);
        Files.move(tmp, r.file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        r.index.clear();
        r.index.putAll(fresh);
        r.end = pos;
        r.live = pos;
        r.dead = 0L;
    }

    void close() {
        for (Region r : open.values()) closeChannel(r);
        open.clear();
        deflater.end();
        inflater.end();
    }
}
