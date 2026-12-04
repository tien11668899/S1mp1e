package dev.s1mp1e.client.knife;

/** The {@code org.joml.Vector3f} subset the knife uses; every operation writes {@code this} and returns it. See {@link Mat4}. */
public final class Vec3 {

    public float x, y, z;

    public Vec3() {}

    public Vec3(float x, float y, float z) { this.x = x; this.y = y; this.z = z; }

    public Vec3(Vec3 v) { this(v.x, v.y, v.z); }

    public Vec3 set(float x, float y, float z) { this.x = x; this.y = y; this.z = z; return this; }

    public Vec3 set(Vec3 v) { return set(v.x, v.y, v.z); }

    public Vec3 add(Vec3 v) { return set(x + v.x, y + v.y, z + v.z); }

    public Vec3 sub(Vec3 v) { return set(x - v.x, y - v.y, z - v.z); }

    public Vec3 mul(float s) { return set(x * s, y * s, z * s); }

    public float dot(Vec3 v) { return x * v.x + y * v.y + z * v.z; }

    public Vec3 cross(Vec3 v) { return set(y * v.z - z * v.y, z * v.x - x * v.z, x * v.y - y * v.x); }

    public float lengthSquared() { return x * x + y * y + z * z; }

    public float length() { return (float) Math.sqrt(lengthSquared()); }

    public float distance(Vec3 v) {
        float dx = x - v.x, dy = y - v.y, dz = z - v.z;
        return (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    public Vec3 normalize() { return normalize(this); }

    public Vec3 normalize(Vec3 dest) {
        float inv = (float) (1.0 / Math.sqrt(lengthSquared()));
        return dest.set(x * inv, y * inv, z * inv);
    }

    /** Rotate by {@code angle} radians about the unit axis (ax, ay, az) (JOML's quaternion form). */
    public Vec3 rotateAxis(float angle, float ax, float ay, float az) {
        float h = angle * 0.5f;
        float s = (float) Math.sin(h);
        float qx = ax * s, qy = ay * s, qz = az * s, qw = (float) Math.cos(h);
        float w2 = qw * qw, x2 = qx * qx, y2 = qy * qy, z2 = qz * qz, zw = qz * qw;
        float xy = qx * qy, xz = qx * qz, yw = qy * qw, yz = qy * qz, xw = qx * qw;
        float nx = (w2 + x2 - z2 - y2) * x + (-zw + xy - zw + xy) * y + (yw + xz + xz + yw) * z;
        float ny = (xy + zw + zw + xy) * x + (y2 - z2 + w2 - x2) * y + (yz + yz - xw - xw) * z;
        float nz = (xz - yw + xz - yw) * x + (yz + yz + xw + xw) * y + (z2 - y2 - x2 + w2) * z;
        return set(nx, ny, nz);
    }
}
