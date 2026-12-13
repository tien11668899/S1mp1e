package com.seagull.liquidglass.client.render;

import dev.s1mp1e.client.perf.DirectPresent;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.RenderPipeline.Snippet;
import com.mojang.blaze3d.pipeline.ShaderSource;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.device.DeviceInfo;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import org.joml.Vector4f;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.seagull.liquidglass.client.LiquidGlassClient;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.OptionalDouble;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.resources.Identifier;

public final class GlassPipeline {
   private static RenderPipeline glass;
   /** {@link #glass} with iOS's global key / fill highlight that follows {@link GlobalLight} (LG_GLOBAL_LIGHT): the
    *  pieces iOS lights with the global light (Dock-like bars, panels); buttons keep {@link #glass}. */
   private static RenderPipeline glassGlobal;
   /** Refracting glass for the creative TAB row, top / bottom variants: identical to {@link #glass} but each reflects the
    *  backdrop sample across the panel-side edge (glass_tab_top/bot.fsh) so a tab fused to the panel refracts the SAME
    *  terrain the panel does, even where it protrudes past the panel — see {@link com.seagull.liquidglass.client.render.GlassTabs}. */
   private static RenderPipeline tabTop;
   private static RenderPipeline tabBot;
   /** Refracting glass with TRUE capsule ends (glass_capsule.fsh: glass.fsh with CORNER_FRAC 1.0) - e.g. the boss bar. */
   private static RenderPipeline capsule;
   /** Refracting glass RING (glass_ring.fsh: annulus SDF) - the attack-cooldown ring track. */
   private static RenderPipeline ringGlass;
   /** Flat AA ARC with round caps (ring_arc.fsh) - the attack-cooldown progress. */
   private static RenderPipeline ringArc;
   /** Refracting LENS (glass_lens.fsh): glass + full-capsule corner, for the switch knob / slider thumb. */
   private static RenderPipeline lens;
   private static RenderPipeline minimap;
   private static RenderPipeline minimap3d;
   private static RenderPipeline line;
   private static RenderPipeline btn;
   /** Flat AA rounded rect (glass_round.fsh) — the 26.2 port of 1.21.1's ROUND program. */
   private static RenderPipeline round;
   /** An iOS home-screen widget's opaque body with its global-light rim (glass_widget.fsh). */
   private static RenderPipeline widget;
   /** The loading screens' liquid drop (liquid.fsh): two discs joined by a smooth-min neck, see {@link LiquidRenderState}. */
   private static RenderPipeline liquid;
   private static int state = 0;
   private static RenderPipeline fade;
   /** The S1mp1e brand intro (s1mp1e_intro.fsh): a full-screen procedural animation; time on UV0.x, mode on UV0.y,
    *  overall opacity on the vertex alpha, the headline strip on Sampler0. Used by the boot / world-entry screens. */
   private static RenderPipeline intro;
   private static GpuTexture snapTex;
   private static GpuTextureView snapView;
   private static int sw0;
   private static int sh0;
   private static GpuTexture grabTex;
   private static GpuTextureView grabView;
   private static GpuSampler sampler;
   private static int gw;
   private static int gh;
   /** "GUI drawn so far" backdrop for the TOP-layer glass (hover tooltip card): filled mid-GUI-draw by {@link #grabOverlay()}
    *  right before the tooltip stratum is drawn, so the card refracts the inventory / items actually beneath it (the
    *  {@link #backdropView()} grab is taken before ANY GUI is drawn, i.e. world only). See {@link TooltipLayer}. */
   private static GpuTexture overlayTex;
   private static GpuTextureView overlayView;

   /**
    * Textures replaced after a resize are closed two frames later, not at once. GUI elements are extracted (and name
    * their texture view) BEFORE {@link #grabBackdrop()} runs in GuiRenderer.render, so closing the old view right there
    * left that frame's draws pointing at a closed view: "Texture view Sampler0 (liquidglass_backdrop) has been closed!"
    * the moment the window changed size (resize, fullscreen, a 4K window).
    */
   private static final java.util.ArrayList<Object[]> retired = new java.util.ArrayList<>();
   private static long frameNo;

   private static void retire(GpuTextureView view, GpuTexture tex) {
      if (view != null || tex != null) retired.add(new Object[]{frameNo, view, tex});
   }

   /** Close what was retired at least two frames ago. Called once a frame from {@link #grabBackdrop()}. */
   private static void closeRetired() {
      for (int i = retired.size() - 1; i >= 0; i--) {
         Object[] r = retired.get(i);
         if (frameNo - (Long) r[0] < 2) continue;
         try { if (r[1] != null) ((GpuTextureView) r[1]).close(); } catch (Throwable ignored) { }
         try { if (r[2] != null) ((GpuTexture) r[2]).close(); } catch (Throwable ignored) { }
         retired.remove(i);
      }
   }
   private static int ow;
   private static int oh;
   private static boolean overlayFailed;

   private GlassPipeline() {
   }

   public static RenderPipeline glass() {
      return glass;
   }

   /** The glass whose rim highlight follows the global light; {@link #glass} when that variant did not compile. */
   public static RenderPipeline glassGlobal() {
      return glassGlobal != null ? glassGlobal : glass;
   }

   public static RenderPipeline tabTop() {
      return tabTop;
   }

   public static RenderPipeline tabBot() {
      return tabBot;
   }

   public static RenderPipeline capsule() {
      return capsule;
   }

   public static RenderPipeline ringGlass() {
      return ringGlass;
   }

   public static boolean ringGlassUsable() {
      return state == 1 && ringGlass != null && grabView != null && sampler != null;
   }

   public static RenderPipeline ringArc() {
      return ringArc;
   }

   public static boolean ringArcUsable() {
      return state == 1 && ringArc != null;
   }

   /** The capsule program refracts the backdrop, so gate exactly like {@link #usable()}. */
   public static boolean capsuleUsable() {
      return state == 1 && capsule != null && grabView != null && sampler != null;
   }

   /** The creative-tab pipelines refract the backdrop (need SAMPLER0 + a live grab), so gate exactly like {@link #usable()}. */
   public static boolean tabUsable() {
      return state == 1 && tabTop != null && tabBot != null && grabView != null && sampler != null;
   }

   public static RenderPipeline minimap() {
      return minimap;
   }

   public static boolean minimapUsable() {
      return state == 1 && minimap != null;
   }

   /** 3D 小地圖的管線（沒有就是 null：小地圖留在 2D）。 */
   public static RenderPipeline minimap3d() {
      return minimap3d;
   }

   public static boolean minimap3dUsable() {
      return state == 1 && minimap3d != null;
   }

   public static RenderPipeline lens() {
      return lens;
   }

   public static boolean lensUsable() {
      return state == 1 && lens != null && grabView != null && sampler != null;
   }

