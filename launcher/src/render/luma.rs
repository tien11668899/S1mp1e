//! The backdrop's luma for the CPU, the way iOS's CABackdropLayer samples it for luma-tracking glass: every frame one
//! small mip level of `back` (the page as glass sees it) is copied into a buffer and read a frame or two later. UIKit
//! glass picks its look and face from it — and so does the content on it (ui::Ui::glass_face).

use crate::glass::LumaMap;
use std::sync::atomic::{AtomicU8, Ordering};
use std::sync::Arc;

/// The level copied: the first whose width is at most this many texels.
const MAX_W: u32 = 160;
/// Buffers in flight.
const SLOTS: usize = 3;

const FREE: u8 = 0;
const WAITING: u8 = 1;
const READY: u8 = 2;
const FAILED: u8 = 3;

struct Slot {
    buffer: Option<wgpu::Buffer>,
    state: Arc<AtomicU8>,
    size: (u32, u32),
    row: u32,
    /// window px per texel on each axis
    scale: (f32, f32),
    /// encoded this frame, to be mapped after the submit
    encoded: bool,
}

pub struct LumaReadback {
    slots: Vec<Slot>,
    latest: Option<LumaMap>,
}

impl LumaReadback {
    pub fn new() -> Self {
        LumaReadback {
            slots: (0..SLOTS)
                .map(|_| Slot { buffer: None, state: Arc::new(AtomicU8::new(FREE)), size: (0, 0), row: 0, scale: (1.0, 1.0), encoded: false })
                .collect(),
            latest: None,
        }
    }

    /// Copy a small level of `texture` (RGBA8, `size` its level-0 size) into a free buffer. Call before the submit.
    pub fn encode(&mut self, device: &wgpu::Device, enc: &mut wgpu::CommandEncoder, texture: &wgpu::Texture) {
        let Some(slot) = self.slots.iter_mut().find(|s| s.state.load(Ordering::Acquire) == FREE && !s.encoded) else { return };
        let (w0, h0) = (texture.width(), texture.height());
        let levels = texture.mip_level_count();
        let mut level = 0;
        while level + 1 < levels && (w0 >> level) > MAX_W {
            level += 1;
        }
        let (w, h) = ((w0 >> level).max(1), (h0 >> level).max(1));
        let row = (w * 4).div_ceil(wgpu::COPY_BYTES_PER_ROW_ALIGNMENT) * wgpu::COPY_BYTES_PER_ROW_ALIGNMENT;
        let bytes = (row * h) as u64;
        if slot.buffer.as_ref().is_none_or(|b| b.size() != bytes) {
            slot.buffer = Some(device.create_buffer(&wgpu::BufferDescriptor {
                label: Some("backdrop luma readback"),
                size: bytes,
                usage: wgpu::BufferUsages::COPY_DST | wgpu::BufferUsages::MAP_READ,
                mapped_at_creation: false,
            }));
        }
        let Some(buffer) = slot.buffer.as_ref() else { return };
        enc.copy_texture_to_buffer(
            wgpu::TexelCopyTextureInfo { texture, mip_level: level, origin: wgpu::Origin3d::ZERO, aspect: wgpu::TextureAspect::All },
            wgpu::TexelCopyBufferInfo { buffer, layout: wgpu::TexelCopyBufferLayout { offset: 0, bytes_per_row: Some(row), rows_per_image: Some(h) } },
            wgpu::Extent3d { width: w, height: h, depth_or_array_layers: 1 },
        );
        slot.size = (w, h);
        slot.row = row;
        slot.scale = (w0 as f32 / w as f32, h0 as f32 / h as f32);
        slot.encoded = true;
    }

    /// After the submit: ask for the copies made this frame.
    pub fn after_submit(&mut self) {
        for slot in self.slots.iter_mut().filter(|s| s.encoded) {
            slot.encoded = false;
            let Some(buffer) = slot.buffer.as_ref() else { continue };
            slot.state.store(WAITING, Ordering::Release);
            let state = slot.state.clone();
            buffer.slice(..).map_async(wgpu::MapMode::Read, move |r| {
                state.store(if r.is_ok() { READY } else { FAILED }, Ordering::Release);
            });
        }
    }

    /// The newest finished readback, if one came in since the last call (polls the device without waiting).
    pub fn take(&mut self, device: &wgpu::Device) -> Option<LumaMap> {
        let _ = device.poll(wgpu::PollType::Poll);
        for slot in &mut self.slots {
            match slot.state.load(Ordering::Acquire) {
                READY => {
                    if let Some(buffer) = slot.buffer.as_ref() {
                        if let Ok(view) = buffer.slice(..).get_mapped_range() {
                            let (w, h) = slot.size;
                            let mut data = Vec::with_capacity((w * h) as usize);
                            for y in 0..h {
                                let row = &view[(y * slot.row) as usize..(y * slot.row + w * 4) as usize];
                                for px in row.as_chunks::<4>().0 {
                                    // the luma the glass shader computes: Rec. 709 on the stored (gamma) values, unpremultiplied
                                    let a = (px[3] as f32 / 255.0).max(1e-3);
                                    let l = (0.2126 * px[0] as f32 + 0.7152 * px[1] as f32 + 0.0722 * px[2] as f32) / 255.0 / a;
                                    data.push(l.clamp(0.0, 1.0));
                                }
                            }
                            self.latest = Some(LumaMap { w, h, sx: slot.scale.0, sy: slot.scale.1, data });
                        }
                        buffer.unmap();
                    }
                    slot.state.store(FREE, Ordering::Release);
                }
                FAILED => {
                    if let Some(b) = slot.buffer.as_ref() {
                        b.unmap();
                    }
                    slot.state.store(FREE, Ordering::Release);
                }
                _ => {}
            }
        }
        self.latest.take()
    }
}
