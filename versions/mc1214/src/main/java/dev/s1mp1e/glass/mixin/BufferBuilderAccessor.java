package dev.s1mp1e.glass.mixin;

import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.util.BufferAllocator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Lets the CS2 knife viewmodel append its pre-formatted vertices in one block (see {@code KnifeRenderer#emit}) instead
 * of ~100k individual vertex calls per frame — the state change is exactly what N fast-path {@code vertex(...)} calls
 * do. Yarn names of 26.x's fields: {@code allocator} (ByteBufferBuilder), {@code vertexCount}, {@code vertexPointer},
 * {@code vertexSizeByte}, and {@code hasOverlay} — true only for the full entity format (pos, colour, uv, overlay,
 * light, normal), the 36-byte layout the knife pre-formats.
 */
@Mixin(BufferBuilder.class)
public interface BufferBuilderAccessor {
    @Accessor("allocator") BufferAllocator s1mp1e$buffer();
    @Accessor("vertexCount") int s1mp1e$vertices();
    @Accessor("vertexCount") void s1mp1e$setVertices(int v);
    @Accessor("vertexPointer") void s1mp1e$setVertexPointer(long p);
    @Accessor("vertexSizeByte") int s1mp1e$vertexSize();
    @Accessor("hasOverlay") boolean s1mp1e$entityFormat();
    @Accessor("canSkipElementChecks") boolean s1mp1e$fastFormat();
}
