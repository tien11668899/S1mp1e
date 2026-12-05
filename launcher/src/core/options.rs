//! `options.txt`: the first launch of a version starts from the settings of the most recently played version of the
//! same key-binding family, and 26.x gets the graphics-API line the launcher's setting names. Ported from the old
//! options_sync.rs / launch.rs pure functions, but byte-level: lines are kept as bytes, so a file written in another
//! code page (Java 8 versions write MS950) is carried over untouched instead of being refused or mangled.

use super::paths::Game;
use std::path::{Path, PathBuf};

/// Options that never carry between versions.
const DENY: &[&[u8]] = &[
    b"version",
    b"resourcePacks",
    b"incompatibleResourcePacks",
    b"preferredGraphicsBackend",
    b"graphicsPreset",
    b"graphicsMode",
    b"fullscreenResolution",
    b"overrideWidth",
    b"overrideHeight",
    b"glDebugVerbosity",
];

const BACKEND_KEY: &[u8] = b"preferredGraphicsBackend:";

/// How a file stores key bindings: by name (1.13+, 26.x) or as LWJGL 2 numbers (1.12.2 and older).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Family {
    Named,
    Legacy,
}

pub fn family_of_version(mc: &str) -> Family {
    let mut parts = mc.split('.');
    if parts.next() == Some("1") {
        if let Some(minor) = parts.next().and_then(|m| m.parse::<u32>().ok()) {
            if minor < 13 {
                return Family::Legacy;
            }
        }
    }
    Family::Named
}

fn lines(text: &[u8]) -> Vec<&[u8]> {
    let mut out: Vec<&[u8]> = text.split(|b| *b == b'\n').map(|l| l.strip_suffix(b"\r").unwrap_or(l)).collect();
    if out.last().is_some_and(|l| l.is_empty()) {
        out.pop();
    }
    out
}

fn newline_of(text: &[u8]) -> &'static [u8] {
    if text.windows(2).any(|w| w == b"\r\n") {
        b"\r\n"
    } else {
        b"\n"
    }
}

/// What a line holds after its first `:` (None without one).
fn value_of(line: &[u8]) -> Option<&[u8]> {
    line.iter().position(|b| *b == b':').map(|i| &line[i + 1..])
}

fn key_of(line: &[u8]) -> Option<&[u8]> {
    let colon = line.iter().position(|b| *b == b':')?;
    let k = line[..colon].trim_ascii();
    (!k.is_empty()).then_some(k)
}

fn join(lines: &[&[u8]], nl: &[u8]) -> Vec<u8> {
    let mut out = Vec::new();
    for l in lines {
        out.extend_from_slice(l);
        out.extend_from_slice(nl);
    }
    out
}

/// The family a settings file is written in (from its key-binding values); None without key bindings.
pub fn family_of_text(text: &[u8]) -> Option<Family> {
    for line in lines(text) {
        let Some(rest) = line.strip_prefix(b"key_") else { continue };
        let Some(colon) = rest.iter().position(|b| *b == b':') else { continue };
        let v = rest[colon + 1..].trim_ascii();
        if v.starts_with(b"key.") {
            return Some(Family::Named);
        }
        if !v.is_empty() && std::str::from_utf8(v).ok().and_then(|s| s.parse::<i64>().ok()).is_some() {
            return Some(Family::Legacy);
        }
    }
    None
}

/// The settings for a version that has none yet: the source's data version first, then every portable line.
pub fn seeded(source: &[u8]) -> Vec<u8> {
    let nl = newline_of(source);
    let all = lines(source);
    let mut out: Vec<&[u8]> = Vec::new();
    if let Some(v) = all.iter().find(|l| key_of(l) == Some(b"version".as_slice())) {
        out.push(v);
    }
    out.extend(all.iter().filter(|l| key_of(l).is_some_and(|k| !DENY.contains(&k))));
    join(&out, nl)
}

