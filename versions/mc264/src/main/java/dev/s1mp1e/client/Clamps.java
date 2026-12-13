package dev.s1mp1e.client;

/**
 * Minecraft's old {@code Mth.clamp} (removed in 26.4): {@code value < min ? min : min(value, max)}. Unlike
 * {@link Math#clamp} it never throws when {@code min > max} (a layout squeezed below its minimum just gets {@code min}).
 */
public final class Clamps {
    private Clamps() {
    }

    public static int clamp(int value, int min, int max) {
        return value < min ? min : Math.min(value, max);
    }

    public static long clamp(long value, long min, long max) {
        return value < min ? min : Math.min(value, max);
    }

    public static float clamp(float value, float min, float max) {
        return value < min ? min : Math.min(value, max);
    }

    public static double clamp(double value, double min, double max) {
        return value < min ? min : Math.min(value, max);
    }
}
