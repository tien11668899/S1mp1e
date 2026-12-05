//! Pictures for the lists (mod icons from their jars, project icons from Modrinth): decoded by the core into
//! `ICON`-pixel squares, kept in one RGBA atlas texture, with the few the UI makes itself (the window buttons, the
//! launcher's icon). Slots are reused least-recently-drawn first; only changed slots are uploaded.

use crate::core::IconSrc;
use std::collections::{HashMap, HashSet};
use std::sync::Arc;

/// side of the atlas texture (px)
pub const SIZE: u32 = 2048;
/// a picture's side (the core decodes to this)
pub const ICON: u32 = 96;
/// a slot: the picture plus 2 px of padding (no bleeding between neighbours when sampled)
const SLOT: u32 = ICON + 4;
const PER_ROW: u32 = SIZE / SLOT;
const SLOTS: u32 = PER_ROW * PER_ROW;

/// A slot's pixels waiting for the GPU: (x, y, side, premultiplied RGBA).
pub type Upload = (u32, u32, u32, Arc<Vec<u8>>);

#[derive(Default)]
pub struct ImageAtlas {
    map: HashMap<IconSrc, (u32, u64)>,
    used: u32,
    /// pictures asked of the core and not answered yet
    asked: HashSet<IconSrc>,
    pending: Vec<Upload>,
    frame: u64,
}

impl ImageAtlas {
    fn origin(slot: u32) -> (u32, u32) {
        ((slot % PER_ROW) * SLOT + 2, (slot / PER_ROW) * SLOT + 2)
    }

    /// The picture's uv in the atlas (shifted by 2 in x: the sprite shader's picture mode), if it is there.
    pub fn get(&mut self, src: &IconSrc) -> Option<[f32; 4]> {
        let frame = self.frame;
        let (slot, last) = self.map.get_mut(src)?;
        *last = frame;
        let (x, y) = Self::origin(*slot);
        let s = SIZE as f32;
        Some([2.0 + x as f32 / s, y as f32 / s, 2.0 + (x + ICON) as f32 / s, (y + ICON) as f32 / s])
    }

    /// Should the UI ask the core for this picture? (Once; again only after it was evicted.)
    pub fn want(&mut self, src: &IconSrc) -> bool {
        !self.map.contains_key(src) && self.asked.insert(src.clone())
    }

    /// A decoded picture arrived.
    pub fn insert(&mut self, src: IconSrc, rgba: Arc<Vec<u8>>, size: u32) {
        self.asked.remove(&src);
        if size != ICON || rgba.len() != (ICON * ICON * 4) as usize {
            return;
        }
        let slot = match self.map.get(&src) {
            Some((s, _)) => *s,
            None if self.used < SLOTS => {
                self.used += 1;
                self.used - 1
            }
            None => {
                // the least recently drawn picture gives its slot up
                match self.map.iter().min_by_key(|(_, (_, last))| *last).map(|(k, (s, _))| (k.clone(), *s)) {
                    Some((victim, slot)) => {
                        self.map.remove(&victim);
                        slot
                    }
                    None => 0,
                }
            }
        };
        self.map.insert(src, (slot, self.frame));
        let (x, y) = Self::origin(slot);
        self.pending.push((x, y, ICON, rgba));
    }

    /// Start a frame; hand over the slots to upload.
    pub fn frame(&mut self) -> Vec<Upload> {
        self.frame += 1;
        std::mem::take(&mut self.pending)
    }
}

/// The launcher's own icon (assets/icon.png, or its dark-mode version icon-dark.png) at `px` pixels a side (at most
/// `ICON`), premultiplied, in the top-left of an `ICON`-pixel picture with the rest transparent (`Painter::app_icon`).
pub fn app_icon(dark: bool, px: u32) -> Option<Vec<u8>> {
    let bytes: &[u8] = if dark { include_bytes!("../../assets/icon-dark.png") } else { include_bytes!("../../assets/icon.png") };
    let px = px.clamp(1, ICON);
    let img = image::load_from_memory_with_format(bytes, image::ImageFormat::Png).ok()?;
    let small = img.resize_exact(px, px, image::imageops::FilterType::Lanczos3).to_rgba8();
    let n = ICON as usize;
    let mut out = vec![0u8; n * n * 4];
    for (x, y, p) in small.enumerate_pixels() {
        let i = (y as usize * n + x as usize) * 4;
        let a = u32::from(p[3]);
        for c in 0..3 {
            out[i + c] = ((u32::from(p[c]) * a + 127) / 255) as u8;
        }
        out[i + 3] = p[3];
    }
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Both icons decode to the asked size in the corner of a picture: opaque in the middle, transparent past it.
    #[test]
    fn app_icon_fills_its_corner() {
        for dark in [false, true] {
            let img = app_icon(dark, 60).unwrap();
            assert_eq!(img.len(), (ICON * ICON * 4) as usize);
            let alpha = |x: usize, y: usize| img[(y * ICON as usize + x) * 4 + 3];
            assert_eq!(alpha(30, 30), 255, "opaque in the middle");
            assert_eq!(alpha(0, 0), 0, "a squircle's corner is clear");
            assert_eq!(alpha(80, 80), 0, "nothing past the asked size");
        }
    }

    #[test]
    fn slots_are_reused_least_recently_drawn_first() {
        let mut a = ImageAtlas::default();
        let src = |i: u32| IconSrc::Url(format!("https://cdn.modrinth.com/{i}.png"));
        let px = Arc::new(vec![0u8; (ICON * ICON * 4) as usize]);
        assert!(a.want(&src(0)));
        assert!(!a.want(&src(0)), "asked once");
        for i in 0..SLOTS {
            a.insert(src(i), px.clone(), ICON);
        }
        assert_eq!(a.frame().len() as u32, SLOTS);
        // draw all but #5, then a new one takes #5's slot
        for i in 0..SLOTS {
            if i != 5 {
                assert!(a.get(&src(i)).is_some());
            }
        }
        a.frame();
        a.insert(src(9999), px.clone(), ICON);
        assert!(a.get(&src(5)).is_none() && a.get(&src(9999)).is_some());
        let uv = a.get(&src(1)).unwrap();
        assert!(uv[0] >= 2.0 && uv[2] > uv[0]);
        // a wrong size is ignored
        a.insert(src(77777), Arc::new(vec![0u8; 10]), ICON);
        assert!(a.get(&src(77777)).is_none());
    }
}
