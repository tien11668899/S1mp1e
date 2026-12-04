package dev.s1mp1e.client.knife;

import net.minecraft.client.util.math.MatrixStack;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.lwjgl.BufferUtils;

import java.nio.FloatBuffer;

/**
 * The CS2 knife code does its rig maths with JOML, as 26.x does. 1.19.2's {@link MatrixStack} carries Mojang's own
 * {@code Matrix4f} / {@code Matrix3f} (no element getters before 1.19.3's JOML switch), so its top entry is read once,
 * column-major, into JOML copies. JOML itself ships inside this mod (jar-in-jar), since Minecraft 1.19.2 has none.
 */
final class KMat {
    private KMat() {}

    private static final FloatBuffer F16 = BufferUtils.createFloatBuffer(16), F9 = BufferUtils.createFloatBuffer(9);

    /** The stack's current pose matrix. Render thread only (shared scratch). */
    static Matrix4f pose(MatrixStack ps) {
        F16.clear();
        ps.peek().getPositionMatrix().writeColumnMajor(F16);
        return new Matrix4f().set(F16);
    }

    /** The stack's current normal matrix. Render thread only (shared scratch). */
    static Matrix3f normal(MatrixStack ps) {
        F9.clear();
        ps.peek().getNormalMatrix().writeColumnMajor(F9);
        return new Matrix3f().set(F9);
    }
}
