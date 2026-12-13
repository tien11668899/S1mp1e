//! The skin editor's picture work, apart from the network and the UI: the six parts of a player and where every face
//! of every part lies on the 64 × 64 skin (the game's own box layout), the clean-up the game does to each skin it loads
//! (an old 64 × 32 skin widened, the base layer made opaque), a picture pasted onto a part's faces, a part copied from
//! another skin, and the game's default skins read from an installed client jar (never shipped with the launcher).

use anyhow::{anyhow, bail, Context, Result};
use image::{imageops, Rgba, RgbaImage};
use std::path::{Path, PathBuf};

/// A skin is 64 × 64 texels (`normalize` widens the old 64 × 32 ones).
pub const SIDE: u32 = 64;

/// The six parts of the player, in the order the editor lists them. Right and left are the player's own (the right
/// arm is on the viewer's left when the player faces them).
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Default)]
pub enum Part {
    #[default]
    Head,
    Body,
    RightArm,
    LeftArm,
    RightLeg,
    LeftLeg,
}

impl Part {
    pub const ALL: [Part; 6] = [Part::Head, Part::Body, Part::RightArm, Part::LeftArm, Part::RightLeg, Part::LeftLeg];

    pub fn index(self) -> usize {
        Self::ALL.iter().position(|p| *p == self).unwrap_or(0)
    }

    pub fn from_index(i: usize) -> Part {
        Self::ALL[i.min(Self::ALL.len() - 1)]
    }

    pub fn name(self) -> &'static str {
        match self {
            Part::Head => "頭",
            Part::Body => "身體",
            Part::RightArm => "右手",
            Part::LeftArm => "左手",
            Part::RightLeg => "右腳",
            Part::LeftLeg => "左腳",
        }
    }

    /// What its outer layer is called (the game's own names in the skin customisation menu).
    pub fn outer_name(self) -> &'static str {
        match self {
            Part::Head => "帽子",
            Part::Body => "外套",
            Part::RightArm => "右袖",
            Part::LeftArm => "左袖",
            Part::RightLeg => "右褲管",
            Part::LeftLeg => "左褲管",
        }
    }

    /// Its box in texels: across the front, height, front to back (slim arms are 3 across).
    pub fn size(self, slim: bool) -> [u32; 3] {
        match self {
            Part::Head => [8, 8, 8],
            Part::Body => [8, 12, 4],
            Part::RightArm | Part::LeftArm => [if slim { 3 } else { 4 }, 12, 4],
            Part::RightLeg | Part::LeftLeg => [4, 12, 4],
        }
    }

    /// Where its box's texture starts: the base layer, or the outer one (hat, jacket, sleeves, trousers).
    pub fn origin(self, outer: bool) -> [u32; 2] {
        match (self, outer) {
            (Part::Head, false) => [0, 0],
            (Part::Head, true) => [32, 0],
            (Part::Body, false) => [16, 16],
            (Part::Body, true) => [16, 32],
            (Part::RightArm, false) => [40, 16],
            (Part::RightArm, true) => [40, 32],
            (Part::LeftArm, false) => [32, 48],
            (Part::LeftArm, true) => [48, 48],
            (Part::RightLeg, false) => [0, 16],
            (Part::RightLeg, true) => [0, 32],
            (Part::LeftLeg, false) => [16, 48],
            (Part::LeftLeg, true) => [0, 48],
        }
    }

    /// The whole block of the texture its layer uses (both arm widths), x, y, w, h.
    pub fn block(self, outer: bool) -> [u32; 4] {
        let [w, h, d] = self.size(false);
        let [u, v] = self.origin(outer);
        [u, v, 2 * (w + d), d + h]
    }
}

/// A face of a part's box, named from the player (Right = the player's right side).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Face {
    Top,
    Bottom,
    Right,
    Front,
    Left,
    Back,
}

