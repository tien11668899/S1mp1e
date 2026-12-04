package dev.s1mp1e.client.minimap;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.material.MaterialColor;
import net.minecraft.class_3804;
import net.minecraft.fluid.FluidState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

/**
 * Surface colour of one block column, computed exactly the way the 1.13.2 map item does it
 * ({@code FilledMapItem.updateColors}): start at the WORLD_SURFACE heightmap, walk down past blocks without a map
 * colour, count the depth of a fluid surface, and shade by comparing the column height with the column to its north
 * (water by depth instead), with the same checkerboard dither. Only the "scale 0" case is needed.
 *
 * <p>1.13.2 port of mc1180's MinimapColors, every call javap-checked against {@code FilledMapItem.updateColors} in
 * Legacy-yarn build 604: the heightmap is {@code class_3804} (Heightmap) / {@code class_3804.class_3805} (its Type) read
 * through {@code Chunk.method_16992} (sampleHeightmap); the map colour is {@code BlockState.getMaterialColor}; the
 * "visible fluid" test is {@code Block.isFaceFullSquare(getCollisionShape, UP)} and {@code FluidState.method_17813}
 * (getBlockState). The world floor is y 0 (an empty column shows as bedrock, as vanilla). Results are packed ARGB, the
 * order {@link MinimapGl} uploads (BGRA, 8_8_8_8_REV).
 *
 * <p>Allocation-free: callers pass a reusable {@link BlockPos.Mutable}; results land in {@link Column}.
 */
final class MinimapColors {
    private MinimapColors() {}

    /** Packed ARGB per {@code mapColorId * 4 + shade} (vanilla {@code getRenderColor}: 0 low, 1 normal, 2 high, 3 lowest). */
    private static final int[] ARGB = new int[64 * 4];
    private static final int[] SHADE = { 180, 220, 255, 135 };

    static {
        for (int id = 1; id < 64; id++) {
            MaterialColor c = id < MaterialColor.COLORS.length ? MaterialColor.COLORS[id] : null;
            if (c == null || c == MaterialColor.AIR) continue;
            for (int b = 0; b < 4; b++) {
                int k = SHADE[b];
                int r = ((c.color >> 16) & 0xFF) * k / 255, g = ((c.color >> 8) & 0xFF) * k / 255, bl = (c.color & 0xFF) * k / 255;
                ARGB[id * 4 + b] = 0xFF000000 | (r << 16) | (g << 8) | bl;
            }
        }
    }

    /** One column's result. {@code colour == null / AIR} means "no map colour" (left transparent, like vanilla). */
    static final class Column {
        int height;          // the y vanilla uses for shading (top coloured block, or fluid surface)
        int depth;           // fluid depth below the surface block, 0 for non-fluids
        MaterialColor colour;
        /** Lowest y whose change can alter this column's texel (for block-update filtering). */
        int relevantY;
    }

    /**
     * Surface of world column (wx, wz) in {@code chunk}. {@code pos} is scratch.
     */
    static void surface(World level, Chunk chunk, int wx, int wz, BlockPos.Mutable pos, Column out) {
        int minY = 0;
        int w = chunk.method_16992(class_3804.class_3805.WORLD_SURFACE, wx & 15, wz & 15) + 1;
        int depth = 0;
        BlockState state;
        if (w <= minY + 1) {
            state = Blocks.BEDROCK.getDefaultState();
            pos.setPosition(wx, minY, wz);
        } else {
            do {
                --w;
                pos.setPosition(wx, w, wz);
                state = chunk.getBlockState(pos);
            } while (state.getMaterialColor(level, pos) == MaterialColor.AIR && w > minY);
            if (w > minY && !state.getFluidState().isEmpty()) {
                int ww = w - 1;
                BlockState below;
                do {
                    pos.setY(ww--);
                    below = chunk.getBlockState(pos);
                    ++depth;
                } while (ww > minY && !below.getFluidState().isEmpty());
                pos.setY(w);
                state = correctStateForFluid(level, state, pos);
            }
        }
        out.height = w;
        out.depth = depth;
        out.colour = state.getMaterialColor(level, pos);
        // A change at or above the shading surface always matters; under a fluid, so does everything down to the
        // block that ends the depth count. Blocks without a map colour above the surface are covered by "at or above".
        out.relevantY = depth > 0 ? w - depth - 1 : w;
    }

    /** {@code FilledMapItem.method_16114} (getFluidStateIfVisible): a waterlogged non-solid-topped block shows as its fluid. */
    private static BlockState correctStateForFluid(World level, BlockState state, BlockPos pos) {
        FluidState fluid = state.getFluidState();
        return !fluid.isEmpty() && !Block.isFaceFullSquare(state.getCollisionShape(level, pos), Direction.UP)
                ? fluid.method_17813() : state;
    }

    // ------------------------------------------------------------------ Apple Maps style

    /** True: the clean Apple-Maps palette below. False: the vanilla map-item look. Set from the module's Map style. */
    static volatile boolean apple = true;

