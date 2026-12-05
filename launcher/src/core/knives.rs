//! The CS2 knife pack the S1mp1e mod's CS2Knife module draws from: `<game>\s1mp1e-knives\` (pack.json + models).
//! Its manifest is a file of the S1mp1e GitHub release `knives-pack` ({version, url, size, sha256, unpacked}); the
//! zip is downloaded only from that release, verified against the sha256, unpacked into a staging folder (no path may
//! leave it), then swapped in (the old pack set aside until the new one is in place). The on/off switch is the mod's
//! own `modules.CS2Knife.enabled` in the shared modules.json, merged like the menu key.

use super::net::{self, Cancel, FileSpec, Progress};
use super::util::{self, Digest};
use anyhow::{anyhow, bail, Context, Result};
use std::path::{Path, PathBuf};

pub const MANIFEST_URL: &str = "https://github.com/tien11668899/S1mp1e/releases/download/knives-pack/s1mp1e-knives.json";
const ALLOWED_PREFIX: &str = "https://github.com/tien11668899/S1mp1e/releases/download/";

#[derive(Clone, Debug, PartialEq)]
pub struct Manifest {
    pub version: u32,
    pub url: String,
    pub size: u64,
    pub sha256: String,
    pub unpacked: u64,
}

pub fn dir(game_root: &Path) -> PathBuf {
    game_root.join("s1mp1e-knives")
}

/// The manifest version the installed pack came from (Some(0): installed before versions were recorded).
pub fn installed(game_root: &Path) -> Option<u32> {
    let d = dir(game_root);
    if !d.join("pack.json").is_file() {
        return None;
    }
    Some(std::fs::read_to_string(d.join(".pack-version")).ok().and_then(|s| s.trim().parse().ok()).unwrap_or(0))
}

pub fn parse_manifest(bytes: &[u8]) -> Result<Manifest> {
    let v: serde_json::Value = serde_json::from_slice(bytes).context("刀包清單格式錯誤")?;
    let m = Manifest {
        version: v.get("version").and_then(|x| x.as_u64()).unwrap_or(0) as u32,
        url: v.get("url").and_then(|x| x.as_str()).unwrap_or("").to_string(),
        size: v.get("size").and_then(|x| x.as_u64()).unwrap_or(0),
        sha256: v.get("sha256").and_then(|x| x.as_str()).unwrap_or("").to_ascii_lowercase(),
        unpacked: v.get("unpacked").and_then(|x| x.as_u64()).unwrap_or(0),
    };
    let url_ok = m.url.starts_with(ALLOWED_PREFIX) && !m.url[ALLOWED_PREFIX.len()..].contains("..");
    if !url_ok || Digest::sha256(&m.sha256).is_none() || m.size == 0 || m.size > 4 << 30 {
        bail!("刀包清單內容不正確");
    }
    Ok(m)
}

pub async fn manifest(cl: &reqwest::Client, cancel: &Cancel) -> Result<Manifest> {
    let bytes = net::get_bytes(cl, MANIFEST_URL, cancel, 64 << 10).await.context("無法取得刀包清單")?;
    parse_manifest(&bytes)
}

/// Download, verify, unpack and swap in the pack `m` names.
pub async fn install(cl: &reqwest::Client, game_root: &Path, m: &Manifest, cancel: &Cancel, progress: &Progress) -> Result<()> {
    std::fs::create_dir_all(game_root)?;
    net::ensure_space(game_root, m.size + m.unpacked.max(m.size) + (64 << 20))?;
    let zip = game_root.join("s1mp1e-knives.download");
    let spec = FileSpec { url: m.url.clone(), dest: zip.clone(), hash: Digest::sha256(&m.sha256), size: Some(m.size) };
    let r = net::download(cl, &spec, cancel, progress).await;
    if let Err(e) = r {
        let _ = std::fs::remove_file(&zip);
        return Err(e);
    }
    let (root, version) = (game_root.to_path_buf(), m.version);
    let unpacked = m.unpacked;
    let r = tokio::task::spawn_blocking(move || unpack_and_swap(&root, &zip, version, unpacked)).await?;
    let _ = std::fs::remove_file(game_root.join("s1mp1e-knives.download"));
    r
}

fn unpack_and_swap(game_root: &Path, zip_path: &Path, version: u32, unpacked: u64) -> Result<()> {
    let stage = game_root.join("s1mp1e-knives.new");
    let old = game_root.join("s1mp1e-knives.old");
    let dest = dir(game_root);
    let _ = std::fs::remove_dir_all(&stage);
    std::fs::create_dir_all(&stage)?;
    let r = (|| -> Result<()> {
        let mut zip = zip::ZipArchive::new(std::io::BufReader::new(std::fs::File::open(zip_path)?)).context("刀包不是有效的 zip")?;
        let cap = unpacked.max(1) * 2 + (256 << 20);
        let mut total = 0u64;
        for i in 0..zip.len() {
            let mut e = zip.by_index(i)?;
            let rel = e.enclosed_name().ok_or_else(|| anyhow!("刀包內含不安全的路徑"))?;
            let out = stage.join(rel);
            if e.is_dir() {
                std::fs::create_dir_all(&out)?;
                continue;
            }
            total += e.size();
            if total > cap {
                bail!("刀包解開後過大");
            }
            if let Some(p) = out.parent() {
                std::fs::create_dir_all(p)?;
            }
            std::io::copy(&mut e, &mut std::fs::File::create(&out)?)?;
        }
        if !stage.join("pack.json").is_file() {
            bail!("刀包內容不完整（缺 pack.json）");
        }
        std::fs::write(stage.join(".pack-version"), version.to_string())?;
        Ok(())
    })();
    if let Err(e) = r {
        let _ = std::fs::remove_dir_all(&stage);
        return Err(e);
    }
    // an earlier swap that stopped half way: the parked pack is the real one
    if old.exists() {
        if dest.exists() {
            let _ = std::fs::remove_dir_all(&old);
        } else {
            util::rename_retry(&old, &dest)?;
        }
    }
    if dest.exists() {
        util::rename_retry(&dest, &old)?;
    }
    if let Err(e) = util::rename_retry(&stage, &dest) {
        if old.exists() && !dest.exists() {
            let _ = util::rename_retry(&old, &dest);
        }
        return Err(e.into());
    }
    let _ = std::fs::remove_dir_all(&old);
    Ok(())
}

