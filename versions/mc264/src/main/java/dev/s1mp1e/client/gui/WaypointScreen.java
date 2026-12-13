package dev.s1mp1e.client.gui;

import dev.s1mp1e.client.gui.ios.IosSpec;
import dev.s1mp1e.client.gui.ios.IosSplitScreen;
import dev.s1mp1e.client.gui.widget.IconPickerWidget;
import dev.s1mp1e.client.gui.widget.PullDownWidget;
import dev.s1mp1e.client.gui.widget.TextFieldWidget;
import dev.s1mp1e.client.gui.widget.ToggleWidget;
import dev.s1mp1e.client.waypoint.Waypoint;
import dev.s1mp1e.client.waypoint.WaypointIcons;
import dev.s1mp1e.client.waypoint.Waypoints;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;

/**
 * 路徑點管理（Xaero 的路徑點選單的行為，畫成和其他設定同一套的 iPad 分欄）：側邊欄依維度分組列出這個世界的路徑點，
 * 最上面一項「新增路徑點」在腳下建一個；右邊改名稱、顏色、顯示、座標，設為家，刪除。改了立刻存（{@link Waypoints}）。
 */
public final class WaypointScreen extends IosSplitScreen {

    /** 側邊欄最上面的「新增」（點了就建一個、選它）。 */
    private static final Object ADD = new Object();

    private final List<String> dims = new ArrayList<String>();
    private final List<List<Object>> items = new ArrayList<List<Object>>();
    private int builtVersion = -1;

    public WaypointScreen(Screen parent, Waypoint focus) {
        super(Component.literal("路徑點"), parent);
        rebuildModel();
        if (focus != null) focusOnOpen(focus);
    }

    /** 從存放重建側邊欄（目前的維度排第一組，「新增」在它最上面）。 */
    private void rebuildModel() {
        builtVersion = Waypoints.version;
        dims.clear();
        items.clear();
        String here = Waypoints.dimOf(Minecraft.getInstance());
        dims.add(here);
        List<Object> first = new ArrayList<Object>();
        first.add(ADD);
        items.add(first);
        for (Waypoint w : Waypoints.all()) {
            int i = dims.indexOf(w.dim);
            if (i < 0) {
                dims.add(w.dim);
                items.add(new ArrayList<Object>());
                i = dims.size() - 1;
            }
            items.get(i).add(w);
        }
    }

    @Override protected void onShow() {
        if (builtVersion != Waypoints.version) rebuildModel();
    }

    @Override protected void onTick() {
        // 別的地方改了路徑點（臨時點走到被刪、死掉多一個死亡點）：側邊欄跟著變
        if (builtVersion != Waypoints.version) {
            rebuildModel();
            if (selected instanceof Waypoint w && !Waypoints.all().contains(w)) selectItem(firstItem());
        }
    }

    private Object firstItem() {
        for (List<Object> l : items) for (Object o : l) if (o != ADD) return o;
        return ADD;
    }

    static String dimName(String dim) {
        switch (dim) {
            case "minecraft:overworld": return "主世界";
            case "minecraft:the_nether": return "地獄";
            case "minecraft:the_end": return "終界";
            default: return dim;
        }
    }

    // ---- 側邊欄 ----
    @Override protected int sectionCount() { return dims.size(); }
    @Override protected String sectionLabel(int section) { return dimName(dims.get(section)); }
    @Override protected List<?> sectionItems(int section) { return items.get(section); }
    @Override protected int sectionOf(Object item) {
        for (int i = 0; i < items.size(); i++) if (items.get(i).contains(item)) return i;
        return -1;
    }
    @Override protected String itemLabel(Object item) {
        if (item == ADD) return "＋ 新增路徑點";
        Waypoint w = (Waypoint) item;
        return w.kind == Waypoint.Kind.HOME && !"家".equals(w.name) ? "家 · " + w.name : w.name;
    }
    @Override protected String itemTitle(Object item) { return item == ADD ? "新增路徑點" : ((Waypoint) item).name; }
    @Override protected String itemId(Object item) {
        if (item == ADD) return "add";
        Waypoint w = (Waypoint) item;
        return w.dim + "|" + w.created;
    }
    @Override protected Object itemById(String id) {
        if ("add".equals(id)) return null;
        for (List<Object> l : items) for (Object o : l) if (o != ADD && itemId(o).equals(id)) return o;
        return null;
    }
    @Override protected boolean isLink(Object item) { return item == ADD; }
    @Override protected String memoryId() { return "waypoints"; }

