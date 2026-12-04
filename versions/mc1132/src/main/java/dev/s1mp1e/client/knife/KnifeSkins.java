package dev.s1mp1e.client.knife;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.class_4277;   // 1.13.2 legacy yarn's NativeImage
import net.minecraft.util.Identifier;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Knife finishes ("skins"): the CS2 finish catalog from the pack, and composited colour textures cached per
 * knife/paint/wear. A composite runs on the GPU once per selection (see {@link SkinCompositor}).
 */
public final class KnifeSkins {

    private KnifeSkins() {}

    /** A ready skin texture and the knife colour texture (file stem) it replaces. */
    public static final class Skin {
        private final Identifier texture;
        private final String base;

        Skin(Identifier texture, String base) {
            this.texture = texture;
            this.base = base;
        }

        public Identifier texture() { return texture; }
        public String base() { return base; }
    }

    private static JsonObject catalog;
    private static boolean catalogTried;
    private static final Map<String, Skin> CACHE = new HashMap<>();
    private static final ArrayDeque<String> LRU = new ArrayDeque<>();
    private static final Map<String, Boolean> FAILED = new HashMap<>();
    private static final int KEEP = 6;

    static Path root() {
        return KnifePack.root().resolve("skins");
    }

    public static synchronized JsonObject catalog() {
        if (!catalogTried) {
            catalogTried = true;
            try {
                Path p = root().resolve("catalog.json");
                if (java.nio.file.Files.exists(p)) catalog = new JsonParser().parse(KnifePack.read(p)).getAsJsonObject();
            } catch (Throwable t) {
                System.out.println("[S1mp1e] knife skin catalog unreadable: " + t);
            }
        }
        return catalog;
    }

    /** Paint kit name for a knife + finish key, or null (vanilla / not offered for that knife). */
    public static String paintFor(String knife, String finish) {
        JsonObject c = catalog();
        if (c == null || finish == null || "vanilla".equals(finish)) return null;
        JsonArray arr = c.getAsJsonObject("knives").getAsJsonArray(knife);
        if (arr == null) return null;
        for (JsonElement e : arr) {
            JsonObject o = e.getAsJsonObject();
            if (finish.equals(o.get("finish").getAsString()) && !o.get("paint").isJsonNull()) return o.get("paint").getAsString();
        }
        return null;
    }

    /** CS2 wear range of a finish (e.g. Fade 0..0.08). */
    public static float[] wearRange(String finish) {
        JsonObject c = catalog();
        if (c == null) return new float[] { 0f, 1f };
        JsonObject f = c.getAsJsonObject("finishes").getAsJsonObject(finish);
        if (f == null) return new float[] { 0f, 1f };
        return new float[] { f.get("wear_min").getAsFloat(), f.get("wear_max").getAsFloat() };
    }

    public static String displayName(String finish, boolean chinese) {
        JsonObject c = catalog();
        if (c == null) return finish;
        JsonObject f = c.getAsJsonObject("finishes").getAsJsonObject(finish);
        return f == null ? finish : f.get(chinese ? "zh" : "en").getAsString();
    }

    /** A selection whose inputs are being decoded off-thread. */
    private static final class Job {
        final JsonObject entry;
        final CompletableFuture<Map<String, SkinCompositor.Decoded>> inputs;

        Job(JsonObject entry, CompletableFuture<Map<String, SkinCompositor.Decoded>> inputs) {
            this.entry = entry;
            this.inputs = inputs;
        }
    }

    private static final Map<String, Job> PENDING = new HashMap<>();
    /** knife -> skin last shown, kept on screen while the next one is being prepared */
    private static final Map<String, Skin> LAST = new HashMap<>();

    /** Whether this selection is still being decoded / composited (the locker shows a progress shimmer). */
    public static boolean pending(String knife, String finish, float wear) {
        String paint = paintFor(knife, finish);
        if (paint == null) return false;
        float[] r = wearRange(finish);
        wear = Math.max(r[0], Math.min(r[1], wear));
        String key = knife + "|" + paint + "|" + Math.round(wear * 1000f) + "|" + seed();
        return !CACHE.containsKey(key) && !FAILED.containsKey(key);
    }

