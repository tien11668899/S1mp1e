//! The background panorama: Minecraft's six panorama faces in a cube texture, drawn the way Minecraft's title screen
//! draws its own (pano.wgsl), cross-faded when the scene or the time of day changes.
//!
//! Decoding and the mip chain are CPU work for a worker thread (`PanoImage`); the renderer only uploads.

use anyhow::{anyhow, Context, Result};

/// Minecraft's faces (0 ahead, 1 right, 2 behind, 3 left, 4 up, 5 down) in the cube's layer order +X -X +Y -Y +Z -Z
/// for the direction (-x, y, z) pano.wgsl samples with.
const LAYER_FACE: [usize; 6] = [1, 3, 4, 5, 0, 2];

/// A cross-fade between two panoramas (iOS's cross-dissolve length).
pub const FADE_SECS: f32 = 0.6;

/// Six faces and their mip chains, ready to upload.
pub struct PanoImage {
    pub size: u32,
    /// levels[l][layer]: RGBA8 rows of that level, in the cube's layer order
    levels: Vec<[Vec<u8>; 6]>,
}

impl PanoImage {
    /// From the six encoded pictures (PNG or JPEG) in Minecraft's face order. Faces larger than `max` are scaled down.
    pub fn decode(faces: [&[u8]; 6], max: u32) -> Result<PanoImage> {
        let mut imgs = Vec::with_capacity(6);
        for (i, bytes) in faces.iter().enumerate() {
            let img = image::load_from_memory(bytes).with_context(|| format!("全景第 {i} 面損毀"))?.to_rgba8();
            imgs.push(img);
        }
        let imgs: [image::RgbaImage; 6] = imgs.try_into().map_err(|_| anyhow!("全景要六面"))?;
        PanoImage::from_rgba(imgs, max)
    }

    /// From six decoded faces (Minecraft's face order).
    pub fn from_rgba(mut faces: [image::RgbaImage; 6], max: u32) -> Result<PanoImage> {
        let size = faces[0].width();
        if size == 0 || faces.iter().any(|f| f.width() != size || f.height() != size) {
            return Err(anyhow!("全景的六面要一樣大、而且是正方形"));
        }
        let size = if size > max {
            for f in faces.iter_mut() {
                *f = image::imageops::resize(f, max, max, image::imageops::FilterType::Lanczos3);
            }
            max
        } else {
            size
        };
        let mut level: [Vec<u8>; 6] = std::array::from_fn(|layer| faces[LAYER_FACE[layer]].as_raw().clone());
        let mut levels = Vec::new();
        let mut s = size;
        loop {
            let next = if s > 1 { Some(std::array::from_fn(|layer| half(&level[layer], s))) } else { None };
            levels.push(level);
            match next {
                Some(n) => {
                    level = n;
                    s = (s / 2).max(1);
                }
                None => break,
            }
        }
        Ok(PanoImage { size, levels })
    }

    /// Bytes on the GPU (all levels).
    pub fn bytes(&self) -> usize {
        self.levels.iter().map(|l| l.iter().map(Vec::len).sum::<usize>()).sum()
    }
}

/// The next mip level of an RGBA8 square of side `s`: 2×2 box average (an odd side folds its last row / column in).
fn half(src: &[u8], s: u32) -> Vec<u8> {
    let s = s as usize;
    let h = (s / 2).max(1);
    let mut out = vec![0u8; h * h * 4];
    for y in 0..h {
        let y0 = (y * 2).min(s - 1);
        let y1 = (y * 2 + 1).min(s - 1);
        for x in 0..h {
            let x0 = (x * 2).min(s - 1);
            let x1 = (x * 2 + 1).min(s - 1);
            for c in 0..4 {
                let sum = src[(y0 * s + x0) * 4 + c] as u32
                    + src[(y0 * s + x1) * 4 + c] as u32
                    + src[(y1 * s + x0) * 4 + c] as u32
                    + src[(y1 * s + x1) * 4 + c] as u32;
                out[(y * h + x) * 4 + c] = ((sum + 2) / 4) as u8;
            }
        }
    }
    out
}

/// A panorama on the GPU.
pub struct CubeTex {
    _tex: wgpu::Texture,
    pub view: wgpu::TextureView,
}

