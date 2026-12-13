package dev.s1mp1e.client.title;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * Essential 主選單右邊那一排（主持世界、社交、衣櫃、圖片、帳號、設定）改從右上角帳號膠囊的選單打開。主畫面上 Essential 自己的
 * 兩側選單不畫（EssMainMenuMixin；暫停選單裡的照舊）。每一項做的事和 Essential 那顆按鈕一樣（它的 RightSideBarNew 裡的寫法），
 * 用反射呼叫：Essential 不一定有裝，也會自己更新——找不到就在記錄裡說一聲，什麼都不做。
 */
final class EssentialMenu {
    private EssentialMenu() {
    }

    private static Boolean present;

    /** 有沒有裝 Essential（只看類別在不在，不初始化它）。 */
    static boolean present() {
        if (present == null) {
            try {
                Class.forName("gg.essential.util.GuiUtil", false, EssentialMenu.class.getClassLoader());
                present = Boolean.TRUE;
            } catch (Throwable t) {
                present = Boolean.FALSE;
            }
        }
        return present;
    }

    private static Class<?> cls(String name) throws ClassNotFoundException {
        return Class.forName(name, true, EssentialMenu.class.getClassLoader());
    }

    private static Object guiUtil() throws Exception {
        return cls("gg.essential.util.GuiUtil").getField("INSTANCE").get(null);
    }

    /** GuiUtil.openScreen(screen)：Essential 自己開畫面的方法（下一幀換、記得上一個畫面）。 */
    private static void openScreen(Screen s) throws Exception {
        Object gu = guiUtil();
        gu.getClass().getMethod("openScreen", Screen.class).invoke(gu, s);
    }

    private static void run(String what, ThrowingRunnable r) {
        try {
            r.run();
        } catch (Throwable t) {
            System.out.println("[S1mp1e] Essential menu: could not open " + what + ": " + t);
        }
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    /** 衣櫃：new Wardrobe()。 */
    static void wardrobe() {
        run("wardrobe", () -> openScreen((Screen) cls("gg.essential.gui.wardrobe.Wardrobe").getConstructor().newInstance()));
    }

    /** 社交：new SocialMenu()。 */
    static void social() {
        run("social", () -> openScreen((Screen) cls("gg.essential.gui.friends.SocialMenu").getConstructor().newInstance()));
    }

    /** 圖片：new ScreenshotBrowser()。 */
    static void pictures() {
        run("pictures", () -> openScreen((Screen) cls("gg.essential.gui.screenshot.components.ScreenshotBrowser").getConstructor().newInstance()));
    }

    /** 設定：McEssentialConfig.INSTANCE.gui()。 */
    static void settings() {
        run("settings", () -> {
            Object cfg = cls("gg.essential.config.McEssentialConfig").getField("INSTANCE").get(null);
            openScreen((Screen) cfg.getClass().getMethod("gui").invoke(cfg));
        });
    }

    /** 主持世界：RightSideBarNew.Companion.hostOrInviteButtonPressed()（主畫面上是選一個世界來主持）。 */
    static void host() {
        run("host", () -> {
            Object companion = cls("gg.essential.gui.menu.RightSideBarNew").getField("Companion").get(null);
            companion.getClass().getMethod("hostOrInviteButtonPressed").invoke(companion);
        });
    }

    /** 帳號：GuiUtil.pushModal { AccountManagerModal(it, AccountManager()) }。 */
    static void account() {
        run("account", () -> {
            Object gu = guiUtil();
            ClassLoader l = gu.getClass().getClassLoader();
            Class<?> f1 = Class.forName("kotlin.jvm.functions.Function1", false, l);
            Class<?> manager = cls("gg.essential.gui.menu.AccountManager");
            Object accounts = manager.getConstructor().newInstance();
            Constructor<?> modal = cls("gg.essential.gui.menu.AccountManagerModal").getConstructor(cls("gg.essential.gui.overlay.ModalManager"), manager,
                    cls("gg.essential.gui.elementa.state.v2.State"), int.class, Class.forName("kotlin.jvm.internal.DefaultConstructorMarker", false, l));
            Object fn = Proxy.newProxyInstance(l, new Class<?>[] {f1}, (proxy, m, args) -> {
                if (m.getName().equals("invoke") && args != null && args.length == 1) return modal.newInstance(args[0], accounts, null, 4, null);
                if (m.getName().equals("hashCode")) return System.identityHashCode(proxy);
                if (m.getName().equals("equals")) return proxy == args[0];
                if (m.getName().equals("toString")) return "S1mp1e account modal";
                return null;
            });
            Method push = gu.getClass().getMethod("pushModal", f1);
            push.invoke(gu, fn);
        });
    }

    /** 主畫面由我們排（Essential 的兩側選單不畫）：有裝 Essential、在主畫面上。 */
    static boolean ownsTitle() {
        return present() && Minecraft.getInstance().level == null;
    }
}