    /** The selected CS2 paint seed (pattern template). */
    static int seed() {
        dev.s1mp1e.client.module.KnifeModule m = dev.s1mp1e.client.module.KnifeModule.get();
        return m == null ? 0 : m.seed.intValue;
    }

    /**
     * The composited skin for this selection, compositing it now if needed (render thread). Null = vanilla or
     * unavailable (the knife's own texture is used).
     */
    public static Skin skin(String knife, String finish, float wear) {
        String paint = paintFor(knife, finish);
        if (paint == null) { LAST.remove(knife); return null; }
        float[] r = wearRange(finish);
        wear = Math.max(r[0], Math.min(r[1], wear));
        String key = knife + "|" + paint + "|" + Math.round(wear * 1000f) + "|" + seed();
        Skin s = CACHE.get(key);
        if (s != null) { LAST.put(knife, s); return s; }
        if (FAILED.containsKey(key)) return null;
        Job job = PENDING.get(key);
        if (job == null) {                       // decode inputs off-thread; keep showing the previous look
            try {
                Path entryPath = root().resolve(knife).resolve(paint + ".json");
                JsonObject entry = new JsonParser().parse(KnifePack.read(entryPath)).getAsJsonObject();
                java.util.List<String> files = new java.util.ArrayList<>();
                for (Map.Entry<String, JsonElement> e : entry.getAsJsonObject("samplers").entrySet())
                    files.add(e.getValue().getAsString());
                PENDING.put(key, new Job(entry, SkinLoader.decodeAll(root(), files)));
            } catch (Throwable t) {
                System.out.println("[S1mp1e] skin entry unreadable " + key + ": " + t);
                FAILED.put(key, Boolean.TRUE);
                return null;
            }
            return LAST.get(knife);
        }
        if (!job.inputs.isDone()) return LAST.get(knife);
        PENDING.remove(key);
        Map<String, SkinCompositor.Decoded> pre = null;
        try {
            pre = job.inputs.join();
            final JsonObject entry = job.entry;
            int combo = entry.get("combo").getAsInt();
            final int style = entry.has("style") ? entry.get("style").getAsInt() : combo % 9;
            final int size = Math.min(2048, entry.get("size").getAsInt());
            long t0 = System.nanoTime();
            final Map<String, SkinCompositor.Decoded> inputs = pre;
            final float w = wear;
            class_4277 img = CompositorContext.call(() -> SkinCompositor.composite(root(), SeedRoll.apply(entry, seed()), style, w, size, inputs));
            String dump = System.getenv("S1MP1E_SKIN_DUMP");
            if (dump != null && !dump.isEmpty()) {
                try { KnifeMc.writePng(img, Paths.get(dump, knife + "_" + paint + "_s" + seed() + ".png")); } catch (Throwable ignored) {}
            }
            String path = ("skin/" + knife + "/" + paint + "/" + Math.round(wear * 1000f) + "/" + seed()).toLowerCase(Locale.ROOT);
            Identifier id = KnifeMc.id("s1mp1e", path);
            KnifeMc.registerTexture(id, img);
            s = new Skin(id, entry.get("base").getAsString());
            CACHE.put(key, s);
            LRU.addLast(key);
            while (LRU.size() > KEEP) {
                String old = LRU.removeFirst();
                Skin o = CACHE.remove(old);
                if (o != null) KnifeMc.releaseTexture(o.texture());
            }
            LAST.put(knife, s);
            System.out.printf("[S1mp1e] composited %s %s wear %.3f (GPU %.0f ms)%n", knife, paint, wear, (System.nanoTime() - t0) / 1e6);
            return s;
        } catch (Throwable t) {
            System.out.println("[S1mp1e] skin composite failed for " + key + ": " + t);
            FAILED.put(key, Boolean.TRUE);
            return null;
        } finally {
            SkinLoader.free(pre);
        }
    }

}
