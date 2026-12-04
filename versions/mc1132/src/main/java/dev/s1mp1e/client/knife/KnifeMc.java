package dev.s1mp1e.client.knife;

import com.mojang.blaze3d.platform.GlStateManager;
import dev.s1mp1e.client.gui.KnifeInventoryScreen;
import dev.s1mp1e.glass.compat.Mc1132;
import dev.s1mp1e.glass.mixin.NativeImageAccessor;
import net.minecraft.class_4277;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.options.HandOption;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.sound.SoundCategory;
import net.minecraft.client.sound.SoundManager;
import net.minecraft.client.sound.SoundSystem;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.client.texture.Texture;
import net.minecraft.client.texture.TextureManager;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.SwordItem;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.BlockHitResult;
import org.joml.Matrix4f;
import org.lwjgl.BufferUtils;
import org.lwjgl.openal.AL10;
import org.lwjgl.opengl.GL11;

import javax.sound.sampled.AudioFormat;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The Minecraft calls of the CS2 knife that differ between versions — this is 1.13.2's (legacy yarn 1.13.2+build.604,
 * every member javap-verified; several legacy names are misleading and are noted where used). The rest of
 * {@code client.knife} is the same source on 1.13.2-1.16.5 (the renderers come in two families: MatrixStack +
 * VertexConsumer on 1.15.2 / 1.16.5, fixed-function GL on 1.13.2 / 1.14.4 — this one; the image class is spelled
 * {@code class_4277} here); a port to another version starts by rewriting this class.
 */
public final class KnifeMc {
    private KnifeMc() {}

    /** 1.13.2 has no overlay texture; the staged overlay bytes are never read by the fixed-function draw. */
    public static final int OVERLAY_UV = 0;

    public static Identifier id(String namespace, String path) {
        return new Identifier(namespace, path);
    }

    public static Path gameDir() {
        return MinecraftClient.getInstance().runDirectory.toPath();
    }

    /** Monotonic nanoseconds (the GUI motion clock; what vanilla's own measuring clock reads). */
    public static long nanos() {
        return System.nanoTime();
    }

    // ---- images and textures ----------------------------------------------------------------------------------

    /** A PNG decoded to RGBA8 (any thread). Legacy yarn: {@code class_4277.method_19472(InputStream)} = NativeImage.read. */
    public static class_4277 readImage(InputStream in) throws IOException {
        return class_4277.method_19472(in);
    }

    /** An uninitialised RGBA8 image ({@code class_4277.class_4278.RGBA} = NativeImage.Format.RGBA). */
    public static class_4277 newImage(int w, int h) {
        return new class_4277(class_4277.class_4278.RGBA, w, h, false);
    }

    /** The image's native pixel memory (for raw GL reads and uploads). */
    public static long pointer(class_4277 image) {
        return ((NativeImageAccessor) (Object) image).s1mp1e$pointer();
    }

    /** {@code method_19474(Path)} = NativeImage.writeFile(Path). */
    public static void writePng(class_4277 image, Path file) throws IOException {
        image.method_19474(file);
    }

    /** Registers {@code image} (the texture owns it from now on) as a bilinear, repeating texture. Render thread. */
    public static void registerTexture(Identifier id, class_4277 image) {
        MinecraftClient.getInstance().getTextureManager().loadTexture(id, new SmoothTexture(image));   // = registerTexture
    }

    /**
     * Drops a texture made by {@link #registerTexture}. 1.13.2's {@code TextureManager.close(Identifier)} (=
     * destroyTexture) only deletes the GL name (javap: {@code getTexture(id).getGlId()} -> TextureUtil), leaving the
     * NativeImage (16 MB for a 2048² skin) allocated, so an image-backed texture is closed instead: that frees the
     * image and deletes the GL name.
     */
    public static void releaseTexture(Identifier id) {
        Texture t = MinecraftClient.getInstance().getTextureManager().getTexture(id);
        if (t instanceof NativeImageBackedTexture) ((NativeImageBackedTexture) t).close();
        else MinecraftClient.getInstance().getTextureManager().close(id);
    }

    /**
     * The GL name of a texture, or 0 (the fixed-function draw binds it raw, inside its attribute push). A resource
     * texture (a default skin) is only registered by its first bind, so an unknown one is bound once through the
     * TextureManager first — outside the push, where GlStateManager's cache follows it.
     */
    public static int glTexture(Identifier id) {
        if (id == null) return 0;
        TextureManager tm = MinecraftClient.getInstance().getTextureManager();
        Texture t = tm.getTexture(id);
        if (t == null) {
            tm.bindTexture(id);
            t = tm.getTexture(id);
        }
        return t == null ? 0 : t.getGlId();
    }

