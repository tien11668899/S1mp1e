package dev.s1mp1e.client.realmixin;

import dev.s1mp1e.client.real.Occlusion;
import dev.s1mp1e.client.real.sodium.GrassTint;
import dev.s1mp1e.client.real.sodium.WaterMerge;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSection;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildContext;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildOutput;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.tasks.ChunkBuilderMeshingTask;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.tasks.ChunkBuilderTask;
import net.caffeinemc.mods.sodium.client.util.task.CancellationToken;
import org.joml.Vector3dc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * S1mp1e Real：Sodium 建一個區塊的網格時——
 * <ul>
 *   <li>水面合併（{@link WaterMerge}）的開頭與收尾：開始時清掉暫存；方塊都走完、半透明排序資料收尾（finishRendering）之前
 *       把記下來的水面合併寫出；</li>
 *   <li>遮擋剔除（{@link Occlusion}）：相機附近的區塊重建了（放、挖方塊），舊的深度資料暫時不能用。</li>
 * </ul>
 * 繼承 Sodium 的工作基底類別只是為了讀到它的 {@code section} 欄位（mixin 的建構子不會被呼叫）。
 */
@Mixin(value = ChunkBuilderMeshingTask.class, remap = false)
public abstract class RealSodiumMeshTaskMixin extends ChunkBuilderTask<ChunkBuildOutput> {
    protected RealSodiumMeshTaskMixin(RenderSection section, int time, Vector3dc camera) {
        super(section, time, camera);
    }

    @Inject(method = "execute(Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildContext;Lnet/caffeinemc/mods/sodium/client/util/task/CancellationToken;)Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildOutput;",
            at = @At("HEAD"))
    private void s1mp1e$waterBegin(ChunkBuildContext context, CancellationToken token, CallbackInfoReturnable<ChunkBuildOutput> cir) {
        WaterMerge.begin();
        dev.s1mp1e.client.real.sodium.TerrainMerge.begin();
        // 遠景簡化：用建這個工作時的相機決定這個區塊是不是遠景
        RenderSection s = this.section;
        Vector3dc cam = this.absoluteCameraPos;
        if (s != null && cam != null) dev.s1mp1e.client.real.Lod.beginTask(s.getChunkX(), s.getChunkY(), s.getChunkZ(), cam.x(), cam.y(), cam.z());
        else dev.s1mp1e.client.real.Lod.endTask();
        // 草、樹葉的大範圍色差烘進頂點顏色（GrassTint）：要知道這個區塊在世界的哪裡；頂點 AO 放進 alpha（GrassTint.shade）
        if (s != null) GrassTint.beginTask(s.getChunkX(), s.getChunkZ(), dev.s1mp1e.client.real.Real.grassBakeOn, dev.s1mp1e.client.real.Real.aoSplitOn);
        else GrassTint.endTask();
    }

    /** 遠景簡化的第 3 級（{@link dev.s1mp1e.client.real.sodium.Lod3}）：方塊副本填好之後、建網格之前，降成 2x2x2 一格。 */
    @com.llamalad7.mixinextras.injector.ModifyExpressionValue(method = "execute(Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildContext;Lnet/caffeinemc/mods/sodium/client/util/task/CancellationToken;)Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildOutput;",
            at = @At(value = "INVOKE", target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/pipeline/BlockRenderCache;getWorldSlice()Lnet/caffeinemc/mods/sodium/client/world/LevelSlice;"))
    private net.caffeinemc.mods.sodium.client.world.LevelSlice s1mp1e$lod3(net.caffeinemc.mods.sodium.client.world.LevelSlice slice) {
        S1MP1E_SLICE.set(slice);
        if (slice != null && dev.s1mp1e.client.real.Lod.taskVeryFar()) {
            RenderSection s = this.section;
            Vector3dc cam = this.absoluteCameraPos;
            if (s != null && cam != null) {
                try {
                    dev.s1mp1e.client.real.sodium.Lod3.downsample(((LevelSliceAccessor) (Object) slice).s1mp1e$blockArrays(),
                            s.getChunkX(), s.getChunkY(), s.getChunkZ(), cam.x(), cam.y(), cam.z());
                } catch (RuntimeException e) {
                    dev.s1mp1e.client.real.sodium.Lod3.failed(e);
                }
            }
        }
        return slice;
    }

    /** 這個建網格工作的方塊副本（體素磚在收尾時用）。 */
    @org.spongepowered.asm.mixin.Unique
    private static final ThreadLocal<net.caffeinemc.mods.sodium.client.world.LevelSlice> S1MP1E_SLICE = new ThreadLocal<>();

    @Inject(method = "execute(Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildContext;Lnet/caffeinemc/mods/sodium/client/util/task/CancellationToken;)Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildOutput;",
            at = @At("RETURN"))
    private void s1mp1e$lodEnd(ChunkBuildContext context, CancellationToken token, CallbackInfoReturnable<ChunkBuildOutput> cir) {
        dev.s1mp1e.client.real.Lod.endTask();
        GrassTint.endTask();
        S1MP1E_SLICE.remove();
    }

    @Inject(method = "execute(Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildContext;Lnet/caffeinemc/mods/sodium/client/util/task/CancellationToken;)Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildOutput;",
            at = @At(value = "INVOKE",
                    target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/translucent_sorting/TranslucentGeometryCollector;finishRendering()Lnet/caffeinemc/mods/sodium/client/render/chunk/translucent_sorting/SortType;"))
    private void s1mp1e$waterFlush(ChunkBuildContext context, CancellationToken token, CallbackInfoReturnable<ChunkBuildOutput> cir) {
        WaterMerge.flush();
        dev.s1mp1e.client.real.sodium.TerrainMerge.flush();
        RenderSection s = this.section;
        if (s != null) Occlusion.noteRebuild(s.getChunkX(), s.getChunkY(), s.getChunkZ());
        // 體素磚：遠處的區塊順便做磚（同一份方塊副本；GrassTint 的這個工作的狀態還在）；近處重建的丟掉舊磚
        if (s != null) {
            Vector3dc cam = this.absoluteCameraPos;
            net.caffeinemc.mods.sodium.client.world.LevelSlice slice = S1MP1E_SLICE.get();
            try {
                if (cam != null && slice != null && dev.s1mp1e.client.real.bricks.Bricks.wantBuild(s.getChunkX(), s.getChunkY(), s.getChunkZ(), cam.x(), cam.y(), cam.z())) {
                    dev.s1mp1e.client.real.bricks.Bricks.submit(s.getChunkX(), s.getChunkY(), s.getChunkZ(),
                            dev.s1mp1e.client.real.bricks.BrickBuilder.build(slice, ((LevelSliceAccessor) (Object) slice).s1mp1e$blockArrays(),
                                    s.getChunkX(), s.getChunkY(), s.getChunkZ()));
                } else {
                    dev.s1mp1e.client.real.bricks.Bricks.dropIfAny(s.getChunkX(), s.getChunkY(), s.getChunkZ());
                }
            } catch (RuntimeException e) {
                dev.s1mp1e.client.real.bricks.Bricks.buildFailed(e);
            }
        }
    }
}