/// Where each face of `part`'s box lies on the skin (x, y, w, h texels), the game's layout: top and bottom side by
/// side above the front, then the right side, the front, the left side and the back in one row.
pub fn faces(part: Part, outer: bool, slim: bool) -> [(Face, [u32; 4]); 6] {
    let [w, h, d] = part.size(slim);
    let [u, v] = part.origin(outer);
    [
        (Face::Top, [u + d, v, w, d]),
        (Face::Bottom, [u + d + w, v, w, d]),
        (Face::Right, [u, v + d, d, h]),
        (Face::Front, [u + d, v + d, w, h]),
        (Face::Left, [u + d + w, v + d, d, h]),
        (Face::Back, [u + 2 * d + w, v + d, w, h]),
    ]
}

/// The skin as the game draws it (SkinTextureDownloader.processLegacySkin): a 64 × 32 skin is widened to 64 × 64 — the
/// right arm and leg mirrored onto the left ones, the new outer layers clear — an old skin whose hat layer has no clear
/// texel at all gets no hat (the game's "Notch" rule), and the base layer of every part is made opaque.
pub fn normalize(img: &RgbaImage) -> Result<RgbaImage> {
    let (w, h) = img.dimensions();
    let legacy = match (w, h) {
        (64, 64) => false,
        (64, 32) => true,
        _ => bail!("外觀必須是 64×64 或 64×32（這張是 {w}×{h}）"),
    };
    let mut s = RgbaImage::new(SIDE, SIDE);
    imageops::replace(&mut s, img, 0, 0);
    if legacy {
        // NativeImage.copyRect(x, y, to dx, to dy, w, h, mirror x) as the game widens an old skin
        const COPIES: [(u32, u32, i32, i32, u32, u32); 12] = [
            (4, 16, 16, 32, 4, 4),
            (8, 16, 16, 32, 4, 4),
            (0, 20, 24, 32, 4, 12),
            (4, 20, 16, 32, 4, 12),
            (8, 20, 8, 32, 4, 12),
            (12, 20, 16, 32, 4, 12),
            (44, 16, -8, 32, 4, 4),
            (48, 16, -8, 32, 4, 4),
            (40, 20, 0, 32, 4, 12),
            (44, 20, -8, 32, 4, 12),
            (48, 20, -16, 32, 4, 12),
            (52, 20, -8, 32, 4, 12),
        ];
        for (x, y, dx, dy, cw, ch) in COPIES {
            for j in 0..ch {
                for i in 0..cw {
                    let px = *s.get_pixel(x + i, y + j);
                    let tx = (x as i32 + dx + (cw - 1 - i) as i32) as u32;
                    let ty = (y as i32 + dy + j as i32) as u32;
                    s.put_pixel(tx, ty, px);
                }
            }
        }
    }
    opaque(&mut s, [0, 0, 32, 16]);
    if legacy {
        // a hat layer without any clear texel was never meant as one
        let clear = (32..64).any(|x| (0..32).any(|y: u32| s.get_pixel(x, y)[3] < 128));
        if !clear {
            for x in 32..64 {
                for y in 0..32 {
                    s.get_pixel_mut(x, y)[3] = 0;
                }
            }
        }
    }
    opaque(&mut s, [0, 16, 64, 32]);
    opaque(&mut s, [16, 48, 48, 64]);
    Ok(s)
}

/// NativeImage.setNoAlpha over x0..x1 × y0..y1: the colour stays, the alpha goes to 255.
fn opaque(s: &mut RgbaImage, [x0, y0, x1, y1]: [u32; 4]) {
    for y in y0..y1 {
        for x in x0..x1 {
            s.get_pixel_mut(x, y)[3] = 255;
        }
    }
}

/// The editor's own blank figure (when no skin can be had): every part's base a plain grey, a shade darker at the back
/// and below so the model reads in 3D, no outer layer.
pub fn blank() -> RgbaImage {
    let mut s = RgbaImage::new(SIDE, SIDE);
    for part in Part::ALL {
        for (face, [x, y, w, h]) in faces(part, false, false) {
            let g = match face {
                Face::Back | Face::Bottom => 150,
                Face::Left | Face::Right => 170,
                _ => 186,
            };
            for j in y..y + h {
                for i in x..x + w {
                    s.put_pixel(i, j, Rgba([g, g, (g as u32 * 102 / 100).min(255) as u8, 255]));
                }
            }
        }
    }
    s
}

