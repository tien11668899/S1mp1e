package com.seagull.liquidglass.client.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.seagull.liquidglass.client.LiquidGlassClient;
import com.seagull.liquidglass.client.mixin.GuiGraphicsExtractorAccessor;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.resources.Identifier;

/**
 * The iOS 26 button -> menu glass: TWO rounded boxes (the menu and the button it grows out of) drawn as ONE piece of
 * glass, merged where they meet, with iOS's own glass body, shadow and edge highlight (glass_morph.vsh/.fsh; every number
 * read from the user's iOS 26.6.2, see the shader's header).
 *
 * <p>26.3 batches GUI elements and has no per-element uniforms, so the morph is not a GUI element: the menu extracts a
 * fully transparent MARKER quad in a promoted top stratum ({@link TooltipLayer#begin}, registered as a card), the GUI draw
 * is split right before it ({@code GuiRendererGrabMixin}), and at that split {@link #drawAtSplit} copies the GUI drawn so
 * far (the screen under the menu) and draws the glass in a render pass of its own from a uniform block, with no vertex
 * buffer (like {@code GlassCape}). The menu's content strata come after the marker, so they lie on the glass.
 * When the mid-draw copy is unavailable the glass refracts the world backdrop instead, fading in with the morph.
 *
 * <p>Call {@link #submit} once per frame from extraction while a menu is visible. Render thread only.
 */
public final class MorphGlass {
   private MorphGlass() {
   }

   /** One frame of the morph, in GUI pixels (y down). The caller fills it and passes it to {@link #submit}. */
   public static final class Frame {
      /** The menu box (already scaled) and its corner radius. */
      public float ax0, ay0, ax1, ay1, ar;
      /** The trigger box and its corner radius. */
      public float bx0, by0, bx1, by1, br;
      /** Merge radius (GUI px): iOS's CASDFLayer.gaussianRadius, 0 -> 20 pt -> 0 during the morph. */
      public float merge;
      /** Main morph progress p (material and light: 0 = the trigger's look, 1 = the menu's). */
      public float p;
      /** How much glass the trigger itself has (0 for a plain text button: the material grows in with p). */
      public float triggerGlass;
      /** Overall opacity. */
      public float opacity = 1.0F;
      /** GUI pixels per iOS point in the screen that draws the menu. */
      public float pxPerPt = 1.0F;
   }

   // ---- iOS values (pt), read live: Edit capsule -> Edit menu (glass-live-values.md), highlight (components.md) ----
   /** glassBackground InnerRefractionAmount / Height: capsule -12 / 4.32, menu -48 / 17.29. */
   private static final float CAP_INNER = -12.0F, CAP_INNER_H = 4.32F, MENU_INNER = -48.0F, MENU_INNER_H = 17.29F;
   /** GPU blur_radius 1.2 / 7.2 texels at 3x = 0.4 / 2.4 pt. */
   private static final float CAP_BLUR_PT = 0.4F, MENU_BLUR_PT = 2.4F;
   /** Blur polyline: BlurDistance0 -6 -> -24, BlurDistance1 -1; the drop at the rim (BlurOpacity0 - 1) 0 -> 0.5. */
   private static final float CAP_BLUR_D0 = -6.0F, MENU_BLUR_D0 = -24.0F, BLUR_D1 = -1.0F, CAP_BLUR_DROP = 0.0F, MENU_BLUR_DROP = 0.5F;
   /** Face colour matrix k * saturate(s) + offset (GPU fit): capsule k 0.81 s 1.31 +0.15, menu k 0.53 s 2.54 +0.18. */
   private static final float CAP_FA = 0.81F * 1.31F, CAP_FB = 0.81F * (1.0F - 1.31F), CAP_FO = 0.15F;
   private static final float MENU_FA = 0.53F * 2.54F, MENU_FB = 0.53F * (1.0F - 2.54F), MENU_FO = 0.18F;
   /** Shadow: offset (0, 8) pt down, shadow face opacity 0.18 (SDRShadowOpacity 0.08 + fill 0.1), softness radius 24. */
   private static final float SHADOW_DOWN = 8.0F, SHADOW_RADIUS = 24.0F, SHADOW_ALPHA = 0.18F;
   /** KeyFill highlight: height 1 pt, curvature 0.7, spread pi/2, amount 0.5. */
   private static final float HL_HEIGHT = 1.0F, HL_CURVATURE = 0.7F;
   /** vibrantColorMatrix on the highlight, all 20 values read (probe v11, 2026-11-15): rows a I + b luma, a 3.0, b -1.65,
    *  offset +0.15 on r, g and b, alpha row (0, 0, 0, 1, 0); clamp 1.2. keyColor = fillColor = white, alpha 1. */
   private static final float VIB_A = 3.0F, VIB_B = -1.65F, VIB_OFFSET = 0.15F, VIB_CLAMP = 1.2F;
   // The global light (angle, opacity, spread) comes from GlobalLight: iOS's LightSourceSupport, turned by the camera /
   // the cursor here (at rest 72 deg, opacity 1, spread pi/4 - read 2026-12-10; the earlier fixed -pi/2 was a guess).

