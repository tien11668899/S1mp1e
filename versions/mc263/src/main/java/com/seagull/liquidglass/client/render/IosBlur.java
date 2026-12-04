package com.seagull.liquidglass.client.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPipeline.Snippet;
import com.mojang.renderpearl.api.pipeline.ShaderSource;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.seagull.liquidglass.client.LiquidGlassClient;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.resources.Identifier;

/**
 * The iOS material blur: CoreMaterial recipes (iOS 26.6.2, e.g. platformContentThin = blurRadius 30, backdropScale 0.25)
 * blur a backdrop captured at a quarter of the resolution. Here: after the glass backdrop grab, every blur radius that
 * this frame's GUI asked for ({@link #view}) is rendered from the backdrop as downsample (1/4, or 1/8 for very large
 * radii) + a horizontal and a vertical Gaussian pass, into its own small texture, which the glass element then samples
 * instead of the sharp backdrop. iOS points map to GUI pixels by {@link #PT_PER_GUI_PX}.
 */
public final class IosBlur {
   private IosBlur() {
   }

   /** iOS points per Minecraft GUI pixel: a 44 pt control is a 20 px button, 17 pt body text the 9 px font. */
   public static final float PT_PER_GUI_PX = 2.2F;
   /** Gaussian sigmas compiled (texels of the downsampled texture); the radius is matched to the nearest. */
   private static final float[] SIGMAS = { 1.5F, 2.0F, 2.5F, 3.0F, 3.5F, 4.0F, 5.0F, 6.0F, 7.0F };

   private static int state;   // 0 not tried, 1 ready, -1 unavailable
   private static GpuFormat format;
   private static CompiledRenderPipeline down;
   private static final CompiledRenderPipeline[][] blur = new CompiledRenderPipeline[SIGMAS.length][2];
   private static GpuSampler linear;

   private static final class Level {
      final int factor;
      final int sigmaIndex;
      final int w;
      final int h;
      final GpuTexture a;
      final GpuTextureView av;
      final GpuTexture b;
      final GpuTextureView bv;
      long usedFrame = -1L;

      Level(GpuDevice dev, int fw, int fh, int factor, int sigmaIndex) {
         this.factor = factor;
         this.sigmaIndex = sigmaIndex;
         this.w = Math.max(1, (fw + factor - 1) / factor);
         this.h = Math.max(1, (fh + factor - 1) / factor);
         // usage 13 = COPY_DST | TEXTURE_BINDING | RENDER_ATTACHMENT (as the backdrop texture)
         this.a = dev.createTexture("liquidglass_iosblur_a", 13, format, this.w, this.h, 1, 1);
         this.av = dev.createTextureView(this.a);
         this.b = dev.createTexture("liquidglass_iosblur_b", 13, format, this.w, this.h, 1, 1);
         this.bv = dev.createTextureView(this.b);
      }

      void close() {
         try { this.av.close(); } catch (Throwable ignored) {}
         try { this.a.close(); } catch (Throwable ignored) {}
         try { this.bv.close(); } catch (Throwable ignored) {}
         try { this.b.close(); } catch (Throwable ignored) {}
      }
   }

   /** Key: blur radius in 1/10 pt. Levels of the base backdrop (the world / panorama behind the GUI). */
   private static final Map<Integer, Level> levels = new HashMap<>();
   /** Levels of the top-layer backdrop (the GUI drawn so far, copied mid-draw for tooltip cards). */
   private static final Map<Integer, Level> overlayLevels = new HashMap<>();
   /** Replaced this frame (window resize): still referenced by this frame's extracted elements. */
   private static final List<Level> retiring = new ArrayList<>();
   /** Replaced last frame: closed at the next render. */
   private static final List<Level> retired = new ArrayList<>();
   private static int lw;
   private static int lh;
   private static int lscale;
   private static long frame;

