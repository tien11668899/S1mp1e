package dev.s1mp1e.client.gui;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.lwjgl.CLongBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.freetype.FT_Face;
import org.lwjgl.util.freetype.FreeType;

/**
 * Which file backs the mod's text font: {@code assets/s1mp1e/font/notosanstc_vf.ttf}, used by {@code minecraft:default}
 * and the {@code s1mp1e:ui_*} / {@code s1mp1e:nametag_x*} fonts ({@link dev.s1mp1e.client.mixin.FontSourceMixin}).
 *
 * <p>Apple's PingFang cannot ship in the mod: its own licence field reads "Apple Inc internal use only. Do not
 * distribute." The jar carries Noto Sans TC instead (SIL Open Font License 1.1, {@code assets/s1mp1e/font/OFL.txt}),
 * the open font closest to PingFang TC. It is the variable font, drawn at {@link #WEIGHT}, PingFang TC Semibold's
 * weight. A player who installed PingFang TC on their own PC gets that font instead; the installed file is read
 * where it is, never copied.
 *
 * <p>Lookup, once per game run: {@code %WINDIR%\Fonts} and the per-user {@code %LOCALAPPDATA%\Microsoft\Windows\Fonts};
 * files whose name mentions PingFang and whose name table says family "PingFang TC"; Semibold first, then Medium,
 * Regular, any other. {@code -Ds1mp1e.font=bundled} (or the environment variable {@code S1MP1E_FONT=bundled}) skips
 * installed fonts.
 */
public final class TextFont {
    /** The bundled font file, as the font definitions name it ({@code s1mp1e:<FILE>}). */
    public static final String FILE = "notosanstc_vf.ttf";
    /** PingFang TC Semibold's weight on Noto Sans TC's weight axis (100 to 900). */
    public static final float WEIGHT = 600f;

    private static final Object LOCK = new Object();
    private static volatile boolean looked;
    private static volatile Path installed;
    /** Set for each TTF load on this thread: true while the installed PingFang is the file being read. */
    private static final ThreadLocal<Boolean> READING_INSTALLED = new ThreadLocal<>();
    private static volatile boolean warned;

    private TextFont() {}

    /** True for the identifier the TTF provider opens for the bundled font ({@code s1mp1e:font/<FILE>}). */
    public static boolean isBundled(String namespace, String path) {
        return "s1mp1e".equals(namespace) && ("font/" + FILE).equals(path);
    }

    /** The installed PingFang TC to read instead of the bundled font, or null. */
    public static Path installed() {
        if (!looked) {
            synchronized (LOCK) {
                if (!looked) {
                    find();
                    looked = true;
                }
            }
        }
        return installed;
    }

    /** Look for an installed PingFang again at the next font load (after {@code -Ds1mp1e.font} changes). */
    public static void forget() {
        synchronized (LOCK) {
            looked = false;
            installed = null;
        }
    }

    public static void readingInstalled(boolean yes) {
        READING_INSTALLED.set(yes);
    }

    public static boolean readingInstalled() {
        return Boolean.TRUE.equals(READING_INSTALLED.get());
    }