/// Whether a 64 × 64 skin file is meant for slim arms: its right arm's outer two columns (x 54–55, y 20–31) are clear,
/// as a slim skin leaves them (64 × 32 skins are always classic). Read before `normalize` makes them opaque.
pub fn looks_slim(img: &RgbaImage) -> bool {
    img.dimensions() == (64, 64) && (54..56).all(|x| (20..32).all(|y| img.get_pixel(x, y)[3] == 0))
}

/// How a picture goes onto a part: every face, the front only, or front and back.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Default)]
pub enum Paste {
    #[default]
    Every,
    Front,
    FrontBack,
}

impl Paste {
    pub const ALL: [Paste; 3] = [Paste::Every, Paste::Front, Paste::FrontBack];

    pub fn name(self) -> &'static str {
        match self {
            Paste::Every => "每一面",
            Paste::Front => "只有正面",
            Paste::FrontBack => "正面和背面",
        }
    }

    fn takes(self, f: Face) -> bool {
        match self {
            Paste::Every => true,
            Paste::Front => f == Face::Front,
            Paste::FrontBack => matches!(f, Face::Front | Face::Back),
        }
    }
}

/// `pic` onto `part`'s faces, its base layer or its `outer` one: each face gets the picture cut to the face's shape from
/// its middle and scaled to its texels. On the base layer the picture lies over what was there (its clear parts keep
/// the skin, and the result stays opaque as the game draws it); on the outer layer it replaces it, clear parts and all.
pub fn paste(skin: &mut RgbaImage, part: Part, outer: bool, slim: bool, pic: &RgbaImage, how: Paste) {
    if pic.width() == 0 || pic.height() == 0 {
        return;
    }
    for (face, [x, y, w, h]) in faces(part, outer, slim) {
        if !how.takes(face) {
            continue;
        }
        let tile = fit(pic, w, h);
        for j in 0..h {
            for i in 0..w {
                let src = *tile.get_pixel(i, j);
                let dst = skin.get_pixel_mut(x + i, y + j);
                *dst = if outer { src } else { over(src, *dst) };
            }
        }
    }
}

/// `src` over an opaque `dst` (straight alpha): opaque again.
fn over(src: Rgba<u8>, dst: Rgba<u8>) -> Rgba<u8> {
    let a = src[3] as u32;
    let mix = |c: usize| ((src[c] as u32 * a + dst[c] as u32 * (255 - a) + 127) / 255) as u8;
    Rgba([mix(0), mix(1), mix(2), 255])
}

/// The middle of `pic` with a w : h shape, scaled to w × h texels: averaged down (with premultiplied alpha, so clear
/// texels do not darken the edges), or with whole texels when the picture is the smaller one (pixel art stays sharp).
pub fn fit(pic: &RgbaImage, w: u32, h: u32) -> RgbaImage {
    let (pw, ph) = pic.dimensions();
    let (cw, ch) = if pw as u64 * h as u64 >= ph as u64 * w as u64 {
        (((ph as f64 * w as f64 / h as f64).round() as u32).clamp(1, pw), ph)
    } else {
        (pw, ((pw as f64 * h as f64 / w as f64).round() as u32).clamp(1, ph))
    };
    let crop = imageops::crop_imm(pic, (pw - cw) / 2, (ph - ch) / 2, cw, ch).to_image();
    if (cw, ch) == (w, h) {
        return crop;
    }
    if cw < w || ch < h {
        return imageops::resize(&crop, w, h, imageops::FilterType::Nearest);
    }
    let mut pre = image::Rgba32FImage::new(cw, ch);
    for (s, d) in crop.pixels().zip(pre.pixels_mut()) {
        let a = s[3] as f32 / 255.0;
        *d = Rgba([s[0] as f32 / 255.0 * a, s[1] as f32 / 255.0 * a, s[2] as f32 / 255.0 * a, a]);
    }
    let small = imageops::resize(&pre, w, h, imageops::FilterType::Triangle);
    let mut out = RgbaImage::new(w, h);
    for (s, d) in small.pixels().zip(out.pixels_mut()) {
        let a = s[3].clamp(0.0, 1.0);
        let un = |c: f32| if a > 1e-4 { (c / a * 255.0).round().clamp(0.0, 255.0) as u8 } else { 0 };
        *d = Rgba([un(s[0]), un(s[1]), un(s[2]), (a * 255.0).round() as u8]);
    }
    out
}

