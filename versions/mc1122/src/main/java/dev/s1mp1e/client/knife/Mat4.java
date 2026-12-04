package dev.s1mp1e.client.knife;

/**
 * The few {@code org.joml.Matrix4f} operations the knife rig uses, with JOML's semantics (column-major, fields
 * {@code mCR} = column C, row R; every operation post-multiplies {@code this}). Forge 1.8.9 and 1.12.2 ship no JOML, and these
 * dozen methods are smaller and safer than shading a library into the coremod jar.
 */
public final class Mat4 {

    public float m00, m01, m02, m03, m10, m11, m12, m13, m20, m21, m22, m23, m30, m31, m32, m33;

    /** Identity. */
    public Mat4() { m00 = m11 = m22 = m33 = 1f; }

    public Mat4(Mat4 o) { set(o); }

    public float m00() { return m00; } public float m01() { return m01; } public float m02() { return m02; } public float m03() { return m03; }
    public float m10() { return m10; } public float m11() { return m11; } public float m12() { return m12; } public float m13() { return m13; }
    public float m20() { return m20; } public float m21() { return m21; } public float m22() { return m22; } public float m23() { return m23; }
    public float m30() { return m30; } public float m31() { return m31; } public float m32() { return m32; } public float m33() { return m33; }

    public Mat4 set(Mat4 o) {
        m00 = o.m00; m01 = o.m01; m02 = o.m02; m03 = o.m03;
        m10 = o.m10; m11 = o.m11; m12 = o.m12; m13 = o.m13;
        m20 = o.m20; m21 = o.m21; m22 = o.m22; m23 = o.m23;
        m30 = o.m30; m31 = o.m31; m32 = o.m32; m33 = o.m33;
        return this;
    }

    /** Column-major, like GL's {@code GL_MODELVIEW_MATRIX} and JOML's {@code set(float[])}. */
    public Mat4 set(float[] a) { return set(a, 0); }

    public Mat4 set(float[] a, int o) {
        m00 = a[o];      m01 = a[o + 1];  m02 = a[o + 2];  m03 = a[o + 3];
        m10 = a[o + 4];  m11 = a[o + 5];  m12 = a[o + 6];  m13 = a[o + 7];
        m20 = a[o + 8];  m21 = a[o + 9];  m22 = a[o + 10]; m23 = a[o + 11];
        m30 = a[o + 12]; m31 = a[o + 13]; m32 = a[o + 14]; m33 = a[o + 15];
        return this;
    }

    private Mat4 set(float n00, float n01, float n02, float n03, float n10, float n11, float n12, float n13,
                     float n20, float n21, float n22, float n23, float n30, float n31, float n32, float n33) {
        m00 = n00; m01 = n01; m02 = n02; m03 = n03;
        m10 = n10; m11 = n11; m12 = n12; m13 = n13;
        m20 = n20; m21 = n21; m22 = n22; m23 = n23;
        m30 = n30; m31 = n31; m32 = n32; m33 = n33;
        return this;
    }

    /** this = this * r */
    public Mat4 mul(Mat4 r) {
        return set(
                m00 * r.m00 + m10 * r.m01 + m20 * r.m02 + m30 * r.m03,
                m01 * r.m00 + m11 * r.m01 + m21 * r.m02 + m31 * r.m03,
                m02 * r.m00 + m12 * r.m01 + m22 * r.m02 + m32 * r.m03,
                m03 * r.m00 + m13 * r.m01 + m23 * r.m02 + m33 * r.m03,
                m00 * r.m10 + m10 * r.m11 + m20 * r.m12 + m30 * r.m13,
                m01 * r.m10 + m11 * r.m11 + m21 * r.m12 + m31 * r.m13,
                m02 * r.m10 + m12 * r.m11 + m22 * r.m12 + m32 * r.m13,
                m03 * r.m10 + m13 * r.m11 + m23 * r.m12 + m33 * r.m13,
                m00 * r.m20 + m10 * r.m21 + m20 * r.m22 + m30 * r.m23,
                m01 * r.m20 + m11 * r.m21 + m21 * r.m22 + m31 * r.m23,
                m02 * r.m20 + m12 * r.m21 + m22 * r.m22 + m32 * r.m23,
                m03 * r.m20 + m13 * r.m21 + m23 * r.m22 + m33 * r.m23,
                m00 * r.m30 + m10 * r.m31 + m20 * r.m32 + m30 * r.m33,
                m01 * r.m30 + m11 * r.m31 + m21 * r.m32 + m31 * r.m33,
                m02 * r.m30 + m12 * r.m31 + m22 * r.m32 + m32 * r.m33,
                m03 * r.m30 + m13 * r.m31 + m23 * r.m32 + m33 * r.m33);
    }

