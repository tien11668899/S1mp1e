package dev.s1mp1e.client;

import dev.s1mp1e.client.gui.SettingsShell;
import dev.s1mp1e.client.gui.VanillaSliderSkin;
import dev.s1mp1e.glass.hook.ItemFlightHook;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiControls;
import net.minecraft.client.gui.GuiCustomizeSkin;
import net.minecraft.client.gui.GuiLanguage;
import net.minecraft.client.gui.GuiOptions;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiScreenOptionsSounds;
import net.minecraft.client.gui.GuiScreenResourcePacks;
import net.minecraft.client.gui.GuiSnooper;
import net.minecraft.client.gui.GuiVideoSettings;
import net.minecraft.client.gui.ScreenChatOptions;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.client.gui.inventory.GuiInventory;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * 1.8.9 線的 DevShot 場景框架（照 mc1122 {@code DevShotScenes} 的做法）：一個小場景佇列，每個場景是「每幀跑一步、
 * 做完回傳 true」。{@link DevShot} 在 {@code title.png} 之後跑標題階段的佇列、在 {@code world.png} 之後跑世界階段的
 * 佇列，跑完就結束。要跑哪些場景由環境變數 {@code S1MP1E_SHOT_MODE}（逗號分隔）決定；沒設定時照舊跑原本固定的
 * DevShot 腳本（回歸基準）。全部只在 DevShot 啟用時才有作用，一般遊戲完全不碰。
 *
 * <p>模式：
 * <ul>
 *   <li>{@code gap}：物品飛行（PORT_DELTA_ITEM_FLIGHT）—— shift 快速移動要飛、同一幀拿起＋放下（Item Scroller 這類
 *       模組的做法）要飛、手拿起隔幾幀才放下不飛。log 用 {@code mark} 分段，每段之間的 {@code [ItemFlights] spawn}
 *       行數就是判定依據。</li>
 * </ul>
 *
 * <p>1.8.9 的差異：{@code PlayerControllerMP.windowClick} 的模式是整數（0 = 拿起、1 = shift 快速移動），空格是
 * {@code null}，玩家是 {@code mc.thePlayer}。
 */
final class DevShotScenes {

    private DevShotScenes() {}

    interface Scene { boolean step(Minecraft mc, int f); }

    /** {@code windowClick} 的模式（1.8.9 用整數，1.9+ 才有 ClickType）。 */
    private static final int PICKUP = 0, QUICK_MOVE = 1;

    private static final Deque<Scene> QUEUE = new ArrayDeque<Scene>();
    private static int frame;

    static String mode() {
        try {
            String m = System.getenv("S1MP1E_SHOT_MODE");
            return m == null ? "" : m.trim().toLowerCase();
        } catch (Throwable t) { return ""; }
    }

    static boolean has(String m) {
        for (String s : mode().split(",")) if (s.trim().equals(m)) return true;
        return false;
    }

    /** 跑佇列的一幀。佇列空了回傳 true。 */
    static boolean tick(Minecraft mc) {
        Scene s = QUEUE.peek();
        if (s == null) return true;
        boolean done;
        try { done = s.step(mc, frame++); }
        catch (Throwable t) { System.out.println("[S1mp1e][DevShot] scene failed: " + t); t.printStackTrace(); done = true; }
        if (done) { QUEUE.poll(); frame = 0; }
        return QUEUE.isEmpty();
    }

    // ============================================================================================
    //  佇列
    // ============================================================================================

    /** 標題階段（還沒有世界）。 */
    static void queueTitle() {
        if (has("trans")) {
            // tr9：建立世界 →「更多世界選項」（同一畫面內的內容切換淡化），再回標題
            final GuiScreen[] title = new GuiScreen[1];
            add(new Scene() { public boolean step(Minecraft mc, int f) {
                title[0] = mc.currentScreen;
                mc.displayGuiScreen(new net.minecraft.client.gui.GuiCreateWorld(title[0])); return true; } });
            wait(40);
            transition("tr9-createworld-more", new Act() { void run(Minecraft mc) {
                try {
                    java.lang.reflect.Method m = null;
                    for (String n : new String[]{"func_146316_a", "showMoreWorldOptions"}) {
                        try { m = net.minecraft.client.gui.GuiCreateWorld.class.getDeclaredMethod(n, boolean.class); break; }
                        catch (NoSuchMethodException ignored) {}
                    }
                    if (m != null) { m.setAccessible(true); m.invoke(mc.currentScreen, true); }
                } catch (Throwable t) { System.out.println("[S1mp1e][DevShot] more options: " + t); }
            } });
            add(new Scene() { public boolean step(Minecraft mc, int f) { mc.displayGuiScreen(title[0]); return true; } });
            wait(30);
        }
        if (has("settings")) {
            // 從標題畫面開的選項頁（背景是全景圖，不是世界）
            final GuiScreen[] title = new GuiScreen[1];
            add(new Scene() { public boolean step(Minecraft mc, int f) {
                title[0] = mc.currentScreen;
                mc.displayGuiScreen(new GuiOptions(title[0], mc.gameSettings));
                return true; } });
            wait(40);
            shot("st-title.png");
            add(new Scene() { public boolean step(Minecraft mc, int f) { mc.displayGuiScreen(title[0]); return true; } });
            wait(10);
        }
    }

