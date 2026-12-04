package dev.s1mp1e.client.realmixin;

import net.caffeinemc.mods.sodium.client.gpu.device.batch.VKMultiDrawBatch;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 網格著色器（RealMesh.draw）讀 Sodium 這一批的繪製指令（VkMultiDrawIndexedInfoEXT 陣列，size 條）。 */
@Mixin(value = VKMultiDrawBatch.class, remap = false)
public interface VKMultiDrawBatchAccessor {
    @Accessor("pCommands")
    long s1mp1e$pCommands();
}
