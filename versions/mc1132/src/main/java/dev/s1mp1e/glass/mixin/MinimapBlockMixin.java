package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.minimap.MinimapData;
import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Minimap (1.13.2): {@code World.setBlockState} calls the unmapped {@code World.method_11481} (updateListeners) for
 * every block change that reaches the renderer, after the chunk's heightmaps were updated; on 1.13.2 it lives in
 * {@code World} only (ClientWorld does not override it), so the hook sits there and lets the client world through:
 * the integrated server's worlds run the same method on the server thread and must never touch the data layer. The
 * data layer decides whether the change can be seen on the map at all. Two boolean checks when the minimap is off.
 */
@Mixin(World.class)
public abstract class MinimapBlockMixin {

    @Inject(method = "method_11481", at = @At("RETURN"))
    private void s1mp1e$minimapBlock(BlockPos pos, BlockState oldState, BlockState newState, int flags, CallbackInfo ci) {
        if (((World) (Object) this).isClient && MinimapData.active && oldState != newState) MinimapData.onBlockChanged(pos);
    }
}
