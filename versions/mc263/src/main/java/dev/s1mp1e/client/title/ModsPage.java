package dev.s1mp1e.client.title;

import com.mojang.blaze3d.platform.NativeImage;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.ModMetadata;
import net.fabricmc.loader.api.metadata.Person;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 「模組」頁：裝了的模組（不含內嵌的子模組和 Java / Minecraft / Fabric Loader），App Store 式的列：圖示、名字、版本 · 作者、
 * 介紹；有設定畫面的（Mod Menu 的 API）右邊「設定」，點那列也一樣打開。
 */
public final class ModsPage extends TabPage {
    /** 一個模組；圖示在背景讀好（img），畫的時候才上傳（icon），一幀最多幾個。 */
    static final class ModRow {
        final String id, name, line2, desc;
        NativeImage img;
        Identifier icon;
        int iconPx;
        Boolean config;

        ModRow(String id, String name, String line2, String desc, NativeImage img) {
            this.id = id;
            this.name = name;
            this.line2 = line2;
            this.desc = desc;
            this.img = img;
            this.iconPx = img == null ? 0 : img.getWidth();
        }
    }

    private static volatile List<ModRow> mods;
    private static java.util.concurrent.CompletableFuture<Void> scanning;
    private static Method hasConfig, getConfig;
    private static boolean modMenuLooked;

    /** 背景讀模組清單和圖示（主畫面一打開就叫，進模組頁時已經好了）。 */
    static void prewarm() {
        if (scanning != null) return;
        scanning = java.util.concurrent.CompletableFuture.runAsync(() -> mods = scan());
    }

    public ModsPage() {
        super(Component.literal("模組"), TitleTabs.MODS);
    }

    @Override
    protected void init() {
        super.init();
        prewarm();
    }

    @Override
    protected String subtitle() {
        List<ModRow> list = mods;
        return list == null ? "讀取中…" : list.size() + " 個模組";
    }

    @Override
    protected float content(GuiGraphicsExtractor g, float x, float w, float y, int mx, int my) {
        List<ModRow> list = mods;
        if (list == null) return empty(g, x, w, y, "讀取中…");
        if (list.isEmpty()) return empty(g, x, w, y, "沒有模組");
        int uploads = 6;
        List<Lockup> items = new ArrayList<>(list.size());
        for (ModRow m : list) {
            if (m.img != null && uploads > 0) {
                uploads--;
                upload(m);
            }
            if (m.config == null) m.config = hasConfig(m.id);
            items.add(new Lockup(m.icon, m.iconPx, "s1.puzzle", m.name, m.line2, m.desc, m.config ? "設定" : null, false));
        }
        return lockups(g, x, w, y, items, mx, my);
    }

    /** 畫面執行緒：把讀好的圖示做成貼圖。 */
    private static void upload(ModRow m) {
        NativeImage img = m.img;
        m.img = null;
        try {
            Identifier id = Identifier.fromNamespaceAndPath("s1mp1e", "modicon/" + m.id.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_.-]", "_"));
            Minecraft.getInstance().getTextureManager().register(id, new DynamicTexture(() -> "S1mp1e mod icon " + m.id, img));
            m.icon = id;
        } catch (Throwable t) {
            img.close();
            m.iconPx = 0;
        }
    }

    @Override
    protected void buttonClicked(int i) {
        open(i);
    }

    @Override
    protected void rowClicked(int i, float[] rect, boolean secondary) {
        open(i);
    }

    private void open(int i) {
        if (mods == null || i >= mods.size()) return;
        Screen s = config(mods.get(i).id, this);
        if (s != null) minecraft.gui.setScreen(s);
    }

    // ---- Mod Menu（有的話）：有沒有設定畫面、打開它

    private static void lookModMenu() {
        if (modMenuLooked) return;
        modMenuLooked = true;
        try {
            Class<?> c = Class.forName("com.terraformersmc.modmenu.ModMenu");
            hasConfig = c.getMethod("hasConfigScreen", String.class);
            getConfig = c.getMethod("getConfigScreen", String.class, Screen.class);
        } catch (Throwable ignored) {
        }
    }

    static boolean hasConfig(String id) {
        lookModMenu();
        try {
            return hasConfig != null && (Boolean) hasConfig.invoke(null, id);
        } catch (Throwable t) {
            return false;
        }
    }

    static Screen config(String id, Screen parent) {
        lookModMenu();
        try {
            return getConfig == null ? null : (Screen) getConfig.invoke(null, id, parent);
        } catch (Throwable t) {
            System.out.println("[S1mp1e] mods page: no config screen for " + id + ": " + t);
            return null;
        }
    }

    // ---- 清單

    private static List<ModRow> scan() {
        List<ModRow> out = new ArrayList<>();
        try {
            for (ModContainer c : FabricLoader.getInstance().getAllMods()) {
                ModMetadata m = c.getMetadata();
                String id = m.getId();
                if (c.getContainingMod().isPresent() || "builtin".equals(m.getType()) || id.equals("java") || id.equals("minecraft")
                        || id.equals("fabricloader")) continue;
                String version = m.getVersion().getFriendlyString();
                String author = "";
                for (Person p : m.getAuthors()) {
                    author = p.getName();
                    break;
                }
                String desc = m.getDescription() == null ? "" : m.getDescription().replace('\n', ' ').trim();
                NativeImage img = null;
                Optional<String> ip = m.getIconPath(64);
                if (ip.isPresent()) {
                    Optional<Path> p = c.findPath(ip.get());
                    if (p.isPresent()) {
                        try (InputStream in = Files.newInputStream(p.get())) {
                            img = NativeImage.read(in);
                            if (img.getWidth() != img.getHeight() || img.getWidth() <= 0) {
                                img.close();
                                img = null;
                            }
                        } catch (Throwable ignored) {
                            img = null;
                        }
                    }
                }
                String line2 = "v" + version + (author.isEmpty() ? "" : " · " + author);
                out.add(new ModRow(id, m.getName(), line2, desc, img));
            }
        } catch (Throwable t) {
            System.out.println("[S1mp1e] mods page: " + t);
        }
        out.sort(Comparator.comparing(r -> r.name.toLowerCase(Locale.ROOT)));
        return out;
    }
}
