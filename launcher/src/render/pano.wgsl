// S1mp1e launcher — the background: a cube-map panorama seen the way Minecraft's title screen shows its own (a camera
// in the middle, 10° down, 85° tall, turning slowly to the right), two panoramas cross-faded while the scene or the
// time of day changes.
//
// The six pictures are Minecraft's panorama faces (DevShot panorama / F3 panorama): 0 ahead, 1 right (+90°), 2 behind,
// 3 left (-90°), 4 up, 5 down. They sit in the cube as +X 1, -X 3, +Y 4, -Y 5, +Z 0, -Z 2, unflipped, when the view
// direction is taken into the cube's frame as (-x, y, z) — see pano.rs.

struct Pano {
    // yaw (radians, Minecraft's: clockwise from above), pitch (radians, + = looking down), tan(half the vertical field
    // of view), width / height
    cam: vec4<f32>,
    // how far toward b (0..1)
    blend: vec4<f32>,
    // falling snow: amount (0 = none), time (s), one pixel's angle (radians), pixels per point
    snow: vec4<f32>,
    // the flakes' brightness (the scene's light: day 1, night dim)
    snow2: vec4<f32>,
};

@group(0) @binding(0) var<uniform> pano: Pano;
@group(0) @binding(1) var cube_a: texture_cube<f32>;
@group(0) @binding(2) var cube_b: texture_cube<f32>;
@group(0) @binding(3) var smp: sampler;

struct VOut {
    @builtin(position) pos: vec4<f32>,
    @location(0) uv: vec2<f32>,
};

@vertex
fn vs_pano(@builtin(vertex_index) vi: u32) -> VOut {
    let p = vec2<f32>(f32((vi << 1u) & 2u), f32(vi & 2u));
    var o: VOut;
    o.pos = vec4<f32>(p * vec2<f32>(2.0, -2.0) + vec2<f32>(-1.0, 1.0), 0.0, 1.0);
    o.uv = p;
    return o;
}

/// The direction through a point of the screen (uv 0..1, y down), in the panorama's frame.
fn ray(uv: vec2<f32>) -> vec3<f32> {
    let yaw = pano.cam.x;
    let pitch = pano.cam.y;
    let t = pano.cam.z;
    let sx = (uv.x * 2.0 - 1.0) * t * pano.cam.w;
    let sy = (1.0 - uv.y * 2.0) * t;
    let cy = cos(yaw);
    let syaw = sin(yaw);
    let cp = cos(pitch);
    let sp = sin(pitch);
    // Minecraft's camera: forward, right (yaw 0 looks along +z with -x on its right), up = right × forward
    let f = vec3<f32>(-syaw * cp, -sp, cy * cp);
    let r = vec3<f32>(-cy, 0.0, -syaw);
    let u = cross(r, f);
    return f + sx * r + sy * u;
}

fn hash3(p: vec2<f32>) -> vec3<f32> {
    var q = fract(vec3<f32>(p.xyx) * vec3<f32>(0.1031, 0.1030, 0.0973));
    q += dot(q, q.yzx + 33.33);
    return fract((q.xxy + q.yzz) * q.zyx);
}

// Falling snow, fixed to the world's directions (it turns with the panorama): four layers from near (big, sparse, fast)
// to far (small, dense, slow); a flake sits somewhere in each occupied cell of an azimuth × elevation grid, falls
// with time and sways a little. Returns the flakes' coverage at direction `d`.
fn snow(d: vec3<f32>) -> f32 {
    let amount = pano.snow.x;
    let t = pano.snow.y;
    let pxa = pano.snow.z;
    let ppt = pano.snow.w;
    let n = normalize(d);
    let el = asin(clamp(n.y, -1.0, 1.0));
    var az = atan2(n.x, n.z);
    if (az < 0.0) {
        az += 6.2831853;
    }
    let cosel = max(cos(el), 0.2);
    var cover = 0.0;
    for (var l = 0; l < 4; l++) {
        let k = f32(l) / 3.0;
        // cell size (radians), fall speed (radians / s), flake radius (px), how many cells hold a flake, opacity
        let cells = round(mix(90.0, 300.0, k));
        let cell = 6.2831853 / cells;
        let fall = mix(0.075, 0.022, k);
        let radius = mix(2.4, 0.9, k) * ppt;
        let filled = mix(0.16, 0.24, k) * amount;
        let alpha = mix(0.8, 0.32, k);
        let u = az / cell;
        let v = (el + t * fall) / cell;
        let cu = floor(u);
        let cv = floor(v);
        for (var j = -1; j <= 1; j++) {
            for (var i = -1; i <= 1; i++) {
                let ci = cu + f32(i);
                let cj = cv + f32(j);
                let h = hash3(vec2<f32>(ci - floor(ci / cells) * cells, cj) + vec2<f32>(f32(l) * 37.1, f32(l) * 11.7));
                if (h.z > filled) {
                    continue;
                }
                let sway = sin(t * (0.6 + h.x) + h.y * 6.2831853) * 0.25;
                let p = vec2<f32>(ci + h.x + sway, cj + h.y);
                // azimuth shrinks toward the zenith: a flake stays round in angle
                let dd = vec2<f32>((u - p.x) * cell * cosel, (v - p.y) * cell) / pxa;
                let dist = length(dd);
                cover = max(cover, (1.0 - smoothstep(radius * 0.35, radius, dist)) * alpha);
            }
        }
    }
    return cover;
}

@fragment
fn fs_pano(in: VOut) -> @location(0) vec4<f32> {
    let d = ray(in.uv);
    let c = vec3<f32>(-d.x, d.y, d.z);
    let a = textureSample(cube_a, smp, c).rgb;
    let b = textureSample(cube_b, smp, c).rgb;
    var col = mix(a, b, pano.blend.x);
    if (pano.snow.x > 0.0) {
        let f = snow(d);
        col = mix(col, vec3<f32>(pano.snow2.x), f);
    }
    return vec4<f32>(col, 1.0);
}