impl CubeTex {
    pub fn upload(device: &wgpu::Device, queue: &wgpu::Queue, img: &PanoImage) -> CubeTex {
        let levels = img.levels.len() as u32;
        let tex = device.create_texture(&wgpu::TextureDescriptor {
            label: Some("panorama"),
            size: wgpu::Extent3d { width: img.size, height: img.size, depth_or_array_layers: 6 },
            mip_level_count: levels,
            sample_count: 1,
            dimension: wgpu::TextureDimension::D2,
            format: wgpu::TextureFormat::Rgba8Unorm,
            usage: wgpu::TextureUsages::TEXTURE_BINDING | wgpu::TextureUsages::COPY_DST,
            view_formats: &[],
        });
        for (l, layers) in img.levels.iter().enumerate() {
            let s = (img.size >> l).max(1);
            for (layer, rows) in layers.iter().enumerate() {
                queue.write_texture(
                    wgpu::TexelCopyTextureInfo {
                        texture: &tex,
                        mip_level: l as u32,
                        origin: wgpu::Origin3d { x: 0, y: 0, z: layer as u32 },
                        aspect: wgpu::TextureAspect::All,
                    },
                    rows,
                    wgpu::TexelCopyBufferLayout { offset: 0, bytes_per_row: Some(s * 4), rows_per_image: Some(s) },
                    wgpu::Extent3d { width: s, height: s, depth_or_array_layers: 1 },
                );
            }
        }
        let view =
            tex.create_view(&wgpu::TextureViewDescriptor { label: Some("panorama"), dimension: Some(wgpu::TextureViewDimension::Cube), ..Default::default() });
        CubeTex { _tex: tex, view }
    }
}

/// The camera: Minecraft's title screen's 85° tall view, but looking 8° up instead of its 10° down — the lake's peaks
/// rise 250 blocks above the water, 42° up from the camera: looking down, the top of the window is all cliff.
pub const PITCH_DEG: f32 = -8.0;
pub const FOV_Y_DEG: f32 = 85.0;

#[repr(C)]
#[derive(Clone, Copy, bytemuck::Pod, bytemuck::Zeroable)]
pub struct PanoUbo {
    pub cam: [f32; 4],
    pub blend: [f32; 4],
    pub snow: [f32; 4],
    pub snow2: [f32; 4],
}

/// Falling snow over the panorama: how much (0 = none), the clock it falls by (s), and how bright the flakes are.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Snow {
    pub amount: f32,
    pub time: f32,
    pub brightness: f32,
}

impl PanoUbo {
    /// `height_px`: the window's height (one pixel's angle for the flakes), `ppt`: pixels per point.
    pub fn new(yaw_rad: f32, aspect: f32, blend: f32, snow: Snow, height_px: f32, ppt: f32) -> PanoUbo {
        let t = (FOV_Y_DEG.to_radians() * 0.5).tan();
        PanoUbo {
            cam: [yaw_rad, PITCH_DEG.to_radians(), t, aspect],
            blend: [blend.clamp(0.0, 1.0), 0.0, 0.0, 0.0],
            snow: [snow.amount.clamp(0.0, 1.0), snow.time, 2.0 * t / height_px.max(1.0), ppt],
            snow2: [snow.brightness, 0.0, 0.0, 0.0],
        }
    }
}

/// The cross-fade's curve (ease in-out, like a UIKit cross dissolve).
pub fn fade_curve(t: f32) -> f32 {
    let t = t.clamp(0.0, 1.0);
    t * t * (3.0 - 2.0 * t)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn mips_go_down_to_one_texel_and_average() {
        let faces: [image::RgbaImage; 6] = std::array::from_fn(|i| image::RgbaImage::from_pixel(8, 8, image::Rgba([i as u8 * 10, 0, 0, 255])));
        let p = PanoImage::from_rgba(faces, 4096).unwrap();
        assert_eq!(p.size, 8);
        assert_eq!(p.levels.len(), 4);
        // layer order: +X = face 1, +Z = face 0
        assert_eq!(p.levels[3][0][0], 10);
        assert_eq!(p.levels[3][4][0], 0);
        assert_eq!(p.levels[3][2][0], 40);
        assert_eq!(p.bytes(), 6 * 4 * (64 + 16 + 4 + 1));
    }

    #[test]
    fn big_faces_are_scaled_to_the_limit() {
        let faces: [image::RgbaImage; 6] = std::array::from_fn(|_| image::RgbaImage::new(64, 64));
        let p = PanoImage::from_rgba(faces, 32).unwrap();
        assert_eq!(p.size, 32);
        assert_eq!(p.levels.len(), 6);
    }

    #[test]
    fn faces_must_be_square_and_equal() {
        let mut faces: [image::RgbaImage; 6] = std::array::from_fn(|_| image::RgbaImage::new(16, 16));
        faces[3] = image::RgbaImage::new(16, 8);
        assert!(PanoImage::from_rgba(faces, 64).is_err());
    }
}
