package dev.s1mp1e.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.backend.api.SpvModule;
import com.mojang.renderpearl.frontend.shaders.PipelineBuilder;
import dev.s1mp1e.client.real.RealMesh;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * 網格著色器（{@link RealMesh}）的輸出是「每個頂點一份」的陣列（{@code out vec4 v_Color[]}，長度 = max_vertices）：RenderPearl
 * 比對頂點輸出和片段輸入的位置時把陣列展開成 128 個 location，和片段著色器對不上。網格著色器的輸出去掉最外層那一維。
 */
@Mixin(value = PipelineBuilder.class, remap = false)
public abstract class RealMeshSlotMapMixin {
    @WrapOperation(method = "generateSlotMap", at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/backend/api/SpvModule$Reflection$Type;arrayDimensions()I"))
    private static int s1mp1e$meshOutputs(SpvModule.Reflection.Type type, Operation<Integer> original,
                                          @Local(argsOnly = true) String stageName, @Local(argsOnly = true) ShaderType shaderType) {
        int d = original.call(type);
        return d > 0 && shaderType == ShaderType.VERTEX && RealMesh.isMeshShader(stageName) ? d - 1 : d;
    }
}