    @Override protected boolean openItem(Object item) {
        if (item != ADD) return false;
        Waypoint w = Waypoints.addHere(Minecraft.getInstance());
        rebuildModel();
        if (w != null) selectItem(w);
        return true;
    }

    @Override protected boolean itemMatches(Object item, String q) {
        return item != ADD && ((Waypoint) item).name.toLowerCase(java.util.Locale.ROOT).contains(q);
    }

    // ---- 右邊 ----
    @Override protected void buildDetail(Object item, List<Section> out) {
        if (item == ADD || !(item instanceof Waypoint w)) return;
        Section main = new Section(null);
        main.add(new Row("名稱", new TextFieldWidget(new TextFieldWidget.Model() {
            @Override public String get() { return w.name; }
            @Override public void set(String v) {
                String s = v.trim();
                if (!s.isEmpty() && !s.equals(w.name)) { w.name = s; Waypoints.changed(); }
            }
        }, false, 32)));
        main.add(new Row("顏色", new PullDownWidget(new PullDownWidget.Model() {
            @Override public String[] labels() { return Waypoint.COLOUR_NAMES; }
            @Override public int selected() {
                for (int i = 0; i < Waypoint.COLOURS.length; i++) if (Waypoint.COLOURS[i] == w.colour) return i;
                return -1;
            }
            @Override public void pick(int index) {
                if (index >= 0 && index < Waypoint.COLOURS.length) { w.colour = Waypoint.COLOURS[index]; Waypoints.changed(); }
            }
        })));
        main.add(new Row("在地圖和世界中顯示", new ToggleWidget(new ToggleWidget.BoolBind() {
            @Override public boolean get() { return w.visible; }
            @Override public void set(boolean v) { w.visible = v; Waypoints.changed(); }
        })));
        out.add(main);

        // 圖示：一格格的圓（iOS「提醒事項」選清單圖示那樣），點一下就換；滑鼠停在上面時提示名稱
        Section icons = new Section("圖示");
        IconPickerWidget.Model im = new IconPickerWidget.Model() {
            @Override public String selected() { return WaypointIcons.effective(w); }
            @Override public void pick(String id) {
                if (!id.equals(WaypointIcons.effective(w)) || w.icon == null) { w.icon = id; Waypoints.changed(); }
            }
            @Override public int colour() { return w.colour; }
            @Override public String letter() { return w.glyph(); }
        };
        int per = 7;
        for (int from = 0; from < WaypointIcons.IDS.length; from += per) {
            IconPickerWidget p = new IconPickerWidget(im, from, from + per, per);
            icons.add(new Row("", p).tooltip(p::hoverName));
        }
        out.add(icons);

        Section pos = new Section("座標");
        pos.add(new Row("X", coord(w, 0)));
        pos.add(new Row("Y", coord(w, 1)));
        pos.add(new Row("Z", coord(w, 2)));
        pos.add(new Row("改成目前的位置", null).action(() -> {
            LocalPlayer p = Minecraft.getInstance().player;
            if (p == null) return;
            w.x = p.getBlockX();
            w.y = p.getBlockY();
            w.z = p.getBlockZ();
            Waypoints.changed();
        }).enabled(() -> w.dim.equals(Waypoints.dimOf(Minecraft.getInstance()))));
        out.add(pos);

        Section act = new Section(null);
        if (w.kind != Waypoint.Kind.HOME) {
            act.add(new Row("設為家", null).action(() -> {
                Waypoints.makeHome(w);
                rebuildModel();
                rebuildDetail();
            }).enabled(() -> w.dim.equals(Waypoints.dimOf(Minecraft.getInstance()))));
        }
        act.add(new Row("刪除路徑點", null).tint(IosSpec.RED).action(() -> {
            Waypoints.remove(w);
            rebuildModel();
            selectItem(firstItem());
        }));
        out.add(act);
    }

    /** X／Y／Z 的數字欄位。 */
    private static TextFieldWidget coord(Waypoint w, int axis) {
        return new TextFieldWidget(new TextFieldWidget.Model() {
            @Override public String get() { return String.valueOf(axis == 0 ? w.x : axis == 1 ? w.y : w.z); }
            @Override public void set(String v) {
                try {
                    int n = Integer.parseInt(v.trim());
                    if (axis == 0) w.x = n;
                    else if (axis == 1) w.y = n;
                    else w.z = n;
                    Waypoints.changed();
                } catch (NumberFormatException ignored) {}
            }
        }, true, 9);
    }
}