   /** Uniform block: 11 vec4 (std140). */
   private static final int UBO_BYTES = 11 * 16;
   private static final ByteBuffer UBO_DATA = ByteBuffer.allocateDirect(UBO_BYTES).order(ByteOrder.nativeOrder());

   private static boolean failed;
   private static BindGroupLayout layout;
   private static CompiledRenderPipeline pipeline;
   private static GpuFormat pipelineFormat;
   private static GpuBuffer ubo;

   /** This frame's morph (set at extraction, drawn at the split, then cleared). */
   private static Frame pending;
   private static GpuTextureView pendingSharp, pendingBlur;
   private static boolean pendingOverlay;
   private static int pendingGuiScale;
   /** Dev readout: the last frame the glass was drawn, and from which backdrop. */
   public static volatile boolean lastDrawn, lastFromOverlay;

   /** True while a morph waits to be drawn this frame (it asks the split for the top-layer copy). */
   public static boolean pendingThisFrame() {
      return pending != null;
   }

   /**
    * Extract this frame's morph: remember the shapes, ask for the backdrop copies and their blur, and add the transparent
    * marker quad (its own promoted stratum) that the GUI draw is split at. Draw the menu's content after this call (in a
    * stratum opened with {@link TooltipLayer#begin}) so it lies on the glass.
    */
   public static void submit(GuiGraphicsExtractor g, Frame f) {
      if (failed || f == null || !(GlassPipeline.ensureReady() && GlassPipeline.usable())) return;
      pendingOverlay = true;
      GpuTextureView sharp = GlassPipeline.overlayViewForMorph();
      if (sharp == null) {
         pendingOverlay = false;
         sharp = GlassPipeline.backdropView();
      }
      if (sharp == null) return;
      // the menu's blur in IosBlur's own units (iOS points at its PT_PER_GUI_PX)
      float blurIosBlurPt = MENU_BLUR_PT * f.pxPerPt * IosBlur.PT_PER_GUI_PX;
      GpuTextureView blur = pendingOverlay ? IosBlur.viewOverlay(blurIosBlurPt) : IosBlur.view(blurIosBlurPt);
      pending = f;
      pendingSharp = sharp;
      pendingBlur = blur != null ? blur : sharp;
      pendingGuiScale = Math.max(1, Minecraft.getInstance().getWindow().getGuiScale());
      // the marker: a fully transparent glass quad with the copy as its texture (unique to top-layer glass, so it opens a
      // new draw right at the split index); its own promoted stratum, before the menu content's
      TooltipLayer.begin(g);
      int x = Math.round(Math.min(f.ax0, f.bx0)), y = Math.round(Math.min(f.ay0, f.by0));
      TextureSetup ts = TextureSetup.singleTexture(sharp, GlassPipeline.sampler());
      GlassRectRenderState marker = new GlassRectRenderState(GlassPipeline.glass(), ts, g.pose(), x, y, x + 1, y + 1, 0,
            (0xFF << 24) | (0x40 << 16) | (0xFF << 8), null);   // opacity byte (blue) 0: draws nothing
      TooltipLayer.addCard(marker);
      ((GuiGraphicsExtractorAccessor) g).liquidglass$guiRenderState().addGuiElement(marker);
   }