    // ---- player and world -------------------------------------------------------------------------------------

    public static AbstractClientPlayerEntity player() {
        return MinecraftClient.getInstance().player;
    }

    /** 1.13.2 has no {@code minecraft:swords} item tag: a sword is the sword item class. */
    public static boolean holdingSword(PlayerEntity player) {
        return player.getMainHandStack().getItem() instanceof SwordItem;
    }

    public static int selectedSlot(PlayerEntity player) {
        return player.inventory.selectedSlot;
    }

    /** Legacy yarn: {@code getDurability()} returns the main arm ({@code HandOption} = Arm; javap of the hand pass). */
    public static boolean leftHanded(PlayerEntity player) {
        return player.getDurability() == HandOption.LEFT;
    }

    public static boolean offHandEmpty(PlayerEntity player) {
        return player.getOffHandStack().isEmpty();
    }

    /**
     * Legacy yarn: {@code getCapeId()} is the SKIN texture (javap: PlayerListEntry.getSkinTexture(), else
     * DefaultSkinHelper.getTexture(uuid); the vanilla first-person arm binds it).
     */
    public static Identifier skinTexture(AbstractClientPlayerEntity player) {
        return player.getCapeId();
    }

    public static boolean slimSkin(AbstractClientPlayerEntity player) {
        return "slim".equals(player.getModel());
    }

    public static float yaw(Entity e) {
        return e.yaw;
    }

    /** The entity under the crosshair, or null. 1.13.2: one hit class ({@code BlockHitResult} in legacy yarn), {@code result}. */
    public static Entity crosshairEntity() {
        BlockHitResult hr = MinecraftClient.getInstance().result;
        return hr != null && hr.type == BlockHitResult.Type.ENTITY ? hr.entity : null;
    }

    /** Whether the crosshair is on a block. */
    public static boolean crosshairBlock() {
        BlockHitResult hr = MinecraftClient.getInstance().result;
        return hr != null && hr.type == BlockHitResult.Type.BLOCK;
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
        MinecraftClient.getInstance().setScreen(new KnifeInventoryScreen());
    }

    /** A GLFW key held down in the focused game window (through the 1.13.2 window bridge). */
    public static boolean keyDown(int glfwKey) {
        return Mc1132.focused() && Mc1132.keyDown(glfwKey);
    }