   private static boolean ready() {
      if (state != 0) return state == 1;
      try {
         GpuDevice dev = RenderSystem.getDevice();
         RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
         format = main.getColorTexture().getFormat();
         ShaderSource src = new ShaderSource() {
            @Override
            public String getShader(Identifier id, ShaderType type) {
               return GlassPipeline.liquidGlassShader(id, type);
            }

            @Override
            public ShaderSource.CachedIncludeSource getInclude(Identifier id) {
               return null;
            }

            @Override
            public void close() {
            }
         };
         down = compile(dev, src, "ios_down", null, -1);
         for (int i = 0; i < SIGMAS.length; i++) {
            for (int d = 0; d < 2; d++) {
               blur[i][d] = compile(dev, src, "ios_blur", SIGMAS[i], d);
            }
         }
         linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
         state = 1;
         LiquidGlassClient.LOG.info("[LiquidGlass] iOS material blur ready ({} Gaussian sizes)", SIGMAS.length);
      } catch (Throwable t) {
         state = -1;
         LiquidGlassClient.LOG.warn("[LiquidGlass] iOS material blur unavailable, materials fall back to the sharp backdrop: {}", t.toString());
      }
      return state == 1;
   }

   private static CompiledRenderPipeline compile(GpuDevice dev, ShaderSource src, String fsh, Float sigma, int dir) {
      RenderPipeline.Builder b = RenderPipeline.builder(new Snippet[0])
         .withLocation(Identifier.fromNamespaceAndPath("liquidglass", "pipeline/" + fsh + (sigma == null ? "" : "_" + Math.round(sigma * 10) + "_" + dir)))
         .withVertexShader(Identifier.fromNamespaceAndPath("liquidglass", "core/ios_screenquad"))
         .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", "core/" + fsh))
         .withBindGroupLayout(BindGroupLayouts.IN_SAMPLER)
         .withColorTargetState(new ColorTargetState(Optional.empty(), format, ColorTargetState.WRITE_ALL))
         .withPrimitiveTopology(PrimitiveTopology.TRIANGLES);
      if (sigma != null) {
         b = b.withShaderDefine("SIGMA", sigma).withShaderDefine("BLUR_DIR", dir);
      }
      RenderPipeline p = b.build();
      CompiledRenderPipeline.Pending pend = dev.compilePipeline(p, src, Runnable::run).join();
      CompiledRenderPipeline c = pend == null ? null : pend.finishCompile();
      if (c == null || c.isClosed()) {
         throw new IllegalStateException(fsh + " did not compile");
      }
      return c;
   }

   /**
    * The blurred backdrop for a blur radius in iOS points, for a glass element extracted this frame (its content is
    * rendered right after this frame's backdrop grab, before the GUI draws). Null when the blur is unavailable.
    */
   public static GpuTextureView view(float radiusPt) {
      return view(levels, radiusPt);
   }

   /** As {@link #view}, but blurred from the top-layer backdrop (GlassPipeline.overlayView, for tooltip cards). */
   public static GpuTextureView viewOverlay(float radiusPt) {
      return view(overlayLevels, radiusPt);
   }

   private static GpuTextureView view(Map<Integer, Level> set, float radiusPt) {
      if (radiusPt <= 0.0F || !ready()) return null;
      try {
         RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
         int w = main.width, h = main.height;
         int scale = Minecraft.getInstance().getWindow().getGuiScale();
         if (w <= 0 || h <= 0) return null;
         if (w != lw || h != lh || scale != lscale) {
            // views may still be referenced by this frame's extracted elements
            retiring.addAll(levels.values());
            retiring.addAll(overlayLevels.values());
            levels.clear();
            overlayLevels.clear();
            lw = w;
            lh = h;
            lscale = scale;
         }
         int key = Math.round(radiusPt * 10.0F);
         Level l = set.get(key);
         if (l == null) {
            float sigmaPhys = radiusPt / PT_PER_GUI_PX * (float)scale;
            int factor = sigmaPhys / 4.0F > SIGMAS[SIGMAS.length - 1] ? 8 : 4;
            float st = sigmaPhys / (float)factor;
            int best = 0;
            for (int i = 1; i < SIGMAS.length; i++) {
               if (Math.abs(SIGMAS[i] - st) < Math.abs(SIGMAS[best] - st)) best = i;
            }
            l = new Level(RenderSystem.getDevice(), w, h, factor, best);
            set.put(key, l);
         }
         l.usedFrame = frame;
         return l.av;
      } catch (Throwable t) {
         LiquidGlassClient.LOG.warn("[LiquidGlass] iOS blur level failed: {}", t.toString());
         return null;
      }
   }

