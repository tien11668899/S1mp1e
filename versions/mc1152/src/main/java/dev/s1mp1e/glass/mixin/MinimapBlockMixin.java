package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.minimap.MinimapData;
import net.minecraft.block.BlockState;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Minimap (1.15.2): {@code ClientWorld.updateListeners} runs for every client-side block change that reaches the
 * renderer (block and multi-block update packets, and local placement / breaking prediction), after the chunk's
 * heightmaps were updated. The data layer decides whether the change can be seen on the map at all. One boolean check
 * when the minimap is off.
 */
@Mixin(ClientWorld.class)
public class MinimapBlockMixin {

    @Inject(method = "updateListeners", at = @At("RETURN"))
    private void s1mp1e$minimapBlock(BlockPos pos, BlockState oldState, BlockState newState, int flags, CallbackInfo ci) {
        if (MinimapData.active && oldState != newState) MinimapData.onBlockChanged(pos);
    }
}
