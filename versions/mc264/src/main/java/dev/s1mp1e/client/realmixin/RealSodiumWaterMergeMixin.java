package dev.s1mp1e.client.realmixin;

import dev.s1mp1e.client.real.sodium.WaterMerge;
import net.caffeinemc.mods.sodium.api.util.NormI8;
import net.caffeinemc.mods.sodium.client.model.light.data.QuadLightData;
import net.caffeinemc.mods.sodium.client.model.quad.ModelQuadView;
import net.caffeinemc.mods.sodium.client.model.quad.properties.ModelQuadFacing;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.buffers.ChunkModelBuilder;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.DefaultFluidRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.material.Material;
import net.caffeinemc.mods.sodium.client.render.chunk.translucent_sorting.TranslucentGeometryCollector;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexEncoder;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * S1mp1e Real：水面合併（{@link WaterMerge}）。Sodium 寫一個流體四邊形之前，可以合併的平水面先記下來不寫；
 * 區塊建完時由 {@link WaterMerge#flush} 合併後，透過這裡照 writeQuad 原本的做法寫出（Sodium 0.9.2+mc26.3，javap）。
 */
@Mixin(value = DefaultFluidRenderer.class, remap = false)
public abstract class RealSodiumWaterMergeMixin implements WaterMerge.Host {
    @Shadow @Final private ChunkVertexEncoder.Vertex[] vertices;
    @Shadow @Final private int[] quadColors;
    @Shadow @Final private float[] brightness;
    @Shadow @Final private QuadLightData quadLightData;

    @Inject(method = "writeQuad", at = @At("HEAD"), cancellable = true)
    private void s1mp1e$mergeWater(ChunkModelBuilder builder, TranslucentGeometryCollector collector, Material material, BlockPos offset,
                                   ModelQuadView quad, ModelQuadFacing facing, boolean flip, CallbackInfo ci) {
        if (WaterMerge.record(this, builder, collector, material, offset, quad, facing, flip, this.quadColors, this.brightness,
                this.quadLightData.lm)) ci.cancel();
    }

    @Override
    public void s1mp1e$emitWaterQuad(ChunkModelBuilder builder, TranslucentGeometryCollector collector, Material material,
                                     ModelQuadFacing facing, boolean flip, TextureAtlasSprite sprite,
                                     float[] pos, int color, float ao, float[] uv, int light) {
        ChunkVertexEncoder.Vertex[] out = this.vertices;
        for (int i = 0; i < 4; i++) {
            // 和 writeQuad 一樣：反面時頂點 0 不動、其餘倒過來（繞向反轉）
            ChunkVertexEncoder.Vertex v = out[flip ? (3 - i + 1) & 3 : i];
            v.x = pos[i * 3];
            v.y = pos[i * 3 + 1];
            v.z = pos[i * 3 + 2];
            v.color = color;
            v.ao = ao;
            v.u = uv[i * 2];
            v.v = uv[i * 2 + 1];
            v.light = light;
        }
        if (sprite != null) builder.addSprite(sprite);
        if (material.isTranslucent() && collector != null) {
            int normal = facing.getPackedAlignedNormal();
            if (flip) normal = NormI8.flipPacked(normal);
            if (collector.appendQuad(out, facing, normal)) return;
        }
        builder.getVertexBuffer(facing).push(out, material);
    }
}
