package dev.s1mp1e.client.module;

import dev.s1mp1e.client.Module;
import dev.s1mp1e.client.Setting;
import dev.s1mp1e.client.post.MotionBlur;

/**
 * Motion blur (Lunar / Feather / Badlion "Motion Blur"): every frame of the world is blended with the frames before it,
 * so a fast turn smears the way a camera shutter does. The HUD, screens and the liquid glass stay sharp: the blend runs
 * after the world, its entity outlines and post effects, and before the GUI ({@code CameraTransformer}'s splice in
 * {@code EntityRenderer.updateCameraAndRender} → {@code CameraHooks.motionBlur()} → {@link MotionBlur#apply()}).
 * {@code Blur strength} is the weight of the previous frame at 60 FPS; each frame uses {@code strength^(dt * 60)}, so
 * the trail lasts as long at 60 FPS as at 600. Off by default and free while off; on, it costs two full-screen passes a
 * frame and one RGBA16F texture the size of the window.
 */
public final class MotionBlurModule extends Module {
    public final Setting strength = add(Setting.number("Blur strength", 0.5D, 0.0D, 0.9D));

    private static MotionBlurModule instance;

    public MotionBlurModule() {
        super("MotionBlur", "Visual");
        instance = this;
    }

    public static boolean active() {
        MotionBlurModule m = instance;
        return m != null && m.enabled;
    }

    /** Weight of the previous frame at 60 FPS, 0..0.9 (0 = no blur). */
    public static float strength() {
        MotionBlurModule m = instance;
        return m == null ? 0.5F : (float) Math.max(0.0D, Math.min(0.9D, m.strength.doubleValue));
    }

    @Override
    public void onDisable() {
        MotionBlur.release();
    }
}