/// `part` (both its layers) from another skin (already `normalize`d).
pub fn copy_part(skin: &mut RgbaImage, from: &RgbaImage, part: Part) {
    for outer in [false, true] {
        let [x, y, w, h] = part.block(outer);
        for j in y..y + h {
            for i in x..x + w {
                skin.put_pixel(i, j, *from.get_pixel(i, j));
            }
        }
    }
}

/// `part`'s outer layer cleared (the base shows through).
pub fn clear_outer(skin: &mut RgbaImage, part: Part) {
    let [x, y, w, h] = part.block(true);
    for j in y..y + h {
        for i in x..x + w {
            skin.put_pixel(i, j, Rgba([0, 0, 0, 0]));
        }
    }
}

/// Whether `part`'s outer layer shows anything.
pub fn has_outer(skin: &RgbaImage, part: Part, slim: bool) -> bool {
    faces(part, true, slim).iter().any(|(_, [x, y, w, h])| (*y..y + h).any(|j| (*x..x + w).any(|i| skin.get_pixel(i, j)[3] > 0)))
}

/// A picture to paste: scaled down to at most this many texels a side as it is read (the largest face is 8 × 12).
pub const PICTURE_MAX: u32 = 512;

/// A picture read for the editor: itself (turned upright, at most PICTURE_MAX a side), and when it is a skin file
/// (a 64 × 64 or 64 × 32 PNG) that skin as the game draws it, and whether its arms are slim.
pub struct Picture {
    pub img: RgbaImage,
    pub skin: Option<(RgbaImage, bool)>,
}

/// Files bigger than this are not read as pictures.
const PICTURE_FILE_MAX: u64 = 40 << 20;

/// The picture types the editor reads (the image crate's decoders this build has).
pub const PICTURE_PATTERNS: &str = "*.png;*.jpg;*.jpeg;*.webp;*.gif";

/// Whether a dropped file looks like a picture the editor reads.
pub fn is_picture_path(p: &Path) -> bool {
    p.extension().and_then(|e| e.to_str()).is_some_and(|e| matches!(e.to_ascii_lowercase().as_str(), "png" | "jpg" | "jpeg" | "webp" | "gif"))
}

pub fn load_picture(path: &Path) -> Result<Picture> {
    let len = std::fs::metadata(path).with_context(|| format!("讀不到 {}", path.display()))?.len();
    if len > PICTURE_FILE_MAX {
        bail!("圖片太大（超過 40 MB）");
    }
    let bytes = std::fs::read(path).with_context(|| format!("讀不到 {}", path.display()))?;
    decode_picture(&bytes)
}

