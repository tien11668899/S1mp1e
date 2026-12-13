package dev.s1mp1e.client.title;

import dev.s1mp1e.client.gui.ios.IosListScreen;
import dev.s1mp1e.client.invite.Invite;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DirectJoinServerScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.friends.FriendsOverlayScreen;
import net.minecraft.client.gui.screens.options.OnlineOptionsScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.server.LanServer;
import net.minecraft.client.server.LanServerDetection;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.storage.LevelSummary;

import java.util.ArrayList;
import java.util.List;

/**
 * 「連機」分頁：和朋友一起玩的所有功能，一頁 iOS 的 inset grouped 清單（和「選項」同一套 IosListScreen）。
 * <ul>
 *   <li>加入朋友：剪貼簿裡有朋友給的網址（e4mc 的 xxx.e4mc.link 或 IP:連接埠）就一鍵加入；或輸入位址；</li>
 *   <li>開放世界給朋友：選一個世界，進去就自動對外開放、跳出邀請的 sheet（{@link Invite#hostOnLoad}）；</li>
 *   <li>區域網路：同一個網路裡已經開放的世界（原版的 LAN 偵測），點了就加入；</li>
 *   <li>連機模組：e4mc（Java 版朋友的中繼）、Geyser（基岩版的入口）、Floodgate（基岩版用 Xbox 帳號登入）裝了沒、版本；</li>
 *   <li>Minecraft 好友：原版的好友名單。</li>
 * </ul>
 * 正版驗證一直開著：只有正版帳號（和用 Xbox 帳號的基岩版玩家）能進入。
 */
public final class ConnectPage extends IosListScreen {
    private static final int BLUE = 0x0091FF, GREEN = 0x30D158, ORANGE = 0xFF9230, INDIGO = 0x6D7CFF, TEAL = 0x00D2E0, GRAY = 0x8E8E93;

    private LanServerDetection.LanServerList lan;
    private LanServerDetection.LanServerDetector detector;
    private final List<LanServer> lanServers = new ArrayList<>();
    /** 剪貼簿裡像位址的字（沒有 = ""），每秒看一次。 */
    private String clip = "";
    private int clipTicks;
    /** 建內容時還沒上傳好的世界圖示：上傳好了重建一次。 */
    private boolean iconsPending;

    public ConnectPage(Screen parent) {
        super(Component.literal("連機"), parent);
    }

    @Override
    protected String memoryId() {
        return "connect";
    }

    @Override
    public int tabIndex() {
        return TitleTabs.CONNECT;
    }

    @Override
    protected boolean onShow() {
        Invite.cancelHost();   // 從「開放世界給朋友」取消回來：不要讓下一個載入的世界自動開放
        startLan();
        readClipboard();
        if (Worlds.cached == null) Worlds.load(minecraft).thenAccept(l -> minecraft.execute(this::rebuild));
        return true;
    }

    @Override
    protected void onTick() {
        if (++clipTicks >= 20) {
            clipTicks = 0;
            String before = clip;
            readClipboard();
            if (!before.equals(clip)) rebuild();
        }
        if (lan != null) {
            List<LanServer> d = lan.takeDirtyServers();
            if (d != null) {
                lanServers.clear();
                lanServers.addAll(d);
                rebuild();
            }
        }
        Worlds.uploadSome(minecraft, 4);
        if (iconsPending && clipTicks % 10 == 0) rebuild();
    }

    @Override
    public void removed() {
        if (detector != null) {
            detector.interrupt();
            detector = null;
        }
        super.removed();
    }

    private void startLan() {
        if (detector != null) return;
        try {
            lan = new LanServerDetection.LanServerList();
            detector = new LanServerDetection.LanServerDetector(lan);
            detector.start();
        } catch (Throwable t) {
            detector = null;
            System.out.println("[S1mp1e] connect: LAN detection unavailable: " + t);
        }
    }

    private void readClipboard() {
        String c = "";
        try {
            c = minecraft.keyboardHandler.getClipboard().trim();
        } catch (Throwable ignored) {
        }
        clip = !c.isEmpty() && c.length() <= 253 && c.chars().noneMatch(Character::isWhitespace) && c.contains(".")
                && ServerAddress.isValidAddress(c) ? c : "";
    }