   /** GuiRenderer draw split (after the mid-draw copy, if any): draw the pending morph glass, then forget it. */
   public static void drawAtSplit(boolean overlayGrabbed) {
      Frame f = pending;
      GpuTextureView sharp = pendingSharp, blur = pendingBlur;
      boolean fromOverlay = pendingOverlay && overlayGrabbed;
      pending = null;
      pendingSharp = null;
      pendingBlur = null;
      lastDrawn = false;
      if (f == null || failed) return;
      if (pendingOverlay && !overlayGrabbed) {
         // the copy did not happen this frame: the overlay texture holds an older frame, use the world backdrop instead
         sharp = GlassPipeline.backdropView();
         blur = sharp;
         if (sharp == null) return;
      }
      try {
         draw(f, sharp, blur, fromOverlay);
         lastDrawn = true;
         lastFromOverlay = fromOverlay;
      } catch (Throwable t) {
         failed = true;
         LiquidGlassClient.LOG.warn("[LiquidGlass] morph glass failed, menus fall back to plain glass: {}", t.toString());
      }
   }

   /** Frame reset (GuiRenderState.reset): a morph that was never drawn must not leak into the next frame. */
   public static void frameReset() {
      pending = null;
      pendingSharp = null;
      pendingBlur = null;
   }

   /** True once the morph pipeline failed (callers then draw their plain glass instead). */
   public static boolean failed() {
      return failed;
   }

   private static float lerp(float a, float b, float t) {
      return a + (b - a) * t;
   }