    /**
     * Drains the swap-hands key's clicks (so vanilla's swap loop sees none); true if it was pressed. Legacy yarn:
     * {@code streamCommercialKey} IS the swap-hands key (javap: handleInputEvents = {@code method_12140} drains it with
     * {@code wasPressed()} and sends {@code PlayerActionC2SPacket.Action.SWAP_HELD_ITEMS}).
     */
    public static boolean swapHandsPressed() {
        boolean pressed = false;
        while (MinecraftClient.getInstance().options.streamCommercialKey.wasPressed()) pressed = true;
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
    private static Field soundStarted;
    private static SoundSystem soundSystem;
    /** {source, buffer} of the clips this class started, deleted once OpenAL reports them stopped */
    private static final List<int[]> PLAYING = new ArrayList<>();

    /**
     * 1.13.2's sound engine is paulscode's (no streaming channel to borrow), so a decoded clip goes straight to OpenAL
     * on the context paulscode made current for the process: one buffer, one source, listener-relative at the
     * origin with no roll-off (a viewmodel sound, as 1.14+ plays it), gain and pitch set, played; finished ones are
     * deleted on the next call. Only while the vanilla sound system is started (so the context exists).
     */
    public static void playPcm(byte[] pcm, AudioFormat format, float volume, float pitch) {
        if (!soundReady()) { if (SND_LOG) System.out.println("[S1mp1e] knife snd: sound system not started"); return; }
        reap();
        int bits = format.getSampleSizeInBits(), ch = format.getChannels();
        int alFormat = ch == 1 ? (bits == 8 ? AL10.AL_FORMAT_MONO8 : AL10.AL_FORMAT_MONO16)
                : (bits == 8 ? AL10.AL_FORMAT_STEREO8 : AL10.AL_FORMAT_STEREO16);
        if ((bits != 8 && bits != 16) || (ch != 1 && ch != 2)) return;
        int frame = ch * bits / 8;
        int n = pcm.length - pcm.length % frame;
        if (n <= 0) return;
        AL10.alGetError();
        int buf = AL10.alGenBuffers();
        ByteBuffer data = BufferUtils.createByteBuffer(n);
        data.put(pcm, 0, n).flip();
        AL10.alBufferData(buf, alFormat, data, Math.round(format.getSampleRate()));
        int src = AL10.alGenSources();
        AL10.alSourcei(src, AL10.AL_BUFFER, buf);
        AL10.alSourcei(src, AL10.AL_SOURCE_RELATIVE, AL10.AL_TRUE);
        AL10.alSource3f(src, AL10.AL_POSITION, 0f, 0f, 0f);
        AL10.alSourcef(src, AL10.AL_ROLLOFF_FACTOR, 0f);
        AL10.alSourcef(src, AL10.AL_GAIN, Math.min(1f, volume));
        AL10.alSourcef(src, AL10.AL_PITCH, pitch);
        AL10.alSourcePlay(src);
        if (AL10.alGetError() != AL10.AL_NO_ERROR) {
            AL10.alDeleteSources(src);
            AL10.alDeleteBuffers(buf);
            return;
        }
        PLAYING.add(new int[] { src, buf });
    }

    private static void reap() {
        for (int i = PLAYING.size() - 1; i >= 0; i--) {
            int[] p = PLAYING.get(i);
            if (AL10.alIsSource(p[0]) && AL10.alGetSourcei(p[0], AL10.AL_SOURCE_STATE) == AL10.AL_PLAYING) continue;
            if (AL10.alIsSource(p[0])) AL10.alDeleteSources(p[0]);
            AL10.alDeleteBuffers(p[1]);
            PLAYING.remove(i);
        }
    }

    private static synchronized boolean soundReady() {
        if (!reflectTried) {
            reflectTried = true;
            try {
                SoundManager sm = MinecraftClient.getInstance().getSoundManager();
                Field ssF = null;
                for (Field f : SoundManager.class.getDeclaredFields()) if (SoundSystem.class.isAssignableFrom(f.getType())) ssF = f;
                if (ssF == null) throw new IllegalStateException("no SoundSystem field on SoundManager");
                ssF.setAccessible(true);
                soundSystem = (SoundSystem) ssF.get(sm);
                for (Field f : SoundSystem.class.getDeclaredFields()) {   // its one boolean: started
                    if (f.getType() != boolean.class || Modifier.isStatic(f.getModifiers())) continue;
                    if (soundStarted != null) { soundStarted = null; break; }
                    soundStarted = f;
                }
                if (soundStarted != null) soundStarted.setAccessible(true);
            } catch (Throwable t) {
                System.out.println("[S1mp1e] knife sound engine access unavailable: " + t);
            }
        }
        try {
            return soundSystem != null && soundStarted != null && soundStarted.getBoolean(soundSystem);
        } catch (Throwable t) {
            return false;
        }
    }

    // ---- fixed-function hand pass -----------------------------------------------------------------------------

    private static final FloatBuffer F16 = BufferUtils.createFloatBuffer(16);

    /** The current GL modelview (the first-person hand pass's base pose) as a JOML copy. Render thread only. */
    public static Matrix4f modelview() {
        F16.clear();
        GL11.glGetFloatv(GL11.GL_MODELVIEW_MATRIX, F16);
        return new Matrix4f().set(F16);
    }

    /**
     * What vanilla's {@code PlayerEntityRenderer.renderRightArm / renderLeftArm} leave behind (javap, 1.13.2:
     * {@code GlStateManager.color(1, 1, 1)} first, {@code disableBlend()} last), so a skipped vanilla arm hands the
     * same GlStateManager state on.
     */
    public static void afterVanillaArm() {
        GlStateManager.color(1f, 1f, 1f, 1f);
        GlStateManager.disableBlend();
    }

    /**
     * CS2 textures want a bilinear filter (their UVs tile — the upload's default REPEAT wrap — and nearest shimmers on
     * 2K textures). 1.13.2 sets a texture's filter once, when it uploads (the image upload with blur off gives
     * nearest), and nothing changes it afterwards, so the filter is switched to linear right after the upload (javap:
     * {@code upload()} binds the texture first, through GlStateManager), no mipmaps.
     */
    static final class SmoothTexture extends NativeImageBackedTexture {
        SmoothTexture(class_4277 image) {
            super(image);
        }

        @Override
        public void upload() {
            super.upload();
            setFilter(true, false);
        }
    }
}
