package dev.s1mp1e.client.title;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.FaviconTexture;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.storage.LevelSummary;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/** 單人世界：清單（最近玩的在前）、圖示、開始遊戲、文字（模式、版本、多久以前）。主畫面的世界選單和「單人遊戲」頁共用。 */
final class Worlds {
    private Worlds() {
    }

    /** 主畫面選的世界（資料夾名；null = 最近玩的那個）。 */
    static String chosen;

    /** 最近一次讀到的清單（最近玩的在前；還沒讀過 = null）。主畫面、世界膠囊、sheet 共用。 */
    static volatile List<LevelSummary> cached;

    private static final Map<String, FaviconTexture> ICONS = new HashMap<>();
    /** 背景讀好、還沒上傳的圖示（上傳要在畫面執行緒，一幀最多幾個，換頁不會卡）。 */
    private static final Map<String, NativeImage> PENDING = new java.util.concurrent.ConcurrentHashMap<>();

    /** 所有世界（背景讀；最近玩的在前）。 */
    static CompletableFuture<List<LevelSummary>> load(Minecraft mc) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                var source = mc.getLevelSource();
                List<LevelSummary> l = new ArrayList<>(source.loadLevelSummaries(source.findLevelCandidates()).join());
                l.sort(Comparator.comparingLong(LevelSummary::getLastPlayed).reversed());
                for (LevelSummary s : l) decodeIcon(s);
                cached = l;
                return l;
            } catch (Throwable t) {
                return List.<LevelSummary>of();
            }
        });
    }

    /** 主畫面現在選的世界：選過的那個還在就是它，不然最近玩、能開的那個。 */
    static LevelSummary pick(List<LevelSummary> worlds) {
        if (worlds == null) return null;
        if (chosen != null) for (LevelSummary s : worlds) if (s.getLevelId().equals(chosen)) return s;
        for (LevelSummary s : worlds) if (!s.isDisabled() && s.primaryActionActive()) return s;
        return null;
    }

    /** 除了 sel 以外最近玩的 n 個世界（主畫面「最近」小工具、sheet 的「最近」）。 */
    static List<LevelSummary> recent(List<LevelSummary> worlds, LevelSummary sel, int n) {
        List<LevelSummary> out = new ArrayList<>();
        if (worlds == null) return out;
        for (LevelSummary s : worlds) {
            if (out.size() >= n) break;
            if (sel != null && s.getLevelId().equals(sel.getLevelId())) continue;
            out.add(s);
        }
        return out;
    }

    /** 原版的「編輯」畫面（關掉回到 back）。 */
    static void edit(Minecraft mc, LevelSummary s, java.util.function.Supplier<Screen> back) {
        try {
            var access = mc.getLevelSource().validateAndCreateAccess(s.getLevelId());
            mc.gui.setScreen(net.minecraft.client.gui.screens.worldselection.EditWorldScreen.create(mc, access, changed -> {
                try {
                    access.close();
                } catch (Exception ignored) {
                }
                if (changed) load(mc);
                mc.gui.setScreen(back.get());
            }));
        } catch (Exception e) {
            net.minecraft.client.gui.components.toasts.SystemToast.onWorldAccessFailure(mc, s.getLevelId());
        }
    }

    /** 原版的「重新建立」（WorldSelectionList.recreateWorld）：用這個世界的設定和種子開「建立新的世界」。 */
    static void recreate(Minecraft mc, LevelSummary s, java.util.function.Supplier<Screen> back) {
        try (var access = mc.getLevelSource().validateAndCreateAccess(s.getLevelId())) {
            var pair = mc.createWorldOpenFlows().recreateWorldData(access);
            var settings = pair.getFirst();
            var ctx = pair.getSecond();
            Path packs = net.minecraft.client.gui.screens.worldselection.CreateWorldScreen.createTempDataPackDirFromExistingWorld(
                    access.getLevelPath(net.minecraft.world.level.storage.LevelResource.DATAPACK_DIR), mc);
            ctx.validate();
            Runnable close = () -> mc.gui.setScreen(back.get());
            if (ctx.options().isOldCustomizedWorld()) {
                mc.gui.setScreen(new net.minecraft.client.gui.screens.ConfirmScreen(
                        ok -> mc.gui.setScreen(ok ? net.minecraft.client.gui.screens.worldselection.CreateWorldScreen.createFromExisting(mc, close, settings, ctx, packs) : back.get()),
                        net.minecraft.network.chat.Component.translatable("selectWorld.recreate.customized.title"),
                        net.minecraft.network.chat.Component.translatable("selectWorld.recreate.customized.text"),
                        net.minecraft.network.chat.CommonComponents.GUI_PROCEED, net.minecraft.network.chat.CommonComponents.GUI_CANCEL));
            } else {
                mc.gui.setScreen(net.minecraft.client.gui.screens.worldselection.CreateWorldScreen.createFromExisting(mc, close, settings, ctx, packs));
            }
        } catch (Exception e) {
            System.out.println("[S1mp1e] title: cannot recreate " + s.getLevelId() + ": " + e);
            mc.gui.setScreen(new net.minecraft.client.gui.screens.AlertScreen(() -> mc.gui.setScreen(back.get()),
                    net.minecraft.network.chat.Component.translatable("selectWorld.recreate.error.title"),
                    net.minecraft.network.chat.Component.translatable("selectWorld.recreate.error.text")));
        }
    }

    /** 原版「編輯」裡的「開啟世界資料夾」。 */
    static void openFolder(Minecraft mc, LevelSummary s) {
        try {
            com.mojang.blaze3d.Blaze3D.openPath(mc.getLevelSource().getLevelPath(s.getLevelId()));
        } catch (Throwable t) {
            System.out.println("[S1mp1e] title: cannot open the world folder: " + t);
        }
    }

    /** 原版的刪除確認；刪了重讀清單，回到 back。 */
    static void delete(Minecraft mc, LevelSummary s, java.util.function.Supplier<Screen> back) {
        mc.gui.setScreen(new net.minecraft.client.gui.screens.ConfirmScreen(yes -> {
            if (yes) {
                try (var access = mc.getLevelSource().createAccess(s.getLevelId())) {
                    access.deleteLevel();
                } catch (Exception e) {
                    net.minecraft.client.gui.components.toasts.SystemToast.onWorldDeleteFailure(mc, s.getLevelId());
                }
                if (s.getLevelId().equals(chosen)) chosen = null;
                load(mc);
            }
            mc.gui.setScreen(back.get());
        }, net.minecraft.network.chat.Component.translatable("selectWorld.deleteQuestion"),
                net.minecraft.network.chat.Component.translatable("selectWorld.deleteWarning", s.getLevelName()),
                net.minecraft.network.chat.Component.translatable("selectWorld.deleteButton"), net.minecraft.network.chat.CommonComponents.GUI_CANCEL));
    }

    /** 背景執行緒：讀 icon.png（64 × 64 才算）。 */
    private static void decodeIcon(LevelSummary s) {
        String id = s.getLevelId();
        if (ICONS.containsKey(id) || PENDING.containsKey(id)) return;
        Path p = s.getIcon();
        try {
            if (p != null && Files.isRegularFile(p)) {
                try (InputStream in = Files.newInputStream(p)) {
                    NativeImage img = NativeImage.read(in);
                    if (img.getWidth() == 64 && img.getHeight() == 64) PENDING.put(id, img);
                    else img.close();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 畫面執行緒、每幀一次：上傳最多 max 個讀好的圖示。 */
    static void uploadSome(Minecraft mc, int max) {
        if (PENDING.isEmpty()) return;
        for (var it = PENDING.entrySet().iterator(); it.hasNext() && max > 0; max--) {
            var e = it.next();
            it.remove();
            try {
                FaviconTexture t = ICONS.get(e.getKey());
                if (t == null) {
                    t = FaviconTexture.forWorld(mc.getTextureManager(), e.getKey());
                    ICONS.put(e.getKey(), t);
                }
                t.upload(e.getValue());
            } catch (Throwable ignored) {
            }
        }
    }

    /** 世界的圖示（上傳好的；還沒好或沒有 = null）。 */
    static Identifier icon(Minecraft mc, LevelSummary s) {
        FaviconTexture t = ICONS.get(s.getLevelId());
        return t == null ? null : t.textureLocation();
    }

    /** 開始玩（原版的流程：要備份、版本不同都會先問）；取消回到 back。 */
    static void play(Minecraft mc, LevelSummary s, Screen back) {
        chosen = s.getLevelId();
        mc.createWorldOpenFlows().openWorld(s.getLevelId(), () -> mc.gui.setScreen(back));
    }

    static String mode(LevelSummary s) {
        if (s.isHardcore()) return "極限";
        return switch (s.getGameMode()) {
            case CREATIVE -> "創造";
            case ADVENTURE -> "冒險";
            case SPECTATOR -> "旁觀";
            default -> "生存";
        };
    }

    static String version(LevelSummary s) {
        try {
            String v = s.getWorldVersionName().getString();
            return v.isEmpty() ? "版本不明" : v;
        } catch (Throwable t) {
            return "版本不明";
        }
    }

    static String ago(long millis) {
        if (millis <= 0L) return "沒玩過";
        long d = Math.max(0L, System.currentTimeMillis() - millis) / 1000L;
        if (d < 60) return "剛剛";
        if (d < 3600) return (d / 60) + " 分鐘前";
        if (d < 86400) return (d / 3600) + " 小時前";
        if (d < 86400L * 30) return (d / 86400) + " 天前";
        java.time.LocalDate day = java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault()).toLocalDate();
        return day.getYear() + " 年 " + day.getMonthValue() + " 月 " + day.getDayOfMonth() + " 日";
    }

    /** 「生存 · 26.3 · 3 小時前」。 */
    static String line(LevelSummary s) {
        return mode(s) + " · " + version(s) + " · " + ago(s.getLastPlayed());
    }
}
