//! The S1mp1e mod's shared settings file, `<game>\s1mp1e-mods\modules.json`, which every S1mp1e client build reads.
//! The launcher touches one value in it: `menuKey`, the in-game menu's key as a GLFW code. Writes read-modify-write
//! the whole file (every other value kept), atomically; a file that exists but cannot be read or parsed is never
//! overwritten.

use super::util;
use anyhow::{anyhow, Result};
use std::path::{Path, PathBuf};

pub fn path(game_root: &Path) -> PathBuf {
    game_root.join("s1mp1e-mods").join("modules.json")
}

/// The keys the menu can open with: (label, GLFW code). The S1mp1e builds on LWJGL 2 map them back themselves.
pub const KEYS: [(&str, u32); 11] = [
    ("右 Shift", 344),
    ("右 Ctrl", 345),
    ("右 Alt", 346),
    ("Insert", 260),
    ("Home", 268),
    ("End", 269),
    ("Page Up", 266),
    ("`", 96),
    ("\\", 92),
    ("F6", 295),
    ("F10", 299),
];

/// The default the mod uses when the file has no menuKey.
pub const DEFAULT_KEY: u32 = 344;

pub fn label(code: u32) -> String {
    KEYS.iter().find(|(_, c)| *c == code).map_or_else(|| format!("按鍵 {code}"), |(l, _)| l.to_string())
}

/// The menu key the file holds (None: no file, no value, or not readable).
pub fn menu_key(game_root: &Path) -> Option<u32> {
    let bytes = std::fs::read(path(game_root)).ok()?;
    let v: serde_json::Value = serde_json::from_slice(&bytes).ok()?;
    v.get("menuKey")?.as_u64().and_then(|c| u32::try_from(c).ok())
}

pub fn set_menu_key(game_root: &Path, code: u32) -> Result<()> {
    if !KEYS.iter().any(|(_, c)| *c == code) {
        return Err(anyhow!("不支援的按鍵 {code}"));
    }
    let p = path(game_root);
    let mut root = match std::fs::read(&p) {
        Ok(bytes) => match serde_json::from_slice::<serde_json::Value>(&bytes) {
            Ok(serde_json::Value::Object(m)) => m,
            _ => return Err(anyhow!("{} 無法解析，沒有修改它", p.display())),
        },
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => serde_json::Map::new(),
        Err(e) => return Err(anyhow!("無法讀取 {}：{e}", p.display())),
    };
    root.insert("menuKey".into(), serde_json::json!(code));
    if let Some(d) = p.parent() {
        std::fs::create_dir_all(d)?;
    }
    util::write_atomic(&p, &serde_json::to_vec_pretty(&serde_json::Value::Object(root))?)?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn merges_and_refuses_broken_files() {
        let d = util::tmp_dir("modules-cfg");
        assert_eq!(menu_key(&d), None);
        set_menu_key(&d, 345).unwrap();
        assert_eq!(menu_key(&d), Some(345));
        std::fs::write(path(&d), br#"{"menuKey":344,"modules":{"CS2Knife":{"enabled":true}}}"#).unwrap();
        set_menu_key(&d, 260).unwrap();
        let v: serde_json::Value = serde_json::from_slice(&std::fs::read(path(&d)).unwrap()).unwrap();
        assert_eq!((v["menuKey"].as_u64(), v["modules"]["CS2Knife"]["enabled"].as_bool()), (Some(260), Some(true)));
        std::fs::write(path(&d), b"{broken").unwrap();
        assert!(set_menu_key(&d, 344).is_err());
        assert_eq!(std::fs::read(path(&d)).unwrap(), b"{broken");
        assert!(set_menu_key(&d, 1).is_err());
        let _ = std::fs::remove_dir_all(&d);
    }
}
