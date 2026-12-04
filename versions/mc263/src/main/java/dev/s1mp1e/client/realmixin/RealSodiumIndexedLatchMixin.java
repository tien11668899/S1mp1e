package dev.s1mp1e.client.realmixin;

import dev.s1mp1e.client.real.sodium.IndexedOpaque;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager;
import net.caffeinemc.mods.sodium.client.render.chunk.translucent_sorting.SortBehavior;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * S1mp1e Real：實心地形的本地索引（{@link IndexedOpaque}）——每建一個 RenderSectionManager（載入世界、
 * SodiumWorldRenderer.reload → initRenderer：先 destroy 舊的、再建新的）鎖一次開關。之後的區域、儲存、建網格工作都用這個值，
 * 中途不會變（kill 也只是要求重建，新的 manager 才鎖成關）。
 */
@Mixin(value = RenderSectionManager.class, remap = false)
public abstract class RealSodiumIndexedLatchMixin {
    @Inject(method = "<init>(Lnet/minecraft/client/multiplayer/ClientLevel;ILnet/caffeinemc/mods/sodium/client/render/chunk/translucent_sorting/SortBehavior;)V",
            at = @At("RETURN"))
    private void s1mp1e$latchIndexed(ClientLevel level, int renderDistance, SortBehavior sortBehavior, CallbackInfo ci) {
        IndexedOpaque.latch();
    }
}
