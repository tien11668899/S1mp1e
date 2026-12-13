package dev.s1mp1e.client.title;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.EditWorldScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.LevelSummary;

import java.util.ArrayList;
import java.util.List;

/**
 * 「單人遊戲」頁（啟動器「世界」頁的存檔：App Store 式的列，右邊「開始」）。右上角 + 建立新的世界；點一列（或右鍵）出現選單：
 * 開始遊戲、編輯…、刪除…（紅字，原版的確認畫面）。
 */
public final class WorldsPage extends TabPage {
    private List<LevelSummary> worlds;
    private float clickX, clickY;

    public WorldsPage() {
        super(Component.translatable("menu.singleplayer"), TitleTabs.WORLDS);
    }

    @Override
    protected void topButtons() {
        topButton(0, "s1.plus", Component.translatable("selectWorld.create"),
                in -> CreateWorldScreen.openFresh(minecraft, () -> minecraft.gui.setScreen(this)));
    }

    @Override
    protected void init() {
        super.init();
        if (worlds == null) Worlds.load(minecraft).thenAccept(l -> minecraft.execute(() -> worlds = l));
    }

    @Override
    protected String subtitle() {
        return worlds == null ? "讀取中…" : worlds.size() + " 個世界";
    }

    @Override
    protected float content(GuiGraphicsExtractor g, float x, float w, float y, int mx, int my) {
        if (worlds == null) return empty(g, x, w, y, "讀取中…");
        if (worlds.isEmpty()) return empty(g, x, w, y, "還沒有世界：右上角的 + 建立一個");
        Worlds.uploadSome(minecraft, 4);
        List<Lockup> items = new ArrayList<>(worlds.size());
        for (LevelSummary s : worlds) {
            boolean ok = s.primaryActionActive() && !s.isDisabled();
            items.add(new Lockup(Worlds.icon(minecraft, s), 64, "s1.globe", s.getLevelName(), Worlds.line(s), s.getLevelId(),
                    ok ? "開始" : null, !ok));
        }
        return lockups(g, x, w, y, items, mx, my);
    }

    @Override
    public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent event, boolean doubleClick) {
        clickX = (float) event.x();
        clickY = (float) event.y();
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    protected void buttonClicked(int i) {
        if (worlds != null && i < worlds.size()) Worlds.play(minecraft, worlds.get(i), this);
    }

    @Override
    protected void rowClicked(int i, float[] rect, boolean secondary) {
        if (worlds == null || i >= worlds.size()) return;
        LevelSummary s = worlds.get(i);
        boolean ok = s.primaryActionActive() && !s.isDisabled();
        String[] items = {ok ? "開始遊戲" : "~ 開始遊戲", s.canEdit() ? "編輯…" : "~ 編輯…", "—", "! 刪除…"};
        float h = 12f * u();
        openMenu(new float[] {clickX - h, clickY - h, clickX + h, clickY + h}, items, k -> {
            switch (k) {
                case 0 -> Worlds.play(minecraft, s, this);
                case 1 -> Worlds.edit(minecraft, s, WorldsPage::new);
                case 3 -> Worlds.delete(minecraft, s, WorldsPage::new);
                default -> { }
            }
        });
    }
}