    /** this = this * S(x, y, z) */
    public Mat4 scale(float x, float y, float z) {
        m00 *= x; m01 *= x; m02 *= x; m03 *= x;
        m10 *= y; m11 *= y; m12 *= y; m13 *= y;
        m20 *= z; m21 *= z; m22 *= z; m23 *= z;
        return this;
    }

    /** this = this * T(x, y, z) */
    public Mat4 translate(float x, float y, float z) {
        m30 = m00 * x + m10 * y + m20 * z + m30;
        m31 = m01 * x + m11 * y + m21 * z + m31;
        m32 = m02 * x + m12 * y + m22 * z + m32;
        m33 = m03 * x + m13 * y + m23 * z + m33;
        return this;
    }

    /** this = T(v) */
    public Mat4 translation(Vec3 v) {
        set(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, v.x, v.y, v.z, 1f);
        return this;
    }

    /** this = this * R(q) (JOML's quaternion-to-matrix terms) */
    public Mat4 rotate(Quat q) {
        float w2 = q.w * q.w, x2 = q.x * q.x, y2 = q.y * q.y, z2 = q.z * q.z;
        float zw = q.z * q.w, dzw = zw + zw, xy = q.x * q.y, dxy = xy + xy;
        float xz = q.x * q.z, dxz = xz + xz, yw = q.y * q.w, dyw = yw + yw;
        float yz = q.y * q.z, dyz = yz + yz, xw = q.x * q.w, dxw = xw + xw;
        float r00 = w2 + x2 - z2 - y2, r01 = dxy + dzw, r02 = dxz - dyw;
        float r10 = -dzw + dxy, r11 = y2 - z2 + w2 - x2, r12 = dyz + dxw;
        float r20 = dyw + dxz, r21 = dyz - dxw, r22 = z2 - y2 - x2 + w2;
        float n00 = m00 * r00 + m10 * r01 + m20 * r02, n01 = m01 * r00 + m11 * r01 + m21 * r02;
        float n02 = m02 * r00 + m12 * r01 + m22 * r02, n03 = m03 * r00 + m13 * r01 + m23 * r02;
        float n10 = m00 * r10 + m10 * r11 + m20 * r12, n11 = m01 * r10 + m11 * r11 + m21 * r12;
        float n12 = m02 * r10 + m12 * r11 + m22 * r12, n13 = m03 * r10 + m13 * r11 + m23 * r12;
        float n20 = m00 * r20 + m10 * r21 + m20 * r22, n21 = m01 * r20 + m11 * r21 + m21 * r22;
        float n22 = m02 * r20 + m12 * r21 + m22 * r22, n23 = m03 * r20 + m13 * r21 + m23 * r22;
        m00 = n00; m01 = n01; m02 = n02; m03 = n03;
        m10 = n10; m11 = n11; m12 = n12; m13 = n13;
        m20 = n20; m21 = n21; m22 = n22; m23 = n23;
        return this;
    }

