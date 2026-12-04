package dev.s1mp1e.client.realmixin;

import dev.s1mp1e.client.real.RealBlockClass;
import dev.s1mp1e.client.real.sodium.GrassTint;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexEncoder;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.impl.CompactChunkVertex;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * S1mp1e Real：Sodium 打包頂點時——
 * <ul>
 *   <li>「光照與資料」欄位（光照 16 位、材質 8 位、區塊編號 8 位）：把方塊類別 OR 進材質值的第 3..7 位（{@link RealBlockClass}）。
 *       Sodium 只用材質值的低 3 位，所以不影響它自己的著色器；</li>
 *   <li>顏色：被生態域染色的方塊乘上大範圍的深淺、黃綠變化（{@link GrassTint}，只在我們畫地形時；以前在 terrain.fsh 逐像素算）。</li>
 * </ul>
 * 編碼器是 {@code getEncoder()} 回傳的 lambda（Sodium 0.9.2+mc26.3，javap：讀一次 {@code Vertex.color}）。
 */
@Mixin(value = CompactChunkVertex.class, remap = false)
public abstract class RealSodiumVertexClassMixin {
    @ModifyVariable(method = "packLightAndData", at = @At("HEAD"), argsOnly = true, ordinal = 1)
    private static int s1mp1e$realBlockClass(int material) {
        return (material & 7) | RealBlockClass.currentBits();
    }

    @Redirect(method = "lambda$getEncoder$0", require = 0, at = @At(value = "FIELD", opcode = Opcodes.GETFIELD,
            target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/vertex/format/ChunkVertexEncoder$Vertex;color:I"))
    private static int s1mp1e$grassTint(ChunkVertexEncoder.Vertex vertex) {
        return GrassTint.apply(vertex.color, vertex.x, vertex.z);
    }

    /** 頂點 AO（× 面亮度）：我們畫地形時放進 alpha、不乘進顏色（{@link GrassTint#shade}）。 */
    @Redirect(method = "lambda$getEncoder$0", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/caffeinemc/mods/sodium/api/util/ColorARGB;mulRGB(IF)I"))
    private static int s1mp1e$aoInAlpha(int color, float ao) {
        return GrassTint.shade(color, ao);
    }
}
