package dev.s1mp1e.client.gui;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.seagull.liquidglass.client.mixin.GuiGraphicsExtractorAccessor;
import java.util.Arrays;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import org.joml.Matrix3x2f;
import org.joml.Matrix3x2fc;
import org.jspecify.annotations.Nullable;

/**
 * 很多個小色塊（一個圖示的剪影、外框）合成一個 GUI 元素。
 *
 * <p>26.x 的 GUI 每 {@code fill} 一次就排進一個元素，排進去時要和這一幀已經排好的元素一個一個比有沒有重疊（決定畫在哪一層）——
 * 一個 16x16 圖示的剪影逐像素 fill 是好幾百個元素，HUD 上幾個圖示就是上千個，比對的次數是平方成長：2026-11-30 的剖析裡
 * ArmorHUD、PotionHUD 的剪影佔了渲染執行緒三成五的時間（每幀約 0.45 ms）。合成一個元素只比對一次，頂點照樣一個一個色塊輸出，
 * 畫出來一模一樣。
 */
public final class PixelBatchRenderState implements GuiElementRenderState {
    private final Matrix3x2f pose;
    private final int[] rects;    // 每個色塊 x0, y0, x1, y1（GUI 座標，pose 之前）
    private final int[] colors;   // ARGB
    private final int count;
    private final @Nullable ScreenRectangle bounds;

    private PixelBatchRenderState(Matrix3x2fc pose, int[] rects, int[] colors, int count) {
        this.pose = new Matrix3x2f(pose);
        this.rects = Arrays.copyOf(rects, count * 4);
        this.colors = Arrays.copyOf(colors, count);
        this.count = count;
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE;
        for (int i = 0; i < count; i++) {
            minX = Math.min(minX, rects[i * 4]);
            minY = Math.min(minY, rects[i * 4 + 1]);
            maxX = Math.max(maxX, rects[i * 4 + 2]);
            maxY = Math.max(maxY, rects[i * 4 + 3]);
        }
        this.bounds = count == 0 ? null : new ScreenRectangle(minX, minY, maxX - minX, maxY - minY).transformMaxBounds(this.pose);
    }

    @Override
    public void buildVertices(VertexConsumer vc) {
        for (int i = 0; i < count; i++) {
            int x0 = rects[i * 4], y0 = rects[i * 4 + 1], x1 = rects[i * 4 + 2], y1 = rects[i * 4 + 3], c = colors[i];
            vc.addVertexWith2DPose(pose, x0, y0).setColor(c);
            vc.addVertexWith2DPose(pose, x0, y1).setColor(c);
            vc.addVertexWith2DPose(pose, x1, y1).setColor(c);
            vc.addVertexWith2DPose(pose, x1, y0).setColor(c);
        }
    }

    @Override
    public net.minecraft.client.gui.GuiPipeline pipeline() {
        return net.minecraft.client.gui.GuiPipeline.DEFAULT;
    }

    @Override
    public TextureSetup textureSetup() {
        return TextureSetup.noTexture();
    }

    @Override
    public @Nullable ScreenRectangle scissorArea() {
        return null;
    }

    @Override
    public @Nullable ScreenRectangle bounds() {
        return bounds;
    }

    /** 收集色塊，最後一次排進 GUI（{@link #submit}）。同一條執行緒（渲染執行緒）重複使用同一個暫存區。 */
    public static final class Builder {
        private int[] rects = new int[64 * 4];
        private int[] colors = new int[64];
        private int count;

        public Builder reset() {
            count = 0;
            return this;
        }

        public void add(int x0, int y0, int x1, int y1, int argb) {
            if (count * 4 + 4 > rects.length) {
                rects = Arrays.copyOf(rects, rects.length * 2);
                colors = Arrays.copyOf(colors, colors.length * 2);
            }
            int o = count * 4;
            rects[o] = x0;
            rects[o + 1] = y0;
            rects[o + 2] = x1;
            rects[o + 3] = y1;
            colors[count++] = argb;
        }

        /** 用 g 現在的 pose 排成一個元素（沒有色塊就不排）。 */
        public void submit(GuiGraphicsExtractor g) {
            if (count == 0) return;
            ((GuiGraphicsExtractorAccessor) g).liquidglass$guiRenderState().addGuiElement(new PixelBatchRenderState(g.pose(), rects, colors, count));
            count = 0;
        }
    }
}
