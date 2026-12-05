//! Libraries Forge 1.12.2 mods need without declaring them: a mod whose classes refer to MixinBooter
//! (`zone/rong/mixinbooter/…`, e.g. an `IEarlyMixinLoader`) or XaeroLib (`xaero/lib/…`, Xaero's Minimap / World Map
//! since 26.x / 1.45) crashes at start when no jar provides it. Scanning finds which are needed and missing; the mods
//! upkeep (`mods::ensure`) then fetches the Forge build from Modrinth (sha512-verified, cdn.modrinth.com only).

use std::io::Read;
use std::path::{Path, PathBuf};

pub struct Library {
    /// Modrinth project slug
    pub slug: &'static str,
    /// a class path prefix only the library itself has
    provides: &'static str,
    /// what a class that uses it contains
    used_as: &'static [u8],
}

pub const LIBRARIES: [Library; 2] = [
    Library { slug: "mixinbooter", provides: "zone/rong/mixinbooter/MixinBooterPlugin", used_as: b"zone/rong/mixinbooter/" },
    Library { slug: "xaerolib", provides: "xaero/lib/", used_as: b"xaero/lib/" },
];

/// For one jar and each library: (provides it, uses it). A library's own classes do not count as using it.
fn scan(jar: &Path) -> Vec<(bool, bool)> {
    let mut out = vec![(false, false); LIBRARIES.len()];
    let Ok(f) = std::fs::File::open(jar) else { return out };
    let Ok(mut zip) = zip::ZipArchive::new(std::io::BufReader::new(f)) else { return out };
    let mut buf = Vec::new();
    for i in 0..zip.len().min(50_000) {
        let Ok(mut e) = zip.by_index(i) else { continue };
        let name = e.name().to_owned();
        if !name.ends_with(".class") || e.size() > 4 << 20 {
            continue;
        }
        for (k, lib) in LIBRARIES.iter().enumerate() {
            if name.starts_with(lib.provides) {
                out[k].0 = true;
            }
        }
        if out.iter().all(|r| r.0 || r.1) {
            break;
        }
        buf.clear();
        if (&mut e).take(4 << 20).read_to_end(&mut buf).is_err() {
            continue;
        }
        for (k, lib) in LIBRARIES.iter().enumerate() {
            if !out[k].1 && buf.windows(lib.used_as.len()).any(|w| w == lib.used_as) {
                out[k].1 = true;
            }
        }
    }
    for r in out.iter_mut() {
        if r.0 {
            r.1 = false;
        }
    }
    out
}

/// Jars in `dir`: (path, enabled). The S1mp1e glass jars are left out.
fn jars(dir: &Path) -> Vec<(PathBuf, bool)> {
    let mut out = Vec::new();
    if let Ok(rd) = std::fs::read_dir(dir) {
        for e in rd.flatten() {
            let p = e.path();
            let name = p.file_name().and_then(|n| n.to_str()).unwrap_or("").to_ascii_lowercase();
            if name.starts_with("glass-") {
                continue;
            }
            if name.ends_with(".jar") {
                out.push((p, true));
            } else if name.ends_with(".jar.disabled") {
                out.push((p, false));
            }
        }
    }
    out
}

/// The libraries an enabled mod in `dir` needs and no jar there (on or off) provides.
pub fn missing(dir: &Path) -> Vec<&'static str> {
    let mut provided = vec![false; LIBRARIES.len()];
    let mut needed = vec![false; LIBRARIES.len()];
    for (p, enabled) in jars(dir) {
        for (k, (prov, uses)) in scan(&p).into_iter().enumerate() {
            provided[k] |= prov;
            needed[k] |= uses && enabled;
        }
    }
    LIBRARIES.iter().enumerate().filter(|(k, _)| needed[*k] && !provided[*k]).map(|(_, l)| l.slug).collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;

    fn jar(path: &Path, entries: &[(&str, &[u8])]) {
        let mut w = zip::ZipWriter::new(std::fs::File::create(path).unwrap());
        for (n, b) in entries {
            w.start_file(*n, zip::write::SimpleFileOptions::default()).unwrap();
            w.write_all(b).unwrap();
        }
        w.finish().unwrap();
    }

    const USES_MB: &[u8] = b"\xca\xfe\xba\xbe....zone/rong/mixinbooter/IEarlyMixinLoader....";
    const USES_XL: &[u8] = b"\xca\xfe\xba\xbe....xaero/lib/common/config/Option....";

    #[test]
    fn finds_what_is_needed_and_missing() {
        let d = crate::core::util::tmp_dir("forge-deps");
        jar(&d.join("a.jar"), &[("a/A.class", USES_MB)]);
        jar(&d.join("minimap.jar"), &[("xaero/M.class", USES_XL)]);
        assert_eq!(missing(&d), vec!["mixinbooter", "xaerolib"]);
        // a library present (even switched off) is not missing
        jar(&d.join("!mixinbooter.jar.disabled"), &[("zone/rong/mixinbooter/MixinBooterPlugin.class", USES_MB)]);
        jar(&d.join("xaerolib.jar"), &[("xaero/lib/common/config/Option.class", USES_XL)]);
        assert!(missing(&d).is_empty());
        let _ = std::fs::remove_dir_all(&d);
        // nothing uses them: nothing to do
        let e = crate::core::util::tmp_dir("forge-deps-none");
        jar(&e.join("plain.jar"), &[("p/P.class", b"\xca\xfe\xba\xbe")]);
        assert!(missing(&e).is_empty());
        let _ = std::fs::remove_dir_all(&e);
    }
}