    /** Draw the bundled variable font at {@link #WEIGHT}; FreeType otherwise keeps its default instance (Thin). */
    public static void applyWeight(FT_Face face) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            CLongBuffer coords = stack.mallocCLong(1);
            coords.put(0, Math.round(WEIGHT * 65536f));
            int err = FreeType.FT_Set_Var_Design_Coordinates(face, coords);
            if (err != 0) warn("FreeType error " + err);
        } catch (Throwable t) {
            warn(t.toString());
        }
    }

    private static void warn(String why) {
        if (!warned) {
            warned = true;
            System.out.println("[S1mp1e] text font: could not set Noto Sans TC's weight (" + why + ")");
        }
    }

    private static void find() {
        String opt = System.getProperty("s1mp1e.font", System.getenv("S1MP1E_FONT"));
        if (opt != null && opt.equalsIgnoreCase("bundled")) {
            System.out.println("[S1mp1e] text font: bundled Noto Sans TC, weight " + (int) WEIGHT + " (installed fonts skipped)");
            return;
        }
        Path best = null;
        int bestRank = Integer.MAX_VALUE;
        String bestName = "";
        for (Path dir : dirs()) {
            try (DirectoryStream<Path> files = Files.newDirectoryStream(dir)) {
                for (Path p : files) {
                    String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (!n.contains("pingfang") || !(n.endsWith(".ttf") || n.endsWith(".otf"))) continue;
                    String[] name = names(p);
                    if (name == null) continue;
                    String family = stripDots(name[0]);
                    if (!family.equalsIgnoreCase("PingFang TC")) continue;
                    int r = rank(name[1]);
                    if (r < bestRank) {
                        best = p;
                        bestRank = r;
                        bestName = family + " " + name[1];
                    }
                }
            } catch (IOException | RuntimeException ignored) {
                // an unreadable folder: look in the next one
            }
        }
        installed = best;
        if (best != null) {
            System.out.println("[S1mp1e] text font: " + bestName + " installed on this PC (" + best + ")");
        } else {
            System.out.println("[S1mp1e] text font: bundled Noto Sans TC, weight " + (int) WEIGHT);
        }
    }

    private static List<Path> dirs() {
        List<Path> out = new ArrayList<>();
        String win = System.getenv("WINDIR");
        String local = System.getenv("LOCALAPPDATA");
        if (win != null) out.add(Paths.get(win, "Fonts"));
        if (local != null) out.add(Paths.get(local, "Microsoft", "Windows", "Fonts"));
        out.removeIf(d -> !Files.isDirectory(d));
        return out;
    }

    private static String stripDots(String family) {
        String f = family.trim();
        while (f.startsWith(".")) f = f.substring(1);
        return f.trim();
    }

    private static int rank(String style) {
        String s = style.toLowerCase(Locale.ROOT).replace(" ", "");
        if (s.equals("semibold")) return 0;
        if (s.equals("medium")) return 1;
        if (s.equals("regular")) return 2;
        return 3;
    }

    /** {family, style} from the font's name table (Windows English names, typographic ones preferred), or null. */
    static String[] names(Path p) {
        try (RandomAccessFile f = new RandomAccessFile(p.toFile(), "r")) {
            int tag = f.readInt();
            if (tag != 0x00010000 && tag != 0x4F54544F && tag != 0x74727565) return null;   // TrueType, 'OTTO', 'true'
            int tables = f.readUnsignedShort();
            f.skipBytes(6);
            long name = -1;
            for (int i = 0; i < tables; i++) {
                int t = f.readInt();
                f.readInt();
                long off = f.readInt() & 0xFFFFFFFFL;
                f.readInt();
                if (t == 0x6E616D65) name = off;   // 'name'
            }
            if (name < 0) return null;
            f.seek(name + 2);
            int count = f.readUnsignedShort();
            int strings = f.readUnsignedShort();
            String[] v = new String[18];
            for (int i = 0; i < count; i++) {
                f.seek(name + 6 + 12L * i);
                int platform = f.readUnsignedShort();
                f.readUnsignedShort();
                int language = f.readUnsignedShort();
                int id = f.readUnsignedShort();
                int len = f.readUnsignedShort();
                int off = f.readUnsignedShort();
                if (platform != 3 || language != 0x409 || id >= v.length || v[id] != null || len > 512) continue;
                byte[] b = new byte[len];
                f.seek(name + strings + off);
                f.readFully(b);
                v[id] = new String(b, StandardCharsets.UTF_16BE);
            }
            String family = v[16] != null ? v[16] : v[1];
            String style = v[17] != null ? v[17] : v[2];
            return family == null || style == null ? null : new String[] {family, style};
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
