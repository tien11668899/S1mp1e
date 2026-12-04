package dev.s1mp1e.client.knife;

/** The {@code org.joml.Quaternionf} subset the knife uses (x, y, z, w). See {@link Mat4}. */
public final class Quat {

    public float x, y, z, w = 1f;

    /** From a pure rotation matrix (JOML's {@code setFromNormalized(Matrix3fc)}). */
    public Quat setFromNormalized(Mat3 m) {
        return setFromNormalized(m.m00, m.m01, m.m02, m.m10, m.m11, m.m12, m.m20, m.m21, m.m22);
    }

    Quat setFromNormalized(float m00, float m01, float m02, float m10, float m11, float m12,
                           float m20, float m21, float m22) {
        float t, tr = m00 + m11 + m22;
        if (tr >= 0f) {
            t = (float) Math.sqrt(tr + 1f);
            w = t * 0.5f;
            t = 0.5f / t;
            x = (m12 - m21) * t;
            y = (m20 - m02) * t;
            z = (m01 - m10) * t;
        } else if (m00 >= m11 && m00 >= m22) {
            t = (float) Math.sqrt(m00 - (m11 + m22) + 1f);
            x = t * 0.5f;
            t = 0.5f / t;
            y = (m10 + m01) * t;
            z = (m02 + m20) * t;
            w = (m12 - m21) * t;
        } else if (m11 > m22) {
            t = (float) Math.sqrt(m11 - (m22 + m00) + 1f);
            y = t * 0.5f;
            t = 0.5f / t;
            z = (m21 + m12) * t;
            x = (m10 + m01) * t;
            w = (m20 - m02) * t;
        } else {
            t = (float) Math.sqrt(m22 - (m00 + m11) + 1f);
            z = t * 0.5f;
            t = 0.5f / t;
            x = (m02 + m20) * t;
            y = (m21 + m12) * t;
            w = (m01 - m10) * t;
        }
        return this;
    }

    /** The shortest-arc rotation turning direction {@code from} onto {@code to} (JOML's {@code rotationTo}). */
    public Quat rotationTo(Vec3 from, Vec3 to) {
        float fn = (float) (1.0 / Math.sqrt(from.x * from.x + from.y * from.y + from.z * from.z));
        float tn = (float) (1.0 / Math.sqrt(to.x * to.x + to.y * to.y + to.z * to.z));
        float fx = from.x * fn, fy = from.y * fn, fz = from.z * fn;
        float tx = to.x * tn, ty = to.y * tn, tz = to.z * tn;
        float dot = fx * tx + fy * ty + fz * tz;
        if (dot < -1f + 1e-6f) {
            // opposite directions: half a turn about any axis perpendicular to `from`
            x = fy; y = -fx; z = 0f; w = 0f;
            if (x * x + y * y == 0f) { x = 0f; y = fz; z = -fy; }
            return this;
        }
        float sd2 = (float) Math.sqrt((1f + dot) * 2f);
        float isd2 = 1f / sd2;
        float cx = fy * tz - fz * ty, cy = fz * tx - fx * tz, cz = fx * ty - fy * tx;
        float nx = cx * isd2, ny = cy * isd2, nz = cz * isd2, nw = sd2 * 0.5f;
        float n2 = (float) (1.0 / Math.sqrt(nx * nx + ny * ny + nz * nz + nw * nw));
        x = nx * n2; y = ny * n2; z = nz * n2; w = nw * n2;
        return this;
    }

    /** A rotation of {@code angle} radians about the axis (ax, ay, az) (JOML's {@code rotationAxis}). */
    public Quat rotationAxis(float angle, float ax, float ay, float az) {
        float h = angle / 2f;
        float s = (float) Math.sin(h);
        float inv = (float) (1.0 / Math.sqrt(ax * ax + ay * ay + az * az));
        x = ax * inv * s; y = ay * inv * s; z = az * inv * s; w = (float) Math.cos(h);
        return this;
    }
}