/// The text with `preferredGraphicsBackend:"<backend>"`, or None when it already says so. Every other line (and the
/// line endings) is kept.
pub fn with_graphics_backend(old: &[u8], backend: &str) -> Option<Vec<u8>> {
    let want: Vec<u8> = [BACKEND_KEY, b"\"", backend.as_bytes(), b"\""].concat();
    let nl = newline_of(old);
    let mut found = false;
    let mut changed = false;
    let mut out: Vec<&[u8]> = Vec::new();
    for line in lines(old) {
        if line.starts_with(BACKEND_KEY) {
            found = true;
            if line.trim_ascii_end() != want.as_slice() {
                changed = true;
                out.push(&want);
                continue;
            }
        }
        out.push(line);
    }
    if !found {
        out.push(&want);
        changed = true;
    }
    changed.then(|| join(&out, nl))
}

/// The graphics backend the file names (`"vulkan"` → `vulkan`).
pub fn graphics_backend_of(text: &[u8]) -> Option<String> {
    lines(text).into_iter().find_map(|l| {
        let v = l.strip_prefix(BACKEND_KEY)?;
        Some(String::from_utf8_lossy(v.trim_ascii()).trim_matches('"').to_ascii_lowercase())
    })
}

/// Candidate files to seed from, most recently written first: this launcher's instances, the old launcher's
/// instances (read only), then the main `.minecraft\options.txt`.
pub fn seed_sources(game: &Game, mc: &str) -> Vec<PathBuf> {
    let mut found: Vec<(std::time::SystemTime, PathBuf)> = Vec::new();
    for dir in [game.instances(), game.old_instances()] {
        let Ok(rd) = std::fs::read_dir(&dir) else { continue };
        for e in rd.flatten() {
            if dir == game.instances() && e.file_name().to_string_lossy() == mc {
                continue;
            }
            let p = e.path().join("options.txt");
            if let Ok(t) = std::fs::metadata(&p).and_then(|m| m.modified()) {
                found.push((t, p));
            }
        }
    }
    found.sort_by_key(|f| std::cmp::Reverse(f.0));
    let mut out: Vec<PathBuf> = found.into_iter().map(|(_, p)| p).collect();
    out.push(game.root.join("options.txt"));
    out
}

/// First launch of `mc` (no options.txt in `inst`): write one seeded from the newest same-family source. Returns the
/// source used. Never overwrites an existing file.
pub fn seed_new_instance(game: &Game, mc: &str, inst: &Path) -> std::io::Result<Option<PathBuf>> {
    let dst = inst.join("options.txt");
    if dst.exists() {
        return Ok(None);
    }
    let want = family_of_version(mc);
    for src in seed_sources(game, mc) {
        let Ok(text) = std::fs::read(&src) else { continue };
        if family_of_text(&text) != Some(want) {
            continue;
        }
        super::util::write_atomic(&dst, &seeded(&text))?;
        return Ok(Some(src));
    }
    Ok(None)
}

// ------------------------------------------------------------------------------------------- moving settings

