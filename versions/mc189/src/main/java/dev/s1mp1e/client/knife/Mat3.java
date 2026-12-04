package dev.s1mp1e.client.knife;

/** The {@code org.joml.Matrix3f} subset the knife uses (column-major, {@code mCR} = column C, row R). See {@link Mat4}. */
public final class Mat3 {

    public float m00, m01, m02, m10, m11, m12, m20, m21, m22;

    /** Identity. */
    public Mat3() { m00 = m11 = m22 = 1f; }

    /** Column-major, like JOML's {@code new Matrix3f(m00, m01, m02, m10, ...)}. */
    public Mat3(float m00, float m01, float m02, float m10, float m11, float m12, float m20, float m21, float m22) {
        this.m00 = m00; this.m01 = m01; this.m02 = m02;
        this.m10 = m10; this.m11 = m11; this.m12 = m12;
        this.m20 = m20; this.m21 = m21; this.m22 = m22;
    }

    public float m00() { return m00; } public float m01() { return m01; } public float m02() { return m02; }
    public float m10() { return m10; } public float m11() { return m11; } public float m12() { return m12; }
    public float m20() { return m20; } public float m21() { return m21; } public float m22() { return m22; }
}
