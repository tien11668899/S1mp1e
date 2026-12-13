package dev.s1mp1e.client.invite;

import com.seagull.liquidglass.client.render.SfIcons;
import dev.s1mp1e.client.gui.GlassFont;
import dev.s1mp1e.client.gui.GlassWidgets;
import dev.s1mp1e.client.title.TitleWidgets;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentUtils;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.HttpUtil;

import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static dev.s1mp1e.client.gui.ios.IosSpec.px;

/**
 * 邀請朋友：正版好友一鍵連線、基岩版朋友加入。
 *
 * <p><b>Java 版</b>：把單人世界對外開放（原版 {@code publishServer}，和「世界選項 → 區域網路」同一步）。裝了 e4mc 的話它同時開一條
 * 中繼通道、配一個網址（xxx.e4mc.link），朋友不用開連接埠，在「多人遊戲 → 加入朋友」貼上網址就能進來。整合伺服器一直開著正版驗證
 * （{@code IntegratedServer} 建立時 {@code setUsesAuthentication(true)}），只有正版帳號能加入；這裡不會、也沒有辦法改成離線模式。
 *
 * <p><b>基岩版</b>：裝了 Geyser + Floodgate 時，世界對外開放的同時 Geyser 在 UDP（預設 19132）開基岩版的入口；Floodgate 讓基岩版
 * 玩家用 Xbox 帳號進來，不需要 Java 版帳號。同一個網路的朋友在「好友 → 區域網路遊戲」看得到；外網要路由器把 UDP 連接埠轉進來——
 * 玩家自己打開開關才用 UPnP 去開，停止邀請、關世界、離開遊戲時關回去。
 */
public final class Invite {
    private Invite() {
    }

    /** e4mc 配的網址。 */
    private static final Pattern E4MC = Pattern.compile("[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.e4mc\\.link", Pattern.CASE_INSENSITIVE);
    /** e4mc 自己換了網域時：「Local game hosted on domain [%s]」的那個參數。 */
    private static final Pattern HOST = Pattern.compile("[a-z0-9-]+(?:\\.[a-z0-9-]+)+", Pattern.CASE_INSENSITIVE);
    private static final String E4MC_KEY = "text.e4mc_minecraft.domainAssigned";

    private static volatile String domain;
    private static volatile long copiedAt;
    private static volatile String copiedWhat;
    private static volatile String lanIp;
    private static volatile long lanIpAt;
    // UPnP（基岩版的 UDP 連接埠）
    private static volatile boolean upnpWanted;
    private static volatile String upnpText = "";
    private static final java.util.List<Upnp.Mapping> upnpMappings = new java.util.ArrayList<>();
    private static boolean hookAdded;

    // ================================================================ 狀態

