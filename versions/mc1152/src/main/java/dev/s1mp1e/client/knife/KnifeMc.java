package dev.s1mp1e.client.knife;

import dev.s1mp1e.client.gui.KnifeInventoryScreen;
import dev.s1mp1e.glass.mixin.NativeImageAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.sound.AudioStream;
import net.minecraft.client.sound.Channel;
import net.minecraft.client.sound.SoundEngine;
import net.minecraft.client.sound.SoundManager;
import net.minecraft.client.sound.SoundSystem;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.client.util.InputUtil;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.SwordItem;
import net.minecraft.sound.SoundCategory;
import net.minecraft.util.Arm;
import net.minecraft.util.Identifier;
import net.minecraft.util.Util;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.hit.HitResult;
import org.joml.Matrix4f;
import org.lwjgl.BufferUtils;

import javax.sound.sampled.AudioFormat;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.file.Path;

/**
 * The Minecraft calls of the CS2 knife that differ between versions — this is 1.15.2's (yarn 1.15.2+build.17, every
 * member javap-verified). The rest of {@code client.knife} is the same source on 1.13.2-1.16.5 (the renderers come in
 * two families: MatrixStack + VertexConsumer on 1.15.2 / 1.16.5, fixed-function GL on 1.13.2 / 1.14.4); a port to
 * another version starts by rewriting this class.
 */
public final class KnifeMc {
    private KnifeMc() {}

    /** Packed overlay UV of an un-hurt entity, staged into the vertices for the entity vertex format. */
    public static final int OVERLAY_UV = OverlayTexture.DEFAULT_UV;

    public static Identifier id(String namespace, String path) {
        return new Identifier(namespace, path);
    }

    public static Path gameDir() {
        return MinecraftClient.getInstance().runDirectory.toPath();
    }

    /** Monotonic nanoseconds (the GUI motion clock). */
    public static long nanos() {
        return Util.getMeasuringTimeNano();
    }

    // ---- images and textures ----------------------------------------------------------------------------------

    /** A PNG decoded to RGBA8 (any thread). */
    public static NativeImage readImage(InputStream in) throws IOException {
        return NativeImage.read(in);
    }

    /** An uninitialised RGBA8 image. */
    public static NativeImage newImage(int w, int h) {
        return new NativeImage(NativeImage.Format.RGBA, w, h, false);
    }

    /** The image's native pixel memory (for raw GL reads and uploads). */
    public static long pointer(NativeImage image) {
        return ((NativeImageAccessor) (Object) image).s1mp1e$pointer();
    }

    public static void writePng(NativeImage image, Path file) throws IOException {
        image.writeFile(file);
    }

    /** Registers {@code image} (the texture owns it from now on) as a bilinear, repeating texture. Render thread. */
    public static void registerTexture(Identifier id, NativeImage image) {
        MinecraftClient.getInstance().getTextureManager().registerTexture(id, new SmoothTexture(image));
    }

    /**
     * Drops a texture made by {@link #registerTexture}. This version's {@code TextureManager.destroyTexture} only deletes
     * the GL name (javap: {@code getTexture(id).getGlId()} -> TextureUtil), leaving the NativeImage (16 MB for a 2048²
     * skin) allocated, so an image-backed texture is closed instead: that frees the image and deletes the GL name.
     */
    public static void releaseTexture(Identifier id) {
        net.minecraft.client.texture.AbstractTexture t = MinecraftClient.getInstance().getTextureManager().getTexture(id);
        if (t instanceof NativeImageBackedTexture) ((NativeImageBackedTexture) t).close();
        else MinecraftClient.getInstance().getTextureManager().destroyTexture(id);
    }

    // ---- player and world -------------------------------------------------------------------------------------

    public static AbstractClientPlayerEntity player() {
        return MinecraftClient.getInstance().player;
    }

    /** 1.15.2 has no {@code minecraft:swords} item tag: a sword is the sword item class. */
    public static boolean holdingSword(PlayerEntity player) {
        return player.getMainHandStack().getItem() instanceof SwordItem;
    }

    public static int selectedSlot(PlayerEntity player) {
        return player.inventory.selectedSlot;
    }

    public static boolean leftHanded(PlayerEntity player) {
        return player.getMainArm() == Arm.LEFT;
    }

