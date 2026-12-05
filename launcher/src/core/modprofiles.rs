//! Mod profiles (Feather's 方案): named sets of which of a version's mods are on, kept in
//! `<instance>\.s1mp1e\profiles.json` (`{ name: [file names] }`, names without `.disabled`). Applying one is a single
//! undoable change (`modops::profile_plan`): the mods it lists go on, the rest off — the launcher's own (the liquid
//! glass, the Ornithe stack, Fabric API) stay as they are.

use super::paths::Game;
use super::util;
use anyhow::{bail, Result};
use std::collections::BTreeMap;
use std::path::PathBuf;

pub fn path(game: &Game, mc: &str) -> PathBuf {
    game.instance_meta(mc).join("profiles.json")
}

pub fn load(game: &Game, mc: &str) -> BTreeMap<String, Vec<String>> {
    std::fs::read(path(game, mc)).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default()
}

fn store(game: &Game, mc: &str, all: &BTreeMap<String, Vec<String>>) -> Result<()> {
    let p = path(game, mc);
    if let Some(d) = p.parent() {
        std::fs::create_dir_all(d)?;
    }
    util::write_atomic(&p, &serde_json::to_vec_pretty(all)?)?;
    Ok(())
}

/// A name the list can show: trimmed, 1 to 30 characters, no line breaks.
pub fn clean_name(name: &str) -> Option<String> {
    let n = name.trim();
    (!n.is_empty() && n.chars().count() <= 30 && !n.contains(['\n', '\r'])).then(|| n.to_string())
}

/// Save the mods that are on now as `name` (replacing a profile of that name).
pub fn save(game: &Game, mc: &str, name: &str) -> Result<usize> {
    let Some(name) = clean_name(name) else { bail!("方案名稱要 1 到 30 個字") };
    let on: Vec<String> = super::mods::jar_files(&game.instance_mods(mc))
        .into_iter()
        .filter_map(|(f, _)| super::mods::split_name(&f).filter(|(_, on)| *on).map(|(base, _)| base))
        .collect();
    let mut all = load(game, mc);
    if all.len() >= 30 && !all.contains_key(&name) {
        bail!("方案最多 30 個");
    }
    let n = on.len();
    all.insert(name, on);
    store(game, mc, &all)?;
    Ok(n)
}

pub fn delete(game: &Game, mc: &str, name: &str) -> Result<()> {
    let mut all = load(game, mc);
    if all.remove(name).is_none() {
        bail!("找不到方案「{name}」");
    }
    store(game, mc, &all)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn save_list_delete() {
        let d = util::tmp_dir("profiles");
        let game = Game::new(d.clone());
        let mods = game.instance_mods("26.3");
        std::fs::create_dir_all(&mods).unwrap();
        std::fs::write(mods.join("sodium.jar"), b"x").unwrap();
        std::fs::write(mods.join("iris.jar.disabled"), b"x").unwrap();
        assert_eq!(save(&game, "26.3", "  PvP  ").unwrap(), 1);
        assert_eq!(load(&game, "26.3").get("PvP"), Some(&vec!["sodium.jar".to_string()]));
        assert!(save(&game, "26.3", "").is_err());
        delete(&game, "26.3", "PvP").unwrap();
        assert!(load(&game, "26.3").is_empty());
        assert!(delete(&game, "26.3", "PvP").is_err());
        let _ = std::fs::remove_dir_all(&d);
    }
}