    /** CS2 刀庫存（B 鍵）：刀分頁、手套分頁各拍一張，背後是即時的第一人稱刀預覽（mc189o 的 locker 場景）。 */
    private static void queueLocker() {
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            mc.displayGuiScreen(new dev.s1mp1e.client.gui.KnifeLockerScreen()); return true; } });
        wait(60);
        shot("locker-knife.png");
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            mc.displayGuiScreen(new dev.s1mp1e.client.gui.KnifeLockerScreen().gloves()); return true; } });
        wait(60);
        shot("locker-gloves.png");
        add(new Scene() { public boolean step(Minecraft mc, int f) { mc.displayGuiScreen(null); return true; } });
        wait(10);
    }

    /** 世界階段（world.png 之後，玩家已拿到固定的裝備）。 */
    static void queueWorld() {
        if (has("settings")) queueSettings();
        if (has("gap")) queueGap();
        if (has("hud")) queueHud();
        if (has("inv")) queueInv();
        if (has("load")) queueLoad();
        if (has("locker")) queueLocker();
        if (has("trans")) queueTrans();
        if (has("ag")) queueAg();
        if (has("p263")) queueP263();
        if (has("mmap")) queueMinimap();
        if (has("mblur")) queueMblur();
        if (has("cape") || has("card") || has("capecard")) {   // the glass cape and the target card (CapeCardShot)
            add(new Scene() { public boolean step(Minecraft mc, int f) {
                return CapeCardShot.step(mc, mode(), new java.io.File(System.getenv("S1MP1E_SHOT"))); } });
        }
        add(new Scene() { public boolean step(Minecraft mc, int f) { mc.displayGuiScreen(null); return true; } });
        wait(5);
    }

    /** GuiStats 目前顯示的清單（宣告型別剛好是 GuiSlot 的那個欄位 displaySlot）。 */
    private static net.minecraft.client.gui.GuiSlot statsSlot(GuiScreen s) {
        try {
            for (java.lang.reflect.Field fd : s.getClass().getDeclaredFields()) {
                if (fd.getType() != net.minecraft.client.gui.GuiSlot.class) continue;
                fd.setAccessible(true);
                Object v = fd.get(s);
                if (v != null) return (net.minecraft.client.gui.GuiSlot) v;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    // ---- ag：allglass 專用場景（#1/#25 Apple 捲軸、#4 選中膠囊、#15 F3 除錯卡、#17 經驗條）-------------
    private static void queueAg() {
        // #4 選中膠囊：世界選擇清單。loadLevelList 會把 selectedIndex 設成 -1，所以用反射呼叫清單的
        // elementClicked(0)（等同使用者點第一個世界：選中＋「進入所選的世界」等按鈕啟用）。
        open(new Factory() { GuiScreen make(Minecraft mc) {
            return new net.minecraft.client.gui.GuiSelectWorld(null); } });
        wait(20);
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            try {
                for (java.lang.reflect.Field fd : mc.currentScreen.getClass().getDeclaredFields()) {
                    if (!net.minecraft.client.gui.GuiSlot.class.isAssignableFrom(fd.getType())) continue;
                    fd.setAccessible(true);
                    Object list = fd.get(mc.currentScreen);
                    for (String n : new String[]{"elementClicked", "func_148144_a"}) {
                        try {
                            java.lang.reflect.Method m = net.minecraft.client.gui.GuiSlot.class.getDeclaredMethod(
                                    n, int.class, boolean.class, int.class, int.class);
                            m.setAccessible(true);
                            m.invoke(list, 0, false, 0, 0);
                            System.out.println("[S1mp1e][DevShot] ag-worldsel selected row 0");
                            break;
                        } catch (NoSuchMethodException ignored) {}
                    }
                }
            } catch (Throwable t) { System.out.println("[S1mp1e][DevShot] ag-worldsel select: " + t); }
            return true; } });
        wait(10);
        shot("ag-worldsel.png");
        // #1/#25 Apple 捲軸：統計（一般）清單很長、一定溢出。等伺服器送回統計後捲一點（捲動會讓捲軸淡入），再截。
        open(new Factory() { GuiScreen make(Minecraft mc) {
            return new net.minecraft.client.gui.achievement.GuiStats(null, mc.thePlayer.getStatFileWriter()); } });
        wait(60);
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            net.minecraft.client.gui.GuiSlot sl = mc.currentScreen == null ? null : statsSlot(mc.currentScreen);
            System.out.println("[S1mp1e][DevShot] ag-stats slot=" + sl + (sl == null ? "" : " max=" + sl.func_148135_f()));
            if (sl != null) sl.scrollBy(40);
            return true; } });
        wait(3);
        shot("ag-stats.png");
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            net.minecraft.client.gui.GuiSlot sl = mc.currentScreen == null ? null : statsSlot(mc.currentScreen);
            if (sl != null) sl.scrollBy(100000);   // 捲到底：捲軸兩端內縮（#25）
            return true; } });
        wait(3);
        shot("ag-stats-bottom.png");
        add(new Scene() { public boolean step(Minecraft mc, int f) { mc.displayGuiScreen(null); return true; } });
        wait(60);   // 讓關閉畫面的 220 ms 交叉淡化走完，F3 截圖才不會疊到統計畫面的殘影
        // #15 F3 除錯卡：打開除錯資訊（會載入並執行 GuiOverlayDebug，證明每行背景變成圓角玻璃帶）。
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            mc.displayGuiScreen(null);
            mc.gameSettings.showDebugInfo = true;
            return true; } });
        wait(12);
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            capture(mc, "ag-f3.png"); return true; } });
        wait(2);
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            mc.gameSettings.showDebugInfo = false; return true; } });
        wait(6);
        // #17 經驗條：DevShot 世界是創造模式（沒有經驗條），先由伺服器切生存，再給 5 級＋10 點經驗
        // （5 級的上限 17 → 填滿約 59%），伺服器會把經驗同步給 client。
        add(new Scene() { public boolean step(final Minecraft mc, int f) {
            onServer(mc, new Runnable() { public void run() { try {
                net.minecraft.entity.player.EntityPlayerMP p =
                        mc.getIntegratedServer().getConfigurationManager().playerEntityList.get(0);
                p.setGameType(net.minecraft.world.WorldSettings.GameType.SURVIVAL);
                p.addExperienceLevel(5);
                p.addExperience(10);
            } catch (Throwable t) { System.out.println("[S1mp1e][DevShot] ag xp: " + t); } } });
            return true; } });
        wait(40);
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            System.out.println(String.format("[S1mp1e][DevShot] ag-xp level=%d exp=%.3f survival=%s",
                    mc.thePlayer.experienceLevel, mc.thePlayer.experience, mc.playerController.gameIsSurvivalOrAdventure()));
            capture(mc, "ag-xp.png"); return true; } });
        wait(6);
        // #12 附魔台三列：client 端直接填 enchantLevels（3／10／25），放劍＋3 青金石；生存 5 級 → 第一列可用（玻璃膠囊）、
        // 後兩列經驗不足（淡 scrim）。
        open(new Factory() { GuiScreen make(Minecraft mc) {
            return new net.minecraft.client.gui.GuiEnchantment(mc.thePlayer.inventory, mc.theWorld,
                    new net.minecraft.tileentity.TileEntityEnchantmentTable()); } });
        wait(20);
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            GuiContainer gc = (GuiContainer) mc.currentScreen;
            net.minecraft.inventory.ContainerEnchantment ce = (net.minecraft.inventory.ContainerEnchantment) gc.inventorySlots;
            gc.inventorySlots.getSlot(0).putStack(new net.minecraft.item.ItemStack(net.minecraft.init.Items.diamond_sword));
            gc.inventorySlots.getSlot(1).putStack(new net.minecraft.item.ItemStack(net.minecraft.init.Items.dye, 3, 4));
            ce.enchantLevels[0] = 3; ce.enchantLevels[1] = 10; ce.enchantLevels[2] = 25;
            return true; } });
        wait(10);
        shot("ag-enchant.png");
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            GuiContainer gc = (GuiContainer) mc.currentScreen;
            gc.inventorySlots.getSlot(0).putStack(null);
            gc.inventorySlots.getSlot(1).putStack(null);
            mc.displayGuiScreen(null); return true; } });
        wait(10);
    }

    // ---- settings：設定頁外殼（第 1 組＋滑桿／數值滾動 delta）-----------------------------------------

    private static void queueSettings() {
        open(new Factory() { GuiScreen make(Minecraft mc) { return new GuiOptions(null, mc.gameSettings); } });
        wait(40); shot("st-main.png");
        // 側邊欄懸停（虛擬指標放在「視訊設定」那一項上）
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            SettingsShell.devX = 60; SettingsShell.devY = 47 + 4 + 3 * 18 + 9; return true; } });
        wait(14); shot("st-main-hover.png");
        clearPointer();
        // 主頁的視野滑桿拖曳（st-drag 連拍）和放開後的回彈（st-drag-end）
        dragSlider("st-drag");
        // 切換分類：一般 → 音樂與音效，透過外殼真的點側邊欄
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            SettingsShell.mouseClicked(mc.currentScreen, 60, 47 + 4 + 2 * 18 + 9, 0); return true; } });
        burst("st-to-sound", 10);
        wait(30); shot("st-sound.png");
        page(new Factory() { GuiScreen make(Minecraft mc) { return new GuiVideoSettings(null, mc.gameSettings); } }, "st-video.png");
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            SettingsShell.devScroll(mc.currentScreen, 9999f); return true; } });
        wait(20); shot("st-video-scrolled.png");
        // 開關切換連拍（外殼真的點第一個開／關列），再切回來
        clickRow("switch", "st-switch", 10, true);
        // 循環列的數值滾動連拍（例如粒子：全部 → 減少 → 最少 → 全部）；慢動作 0.25 倍，靜態截圖才看得到
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            dev.s1mp1e.glass.render.TypingAnim.timeScale = 0.25f; return true; } });
        clickRow("cycle", "st-roll", 12, false);
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            dev.s1mp1e.glass.render.TypingAnim.timeScale = 1f; return true; } });
        // 下緣有一列被切一半時，點「完成」必須點到完成，不是那一列
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            GuiScreen s = mc.currentScreen;
            straddleDone = SettingsShell.devStraddle(s);
            straddleScreen = s;
            return true; } });
        wait(6); shot("st-straddle.png");
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            if (straddleDone != null) SettingsShell.mouseClicked(straddleScreen, straddleDone[0], straddleDone[1], 0);
            return true; } });
        wait(4);
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            boolean ok = mc.currentScreen != straddleScreen;
            System.out.println("[S1mp1e][DevShot] Done-over-half-clipped-row click: " + (ok ? "PASS" : "FAIL")
                    + " (screen now " + (mc.currentScreen == null ? "null" : mc.currentScreen.getClass().getSimpleName()) + ")");
            return true; } });
        page(new Factory() { GuiScreen make(Minecraft mc) { return new GuiControls(null, mc.gameSettings); } }, "st-controls.png");
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            SettingsShell.devScroll(mc.currentScreen, 9999f); return true; } });
        wait(20); shot("st-controls-scrolled.png");
        page(new Factory() { GuiScreen make(Minecraft mc) {
            return new GuiLanguage(null, mc.gameSettings, mc.getLanguageManager()); } }, "st-language.png");
        page(new Factory() { GuiScreen make(Minecraft mc) { return new ScreenChatOptions(null, mc.gameSettings); } }, "st-chat.png");
        page(new Factory() { GuiScreen make(Minecraft mc) { return new GuiCustomizeSkin(null); } }, "st-skin.png");
        page(new Factory() { GuiScreen make(Minecraft mc) { return new GuiScreenResourcePacks(null); } }, "st-respack.png");
        page(new Factory() { GuiScreen make(Minecraft mc) { return new GuiSnooper(null, mc.gameSettings); } }, "st-snooper.png");
        // 小視窗（854x480）——一頁
        add(new Scene() { public boolean step(Minecraft mc, int f) { DevShot.shotW = 854; DevShot.shotH = 480; return true; } });
        page(new Factory() { GuiScreen make(Minecraft mc) { return new GuiVideoSettings(null, mc.gameSettings); } }, "st-small.png");
        add(new Scene() { public boolean step(Minecraft mc, int f) { DevShot.shotW = 1280; DevShot.shotH = 720; return true; } });
        wait(20);
    }

    private static GuiScreen straddleScreen;
    private static int[] straddleDone;

    /** 拖曳目前頁面的第一個滑桿：按在藥丸上、往右拉再回來、放開（連拍）。中途強制一次 re-init。 */
    private static void dragSlider(final String tag) {
        final int[][] geo = new int[1][];
        final float[] fov = new float[1];
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            fov[0] = mc.gameSettings.fovSetting;
            geo[0] = SettingsShell.devRow(mc.currentScreen, "slider");
            return true; } });
        wait(4);
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            int[] g = geo[0];
            if (g == null) { System.out.println("[S1mp1e][DevShot] no slider row for " + tag); return true; }
            SettingsShell.devX = g[0]; SettingsShell.devY = g[1];
            VanillaSliderSkin.devMouseDown = true;
            SettingsShell.mouseClicked(mc.currentScreen, g[0], g[1], 0);
            return true; } });
        // 14 幀：指標往右滑過軌道的 60%
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            int[] g = geo[0];
            if (g == null) return true;
            float span = (g[3] - g[2]) * 0.6f;
            SettingsShell.devX = g[0] + span * Math.min(1f, (f + 1) / 12f);
            if (f == 6) {
                // 拖曳途中視窗大小改變會重跑 initGui（換新 widget、重建 FBO），拖曳必須接續、數值連續。
                // 那一幀的 buffer 是剛重建的，所以不截。
                mc.resize(mc.displayWidth, mc.displayHeight);
                System.out.println("[S1mp1e][DevShot] " + tag + " forced re-init (resize) mid-drag at f06");
            } else {
                capture(mc, String.format("%s-%02d.png", tag, f));
            }
            System.out.println(String.format("[S1mp1e][DevShot] %s f%02d fov=%.1f", tag, f, mc.gameSettings.fovSetting));
            return f >= 13; } });
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            VanillaSliderSkin.devMouseDown = false; return true; } });
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            capture(mc, String.format("%s-end-%02d.png", tag, f));
            return f >= 9; } });
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            mc.gameSettings.fovSetting = fov[0];   // 把使用者的視野設回去
            clearPointerNow();
            return true; } });
        wait(6);
    }

    /** 透過外殼點某一種列的第一列並連拍；之後再點回原本的值。 */
    private static void clickRow(final String kind, final String tag, final int n, final boolean twoState) {
        final int[][] geo = new int[1][];
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            geo[0] = SettingsShell.devRow(mc.currentScreen, kind); return true; } });
        wait(6);
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            if (geo[0] != null) SettingsShell.mouseClicked(mc.currentScreen, geo[0][0], geo[0][1], 0);
            else System.out.println("[S1mp1e][DevShot] no " + kind + " row for " + tag);
            return true; } });
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            capture(mc, String.format("%s-%02d.png", tag, f));
            return f >= n - 1; } });
        // 還原：開關點回一次；循環列繞一圈回到原值（三態選項）
        final int restores = twoState ? 1 : 2;
        for (int i = 0; i < restores; i++) {
            add(new Scene() { public boolean step(Minecraft mc, int f) {
                if (geo[0] != null) SettingsShell.mouseClicked(mc.currentScreen, geo[0][0], geo[0][1], 0);
                return true; } });
            wait(4);
        }
    }

    // ---- mblur：動態模糊 ---------------------------------------------------------------------------------

    /**
     * {@code mblur}（mc263 {@code stepMblur} 的移植）：MotionBlur off / on while the camera turns, settle, teleport, cost.
     * Shots: still / turning with the blur off, turning at strength 0.5 and 0.9 (the HUD must stay sharp), still again at
     * 0.9 (must match the still-off shot: no trail left behind), and two frames after a 40-block teleport (no smear).
     * Then the cost: mean frame time while turning, blur off vs on, with the frame cap and vsync lifted (both restored).
     * The module's own on / strength are put back at the end. Log: {@code [DevShot] mblur ...}.
     */
    private static void queueMblur() {
        add(new Scene() {
            int stage, count, oldFps;
            long t0, lastNs, sumNs;
            float yaw;
            double offMs, oldStrength;
            boolean oldVsync, wasOn;

            public boolean step(final Minecraft mc, int f) {
                Module m = ModuleManager.byName("MotionBlur");
                Setting strength = m == null ? null : m.setting("Blur strength");
                if (mc.thePlayer == null || m == null || strength == null) {
                    System.out.println("[S1mp1e][DevShot] mblur: no MotionBlur module");
                    return true;
                }
                if (mc.currentScreen != null) mc.displayGuiScreen(null);
                long now = System.nanoTime();
                if (f == 0) {
                    t0 = now;
                    yaw = 0f;
                    wasOn = m.enabled;
                    oldStrength = strength.doubleValue;
                    mc.gameSettings.pauseOnLostFocus = false;
                    m.setEnabled(false);
                    strength.doubleValue = 0.5D;
                    mc.thePlayer.rotationYaw = 0f;
                    mc.thePlayer.prevRotationYaw = 0f;
                    mc.thePlayer.rotationPitch = 10f;
                    mc.thePlayer.prevRotationPitch = 10f;
                    onServer(mc, new Runnable() { public void run() { try {
                        mc.getIntegratedServer().getConfigurationManager().playerEntityList.get(0)
                          .setGameType(net.minecraft.world.WorldSettings.GameType.CREATIVE);
                        mc.getIntegratedServer().worldServers[0].setWorldTime(6000L);
                    } catch (Throwable t) { System.out.println("[S1mp1e][DevShot] mblur setup: " + t); } } });
                    return false;
                }
                boolean turning = stage == 1 || stage == 2 || stage == 3 || stage == 6 || stage == 7;
                if (turning) {
                    yaw += 4f;   // per frame: a fast flick at any frame rate
                    mc.thePlayer.rotationYaw = yaw;
                    mc.thePlayer.prevRotationYaw = yaw;
                }
                if (stage == 6 || stage == 7) {   // cost: frame time after a 0.5 s warm-up
                    if (now - t0 > 500_000_000L && lastNs != 0L) { sumNs += now - lastNs; count++; }
                    lastNs = now;
                }
                double secs = (now - t0) / 1e9;
                switch (stage) {
                    case 0: if (secs > 3.0) { capture(mc, "mb-01-still-off.png"); next(now, 1); } break;
                    case 1: if (secs > 0.5) { capture(mc, "mb-02-turn-off.png"); next(now, 2); m.setEnabled(true); } break;
                    case 2: if (secs > 0.5) { capture(mc, "mb-03-turn-on-50.png"); next(now, 3); strength.doubleValue = 0.9D; } break;
                    case 3: if (secs > 0.5) { capture(mc, "mb-04-turn-on-90.png"); next(now, 4); } break;
                    case 4: if (secs > 1.5) {
                        capture(mc, "mb-05-still-on-90.png");
                        next(now, 5);
                        onServer(mc, new Runnable() { public void run() { try {
                            net.minecraft.entity.player.EntityPlayerMP sp =
                                    mc.getIntegratedServer().getConfigurationManager().playerEntityList.get(0);
                            sp.playerNetServerHandler.setPlayerLocation(sp.posX + 40.0, sp.posY, sp.posZ, sp.rotationYaw, sp.rotationPitch);
                        } catch (Throwable t) { System.out.println("[S1mp1e][DevShot] mblur teleport: " + t); } } });
                    } break;
                    case 5: if (secs > 0.12) {
                        capture(mc, "mb-06-after-teleport.png");
                        next(now, 6);
                        strength.doubleValue = 0.5D;
                        m.setEnabled(false);
                        oldFps = mc.gameSettings.limitFramerate;
                        oldVsync = mc.gameSettings.enableVsync;
                        mc.gameSettings.limitFramerate = 260;   // 260 = unlimited
                        mc.gameSettings.enableVsync = false;
                        try { org.lwjgl.opengl.Display.setVSyncEnabled(false); } catch (Throwable ignored) {}
                    } break;
                    case 6: if (secs > 3.5) {
                        offMs = count == 0 ? 0.0 : sumNs / 1e6 / count;
                        next(now, 7);
                        m.setEnabled(true);
                    } break;
                    case 7: if (secs > 3.5) {
                        double onMs = count == 0 ? 0.0 : sumNs / 1e6 / count;
                        System.out.println(String.format(java.util.Locale.ROOT,
                                "[S1mp1e][DevShot] mblur frame ms off=%.3f on=%.3f (fps %.0f -> %.0f, cost %.3f ms; focused=%b)",
                                offMs, onMs, offMs > 0 ? 1000.0 / offMs : 0.0, onMs > 0 ? 1000.0 / onMs : 0.0, onMs - offMs,
                                org.lwjgl.opengl.Display.isActive()));
                        m.setEnabled(false);
                        mc.gameSettings.limitFramerate = oldFps;
                        mc.gameSettings.enableVsync = oldVsync;
                        try { org.lwjgl.opengl.Display.setVSyncEnabled(oldVsync); } catch (Throwable ignored) {}
                        strength.doubleValue = oldStrength;
                        m.setEnabled(wasOn);
                        next(now, 8);
                    } break;
                    default: return secs > 0.5;
                }
                return false;
            }

            private void next(long now, int s) { stage = s; t0 = now; lastNs = 0L; sumNs = 0L; count = 0; }
        });
    }

    // ---- trans：畫面切換交叉淡化 -------------------------------------------------------------------

    abstract static class Act { abstract void run(Minecraft mc); }

    /** 先拍 {tag}-pre.png，做動作，再連拍 9 幀，每幀把淡化 alpha 寫進 log。 */
    private static void transition(final String tag, final Act act) {
        shot(tag + "-pre.png");
        add(new Scene() { public boolean step(Minecraft mc, int f) { act.run(mc); return true; } });
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            capture(mc, String.format("%s-%02d.png", tag, f));
            System.out.println(String.format("[S1mp1e][DevShot] %s f%02d dissolveAlpha=%.3f t=%d", tag, f,
                    dev.s1mp1e.glass.render.ScreenDissolve.lastAlpha, System.nanoTime() / 1000000L));
            return f >= 8; } });
        wait(20);
    }

    private static void queueTrans() {
        final GuiScreen[] keep = new GuiScreen[3];
        wait(20);
        transition("tr0-game-pause", new Act() { void run(Minecraft mc) {
            keep[0] = new net.minecraft.client.gui.GuiIngameMenu(); mc.displayGuiScreen(keep[0]); } });
        transition("tr1-pause-options", new Act() { void run(Minecraft mc) {
            keep[1] = new net.minecraft.client.gui.GuiOptions(keep[0], mc.gameSettings); mc.displayGuiScreen(keep[1]); } });
        transition("tr2-options-video", new Act() { void run(Minecraft mc) {
            keep[2] = new net.minecraft.client.gui.GuiVideoSettings(keep[1], mc.gameSettings); mc.displayGuiScreen(keep[2]); } });
        transition("tr3-video-back", new Act() { void run(Minecraft mc) { mc.displayGuiScreen(keep[1]); } });
        transition("tr4-options-game", new Act() { void run(Minecraft mc) { mc.displayGuiScreen(null); } });
        transition("tr5-game-config", new Act() { void run(Minecraft mc) {
            mc.displayGuiScreen(new dev.s1mp1e.client.gui.S1mp1eConfigScreen()); } });
        transition("tr6-config-game", new Act() { void run(Minecraft mc) { mc.displayGuiScreen(null); } });
        // tr7：創造模式分類切換（要先切成創造模式；伺服器狀態只能在伺服器執行緒上改）
        add(new Scene() { public boolean step(final Minecraft mc, int f) {
            onServer(mc, new Runnable() { public void run() { try {
                net.minecraft.server.MinecraftServer srv = mc.getIntegratedServer();
                if (srv != null && !srv.getConfigurationManager().playerEntityList.isEmpty())
                    srv.getConfigurationManager().playerEntityList.get(0)
                       .setGameType(net.minecraft.world.WorldSettings.GameType.CREATIVE);
            } catch (Throwable t) { System.out.println("[S1mp1e][DevShot] creative: " + t); } } });
            return true; } });
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            return (mc.playerController != null && mc.playerController.isInCreativeMode()) || f > 200; } });
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            mc.displayGuiScreen(new net.minecraft.client.gui.inventory.GuiContainerCreative(mc.thePlayer)); return true; } });
        wait(30);
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            selectCreative(mc, net.minecraft.creativetab.CreativeTabs.tabBlock); return true; } });
        wait(30);
        transition("tr7-creative-tab", new Act() { void run(Minecraft mc) {
            selectCreative(mc, net.minecraft.creativetab.CreativeTabs.tabCombat); } });
        add(new Scene() { public boolean step(Minecraft mc, int f) { mc.displayGuiScreen(null); return true; } });
        wait(10);
    }

    private static void selectCreative(Minecraft mc, net.minecraft.creativetab.CreativeTabs tab) {
        try {
            if (!(mc.currentScreen instanceof net.minecraft.client.gui.inventory.GuiContainerCreative)) return;
            java.lang.reflect.Method m = null;
            for (String n : new String[]{"func_147050_b", "setCurrentCreativeTab"}) {
                try { m = net.minecraft.client.gui.inventory.GuiContainerCreative.class.getDeclaredMethod(n,
                        net.minecraft.creativetab.CreativeTabs.class); break; }
                catch (NoSuchMethodException ignored) {}
            }
            if (m != null) { m.setAccessible(true); m.invoke(mc.currentScreen, tab); }
        } catch (Throwable t) { System.out.println("[S1mp1e][DevShot] select tab: " + t); }
    }

    /** 在整合伺服器的執行緒上跑（從 render 執行緒碰伺服器狀態會跟伺服器 tick 搶）。 */
    private static void onServer(Minecraft mc, Runnable r) {
        net.minecraft.server.MinecraftServer srv = mc.getIntegratedServer();
        if (srv != null) srv.addScheduledTask(r);
    }

    // ---- gap：物品飛行 ----------------------------------------------------------------------------

    private static void queueGap() {
        // 飛行只有 180 ms，而每張截圖（寫 PNG）就要上百毫秒，原速連拍只會拍到起點和終點。
        // 驗證期間把時間放慢到 0.12 倍（飛行約 1.5 秒），連拍才看得到中途的弧線。
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            ItemFlightHook.debugLog = true;
            ItemFlightHook.timeScale = 0.12F;
            mc.displayGuiScreen(new GuiInventory(mc.thePlayer)); return true; } });
        wait(30);
        // gp-flight：shift 點熱鍵列第一格（劍）→ 應該生成一次飛行
        mark("gp-flight");
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            click(mc, 36, 0, QUICK_MOVE); return true; } });
        burst("gp-flight", 10);
        wait(60);
        // gp-autoflight：同一幀「拿起有東西的格子＋放進空格子」（模組代替玩家搬）→ 應該生成一次飛行
        mark("gp-autoflight");
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            int from = filledSlot(mc), to = emptySlot(mc, from);
            click(mc, from, 0, PICKUP);
            click(mc, to, 0, PICKUP);
            return true; } });
        burst("gp-autoflight", 10);
        wait(60);
        // gp-noflight：拿起，隔約 300 ms（分開的幀，像用手），再放下 → 不該生成飛行
        mark("gp-noflight");
        final int[] pair = new int[2];
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            pair[0] = filledSlot(mc); pair[1] = emptySlot(mc, pair[0]);
            click(mc, pair[0], 0, PICKUP); return true; } });
        wait(18);
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            click(mc, pair[1], 0, PICKUP); return true; } });
        shot("gp-noflight.png");
        wait(10);
        mark("gp-end");
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            ItemFlightHook.debugLog = false;
            ItemFlightHook.timeScale = 1.0F;
            mc.displayGuiScreen(null); return true; } });
        wait(8);

        // ---- 第 8 組：容器（ContainerExtras 的進度零件在玻璃上不能是灰色方塊）＋各種容器的回歸 ----
        container("cn-chest", new Factory() { GuiScreen make(Minecraft mc) {
            net.minecraft.inventory.InventoryBasic inv = new net.minecraft.inventory.InventoryBasic("Chest", false, 27);
            inv.setInventorySlotContents(0, new net.minecraft.item.ItemStack(net.minecraft.init.Items.apple, 5));
            inv.setInventorySlotContents(13, new net.minecraft.item.ItemStack(net.minecraft.init.Blocks.glass, 32));
            return new net.minecraft.client.gui.inventory.GuiChest(mc.thePlayer.inventory, inv); } });
        // 玻璃上的進度零件：伺服器端真的在燒的熔爐、真的在釀的釀造台（打開後進度由伺服器同步），每 0.9 秒拍一張
        liveContainer("cn-furnace-lit", 0, 8);
        liveContainer("cn-brewing-live", 1, 7);
        // 鐵砧的紅叉：放一組不能合成的東西（劍＋石頭）
        open(new Factory() { GuiScreen make(Minecraft mc) {
            return new net.minecraft.client.gui.GuiRepair(mc.thePlayer.inventory, mc.theWorld); } });
        wait(20);
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            GuiContainer gc = (GuiContainer) mc.currentScreen;
            gc.inventorySlots.getSlot(0).putStack(new net.minecraft.item.ItemStack(net.minecraft.init.Items.diamond_sword));
            gc.inventorySlots.getSlot(1).putStack(new net.minecraft.item.ItemStack(net.minecraft.init.Blocks.stone, 3));
            return true; } });
        wait(20);
        shot("cn-anvil-cross.png");
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            GuiContainer gc = (GuiContainer) mc.currentScreen;
            gc.inventorySlots.getSlot(0).putStack(null);
            gc.inventorySlots.getSlot(1).putStack(null);
            mc.displayGuiScreen(null); return true; } });
        wait(8);
        container("cn-enchanting", new Factory() { GuiScreen make(Minecraft mc) {
            return new net.minecraft.client.gui.GuiEnchantment(mc.thePlayer.inventory, mc.theWorld,
                    new net.minecraft.tileentity.TileEntityEnchantmentTable()); } });
        container("cn-beacon", new Factory() { GuiScreen make(Minecraft mc) {
            return new net.minecraft.client.gui.inventory.GuiBeacon(mc.thePlayer.inventory,
                    new net.minecraft.tileentity.TileEntityBeacon()); } });
        container("cn-crafting", new Factory() { GuiScreen make(Minecraft mc) {
            return new net.minecraft.client.gui.inventory.GuiCrafting(mc.thePlayer.inventory, mc.theWorld); } });
        container("cn-merchant", new Factory() { GuiScreen make(Minecraft mc) {
            net.minecraft.entity.IMerchant m = new net.minecraft.entity.NpcMerchant(mc.thePlayer,
                    new net.minecraft.util.ChatComponentText("Villager"));
            net.minecraft.village.MerchantRecipeList list = new net.minecraft.village.MerchantRecipeList();
            list.add(new net.minecraft.village.MerchantRecipe(new net.minecraft.item.ItemStack(net.minecraft.init.Items.emerald, 3),
                    new net.minecraft.item.ItemStack(net.minecraft.init.Items.bread, 6)));
            m.setRecipes(list);
            return new net.minecraft.client.gui.GuiMerchant(mc.thePlayer.inventory, m, mc.theWorld); } });

        // ---- 第 6 組：文字框打字（聊天輸入框）----
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            mc.displayGuiScreen(new net.minecraft.client.gui.GuiChat()); return true; } });
        wait(30);
        shot("gp-type-pre.png");
        final String typed = "S1mp1e 玻璃 gg";
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            net.minecraft.client.gui.GuiTextField tf = chatField(mc);
            if (tf != null && f % 2 == 0 && f / 2 < typed.length()) tf.writeText(String.valueOf(typed.charAt(f / 2)));
            capture(mc, String.format("gp-type-%02d.png", f));
            return f >= typed.length() * 2 + 10; } });
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            net.minecraft.client.gui.GuiTextField tf = chatField(mc);
            if (tf != null && f % 3 == 0 && f / 3 < 3) tf.deleteFromCursor(-1);
            capture(mc, String.format("gp-backspace-%02d.png", f));
            return f >= 14; } });
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            net.minecraft.client.gui.GuiTextField tf = chatField(mc);
            if (tf != null) tf.setText("");
            mc.displayGuiScreen(null); return true; } });
        wait(10);

        // ---- 第 6 組：原版 GuiSlot 清單的滾輪平滑捲動（一般統計清單）----
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            mc.displayGuiScreen(new net.minecraft.client.gui.achievement.GuiStats(null, mc.thePlayer.getStatFileWriter()));
            return true; } });
        wait(80);                          // 統計資料要跟整合伺服器來回一次
        shot("gp-list-pre.png");
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            net.minecraft.client.gui.GuiSlot l = statsList(mc);
            if (l != null) dev.s1mp1e.glass.hook.ListMotionHook.devNotches(l, 6);
            else System.out.println("[S1mp1e][DevShot] no stats list");
            return true; } });
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            net.minecraft.client.gui.GuiSlot l = statsList(mc);
            capture(mc, String.format("gp-list-%02d.png", f));
            System.out.println(String.format("[S1mp1e][DevShot] gp-list f%02d amount=%d gliding=%s", f,
                    l == null ? -1 : l.getAmountScrolled(), l != null && dev.s1mp1e.glass.hook.ListMotionHook.gliding(l)));
            return f >= 11; } });
        add(new Scene() { public boolean step(Minecraft mc, int f) { mc.displayGuiScreen(null); return true; } });
        wait(10);
    }

    private static void container(String name, Factory fac) {
        open(fac);
        wait(40);
        shot(name + ".png");
        add(new Scene() { public boolean step(Minecraft mc, int f) { mc.displayGuiScreen(null); return true; } });
        wait(8);
    }

    /**
     * kind 0：熔爐，放鐵礦＋煤；kind 1：釀造台，放 3 瓶水＋地獄疙瘩（1.8.9 的釀造台沒有燃料格）。
     * 在伺服器執行緒上放在玩家東邊 3 格、填好、替玩家打開（客戶端從伺服器拿到容器和它的進度欄位）。
     * 每 0.9 秒拍一張，共 {@code n} 張，之後把方塊移除。
     */
    private static void liveContainer(final String tag, final int kind, final int n) {
        final net.minecraft.util.BlockPos[] at = new net.minecraft.util.BlockPos[1];
        add(new Scene() { public boolean step(final Minecraft mc, int f) {
            onServer(mc, new Runnable() { public void run() { try {
                net.minecraft.server.MinecraftServer srv = mc.getIntegratedServer();
                net.minecraft.entity.player.EntityPlayerMP sp = srv.getConfigurationManager().playerEntityList.get(0);
                net.minecraft.world.WorldServer w = srv.worldServers[0];
                net.minecraft.util.BlockPos pos = sp.getPosition().add(3, 0, 0);
                at[0] = pos;
                if (kind == 0) {
                    w.setBlockState(pos, net.minecraft.init.Blocks.furnace.getDefaultState());
                    net.minecraft.tileentity.TileEntityFurnace te = (net.minecraft.tileentity.TileEntityFurnace) w.getTileEntity(pos);
                    te.setInventorySlotContents(0, new net.minecraft.item.ItemStack(net.minecraft.init.Blocks.iron_ore, 8));
                    te.setInventorySlotContents(1, new net.minecraft.item.ItemStack(net.minecraft.init.Items.coal, 8));
                    sp.displayGUIChest(te);
                } else {
                    w.setBlockState(pos, net.minecraft.init.Blocks.brewing_stand.getDefaultState());
                    net.minecraft.tileentity.TileEntityBrewingStand te = (net.minecraft.tileentity.TileEntityBrewingStand) w.getTileEntity(pos);
                    for (int i = 0; i < 3; i++) te.setInventorySlotContents(i,
                            new net.minecraft.item.ItemStack(net.minecraft.init.Items.potionitem, 1, 0));   // 水瓶
                    te.setInventorySlotContents(3, new net.minecraft.item.ItemStack(net.minecraft.init.Items.nether_wart));
                    sp.displayGUIChest(te);
                }
            } catch (Throwable t) { System.out.println("[S1mp1e][DevShot] " + tag + ": " + t); } } });
            return true; } });
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            return mc.currentScreen instanceof GuiContainer || f > 300; } });
        final long[] t0 = new long[1];
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            long now = System.currentTimeMillis();
            if (f == 0) t0[0] = now;
            int k = (int) ((now - t0[0]) / 900L);
            if (k >= n) return true;
            String name = String.format("%s-%02d.png", tag, k);
            if (!new java.io.File(System.getenv("S1MP1E_SHOT"), name).exists()) {
                capture(mc, name);
                System.out.println("[S1mp1e][DevShot] " + tag + " shot " + k + " at " + (now - t0[0]) + " ms, keyed rebinds="
                        + dev.s1mp1e.glass.render.ContainerExtras.rebinds);
            }
            return false; } });
        add(new Scene() { public boolean step(final Minecraft mc, int f) {
            mc.displayGuiScreen(null);
            onServer(mc, new Runnable() { public void run() { try {
                if (at[0] != null) {
                    net.minecraft.world.WorldServer w = mc.getIntegratedServer().worldServers[0];
                    net.minecraft.tileentity.TileEntity te = w.getTileEntity(at[0]);
                    if (te instanceof net.minecraft.inventory.IInventory) ((net.minecraft.inventory.IInventory) te).clear();
                    w.setBlockToAir(at[0]);
                }
            } catch (Throwable ignored) {} } });
            return true; } });
        wait(10);
    }

    private static net.minecraft.client.gui.GuiTextField chatField(Minecraft mc) {
        if (!(mc.currentScreen instanceof net.minecraft.client.gui.GuiChat)) return null;
        for (String n : new String[]{"field_146415_a", "inputField"}) {
            try {
                java.lang.reflect.Field fl = net.minecraft.client.gui.GuiChat.class.getDeclaredField(n);
                fl.setAccessible(true);
                return (net.minecraft.client.gui.GuiTextField) fl.get(mc.currentScreen);
            } catch (Throwable ignored) {}
        }
        return null;
    }

    /** 統計畫面目前顯示的 GuiSlot（displaySlot），沒有就 null。 */
    private static net.minecraft.client.gui.GuiSlot statsList(Minecraft mc) {
        if (!(mc.currentScreen instanceof net.minecraft.client.gui.achievement.GuiStats)) return null;
        for (String n : new String[]{"field_146545_u", "displaySlot"}) {
            try {
                java.lang.reflect.Field fl = net.minecraft.client.gui.achievement.GuiStats.class.getDeclaredField(n);
                fl.setAccessible(true);
                Object v = fl.get(mc.currentScreen);
                if (v instanceof net.minecraft.client.gui.GuiSlot) return (net.minecraft.client.gui.GuiSlot) v;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    // ---- load：第 10 組載入卡＋液態載入動畫 ------------------------------------------------------------

    private static GuiScreen connecting;
    private static net.minecraft.client.gui.GuiScreenWorking working;

    private static java.lang.reflect.Field declared(Class<?> c, String srg, String mcp) {
        for (String n : new String[]{srg, mcp}) {
            try { java.lang.reflect.Field f = c.getDeclaredField(n); f.setAccessible(true); return f; }
            catch (NoSuchFieldException ignored) {}
        }
        return null;
    }

    private static void queueLoad() {
        // GuiConnecting 的建構子會卸載世界並開始連線，所以「不跑建構子」直接配置一個實例（networkManager 留 null →
        // 顯示「正在連線到伺服器…」）；只畫，不讓它 tick 去真的連線。
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            try {
                java.lang.reflect.Field uf = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
                uf.setAccessible(true);
                sun.misc.Unsafe u = (sun.misc.Unsafe) uf.get(null);
                GuiScreen g = (GuiScreen) u.allocateInstance(net.minecraft.client.multiplayer.GuiConnecting.class);
                // 建構子本來會設好、GuiScreen 需要的欄位
                java.lang.reflect.Field bl = declared(GuiScreen.class, "field_146292_n", "buttonList");
                if (bl != null) bl.set(g, new java.util.ArrayList<Object>());
                java.lang.reflect.Field ll = declared(GuiScreen.class, "field_146293_o", "labelList");
                if (ll != null) ll.set(g, new java.util.ArrayList<Object>());
                connecting = g;
                mc.displayGuiScreen(g);
            } catch (Throwable t) { System.out.println("[S1mp1e][DevShot] connecting: " + t); }
            return true; } });
        wait(40);
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            capture(mc, String.format("ld-connect-%02d.png", f)); return f >= 5; } });
        add(new Scene() { public boolean step(Minecraft mc, int f) { mc.displayGuiScreen(null); connecting = null; return true; } });
        wait(10);
        open(new Factory() { GuiScreen make(Minecraft mc) {
            return new net.minecraft.client.gui.GuiDownloadTerrain(mc.getNetHandler()); } });
        wait(40);
        shot("ld-terrain.png");
        add(new Scene() { public boolean step(Minecraft mc, int f) { mc.displayGuiScreen(null); return true; } });
        wait(10);
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            net.minecraft.client.gui.GuiScreenWorking w = new net.minecraft.client.gui.GuiScreenWorking();
            w.resetProgressAndMessage("Optimizing world");
            w.displayLoadingString("Converting chunks");
            w.setLoadingProgress(0);
            working = w;
            mc.displayGuiScreen(w); return true; } });
        wait(40);
        shot("ld-working-indeterminate.png");
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            if (working != null) working.setLoadingProgress(42);
            return true; } });
        wait(40);
        shot("ld-working-42.png");
        add(new Scene() { public boolean step(Minecraft mc, int f) { mc.displayGuiScreen(null); working = null; return true; } });
        wait(10);
    }

    // ---- inv：使用者回報的背包問題（2026-10-04）---------------------------------------------------------
    //  1. 創造背包滑桿按住拖曳時要「變大」、不能是藍色（和設定頁的滑桿一樣）
    //  4. 創造分類 pill 要是正方形、圖示置中（26.2／1.21.1 的算法）
    //  5. 背包玻璃要折射「沒變暗的世界」（26.2 的做法），不再發暗

    private static java.lang.reflect.Field creativeField(String srg, String mcp) {
        for (String n : new String[]{srg, mcp}) {
            try {
                java.lang.reflect.Field f = net.minecraft.client.gui.inventory.GuiContainerCreative.class.getDeclaredField(n);
                f.setAccessible(true);
                return f;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static void queueInv() {
        add(new Scene() { public boolean step(Minecraft mc, int f) { mc.displayGuiScreen(null); return true; } });
        wait(10);
        // 問題 5：生存背包（和修改前的 inventory.png 比亮度）
        open(new Factory() { GuiScreen make(Minecraft mc) { return new GuiInventory(mc.thePlayer); } });
        wait(40);
        shot("iv-inventory.png");
        add(new Scene() { public boolean step(Minecraft mc, int f) { mc.displayGuiScreen(null); return true; } });
        wait(8);
        // 問題 4：創造背包分類列
        add(new Scene() { public boolean step(final Minecraft mc, int f) {
            onServer(mc, new Runnable() { public void run() { try {
                mc.getIntegratedServer().getConfigurationManager().playerEntityList.get(0)
                  .setGameType(net.minecraft.world.WorldSettings.GameType.CREATIVE);
            } catch (Throwable t) { System.out.println("[S1mp1e][DevShot] creative: " + t); } } });
            return true; } });
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            return (mc.playerController != null && mc.playerController.isInCreativeMode()) || f > 200; } });
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            mc.displayGuiScreen(new net.minecraft.client.gui.inventory.GuiContainerCreative(mc.thePlayer)); return true; } });
        wait(30);
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            selectCreative(mc, net.minecraft.creativetab.CreativeTabs.tabBlock); return true; } });
        wait(40);
        shot("iv-creative.png");
        // 下排的分類（選中後 pill 在下排）
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            selectCreative(mc, net.minecraft.creativetab.CreativeTabs.tabFood); return true; } });
        wait(40);
        shot("iv-creative-bottom.png");
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            selectCreative(mc, net.minecraft.creativetab.CreativeTabs.tabBlock); return true; } });
        wait(30);
        // 問題 1：滑桿按住拖曳（devDragging 代替按住滑鼠，currentScroll 由腳本每幀往下推）
        final java.lang.reflect.Field fScroll = creativeField("field_147067_x", "currentScroll");
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            dev.s1mp1e.glass.hook.GlassCreative.devDragging = true; return true; } });
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            try { if (fScroll != null) fScroll.setFloat(mc.currentScreen, Math.min(1f, f * 0.06f)); } catch (Throwable ignored) {}
            capture(mc, String.format("iv-scroll-held-%02d.png", f));
            return f >= 11; } });
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            dev.s1mp1e.glass.hook.GlassCreative.devDragging = false; return true; } });
        burst("iv-scroll-release", 8);
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            try { if (fScroll != null) fScroll.setFloat(mc.currentScreen, 0f); } catch (Throwable ignored) {}
            mc.displayGuiScreen(null); return true; } });
        wait(10);
        add(new Scene() { public boolean step(final Minecraft mc, int f) {
            onServer(mc, new Runnable() { public void run() { try {
                mc.getIntegratedServer().getConfigurationManager().playerEntityList.get(0)
                  .setGameType(net.minecraft.world.WorldSettings.GameType.SURVIVAL);
            } catch (Throwable ignored) {} } });
            return true; } });
        wait(20);
    }

    // ---- hud：第 7 組 HUD 動態 -------------------------------------------------------------------------

    private static net.minecraft.scoreboard.Scoreboard serverScoreboard(Minecraft mc) {
        return mc.getIntegratedServer().worldServers[0].getScoreboard();
    }

    private static void queueHud() {
        add(new Scene() { public boolean step(Minecraft mc, int f) { mc.displayGuiScreen(null); return true; } });
        wait(20);
        // 聊天進場：先放兩行舊訊息，再來一則新訊息 → 整欄往上滑、新行從下面升起淡入
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            net.minecraft.client.gui.GuiNewChat c = mc.ingameGUI.getChatGUI();
            c.printChatMessage(new net.minecraft.util.ChatComponentText("<Steve> 玻璃聊天"));
            c.printChatMessage(new net.minecraft.util.ChatComponentText("<Alex> settled line"));
            return true; } });
        wait(40);
        shot("na-chat-arrival-pre.png");
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            mc.ingameGUI.getChatGUI().printChatMessage(
                    new net.minecraft.util.ChatComponentText("§bS1mp1e§r 新訊息從底部升起"));
            return true; } });
        burst("na-chat-arrival", 14);
        wait(10);
        // 聊天關閉：打開輸入框、打字、關掉 → 輸入框玻璃淡出、字往上飄走
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            mc.displayGuiScreen(new net.minecraft.client.gui.GuiChat()); return true; } });
        wait(20);
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            net.minecraft.client.gui.GuiTextField tf = chatField(mc);
            if (tf != null) tf.setText("gg wp 玻璃");
            return true; } });
        wait(10);
        shot("na-chat-close-pre.png");
        add(new Scene() { public boolean step(Minecraft mc, int f) { mc.displayGuiScreen(null); return true; } });
        burst("na-chat-close", 12);
        wait(10);
        // Tab 清單淡入／淡出（單人世界只有在有計分項目或多於一個玩家時才顯示；放一個假的計分項目到清單欄位）
        add(new Scene() { public boolean step(final Minecraft mc, int f) {
            onServer(mc, new Runnable() { public void run() { try {
                net.minecraft.scoreboard.Scoreboard sb = serverScoreboard(mc);
                net.minecraft.scoreboard.ScoreObjective o = sb.getObjective("devshot");
                if (o == null) o = sb.addScoreObjective("devshot", net.minecraft.scoreboard.IScoreObjectiveCriteria.DUMMY);
                sb.setObjectiveInDisplaySlot(0, o);
                sb.getValueFromObjective(mc.thePlayer.getName(), o).setScorePoints(7);
            } catch (Throwable t) { System.out.println("[S1mp1e][DevShot] tab objective: " + t); } } });
            return true; } });
        wait(30);
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            dev.s1mp1e.glass.render.TabListFade.devDown = true; return true; } });
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            capture(mc, String.format("na-tablist-in-%02d.png", f));
            System.out.println(String.format("[S1mp1e][DevShot] tablist-in f%02d alpha=%.3f", f,
                    dev.s1mp1e.glass.render.TabListFade.alpha()));
            return f >= 11; } });
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            dev.s1mp1e.glass.render.TabListFade.devDown = false; return true; } });
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            capture(mc, String.format("na-tablist-out-%02d.png", f));
            System.out.println(String.format("[S1mp1e][DevShot] tablist-out f%02d alpha=%.3f", f,
                    dev.s1mp1e.glass.render.TabListFade.alpha()));
            return f >= 11; } });
        add(new Scene() { public boolean step(final Minecraft mc, int f) {
            onServer(mc, new Runnable() { public void run() { try {
                net.minecraft.scoreboard.Scoreboard sb = serverScoreboard(mc);
                sb.setObjectiveInDisplaySlot(0, null);
                net.minecraft.scoreboard.ScoreObjective o = sb.getObjective("devshot");
                if (o != null) sb.removeObjective(o);
            } catch (Throwable ignored) {} } });
            return true; } });
        wait(10);
        // 計分板側欄淡入／淡出
        add(new Scene() { public boolean step(final Minecraft mc, int f) {
            onServer(mc, new Runnable() { public void run() { try {
                net.minecraft.scoreboard.Scoreboard sb = serverScoreboard(mc);
                net.minecraft.scoreboard.ScoreObjective o = sb.getObjective("devside");
                if (o == null) o = sb.addScoreObjective("devside", net.minecraft.scoreboard.IScoreObjectiveCriteria.DUMMY);
                o.setDisplayName("S1mp1e 計分板");
                sb.getValueFromObjective("玻璃", o).setScorePoints(12);
                sb.getValueFromObjective("Steve", o).setScorePoints(7);
                sb.getValueFromObjective("Alex", o).setScorePoints(3);
                sb.setObjectiveInDisplaySlot(1, o);
            } catch (Throwable t) { System.out.println("[S1mp1e][DevShot] sidebar: " + t); } } });
            return true; } });
        burst("na-scoreboard-in", 12);
        wait(20);
        shot("na-scoreboard-settled.png");
        add(new Scene() { public boolean step(final Minecraft mc, int f) {
            onServer(mc, new Runnable() { public void run() { try {
                net.minecraft.scoreboard.Scoreboard sb = serverScoreboard(mc);
                sb.setObjectiveInDisplaySlot(1, null);
                net.minecraft.scoreboard.ScoreObjective o = sb.getObjective("devside");
                if (o != null) sb.removeObjective(o);
            } catch (Throwable ignored) {} } });
            return true; } });
        burst("na-scoreboard-out", 12);
        wait(10);
        // 扣血拖尾：伺服器端對玩家造成 6 點一般傷害，然後連拍（每 2 幀一張）
        add(new Scene() { public boolean step(final Minecraft mc, int f) {
            onServer(mc, new Runnable() { public void run() { try {
                net.minecraft.entity.player.EntityPlayerMP sp =
                        mc.getIntegratedServer().getConfigurationManager().playerEntityList.get(0);
                sp.attackEntityFrom(net.minecraft.util.DamageSource.generic, 6f);
            } catch (Throwable t) { System.out.println("[S1mp1e][DevShot] damage: " + t); } } });
            return true; } });
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            if (f % 2 == 0) capture(mc, String.format("na-health-trail-%02d.png", f / 2));
            return f >= 47; } });
        add(new Scene() { public boolean step(final Minecraft mc, int f) {
            onServer(mc, new Runnable() { public void run() { try {
                mc.getIntegratedServer().getConfigurationManager().playerEntityList.get(0).setHealth(20f);
            } catch (Throwable ignored) {} } });
            return true; } });
        wait(10);
    }

    // ============================================================================================
    //  共用
    // ============================================================================================

    private static void mark(final String name) {
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            System.out.println("[S1mp1e][DevShot] mark " + name); return true; } });
    }

    private static void click(Minecraft mc, int slot, int button, int mode) {
        if (!(mc.currentScreen instanceof GuiContainer)) return;
        GuiContainer gc = (GuiContainer) mc.currentScreen;
        mc.playerController.windowClick(gc.inventorySlots.windowId, slot, button, mode, mc.thePlayer);
    }

    /** 玩家容器裡第一個有東西的主背包／熱鍵列格子（9..44）。 */
    private static int filledSlot(Minecraft mc) {
        GuiContainer gc = (GuiContainer) mc.currentScreen;
        for (int i = 9; i < gc.inventorySlots.inventorySlots.size(); i++)
            if (gc.inventorySlots.getSlot(i).getStack() != null) return i;
        return 36;
    }

    private static int emptySlot(Minecraft mc, int not) {
        GuiContainer gc = (GuiContainer) mc.currentScreen;
        for (int i = 9; i < 36; i++)
            if (i != not && gc.inventorySlots.getSlot(i).getStack() == null) return i;
        return 20;
    }

    // ---- p263：從 26.3 移植的模組（照 mc189o 的 p263） ------------------------------------------------

    /**
     * {@code p263}：ToggleSprint（疾跑／潛行鍵按一下鎖定、再按一下放開，玻璃狀態膠囊）、Freelook（按住時鏡頭繞著
     * 玩家轉、玩家朝向不變，放開後轉回第一人稱）、Particles（同樣 300 顆火焰粒子，關閉／減少各加進幾顆）、NameTags
     * （盔甲座名牌的玻璃／原版／關閉三種底板）、DragonWings（第三人稱背後：站著、拍翅、蹲下收起）。數值寫進 log
     * （{@code [DevShot] p263 ...}），畫面各拍一張。
     */
    private static void queueP263() {
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            mc.displayGuiScreen(null);
            module("ToggleSprint", true);
            setting("ToggleSprint", "Toggle sprint", true);
            setting("ToggleSprint", "Toggle sneak", true);
            setting("ToggleSprint", "Show status", true);
            module("Freelook", true);
            setting("Freelook", "Third person", true);
            module("Particles", false);
            module("NameTags", true);
            return true; } });
        wait(20);
        // ToggleSprint: one press latches, a second press releases
        tap(true);
        wait(20);
        log(new Act() { void run(Minecraft mc) {
            System.out.println("[S1mp1e][DevShot] p263 sprint latched: keyBindSprint.isKeyDown=" + mc.gameSettings.keyBindSprint.isKeyDown()); } });
        shot("p263-sprint-latched.png");
        tap(false);
        wait(20);
        log(new Act() { void run(Minecraft mc) {
            System.out.println("[S1mp1e][DevShot] p263 sneak latched: keyBindSneak.isKeyDown=" + mc.gameSettings.keyBindSneak.isKeyDown()
                    + " sneaking=" + mc.thePlayer.isSneaking()); } });
        shot("p263-sneak-latched.png");
        tap(false);
        tap(true);
        wait(20);
        log(new Act() { void run(Minecraft mc) {
            System.out.println("[S1mp1e][DevShot] p263 released: keyBindSprint.isKeyDown=" + mc.gameSettings.keyBindSprint.isKeyDown()
                    + " keyBindSneak.isKeyDown=" + mc.gameSettings.keyBindSneak.isKeyDown()); } });
        shot("p263-released.png");
        // Freelook: hold, look 90 degrees to the side and a little down; the player keeps facing the same way
        final float[] before = new float[2];
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            before[0] = mc.thePlayer.rotationYaw; before[1] = mc.thePlayer.rotationPitch;
            dev.s1mp1e.client.module.FreelookModule.devHold = true; return true; } });
        wait(10);
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            dev.s1mp1e.client.module.FreelookModule.turn(600f, -100f); return true; } });
        wait(10);
        log(new Act() { void run(Minecraft mc) {
            System.out.println("[S1mp1e][DevShot] p263 freelook: active=" + dev.s1mp1e.client.module.FreelookModule.active()
                    + " perspective=" + mc.gameSettings.thirdPersonView
                    + " camera=" + dev.s1mp1e.client.module.FreelookModule.yaw() + "/" + dev.s1mp1e.client.module.FreelookModule.pitch()
                    + " player=" + mc.thePlayer.rotationYaw + "/" + mc.thePlayer.rotationPitch
                    + " (before " + before[0] + "/" + before[1] + ")"); } });
        shot("p263-freelook.png");
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            dev.s1mp1e.client.module.FreelookModule.devHold = false; return true; } });
        wait(4);
        shot("p263-freelook-return.png");
        wait(60);
        log(new Act() { void run(Minecraft mc) {
            System.out.println("[S1mp1e][DevShot] p263 freelook done: active=" + dev.s1mp1e.client.module.FreelookModule.active()
                    + " perspective=" + mc.gameSettings.thirdPersonView); } });
        shot("p263-freelook-done.png");
        // Particles: how many of the same 300 flames get added, off vs Reduced (keep 33 %)
        particles("off");
        wait(10);
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            module("Particles", true); setting("Particles", "Amount", "Reduced"); return true; } });
        particles("reduced");
        wait(10);
        add(new Scene() { public boolean step(Minecraft mc, int f) { module("Particles", false); return true; } });
        // NameTags: an armour stand with a name, three blocks ahead of the player
        add(new Scene() { public boolean step(final Minecraft mc, int f) {
            final double yaw = Math.toRadians(mc.thePlayer.rotationYaw);
            final double x = mc.thePlayer.posX - Math.sin(yaw) * 3.0, y = mc.thePlayer.posY, z = mc.thePlayer.posZ + Math.cos(yaw) * 3.0;
            onServer(mc, new Runnable() { public void run() { try {
                net.minecraft.world.World w = mc.getIntegratedServer().worldServerForDimension(0);
                net.minecraft.entity.item.EntityArmorStand stand = new net.minecraft.entity.item.EntityArmorStand(w, x, y, z);
                stand.setCustomNameTag("S1mp1e");
                stand.setAlwaysRenderNameTag(true);
                w.spawnEntityInWorld(stand);
            } catch (Throwable t) { System.out.println("[S1mp1e][DevShot] p263 stand: " + t); } } });
            return true; } });
        wait(40);
        for (final String mode : new String[]{"Glass", "Vanilla", "Off"}) {
            add(new Scene() { public boolean step(Minecraft mc, int f) { setting("NameTags", "Background", mode); return true; } });
            wait(6);
            shot("p263-nametag-" + mode.toLowerCase() + ".png");
        }
        add(new Scene() { public boolean step(Minecraft mc, int f) { setting("NameTags", "Background", "Glass"); return true; } });
        // DragonWings: from behind (third-person back view) standing, mid-beat, then sneaking (folded)
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            module("DragonWings", true); mc.gameSettings.thirdPersonView = 1; return true; } });
        wait(30);
        shot("p263-wings-stand.png");
        wait(12);
        shot("p263-wings-stand2.png");
        tap(false);
        wait(40);
        shot("p263-wings-sneak.png");
        tap(false);
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            module("DragonWings", false); mc.gameSettings.thirdPersonView = 0; return true; } });
        wait(5);
    }

    // ---- mmap：玻璃小地圖（照 mc189o 的 mmap） ------------------------------------------------------------

    /**
     * {@code mmap}：玻璃小地圖。開模組、等貼圖畫完（pendingWork 歸零），再在玩家附近蓋水池、石塔、木屋、沙地、樹葉和
     * 一小塊金磚，等方塊更新畫進地圖（走的是 MinimapWorldListener.markBlockForUpdate → 欄／整塊重算）；圓形跟著朝向、
     * 北方朝上、圓角正方形＋原版配色、近和遠的縮放各拍一張，按住 Tab 看雷達（三隻豬、兩個掉落物），開全螢幕地圖拍
     * 一張，最後用 setEnabled 關掉模組，確認一秒後貼圖已釋放。數值寫進 log（{@code [DevShot] mmap ...}）。
     */
    private static void queueMinimap() {
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            mc.displayGuiScreen(null);
            Module m = ModuleManager.byName("Minimap");
            if (m != null) m.setEnabled(true);
            setting("Minimap", "Shape", "Round");
            setting("Minimap", "Orientation", "Follow facing");
            setting("Minimap", "Zoom", "Medium");
            setting("Minimap", "Map style", "Apple");
            setting("Minimap", "Show players", true);
            setting("Minimap", "Tab radar", true);
            return true; } });
        settleMap("start");
        shot("mmap-start.png");
        final int[] at = new int[2];
        add(new Scene() { public boolean step(final Minecraft mc, int f) {
            final int bx = net.minecraft.util.MathHelper.floor_double(mc.thePlayer.posX);
            final int bz = net.minecraft.util.MathHelper.floor_double(mc.thePlayer.posZ);
            at[0] = bx; at[1] = bz;
            onServer(mc, new Runnable() { public void run() { try {
                net.minecraft.world.World w = mc.getIntegratedServer().worldServerForDimension(0);
                // superflat: bedrock 0, dirt 1-2, grass 3. A 2-deep pond NE, a stone tower NW, a plank house S, sand E,
                // leaves W, and a 3x3 gold pad just north of the player (few columns: the per-column path, not a tile)
                fill(w, bx + 6, 1, bz - 14, bx + 16, 3, bz - 4, net.minecraft.init.Blocks.water.getDefaultState());
                fill(w, bx - 14, 4, bz - 14, bx - 9, 9, bz - 9, net.minecraft.init.Blocks.stone.getDefaultState());
                fill(w, bx - 5, 4, bz + 7, bx + 1, 6, bz + 12, net.minecraft.init.Blocks.planks.getDefaultState());
                fill(w, bx + 5, 3, bz + 5, bx + 13, 3, bz + 12, net.minecraft.init.Blocks.sand.getDefaultState());
                fill(w, bx - 16, 4, bz + 2, bx - 11, 6, bz + 6, net.minecraft.init.Blocks.leaves.getDefaultState());
                fill(w, bx - 1, 4, bz - 6, bx + 1, 4, bz - 4, net.minecraft.init.Blocks.gold_block.getDefaultState());
                for (int i = 0; i < 3; i++) {
                    net.minecraft.entity.passive.EntityPig pig = new net.minecraft.entity.passive.EntityPig(w);
                    pig.setLocationAndAngles(bx + 3.5 + i * 2, 4.0, bz + 2.5, 0f, 0f);
                    w.spawnEntityInWorld(pig);
                }
                for (int i = 0; i < 2; i++) {
                    w.spawnEntityInWorld(new net.minecraft.entity.item.EntityItem(w, bx - 3.5 - i * 2, 4.2, bz - 2.5,
                            new net.minecraft.item.ItemStack(net.minecraft.init.Items.diamond)));
                }
            } catch (Throwable t) { System.out.println("[S1mp1e][DevShot] mmap build: " + t); } } });
            return true; } });
        waitMs(600);
        settleMap("built");
        log(new Act() { void run(Minecraft mc) {
            System.out.println("[S1mp1e][DevShot] mmap built around " + at[0] + "," + at[1]
                    + " player yaw=" + mc.thePlayer.rotationYaw + " world colours: water=" + colourAt(mc, at[0] + 11, at[1] - 9)
                    + " stone=" + colourAt(mc, at[0] - 11, at[1] - 11) + " gold=" + colourAt(mc, at[0], at[1] - 5)); } });
        shot("mmap-built-round-follow.png");
        add(new Scene() { public boolean step(Minecraft mc, int f) { setting("Minimap", "Orientation", "North up"); return true; } });
        waitMs(300);
        shot("mmap-northup.png");
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            setting("Minimap", "Shape", "Rounded square"); setting("Minimap", "Map style", "Classic"); return true; } });
        settleMap("classic");
        shot("mmap-square-classic.png");
        add(new Scene() { public boolean step(Minecraft mc, int f) { setting("Minimap", "Zoom", "Close"); return true; } });
        waitMs(600);
        shot("mmap-close.png");
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            setting("Minimap", "Zoom", "Far"); setting("Minimap", "Map style", "Apple"); setting("Minimap", "Shape", "Round"); return true; } });
        settleMap("far");
        waitMs(600);
        shot("mmap-far.png");
        // Tab radar: hold the player-list key (three pigs, two diamonds nearby)
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            setting("Minimap", "Zoom", "Medium");
            net.minecraft.client.settings.KeyBinding.setKeyBindState(mc.gameSettings.keyBindPlayerList.getKeyCode(), true);
            return true; } });
        waitMs(700);
        shot("mmap-radar.png");
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            net.minecraft.client.settings.KeyBinding.setKeyBindState(mc.gameSettings.keyBindPlayerList.getKeyCode(), false);
            return true; } });
        waitMs(300);
        // full-screen map
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            mc.displayGuiScreen(new dev.s1mp1e.client.gui.MinimapScreen()); return true; } });
        waitMs(800);
        shot("mmap-full.png");
        add(new Scene() { public boolean step(Minecraft mc, int f) { mc.displayGuiScreen(null); return true; } });
        waitMs(300);
        // switching the module off frees the texture once the fade is over (MinimapModule.tick, 1 s)
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            Module m = ModuleManager.byName("Minimap");
            if (m != null) m.setEnabled(false);
            return true; } });
        waitMs(1600);
        log(new Act() { void run(Minecraft mc) {
            System.out.println("[S1mp1e][DevShot] mmap off: texture=" + dev.s1mp1e.client.minimap.MinimapData.hasTexture()
                    + " active=" + dev.s1mp1e.client.minimap.MinimapData.active); } });
    }

    /** Wait (up to 15 s) until the minimap texture exists and has no queued work; logs how long it took. */
    private static void settleMap(final String tag) {
        final long[] t0 = new long[1];
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            if (f == 0) t0[0] = System.nanoTime();
            long ms = (System.nanoTime() - t0[0]) / 1_000_000L;
            int p = dev.s1mp1e.client.minimap.MinimapData.pendingWork();
            boolean tex = dev.s1mp1e.client.minimap.MinimapData.hasTexture();
            boolean done = f >= 10 && tex && p == 0 || ms >= 15_000L;
            if (done) System.out.println("[S1mp1e][DevShot] mmap " + tag + ": texture=" + tex + " pending=" + p
                    + " after " + ms + " ms / " + f + " frames");
            return done; } });
    }

    /** The map colour id the vanilla rules give world column (x, z), read on the client. */
    private static String colourAt(Minecraft mc, int x, int z) {
        try {
            net.minecraft.world.chunk.Chunk c = mc.theWorld.getChunkFromChunkCoords(x >> 4, z >> 4);
            int y = c.getHeightValue(x & 15, z & 15);
            net.minecraft.block.state.IBlockState s = c.getBlockState(new net.minecraft.util.BlockPos(x, y - 1, z));
            return s.getBlock().getMapColor(s).colorIndex + "@" + (y - 1);
        } catch (Throwable t) { return "?"; }
    }

    private static void fill(net.minecraft.world.World w, int x0, int y0, int z0, int x1, int y1, int z1,
                             net.minecraft.block.state.IBlockState state) {
        for (int y = y0; y <= y1; y++)
            for (int z = z0; z <= z1; z++)
                for (int x = x0; x <= x1; x++)
                    w.setBlockState(new net.minecraft.util.BlockPos(x, y, z), state, 2);
    }

    /** Wait {@code ms} of wall-clock time (frame counts vary with the frame rate). */
    private static void waitMs(final long ms) {
        final long[] t0 = new long[1];
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            if (f == 0) t0[0] = System.nanoTime();
            return System.nanoTime() - t0[0] >= ms * 1_000_000L; } });
    }

    /** Press and release the sprint (true) or sneak key, held across a few client ticks so ToggleSprint sees the edge. */
    private static void tap(final boolean sprint) {
        final int[] code = new int[1];
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            code[0] = (sprint ? mc.gameSettings.keyBindSprint : mc.gameSettings.keyBindSneak).getKeyCode();
            net.minecraft.client.settings.KeyBinding.setKeyBindState(code[0], true); return true; } });
        wait(10);
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            net.minecraft.client.settings.KeyBinding.setKeyBindState(code[0], false); return true; } });
        wait(10);
    }

    /**
     * 300 flame particles in front of the player in one frame; logs how many the particle manager actually took. Added
     * straight to the effect renderer: the world path first drops everything under the player's own "Particles:
     * Minimal" option, which would hide what the module does.
     */
    private static void particles(final String tag) {
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            int before = count(mc);
            double yaw = Math.toRadians(mc.thePlayer.rotationYaw);
            double x = mc.thePlayer.posX - Math.sin(yaw) * 2.5, y = mc.thePlayer.posY + 1.2, z = mc.thePlayer.posZ + Math.cos(yaw) * 2.5;
            java.util.Random r = new java.util.Random(7);
            int flame = net.minecraft.util.EnumParticleTypes.FLAME.getParticleID();
            for (int i = 0; i < 300; i++) {
                mc.effectRenderer.spawnEffectParticle(flame,
                        x + r.nextGaussian() * 0.6, y + r.nextGaussian() * 0.4, z + r.nextGaussian() * 0.6, 0.0, 0.01, 0.0);
            }
            System.out.println("[S1mp1e][DevShot] p263 particles " + tag + ": added " + (count(mc) - before) + " of 300");
            return true; } });
        wait(3);
        shot("p263-particles-" + tag + ".png");
    }

    private static int count(Minecraft mc) {
        try { return Integer.parseInt(mc.effectRenderer.getStatistics().trim()); } catch (Throwable t) { return -1; }
    }

    private static void module(String name, boolean on) {
        Module m = ModuleManager.byName(name);
        if (m != null) m.enabled = on; else System.out.println("[S1mp1e][DevShot] no module " + name);
    }

    private static void setting(String module, String setting, Object v) {
        Module m = ModuleManager.byName(module);
        Setting s = m == null ? null : m.setting(setting);
        if (s == null) { System.out.println("[S1mp1e][DevShot] no setting " + module + "/" + setting); return; }
        if (v instanceof Boolean) s.boolValue = (Boolean) v; else s.setMode(String.valueOf(v));
    }

    private static void log(final Act act) {
        add(new Scene() { public boolean step(Minecraft mc, int f) { act.run(mc); return true; } });
    }

    // ============================================================================================
    //  基本動作
    // ============================================================================================

    abstract static class Factory { abstract GuiScreen make(Minecraft mc); }

    private static void add(Scene s) { QUEUE.add(s); }

    private static void wait(final int n) {
        add(new Scene() { public boolean step(Minecraft mc, int f) { return f >= n - 1; } });
    }

    private static void open(final Factory fac) {
        add(new Scene() { public boolean step(Minecraft mc, int f) { mc.displayGuiScreen(fac.make(mc)); return true; } });
    }

    private static void page(Factory fac, String name) {
        open(fac);
        wait(40);
        shot(name);
    }

    private static void clearPointer() {
        add(new Scene() { public boolean step(Minecraft mc, int f) { clearPointerNow(); return true; } });
    }

    private static void clearPointerNow() {
        SettingsShell.devX = Float.NaN; SettingsShell.devY = Float.NaN;
        VanillaSliderSkin.devMouseDown = false;
    }

    private static void shot(final String name) {
        add(new Scene() { public boolean step(Minecraft mc, int f) { capture(mc, name); return true; } });
    }

    private static void burst(final String tag, final int n) {
        add(new Scene() { public boolean step(Minecraft mc, int f) {
            capture(mc, String.format("%s-%02d.png", tag, f)); return f >= n - 1; } });
    }

    private static void capture(Minecraft mc, String name) { DevShot.captureExternal(mc, name); }
}
