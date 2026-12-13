//! s1mp1e-pano: DevShot panorama faces (versions/mc263 PanoShot) → the launcher's background assets.
//!
//! usage: `s1mp1e-pano <capture>/pano <out> [size] [quality]`
//! For every time-of-day folder in the capture (`dawn`, `day`, `dusk`, `night`) reads `panorama_0..5.png` and writes
//! `<out>/<time>/panorama_N.jpg`, scaled to `size` (default 2048) with Lanczos-3 and JPEG `quality` (default 88).
//! Prints each file's size and the total, so the cost in the executable is visible.

#![allow(clippy::print_stdout, clippy::print_stderr, reason = "a command-line tool: printing is how it answers")]

use std::path::Path;

// the launcher's own symbols (drawn in code, not Apple's): `--icons <dir>` writes the ones the game's title screen
// uses (its tab bar, the background picker's chevrons) as PNGs (white, alpha = coverage)
#[path = "../ui/icons.rs"]
#[allow(dead_code)]
mod icons;

fn write_icons(out: &Path) {
    use icons::Icon;
    let list = [
        ("s1.updown", Icon::UpDown),
        ("s1.person", Icon::Person),
        ("s1.globe", Icon::Globe),
        ("s1.puzzle", Icon::Puzzle),
        ("s1.gear", Icon::Gear),
        ("s1.power", Icon::Power),
        ("s1.play", Icon::Play),
        ("s1.plus", Icon::Plus),
        ("s1.ellipsis", Icon::Ellipsis),
        ("s1.server", Icon::Server),
        ("s1.folder", Icon::Folder),
        ("s1.chevron", Icon::ChevronRight),
        ("s1.trash", Icon::Trash),
        ("s1.refresh", Icon::Refresh),
        // the 選項 page's icon tiles and its in-game close button
        ("s1.display", Icon::Display),
        ("s1.key", Icon::Key),
        ("s1.doc", Icon::Doc),
        ("s1.share", Icon::Share),
        ("s1.xmark", Icon::Xmark),
        ("s1.people", Icon::People),
        ("s1.speaker", Icon::Speaker),
        ("s1.bubble", Icon::Bubble),
        ("s1.accessibility", Icon::Accessibility),
        ("s1.mouse", Icon::Mouse),
        ("s1.sparkles", Icon::Sparkles),
        ("s1.check", Icon::Check),
    ];
    let _ = std::fs::create_dir_all(out);
    for (name, icon) in list {
        let size = 96u32;
        let Some(mut pm) = tiny_skia::Pixmap::new(size, size) else { continue };
        icons::draw(icon, &mut pm, size as f32);
        let mut img = image::RgbaImage::new(size, size);
        for y in 0..size {
            for x in 0..size {
                let a = pm.pixel(x, y).map_or(0, |p| p.alpha());
                img.put_pixel(x, y, image::Rgba([255, 255, 255, a]));
            }
        }
        let f = out.join(format!("{name}.png"));
        match img.save(&f) {
            Ok(()) => println!("{}", f.display()),
            Err(e) => eprintln!("{}: {e}", f.display()),
        }
    }
}

/// How an SF-named glyph is made from one of our symbols.
#[derive(Clone, Copy)]
enum Turn {
    None,
    /// turned a quarter clockwise (right → down)
    Cw,
    /// a quarter anticlockwise (right → up)
    Ccw,
    /// mirrored left to right
    Mirror,
}

