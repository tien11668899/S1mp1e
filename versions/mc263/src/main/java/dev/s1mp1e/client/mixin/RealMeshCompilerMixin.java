package dev.s1mp1e.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.frontend.shaders.GlslCompiler;
import dev.s1mp1e.client.real.RealMesh;
import java.nio.ByteBuffer;
import org.lwjgl.util.shaderc.Shaderc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * 網格著色器（{@link RealMesh}）：RenderPearl 只有頂點、片段兩種著色器，網格版地形的「頂點著色器」{@code core/real/tmesh}
 * 交給 shaderc 時改成網格著色器（shaderc_mesh_shader）。之後的反射、管線建立由 RealMeshSlotMapMixin、RealMeshPipelineMixin 接手。
 */
@Mixin(value = GlslCompiler.class, remap = false)
public abstract class RealMeshCompilerMixin {
    @WrapOperation(method = "compileToSpv", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/util/shaderc/Shaderc;shaderc_compile_into_spv(JLjava/nio/ByteBuffer;ILjava/nio/ByteBuffer;Ljava/nio/ByteBuffer;J)J"))
    private long s1mp1e$meshKind(long compiler, ByteBuffer source, int kind, ByteBuffer file, ByteBuffer entry, long options,
                                 Operation<Long> original, @Local(argsOnly = true, ordinal = 0) String name) {
        if (kind == Shaderc.shaderc_vertex_shader && RealMesh.isMeshShader(name)) kind = Shaderc.shaderc_mesh_shader;
        return original.call(compiler, source, kind, file, entry, options);
    }
}