   public static RenderPipeline line() {
      return line;
   }

   public static boolean lineUsable() {
      return state == 1 && line != null;
   }

   public static RenderPipeline btn() {
      return btn;
   }

   public static RenderPipeline fade() {
      return fade;
   }

   public static boolean fadeUsable() {
      return state == 1 && fade != null && snapView != null;
   }

   public static RenderPipeline intro() {
      return intro;
   }

   public static boolean introUsable() {
      return state == 1 && intro != null;
   }

   public static GpuTextureView snapshotView() {
      return snapView;
   }

   public static RenderPipeline round() {
      return round;
   }

   public static boolean roundUsable() {
      return state == 1 && round != null;
   }

   public static RenderPipeline widget() {
      return widget;
   }

   public static boolean widgetUsable() {
      return state == 1 && widget != null;
   }

   public static RenderPipeline liquid() {
      return liquid;
   }

   public static boolean liquidUsable() {
      return state == 1 && liquid != null;
   }

   public static boolean btnUsable() {
      return state == 1 && btn != null;
   }

   /**
    * The liquid-glass shader source for a {@code liquidglass:} id, read straight from the mod jar; null for any other
    * namespace. 26.3 compiles pipelines on demand through whatever {@code ShaderSource} the current/fallback
    * {@code PipelineCache} holds (vanilla's {@code ShaderManager.Configs} at runtime, the anonymous {@code GameRenderer$1}
    * at boot), and without Fabric API our assets are not a resource pack those can see — so our ShaderSource and the two
    * {@code *ShaderMixin} hooks all route liquidglass lookups through here.
    */
   public static String liquidGlassShader(Identifier id, ShaderType type) {
      if (id == null || !"liquidglass".equals(id.getNamespace())) {
         return null;
      }
      String ext = type == ShaderType.VERTEX ? ".vsh" : ".fsh";
      String src = readResource("/assets/liquidglass/shaders/" + id.getPath() + ext);
      return src == null ? null : withScreenDirection(src);
   }

   private static String iosMaterialGlsl;
   private static String iosGlassGlsl;

   /** iOS 26's Liquid Glass body (include/ios_glass.glsl) for the glass shaders that include it. */
   private static String iosGlassGlsl() {
      if (iosGlassGlsl == null) {
         String s = readResource("/assets/liquidglass/shaders/include/ios_glass.glsl");
         iosGlassGlsl = s == null ? "" : s;
      }
      return iosGlassGlsl;
   }

   /** The shared iOS material table + colour function (include/ios_material.glsl) for shaders that call it. */
   private static String iosMaterialGlsl() {
      if (iosMaterialGlsl == null) {
         String s = readResource("/assets/liquidglass/shaders/include/ios_material.glsl");
         iosMaterialGlsl = s == null ? "" : s;
      }
      return iosMaterialGlsl;
   }

   /** Screen-space y direction the shaders see (LG_Y). 26.3's Vulkan backend keeps OpenGL's convention — gl_FragCoord
    *  counts up from the bottom and render targets are stored bottom row first (checked: with -1 the brand intro came
    *  out mirrored) — so it is +1 on both; {@code S1MP1E_GLASS_YMODE=down} flips it for testing another backend. */
   static int screenY() {
      return "down".equalsIgnoreCase(System.getenv("S1MP1E_GLASS_YMODE")) ? -1 : 1;
   }

   private static int openGl = -1;   // -1 unknown, 0 no, 1 yes

   /** Whether renderpearl runs on OpenGL (its copies then take END corners, see {@link #backendOf}). */
   static boolean openGlBackend() {
      if (openGl < 0) {
         try {
            String b = RenderSystem.getDevice().getDeviceInfo().backendName();
            openGl = b == null || b.toLowerCase(Locale.ROOT).contains("opengl") ? 1 : 0;
         } catch (Throwable t) {
            return true;   // no device yet: ask again next time
         }
      }
      return openGl == 1;
   }

   /** {@code #define LG_Y ±1.0} right after the #version / #extension lines. */
   private static String withScreenDirection(String src) {
      int at = 0;
      int i = 0;
      while (i < src.length()) {
         int nl = src.indexOf('\n', i);
         int end = nl < 0 ? src.length() : nl + 1;
         String line = src.substring(i, end).trim();
         if (line.startsWith("#version") || line.startsWith("#extension")) {
            at = end;
         } else if (!line.isEmpty() && !line.startsWith("//")) {
            break;
         }
         i = end;
      }
      // S1mp1e perf.DirectPresent: a pass drawn top row first (straight into the swapchain image) uses the LG_FLIP twin of the
      // pipeline, where the screen direction is the other way round
      String y = screenY() < 0 ? "-1.0" : "1.0", yf = screenY() < 0 ? "1.0" : "-1.0";
      String head = "#ifdef LG_FLIP\n#define LG_Y " + yf + "\n#else\n#define LG_Y " + y + "\n#endif\n";
      if (src.contains("iosMaterialId(")) {
         head += iosMaterialGlsl() + "\n";
      }
      // the iOS Liquid Glass body goes where the shader asks for it (after its uniforms, which it uses)
      String body = src.substring(at);
      if (body.contains("//@include ios_glass")) {
         body = body.replace("//@include ios_glass", iosGlassGlsl());
      }
      return src.substring(0, at) + head + body;
   }