/// LWJGL 2 key codes (1.12.2 and older) of the 1.13+ key names (`key.keyboard.<name>`). LWJGL 2 stores mouse buttons
/// as button − 100; `key.keyboard.unknown` is 0.
const LEGACY_KEYS: &[(&str, i32)] = &[
    ("escape", 1),
    ("1", 2),
    ("2", 3),
    ("3", 4),
    ("4", 5),
    ("5", 6),
    ("6", 7),
    ("7", 8),
    ("8", 9),
    ("9", 10),
    ("0", 11),
    ("minus", 12),
    ("equal", 13),
    ("backspace", 14),
    ("tab", 15),
    ("q", 16),
    ("w", 17),
    ("e", 18),
    ("r", 19),
    ("t", 20),
    ("y", 21),
    ("u", 22),
    ("i", 23),
    ("o", 24),
    ("p", 25),
    ("left.bracket", 26),
    ("right.bracket", 27),
    ("enter", 28),
    ("left.control", 29),
    ("a", 30),
    ("s", 31),
    ("d", 32),
    ("f", 33),
    ("g", 34),
    ("h", 35),
    ("j", 36),
    ("k", 37),
    ("l", 38),
    ("semicolon", 39),
    ("apostrophe", 40),
    ("grave.accent", 41),
    ("left.shift", 42),
    ("backslash", 43),
    ("z", 44),
    ("x", 45),
    ("c", 46),
    ("v", 47),
    ("b", 48),
    ("n", 49),
    ("m", 50),
    ("comma", 51),
    ("period", 52),
    ("slash", 53),
    ("right.shift", 54),
    ("keypad.multiply", 55),
    ("left.alt", 56),
    ("space", 57),
    ("caps.lock", 58),
    ("f1", 59),
    ("f2", 60),
    ("f3", 61),
    ("f4", 62),
    ("f5", 63),
    ("f6", 64),
    ("f7", 65),
    ("f8", 66),
    ("f9", 67),
    ("f10", 68),
    ("num.lock", 69),
    ("scroll.lock", 70),
    ("keypad.7", 71),
    ("keypad.8", 72),
    ("keypad.9", 73),
    ("keypad.subtract", 74),
    ("keypad.4", 75),
    ("keypad.5", 76),
    ("keypad.6", 77),
    ("keypad.add", 78),
    ("keypad.1", 79),
    ("keypad.2", 80),
    ("keypad.3", 81),
    ("keypad.0", 82),
    ("keypad.decimal", 83),
    ("f11", 87),
    ("f12", 88),
    ("f13", 100),
    ("f14", 101),
    ("f15", 102),
    ("keypad.equal", 141),
    ("keypad.enter", 156),
    ("right.control", 157),
    ("keypad.divide", 181),
    ("print.screen", 183),
    ("right.alt", 184),
    ("pause", 197),
    ("home", 199),
    ("up", 200),
    ("page.up", 201),
    ("left", 203),
    ("right", 205),
    ("end", 207),
    ("down", 208),
    ("page.down", 209),
    ("insert", 210),
    ("delete", 211),
    ("left.win", 219),
    ("right.win", 220),
    ("menu", 221),
];

/// A key binding written for the other family (`key.keyboard.g` ⇄ `34`, `key.mouse.right` ⇄ `-99`); None when the key
/// has no counterpart there (the target keeps its own binding).
pub fn convert_key(value: &str, to: Family) -> Option<String> {
    let v = value.trim();
    match to {
        Family::Legacy => {
            if v == "key.keyboard.unknown" {
                return Some("0".into());
            }
            if let Some(b) = v.strip_prefix("key.mouse.") {
                let button = match b {
                    "left" => 0,
                    "right" => 1,
                    "middle" => 2,
                    n => n.parse::<i32>().ok().filter(|n| *n >= 4)? - 1,
                };
                return Some((button - 100).to_string());
            }
            let name = v.strip_prefix("key.keyboard.")?;
            LEGACY_KEYS.iter().find(|(n, _)| *n == name).map(|(_, c)| c.to_string())
        }
        Family::Named => {
            let code = v.parse::<i32>().ok()?;
            if code == 0 {
                return Some("key.keyboard.unknown".into());
            }
            if code < 0 {
                return match code + 100 {
                    0 => Some("key.mouse.left".into()),
                    1 => Some("key.mouse.right".into()),
                    2 => Some("key.mouse.middle".into()),
                    b if b >= 3 => Some(format!("key.mouse.{}", b + 1)),
                    _ => None,
                };
            }
            LEGACY_KEYS.iter().find(|(_, c)| *c == code).map(|(n, _)| format!("key.keyboard.{n}"))
        }
    }
}

