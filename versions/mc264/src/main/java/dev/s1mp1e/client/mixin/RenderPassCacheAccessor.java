package dev.s1mp1e.client.mixin;

import com.mojang.renderpearl.backend.vulkan.RenderPassCache;
import it.unimi.dsi.fastutil.objects.Object2ReferenceOpenHashMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 26.4 著色率附件（real.RealVrsPass）：建變體時暫時拿開某個版面的快取。 */
@Mixin(value = RenderPassCache.class, remap = false)
public interface RenderPassCacheAccessor {
    @Accessor("renderpasses")
    Object2ReferenceOpenHashMap<?, ?> s1mp1e$renderpasses();
}