   private static String readResource(String path) {
      try {
         String var2;
         try (InputStream in = GlassPipeline.class.getResourceAsStream(path)) {
            var2 = in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8);
         }

         return var2;
      } catch (Exception var6) {
         return null;
      }
   }

   /**
    * Build + precompile a backdrop-sampling program (same bind groups / vertex format / blend as {@link #glass}, its own
    * fragment shader). Returns the pipeline only if it compiled valid, else {@code null} (the caller keeps the plain glass
    * fallback). Used for the creative-tab variants so their one-line sampling difference does not duplicate the builder.
    */
   /**
    * Synchronous compile-and-validate for 26.3's async pipeline API. 26.3 replaced the old
    * {@code GpuDevice.precompilePipeline(pipeline, src)} (which returned a {@code CompiledRenderPipeline}
    * with {@code isValid()}) with {@code compilePipeline(pipeline, src, executor)} returning a
    * {@code CompletableFuture<CompiledRenderPipeline.Pending>}; {@link CompiledRenderPipeline.Pending#finishCompile()}
    * then yields the real pipeline. We run it inline on the calling (render) thread via {@code Runnable::run}
    * and join, so a bad GLSL program throws right here and the caller keeps its fallback. Returns null on any failure.
    */
   private static CompiledRenderPipeline compile(GpuDevice dev, RenderPipeline p, ShaderSource src) {
      try {
         // 26.4: a pipeline is compiled for a pass layout's subpass; validate against the GUI's layout (with the main
         // depth when the program tests depth)
         com.mojang.renderpearl.api.pipeline.RenderPassLayout layout = p.getDepthStencilState() != null
               ? net.minecraft.client.renderer.RenderPassLayouts.COLOR_DEPTH : net.minecraft.client.renderer.RenderPassLayouts.COLOR_ONLY;
         CompiledRenderPipeline.Pending pend = RenderSystem.getPipelineBuilder().compilePipeline(p, layout.subpass(0), src);
         return pend == null ? null : pend.finishCompile();
      } catch (Throwable t) {
         return null;
      }
   }

   private static RenderPipeline buildBackdropProgram(GpuDevice dev, ShaderSource src, String fsh) {
      RenderPipeline.Builder b = RenderPipeline.builder(new Snippet[0])
         .withLocation(Identifier.fromNamespaceAndPath("liquidglass", "pipeline/" + fsh))
         .withBindGroupLayout(BindGroupLayouts.GLOBALS)
         .withBindGroupLayout(BindGroupLayouts.PROJECTION)
         .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
         .withBindGroupLayout(BindGroupLayouts.SAMPLER0);
      // the capsule glass draws iOS's body too: it reads the light UBO for px per pt
      if ("glass_capsule".equals(fsh)) b = b.withBindGroupLayout(GlobalLight.layout()).withShaderDefine("LG_LIGHT_UBO");
      RenderPipeline p = b
         .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
         .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
         .withPrimitiveTopology(PrimitiveTopology.QUADS)
         .withVertexShader(Identifier.fromNamespaceAndPath("liquidglass", "core/glass"))
         .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", "core/" + fsh))
         .build();
      CompiledRenderPipeline c = compile(dev, p, src);
      return c != null && !c.isClosed() ? p : null;
   }

   public static boolean ensureReady() {
      if (state != 0) {
         return state == 1;
      } else {
         try {
            GpuDevice dev = RenderSystem.getDevice();
            // 26.2 replaced the fixed OpenGL renderer with a GpuBackend abstraction and shipped an
            // experimental, user-selectable Vulkan backend. Our backdrop-sampling shaders read Sampler0 at
            // gl_FragCoord.xy / ScreenSize; 26.3's Vulkan backend keeps OpenGL's bottom-left convention, so the same
            // shaders hold there (LG_Y, screenY(), stays a test switch).
            // S1MP1E_GLASS_VULKAN=0 keeps the old primitive-painter fallback on non-OpenGL backends.
            //
            // backendName() is the ONLY reliable discriminator here: 26.2's OpenGL backend reports a
            // unified [0,1] clip-Z (isZZeroToOne()==true) exactly like Vulkan, so isZZeroToOne is NOT a
            // backend signal (verified at runtime: backend='OpenGL' yet zZeroToOne=true, and the
            // bottom-left gl_FragCoord assumption still renders correctly there). A null/unknown name is
            // treated as OpenGL so we never disable the tested-good path on a naming quirk; a genuine
            // shader-compile failure on an odd backend still trips the existing try/catch fallback below.
            DeviceInfo gpu = dev.getDeviceInfo();
            String backend = gpu.backendName();
            LiquidGlassClient.LOG.info("[LiquidGlass] GPU backend='{}' vendor='{}' zZeroToOne={}",
               backend, gpu.vendorName(), gpu.isZZeroToOne());
            boolean openGl = backend == null
               || backend.toLowerCase(Locale.ROOT).contains("opengl");
            // benchmark only: measure the cost of real refraction (the env form works through the launcher, which owns
            // the JVM arguments but passes its environment on)
            if (Boolean.getBoolean("s1mp1e.bench.noglass") || "1".equals(System.getenv("S1MP1E_BENCH_NOGLASS"))) {
               state = -1;
               LiquidGlassClient.LOG.info("[LiquidGlass] -Ds1mp1e.bench.noglass -> primitive glass (benchmark)");
               return false;
            }
            if (!openGl && "0".equals(System.getenv("S1MP1E_GLASS_VULKAN"))) {
               state = -1;
               LiquidGlassClient.LOG.warn("[LiquidGlass] non-OpenGL graphics backend ('{}') with S1MP1E_GLASS_VULKAN=0 -> primitive glass fallback", backend);
               return false;
            }
            LiquidGlassClient.LOG.info("[LiquidGlass] shader screen direction LG_Y={}", screenY());
            glass = RenderPipeline.builder(new Snippet[0])
               .withLocation(Identifier.fromNamespaceAndPath("liquidglass", "pipeline/glass"))
               .withBindGroupLayout(BindGroupLayouts.GLOBALS)
               .withBindGroupLayout(BindGroupLayouts.PROJECTION)
               .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
               .withBindGroupLayout(BindGroupLayouts.SAMPLER0)
               .withBindGroupLayout(GlobalLight.layout())
               .withShaderDefine("LG_LIGHT_UBO")
               .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
               .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
               .withPrimitiveTopology(PrimitiveTopology.QUADS)
               .withVertexShader(Identifier.fromNamespaceAndPath("liquidglass", "core/glass"))
               .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", "core/glass"))
               .build();
            // 26.3: ShaderSource is no longer a functional interface (getShader + getInclude + close).
            // Our pipelines reference ONLY liquidglass:core/* shaders, and our GLSL is self-contained
            // (#version 330 with inline UBO layouts, no #moj_import), so getInclude is never exercised.
            ShaderSource src = new ShaderSource() {
               @Override
               public String getShader(Identifier id, ShaderType type) {
                  return liquidGlassShader(id, type);
               }
               @Override
               public ShaderSource.CachedIncludeSource getInclude(Identifier id) {
                  return null;
               }
               @Override
               public void close() {}
            };
            CompiledRenderPipeline compiled = compile(dev, glass, src);
            if (compiled == null || compiled.isClosed()) {
               throw new IllegalStateException("glass pipeline did not compile (invalid)");
            }

            try {
               RenderPipeline gp = RenderPipeline.builder(new Snippet[0])
                  .withLocation(Identifier.fromNamespaceAndPath("liquidglass", "pipeline/glass_global"))
                  .withBindGroupLayout(BindGroupLayouts.GLOBALS)
                  .withBindGroupLayout(BindGroupLayouts.PROJECTION)
                  .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
                  .withBindGroupLayout(BindGroupLayouts.SAMPLER0)
                  .withBindGroupLayout(GlobalLight.layout())
                  .withShaderDefine("LG_GLOBAL_LIGHT")
                  .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
                  .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
                  .withPrimitiveTopology(PrimitiveTopology.QUADS)
                  .withVertexShader(Identifier.fromNamespaceAndPath("liquidglass", "core/glass"))
                  .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", "core/glass"))
                  .build();
               CompiledRenderPipeline gc = compile(dev, gp, src);
               glassGlobal = gc != null && !gc.isClosed() ? gp : null;
               LiquidGlassClient.LOG.info("[LiquidGlass] global-light glass {}", glassGlobal != null ? "compiled" : "invalid, plain glass");
            } catch (Throwable varGl) {
               glassGlobal = null;
               LiquidGlassClient.LOG.warn("[LiquidGlass] global-light glass unavailable: {}", varGl.toString());
            }

            try {
               tabTop = buildBackdropProgram(dev, src, "glass_tab_top");
               tabBot = buildBackdropProgram(dev, src, "glass_tab_bot");
               try {
                  capsule = buildBackdropProgram(dev, src, "glass_capsule");
                  ringGlass = buildBackdropProgram(dev, src, "glass_ring");
               } catch (Throwable varCap) {
                  capsule = null;
                  LiquidGlassClient.LOG.warn("[LiquidGlass] capsule pipeline unavailable: {}", varCap.toString());
               }
               if (tabTop != null && tabBot != null) {
                  LiquidGlassClient.LOG.info("[LiquidGlass] creative-tab pipelines compiled (edge-reflected refraction)");
               } else {
                  LiquidGlassClient.LOG.warn("[LiquidGlass] creative-tab pipelines invalid, tabs fall back to the plain glass strip");
               }
            } catch (Throwable varTab) {
               LiquidGlassClient.LOG.warn("[LiquidGlass] creative-tab pipelines unavailable: {}", varTab.toString());
            }

            try {
               RenderPipeline lp = RenderPipeline.builder(new Snippet[0])
                  .withLocation(Identifier.fromNamespaceAndPath("liquidglass", "pipeline/glass_line"))
                  .withBindGroupLayout(BindGroupLayouts.GLOBALS)
                  .withBindGroupLayout(BindGroupLayouts.PROJECTION)
                  .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
                  .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
                  .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
                  .withPrimitiveTopology(PrimitiveTopology.QUADS)
                  .withVertexShader(Identifier.fromNamespaceAndPath("liquidglass", "core/glass"))
                  .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", "core/glass_line"))
                  .build();
               CompiledRenderPipeline lc = compile(dev, lp, src);
               if (lc != null && !lc.isClosed()) {
                  line = lp;
               } else {
                  LiquidGlassClient.LOG.warn("[LiquidGlass] line pipeline invalid, slot separators fall back to outlines");
               }
            } catch (Throwable var7) {
               LiquidGlassClient.LOG.warn("[LiquidGlass] line pipeline unavailable: {}", var7.toString());
            }

            try {
               RenderPipeline bp = RenderPipeline.builder(new Snippet[0])
                  .withLocation(Identifier.fromNamespaceAndPath("liquidglass", "pipeline/glass_btn"))
                  .withBindGroupLayout(BindGroupLayouts.GLOBALS)
                  .withBindGroupLayout(BindGroupLayouts.PROJECTION)
                  .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
                  .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
                  .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
                  .withPrimitiveTopology(PrimitiveTopology.QUADS)
                  .withVertexShader(Identifier.fromNamespaceAndPath("liquidglass", "core/glass"))
                  .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", "core/glass_btn"))
                  .build();
               CompiledRenderPipeline bc = compile(dev, bp, src);
               if (bc != null && !bc.isClosed()) {
                  btn = bp;
               } else {
                  LiquidGlassClient.LOG.warn("[LiquidGlass] button pipeline invalid, buttons stay vanilla");
               }
            } catch (Throwable var6) {
               LiquidGlassClient.LOG.warn("[LiquidGlass] button pipeline unavailable: {}", var6.toString());
            }

            try {
               RenderPipeline rp = RenderPipeline.builder(new Snippet[0])
                  .withLocation(Identifier.fromNamespaceAndPath("liquidglass", "pipeline/glass_round"))
                  .withBindGroupLayout(BindGroupLayouts.GLOBALS)
                  .withBindGroupLayout(BindGroupLayouts.PROJECTION)
                  .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
                  .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
                  .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
                  .withPrimitiveTopology(PrimitiveTopology.QUADS)
                  .withVertexShader(Identifier.fromNamespaceAndPath("liquidglass", "core/glass"))
                  .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", "core/glass_round"))
                  .build();
               CompiledRenderPipeline rc = compile(dev, rp, src);
               if (rc != null && !rc.isClosed()) {
                  round = rp;
                  LiquidGlassClient.LOG.info("[LiquidGlass] round pipeline compiled (AA rounded rects)");
               } else {
                  LiquidGlassClient.LOG.warn("[LiquidGlass] round pipeline invalid, rounded fills use stepped fallback");
               }
            } catch (Throwable var9) {
               LiquidGlassClient.LOG.warn("[LiquidGlass] round pipeline unavailable: {}", var9.toString());
            }

            try {
               // an iOS home-screen widget's body + rim (glass_widget.fsh): round's vertex data, the global light's block
               RenderPipeline wp = RenderPipeline.builder(new Snippet[0])
                  .withLocation(Identifier.fromNamespaceAndPath("liquidglass", "pipeline/glass_widget"))
                  .withBindGroupLayout(BindGroupLayouts.GLOBALS)
                  .withBindGroupLayout(BindGroupLayouts.PROJECTION)
                  .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
                  .withBindGroupLayout(GlobalLight.layout())
                  .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
                  .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
                  .withPrimitiveTopology(PrimitiveTopology.QUADS)
                  .withVertexShader(Identifier.fromNamespaceAndPath("liquidglass", "core/glass"))
                  .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", "core/glass_widget"))
                  .build();
               CompiledRenderPipeline wc = compile(dev, wp, src);
               widget = wc != null && !wc.isClosed() ? wp : null;
               LiquidGlassClient.LOG.info("[LiquidGlass] widget pipeline {}", widget != null ? "compiled (iOS widget body + rim)" : "invalid, widgets use rounded fills");
            } catch (Throwable varWidget) {
               LiquidGlassClient.LOG.warn("[LiquidGlass] widget pipeline unavailable: {}", varWidget.toString());
            }

            try {
               RenderPipeline lp = RenderPipeline.builder(new Snippet[0])
                  .withLocation(Identifier.fromNamespaceAndPath("liquidglass", "pipeline/liquid"))
                  .withBindGroupLayout(BindGroupLayouts.GLOBALS)
                  .withBindGroupLayout(BindGroupLayouts.PROJECTION)
                  .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
                  .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
                  .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
                  .withPrimitiveTopology(PrimitiveTopology.QUADS)
                  .withVertexShader(Identifier.fromNamespaceAndPath("liquidglass", "core/glass"))
                  .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", "core/liquid"))
                  .build();
               CompiledRenderPipeline lc = compile(dev, lp, src);
               if (lc != null && !lc.isClosed()) {
                  liquid = lp;
                  LiquidGlassClient.LOG.info("[LiquidGlass] liquid pipeline compiled (loading drop)");
               } else {
                  LiquidGlassClient.LOG.warn("[LiquidGlass] liquid pipeline invalid, loading screens keep vanilla dots");
               }
            } catch (Throwable var10) {
               LiquidGlassClient.LOG.warn("[LiquidGlass] liquid pipeline unavailable: {}", var10.toString());
            }

            try {
               RenderPipeline ap = RenderPipeline.builder(new Snippet[0])
                  .withLocation(Identifier.fromNamespaceAndPath("liquidglass", "pipeline/ring_arc"))
                  .withBindGroupLayout(BindGroupLayouts.GLOBALS)
                  .withBindGroupLayout(BindGroupLayouts.PROJECTION)
                  .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
                  .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
                  .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
                  .withPrimitiveTopology(PrimitiveTopology.QUADS)
                  .withVertexShader(Identifier.fromNamespaceAndPath("liquidglass", "core/glass"))
                  .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", "core/ring_arc"))
                  .build();
               CompiledRenderPipeline ac = compile(dev, ap, src);
               if (ac != null && !ac.isClosed()) {
                  ringArc = ap;
                  LiquidGlassClient.LOG.info("[LiquidGlass] ring pipelines: arc={} glassRing={}", true, ringGlass != null);
               } else {
                  LiquidGlassClient.LOG.warn("[LiquidGlass] ring arc pipeline invalid");
               }
            } catch (Throwable varArc) {
               LiquidGlassClient.LOG.warn("[LiquidGlass] ring arc pipeline unavailable: {}", varArc.toString());
            }

            try {
               RenderPipeline lensP = RenderPipeline.builder(new Snippet[0])
                  .withLocation(Identifier.fromNamespaceAndPath("liquidglass", "pipeline/glass_lens"))
                  .withBindGroupLayout(BindGroupLayouts.GLOBALS)
                  .withBindGroupLayout(BindGroupLayouts.PROJECTION)
                  .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
                  .withBindGroupLayout(BindGroupLayouts.SAMPLER0)
                  .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
                  .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
                  .withPrimitiveTopology(PrimitiveTopology.QUADS)
                  .withVertexShader(Identifier.fromNamespaceAndPath("liquidglass", "core/glass"))
                  .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", "core/glass_lens"))
                  .build();
               CompiledRenderPipeline lensC = compile(dev, lensP, src);
               if (lensC != null && !lensC.isClosed()) {
                  lens = lensP;
                  LiquidGlassClient.LOG.info("[LiquidGlass] lens pipeline compiled (refracting knob / thumb)");
               } else {
                  LiquidGlassClient.LOG.warn("[LiquidGlass] lens pipeline invalid, knob/thumb falls back to frosted white");
               }
            } catch (Throwable varLens) {
               LiquidGlassClient.LOG.warn("[LiquidGlass] lens pipeline unavailable: {}", varLens.toString());
            }

            try {
               // Glass minimap (dev.s1mp1e.client.minimap): same bind groups as the backdrop programs, but Sampler0 is the
               // minimap's own ring texture (MinimapRenderState's TextureSetup), not the scene backdrop.
               minimap = buildBackdropProgram(dev, src, "minimap");
               if (minimap != null) {
                  LiquidGlassClient.LOG.info("[LiquidGlass] minimap pipeline compiled");
               } else {
                  LiquidGlassClient.LOG.warn("[LiquidGlass] minimap pipeline invalid, the minimap is unavailable");
               }
            } catch (Throwable varMap) {
               minimap = null;
               LiquidGlassClient.LOG.warn("[LiquidGlass] minimap pipeline unavailable: {}", varMap.toString());
            }

            try {
               // 3D 小地圖（minimap3d.fsh）：Sampler0 = 顏色環狀貼圖、Sampler1 = 地形（高度＋原色）、Sampler2 = 每幀的相機參數
               minimap3d = RenderPipeline.builder(new Snippet[0])
                  .withLocation(Identifier.fromNamespaceAndPath("liquidglass", "pipeline/minimap3d"))
                  .withBindGroupLayout(BindGroupLayouts.GLOBALS)
                  .withBindGroupLayout(BindGroupLayouts.PROJECTION)
                  .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
                  .withBindGroupLayout(BindGroupLayouts.SAMPLER0_SAMPLER1_SAMPLER2)
                  .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
                  .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
                  .withPrimitiveTopology(PrimitiveTopology.QUADS)
                  .withVertexShader(Identifier.fromNamespaceAndPath("liquidglass", "core/glass"))
                  .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", "core/minimap3d"))
                  .build();
               CompiledRenderPipeline c3 = compile(dev, minimap3d, src);
               if (c3 == null || c3.isClosed()) minimap3d = null;
               LiquidGlassClient.LOG.info("[LiquidGlass] minimap3d pipeline {}", minimap3d != null ? "compiled" : "invalid, the minimap stays 2D");
            } catch (Throwable var3d) {
               minimap3d = null;
               LiquidGlassClient.LOG.warn("[LiquidGlass] minimap3d pipeline unavailable: {}", var3d.toString());
            }

            try {
               RenderPipeline fp = RenderPipeline.builder(new Snippet[0])
                  .withLocation(Identifier.fromNamespaceAndPath("liquidglass", "pipeline/glass_fade"))
                  .withBindGroupLayout(BindGroupLayouts.GLOBALS)
                  .withBindGroupLayout(BindGroupLayouts.PROJECTION)
                  .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
                  .withBindGroupLayout(BindGroupLayouts.SAMPLER0)
                  .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
                  .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
                  .withPrimitiveTopology(PrimitiveTopology.QUADS)
                  .withVertexShader(Identifier.fromNamespaceAndPath("liquidglass", "core/glass"))
                  .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", "core/glass_fade"))
                  .build();
               CompiledRenderPipeline fc = compile(dev, fp, src);
               if (fc != null && !fc.isClosed()) {
                  fade = fp;
               } else {
                  LiquidGlassClient.LOG.warn("[LiquidGlass] fade pipeline invalid, screen dissolve off");
               }
            } catch (Throwable var5) {
               LiquidGlassClient.LOG.warn("[LiquidGlass] fade pipeline unavailable: {}", var5.toString());
            }

            try {
               RenderPipeline ip = RenderPipeline.builder(new Snippet[0])
                  .withLocation(Identifier.fromNamespaceAndPath("liquidglass", "pipeline/s1mp1e_intro"))
                  .withBindGroupLayout(BindGroupLayouts.GLOBALS)
                  .withBindGroupLayout(BindGroupLayouts.PROJECTION)
                  .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
                  .withBindGroupLayout(BindGroupLayouts.SAMPLER0)
                  .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
                  .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
                  .withPrimitiveTopology(PrimitiveTopology.QUADS)
                  .withVertexShader(Identifier.fromNamespaceAndPath("liquidglass", "core/glass"))
                  .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", "core/s1mp1e_intro"))
                  .build();
               CompiledRenderPipeline ic = compile(dev, ip, src);
               if (ic != null && !ic.isClosed()) {
                  intro = ip;
                  LiquidGlassClient.LOG.info("[LiquidGlass] intro pipeline compiled (S1mp1e brand intro)");
               } else {
                  LiquidGlassClient.LOG.warn("[LiquidGlass] intro pipeline invalid, boot/world-entry falls back to vanilla");
               }
            } catch (Throwable varIntro) {
               LiquidGlassClient.LOG.warn("[LiquidGlass] intro pipeline unavailable: {}", varIntro.toString());
            }

            sampler = dev.createSampler(AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE, FilterMode.LINEAR, FilterMode.LINEAR, 1, OptionalDouble.empty());
            state = 1;
            LiquidGlassClient.LOG.info("[LiquidGlass] glass pipeline compiled - real refraction ACTIVE");
         } catch (Throwable var8) {
            state = -1;
            LiquidGlassClient.LOG.warn("[LiquidGlass] glass pipeline unavailable, using primitive fallback: {}", var8.toString());
         }

         return state == 1;
      }
   }

   /** Neutral frost, used only as a fallback when there is no world AND the panorama grab could not run. */
   private static final Vector4f NEUTRAL_BACKDROP = new Vector4f(0.34F, 0.36F, 0.40F, 1.0F);

   /** Benchmark only: skip the per-frame backdrop copy to measure what it costs (the glass then shows stale content). */
   private static final boolean BENCH_NO_COPY = Boolean.getBoolean("s1mp1e.bench.nocopy");

   /**
    * Copy only the parts of the frame the glass reads, instead of the whole frame. A glass fragment samples the backdrop
    * at its own position plus the refraction offset, which is at most 0.08 * edgeFactor * screen height with
    * edgeFactor = tan(thetaI - thetaT) <= tan(90deg - asin(1/1.4)) = 0.98 (glass.fsh, IOR 1.4), plus the 3x3 frost
    * kernel (<= 4 px each way). So every element that samples the backdrop gets its bounds widened by that margin;
    * overlapping boxes are merged; everything else in the backdrop texture is never read.
    * On by default (4K benchmark: explore 661 -> 697 FPS, chunk loading 661 -> 707, identical picture; 723 debug
    * screenshots with no glass pixel reading outside the copied boxes). {@code -Ds1mp1e.glass.fullCopy=true} turns it
    * off; {@code -Ds1mp1e.glass.copyDebug=true} paints the backdrop magenta first, so any glass pixel that reads outside
    * the copied boxes shows up magenta in a screenshot.
    */
   // 26.3: the copies go through renderpearl (raw glCopyImageSubData mixed into its frame was implicated in native crashes
   // on this version), so the partial copy works on OpenGL and Vulkan alike. -Ds1mp1e.glass.fullCopy=true or
   // S1MP1E_GLASS_FULLCOPY=1 copies the whole frame instead.
   private static final boolean PARTIAL_COPY = !Boolean.getBoolean("s1mp1e.glass.fullCopy")
         && !"1".equals(System.getenv("S1MP1E_GLASS_FULLCOPY"));
   private static final boolean COPY_DEBUG = Boolean.getBoolean("s1mp1e.glass.copyDebug");
   private static final Vector4f DEBUG_MAGENTA = new Vector4f(1.0F, 0.0F, 1.0F, 1.0F);
   /** Boxes in GUI coordinates (x0, y0, x1, y1) of this frame's backdrop readers; null = copy the whole frame. */
   private static int[] readers = new int[256];
   private static int readerCount = -1;   // -1: unknown this frame -> full copy

   /** Called at GuiRenderer.render HEAD, before {@link #grabBackdrop()}, with the fully extracted GUI of this frame. */
   public static void collectReaders(net.minecraft.client.renderer.state.gui.GuiRenderState rs) {
      readerCount = -1;
      if (!PARTIAL_COPY || state != 1 || grabView == null || rs == null) {
         return;
      }
      final int[] n = {0};
      final boolean[] unknown = {false};
      final GpuTextureView view = grabView;
      try {
         rs.forEachElement(e -> {
            net.minecraft.client.gui.render.TextureSetup ts = e.textureSetup();
            if (ts == null) {
               return;
            }
            // an iOS material element reads its blurred backdrop, made from the sharp one around it: copy that too
            int reach = IosBlur.isBlurView(ts.texure0()) ? IosBlur.marginGuiPx(ts.texure0()) : 0;
            if (reach == 0 && ts.texure0() != view && ts.texure1() != view && ts.texure2() != view) {
               return;
            }
            net.minecraft.client.gui.navigation.ScreenRectangle b = e.bounds();
            if (b == null) { unknown[0] = true; return; }
            if (n[0] * 4 + 4 > readers.length) readers = java.util.Arrays.copyOf(readers, readers.length * 2);
            int i = n[0]++ * 4;
            readers[i] = b.left() - reach; readers[i + 1] = b.top() - reach; readers[i + 2] = b.right() + reach; readers[i + 3] = b.bottom() + reach;
         }, net.minecraft.client.renderer.state.gui.GuiRenderState.TraverseRange.ALL);
      } catch (Throwable t) {
         return;   // unknown -> full copy
      }
      if (!unknown[0]) readerCount = n[0];
   }

   private static java.lang.reflect.Field encoderBackend;
   private static boolean partialBroken;

   /**
    * The backend behind renderpearl's command encoder. OpenGL's copyTextureToTexture blits with width/height as the END
    * corner (still so in 26.3), which the front end's region check rejects for any box that does not start at (0, 0);
    * the backend call does the same blit through renderpearl's own GL state handling, without that check.
    */
   private static com.mojang.renderpearl.backend.api.CommandEncoderBackend backendOf(Object enc) throws ReflectiveOperationException {
      if (encoderBackend == null) {
         encoderBackend = enc.getClass().getDeclaredField("backend");
         encoderBackend.setAccessible(true);
      }
      return (com.mojang.renderpearl.backend.api.CommandEncoderBackend) encoderBackend.get(enc);
   }

   /** Copy the boxes the glass reads this frame. False = copy everything instead. */
   private static boolean copyReaders(GpuDevice dev, RenderTarget main, int w, int h) {
      if (readerCount < 0 || partialBroken) {
         return false;
      }
      var enc = dev.createCommandEncoder();
      if (COPY_DEBUG) enc.clearColorTexture(grabTex, DEBUG_MAGENTA);
      if (readerCount == 0) {
         return true;   // no glass reads the backdrop this frame
      }
      int scale = Minecraft.getInstance().getWindow().getGuiScale();
      int margin = (int) Math.ceil(0.08 * 0.98 * h) + 8;
      // widen to pixels, then merge overlapping boxes until none overlap
      java.util.ArrayList<int[]> boxes = new java.util.ArrayList<>(readerCount);
      for (int k = 0; k < readerCount; k++) {
         int i = k * 4;
         int x0 = Math.max(0, readers[i] * scale - margin), x1 = Math.min(w, readers[i + 2] * scale + margin);
         int y0 = Math.max(0, readers[i + 1] * scale - margin), y1 = Math.min(h, readers[i + 3] * scale + margin);
         if (x1 > x0 && y1 > y0) boxes.add(new int[]{x0, y0, x1, y1});
      }
      boolean merged = true;
      while (merged) {
         merged = false;
         outer:
         for (int a = 0; a < boxes.size(); a++) {
            for (int b = a + 1; b < boxes.size(); b++) {
               int[] p = boxes.get(a), q = boxes.get(b);
               if (p[0] < q[2] && q[0] < p[2] && p[1] < q[3] && q[1] < p[3]) {
                  p[0] = Math.min(p[0], q[0]); p[1] = Math.min(p[1], q[1]);
                  p[2] = Math.max(p[2], q[2]); p[3] = Math.max(p[3], q[3]);
                  boxes.remove(b);
                  merged = true;
                  break outer;
               }
            }
         }
      }
      long area = 0;
      for (int[] bx : boxes) area += (long) (bx[2] - bx[0]) * (bx[3] - bx[1]);
      if (!COPY_DEBUG && area * 10 >= (long) w * h * 9) {
         return false;   // nearly the whole frame anyway: one copy is cheaper than many
      }
      try {
         // rows count up from the bottom on both backends (see screenY)
         if (openGlBackend()) {
            // OpenGL: the blit takes the END corner (see backendOf)
            var be = backendOf(enc);
            for (int[] bx : boxes) {
               be.copyTextureToTexture(main.getColorTexture(), grabTex, 0, bx[0], h - bx[3], bx[0], h - bx[3], bx[2], h - bx[1]);
            }
         } else {
            // Vulkan: vkCmdCopyImage with a true extent. S1mp1e perf.DirectPresent: on a flipped frame main is stored top row
            // first, so the rows are the GUI's own (top-origin) ones
            boolean top = DirectPresent.flipped();
            for (int[] bx : boxes) {
               int sy = top ? bx[1] : h - bx[3];
               enc.copyTextureToTexture(main.getColorTexture(), grabTex, 0, bx[0], sy, bx[0], sy, bx[2] - bx[0], bx[3] - bx[1]);
            }
         }
      } catch (Throwable t) {
         partialBroken = true;
         LiquidGlassClient.LOG.warn("[LiquidGlass] partial backdrop copy failed, copying whole frames from now on: {}", t.toString());
         return false;
      }
      return true;
   }

   public static void grabBackdrop() {
      if (state == 1) {
         frameNo++;
         closeRetired();
         try {
            RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
            int w = main.width;
            int h = main.height;
            if (w <= 0 || h <= 0) {
               return;
            }

            GpuDevice dev = RenderSystem.getDevice();
            if (grabTex == null || gw != w || gh != h) {
               retire(grabView, grabTex);   // this frame's GUI elements were extracted with the old view
               grabView = null;
               grabTex = null;

               // usage 13 = COPY_DST | TEXTURE_BINDING | RENDER_ATTACHMENT (the last so it can be cleared, below)
               grabTex = dev.createTexture("liquidglass_backdrop", 13, main.getColorTexture().getFormat(), w, h, 1, 1);
               grabView = dev.createTextureView(grabTex);
               gw = w;
               gh = h;
            }

            // Deferred GUI: this grab (GuiRenderer.render HEAD, before any GUI draws) is the world. In a world that is
            // the right backdrop for every glass panel. With NO world the main target is still empty here (the menu
            // panorama is drawn LATER, inside the GUI), so clear to a neutral frost; {@link MenuBackdrop} re-grabs the
            // panorama mid-draw. (Copying the PREVIOUS frame instead would include last frame's glass panels, so a large
            // panel refracts itself and converges to black — tried on 26.3, rejected.)
            if (Minecraft.getInstance().level == null) {
               dev.createCommandEncoder().clearColorTexture(grabTex, NEUTRAL_BACKDROP);
            } else if (!BENCH_NO_COPY && !copyReaders(dev, main, w, h)) {
               dev.createCommandEncoder().copyTextureToTexture(main.getColorTexture(), grabTex, 0, 0, 0, 0, 0, w, h);
            }
            // the iOS material blurs this frame's elements asked for, from the fresh backdrop
            IosBlur.render(grabView);
         } catch (Throwable var4) {
            state = -1;
            LiquidGlassClient.LOG.warn("[LiquidGlass] backdrop grab failed, disabling refraction: {}", var4.toString());
         }
      }
   }

   /**
    * Mid-draw re-grab of the base backdrop from the (partially drawn) framebuffer: used only with NO world, called by
    * {@link MenuBackdrop} at the draw split right before the first glass panel, so the panels refract the menu panorama /
    * background that has by then been drawn. Assumes {@code grabTex} already exists at the current size (created at the
    * HEAD grab this frame). Returns true if the copy ran.
    */
   /** The glass backdrop view, if refraction is live and the texture exists at the main target's current size. */
   public static GpuTextureView backdropViewIfReady() {
      if (state != 1 || grabTex == null || grabView == null) return null;
      RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
      return main.width == gw && main.height == gh ? grabView : null;
   }

   public static boolean grabBackdropNow() {
      if (state != 1 || grabTex == null) {
         return false;
      }
      try {
         RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
         int w = main.width;
         int h = main.height;
         if (w <= 0 || h <= 0 || w != gw || h != gh) {
            return false;
         }
         RenderSystem.getDevice().createCommandEncoder().copyTextureToTexture(main.getColorTexture(), grabTex, 0, 0, 0, 0, 0, w, h);
         return true;
      } catch (Throwable t) {
         LiquidGlassClient.LOG.warn("[LiquidGlass] panorama backdrop grab failed: {}", t.toString());
         return false;
      }
   }

   /** True for the pipelines that refract the base backdrop (grabView) — the glass panels, tabs, ring and lens. */
   public static boolean samplesBackdrop(RenderPipeline p) {
      return p != null && (p == glass || p == glassGlobal || p == round || p == tabTop || p == tabBot || p == capsule || p == ringGlass || p == lens);
   }

   public static void grabSnapshot() {
      if (state == 1) {
         try {
            RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
            int w = main.width;
            int h = main.height;
            if (w <= 0 || h <= 0) {
               return;
            }

            GpuDevice dev = RenderSystem.getDevice();
            if (snapTex == null || sw0 != w || sh0 != h) {
               retire(snapView, snapTex);
               snapView = null;
               snapTex = null;

               snapTex = dev.createTexture("liquidglass_snapshot", 5, main.getColorTexture().getFormat(), w, h, 1, 1);
               snapView = dev.createTextureView(snapTex);
               sw0 = w;
               sh0 = h;
            }

            dev.createCommandEncoder().copyTextureToTexture(main.getColorTexture(), snapTex, 0, 0, 0, 0, 0, w, h);
         } catch (Throwable var4) {
            LiquidGlassClient.LOG.warn("[LiquidGlass] snapshot failed: {}", var4.toString());
         }
      }
   }

   /**
    * The top-layer backdrop view, (re)created at the main target's size. Called at EXTRACTION time (the card's
    * {@code TextureSetup} needs the view object); its CONTENT is copied later, mid-draw, by {@link #grabOverlay()}.
    * Returns null when unavailable, so callers fall back to the world-only {@link #backdropView()}.
    */
   /** 26.3: tooltip mid-draw re-grab (TooltipLayer.grabAtSplit); off → the card refracts the base backdrop instead. */
   public static final boolean TOOLTIP_GRAB = Boolean.getBoolean("s1mp1e.glass.tooltipGrab");
   /** The menu morph's mid-draw copy (on unless {@code -Ds1mp1e.glass.morphGrab=false}). */
   public static final boolean MORPH_GRAB = !"false".equalsIgnoreCase(System.getProperty("s1mp1e.glass.morphGrab"));

   public static GpuTextureView overlayView() {
      if (!TOOLTIP_GRAB) {
         return null;
      }
      return overlayViewForMorph();
   }

   /**
    * The top-layer backdrop for the menu morph glass ({@link MorphGlass}): the same mid-draw copy as {@link #overlayView}
    * but not gated on {@link #TOOLTIP_GRAB} (the menu always refracts the screen under it; {@code -Ds1mp1e.glass.morphGrab=false}
    * turns it off). Null when unavailable: the morph then refracts the world backdrop.
    */
   public static GpuTextureView overlayViewForMorph() {
      if (state != 1 || overlayFailed || !MORPH_GRAB) {
         return null;
      }
      try {
         RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
         int w = main.width;
         int h = main.height;
         if (w <= 0 || h <= 0) {
            return null;
         }
         if (overlayTex == null || ow != w || oh != h) {
            retire(overlayView, overlayTex);
            overlayView = null;
            overlayTex = null;
            GpuDevice dev = RenderSystem.getDevice();
            overlayTex = dev.createTexture("liquidglass_overlay_backdrop", 5, main.getColorTexture().getFormat(), w, h, 1, 1);
            overlayView = dev.createTextureView(overlayTex);
            ow = w;
            oh = h;
         }
         return overlayView;
      } catch (Throwable t) {
         overlayFailed = true;
         LiquidGlassClient.LOG.warn("[LiquidGlass] top-layer backdrop unavailable, tooltip glass refracts the world backdrop: {}", t.toString());
         return null;
      }
   }

   /** The existing top-layer backdrop view without (re)creating it (dev probe). */
   public static GpuTextureView currentOverlayView() {
      return overlayView;
   }

   /** Copy the main target (everything the GUI has drawn so far this frame) into the top-layer backdrop. Called between
    *  two GUI render passes, never inside one. Returns true when the copy was issued. */
   public static boolean grabOverlay() {
      if (state != 1 || overlayTex == null) {
         return false;
      }
      try {
         RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
         if (main.width != ow || main.height != oh) {
            return false;   // resized between extraction and draw: keep last frame's copy for this one frame
         }
         RenderSystem.getDevice().createCommandEncoder().copyTextureToTexture(main.getColorTexture(), overlayTex, 0, 0, 0, 0, 0, ow, oh);
         IosBlur.renderOverlay(overlayView);   // the iOS material blur of this frame's tooltip cards
         return true;
      } catch (Throwable t) {
         overlayFailed = true;
         LiquidGlassClient.LOG.warn("[LiquidGlass] top-layer backdrop grab failed, tooltip glass refracts the world backdrop: {}", t.toString());
         return false;
      }
   }

   // ---- the layer backdrop: what the GUI has drawn under a glass element (S1mp1e's tab bar and page glass) ----

   private static GpuTexture layerTex;
   private static GpuTextureView layerView;
   private static int lw, lh;
   private static boolean layerFailed;

   /**
    * The backdrop of glass drawn inside a {@code GlassWidgets.beginLayer} … {@code endLayer} (the title screen's tab bar,
    * its capsules and page buttons): a mid-draw copy of everything the GUI drew before it, so it refracts the page and the
    * veil under it — not the clean panorama the base backdrop holds. (Re)created at extraction time at the main target's
    * size; its content is copied at the layer split ({@link #grabLayer}). Null when unavailable (the base backdrop is used).
    */
   public static GpuTextureView layerView() {
      if (state != 1 || layerFailed) {
         return null;
      }
      try {
         RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
         int w = main.width;
         int h = main.height;
         if (w <= 0 || h <= 0) {
            return null;
         }
         if (layerTex == null || lw != w || lh != h) {
            retire(layerView, layerTex);
            layerView = null;
            layerTex = null;
            GpuDevice dev = RenderSystem.getDevice();
            layerTex = dev.createTexture("liquidglass_layer_backdrop", 5, main.getColorTexture().getFormat(), w, h, 1, 1);
            layerView = dev.createTextureView(layerTex);
            lw = w;
            lh = h;
         }
         return layerView;
      } catch (Throwable t) {
         layerFailed = true;
         LiquidGlassClient.LOG.warn("[LiquidGlass] layer backdrop unavailable, layered glass refracts the base backdrop: {}", t.toString());
         return null;
      }
   }

   /** At the layer split (between two GUI render passes): copy everything drawn so far into the layer backdrop. */
   public static boolean grabLayer() {
      if (state != 1 || layerTex == null) {
         return false;
      }
      try {
         RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
         if (main.width != lw || main.height != lh) {
            return false;
         }
         RenderSystem.getDevice().createCommandEncoder().copyTextureToTexture(main.getColorTexture(), layerTex, 0, 0, 0, 0, 0, lw, lh);
         return true;
      } catch (Throwable t) {
         layerFailed = true;
         LiquidGlassClient.LOG.warn("[LiquidGlass] layer backdrop grab failed: {}", t.toString());
         return false;
      }
   }

   public static boolean usable() {
      return state == 1 && grabView != null && sampler != null;
   }

   public static GpuTextureView backdropView() {
      return grabView;
   }

   public static GpuSampler sampler() {
      return sampler;
   }
}