    @Override
    protected void build(List<Group> out) {
        iconsPending = false;
        // 加入朋友
        Group join = new Group("加入朋友");
        join.add(new Node("join-clip", clip.isEmpty() ? "從剪貼簿加入" : "加入 " + clip).icon("s1.people", BLUE)
                .subtitle(() -> clip.isEmpty() ? "先拷貝朋友傳給你的網址" : clip.endsWith(".e4mc.link") ? "朋友的世界（e4mc 中繼）" : "剪貼簿裡的位址")
                .enabled(() -> !clip.isEmpty()).action(() -> join(clip)));
        join.add(new Node("join-type", "輸入位址…").icon("s1.plus", GRAY).open(this::typeAddress));
        join.footer(() -> "朋友在他的世界按「邀請朋友」後會拿到一個網址（xxx.e4mc.link），傳給你就能加入。只有正版帳號能進入。");
        out.add(join);
        // 開放世界給朋友
        Group host = new Group("開放世界給朋友");
        List<LevelSummary> worlds = Worlds.cached;
        if (worlds == null) {
            host.add(new Node("host-loading", "讀取中…").enabled(() -> false));
        } else if (worlds.isEmpty()) {
            host.add(new Node("host-create", "建立新的世界…").icon("s1.plus", GREEN)
                    .open(() -> CreateWorldScreen.openFresh(minecraft, () -> minecraft.gui.setScreen(this))));
        } else {
            int n = 0;
            for (LevelSummary s : worlds) {
                if (n++ >= 4) break;
                boolean ok = s.primaryActionActive() && !s.isDisabled();
                Node row = new Node("host#" + s.getLevelId(), s.getLevelName()).subtitle(() -> Worlds.line(s)).enabled(() -> ok)
                        .action(() -> host(s));
                Identifier icon = Worlds.icon(minecraft, s);
                if (icon != null) row.picture(icon, 64);
                else {
                    row.icon("s1.globe", GREEN);
                    iconsPending = true;
                }
                host.add(row);
            }
            host.add(new Node("host-all", "所有世界…").open(() -> TitleTabs.open(TitleTabs.WORLDS)));
        }
        host.footer(() -> "進入世界後會自動開放給朋友，並跳出要傳給朋友的網址（Java 版）和基岩版的位址。也可以在遊戲裡暫停，按右上角的「邀請朋友」。");
        out.add(host);
        // 區域網路
        Group lanGroup = new Group("區域網路");
        if (lanServers.isEmpty()) {
            lanGroup.add(new Node("lan-none", detector != null ? "正在尋找同一個網路的世界…" : "沒辦法偵測區域網路").enabled(() -> false));
        } else {
            for (int i = 0; i < lanServers.size(); i++) {
                LanServer ls = lanServers.get(i);
                String addr = ls.getAddress();
                lanGroup.add(new Node("lan#" + addr, ls.getMotd().isBlank() ? addr : ls.getMotd()).icon("s1.server", TEAL)
                        .subtitle(() -> addr).action(() -> join(addr)));
            }
        }
        lanGroup.footer(() -> "同一個網路裡、已經開放給朋友的世界會自動出現在這裡。");
        out.add(lanGroup);
        // 連機模組
        Group mods = new Group("連機模組");
        mods.add(new Node("mod-e4mc", "e4mc").icon("s1.globe", INDIGO).subtitle(() -> "Java 版朋友的中繼網址").value(() -> version("e4mc")));
        mods.add(new Node("mod-geyser", "Geyser").icon("s1.server", ORANGE).subtitle(() -> "基岩版朋友的入口").value(() -> version("geyser-fabric")));
        mods.add(new Node("mod-floodgate", "Floodgate").icon("s1.person", GREEN).subtitle(() -> "基岩版用 Xbox 帳號登入").value(() -> version("floodgate")));
        mods.footer(() -> "這三個模組由啟動器的推薦組合安裝。基岩版（手機、主機、Windows）的朋友：你開放世界後，用邀請畫面上的位址在「伺服器」"
                + "分頁新增伺服器。同一個網路的朋友第一次連進來時，Windows 防火牆會詢問，請按「允許存取」。");
        out.add(mods);
        // Minecraft 好友
        Group friends = new Group(null);
        friends.add(new Node("friends", "Minecraft 好友").icon("s1.person", BLUE).open(() ->
                OnlineOptionsScreen.confirmFriendsListEnabled(minecraft, () -> minecraft.gui.setScreen(new FriendsOverlayScreen(minecraft, this)), this)));
        friends.footer(() -> "Minecraft 的好友名單：加好友、看誰在線上。");
        out.add(friends);
    }

    private static String version(String id) {
        try {
            return FabricLoader.getInstance().getModContainer(id).map(c -> c.getMetadata().getVersion().getFriendlyString())
                    .map(v -> v.replace("-SNAPSHOT", "")).orElse("沒有安裝");
        } catch (Throwable t) {
            return "沒有安裝";
        }
    }

    /** 加入一個位址（e4mc 的網址、區域網路的 IP:連接埠）：原版的連線畫面，伺服器一樣驗證正版帳號。 */
    private void join(String addr) {
        if (addr == null || addr.isBlank() || !ServerAddress.isValidAddress(addr)) return;
        String name = addr.endsWith(".e4mc.link") ? "朋友的世界" : addr;
        ConnectScreen.startConnecting(this, minecraft, ServerAddress.parseString(addr), new ServerData(name, addr, ServerData.Type.OTHER), false, null);
    }

    /** 輸入位址：原版的直接連線（iOS 表單），剪貼簿裡有位址就先填好。 */
    private void typeAddress() {
        if (!clip.isEmpty()) minecraft.options.lastMpIp = clip;
        ServerData sd = new ServerData("朋友的世界", "", ServerData.Type.OTHER);
        minecraft.gui.setScreen(new DirectJoinServerScreen(this, ok -> {
            if (ok) join(sd.ip);
            else minecraft.gui.setScreen(this);
        }, sd));
    }

    /** 開放世界給朋友：進入這個世界，載入好就自動開放、跳出邀請的 sheet。 */
    private void host(LevelSummary s) {
        Invite.hostOnLoad();
        Worlds.play(minecraft, s, this);
    }

    // ---- 測試

    /** DevShot：每一組的列（id）。 */
    public String testSummary() {
        return testRows();
    }
}