    /** General 4x4 inverse (JOML's {@code invertGeneric}). */
    public Mat4 invert() {
        float a = m00 * m11 - m01 * m10, b = m00 * m12 - m02 * m10, c = m00 * m13 - m03 * m10;
        float d = m01 * m12 - m02 * m11, e = m01 * m13 - m03 * m11, f = m02 * m13 - m03 * m12;
        float g = m20 * m31 - m21 * m30, h = m20 * m32 - m22 * m30, i = m20 * m33 - m23 * m30;
        float j = m21 * m32 - m22 * m31, k = m21 * m33 - m23 * m31, l = m22 * m33 - m23 * m32;
        float det = 1f / (a * l - b * k + c * j + d * i - e * h + f * g);
        return set(
                ( m11 * l - m12 * k + m13 * j) * det,
                (-m01 * l + m02 * k - m03 * j) * det,
                ( m31 * f - m32 * e + m33 * d) * det,
                (-m21 * f + m22 * e - m23 * d) * det,
                (-m10 * l + m12 * i - m13 * h) * det,
                ( m00 * l - m02 * i + m03 * h) * det,
                (-m30 * f + m32 * c - m33 * b) * det,
                ( m20 * f - m22 * c + m23 * b) * det,
                ( m10 * k - m11 * i + m13 * g) * det,
                (-m00 * k + m01 * i - m03 * g) * det,
                ( m30 * e - m31 * c + m33 * a) * det,
                (-m20 * e + m21 * c - m23 * a) * det,
                (-m10 * j + m11 * h - m12 * g) * det,
                ( m00 * j - m01 * h + m02 * g) * det,
                (-m30 * d + m31 * b - m32 * a) * det,
                ( m20 * d - m21 * b + m22 * a) * det);
    }

    /** The normal matrix: inverse transpose of the upper-left 3x3 (JOML's {@code normalGeneric}). */
    public Mat3 normal(Mat3 dest) {
        float m00m11 = m00 * m11, m01m10 = m01 * m10, m02m10 = m02 * m10;
        float m00m12 = m00 * m12, m01m12 = m01 * m12, m02m11 = m02 * m11;
        float det = (m00m11 - m01m10) * m22 + (m02m10 - m00m12) * m21 + (m01m12 - m02m11) * m20;
        float s = 1f / det;
        dest.m00 = (m11 * m22 - m21 * m12) * s;
        dest.m01 = (m20 * m12 - m10 * m22) * s;
        dest.m02 = (m10 * m21 - m20 * m11) * s;
        dest.m10 = (m21 * m02 - m01 * m22) * s;
        dest.m11 = (m00 * m22 - m20 * m02) * s;
        dest.m12 = (m20 * m01 - m00 * m21) * s;
        dest.m20 = (m01m12 - m02m11) * s;
        dest.m21 = (m02m10 - m00m12) * s;
        dest.m22 = (m00m11 - m01m10) * s;
        return dest;
    }

    public Vec3 getTranslation(Vec3 dest) { return dest.set(m30, m31, m32); }

    /** The rotation of the upper-left 3x3, whose columns are taken to be unit length (JOML's {@code getNormalizedRotation}). */
    public Quat getNormalizedRotation(Quat dest) {
        return dest.setFromNormalized(m00, m01, m02, m10, m11, m12, m20, m21, m22);
    }

    /** v = this * (v, 1), xyz */
    public Vec3 transformPosition(Vec3 v) {
        float x = v.x, y = v.y, z = v.z;
        return v.set(m00 * x + m10 * y + m20 * z + m30, m01 * x + m11 * y + m21 * z + m31, m02 * x + m12 * y + m22 * z + m32);
    }

    /** v = this * (v, 0), xyz */
    public Vec3 transformDirection(Vec3 v) {
        float x = v.x, y = v.y, z = v.z;
        return v.set(m00 * x + m10 * y + m20 * z, m01 * x + m11 * y + m21 * z, m02 * x + m12 * y + m22 * z);
    }
}
