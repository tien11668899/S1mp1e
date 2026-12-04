package dev.s1mp1e.client.waypoint;

/**
 * 一個路徑點（{@link Waypoints} 存成 JSON）：名稱、方塊座標、維度、顏色、種類。
 *
 * <p>種類：一般（自己建的）、家（每個維度一個，房子圖示）、死亡點（死掉時自動記下）、臨時（快速標記，走到就消失）。
 */
public final class Waypoint {

    public enum Kind { NORMAL, HOME, DEATH, TEMP }

    /** Apple 系統色（深色模式），新路徑點依序輪流用。 */
    public static final int[] COLOURS = {
            0xFF0A84FF, 0xFF30D158, 0xFFFF9F0A, 0xFFFF375F, 0xFFBF5AF2, 0xFF64D2FF, 0xFFFFD60A, 0xFF5E5CE6 };
    public static final String[] COLOUR_NAMES = { "藍", "綠", "橘", "粉紅", "紫", "青", "黃", "靛" };
    public static final int HOME_COLOUR = 0xFF30D158, DEATH_COLOUR = 0xFFFF453A, TEMP_COLOUR = 0xFFF2F2F7;

    public String name;
    public int x, y, z;
    /** 維度 id，例如 minecraft:overworld。 */
    public String dim;
    public int colour;
    public Kind kind = Kind.NORMAL;
    /** 圖示（{@link WaypointIcons#IDS}）；null = 照種類的預設（家：房子、死亡點：骷髏、其他：名稱的第一個字）。 */
    public String icon;
    public boolean visible = true;
    public long created;
    /** 臨時點：玩家離開過 8 格以上才算「出發了」，之後走回 4 格內才刪（不存檔）。 */
    transient boolean armed;

    public Waypoint() {}

    public Waypoint(String name, int x, int y, int z, String dim, int colour, Kind kind) {
        this.name = name;
        this.x = x;
        this.y = y;
        this.z = z;
        this.dim = dim;
        this.colour = colour;
        this.kind = kind;
        this.created = System.currentTimeMillis();
    }

    /** 地圖上標記裡的那個字：家「家」、死亡點「×」、臨時「•」，其他是名稱的第一個字。 */
    public String glyph() {
        switch (kind) {
            case HOME: return "家";
            case DEATH: return "×";
            case TEMP: return "•";
            default:
                if (name == null || name.isEmpty()) return "?";
                int cp = name.codePointAt(0);
                return new String(Character.toChars(Character.toUpperCase(cp)));
        }
    }

    /** 到 (px, py, pz) 的直線距離（格）。 */
    public double distanceTo(double px, double py, double pz) {
        double dx = x + 0.5 - px, dy = y - py, dz = z + 0.5 - pz;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** 「120 m」「1.4 km」。 */
    public static String distanceText(double d) {
        if (d < 1000) return Math.round(d) + " m";
        return String.format(java.util.Locale.ROOT, "%.1f km", d / 1000.0);
    }
}