/// The CS2Knife module's switch in the shared modules.json (None: the file or the value is not there).
pub fn enabled(game_root: &Path) -> Option<bool> {
    let bytes = std::fs::read(super::modules_cfg::path(game_root)).ok()?;
    let v: serde_json::Value = serde_json::from_slice(&bytes).ok()?;
    v.pointer("/modules/CS2Knife/enabled")?.as_bool()
}

/// Turn the module on or off; its other settings (knife, skin, …) stay exactly as the mod wrote them.
pub fn set_enabled(game_root: &Path, on: bool) -> Result<()> {
    let p = super::modules_cfg::path(game_root);
    let mut root = match std::fs::read(&p) {
        Ok(bytes) => match serde_json::from_slice::<serde_json::Value>(&bytes) {
            Ok(serde_json::Value::Object(m)) => m,
            _ => bail!("{} 無法解析，沒有修改它", p.display()),
        },
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => serde_json::Map::new(),
        Err(e) => bail!("無法讀取 {}：{e}", p.display()),
    };
    let modules = util::json_object(root.entry("modules").or_insert_with(|| serde_json::json!({})));
    let knife = util::json_object(modules.entry("CS2Knife").or_insert_with(|| serde_json::json!({})));
    knife.insert("enabled".into(), serde_json::json!(on));
    if let Some(d) = p.parent() {
        std::fs::create_dir_all(d)?;
    }
    util::write_atomic(&p, &serde_json::to_vec_pretty(&serde_json::Value::Object(root))?)?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;

    #[test]
    fn manifest_must_point_at_the_release() {
        let good = br#"{"version":3,"url":"https://github.com/tien11668899/S1mp1e/releases/download/knives-pack/s1mp1e-knives.zip","size":100,"sha256":"aa11aa11aa11aa11aa11aa11aa11aa11aa11aa11aa11aa11aa11aa11aa11aa11","unpacked":200}"#;
        let m = parse_manifest(good).unwrap();
        assert_eq!((m.version, m.size, m.unpacked), (3, 100, 200));
        for bad in [
            r#"{"version":3,"url":"https://evil.example/x.zip","size":100,"sha256":"aa11aa11aa11aa11aa11aa11aa11aa11aa11aa11aa11aa11aa11aa11aa11aa11"}"#,
            r#"{"version":3,"url":"https://github.com/tien11668899/S1mp1e/releases/download/../../x.zip","size":100,"sha256":"aa11aa11aa11aa11aa11aa11aa11aa11aa11aa11aa11aa11aa11aa11aa11aa11"}"#,
            r#"{"version":3,"url":"https://github.com/tien11668899/S1mp1e/releases/download/k/x.zip","size":100,"sha256":"short"}"#,
            r#"{"version":3,"url":"https://github.com/tien11668899/S1mp1e/releases/download/k/x.zip","size":0,"sha256":"aa11aa11aa11aa11aa11aa11aa11aa11aa11aa11aa11aa11aa11aa11aa11aa11"}"#,
        ] {
            assert!(parse_manifest(bad.as_bytes()).is_err(), "{bad}");
        }
    }

    #[test]
    fn unpacks_swaps_and_switches() {
        let d = util::tmp_dir("knives");
        let zip = d.join("p.zip");
        {
            let mut w = zip::ZipWriter::new(std::fs::File::create(&zip).unwrap());
            let o = zip::write::SimpleFileOptions::default();
            w.start_file("pack.json", o).unwrap();
            w.write_all(b"{}").unwrap();
            w.start_file("models/karambit.json", o).unwrap();
            w.write_all(b"m").unwrap();
            w.finish().unwrap();
        }
        assert_eq!(installed(&d), None);
        unpack_and_swap(&d, &zip, 7, 10).unwrap();
        assert_eq!(installed(&d), Some(7));
        assert!(dir(&d).join("models").join("karambit.json").is_file());
        // a second install replaces it and leaves nothing behind
        unpack_and_swap(&d, &zip, 8, 10).unwrap();
        assert_eq!(installed(&d), Some(8));
        assert!(!d.join("s1mp1e-knives.old").exists() && !d.join("s1mp1e-knives.new").exists());

        assert_eq!(enabled(&d), None);
        std::fs::create_dir_all(d.join("s1mp1e-mods")).unwrap();
        std::fs::write(super::super::modules_cfg::path(&d), br#"{"menuKey":344,"modules":{"CS2Knife":{"enabled":false,"knife":"karambit"}}}"#).unwrap();
        set_enabled(&d, true).unwrap();
        assert_eq!(enabled(&d), Some(true));
        let v: serde_json::Value = serde_json::from_slice(&std::fs::read(super::super::modules_cfg::path(&d)).unwrap()).unwrap();
        assert_eq!((v["menuKey"].as_u64(), v["modules"]["CS2Knife"]["knife"].as_str()), (Some(344), Some("karambit")));
        let _ = std::fs::remove_dir_all(&d);
    }
}
