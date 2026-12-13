package dev.s1mp1e.client.invite;

import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;

/**
 * 遊戲一開始、任何模組的 main 入口之前：Geyser 的設定檔已經在（上次遊戲寫的）就先把 auth-type 改成 floodgate
 * （{@link GeyserConfig}，沒有 Minecraft 類別：preLaunch 不能先載入遊戲的類別），不管 Geyser 是開遊戲時還是開放世界時才讀設定都來得及。
 */
public final class InvitePreLaunch implements PreLaunchEntrypoint {
    @Override
    public void onPreLaunch() {
        GeyserConfig.ensureFloodgateAuth();
    }
}