/// Settings both families keep with the same meaning (some written differently, see `cross_value`).
const CROSS: &[&str] = &[
    "mouseSensitivity",
    "invertYMouse",
    "fov",
    "gamma",
    "renderDistance",
    "guiScale",
    "particles",
    "bobView",
    "maxFps",
    "fullscreen",
    "enableVsync",
    "entityShadows",
    "mipmapLevels",
    "chatOpacity",
    "chatScale",
    "chatWidth",
    "chatHeightFocused",
    "chatHeightUnfocused",
    "chatColors",
    "chatLinks",
    "chatLinksPrompt",
    "chatVisibility",
    "advancedItemTooltips",
    "pauseOnLostFocus",
    "reducedDebugInfo",
    "forceUnicodeFont",
    "touchscreen",
    "hideServerAddress",
    "renderClouds",
    "lang",
    "ao",
];

fn cross_value(key: &str, value: &str, to: Family) -> Option<String> {
    if key.starts_with("key_") {
        return convert_key(value, to);
    }
    if key.starts_with("soundCategory_") || key.starts_with("modelPart_") {
        return Some(value.trim().to_string());
    }
    if !CROSS.contains(&key) {
        return None;
    }
    let v = value.trim();
    Some(match (key, to) {
        ("renderClouds", Family::Legacy) => v.trim_matches('"').to_string(),
        ("renderClouds", Family::Named) => format!("\"{}\"", v.trim_matches('"')),
        ("lang", Family::Legacy) => match v.split_once('_') {
            Some((a, b)) => format!("{}_{}", a.to_lowercase(), b.to_uppercase()),
            None => v.to_string(),
        },
        ("lang", Family::Named) => v.to_lowercase(),
        ("ao", Family::Legacy) => (if v == "false" { "0" } else { "2" }).to_string(),
        ("ao", Family::Named) => (if v == "0" { "false" } else { "true" }).to_string(),
        _ => v.to_string(),
    })
}

/// `source`'s settings moved onto `target` (None: the target has no file yet). Same family: every line that carries
/// (not the data version, packs, graphics backend …: the target keeps its own). Across families: key bindings and the
/// shared settings, written the target's way, onto the lines the target has. Returns the new text and how many lines
/// changed.
pub fn moved(source: &[u8], target: Option<&[u8]>, to: Family) -> (Vec<u8>, usize) {
    let from = family_of_text(source).unwrap_or(to);
    let src: Vec<&[u8]> = lines(source);
    let get = |k: &[u8]| src.iter().find(|l| key_of(l) == Some(k)).and_then(|l| value_of(l));
    let Some(target) = target else {
        return if from == to { (seeded(source), src.len()) } else { (Vec::new(), 0) };
    };
    let nl = newline_of(target);
    let mut changed = 0;
    let mut out: Vec<Vec<u8>> = Vec::new();
    let mut seen: Vec<&[u8]> = Vec::new();
    for line in lines(target) {
        let Some(k) = key_of(line) else {
            out.push(line.to_vec());
            continue;
        };
        seen.push(k);
        let new_value: Option<Vec<u8>> = if DENY.contains(&k) {
            None
        } else if from == to {
            get(k).map(|v| v.to_vec())
        } else {
            let (ks, vs) = (std::str::from_utf8(k).ok(), get(k).and_then(|v| std::str::from_utf8(v).ok()));
            ks.zip(vs).and_then(|(ks, vs)| cross_value(ks, vs, to)).map(String::into_bytes)
        };
        match new_value {
            Some(v) if value_of(line) != Some(&v[..]) => {
                changed += 1;
                let mut l = k.to_vec();
                l.push(b':');
                l.extend(v);
                out.push(l);
            }
            _ => out.push(line.to_vec()),
        }
    }
    // the same family also brings what the target does not have yet (a mod's key, a new option)
    if from == to {
        for l in &src {
            if let Some(k) = key_of(l) {
                if !DENY.contains(&k) && !seen.contains(&k) {
                    out.push(l.to_vec());
                    changed += 1;
                }
            }
        }
    }
    let refs: Vec<&[u8]> = out.iter().map(|l| l.as_slice()).collect();
    (join(&refs, nl), changed)
}