   private static void draw(Frame f, GpuTextureView sharp, GpuTextureView blur, boolean fromOverlay) {
      RenderTarget rt = Minecraft.getInstance().gameRenderer.mainRenderTarget();
      if (rt == null || rt.width <= 0 || rt.height <= 0 || rt.getColorTexture() == null) return;
      GpuDevice dev = RenderSystem.getDevice();
      GpuFormat format = rt.getColorTexture().getFormat();
      // a resource reload (resource packs, language, F3+T, Real switches) closes every pipeline the cache handed out;
      // Vulkan then crashes in the NVIDIA driver on the next bind / push-descriptor call (12-09 crashes): compile again
      if (pipeline == null || pipeline.isClosed() || pipelineFormat != format) {
         pipeline = compile(format);
         pipelineFormat = format;
      }
      if (ubo == null) {
         ubo = dev.createBuffer(() -> "s1mp1e morph glass", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, UBO_BYTES);
      }
      float s = pendingGuiScale;
      float H = rt.height;
      float ppt = f.pxPerPt * s;   // framebuffer px per pt
      // shapes: GUI px (y down) -> framebuffer px (y up)
      float acx = (f.ax0 + f.ax1) * 0.5F * s, acy = H - (f.ay0 + f.ay1) * 0.5F * s;
      float ahw = Math.max(0.25F, (f.ax1 - f.ax0) * 0.5F * s), ahh = Math.max(0.25F, (f.ay1 - f.ay0) * 0.5F * s);
      float bcx = (f.bx0 + f.bx1) * 0.5F * s, bcy = H - (f.by0 + f.by1) * 0.5F * s;
      float bhw = Math.max(0.25F, (f.bx1 - f.bx0) * 0.5F * s), bhh = Math.max(0.25F, (f.by1 - f.by0) * 0.5F * s);
      // the drawn rectangle: both shapes, the merge bridge and the shadow (offset down + 2 softness radii around)
      float pad = (2.0F * SHADOW_RADIUS + SHADOW_DOWN) * ppt + f.merge * s + 2.0F;
      float qx0 = Math.max(0.0F, Math.min(acx - ahw, bcx - bhw) - pad), qx1 = Math.min(rt.width, Math.max(acx + ahw, bcx + bhw) + pad);
      float qy0 = Math.max(0.0F, Math.min(acy - ahh, bcy - bhh) - pad), qy1 = Math.min(H, Math.max(acy + ahh, bcy + bhh) + pad);
      if (qx1 <= qx0 || qy1 <= qy0) return;

      float p = Math.max(0.0F, Math.min(1.0F, f.p));
      // the glass's amount: the trigger's own (0 for a plain button) growing to the menu's full glass with p
      float amount = lerp(Math.max(0.0F, Math.min(1.0F, f.triggerGlass)), 1.0F, p);
      float blurPt = lerp(CAP_BLUR_PT, MENU_BLUR_PT, p);
      UBO_DATA.clear();
      vec4(qx0, qy0, qx1, qy1);
      vec4(acx, acy, ahw, ahh);
      vec4(bcx, bcy, bhw, bhh);
      vec4(f.ar * s, f.br * s, f.merge * s, ppt);
      vec4(lerp(CAP_INNER, MENU_INNER, p) * amount, lerp(CAP_INNER_H, MENU_INNER_H, p), blurPt / MENU_BLUR_PT * amount,
            lerp(CAP_BLUR_DROP, MENU_BLUR_DROP, p));
      vec4(lerp(CAP_BLUR_D0, MENU_BLUR_D0, p), BLUR_D1, 1.0F, 0.0F);
      vec4(lerp(CAP_FA, MENU_FA, p), lerp(CAP_FB, MENU_FB, p), lerp(CAP_FO, MENU_FO, p), amount);
      vec4(SHADOW_DOWN, 1.0F / SHADOW_RADIUS, SHADOW_ALPHA * amount, 0.0F);
      vec4(p, HL_CURVATURE, HL_HEIGHT, GlobalLight.angle());
      vec4(VIB_A, VIB_B, VIB_OFFSET, VIB_CLAMP);
      // without the mid-draw copy the glass shows the world under the screen: let it fade in with the morph
      float opacity = f.opacity * (fromOverlay ? 1.0F : Math.min(1.0F, p * 1.5F));
      vec4(opacity, amount, GlobalLight.opacity(), (float)Math.cos(GlobalLight.spread()));
      UBO_DATA.flip();

      CommandEncoder enc = dev.createCommandEncoder();
      enc.writeToBuffer(ubo.slice(), UBO_DATA);
      GpuSampler linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
      try (RenderPass pass = enc.createRenderPass(() -> "s1mp1e morph glass", rt.getColorTextureView(), Optional.empty())) {
         pass.setPipeline(pipeline);
         RenderSystem.bindDefaultUniforms(pass);
         pass.setUniform("GlassMorph", ubo);
         pass.setUniform("Sampler0", sharp, linear);
         pass.setUniform("Sampler1", blur, linear);
         pass.draw(6, 1, 0, 0);
      }
   }

   private static void vec4(float x, float y, float z, float w) {
      UBO_DATA.putFloat(x).putFloat(y).putFloat(z).putFloat(w);
   }

   private static CompiledRenderPipeline compile(GpuFormat format) {
      if (layout == null) layout = BindGroupLayout.builder().withUniform("GlassMorph", UniformType.UNIFORM_BUFFER).build();
      RenderPipeline p = RenderPipeline.builder()
            // the format is part of the location: the pipeline cache is keyed by it
            .withLocation(Identifier.fromNamespaceAndPath("liquidglass", "pipeline/glass_morph_" + format.name().toLowerCase(Locale.ROOT)))
            .withBindGroupLayout(BindGroupLayouts.GLOBALS)
            .withBindGroupLayout(BindGroupLayouts.SAMPLER0_SAMPLER1)
            .withBindGroupLayout(layout)
            .withVertexShader(Identifier.fromNamespaceAndPath("liquidglass", "core/glass_morph"))
            .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", "core/glass_morph"))
            .withColorTargetState(new ColorTargetState(Optional.of(BlendFunction.TRANSLUCENT), format, ColorTargetState.WRITE_ALL))
            .withCull(false)
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .build();
      CompiledRenderPipeline c = RenderSystem.getCompiledPipeline(p);
      if (c == null || c.isClosed()) throw new IllegalStateException("morph glass pipeline did not compile");
      return c;
   }
}
