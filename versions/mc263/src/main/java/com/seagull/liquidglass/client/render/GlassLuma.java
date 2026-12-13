package com.seagull.liquidglass.client.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Optional;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.resources.Identifier;


/**
 * The luma behind each glass-group member, for UIKit's look flip (GlassGroups.lumaRead): iOS's CABackdropLayer tracks
 * the luma of what its glass refracts (tracksLuma, lumaUpdateRate 0.25) and UIKit flips the glass and its content to the
 * light look over a very bright backdrop. At the end of the GUI draw a 64 x 1 pass (glass_luma.fsh) takes nine taps
 * across every member from the backdrop its glass refracted this frame — the layer copy when there was one — and the
 * pixel row is copied to a buffer, read a few frames later (no wait). Render thread only.
 */
public final class GlassLuma {
   private GlassLuma() {
   }

   private static final int W = GlassGroups.MAX, RING = 3;
   /** The layer backdrop was copied this frame (TooltipLayer.grabLayerAtSplit): the title UI's glass refracted it. */
   public static boolean layerFresh;
   private static boolean failed;
   private static GpuTexture tex;
   private static GpuTextureView view;
   private static final GpuBuffer[] buf = new GpuBuffer[RING];
   private static final Object[][] keys = new Object[RING][];
   private static final int[] counts = new int[RING], age = new int[RING];
   private static int next, frame;

   private static com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline pipeline;
   private static final boolean[] busy = new boolean[RING];
   private static final boolean[] ready = new boolean[RING];

   /** GuiRenderer.render RETURN: every other frame, the luma of this frame's members (GlassGroups.drawn*). */
   public static void run() {
      boolean layer = layerFresh;
      layerFresh = false;
      if (failed || (++frame & 1) != 0) return;
      int n = GlassGroups.drawnCount();
      if (n == 0) return;
      int slot = next;
      if (busy[slot]) {
         if (++age[slot] < 30) return;   // still in flight: skip this frame (one lost for good is given up)
         busy[slot] = false;
      }
      GpuTextureView src = layer ? GlassPipeline.layerView() : null;
      if (src == null) src = GlassPipeline.backdropView();
      if (src == null) return;
      try {
         GpuDevice dev = RenderSystem.getDevice();
         if (tex == null) {
            tex = dev.createTexture(() -> "s1mp1e glass luma", GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_COPY_SRC
                  | GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.RGBA8_UNORM, W, 1, 1, 1);
            view = dev.createTextureView(tex);
            for (int i = 0; i < RING; i++) {
               buf[i] = dev.createBuffer(() -> "s1mp1e glass luma readback", GpuBuffer.USAGE_MAP_READ | GpuBuffer.USAGE_COPY_DST, W * 4L);
            }
         }
         if (pipeline == null || pipeline.isClosed()) pipeline = compile();
         CommandEncoder enc = dev.createCommandEncoder();
         try (RenderPass pass = enc.createRenderPass(() -> "s1mp1e glass luma", view, Optional.empty())) {
            pass.setPipeline(pipeline);
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("Sampler0", src, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
            pass.draw(6, 1, 0, 0);
         }
         final int s = slot;
         busy[s] = true;
         ready[s] = false;
         keys[s] = Arrays.copyOf(GlassGroups.drawnKeys(), n);
         counts[s] = n;
         age[s] = 0;
         enc.copyTextureToBuffer(tex, buf[s], 0L, () -> ready[s] = true, 0);
         next = (slot + 1) % RING;
      } catch (Throwable t) {
         fail(t);
      }
   }

   /** Each frame (GuiRenderer.render HEAD): finished readbacks go to the look states. */
   public static void poll() {
      for (int i = 0; i < RING; i++) {
         if (!busy[i] || !ready[i]) continue;
         busy[i] = false;
         ready[i] = false;
         read(i);
      }
   }

   private static void read(int i) {
      try (GpuBufferSlice.MappedView mv = buf[i].map(0L, W * 4L, true, false)) {
         ByteBuffer d = mv.data();
         for (int j = 0; j < counts[i]; j++) {
            Object k = keys[i][j];
            if (k != null) GlassGroups.lumaRead(k, (d.get(j * 4) & 0xFF) / 255.0F);
         }
      } catch (Throwable t) {
         fail(t);
      }
   }

   private static com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline compile() {
      com.mojang.renderpearl.api.pipeline.RenderPipeline p = com.mojang.renderpearl.api.pipeline.RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("liquidglass", "pipeline/glass_luma"))
            .withBindGroupLayout(BindGroupLayouts.GLOBALS)
            .withBindGroupLayout(BindGroupLayouts.SAMPLER0)
            .withBindGroupLayout(GlobalLight.layout())
            .withVertexShader(Identifier.fromNamespaceAndPath("liquidglass", "core/glass_luma"))
            .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", "core/glass_luma"))
            .withColorTargetState(new ColorTargetState(Optional.empty(), GpuFormat.RGBA8_UNORM, ColorTargetState.WRITE_ALL))
            .withCull(false)
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .build();
      com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline c = RenderSystem.getCompiledPipeline(p);
      if (c == null || c.isClosed()) throw new IllegalStateException("glass luma pipeline did not compile");
      return c;
   }

   private static void fail(Throwable t) {
      failed = true;
      com.seagull.liquidglass.client.LiquidGlassClient.LOG.warn("[LiquidGlass] glass luma readback off (no look flips): {}", t.toString());
   }
}