pub fn decode_picture(bytes: &[u8]) -> Result<Picture> {
    let mut reader = image::ImageReader::new(std::io::Cursor::new(bytes)).with_guessed_format().map_err(|_| anyhow!("讀不懂這張圖片"))?;
    let png = reader.format() == Some(image::ImageFormat::Png);
    let mut limits = image::Limits::default();
    limits.max_image_width = Some(16384);
    limits.max_image_height = Some(16384);
    limits.max_alloc = Some(512 << 20);
    reader.limits(limits);
    let mut decoder = reader.into_decoder().map_err(|_| anyhow!("讀不懂這張圖片（支援 PNG、JPEG、WebP、GIF）"))?;
    // phone photos are stored sideways with an EXIF turn: read upright
    let orientation = image::ImageDecoder::orientation(&mut decoder).unwrap_or(image::metadata::Orientation::NoTransforms);
    let mut img = image::DynamicImage::from_decoder(decoder).map_err(|_| anyhow!("這張圖片損毀或太大"))?;
    img.apply_orientation(orientation);
    let rgba = img.to_rgba8();
    let skin = (png && matches!(rgba.dimensions(), (64, 64) | (64, 32))).then(|| normalize(&rgba).ok().map(|s| (s, looks_slim(&rgba)))).flatten();
    let (w, h) = rgba.dimensions();
    let img = if w.max(h) > PICTURE_MAX {
        let k = PICTURE_MAX as f64 / w.max(h) as f64;
        imageops::thumbnail(&rgba, ((w as f64 * k).round() as u32).max(1), ((h as f64 * k).round() as u32).max(1))
    } else {
        rgba
    };
    Ok(Picture { img, skin })
}

/// A skin as a PNG file's bytes.
pub fn encode_png(img: &RgbaImage) -> Result<Vec<u8>> {
    let mut out = Vec::new();
    img.write_to(&mut std::io::Cursor::new(&mut out), image::ImageFormat::Png).context("無法存成 PNG")?;
    Ok(out)
}

/// A skin file's bytes as the game draws them, and whether the file's arms look slim.
pub fn read_skin(png: &[u8]) -> Result<(RgbaImage, bool)> {
    let img = image::load_from_memory_with_format(png, image::ImageFormat::Png).map_err(|_| anyhow!("無法讀取這張 PNG"))?.to_rgba8();
    Ok((normalize(&img)?, looks_slim(&img)))
}

/// java.util.UUID#hashCode of a UUID written as 32 hex digits (dashes allowed).
pub fn java_uuid_hash(uuid: &str) -> Option<i32> {
    let hex: String = uuid.chars().filter(|c| *c != '-').collect();
    if hex.len() != 32 {
        return None;
    }
    let v = u128::from_str_radix(&hex, 16).ok()?;
    let hilo = ((v >> 64) as u64 ^ v as u64) as i64;
    Some(((hilo >> 32) as i32) ^ (hilo as i32))
}

/// DefaultPlayerSkin's people (1.19.3 and later), slim first, then wide — the game picks one with
/// floorMod(uuid.hashCode(), 18) (order and rule checked in 26.3's own DefaultPlayerSkin.class).
const DEFAULT_PEOPLE: [&str; 9] = ["alex", "ari", "efe", "kai", "makena", "noor", "steve", "sunny", "zuri"];

