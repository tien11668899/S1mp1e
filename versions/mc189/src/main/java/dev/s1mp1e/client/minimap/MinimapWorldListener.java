package dev.s1mp1e.client.minimap;

import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.BlockPos;
import net.minecraft.world.IWorldAccess;
import net.minecraft.world.World;

import java.lang.ref.WeakReference;

/**
 * The minimap's two data hooks on 1.8.9 Forge, as a listener on the client world ({@link World#addWorldAccess}, the
 * same channel the chunk renderer listens on) instead of mc189o's {@code MinimapChunkMixin} / {@code MinimapBlockMixin}:
 * <ul>
 *   <li><b>Chunks</b>: both chunk packets ({@code handleChunkData}, {@code handleMapChunkBulk}) call
 *       {@code markBlockRangeForRenderUpdate(cx*16, 0, cz*16, cx*16+15, 256, cz*16+15)} right after
 *       {@code Chunk.fillChunk} (where mc189o hooks), full and partial updates alike — that exact column range queues
 *       the chunk's tile. (Forge's {@code ChunkEvent.Load} fires on the client before the chunk is filled and not at
 *       all for partial updates.) An unload sends the same range; the tile job then finds no chunk and does nothing.</li>
 *   <li><b>Blocks</b>: {@code World.markBlockForUpdate} (mc189o's {@code notifyBlockChanged}) tells every listener
 *       about each block change that needs a redraw, after the chunk and its heightmap were updated: server block and
 *       multi-block packets and local prediction alike. The data layer decides whether the change shows on the
 *       map.</li>
 * </ul>
 * Attached to each client world on {@code WorldEvent.Load} (posted from the {@code WorldClient} constructor, before any
 * chunk arrives); the integrated server's worlds never get it. One boolean check per call while the minimap is off.
 * Every method is called from World code on the client thread and never throws.
 */
public final class MinimapWorldListener implements IWorldAccess {

    public static final MinimapWorldListener INSTANCE = new MinimapWorldListener();

    private static WeakReference<World> attached = new WeakReference<World>(null);

    private MinimapWorldListener() {}

    /** Listen to {@code world} if it is a client world we are not listening to yet. */
    public static void attach(World world) {
        if (!(world instanceof WorldClient) || attached.get() == world) return;
        try {
            world.addWorldAccess(INSTANCE);
            attached = new WeakReference<World>(world);
        } catch (Throwable t) {
            System.out.println("[S1mp1e] minimap world listener unavailable: " + t);
        }
    }

    @Override
    public void markBlockForUpdate(BlockPos pos) {
        if (!MinimapData.active || pos == null) return;
        try {
            MinimapData.onBlockChanged(pos);
        } catch (Throwable ignored) {
            // the map misses one column; the world goes on
        }
    }

    @Override
    public void markBlockRangeForRenderUpdate(int x1, int y1, int z1, int x2, int y2, int z2) {
        if (!MinimapData.active) return;
        // the chunk packets' signature: exactly one whole chunk column
        if (y1 != 0 || y2 != 256 || (x1 & 15) != 0 || x2 != x1 + 15 || (z1 & 15) != 0 || z2 != z1 + 15) return;
        try {
            MinimapData.onChunkLoaded(x1 >> 4, z1 >> 4);
        } catch (Throwable ignored) {
            // the tile is queued again when the window next passes over it
        }
    }

    // ---- the rest of IWorldAccess: nothing for the map ----

    @Override public void notifyLightSet(BlockPos pos) {}
    @Override public void playSound(String soundName, double x, double y, double z, float volume, float pitch) {}
    @Override public void playSoundToNearExcept(EntityPlayer except, String soundName, double x, double y, double z,
                                                float volume, float pitch) {}
    @Override public void spawnParticle(int particleID, boolean ignoreRange, double xCoord, double yCoord, double zCoord,
                                        double xOffset, double yOffset, double zOffset, int... parameters) {}
    @Override public void onEntityAdded(Entity entity) {}
    @Override public void onEntityRemoved(Entity entity) {}
    @Override public void playRecord(String recordName, BlockPos pos) {}
    @Override public void broadcastSound(int soundID, BlockPos pos, int data) {}
    @Override public void playAuxSFX(EntityPlayer player, int sfxType, BlockPos pos, int data) {}
    @Override public void sendBlockBreakProgress(int breakerId, BlockPos pos, int progress) {}
}
