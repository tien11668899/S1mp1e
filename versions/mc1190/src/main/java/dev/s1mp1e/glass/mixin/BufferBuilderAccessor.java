package dev.s1mp1e.glass.mixin;

import java.nio.ByteBuffer;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.VertexFormat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Lets the CS2 knife viewmodel append its pre-formatted vertices in one block ({@code KnifeRenderer.emit}) instead of
 * tens of thousands of single {@code vertex(...)} calls per frame. 1.19.2 (javap, yarn 1.19.2+build.28): the entity
 * fast path of {@code BufferBuilder.vertex(14 args)} writes one 36-byte vertex at {@code elementOffset}, then advances
 * {@code elementOffset} and {@code vertexCount} and grows the buffer for the next one — a block of N vertices is exactly
 * that, done once ({@code grow(int)} first, since it may move the buffer).
 */
@Mixin(BufferBuilder.class)
public interface BufferBuilderAccessor {
    @Accessor("buffer") ByteBuffer s1mp1e$buffer();
    @Accessor("elementOffset") int s1mp1e$elementOffset();
    @Accessor("elementOffset") void s1mp1e$setElementOffset(int v);
    @Accessor("vertexCount") int s1mp1e$vertexCount();
    @Accessor("vertexCount") void s1mp1e$setVertexCount(int v);
    @Accessor("format") VertexFormat s1mp1e$format();
    @Accessor("currentElementId") int s1mp1e$currentElementId();
    @Accessor("building") boolean s1mp1e$building();
    @Accessor("textured") boolean s1mp1e$textured();
    @Accessor("hasOverlay") boolean s1mp1e$hasOverlay();
    @Invoker("grow") void s1mp1e$grow(int size);
}
