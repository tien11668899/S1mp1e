package dev.s1mp1e.client.title;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.SharedConstants;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DirectJoinServerScreen;
import net.minecraft.client.gui.screens.FaviconTexture;
import net.minecraft.client.gui.screens.ManageServerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.ServerList;
import net.minecraft.client.multiplayer.ServerStatusPinger;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.network.EventLoopGroupHolder;

import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 「多人遊戲」頁（啟動器「世界」頁的伺服器：App Store 式的列，MOTD、人數 · 延遲 · 版本，右邊「加入」）。右上角 + 新增伺服器、
 * ⋯（加入朋友…、直接連線…、重新整理）；點一列（或右鍵）出現選單：加入、編輯…、刪除…。偵測伺服器和原版清單一樣（同一個 pinger）。
 */
public final class ServersPage extends TabPage {
    private static final ExecutorService PING = Executors.newFixedThreadPool(5, r -> {
        Thread t = new Thread(r, "S1mp1e server ping");
        t.setDaemon(true);
        return t;
    });

    private final ServerList servers;
    private final ServerStatusPinger pinger = new ServerStatusPinger();
    private final Map<ServerData, FaviconTexture> icons = new IdentityHashMap<>();
    private final Map<ServerData, byte[]> shownIcon = new IdentityHashMap<>();
    private float clickX, clickY;
    private boolean left;

    public ServersPage() {
        super(Component.translatable("menu.multiplayer"), TitleTabs.SERVERS);
        servers = new ServerList(net.minecraft.client.Minecraft.getInstance());
        servers.load();
    }

    @Override
    protected void topButtons() {
        topButton(0, "s1.plus", Component.translatable("selectServer.add"), in -> add());
        TitleWidgets.IconButton more = topButton(1, "s1.ellipsis", Component.literal("更多"), in -> { });
        more.setAction(in -> openMenu(new float[] {more.getX(), more.getY(), more.getX() + more.getWidth(), more.getY() + more.getHeight()},
                new String[] {"加入朋友…", "直接連線…", "—", "重新整理"}, k -> {
                    if (k == 0) joinFriend();
                    else if (k == 1) direct();
                    else if (k == 3) refresh();
                }));
    }

    @Override
    protected void init() {
        super.init();
        if (left) {
            // 從原版的小畫面回來：之前的偵測被 removed() 停掉了，重來
            for (int i = 0; i < servers.size(); i++) {
                ServerData sd = servers.get(i);
                if (sd.state() == ServerData.State.PINGING) sd.setState(ServerData.State.INITIAL);
            }
            left = false;
        }
    }

    @Override
    public void tick() {
        super.tick();
        pinger.tick();
    }

    @Override
    public void removed() {
        super.removed();
        pinger.removeAll();
        left = true;
    }

    @Override
    protected String subtitle() {
        return servers.size() + " 個伺服器";
    }

    @Override
    protected float content(GuiGraphicsExtractor g, float x, float w, float y, int mx, int my) {
        if (servers.size() == 0) return empty(g, x, w, y, "還沒有伺服器：右上角的 + 新增一個");
        List<Lockup> items = new ArrayList<>(servers.size());
        for (int i = 0; i < servers.size(); i++) {
            ServerData sd = servers.get(i);
            ping(sd);
            String l2, l3;
            switch (sd.state()) {
                case SUCCESSFUL, INCOMPATIBLE -> {
                    String motd = firstLine(sd.motd);
                    l2 = motd.isEmpty() ? sd.ip : motd;
                    String ver = sd.version == null ? "" : firstLine(sd.version);
                    l3 = (sd.status == null ? "" : sd.status.getString() + " 人 · ") + sd.ping + " ms" + (ver.isEmpty() ? "" : " · " + ver);
                }
                case UNREACHABLE -> {
                    l2 = firstLine(sd.motd);
                    l3 = sd.ip;
                }
                default -> {
                    l2 = "連線中…";
                    l3 = sd.ip;
                }
            }
            items.add(new Lockup(icon(sd), 64, "s1.server", sd.name, l2, l3, "加入", false));
        }
        return lockups(g, x, w, y, items, mx, my);
    }

    /** 第一行、去掉原版的顏色碼（iOS 的次要文字一律同一個顏色）。 */
    private static String firstLine(Component c) {
        if (c == null) return "";
        String s = net.minecraft.ChatFormatting.stripFormatting(c.getString());
        s = s == null ? "" : s.trim();
        int n = s.indexOf('\n');
        return (n >= 0 ? s.substring(0, n) : s).trim();
    }

    /** 和原版的清單一樣：第一次畫到時在背景偵測。 */
    private void ping(ServerData sd) {
        if (sd.state() != ServerData.State.INITIAL) return;
        sd.setState(ServerData.State.PINGING);
        sd.motd = CommonComponents.EMPTY;
        sd.status = CommonComponents.EMPTY;
        PING.submit(() -> {
            try {
                pinger.pingServer(sd, () -> minecraft.execute(servers::save), () -> sd.setState(
                        sd.protocol == SharedConstants.getCurrentVersion().protocolVersion() ? ServerData.State.SUCCESSFUL : ServerData.State.INCOMPATIBLE),
                        EventLoopGroupHolder.remote(minecraft.options.useNativeTransport()));
            } catch (UnknownHostException e) {
                sd.setState(ServerData.State.UNREACHABLE);
                sd.motd = Component.translatable("multiplayer.status.cannot_resolve");
            } catch (Exception e) {
                sd.setState(ServerData.State.UNREACHABLE);
                sd.motd = Component.translatable("multiplayer.status.cannot_connect");
            }
        });
    }