    /** Base sRGB per map colour id for the Apple style (0 = use the vanilla colour, softened). */
    private static final int[] APPLE_RGB = new int[64];
    /** Water: shoreline (depth 1), shallow, deep — light to saturated, like Apple's coast-to-ocean gradient. */
    private static final int WATER_SHORE = 0xC4E5F9, WATER_SHALLOW = 0xA9D5F4, WATER_DEEP = 0x86BFEC;

    static {
        // the same ids and colours as 26.x (1.13.2 Legacy-yarn names; quartz and spruce are unnamed there)
        put(MaterialColor.GRASS, 0xC4E3A8);       // meadow
        put(MaterialColor.FOLIAGE, 0xA3CF8B);     // leaves, tall plants: the forest green
        put(MaterialColor.SAND, 0xF1E8CE);
        put(MaterialColor.WHITE, 0xFAFBFC);       // snow
        put(MaterialColor.ICE, 0xDCEFF8);
        put(MaterialColor.STONE, 0xD7D7D3);
        put(MaterialColor.CLAY, 0xD3D8DE);
        put(MaterialColor.DIRT, 0xDECCA9);
        put(MaterialColor.field_19511, 0xCFB590); // spruce (id 34): podzol
        put(MaterialColor.WOOD, 0xE3D7C3);        // wood: builds read like Apple's light buildings
        put(MaterialColor.field_19528, 0xF3F1ED); // quartz (id 14)
        put(MaterialColor.IRON, 0xE2E4E7);        // metal
        put(MaterialColor.WEB, 0xF2F2F0);         // wool
        put(MaterialColor.LAVA, 0xF2B48F);        // fire, lava
        put(MaterialColor.NETHER, 0xC9908B);      // netherrack
    }

    private static void put(MaterialColor c, int rgb) { APPLE_RGB[c.id] = rgb; }

    private static int lerpRgb(int a, int b, float t) {
        int r = Math.round(((a >> 16) & 0xFF) + (((b >> 16) & 0xFF) - ((a >> 16) & 0xFF)) * t);
        int g = Math.round(((a >> 8) & 0xFF) + (((b >> 8) & 0xFF) - ((a >> 8) & 0xFF)) * t);
        int bl = Math.round((a & 0xFF) + ((b & 0xFF) - (a & 0xFF)) * t);
        return (r << 16) | (g << 8) | bl;
    }

    /**
     * Apple style: the curated base colour (other colours — wool, concrete, terracotta, ores — are their vanilla colour
     * lifted halfway to a warm white, so builds still show their colour without shouting), no checkerboard, and a
     * smooth hill shade from the height step to the north: rising ground lightens, falling ground darkens, a little
     * gentler on tree canopies so forests stay calm. Water goes from a pale shoreline to deeper blue with depth.
     */
    private static int shadeApple(Column c, int northHeight) {
        MaterialColor colour = c.colour;
        if (colour == MaterialColor.WATER) {
            if (c.depth <= 1) return 0xFF000000 | WATER_SHORE;
            float t = Math.min(1.0F, (c.depth - 1) / 10.0F);
            t = t * t * (3.0F - 2.0F * t);
            return 0xFF000000 | lerpRgb(WATER_SHALLOW, WATER_DEEP, t);
        }
        int base = APPLE_RGB[colour.id];
        if (base == 0) base = lerpRgb(colour.color & 0xFFFFFF, 0xF4F2EE, 0.5F);
        float dh = Math.max(-4.0F, Math.min(4.0F, c.height - northHeight));
        float k = colour == MaterialColor.FOLIAGE ? 0.3F : (colour == MaterialColor.WHITE ? 0.4F : 1.0F);
        int rgb = dh >= 0.0F ? lerpRgb(base, 0xFFFFFF, dh * 0.05F * k)
                             : lerpRgb(base, 0x000000, -dh * 0.075F * k);
        return 0xFF000000 | rgb;
    }

    /**
     * Shaded ARGB for a column, given the height of the column directly north of it ({@code northHeight}); vanilla's
     * scale-0 rules: water by depth (+ dither), everything else by slope (+ dither). 0 for "no colour".
     */
    static int shade(Column c, int northHeight, int wx, int wz) {
        MaterialColor colour = c.colour;
        if (colour == null || colour == MaterialColor.AIR) return 0;
        if (apple) return shadeApple(c, northHeight);
        int parity = (wx + wz) & 1;
        int b;
        if (colour == MaterialColor.WATER) {
            double f = c.depth * 0.1 + parity * 0.2;
            b = f < 0.5 ? 2 : (f > 0.9 ? 0 : 1);
        } else {
            double f = (c.height - northHeight) * 4.0 / 5.0 + (parity - 0.5) * 0.4;
            b = f > 0.6 ? 2 : (f < -0.6 ? 0 : 1);
        }
        return ARGB[colour.id * 4 + b];
    }
}
