package dev.s1mp1e.client.invite;

import dev.s1mp1e.client.gui.ios.IosListScreen;
import dev.s1mp1e.client.gui.ios.IosSpec;
import dev.s1mp1e.client.gui.widget.ToggleWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * 「邀請朋友」：從暫停選單打開的 iOS sheet（IosListScreen，不是分頁：右上角關閉鈕）。打開的時候世界就對外開放（一鍵），
 * 內容即時更新：
 * <ul>
 *   <li>Java 版：e4mc 配的網址、拷貝網址；註腳說朋友在哪裡貼、只有正版帳號進得來；</li>
 *   <li>基岩版（裝了 Geyser 才有）：同一個網路的位址、「讓外網的朋友加入」（UPnP，預設關）、外網位址；</li>
 *   <li>停止邀請（紅字）。</li>
 * </ul>
 */
public final class InviteScreen extends IosListScreen {
    private static final int TINT = IosSpec.TINT & 0xFFFFFF, RED = IosSpec.RED & 0xFFFFFF;

    public InviteScreen(Screen parent) {
        super(Component.literal("邀請朋友"), parent);
    }

    @Override
    protected String memoryId() {
        return "invite";
    }

    /** 打開後畫完兩幀才開始邀請（一鍵）：Geyser 在對外開放的那一刻、在繪圖執行緒上啟動（第一次要好幾秒），先讓 sheet 和「正在建立連結…」出來。 */
    private int startFrames = -1;

    @Override
    protected boolean onShow() {
        if (!Invite.published()) startFrames = 0;
        return true;
    }

    @Override
    public void extractRenderState(net.minecraft.client.gui.GuiGraphicsExtractor g) {
        int mx = g.mouseX(); int my = g.mouseY(); float a = g.partialTicks();
        super.extractRenderState(g);
        if (startFrames >= 0 && ++startFrames >= 3) {
            startFrames = -1;
            Invite.start();
        }
    }

    @Override
    protected void build(List<Group> out) {
        // Java 版：中繼網址
        Group java = new Group("Java 版");
        java.add(new Node("address", "網址").value(InviteScreen::addressText));
        java.add(new Node("copy", "拷貝網址").tint(TINT).enabled(() -> Invite.domain() != null)
                .value(() -> Invite.justCopied(Invite.domain()) ? "已拷貝" : "")
                .action(() -> Invite.copy(Invite.domain())));
        java.footer(InviteScreen::javaFooter);
        out.add(java);
        // 基岩版：Geyser 的入口
        if (Invite.geyser()) {
            Group be = new Group("基岩版");
            be.add(new Node("lan", "同一個網路").value(InviteScreen::lanText)
                    .action(() -> Invite.copy(lanText())));
            be.add(new Node("upnp", "讓外網的朋友加入").widget(new ToggleWidget(new ToggleWidget.BoolBind() {
                @Override
                public boolean get() {
                    return Invite.upnpOn();
                }

                @Override
                public void set(boolean v) {
                    Invite.setUpnp(v);
                }
            })));
            be.add(new Node("wan", "外網位址").enabled(Invite::upnpOn).value(Invite::upnpText)
                    .action(() -> {
                        String t = Invite.upnpText();
                        if (t != null && t.matches("[0-9.]+:\\d+")) Invite.copy(t);
                    }));
            be.footer(InviteScreen::bedrockFooter);
            out.add(be);
        }
        // 停止
        Group stop = new Group(null);
        stop.add(new Node("stop", "停止邀請").tint(RED).enabled(Invite::published).action(() -> {
            Invite.stop();
            onClose();
        }));
        stop.footer(() -> "朋友會被請出你的世界，網址也會失效。");
        out.add(stop);
    }

    private static String addressText() {
        return switch (Invite.relay()) {
            case READY -> Invite.domain();
            case STARTING -> "正在建立連結…";
            case FAILED -> "連不上中繼伺服器";
            case MISSING -> "沒有安裝 e4mc";
            case OFF -> "尚未開始";
        };
    }

    private static String javaFooter() {
        return switch (Invite.relay()) {
            case MISSING -> "沒有安裝 e4mc，只有同一個網路的朋友能在「多人遊戲」看到你的世界。";
            case FAILED -> "連不到 e4mc 的中繼伺服器，請稍後再打開一次。同一個網路的朋友還是能在「多人遊戲」看到你的世界。";
            default -> "把網址傳給朋友：在「多人遊戲」右上角的 ⋯ 選「加入朋友…」就會自動貼上。只有正版帳號能加入。";
        };
    }

    private static String lanText() {
        String ip = Invite.lanIp();
        if (!Invite.published()) return "—";
        return (ip == null ? "這台電腦的 IP" : ip) + ":" + Invite.bedrockPort();
    }

    private static String bedrockFooter() {
        String s = "手機、主機、Windows 版的朋友用 Xbox 帳號登入就能進來";
        s += Invite.floodgate() ? "，不需要 Java 版。" : "（沒有安裝 Floodgate：他們還需要 Java 版帳號）。";
        s += "同一個網路：在「伺服器」分頁新增伺服器，位址和連接埠填上面那一行。外網：打開開關，用路由器的 UPnP 開這個連接埠"
                + "（TCP 和 UDP），停止邀請或離開世界時會關回去。第一次會跳出 Windows 防火牆的詢問，請按「允許存取」。";
        return s;
    }
}