    public static boolean loaded(String id) {
        try {
            return FabricLoader.getInstance().isModLoaded(id);
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean e4mc() {
        return loaded("e4mc");
    }

    public static boolean geyser() {
        return loaded("geyser-fabric");
    }

    public static boolean floodgate() {
        return loaded("floodgate");
    }

    static IntegratedServer server() {
        Minecraft mc = Minecraft.getInstance();
        return mc.level != null ? mc.getSingleplayerServer() : null;
    }

    /** 在單人世界裡（可以邀請）。 */
    public static boolean available() {
        return server() != null;
    }

    public static boolean published() {
        IntegratedServer s = server();
        return s != null && s.isPublished();
    }

    /** 對外開放的 TCP 連接埠（區域網路的朋友連這個；沒開放 = -1）。 */
    public static int lanPort() {
        IntegratedServer s = server();
        return s != null && s.isPublished() ? s.getPort() : -1;
    }

    /** e4mc 中繼的狀態。 */
    public enum Relay { MISSING, OFF, STARTING, READY, FAILED }

    public static Relay relay() {
        if (!e4mc()) return Relay.MISSING;
        if (!published()) return Relay.OFF;
        if (domain != null) return Relay.READY;
        String st = e4mcState();
        if ("UNHEALTHY".equals(st) || "STOPPED".equals(st) || "STOPPING".equals(st)) return Relay.FAILED;
        return Relay.STARTING;
    }

    /** e4mc 的連線狀態（link.e4mc.E4mcClient.session.state；沒有 = null）。 */
    private static String e4mcState() {
        try {
            Object session = Class.forName("link.e4mc.E4mcClient").getField("session").get(null);
            if (session == null) return null;
            Object st = session.getClass().getField("state").get(session);
            return st instanceof Enum<?> e ? e.name() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** e4mc 配給這個世界的網址（還沒有 = null）。 */
    public static String domain() {
        return domain;
    }

    // ================================================================ 進入世界就開放（連機分頁、啟動器的「開放世界給朋友」）

    /** 要開放的世界在這之後載入就自動邀請（0 = 沒有）；5 分鐘內沒載入就作廢。 */
    private static volatile long hostAt;
    private static boolean propChecked;

    /** 下一個載入好的單人世界一進去就對外開放、跳出邀請的 sheet。 */
    public static void hostOnLoad() {
        hostAt = System.currentTimeMillis();
    }

    public static void cancelHost() {
        hostAt = 0L;
    }

    /**
     * 每個遊戲刻（Minecraft.tick 的最後）：啟動器用 {@code -Ds1mp1e.invite=1} 開遊戲時（它的「開放世界給朋友」，同時用
     * quickPlay 直接進世界）也算一次；世界載入好、畫面上沒有別的畫面時打開邀請的 sheet（打開就開始邀請）。
     */
    public static void tick(Minecraft mc) {
        if (!propChecked) {
            propChecked = true;
            // 啟動器的「開放世界給朋友」：-Ds1mp1e.invite=1（S1MP1E_INVITE_ON_LOAD=1 給 DevShot 測試用）
            if ("1".equals(System.getProperty("s1mp1e.invite")) || "1".equals(System.getenv("S1MP1E_INVITE_ON_LOAD"))) hostOnLoad();
        }
        long at = hostAt;
        if (at == 0L) return;
        if (System.currentTimeMillis() - at > 300_000L) {
            hostAt = 0L;
            return;
        }
        if (mc.level == null || mc.player == null || mc.getSingleplayerServer() == null || mc.gui.screen() != null) return;
        hostAt = 0L;
        mc.gui.setScreen(new InviteScreen(null));
    }

    // ================================================================ 開放 / 停止

    /** 對外開放（原版「對區域網路開放」那一步；正版驗證照舊開著）。已經開放或成功 = true。 */
    public static boolean start() {
        Minecraft mc = Minecraft.getInstance();
        IntegratedServer s = server();
        if (s == null) return false;
        if (s.isPublished()) return true;
        domain = null;
        GeyserConfig.ensureFloodgateAuth();
        int port = HttpUtil.getAvailablePort();
        if (!s.publishServer(MinecraftServer.MultiplayerScope.LAN, port)) {
            mc.gui.hud.getChat().addClientSystemMessage(Component.translatable("commands.publish.failed"));
            return false;
        }
        mc.gui.hud.getChat().addClientSystemMessage(Component.translatable("menu.multiplayerOptions.publish.started.lan",
                ComponentUtils.copyOnClickText(String.valueOf(port))));
        try {
            mc.getPlayerSocialManager().getPresenceHandler().tryUpdatePresence();
        } catch (Throwable ignored) {
        }
        mc.updateTitle();
        return true;
    }

    /** 停止邀請：朋友被請出去、網址失效（原版的 unpublishServer）。 */
    public static void stop() {
        Minecraft mc = Minecraft.getInstance();
        IntegratedServer s = server();
        if (s != null && s.unpublishServer()) {
            mc.gui.hud.getChat().addClientSystemMessage(Component.translatable("menu.multiplayerOptions.publish.stopped"));
            try {
                mc.getPlayerSocialManager().getPresenceHandler().tryUpdatePresence();
            } catch (Throwable ignored) {
            }
            mc.updateTitle();
        }
        onUnpublished();
    }

    /** 整合伺服器不再對外（停止邀請、關世界）：網址作廢，UPnP 的連接埠關回去。 */
    public static void onUnpublished() {
        domain = null;
        setUpnp(false);
    }

    // ================================================================ e4mc 的網址（它只在聊天室說）

    /** 每一則聊天訊息（ChatComponent.addMessage 的開頭）：e4mc 說「Local game hosted on domain [...]」時記下網址。 */
    public static void onChat(Component c) {
        if (c == null || domain != null || !e4mc() || !published()) return;
        try {
            String d = find(c, false);
            if (d == null) {
                Matcher m = E4MC.matcher(c.getString());
                if (m.find()) d = m.group();
            }
            if (d != null) domain = d.toLowerCase(Locale.ROOT);
        } catch (Throwable ignored) {
        }
    }

    /** 在訊息樹裡找網址：點了會拷貝的值（e4mc 可以把網址藏起來只放在這裡）、e4mc 那句話的參數。 */
    private static String find(Component c, boolean e4mcArg) {
        ClickEvent ce = c.getStyle().getClickEvent();
        if (ce instanceof ClickEvent.CopyToClipboard cc) {
            Matcher m = (e4mcArg ? HOST : E4MC).matcher(cc.value());
            if (m.find()) return m.group();
        }
        if (c.getContents() instanceof TranslatableContents tc) {
            boolean ours = E4MC_KEY.equals(tc.getKey());
            for (Object a : tc.getArgs()) {
                if (a instanceof Component ac) {
                    String d = find(ac, ours);
                    if (d != null) return d;
                    if (ours) {
                        Matcher m = HOST.matcher(ac.getString());
                        if (m.find()) return m.group();
                    }
                } else if (a != null) {
                    Matcher m = (ours ? HOST : E4MC).matcher(String.valueOf(a));
                    if (m.find()) return m.group();
                }
            }
        }
        for (Component s : c.getSiblings()) {
            String d = find(s, e4mcArg);
            if (d != null) return d;
        }
        return null;
    }

    // ================================================================ 基岩版（Geyser）

    /** Geyser 的基岩版連接埠（GeyserApi.api().bedrockListener().port()；Geyser 還沒開 = 預設 19132）。 */
    public static int bedrockPort() {
        try {
            Class<?> api = Class.forName("org.geysermc.geyser.api.GeyserApi");
            Object a = api.getMethod("api").invoke(null);
            Object l = api.getMethod("bedrockListener").invoke(a);
            Object p = Class.forName("org.geysermc.geyser.api.network.BedrockListener").getMethod("port").invoke(l);
            return p instanceof Integer i && i > 0 ? i : 19132;
        } catch (Throwable t) {
            return 19132;
        }
    }

    /** 這台電腦在區域網路上的 IPv4（往外連時用的那張網卡；不送封包）。 */
    public static String lanIp() {
        long now = System.currentTimeMillis();
        if (now - lanIpAt > 5000L) {
            lanIpAt = now;
            try (DatagramSocket s = new DatagramSocket()) {
                s.connect(InetAddress.getByName("8.8.8.8"), 53);
                String ip = s.getLocalAddress().getHostAddress();
                lanIp = ip == null || ip.startsWith("0.") || ip.contains(":") ? null : ip;
            } catch (Throwable t) {
                lanIp = null;
            }
        }
        return lanIp;
    }

    // ================================================================ UPnP（外網的基岩版朋友）

    public static boolean upnpOn() {
        return upnpWanted;
    }

    public static String upnpText() {
        return upnpText;
    }

    /** 打開：背景問路由器開 UDP 連接埠；關掉：關回去。 */
    public static synchronized void setUpnp(boolean on) {
        if (on == upnpWanted) return;
        upnpWanted = on;
        if (on) {
            upnpText = "正在問路由器…";
            final int port = bedrockPort();
            addShutdownHook();
            Thread t = new Thread(() -> {
                try {
                    Upnp.Gateway g = Upnp.find();
                    if (g == null) {
                        upnpText = "路由器沒有開 UPnP";
                        return;
                    }
                    String ext = Upnp.externalIp(g);
                    // 基岩版的 NetherNet：信令走 TCP、連線（WebRTC）走 UDP，同一個連接埠
                    Upnp.Mapping udp = Upnp.add(g, port, "UDP", "S1mp1e Bedrock");
                    Upnp.Mapping tcp;
                    try {
                        tcp = Upnp.add(g, port, "TCP", "S1mp1e Bedrock signaling");
                    } catch (Throwable e) {
                        Upnp.remove(udp);
                        throw e;
                    }
                    synchronized (Invite.class) {
                        if (!upnpWanted) {
                            Upnp.remove(udp);
                            Upnp.remove(tcp);
                            return;
                        }
                        upnpMappings.add(udp);
                        upnpMappings.add(tcp);
                    }
                    if (ext == null || ext.isBlank()) upnpText = "已開連接埠，但路由器沒有給外網位址";
                    else if (Upnp.isPrivate(ext)) upnpText = "路由器的外網位址是私有的（兩層路由器或電信業者的 NAT），外網進不來";
                    else upnpText = ext + ":" + port;
                } catch (Throwable e) {
                    upnpText = "開不了連接埠（" + Upnp.reason(e) + "）";
                }
            }, "S1mp1e UPnP");
            t.setDaemon(true);
            t.start();
        } else {
            upnpText = "";
            final java.util.List<Upnp.Mapping> mp = new java.util.ArrayList<>(upnpMappings);
            upnpMappings.clear();
            if (!mp.isEmpty()) {
                Thread t = new Thread(() -> mp.forEach(Upnp::remove), "S1mp1e UPnP close");
                t.setDaemon(false);   // 離開遊戲時也等它關完
                t.start();
            }
        }
    }

    /** 遊戲直接關掉時也把連接埠關回去。 */
    private static void addShutdownHook() {
        if (hookAdded) return;
        hookAdded = true;
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            java.util.List<Upnp.Mapping> mp;
            synchronized (Invite.class) {
                mp = new java.util.ArrayList<>(upnpMappings);
                upnpMappings.clear();
            }
            mp.forEach(Upnp::remove);
        }, "S1mp1e UPnP shutdown"));
    }

    /** DevShot：只問路由器（找得到嗎、外網 IP 是不是公開的），不開連接埠；結果寫進記錄。 */
    public static void probeUpnpForTest() {
        Thread t = new Thread(() -> {
            long t0 = System.currentTimeMillis();
            try {
                Upnp.Gateway g = Upnp.find();
                if (g == null) {
                    System.out.println("[S1mp1e] UPnP probe: no gateway (" + (System.currentTimeMillis() - t0) + " ms)");
                    return;
                }
                String ext = Upnp.externalIp(g);
                System.out.println("[S1mp1e] UPnP probe: gateway " + g.service() + ", local " + g.localIp() + ", external "
                        + (ext == null ? "none" : Upnp.isPrivate(ext) ? "private" : "public") + " (" + (System.currentTimeMillis() - t0) + " ms)");
            } catch (Throwable e) {
                System.out.println("[S1mp1e] UPnP probe failed: " + Upnp.reason(e));
            }
        }, "S1mp1e UPnP probe");
        t.setDaemon(true);
        t.start();
    }

    // ================================================================ 拷貝

    public static void copy(String s) {
        if (s == null || s.isEmpty()) return;
        Minecraft.getInstance().keyboardHandler.setClipboard(s);
        copiedWhat = s;
        copiedAt = System.currentTimeMillis();
    }

    /** 剛拷貝過這個（1.5 秒內）。 */
    public static boolean justCopied(String s) {
        return s != null && s.equals(copiedWhat) && System.currentTimeMillis() - copiedAt < 1500L;
    }

    // ================================================================ 暫停選單的「邀請朋友」

    /** 暫停選單（單人世界、顯示選單時）的右上角：玻璃膠囊「邀請朋友」，點了打開邀請的 sheet（同時開始邀請）。 */
    public static void addPauseButton(Screen pause, int w, int h, Consumer<AbstractWidget> add) {
        if (!available()) return;
        float u = px(1f);
        String label = published() ? "邀請中" : "邀請朋友";
        int bh = Math.round(44f * u), bw = Math.round((16f + 18f + 8f + 18f) * u + GlassFont.width(label));
        add.accept(new Chip(w - Math.round(24f * u) - bw, Math.round(22f * u), bw, bh, Component.literal(label),
                in -> Minecraft.getInstance().gui.setScreen(new InviteScreen(pause))));
    }

    /** 「邀請朋友」膠囊：分享符號 18 pt 在 16 pt 處，字在 42 pt 處；邀請中時符號前面一個綠點。 */
    static final class Chip extends TitleWidgets.LensButton {
        Chip(int x, int y, int w, int h, Component label, Consumer<InputWithModifiers> action) {
            super(x, y, w, h, label, false, action);
        }

        @Override
        protected void content(GuiGraphicsExtractor g, float u) {
            float h = getHeight(), x = getX(), y = getY(), gs = 18f * u;
            SfIcons.drawGlyph(g, "s1.share", x + 16f * u, y + (h - gs) / 2f - 1f * u, x + 16f * u + gs, y + (h + gs) / 2f - 1f * u,
                    TitleWidgets.argb(0xFFFFFF, this.alpha));
            if (published()) {
                float d = 7f * u, cx = x + 16f * u + gs, cy = y + (h - gs) / 2f;
                GlassWidgets.fillRound(g, cx - d / 2f, cy - d / 2f, cx + d / 2f, cy + d / 2f, 0xFF30D158, d / 2f);
            }
            GlassFont.draw(g, getMessage().getString(), x + 42f * u, y + (h - GlassWidgets.fontH()) / 2f, 0xFFFFFF, this.alpha, false);
        }
    }
}
