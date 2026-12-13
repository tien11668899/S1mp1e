package dev.s1mp1e.client.title;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import net.minecraft.client.Minecraft;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;

/**
 * 主畫面的全景換成 S1mp1e 自己的「櫻花林」（和啟動器的雪山湖不一樣：使用者要遊戲和啟動器的背景不同）。
 *
 * <p>六面跟著模組 jar（{@code /assets/s1mp1e/panorama/cherry/<時間>/panorama_0..5.jpg}，DevShot PanoShot 的櫻花林模式拍的：
 * 原版全景同一套面 0 前、1 右、2 後、3 左、4 上、5 下）；{@code .minecraft\s1mp1e-mods\panorama\cherry\<時間>\} 有六面的話
 * 用它（換圖不用重新打包）。選擇（場景、時間）記在 {@code panorama\game-selection.json}，和啟動器的 selection.json 分開；
 * 還沒選過時，時間先照啟動器選的。場景是「原版」或圖不在：用原版自己的全景（{@link #texture} 回傳 null）。
 *
 * <p>解碼、縮放在背景執行緒；上傳在繪圖執行緒（{@link #texture} 裡，CubeMap.render 拿材質時）。面的大小跟著視窗的高度
 * （原版全景的鏡頭直向 85°：一面 90° ≈ 視窗高 × 1.09 像素；最多 2048），沒有 mip，縮太多會閃。
 */
public final class TitlePanorama {
    private TitlePanorama() {
    }

    public enum Scene { CHERRY, VANILLA }

    /** 場景的名字（背景選單）。 */
    public static final String SCENE_NAME = "櫻花林";
    private static final String SELECTION = "game-selection.json", RES = "/assets/s1mp1e/panorama/";

    public enum Time { AUTO, DAWN, DAY, DUSK, NIGHT }

    public static final String[] TIME_KEYS = {"auto", "dawn", "day", "dusk", "night"};

    /** 現在的選擇（讀 selection.json；主畫面的選單改了寫回去）。 */
    public static volatile Scene scene = Scene.CHERRY;
    public static volatile Time time = Time.AUTO;

    /** 原版全景面的順序：材質的六層 = 第 1、3、5、4、0、2 面（每一面上下翻轉），和 CubeMapTexture 一樣。 */
    private static final int[] ORDER = {1, 3, 5, 4, 0, 2};

    private static long selStamp = Long.MIN_VALUE, checkedAt;
    private static String loadingKey;
    private static volatile Decoded ready;
    private static Tex tex;

    /** 解碼好、已經排成六層（每層上下翻轉）的一張圖：繪圖執行緒只要上傳。 */
    private record Decoded(String key, int size, NativeImage stacked) {
    }