    /** 伺服器圖示（伺服器回傳的 64 × 64；變了就重新上傳）。 */
    private Identifier icon(ServerData sd) {
        byte[] b = sd.getIconBytes();
        if (b == null) return null;
        FaviconTexture t = icons.get(sd);
        if (t != null && Arrays.equals(shownIcon.get(sd), b)) return t.textureLocation();
        try {
            NativeImage img = NativeImage.read(b);
            if (img.getWidth() != 64 || img.getHeight() != 64) {
                img.close();
                return null;
            }
            if (t == null) {
                t = FaviconTexture.forServer(minecraft.getTextureManager(), sd.ip);
                icons.put(sd, t);
            }
            t.upload(img);
            shownIcon.put(sd, b);
            return t.textureLocation();
        } catch (Throwable e) {
            return null;
        }
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        clickX = (float) event.x();
        clickY = (float) event.y();
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    protected void buttonClicked(int i) {
        if (i < servers.size()) join(servers.get(i));
    }

    @Override
    protected void rowClicked(int i, float[] rect, boolean secondary) {
        if (i >= servers.size()) return;
        ServerData sd = servers.get(i);
        float h = 12f * u();
        openMenu(new float[] {clickX - h, clickY - h, clickX + h, clickY + h}, new String[] {"加入", "編輯…", "—", "! 刪除…"}, k -> {
            switch (k) {
                case 0 -> join(sd);
                case 1 -> edit(sd);
                case 3 -> delete(sd);
                default -> { }
            }
        });
    }

    private void join(ServerData sd) {
        ConnectScreen.startConnecting(this, minecraft, ServerAddress.parseString(sd.ip), sd, false, null);
    }

    private void add() {
        ServerData sd = new ServerData(I18n.get("selectServer.defaultName"), "", ServerData.Type.OTHER);
        minecraft.gui.setScreen(new ManageServerScreen(this, Component.translatable("manageServer.add.title"), ok -> {
            if (ok) {
                ServerData hidden = servers.unhide(sd.ip);
                if (hidden != null) {
                    hidden.copyNameIconFrom(sd);
                } else {
                    servers.add(sd, false);
                }
                servers.save();
            }
            minecraft.gui.setScreen(this);
        }, sd));
    }

    private void edit(ServerData orig) {
        ServerData sd = new ServerData(orig.name, orig.ip, ServerData.Type.OTHER);
        sd.copyFrom(orig);
        minecraft.gui.setScreen(new ManageServerScreen(this, Component.translatable("manageServer.edit.title"), ok -> {
            if (ok) {
                orig.copyNameIconFrom(sd);
                orig.ip = sd.ip;
                orig.setState(ServerData.State.INITIAL);
                servers.save();
            }
            minecraft.gui.setScreen(this);
        }, sd));
    }

    private void delete(ServerData sd) {
        minecraft.gui.setScreen(new ConfirmScreen(yes -> {
            if (yes) {
                servers.remove(sd);
                servers.save();
            }
            minecraft.gui.setScreen(this);
        }, Component.translatable("selectServer.deleteQuestion"), Component.translatable("selectServer.deleteWarning", sd.name),
                Component.translatable("selectServer.deleteButton"), CommonComponents.GUI_CANCEL));
    }

    /**
     * 加入朋友：朋友在「邀請朋友」拷給你的網址（e4mc 的 xxx.e4mc.link 或 IP:連接埠）還在剪貼簿裡的話先填好，打開直接連線，
     * 按「加入伺服器」就進去（伺服器一樣要驗證正版帳號）。
     */
    private void joinFriend() {
        String clip = "";
        try {
            clip = minecraft.keyboardHandler.getClipboard().trim();
        } catch (Throwable ignored) {
        }
        if (!clip.isEmpty() && clip.length() <= 253 && clip.chars().noneMatch(Character::isWhitespace) && ServerAddress.isValidAddress(clip)) {
            minecraft.options.lastMpIp = clip;
        }
        direct();
    }

    private void direct() {
        ServerData sd = new ServerData(I18n.get("selectServer.defaultName"), "", ServerData.Type.OTHER);
        minecraft.gui.setScreen(new DirectJoinServerScreen(this, ok -> {
            if (ok) {
                ServerData existing = servers.get(sd.ip);
                if (existing != null) {
                    sd.copyNameIconFrom(existing);
                } else {
                    servers.add(sd, true);
                    servers.save();
                }
                join(sd);
            } else {
                minecraft.gui.setScreen(this);
            }
        }, sd));
    }

    private void refresh() {
        pinger.removeAll();
        servers.load();
        for (int i = 0; i < servers.size(); i++) servers.get(i).setState(ServerData.State.INITIAL);
    }
}