   /** True for a view returned by {@link #view}: such an element reads the backdrop around it (see {@link #marginGuiPx}). */
   public static boolean isBlurView(Object v) {
      if (v == null) return false;
      for (Level l : levels.values()) {
         if (l.av == v) return true;
      }
      return false;
   }

   /** How far around an element its blurred backdrop reaches into the sharp backdrop, in GUI pixels. */
   public static int marginGuiPx(Object v) {
      for (Level l : levels.values()) {
         if (l.av == v) {
            float reachPhys = (3.0F * SIGMAS[l.sigmaIndex] + 3.0F) * (float)l.factor;
            return (int)Math.ceil(reachPhys / Math.max(1, lscale)) + 1;
         }
      }
      return 0;
   }

   /**
    * Once per frame, right after the backdrop grab (GuiRenderer.render HEAD, after this frame's GUI was extracted):
    * render every level the extracted elements asked for (downsample, Gaussian x, Gaussian y), then start the next frame.
    */
   public static void render(GpuTextureView backdrop) {
      for (Level l : retired) l.close();   // replaced a frame ago: no element of the frame being drawn refers to them
      retired.clear();
      retired.addAll(retiring);
      retiring.clear();
      renderFrame(levels, backdrop, frame);
      for (Map<Integer, Level> set : List.of(levels, overlayLevels)) {
         set.values().removeIf(l -> {
            if (l.usedFrame < frame - 120) {   // unused for ~2 s at 60 FPS
               retiring.add(l);
               return true;
            }
            return false;
         });
      }
      frame++;
   }

   /** After a mid-draw re-grab of the same frame's backdrop (the menu panorama): redo that frame's levels. */
   public static void rerender(GpuTextureView backdrop) {
      renderFrame(levels, backdrop, frame - 1);
   }

   /** Right after the mid-draw top-layer copy (GlassPipeline.grabOverlay): blur it for this frame's tooltip cards. */
   public static void renderOverlay(GpuTextureView overlay) {
      renderFrame(overlayLevels, overlay, frame - 1);
   }

   private static void renderFrame(Map<Integer, Level> set, GpuTextureView backdrop, long f) {
      if (state != 1 || backdrop == null) return;
      try {
         CommandEncoder enc = RenderSystem.getDevice().createCommandEncoder();
         for (Level l : set.values()) {
            if (l.usedFrame != f) continue;
            pass(enc, down, backdrop, l.av, "liquidglass iOS blur down");
            pass(enc, blur[l.sigmaIndex][0], l.av, l.bv, "liquidglass iOS blur x");
            pass(enc, blur[l.sigmaIndex][1], l.bv, l.av, "liquidglass iOS blur y");
         }
      } catch (Throwable t) {
         state = -1;
         LiquidGlassClient.LOG.warn("[LiquidGlass] iOS material blur failed, disabled: {}", t.toString());
      }
   }

   private static void pass(CommandEncoder enc, CompiledRenderPipeline p, GpuTextureView src, GpuTextureView dst, String label) {
      try (RenderPass pass = enc.createRenderPass(() -> label, dst, Optional.empty())) {
         pass.setPipeline(p);
         RenderSystem.bindDefaultUniforms(pass);
         pass.setUniform("InSampler", src, linear);
         pass.draw(3, 1, 0, 0);
      }
   }

}