/// The game's glyph buttons (glass mods' SfIcons, `textures/gui/sf/<name>.png`): our own symbols under the file names
/// the mod looks up, white with alpha = coverage, trimmed to their ink like the PNGs they replace.
fn write_sf_icons(out: &Path) {
    use icons::Icon;
    let list = [
        ("checkmark", Icon::Check, Turn::None),
        ("xmark", Icon::Xmark, Turn::None),
        ("xmark.circle.fill", Icon::ClearCircle, Turn::None),
        ("chevron.right", Icon::ChevronRight, Turn::None),
        ("chevron.left", Icon::ChevronRight, Turn::Mirror),
        ("chevron.down", Icon::ChevronRight, Turn::Cw),
        ("chevron.up", Icon::ChevronRight, Turn::Ccw),
        ("play.fill", Icon::Play, Turn::None),
        ("pause.fill", Icon::Pause, Turn::None),
        ("forward.fill", Icon::Forward, Turn::None),
        ("backward.fill", Icon::Forward, Turn::Mirror),
        ("lock.fill", Icon::Lock(false), Turn::None),
        ("lock.open.fill", Icon::Lock(true), Turn::None),
        ("magnifyingglass", Icon::Search, Turn::None),
        ("line.horizontal.3.decrease", Icon::Filter, Turn::None),
        ("arrow.counterclockwise", Icon::Refresh, Turn::Mirror),
        ("arrow.uturn.left", Icon::Undo, Turn::None),
        ("exclamationmark.triangle.fill", Icon::Warning, Turn::None),
        ("exclamationmark.octagon.fill", Icon::AlertOctagon, Turn::None),
    ];
    let _ = std::fs::create_dir_all(out);
    for (name, icon, turn) in list {
        // 48 px across the 24-unit box: the glyphs come out about as large as the PNGs they replace (26–40 px)
        let size = 48u32;
        let Some(mut pm) = tiny_skia::Pixmap::new(size, size) else { continue };
        icons::draw(icon, &mut pm, size as f32);
        let mut img = image::RgbaImage::new(size, size);
        for y in 0..size {
            for x in 0..size {
                let a = pm.pixel(x, y).map_or(0, |p| p.alpha());
                img.put_pixel(x, y, image::Rgba([255, 255, 255, a]));
            }
        }
        let img = match turn {
            Turn::None => img,
            Turn::Cw => image::imageops::rotate90(&img),
            Turn::Ccw => image::imageops::rotate270(&img),
            Turn::Mirror => image::imageops::flip_horizontal(&img),
        };
        // trim to the ink (alpha > 0), one clear pixel around it
        let (w, h) = img.dimensions();
        let (mut x0, mut y0, mut x1, mut y1) = (w, h, 0u32, 0u32);
        for (x, y, p) in img.enumerate_pixels() {
            if p[3] > 0 {
                x0 = x0.min(x);
                y0 = y0.min(y);
                x1 = x1.max(x);
                y1 = y1.max(y);
            }
        }
        if x1 < x0 {
            eprintln!("{name}: no ink");
            continue;
        }
        let (x0, y0) = (x0.saturating_sub(1), y0.saturating_sub(1));
        let (x1, y1) = ((x1 + 1).min(w - 1), (y1 + 1).min(h - 1));
        let cut = image::imageops::crop_imm(&img, x0, y0, x1 - x0 + 1, y1 - y0 + 1).to_image();
        let f = out.join(format!("{name}.png"));
        match cut.save(&f) {
            Ok(()) => println!("{} {}x{}", f.display(), cut.width(), cut.height()),
            Err(e) => eprintln!("{}: {e}", f.display()),
        }
    }
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    if args.len() == 3 && args[1] == "--icons" {
        write_icons(Path::new(&args[2]));
        write_sf_icons(Path::new(&args[2]));
        return;
    }
    if args.len() < 3 {
        eprintln!("usage: s1mp1e-pano <capture pano dir> <out dir> [size=2048] [quality=88]");
        std::process::exit(2);
    }
    let src = Path::new(&args[1]);
    let out = Path::new(&args[2]);
    let size: u32 = args.get(3).and_then(|s| s.parse().ok()).unwrap_or(2048);
    let quality: u8 = args.get(4).and_then(|s| s.parse().ok()).unwrap_or(88);
    let mut total = 0u64;
    let mut times: Vec<_> = match std::fs::read_dir(src) {
        Ok(rd) => rd.filter_map(|e| e.ok()).filter(|e| e.path().is_dir()).collect(),
        Err(e) => {
            eprintln!("cannot read {}: {e}", src.display());
            std::process::exit(1);
        }
    };
    times.sort_by_key(|e| e.file_name());
    for t in times {
        let name = t.file_name().to_string_lossy().to_string();
        let dst = out.join(&name);
        if let Err(e) = std::fs::create_dir_all(&dst) {
            eprintln!("cannot make {}: {e}", dst.display());
            std::process::exit(1);
        }
        for i in 0..6 {
            let p = t.path().join(format!("panorama_{i}.png"));
            let img = match image::open(&p) {
                Ok(i) => i.to_rgb8(),
                Err(e) => {
                    eprintln!("skip {}: {e}", p.display());
                    continue;
                }
            };
            let img = if img.width() != size || img.height() != size {
                image::imageops::resize(&img, size, size, image::imageops::FilterType::Lanczos3)
            } else {
                img
            };
            let file = dst.join(format!("panorama_{i}.jpg"));
            let mut buf = Vec::new();
            let enc = image::codecs::jpeg::JpegEncoder::new_with_quality(&mut buf, quality);
            if let Err(e) = img.write_with_encoder(enc) {
                eprintln!("encode {}: {e}", file.display());
                std::process::exit(1);
            }
            if let Err(e) = std::fs::write(&file, &buf) {
                eprintln!("write {}: {e}", file.display());
                std::process::exit(1);
            }
            total += buf.len() as u64;
            println!("{name}/panorama_{i}.jpg {} KB", buf.len() / 1024);
        }
    }
    println!("total {:.1} MB", total as f64 / 1048576.0);
}
