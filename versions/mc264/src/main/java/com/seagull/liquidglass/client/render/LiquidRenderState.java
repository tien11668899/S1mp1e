package com.seagull.liquidglass.client.render;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import org.joml.Matrix3x2f;
import org.joml.Matrix3x2fc;
import org.jspecify.annotations.Nullable;

/**
 * The loading screens' liquid drop ({@code dev.s1mp1e.client.gui.LiquidLoader}), drawn by {@link GlassPipeline#liquid()}
 * ({@code liquid.fsh}) — the 26.3 equivalent of 1.21.1's {@code GlassRenderer.liquid}.
 *
 * <p>A square quad of half-size {@code half} centred on the drop and turned by {@code angle}, so the two discs lie on
 * its local x axis; the disc offset and radius travel as integer offsets on U / V (see the shader header), 255 steps of
 * the half-size each. The quad needs no AA pad: the drop stays well inside it. Float coordinates, so the drop moves
 * sub-pixel.
 */
public final class LiquidRenderState implements GuiElementRenderState {

   private final RenderPipeline pipeline;
   private final Matrix3x2fc pose;
   private final float cx;
   private final float cy;
   private final float ux;   // the quad's local x axis, scaled to the half-size
   private final float uy;
   private final int color;
   private final int sepStep;      // 0..255
   private final int radiusStep;   // 0..255
   @Nullable
   private final ScreenRectangle scissor;
   @Nullable
   private final ScreenRectangle bounds;

   /**
    * @param half   half-size of the quad (GUI px)
    * @param angle  direction of the disc axis (radians)
    * @param sep    distance from the centre to each disc centre (GUI px)
    * @param radius disc radius (GUI px)
    * @param color  packed ARGB fill (straight alpha)
    */
   public LiquidRenderState(RenderPipeline pipeline, Matrix3x2fc pose, float cx, float cy, float half, float angle,
                            float sep, float radius, int color, @Nullable ScreenRectangle scissor) {
      scissor = GuiAmbient.scissor(scissor);
      this.pipeline = pipeline;
      this.pose = new Matrix3x2f(pose);
      this.cx = cx;
      this.cy = cy;
      this.ux = (float) Math.cos(angle) * half;
      this.uy = (float) Math.sin(angle) * half;
      this.color = GuiAmbient.argb(color);
      this.sepStep = step(sep, half);
      this.radiusStep = step(radius, half);
      this.scissor = scissor;
      float ext = Math.abs(this.ux) + Math.abs(this.uy);   // half-extent of the turned quad's box
      int bx0 = (int) Math.floor(cx - ext);
      int by0 = (int) Math.floor(cy - ext);
      int bx1 = (int) Math.ceil(cx + ext);
      int by1 = (int) Math.ceil(cy + ext);
      ScreenRectangle b = new ScreenRectangle(bx0, by0, Math.max(1, bx1 - bx0), Math.max(1, by1 - by0)).transformMaxBounds(this.pose);
      this.bounds = scissor != null ? scissor.intersection(b) : b;
   }

   private static int step(float v, float half) {
      return half <= 0.0F ? 0 : Math.round(Math.max(0.0F, Math.min(1.0F, v / half)) * 255.0F);
   }

   public void buildVertices(VertexConsumer vc) {
      float ou = 4.0F * this.sepStep;      // codes, stripped again in liquid.fsh
      float ov = 4.0F * this.radiusStep;
      corner(vc, 0.0F, 0.0F, ou, ov);
      corner(vc, 0.0F, 1.0F, ou, ov);
      corner(vc, 1.0F, 1.0F, ou, ov);
      corner(vc, 1.0F, 0.0F, ou, ov);
   }

   /** One corner at local (lu, lv): the local x axis is (ux, uy), the local y axis that turned a quarter (-uy, ux). */
   private void corner(VertexConsumer vc, float lu, float lv, float ou, float ov) {
      float a = 2.0F * lu - 1.0F;
      float b = 2.0F * lv - 1.0F;
      float x = this.cx + a * this.ux - b * this.uy;
      float y = this.cy + a * this.uy + b * this.ux;
      vc.addVertexWith2DPose(this.pose, x, y).setUv(lu + ou, lv + ov).setColor(this.color);
   }

   public net.minecraft.client.gui.GuiPipeline pipeline() {
      return com.seagull.liquidglass.client.render.GuiPipes.of(this.pipeline);
   }

   public TextureSetup textureSetup() {
      return TextureSetup.noTexture();
   }

   @Nullable
   public ScreenRectangle scissorArea() {
      return this.scissor;
   }

   @Nullable
   public ScreenRectangle bounds() {
      return this.bounds;
   }
}