/// Move `source_mc`'s options.txt onto `target_mc`'s instance (a `.bak` of the target's is kept). Returns how many
/// settings changed.
pub fn move_settings(game: &Game, source_mc: &str, target_mc: &str) -> anyhow::Result<usize> {
    let pick = |mc: &str| [game.instance(mc).join("options.txt"), game.old_instances().join(mc).join("options.txt")].into_iter().find(|p| p.is_file());
    let src = pick(source_mc).ok_or_else(|| anyhow::anyhow!("{source_mc} 還沒有遊戲設定"))?;
    let source = std::fs::read(&src)?;
    let dst = game.instance(target_mc).join("options.txt");
    let target = std::fs::read(&dst).ok();
    let (text, changed) = moved(&source, target.as_deref(), family_of_version(target_mc));
    if text.is_empty() {
        anyhow::bail!("{target_mc} 還沒有遊戲設定，先開一次遊戲再搬移");
    }
    if changed == 0 {
        return Ok(0);
    }
    std::fs::create_dir_all(game.instance(target_mc))?;
    if target.is_some() {
        std::fs::copy(&dst, dst.with_extension("txt.bak"))?;
    }
    super::util::write_atomic(&dst, &text)?;
    Ok(changed)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn moving_within_and_across_families() {
        let named = b"version:4189\nfov:0.5\nkey_key.jump:key.keyboard.space\nkey_key.attack:key.mouse.left\nlang:zh_tw\nrenderClouds:\"fast\"\nresourcePacks:[\"vanilla\"]\nsodium_key:key.keyboard.k\n";
        let legacy = b"version:1343\nfov:0.0\nkey_key.jump:57\nkey_key.attack:-100\nlang:en_US\nrenderClouds:true\nfancyGraphics:true\n";
        // named → legacy: key codes, language case, clouds unquoted; the data version and others stay
        let (t, n) = moved(named, Some(legacy), Family::Legacy);
        let t = String::from_utf8(t).unwrap();
        assert!(
            t.contains("version:1343\n")
                && t.contains("fov:0.5\n")
                && t.contains("key_key.jump:57\n")
                && t.contains("lang:zh_TW\n")
                && t.contains("renderClouds:fast\n")
                && t.contains("fancyGraphics:true\n"),
            "{t}"
        );
        assert_eq!(n, 3);
        // legacy → named
        let (t, _) = moved(legacy, Some(named), Family::Named);
        let t = String::from_utf8(t).unwrap();
        assert!(
            t.contains("key_key.jump:key.keyboard.space\n")
                && t.contains("key_key.attack:key.mouse.left\n")
                && t.contains("fov:0.0\n")
                && t.contains("lang:en_us\n")
                && t.contains("renderClouds:\"true\"\n"),
            "{t}"
        );
        assert!(t.contains("version:4189\n") && t.contains("resourcePacks:[\"vanilla\"]\n"));
        // same family: everything that carries, plus what the target lacks; not the data version
        let other = b"version:9999\nfov:1.0\nkey_key.jump:key.keyboard.j\nnewOption:true\n";
        let (t, n) = moved(other, Some(named), Family::Named);
        let t = String::from_utf8(t).unwrap();
        assert!(
            t.contains("version:4189\n")
                && t.contains("fov:1.0\n")
                && t.contains("key_key.jump:key.keyboard.j\n")
                && t.contains("newOption:true\n")
                && t.contains("sodium_key:key.keyboard.k\n"),
            "{t}"
        );
        assert_eq!(n, 3);
        // no target across families: nothing to write
        assert!(moved(named, None, Family::Legacy).0.is_empty());
        assert_eq!(convert_key("key.mouse.5", Family::Legacy).as_deref(), Some("-96"));
        assert_eq!(convert_key("-96", Family::Named).as_deref(), Some("key.mouse.5"));
    }

    const V263: &[u8] = b"version:5023\nresourcePacks:[\"vanilla\"]\npreferredGraphicsBackend:\"opengl\"\ngraphicsPreset:\"fancy\"\nmouseSensitivity:0.21\nlang:zh_tw\nkey_key.jump:key.keyboard.space\nsoundCategory_master:0.5\n";

    #[test]
    fn families() {
        assert_eq!(family_of_version("1.8.9"), Family::Legacy);
        assert_eq!(family_of_version("1.12.2"), Family::Legacy);
        assert_eq!(family_of_version("1.13.2"), Family::Named);
        assert_eq!(family_of_version("26.3"), Family::Named);
        assert_eq!(family_of_text(V263), Some(Family::Named));
        assert_eq!(family_of_text(b"version:1343\r\nkey_key.jump:57\r\n"), Some(Family::Legacy));
        assert_eq!(family_of_text(b"lang:en_us\n"), None);
    }

    #[test]
    fn seeding_keeps_portable_lines_and_bytes() {
        let s = seeded(V263);
        let t = String::from_utf8(s).unwrap();
        assert!(t.starts_with("version:5023\n"));
        assert!(t.contains("mouseSensitivity:0.21\n") && t.contains("key_key.jump:key.keyboard.space\n"));
        assert!(!t.contains("resourcePacks") && !t.contains("preferredGraphicsBackend") && !t.contains("graphicsPreset"));
        // a line in another code page survives byte for byte
        let ms950 = b"version:1343\r\nlastServer:\xa4\xa4\xa4\xe5\r\nkey_key.jump:57\r\n";
        let s = seeded(ms950);
        assert_eq!(s, b"version:1343\r\nlastServer:\xa4\xa4\xa4\xe5\r\nkey_key.jump:57\r\n".to_vec());
    }

    #[test]
    fn graphics_backend_line() {
        let old = b"version:4671\r\npreferredGraphicsBackend:\"vulkan\"\r\nfov:0.0\r\n";
        assert_eq!(with_graphics_backend(old, "opengl").unwrap(), b"version:4671\r\npreferredGraphicsBackend:\"opengl\"\r\nfov:0.0\r\n".to_vec());
        assert_eq!(with_graphics_backend(b"fov:0.0\n", "vulkan").unwrap(), b"fov:0.0\npreferredGraphicsBackend:\"vulkan\"\n".to_vec());
        assert_eq!(with_graphics_backend(b"", "vulkan").unwrap(), b"preferredGraphicsBackend:\"vulkan\"\n".to_vec());
        assert!(with_graphics_backend(b"a:1\npreferredGraphicsBackend:\"opengl\"\n", "opengl").is_none());
        assert_eq!(graphics_backend_of(old).as_deref(), Some("vulkan"));
        assert_eq!(graphics_backend_of(b"fov:1\n"), None);
    }

    #[test]
    fn seeds_from_the_newest_same_family_file() {
        let d = super::super::util::tmp_dir("seed");
        let game = Game::new(d.clone());
        std::fs::create_dir_all(game.instance("26.2")).unwrap();
        std::fs::create_dir_all(game.old_instances().join("1.8.9")).unwrap();
        std::fs::write(game.instance("26.2").join("options.txt"), V263).unwrap();
        std::fs::write(game.old_instances().join("1.8.9").join("options.txt"), b"key_key.jump:57\n").unwrap();
        let inst = game.instance("1.21.1");
        std::fs::create_dir_all(&inst).unwrap();
        let src = seed_new_instance(&game, "1.21.1", &inst).unwrap().unwrap();
        assert!(src.ends_with("26.2\\options.txt") || src.ends_with("26.2/options.txt"), "{src:?}");
        assert!(seed_new_instance(&game, "1.21.1", &inst).unwrap().is_none(), "never overwrites");
        let inst = game.instance("1.12.2");
        std::fs::create_dir_all(&inst).unwrap();
        let src = seed_new_instance(&game, "1.12.2", &inst).unwrap().unwrap();
        assert!(src.to_string_lossy().contains("1.8.9"));
        let _ = std::fs::remove_dir_all(&d);
    }
}