    /** 共用資料夾 .minecraft\s1mp1e-mods\panorama（這次啟動不在 instances\<版本> 底下時 null）。 */
    public static File dir() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.gameDirectory == null) return null;
        File instances = mc.gameDirectory.getAbsoluteFile().getParentFile();
        File dotMinecraft = instances == null ? null : instances.getParentFile();
        return dotMinecraft == null ? null : new File(new File(dotMinecraft, "s1mp1e-mods"), "panorama");
    }

    /** 「跟著時間」照現在幾點：清晨 5–8、白天 8–17、黃昏 17–19、夜晚 19–5（和啟動器一樣）。 */
    public static Time resolve(Time t) {
        if (t != Time.AUTO) return t;
        int h = java.time.LocalTime.now().getHour();
        if (h >= 5 && h <= 7) return Time.DAWN;
        if (h >= 8 && h <= 16) return Time.DAY;
        if (h >= 17 && h <= 18) return Time.DUSK;
        return Time.NIGHT;
    }

    /** 現在畫的是 S1mp1e 的全景（不是原版的）。 */
    public static boolean active() {
        return tex != null && scene == Scene.CHERRY;
    }

    /** 櫻花林飄著花瓣。 */
    public static boolean petals() {
        return scene == Scene.CHERRY;
    }

    /** 主畫面的選單改了選擇：記下（遊戲自己的檔）、換全景。 */
    public static void choose(Scene s, Time t) {
        scene = s;
        time = t;
        File d = dir();
        if (d == null) return;
        try {
            d.mkdirs();
            String json = "{\n  \"scene\": \"" + (s == Scene.VANILLA ? "vanilla" : "cherry") + "\",\n  \"time\": \"" + TIME_KEYS[t.ordinal()] + "\"\n}\n";
            File tmp = new File(d, SELECTION + ".tmp");
            Files.writeString(tmp.toPath(), json, StandardCharsets.UTF_8);
            File f = new File(d, SELECTION);
            Files.move(tmp.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            selStamp = f.lastModified();
        } catch (Throwable t2) {
            System.out.println("[S1mp1e] title panorama: cannot save the choice: " + t2);
        }
    }

    /** 啟動時先開始解碼（主畫面出來時已經好了）。 */
    public static void preload() {
        try {
            readSelection();
            want();
        } catch (Throwable t) {
            System.out.println("[S1mp1e] title panorama preload: " + t);
        }
    }

    private static void readSelection() {
        File d = dir();
        if (d == null) return;
        File f = new File(d, SELECTION);
        boolean own = f.isFile();
        if (!own) f = new File(d, "selection.json");   // 還沒選過：時間先照啟動器的
        long stamp = f.isFile() ? f.lastModified() : 0L;
        if (stamp == selStamp) return;
        selStamp = stamp;
        if (stamp == 0L) return;
        try {
            String s = Files.readString(f.toPath(), StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
            scene = own && s.contains("\"vanilla\"") ? Scene.VANILLA : Scene.CHERRY;
            for (int i = 0; i < TIME_KEYS.length; i++) {
                if (s.contains("\"time\": \"" + TIME_KEYS[i] + "\"") || s.contains("\"time\":\"" + TIME_KEYS[i] + "\"")) time = Time.values()[i];
            }
        } catch (Throwable t) {
            System.out.println("[S1mp1e] title panorama: cannot read the choice: " + t);
        }
    }

    /** 要顯示的那一組（"cherry/dusk"），原版或圖不在時 null；需要時開始解碼。 */
    private static String want() {
        if (scene == Scene.VANILLA) return null;
        String key = "cherry/" + TIME_KEYS[resolve(time).ordinal()];
        File d = dir();
        File td = d == null ? null : new File(d, key);
        boolean files = td != null;
        for (int i = 0; i < 6 && files; i++) if (!new File(td, "panorama_" + i + ".jpg").isFile()) files = false;
        if (!files && TitlePanorama.class.getResource(RES + key + "/panorama_0.jpg") == null) return null;
        if (!key.equals(loadingKey) && (tex == null || !key.equals(tex.key))) {
            loadingKey = key;
            int size = faceSize();
            File from = files ? td : null;
            Thread t = new Thread(() -> decode(key, from, size), "s1mp1e-title-panorama");
            t.setDaemon(true);
            t.start();
        }
        return key;
    }

    private static int faceSize() {
        int h = 1080;
        try { h = Minecraft.getInstance().getWindow().getHeight(); } catch (Throwable ignored) {}
        return Math.max(512, Math.min(2048, Math.round(h * 1.1F)));
    }

    /** 背景執行緒：讀六面（td = null：模組 jar 裡的）、縮放、排成六層。 */
    private static void decode(String key, File td, int size) {
        try {
            int[][] faces = new int[6][];
            for (int i = 0; i < 6; i++) {
                BufferedImage img;
                if (td != null) {
                    img = javax.imageio.ImageIO.read(new File(td, "panorama_" + i + ".jpg"));
                } else {
                    try (java.io.InputStream in = TitlePanorama.class.getResourceAsStream(RES + key + "/panorama_" + i + ".jpg")) {
                        img = in == null ? null : javax.imageio.ImageIO.read(in);
                    }
                }
                if (img == null) throw new IllegalStateException("panorama_" + i + ".jpg");
                if (img.getWidth() != size || img.getHeight() != size) {
                    BufferedImage s = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
                    java.awt.Graphics2D g = s.createGraphics();
                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                    g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                    g.drawImage(img, 0, 0, size, size, null);
                    g.dispose();
                    img = s;
                }
                faces[i] = img.getRGB(0, 0, size, size, null, 0, size);
            }
            NativeImage stacked = new NativeImage(size, size * 6, false);
            for (int layer = 0; layer < 6; layer++) {
                int[] px = faces[ORDER[layer]];
                for (int y = 0; y < size; y++) {
                    int src = (size - 1 - y) * size;
                    for (int x = 0; x < size; x++) {
                        int argb = px[src + x];
                        // ARGB → ABGR（NativeImage 的記憶體順序）
                        stacked.setPixelABGR(x, layer * size + y, 0xFF000000 | (argb & 0xFF) << 16 | (argb & 0xFF00) | (argb >> 16 & 0xFF));
                    }
                }
            }
            Decoded old = ready;
            ready = new Decoded(key, size, stacked);
            if (old != null) old.stacked.close();
        } catch (Throwable t) {
            System.out.println("[S1mp1e] title panorama: cannot load " + key + ": " + t);
        }
    }

    /** CubeMap.render 拿材質時：S1mp1e 的全景，null = 原版的（{@link #prepare} 已經在這一幀開頭準備好）。 */
    public static net.minecraft.client.renderer.texture.TextureHandle texture() {
        return scene == Scene.CHERRY ? tex : null;
    }

    /**
     * CubeMap.render 的開頭（繪圖執行緒，每一幀，還沒開 render pass）：看選擇有沒有變、解碼好的上傳。新的一組還在解碼時先用舊的。
     */
    public static void prepare() {
        long now = System.currentTimeMillis();
        if (now - checkedAt > 500L) {
            checkedAt = now;
            readSelection();
        }
        String key = want();
        if (key == null) return;
        Decoded d = ready;
        if (d != null && d.key.equals(key)) {
            ready = null;
            try (NativeImage img = d.stacked) {
                Tex t = new Tex(d.key, d.size, img);
                if (tex != null) tex.close();
                tex = t;
            } catch (Throwable t) {
                System.out.println("[S1mp1e] title panorama: upload failed: " + t);
            }
        }
    }

    /** 六層的材質（CubeMapTexture.doLoad 的做法）。26.4：材質是一個 TextureHandle（view + sampler），自己關。 */
    private static final class Tex implements net.minecraft.client.renderer.texture.TextureHandle, AutoCloseable {
        final String key;
        private final com.mojang.renderpearl.api.textures.GpuTexture texture;
        private final com.mojang.renderpearl.api.textures.GpuTextureView textureView;
        private final com.mojang.renderpearl.api.textures.GpuSampler sampler;

        Tex(String key, int s, NativeImage stacked) {
            this.key = key;
            GpuDevice device = RenderSystem.getDevice();
            this.texture = device.createTexture(() -> "s1mp1e title panorama " + key, 21, GpuFormat.RGBA8_UNORM, s, s, 6, 1);
            this.textureView = device.createTextureView(this.texture);
            GpuBufferSlice staging = device.createCommandEncoder().transientMemory().uploadStaging(stacked.getPixelBytes(), 1L, 16);
            for (int i = 0; i < 6; i++) {
                device.createCommandEncoder().copyBufferToTexture(staging, 0, s * i, s, s * 6, this.texture, 0, 0, s, s, 0, i);
            }
            this.sampler = RenderSystem.getSamplerCache().getSampler(AddressMode.REPEAT, AddressMode.REPEAT, FilterMode.LINEAR, FilterMode.LINEAR, false);
        }

        @Override
        public com.mojang.renderpearl.api.textures.GpuTextureView textureView() {
            return textureView;
        }

        @Override
        public com.mojang.renderpearl.api.textures.GpuSampler sampler() {
            return sampler;
        }

        @Override
        public void close() {
            textureView.close();
            texture.close();
        }
    }
}