/// The game's own default skin for `uuid` (DefaultPlayerSkin) read from an installed client jar: `prefer` first (the
/// selected version), then the newest jars. 1.19.3 and later pick one of nine people, slim or wide; older versions Steve
/// or Alex ((hashCode & 1) == 1 is Alex). Returns the PNG's bytes and whether it is slim.
pub fn default_skin(versions: &Path, prefer: Option<&str>, uuid: &str) -> Option<(Vec<u8>, bool)> {
    let hash = java_uuid_hash(uuid).unwrap_or(0);
    let modern = {
        let i = hash.rem_euclid(18) as usize;
        let slim = i < 9;
        (format!("assets/minecraft/textures/entity/player/{}/{}.png", if slim { "slim" } else { "wide" }, DEFAULT_PEOPLE[i % 9]), slim)
    };
    let legacy = if hash & 1 == 1 {
        ("assets/minecraft/textures/entity/alex.png".to_string(), true)
    } else {
        ("assets/minecraft/textures/entity/steve.png".to_string(), false)
    };
    let mut jars: Vec<(std::time::SystemTime, PathBuf)> = std::fs::read_dir(versions)
        .ok()?
        .flatten()
        .filter_map(|e| {
            let dir = e.path();
            let id = dir.file_name()?.to_str()?.to_string();
            let jar = dir.join(format!("{id}.jar"));
            let t = std::fs::metadata(&jar).ok()?.modified().ok()?;
            let first = prefer == Some(id.as_str());
            Some((if first { std::time::SystemTime::now() + std::time::Duration::from_secs(1 << 20) } else { t }, jar))
        })
        .collect();
    jars.sort_by_key(|j| std::cmp::Reverse(j.0));
    for (_, jar) in jars.iter().take(8) {
        let Ok(f) = std::fs::File::open(jar) else { continue };
        let Ok(mut zip) = zip::ZipArchive::new(f) else { continue };
        for (entry, slim) in [&modern, &legacy] {
            let Ok(mut e) = zip.by_name(entry) else { continue };
            if e.size() > 64 << 10 {
                continue;
            }
            let mut b = Vec::with_capacity(e.size() as usize);
            if std::io::Read::read_to_end(&mut e, &mut b).is_ok() && read_skin(&b).is_ok() {
                return Some((b, *slim));
            }
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    fn skin_with(f: impl Fn(u32, u32) -> [u8; 4], h: u32) -> RgbaImage {
        RgbaImage::from_fn(64, h, |x, y| Rgba(f(x, y)))
    }

    /// The face layout is the game's: the head's front at (8, 8), its hat's front at (40, 8), the body's front at
    /// (20, 20), the right arm's at (44, 20) — 3 wide when slim, with the left side and back moved in — the left arm and
    /// leg in the lower half; every layer's six faces cover its block without overlapping.
    #[test]
    fn faces_follow_the_games_layout() {
        let front = |p: Part, outer: bool, slim: bool| faces(p, outer, slim).iter().find(|(f, _)| *f == Face::Front).map(|f| f.1).unwrap();
        assert_eq!(front(Part::Head, false, false), [8, 8, 8, 8]);
        assert_eq!(front(Part::Head, true, false), [40, 8, 8, 8]);
        assert_eq!(front(Part::Body, false, false), [20, 20, 8, 12]);
        assert_eq!(front(Part::Body, true, false), [20, 36, 8, 12]);
        assert_eq!(front(Part::RightArm, false, false), [44, 20, 4, 12]);
        assert_eq!(front(Part::RightArm, false, true), [44, 20, 3, 12]);
        assert_eq!(front(Part::LeftArm, false, false), [36, 52, 4, 12]);
        assert_eq!(front(Part::LeftArm, true, false), [52, 52, 4, 12]);
        assert_eq!(front(Part::RightLeg, false, false), [4, 20, 4, 12]);
        assert_eq!(front(Part::LeftLeg, false, false), [20, 52, 4, 12]);
        assert_eq!(front(Part::LeftLeg, true, false), [4, 52, 4, 12]);
        let back = faces(Part::RightArm, false, true).iter().find(|(f, _)| *f == Face::Back).map(|f| f.1).unwrap();
        assert_eq!(back, [51, 20, 3, 12], "a slim arm's back is next to its left side");
        for part in Part::ALL {
            for outer in [false, true] {
                for slim in [false, true] {
                    let mut seen = vec![false; 64 * 64];
                    let [bx, by, bw, bh] = part.block(outer);
                    for (_, [x, y, w, h]) in faces(part, outer, slim) {
                        for j in y..y + h {
                            for i in x..x + w {
                                assert!(i >= bx && i < bx + bw && j >= by && j < by + bh, "{part:?} outside its block");
                                assert!(!std::mem::replace(&mut seen[(j * 64 + i) as usize], true), "{part:?} overlaps at {i},{j}");
                            }
                        }
                    }
                }
            }
        }
    }

    /// An old 64 × 32 skin is widened as the game does: the left arm and leg are the right ones mirrored (a texel at the
    /// right leg's outer edge lands on the left leg's other edge), the new outer layers are clear, the base is opaque,
    /// and a hat layer with no clear texel is dropped.
    #[test]
    fn old_skins_are_widened_like_the_game() {
        // the right leg's front: column 4 red, the rest green; everything opaque (also the hat layer)
        let old = skin_with(|x, y| if x == 4 && (20..32).contains(&y) { [255, 0, 0, 255] } else { [0, 255, 0, 255] }, 32);
        let s = normalize(&old).unwrap();
        assert_eq!(s.dimensions(), (64, 64));
        // the left leg's front is (20, 52, 4, 12): copyRect(4, 20 → +16, +32, mirrored) puts column 4 on column 23
        assert_eq!(s.get_pixel(23, 52).0, [255, 0, 0, 255]);
        assert_eq!(s.get_pixel(20, 52).0, [0, 255, 0, 255]);
        assert_eq!(s.get_pixel(16, 32)[3], 0, "the jacket area is clear");
        assert_eq!(s.get_pixel(40, 8)[3], 0, "an all-opaque hat layer is dropped");
        // base texels stay opaque even when the file had them clear
        let clear = skin_with(|_, _| [10, 20, 30, 0], 64);
        let s = normalize(&clear).unwrap();
        assert_eq!(s.get_pixel(8, 8).0, [10, 20, 30, 255]);
        assert_eq!(s.get_pixel(40, 8)[3], 0, "the hat layer keeps its clear texels");
        assert!(normalize(&RgbaImage::new(32, 32)).is_err());
    }

    /// A picture pasted on a part: every face gets the whole picture scaled to it (a picture as wide as two faces gives
    /// each its middle), clear parts keep the base on the base layer and clear the outer layer; front-only leaves the
    /// other faces; the parts around are untouched.
    #[test]
    fn pictures_paste_onto_the_faces() {
        let base = normalize(&skin_with(|_, _| [100, 100, 100, 255], 64)).unwrap();
        // left half red, right half blue, 16 × 8
        let pic = RgbaImage::from_fn(16, 8, |x, _| if x < 8 { Rgba([255, 0, 0, 255]) } else { Rgba([0, 0, 255, 255]) });
        let mut s = base.clone();
        paste(&mut s, Part::Head, false, false, &pic, Paste::Every);
        // the 8 × 8 front gets the middle 8 × 8: red on its left half, blue on its right
        assert_eq!(s.get_pixel(9, 12).0, [255, 0, 0, 255]);
        assert_eq!(s.get_pixel(14, 12).0, [0, 0, 255, 255]);
        assert_eq!(s.get_pixel(1, 9).0[0], 255, "the right side too");
        assert_eq!(s.get_pixel(20, 20).0, [100, 100, 100, 255], "the body is untouched");
        let mut f = base.clone();
        paste(&mut f, Part::Head, false, false, &pic, Paste::Front);
        assert_eq!(f.get_pixel(1, 9).0, [100, 100, 100, 255], "front only");
        // a half-clear picture: over the base on the base layer, as is on the outer layer
        let half = RgbaImage::from_fn(8, 8, |x, _| if x < 4 { Rgba([0, 255, 0, 255]) } else { Rgba([0, 0, 0, 0]) });
        let mut b = base.clone();
        paste(&mut b, Part::Body, false, false, &half, Paste::Front);
        assert_eq!(b.get_pixel(21, 25).0, [0, 255, 0, 255]);
        assert_eq!(b.get_pixel(27, 25).0, [100, 100, 100, 255], "the clear part keeps the skin, opaque");
        let mut o = base.clone();
        paste(&mut o, Part::Body, true, false, &half, Paste::Front);
        assert_eq!(o.get_pixel(21, 41).0, [0, 255, 0, 255]);
        assert_eq!(o.get_pixel(27, 41)[3], 0, "the outer layer takes the clear part as clear");
        assert!(has_outer(&o, Part::Body, false));
        clear_outer(&mut o, Part::Body);
        assert!(!has_outer(&o, Part::Body, false));
    }

    /// Scaling a big picture down averages it without dark fringes from its clear texels, and a small one is scaled up
    /// in whole texels.
    #[test]
    fn pictures_scale_cleanly() {
        // white on its left half, clear (black colour) on its right: the edge texel is half-clear white, not grey
        let pic = RgbaImage::from_fn(64, 64, |x, _| if x < 32 { Rgba([255, 255, 255, 255]) } else { Rgba([0, 0, 0, 0]) });
        let t = fit(&pic, 3, 3);
        let mid = t.get_pixel(1, 1);
        assert!(mid[3] > 100 && mid[3] < 160, "half covered: {mid:?}");
        assert!(mid[0] > 250, "and still white: {mid:?}");
        let tiny = RgbaImage::from_fn(2, 2, |x, y| if (x + y) % 2 == 0 { Rgba([255, 0, 0, 255]) } else { Rgba([0, 0, 255, 255]) });
        let up = fit(&tiny, 4, 4);
        assert_eq!(up.get_pixel(0, 0).0, [255, 0, 0, 255]);
        assert_eq!(up.get_pixel(1, 1).0, [255, 0, 0, 255]);
        assert_eq!(up.get_pixel(2, 0).0, [0, 0, 255, 255]);
        // a tall picture onto a square: its middle
        let tall = RgbaImage::from_fn(4, 12, |_, y| if (4..8).contains(&y) { Rgba([0, 255, 0, 255]) } else { Rgba([255, 0, 0, 255]) });
        assert_eq!(fit(&tall, 4, 4).get_pixel(2, 2).0, [0, 255, 0, 255]);
    }

    /// Pictures are read upright and small; a skin file is recognised (and its slim arms); copying a part takes both
    /// of its layers.
    #[test]
    fn pictures_and_skins_are_read() {
        let big = RgbaImage::from_fn(1200, 300, |_, _| Rgba([1, 2, 3, 255]));
        let p = decode_picture(&encode_png(&big).unwrap()).unwrap();
        assert_eq!(p.img.dimensions(), (512, 128));
        assert!(p.skin.is_none());
        let slim = skin_with(|x, y| if (54..56).contains(&x) && (20..32).contains(&y) { [0, 0, 0, 0] } else { [9, 9, 9, 255] }, 64);
        let p = decode_picture(&encode_png(&slim).unwrap()).unwrap();
        let (s, is_slim) = p.skin.unwrap();
        assert!(is_slim);
        assert_eq!(s.get_pixel(54, 20)[3], 255, "opaque as the game draws it");
        assert!(decode_picture(b"nope").is_err());
        let mut to = normalize(&skin_with(|_, _| [0, 0, 0, 255], 64)).unwrap();
        let from = normalize(&skin_with(|x, _| [x as u8, 7, 7, 255], 64)).unwrap();
        copy_part(&mut to, &from, Part::LeftArm);
        assert_eq!(to.get_pixel(36, 52).0, [36, 7, 7, 255], "base");
        assert_eq!(to.get_pixel(52, 52).0, [52, 7, 7, 255], "sleeve");
        assert_eq!(to.get_pixel(20, 52).0, [0, 0, 0, 255], "the left leg is not the arm");
    }

    /// UUID#hashCode as Java computes it (values checked with java.util.UUID).
    #[test]
    fn uuid_hash_is_javas() {
        // new UUID(0, 0).hashCode() == 0; new UUID(1L << 32, 1).hashCode() == 1 ^ 1 == 0
        assert_eq!(java_uuid_hash("00000000000000000000000000000000"), Some(0));
        assert_eq!(java_uuid_hash("00000001000000000000000000000001"), Some(0));
        // msb 0, lsb 5 → hilo 5 → 0 ^ 5
        assert_eq!(java_uuid_hash("00000000-0000-0000-0000-000000000005"), Some(5));
        // msb -1, lsb 0 → hilo -1 → -1 ^ -1 == 0
        assert_eq!(java_uuid_hash("ffffffffffffffff0000000000000000"), Some(0));
        // msb 0x0000000100000002, lsb 0 → (1) ^ (2) == 3
        assert_eq!(java_uuid_hash("00000001000000020000000000000000"), Some(3));
        assert_eq!(java_uuid_hash("xyz"), None);
    }
}