    public static boolean offHandEmpty(PlayerEntity player) {
        return player.getOffHandStack().isEmpty();
    }

    public static Identifier skinTexture(AbstractClientPlayerEntity player) {
        return player.getSkinTexture();
    }

    public static boolean slimSkin(AbstractClientPlayerEntity player) {
        return "slim".equals(player.getModel());
    }

    public static float yaw(Entity e) {
        return e.yaw;
    }

    /** The entity under the crosshair, or null. */
    public static Entity crosshairEntity() {
        HitResult hr = MinecraftClient.getInstance().crosshairTarget;
        return hr instanceof EntityHitResult ? ((EntityHitResult) hr).getEntity() : null;
    }

    /** Whether the crosshair is on a block. */
    public static boolean crosshairBlock() {
        HitResult hr = MinecraftClient.getInstance().crosshairTarget;
        return hr != null && hr.getType() == HitResult.Type.BLOCK;
    }

    public static boolean breakingBlock() {
        MinecraftClient mc = MinecraftClient.getInstance();
        return mc.interactionManager != null && mc.interactionManager.isBreakingBlock();
    }

    // ---- input and screens ------------------------------------------------------------------------------------

    public static boolean screenOpen() {
        return MinecraftClient.getInstance().currentScreen != null;
    }

    public static boolean lockerOpen() {
        return MinecraftClient.getInstance().currentScreen instanceof KnifeInventoryScreen;
    }

    public static void openLocker() {
        MinecraftClient.getInstance().openScreen(new KnifeInventoryScreen());
    }

    /** A GLFW key held down in the focused game window. */
    public static boolean keyDown(int glfwKey) {
        MinecraftClient mc = MinecraftClient.getInstance();
        return mc.isWindowFocused() && mc.getWindow() != null && InputUtil.isKeyPressed(mc.getWindow().getHandle(), glfwKey);
    }

    /** Drains the swap-hands key's clicks (so vanilla's swap loop sees none); true if it was pressed. */
    public static boolean swapHandsPressed() {
        boolean pressed = false;
        while (MinecraftClient.getInstance().options.keySwapHands.wasPressed()) pressed = true;
        return pressed;
    }

    // ---- sound ------------------------------------------------------------------------------------------------

    /** Master x Players volume from the options. */
    public static float playerVolume() {
        try {
            MinecraftClient mc = MinecraftClient.getInstance();
            return mc.options.getSoundVolume(SoundCategory.MASTER) * mc.options.getSoundVolume(SoundCategory.PLAYERS);
        } catch (Throwable t) {
            return 1f;
        }
    }

    private static final boolean SND_LOG = System.getenv("S1MP1E_SND_LOG") != null;
    private static boolean reflectTried;
    private static Channel channelAccess;
    private static Field soundEngineLoaded;
    private static SoundSystem soundEngine;

    /**
     * Streams decoded PCM onto one of the game's own OpenAL sources, acquired from the sound system's {@link Channel}
     * (which the engine already ticks and releases): listener-relative, no attenuation, like a viewmodel sound.
     * 1.15.2 (javap): {@code Channel.createSource(RunMode)} hands back the {@code SourceManager} straight away (the
     * source itself is made on the sound executor, which also runs {@code run(...)} afterwards, in order).
     */
    public static void playPcm(final byte[] pcm, final AudioFormat format, final float volume, final float pitch) {
        Channel ca = channels();
        if (ca == null) { if (SND_LOG) System.out.println("[S1mp1e] knife snd: no channel access"); return; }
        Channel.SourceManager handle = ca.createSource(SoundEngine.RunMode.STREAMING);
        if (handle == null) return;
        handle.run(source -> {
            try {
                source.setStream(new PcmStream(pcm, format));
                source.setRelative(true);
                source.disableAttenuation();
                source.setVolume(Math.min(1f, volume));
                source.setPitch(pitch);
                source.play();
            } catch (Throwable ignored) {
                source.stop();
            }
        });
    }

