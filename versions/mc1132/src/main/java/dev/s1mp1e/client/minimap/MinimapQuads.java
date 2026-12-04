package dev.s1mp1e.client.minimap;

/**
 * A growable, reusable vertex list for the minimap program (4 vertices per quad, A-B-C-D: top-left, bottom-left,
 * bottom-right, top-right). 1.13.2 port of mc1180's / mc189o's MinimapQuads: the lists of one frame are streamed in
 * layer order into a single {@link MinimapGl} block instead of one draw each.
 */
final class MinimapQuads {
    float[] xyuv;
    int[] colour;
    int vertices;

    MinimapQuads(int quadCapacity) {
        xyuv = new float[quadCapacity * 16];
        colour = new int[quadCapacity * 4];
    }

    MinimapQuads reset() {
        vertices = 0;
        return this;
    }

    boolean isEmpty() { return vertices == 0; }

    void vertex(float x, float y, float u, float v, int argb) {
        if (vertices * 4 + 4 > xyuv.length) {
            xyuv = java.util.Arrays.copyOf(xyuv, xyuv.length * 2);
            colour = java.util.Arrays.copyOf(colour, colour.length * 2);
        }
        int o = vertices * 4;
        xyuv[o] = x;
        xyuv[o + 1] = y;
        xyuv[o + 2] = u;
        xyuv[o + 3] = v;
        colour[vertices++] = argb;
    }
}