    private static synchronized Channel channels() {
        if (!reflectTried) {
            reflectTried = true;
            try {
                SoundManager sm = MinecraftClient.getInstance().getSoundManager();
                Field seF = findField(SoundManager.class, SoundSystem.class);
                seF.setAccessible(true);
                soundEngine = (SoundSystem) seF.get(sm);
                Field caF = findField(SoundSystem.class, Channel.class);
                caF.setAccessible(true);
                channelAccess = (Channel) caF.get(soundEngine);
                soundEngineLoaded = findBooleanField(SoundSystem.class);
                if (soundEngineLoaded != null) soundEngineLoaded.setAccessible(true);
            } catch (Throwable t) {
                System.out.println("[S1mp1e] knife sound channel access unavailable: " + t);
            }
        }
        // don't push onto a library that isn't initialised yet
        try {
            if (soundEngineLoaded != null && soundEngine != null && !soundEngineLoaded.getBoolean(soundEngine)) return null;
        } catch (Throwable ignored) {}
        return channelAccess;
    }

    private static Field findField(Class<?> owner, Class<?> type) {
        for (Field f : owner.getDeclaredFields()) if (type.isAssignableFrom(f.getType())) return f;
        throw new IllegalStateException("no " + type.getSimpleName() + " field on " + owner.getSimpleName());
    }

    /** The engine's one boolean field ({@code started} in yarn; intermediary names at run time), or null if unsure. */
    private static Field findBooleanField(Class<?> owner) {
        Field found = null;
        for (Field f : owner.getDeclaredFields()) {
            if (f.getType() != boolean.class || Modifier.isStatic(f.getModifiers())) continue;
            if (found != null) return null;
            found = f;
        }
        return found;
    }

    /**
     * Finite PCM stream over a decoded clip (null at EOF, as the streaming source expects). 1.15.2's AudioStream has
     * two reads (javap): {@code getBuffer()} (everything left; static sounds) and {@code method_19720(int)} (one
     * chunk; what {@code Source.setStream} / its refills call).
     */
    private static final class PcmStream implements AudioStream {
        private final byte[] pcm;
        private final AudioFormat format;
        private final int frame;
        private int pos;

        PcmStream(byte[] pcm, AudioFormat format) {
            this.pcm = pcm;
            this.format = format;
            this.frame = Math.max(1, format.getChannels() * (format.getSampleSizeInBits() / 8));
        }

        @Override public AudioFormat getFormat() { return format; }

        @Override public ByteBuffer getBuffer() {
            return method_19720(Math.max(0, pcm.length - pos));
        }

        @Override public ByteBuffer method_19720(int want) {
            int remain = pcm.length - pos;
            if (remain <= 0) return null;                       // EOF: the source stops pumping
            int n = Math.min(want, remain);
            n -= n % frame;                                     // keep whole sample frames
            if (n <= 0) return null;
            ByteBuffer bb = BufferUtils.createByteBuffer(n);      // GC-owned, like the ogg stream's (Source never frees them)
            bb.put(pcm, pos, n);
            bb.flip();
            pos += n;
            return bb;
        }

        @Override public void close() {}
    }

    // ---- matrices ---------------------------------------------------------------------------------------------

    private static final FloatBuffer F16 = BufferUtils.createFloatBuffer(16);

    /**
     * The stack's current pose as a JOML copy. 1.15.2's Mojang {@code Matrix4f} has no element getters; its
     * {@code writeToBuffer} puts {@code a_ij} at {@code j * 4 + i} (javap: {@code pack(i, j) = j * 4 + i}), i.e.
     * column-major, which is JOML's layout. Render thread only (shared scratch).
     */
    public static Matrix4f pose(MatrixStack ps) {
        F16.clear();
        ps.peek().getModel().writeToBuffer(F16);
        return new Matrix4f().set(F16);
    }

    /**
     * CS2 textures want a bilinear filter (their UVs tile — the upload's default REPEAT wrap — and nearest shimmers on
     * 2K textures). Every entity render layer asks its texture for nearest before it draws
     * ({@code RenderPhase.Texture}: {@code setFilter(false, false)}), so the filter is pinned here, no mipmaps.
     */
    static final class SmoothTexture extends NativeImageBackedTexture {
        SmoothTexture(NativeImage image) {
            super(image);
        }

        @Override
        public void setFilter(boolean bilinear, boolean mipmap) {
            super.setFilter(true, false);
        }
    }
}
