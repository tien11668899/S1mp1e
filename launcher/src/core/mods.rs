//! A version's mods: `<game>\s1mp1e\instances\<mc>\mods\`, owned by this launcher (the old launcher's
//! `s1mp1e-mods\<mc>\` is copied once on first use, never moved or deleted). The game loads this folder directly.
//!
//! `<instance>\.s1mp1e\mods.json` records which files the launcher put there (glass jars, Fabric API, the
//! recommended set, the Ornithe stack) with their hashes. Everything else is the player's: never replaced, deleted or
//! renamed except when the player turns it on or off. A recommended mod the player deleted is not installed again
//! (Fabric API is: the glass shaders need its resource loader).

use super::glass::Trusted;
use super::meta::MrVersion;
use super::modmeta::{self, JarKind, ModMeta};
use super::net::{self, Cancel};
use super::paths::Game;
use super::util::{self, Digest};
use super::Loader;
use anyhow::{anyhow, bail, Context, Result};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet, HashMap};
use std::path::{Path, PathBuf};
use std::sync::Arc;

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq, Default)]
pub enum Managed {
    Glass,
    Recommended,
    FabricApi,
    Stack,
    /// the player's own, put there or recorded by the launcher at their request (Modrinth, a dropped file, an
    /// import, a lock): replaced or removed only when they ask
    #[default]
    Player,
}

impl Managed {
    /// placed and owned by the launcher (the player's files are never touched by its own upkeep)
    pub fn launcher(self) -> bool {
        self != Managed::Player
    }
}

/// A version the player locked: kept as it is by update-all, the recommended set and every other change they did
/// not ask for. It belongs to the file (its sha512): it does not move to another version of the mod.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
pub struct Lock {
    #[serde(default)]
    pub reason: String,
    #[serde(default)]
    pub at: u64,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
pub struct Record {
    pub source: Managed,
    pub sha256: String,
    pub size: u64,
    #[serde(default)]
    pub mtime: u64,
    /// mod id
    #[serde(default)]
    pub id: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub sha512: Option<String>,
    /// Modrinth project and version it came from
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub project: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub version_id: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub version_number: Option<String>,
    /// projects (or mod ids) that needed it: installed as their dependency
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub dep_of: Vec<String>,
    /// when it was added (seconds)
    #[serde(default)]
    pub added: u64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub lock: Option<Lock>,
}

/// One change the launcher made to the folder: what went in, what came out (kept for undo).
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
pub struct Change {
    /// the file this change put in (its name on disk then)
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub added: Option<String>,
    /// the file it took out: its name, where it is kept (relative to the transaction's folder) and its record
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub removed: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub kept: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub record: Option<Record>,
    /// mod id and display version of what was taken out (for "退回上一版")
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub id: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub version: Option<String>,
}

/// A set of changes applied together and undone together.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
pub struct Tx {
    pub id: u64,
    pub at: u64,
    pub title: String,
    pub changes: Vec<Change>,
}

#[derive(Serialize, Deserialize, Default, Clone, Debug, PartialEq)]
pub struct State {
    /// files the launcher placed or knows more about, by their enabled name (`x.jar`)
    #[serde(default)]
    pub files: BTreeMap<String, Record>,
    /// recommended mods (by mod id) the player deleted: not installed again
    #[serde(default)]
    pub removed: BTreeSet<String>,
    /// the old launcher's mods were copied in
    #[serde(default)]
    pub migrated: bool,
    /// the latest changes, oldest first (at most `HISTORY`)
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub history: Vec<Tx>,
}

/// How many changes are kept for undo / "退回上一版".
pub const HISTORY: usize = 10;

fn state_path(game: &Game, mc: &str) -> PathBuf {
    game.instance_meta(mc).join("mods.json")
}

pub fn load_state(game: &Game, mc: &str) -> State {
    std::fs::read(state_path(game, mc)).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default()
}

pub fn save_state(game: &Game, mc: &str, s: &State) -> Result<()> {
    util::write_atomic(&state_path(game, mc), &serde_json::to_vec_pretty(s)?).context("無法儲存模組紀錄")
}

fn mtime_of(p: &Path) -> u64 {
    std::fs::metadata(p).and_then(|m| m.modified()).ok().and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok()).map(|d| d.as_secs()).unwrap_or(0)
}

/// `x.jar` / `x.jar.disabled` (any case) → (enabled name, enabled?)
pub fn split_name(file: &str) -> Option<(String, bool)> {
    let lower = file.to_ascii_lowercase();
    if lower.ends_with(".jar.disabled") {
        Some((file[..file.len() - ".disabled".len()].to_string(), false))
    } else if lower.ends_with(".jar") {
        Some((file.to_string(), true))
    } else {
        None
    }
}

/// The jars in a mods folder: (file name, path).
pub fn jar_files(dir: &Path) -> Vec<(String, PathBuf)> {
    let mut out: Vec<(String, PathBuf)> = std::fs::read_dir(dir)
        .map(|rd| {
            rd.flatten()
                .filter_map(|e| {
                    let name = e.file_name().to_string_lossy().into_owned();
                    let p = e.path();
                    (!name.starts_with('.') && split_name(&name).is_some() && p.is_file()).then_some((name, p))
                })
                .collect()
        })
        .unwrap_or_default();
    out.sort_by_key(|(n, _)| n.to_lowercase());
    out
}

/// Jar metadata, cached by path, size and time.
#[derive(Default)]
pub struct MetaCache {
    map: HashMap<PathBuf, (u64, u64, ModMeta)>,
}

impl MetaCache {
    pub fn get(&mut self, p: &Path) -> ModMeta {
        let size = std::fs::metadata(p).map(|m| m.len()).unwrap_or(0);
        let mtime = mtime_of(p);
        if let Some((s, t, m)) = self.map.get(p) {
            if *s == size && *t == mtime {
                return m.clone();
            }
        }
        let m = modmeta::read_jar(p, false).unwrap_or_default();
        self.map.insert(p.to_path_buf(), (size, mtime, m.clone()));
        m
    }
}

/// Bring the records in line with the folder: a launcher file the player changed becomes theirs; one they deleted
/// (in both its forms) is forgotten, and a deleted recommended mod is remembered as removed. Returns whether
/// anything changed.
pub fn reconcile(dir: &Path, st: &mut State) -> bool {
    let mut changed = false;
    let names: Vec<String> = st.files.keys().cloned().collect();
    for name in names {
        let on = dir.join(&name);
        let off = dir.join(format!("{name}.disabled"));
        let p = if on.is_file() {
            on
        } else if off.is_file() {
            off
        } else {
            PathBuf::new()
        };
        let rec = st.files[&name].clone();
        if p.as_os_str().is_empty() {
            if rec.source == Managed::Recommended {
                if let Some(id) = &rec.id {
                    st.removed.insert(id.clone());
                }
            }
            st.files.remove(&name);
            changed = true;
            continue;
        }
        let size = std::fs::metadata(&p).map(|m| m.len()).unwrap_or(0);
        if size == rec.size && mtime_of(&p) == rec.mtime {
            continue;
        }
        if size == rec.size && util::hash_file(&p, util::HashKind::Sha256).is_ok_and(|h| h == rec.sha256) {
            if let Some(r) = st.files.get_mut(&name) {
                r.mtime = mtime_of(&p);
            }
        } else {
            st.files.remove(&name); // replaced by the player: theirs now
        }
        changed = true;
    }
    changed
}

/// First use of a version: copy the player's mods from the old launcher (`s1mp1e-mods\<mc>\`, enabled and disabled
/// jars) into this launcher's folder. The originals are never moved or deleted; nothing is overwritten.
pub fn migrate(game: &Game, mc: &str) -> Result<usize> {
    let mut st = load_state(game, mc);
    if st.migrated {
        return Ok(0);
    }
    let dir = game.instance_mods(mc);
    std::fs::create_dir_all(&dir).with_context(|| format!("無法建立 {}", dir.display()))?;
    let mut copied = 0;
    for (name, src) in jar_files(&game.old_mods(mc)) {
        let (base, _) = split_name(&name).unwrap_or((name.clone(), true));
        if dir.join(&base).exists() || dir.join(format!("{base}.disabled")).exists() {
            continue;
        }
        let dest = dir.join(&name);
        let tmp = util::temp_sibling(&dest, "copy");
        let r = std::fs::copy(&src, &tmp).and_then(|_| {
            if let Ok(t) = std::fs::metadata(&src).and_then(|m| m.modified()) {
                let _ = std::fs::OpenOptions::new().write(true).open(&tmp).and_then(|f| f.set_modified(t));
            }
            util::rename_retry(&tmp, &dest)
        });
        if let Err(e) = r {
            let _ = std::fs::remove_file(&tmp);
            return Err(anyhow!("無法複製舊模組 {name}：{e}"));
        }
        copied += 1;
    }
    st.migrated = true;
    save_state(game, mc, &st)?;
    Ok(copied)
}

/// Turn a mod on or off (`.jar` ⇄ `.jar.disabled`). Returns the new file name; errors are user-facing.
pub fn set_enabled(game: &Game, mc: &str, loader: Loader, file: &str, enabled: bool) -> Result<String, String> {
    if !util::plain_file_name(file) {
        return Err("檔名無效".into());
    }
    let dir = game.instance_mods(mc);
    let path = dir.join(file);
    if !path.is_file() {
        return Err(format!("找不到 {file}"));
    }
    let (base, is_on) = split_name(file).ok_or_else(|| "這不是模組檔案".to_string())?;
    if is_on == enabled {
        return Ok(file.to_string());
    }
    if !enabled {
        let st = load_state(game, mc);
        if matches!(st.files.get(&base).map(|r| r.source), Some(Managed::Glass) | Some(Managed::Stack)) {
            return Err("這是啟動器必要的模組，不能停用".into());
        }
        let meta = modmeta::read_jar(&path, false).unwrap_or_default();
        if loader == Loader::Fabric && meta.id.as_deref().is_some_and(|i| i == "fabric-api" || i == "fabric") {
            return Err("Fabric API 是液態玻璃的必要模組，不能停用".into());
        }
    }
    let new = if enabled { base.clone() } else { format!("{base}.disabled") };
    let dest = dir.join(&new);
    if dest.exists() {
        return Err(format!("已經有同名的檔案 {new}"));
    }
    util::rename_retry(&path, &dest).map_err(|e| format!("無法重新命名 {file}：{e}（檔案正在使用中？）"))?;
    Ok(new)
}

// --------------------------------------------------------------------------------------------- recommended set

#[derive(Deserialize, Clone, Debug)]
pub struct ModSet {
    pub format: u32,
    pub mc: String,
    #[serde(default)]
    pub mods: Vec<ModSetMod>,
}

#[derive(Deserialize, Clone, Debug)]
pub struct ModSetMod {
    pub id: String,
    #[serde(default)]
    pub name: String,
    pub file: String,
    pub url: String,
    pub sha512: String,
    #[serde(default)]
    pub size: u64,
}

/// A set for `mc` that only points at Modrinth's CDN, names plain jar files and gives a sha512 for each.
pub fn parse_modset(bytes: &[u8], mc: &str) -> Option<ModSet> {
    let set: ModSet = serde_json::from_slice(bytes).ok()?;
    let mut ids = BTreeSet::new();
    let sane = set.format == 1
        && set.mc == mc
        && !set.mods.is_empty()
        && set.mods.iter().all(|m| {
            !m.id.is_empty()
                && ids.insert(m.id.clone())
                && m.url.starts_with("https://cdn.modrinth.com/")
                && Digest::sha512(&m.sha512).is_some()
                && util::plain_file_name(&m.file)
                && m.file.to_ascii_lowercase().ends_with(".jar")
        });
    sane.then_some(set)
}

/// The newest Fabric API release for `mc` on Modrinth (sha512 and CDN host required).
/// A library's newest release for `mc` on `loader` from Modrinth: (file, url, sha512, size); cdn.modrinth.com only.
async fn library_from_modrinth(cl: &reqwest::Client, slug: &str, mc: &str, loader: &str, cancel: &Cancel) -> Result<Option<(String, String, Digest, u64)>> {
    let url = format!("https://api.modrinth.com/v2/project/{slug}/version?game_versions=%5B%22{mc}%22%5D&loaders=%5B%22{loader}%22%5D");
    let bytes = net::get_bytes(cl, &url, cancel, 8 << 20).await?;
    let versions: Vec<MrVersion> = serde_json::from_slice(&bytes).context("Modrinth 回應格式錯誤")?;
    let Some(v) = versions.iter().find(|v| v.version_type == "release").or(versions.first()) else { return Ok(None) };
    let Some(f) = v.files.iter().find(|f| f.primary).or(v.files.first()) else { return Ok(None) };
    let Some(sha512) = f.hashes.get("sha512").and_then(|h| Digest::sha512(h)) else { bail!("{slug} 沒有 sha512") };
    if !f.url.starts_with("https://cdn.modrinth.com/") || !util::plain_file_name(&f.filename) || !f.filename.to_ascii_lowercase().ends_with(".jar") {
        bail!("{slug} 的下載位置不正確");
    }
    Ok(Some((f.filename.clone(), f.url.clone(), sha512, f.size)))
}

async fn fabric_api_from_modrinth(cl: &reqwest::Client, mc: &str, cancel: &Cancel) -> Result<Option<(String, String, Digest, u64)>> {
    let url = format!("https://api.modrinth.com/v2/project/fabric-api/version?game_versions=%5B%22{mc}%22%5D&loaders=%5B%22fabric%22%5D");
    let bytes = net::get_bytes(cl, &url, cancel, 8 << 20).await?;
    let versions: Vec<MrVersion> = serde_json::from_slice(&bytes).context("Modrinth 回應格式錯誤")?;
    let Some(v) = versions.iter().find(|v| v.version_type == "release").or(versions.first()) else { return Ok(None) };
    let Some(f) = v.files.iter().find(|f| f.primary).or(v.files.first()) else { return Ok(None) };
    let Some(sha512) = f.hashes.get("sha512").and_then(|h| Digest::sha512(h)) else { bail!("Fabric API 沒有 sha512") };
    if !f.url.starts_with("https://cdn.modrinth.com/") || !util::plain_file_name(&f.filename) || !f.filename.to_ascii_lowercase().ends_with(".jar") {
        bail!("Fabric API 的下載位置不正確");
    }
    Ok(Some((f.filename.clone(), f.url.clone(), sha512, f.size)))
}

// ------------------------------------------------------------------------------------------------ Ornithe stack

/// The Ornithe 1.8.9 line's own mods (from the old ornithe.rs, tested 2026-10-04): (file, url, sha1).
pub fn ornithe_stack() -> Vec<(String, String, &'static str)> {
    const STACK: &[(&str, &str, &str)] = &[
        ("pylon-0.1.9.jar", "https://maven.cloverclient.com/releases/pl/tomgirl/pylon/0.1.9/pylon-0.1.9.jar", "15537edf00a7d2532ac0f241ef8ad71d6c00159d"),
        (
            "argentum-1.0.0.jar",
            "https://github.com/QuicksilverMC/Argentum/releases/download/v1.0.0/argentum-1.0.0.jar",
            "5723a4b884396010df44f4e7f27af38010fe12ed",
        ),
    ];
    const OSL: &[(&str, &str, &str)] = &[
        ("blocks", "0.1.1+mc14w27a-mc17w46a", "cb156141d6931181ee2d08ba3df3e96cd97cdbbc"),
        ("branding", "0.4.3+mc14w30a-mc16w05a", "ea041e635bdd2ce165c9dfbb41c1f20745d4ffbe"),
        ("config", "0.6.2+mc14w27a-mc15w39c", "66c9c45e50d9aa3340f23b3d5c0ef51c9dfc5c01"),
        ("core", "0.9.0+mc14w27a-mc1.14.4", "e73b040adcd98ec724717f9a5cef6288fe29f694"),
        ("entrypoints", "0.6.1+mc13w16a-mc1.14.4", "c20aafd9d8df057fafbde7eafd7fcd9f2c1b99c5"),
        ("executors", "0.1.0+mc14w21a-mc1.13.2", "25a14b8b04b9e365718f915a62d313be527748b2"),
        ("items", "0.1.0+mc14w26a-mc17w46a", "34b32bc2cdeb715acb1036cdf529ee416e19a006"),
        ("keybinds", "0.3.0+mc13w36a-mc17w15a", "38b3a08ec74b71b2504652bd5fa321e7ab7488c9"),
        ("lifecycle-events", "0.6.1+mc13w36a-mc19w07a", "3ef8d7c6667dd3c4043ffe243e29cfde7bb32585"),
        ("localization", "0.1.0+mc13w26a-mc18w01a", "5afbea0c2573334f5d150bf32053129a69d91e34"),
        ("networking", "0.9.0+mc13w41a-mc18w30b", "541214adc070735ba430799a092ad21a0be1c0fd"),
        ("networking-impl", "0.1.1+mc14w31a-mc1.13-pre2", "6ee4dfd15e693e09594893fe7ba361487333b82f"),
        ("resource-loader", "0.7.4+mc1.8.2-pre5-mc1.12.2", "9cb5cf8b8c66b3d53fb2af524656cab36373cbfb"),
        ("text-components", "0.1.0-alpha.3+mca0.1.0-mc1.14.4", "8a7579705400b63b4457e1c1acd32f5d8fd91d0a"),
    ];
    let mut out: Vec<(String, String, &'static str)> = STACK.iter().map(|(f, u, s)| (f.to_string(), u.to_string(), *s)).collect();
    for (m, v, s) in OSL {
        out.push((format!("osl-{m}-{v}.jar"), format!("https://maven.ornithemc.net/releases/net/ornithemc/osl-gen2/{m}/{v}/{m}-{v}.jar"), *s));
    }
    out
}

// --------------------------------------------------------------------------------------------------- ensure

pub struct EnsureCtx<'a> {
    pub game: &'a Game,
    pub mc: &'a str,
    pub loader: Loader,
    /// trusted glass jars for the version's keys (in order); a missing key = no trusted jar
    pub glass: Vec<Trusted>,
    pub glass_keys: Vec<String>,
    /// the player turned the liquid glass off: its jars are set aside, none placed
    pub glass_off: bool,
    /// the verified recommended set, if the signed manifest lists one
    pub modset: Option<ModSet>,
    pub cl: &'a reqwest::Client,
    pub cancel: &'a Arc<Cancel>,
    pub progress: &'a net::Progress,
}

/// Copy `src` into the mods folder as `name` (staging → rename over whatever launcher file had that name).
fn place(dir: &Path, staging: &Path, name: &str, src: &Path) -> Result<Record> {
    std::fs::create_dir_all(staging)?;
    let staged = staging.join(name);
    std::fs::copy(src, &staged).with_context(|| format!("無法複製 {}", src.display()))?;
    let dest = dir.join(name);
    util::rename_retry(&staged, &dest).with_context(|| format!("無法放入 {}（檔案正在使用中？）", dest.display()))?;
    Ok(Record {
        source: Managed::Glass,
        sha256: util::hash_file(&dest, util::HashKind::Sha256)?,
        size: std::fs::metadata(&dest)?.len(),
        mtime: mtime_of(&dest),
        added: util::now_secs(),
        ..Default::default()
    })
}

async fn download_into(ctx: &EnsureCtx<'_>, dir: &Path, name: &str, url: &str, hash: Digest, size: Option<u64>) -> Result<Record> {
    let staging = ctx.game.instance_meta(ctx.mc).join("staging");
    std::fs::create_dir_all(&staging)?;
    let staged = staging.join(name);
    let spec = net::FileSpec { url: url.to_string(), dest: staged.clone(), hash: Some(hash.clone()), size: size.filter(|s| *s > 0) };
    net::ensure_space(dir, size.unwrap_or(1 << 20))?;
    net::download(ctx.cl, &spec, ctx.cancel, ctx.progress).await?;
    let bytes_ok = std::fs::read(&staged).map(|b| modmeta::looks_like_mod(&b)).unwrap_or(false);
    if !bytes_ok {
        let _ = std::fs::remove_file(&staged);
        bail!("{name} 不是模組檔案");
    }
    let dest = dir.join(name);
    if dest.exists() {
        let _ = std::fs::remove_file(&staged);
        bail!("{name} 已經存在");
    }
    util::rename_retry(&staged, &dest).with_context(|| format!("無法放入 {}", dest.display()))?;
    Ok(Record {
        source: Managed::Recommended,
        sha256: util::hash_file(&dest, util::HashKind::Sha256)?,
        size: std::fs::metadata(&dest)?.len(),
        mtime: mtime_of(&dest),
        sha512: (hash.kind == util::HashKind::Sha512).then(|| hash.hex.clone()),
        added: util::now_secs(),
        ..Default::default()
    })
}

/// Lay down everything the launcher owns in the mods folder. Returns notes for the player (Traditional Chinese).
pub async fn ensure(ctx: &EnsureCtx<'_>) -> Result<Vec<String>> {
    let mut notes = Vec::new();
    let dir = ctx.game.instance_mods(ctx.mc);
    std::fs::create_dir_all(&dir).with_context(|| format!("無法建立 {}", dir.display()))?;
    let staging = ctx.game.instance_meta(ctx.mc).join("staging");
    let mut st = load_state(ctx.game, ctx.mc);
    reconcile(&dir, &mut st);

    // ---- glass jars
    for key in &ctx.glass_keys {
        let name = format!("glass-{key}.jar");
        let ours = st.files.get(&name).is_some_and(|r| r.source == Managed::Glass);
        let present = dir.join(&name).exists() || dir.join(format!("{name}.disabled")).exists();
        if ctx.glass_off {
            // turned off in the settings: set aside (the record stays; turning it on brings it back)
            if ours && dir.join(&name).exists() {
                util::rename_retry(&dir.join(&name), &dir.join(format!("{name}.disabled")))?;
            }
            continue;
        }
        match ctx.glass.iter().find(|t| &t.key == key) {
            Some(t) => {
                if present && !ours {
                    notes.push(format!("模組資料夾裡已有不是啟動器放的 {name}，沒有更換它"));
                    continue;
                }
                let want = util::hash_file(&t.path, util::HashKind::Sha256)?;
                if ours && st.files[&name].sha256 == want && dir.join(&name).exists() {
                    continue;
                }
                if ours && !dir.join(&name).exists() {
                    // turned off by hand: it is required, so it comes back on
                    let _ = std::fs::remove_file(dir.join(format!("{name}.disabled")));
                }
                let rec = place(&dir, &staging, &name, &t.path)?;
                st.files.insert(name, Record { source: Managed::Glass, ..rec });
            }
            None if ours => notes.push(format!("沒有新的可信任液態玻璃 {key}，沿用目前的版本")),
            None => notes.push(format!("找不到可信任的液態玻璃 {key}（沒有簽章清單也沒有開發者釘選），這次不載入液態玻璃")),
        }
    }
    save_state(ctx.game, ctx.mc, &st)?;

    // ---- Ornithe stack (pinned sha1s)
    if ctx.loader == Loader::Ornithe {
        let store = ctx.game.ornithe_stack();
        let stack = ornithe_stack();
        let specs: Vec<net::FileSpec> =
            stack.iter().map(|(f, u, s)| net::FileSpec { url: u.clone(), dest: store.join(f), hash: Digest::sha1(s), size: None }).collect();
        net::ensure_files(ctx.cl, specs, false, 4, ctx.cancel, ctx.progress).await.context("Ornithe 模組下載失敗")?;
        let wanted: BTreeSet<String> = stack.iter().map(|(f, _, _)| f.clone()).collect();
        for (f, _, _) in &stack {
            let ours = st.files.get(f).is_some_and(|r| r.source == Managed::Stack);
            let present = dir.join(f).exists() || dir.join(format!("{f}.disabled")).exists();
            if present && (!ours || st.files.get(f).is_some_and(|r| util::hash_file(&dir.join(f), util::HashKind::Sha256).is_ok_and(|h| h == r.sha256))) {
                continue;
            }
            let rec = place(&dir, &staging, f, &store.join(f))?;
            st.files.insert(f.clone(), Record { source: Managed::Stack, ..rec });
        }
        // stack files of an older pin set: ours, so they go
        let stale: Vec<String> = st.files.iter().filter(|(n, r)| r.source == Managed::Stack && !wanted.contains(*n)).map(|(n, _)| n.clone()).collect();
        for n in stale {
            let _ = std::fs::remove_file(dir.join(&n));
            let _ = std::fs::remove_file(dir.join(format!("{n}.disabled")));
            st.files.remove(&n);
        }
        save_state(ctx.game, ctx.mc, &st)?;
    }

    if ctx.loader != Loader::Fabric {
        return Ok(notes);
    }

    // ---- what is installed, by mod id (enabled and disabled)
    let mut ids_on: BTreeSet<String> = BTreeSet::new();
    let mut ids_any: BTreeSet<String> = BTreeSet::new();
    let mut disabled_api: Option<String> = None;
    for (file, path) in jar_files(&dir) {
        let m = modmeta::read_jar(&path, false).unwrap_or_default();
        let on = split_name(&file).is_some_and(|(_, on)| on);
        for id in m.ids() {
            ids_any.insert(id.to_string());
            if on {
                ids_on.insert(id.to_string());
            } else if id == "fabric-api" || id == "fabric" {
                disabled_api = Some(file.clone());
            }
        }
    }

    // ---- the recommended set: missing ones only, never over the player's files
    if let Some(set) = &ctx.modset {
        for m in &set.mods {
            ctx.cancel.check()?;
            if ids_any.contains(&m.id) || (st.removed.contains(&m.id) && m.id != "fabric-api") {
                continue;
            }
            if dir.join(&m.file).exists() || dir.join(format!("{}.disabled", m.file)).exists() {
                continue;
            }
            // modset entries are checked when the set is read; one that is not a sha512 is left out
            let Some(want) = Digest::sha512(&m.sha512) else { continue };
            match download_into(ctx, &dir, &m.file, &m.url, want, Some(m.size)).await {
                Ok(rec) => {
                    let source = if m.id == "fabric-api" { Managed::FabricApi } else { Managed::Recommended };
                    st.files.insert(m.file.clone(), Record { source, id: Some(m.id.clone()), ..rec });
                    ids_on.insert(m.id.clone());
                    ids_any.insert(m.id.clone());
                    save_state(ctx.game, ctx.mc, &st)?;
                }
                Err(e) if net::is_cancelled(&e) => return Err(e),
                Err(e) => notes.push(format!("推薦模組 {} 安裝失敗：{e:#}", if m.name.is_empty() { &m.id } else { &m.name })),
            }
        }
    }

    // ---- Fabric API: required on Fabric
    if !ids_on.contains("fabric-api") && !ids_on.contains("fabric") {
        if let Some(file) = disabled_api {
            match set_enabled(ctx.game, ctx.mc, ctx.loader, &file, true) {
                Ok(_) => notes.push("Fabric API 是液態玻璃的必要模組，已重新啟用".into()),
                Err(e) => notes.push(format!("無法重新啟用 Fabric API：{e}")),
            }
        } else {
            match fabric_api_from_modrinth(ctx.cl, ctx.mc, ctx.cancel).await {
                Ok(Some((file, url, sha512, size))) => {
                    if dir.join(&file).exists() {
                        notes.push(format!("模組資料夾已有 {file}，但它不是可讀的 Fabric API"));
                    } else {
                        match download_into(ctx, &dir, &file, &url, sha512, Some(size)).await {
                            Ok(rec) => {
                                st.files.insert(file, Record { source: Managed::FabricApi, id: Some("fabric-api".into()), ..rec });
                                save_state(ctx.game, ctx.mc, &st)?;
                            }
                            Err(e) if net::is_cancelled(&e) => return Err(e),
                            Err(e) => notes.push(format!("Fabric API 下載失敗，液態玻璃可能無法顯示：{e:#}")),
                        }
                    }
                }
                Ok(None) => {} // no build for this version (1.13.2)
                Err(e) if net::is_cancelled(&e) => return Err(e),
                Err(e) => notes.push(format!("無法取得 Fabric API（{e:#}），液態玻璃可能無法顯示")),
            }
        }
    }
    // ---- Forge: libraries mods use without declaring them (MixinBooter, XaeroLib)
    if ctx.loader == Loader::Forge {
        for slug in super::forge_deps::missing(&dir) {
            match library_from_modrinth(ctx.cl, slug, ctx.mc, "forge", ctx.cancel).await {
                Ok(Some((file, url, sha512, size))) if !dir.join(&file).exists() => match download_into(ctx, &dir, &file, &url, sha512, Some(size)).await {
                    Ok(rec) => {
                        st.files.insert(file.clone(), Record { source: Managed::Recommended, id: Some(slug.into()), ..rec });
                        save_state(ctx.game, ctx.mc, &st)?;
                        notes.push(format!("已補上模組需要的 {slug}（{file}）"));
                    }
                    Err(e) if net::is_cancelled(&e) => return Err(e),
                    Err(e) => notes.push(format!("{slug} 下載失敗，需要它的模組可能無法載入：{e:#}")),
                },
                Ok(_) => {}
                Err(e) if net::is_cancelled(&e) => return Err(e),
                Err(e) => notes.push(format!("無法取得 {slug}（{e:#}），需要它的模組可能無法載入")),
            }
        }
    }
    let _ = std::fs::remove_dir(&staging);
    Ok(notes)
}

/// Every enabled jar's metadata (with nested jars), for the loader and Java checks.
pub fn enabled_metas(dir: &Path) -> Vec<(String, ModMeta)> {
    jar_files(dir)
        .into_iter()
        .filter(|(f, _)| split_name(f).is_some_and(|(_, on)| on))
        .filter_map(|(f, p)| modmeta::read_jar(&p, true).map(|m| (f, m)))
        .filter(|(_, m)| m.kind == JarKind::Fabric)
        .collect()
}

#[cfg(test)]
mod tests {
    use super::super::modmeta::fabric_jar;
    use super::super::{ModInfo, ModSource};
    use super::*;

    /// The mod list as the UI gets it, from what is on disk alone (no Modrinth identities).
    fn list(game: &Game, mc: &str, loader: Loader, cache: &mut MetaCache) -> Vec<ModInfo> {
        let st = load_state(game, mc);
        let hashes = super::super::modlib::Hashes::load(game, mc);
        let entries = super::super::modlib::scan(game, mc, &st, cache, &hashes);
        super::super::modlib::infos(mc, loader, &st, &entries, &super::super::modlib::Idents::default(), &super::super::modlib::Updates::load(game, mc)).0
    }

    #[test]
    fn modset_validation() {
        let good = r#"{"format":1,"mc":"26.3","mods":[{"id":"sodium","file":"sodium-fabric-0.9.3+mc26.3.jar","url":"https://cdn.modrinth.com/data/AANobbMI/versions/x/sodium.jar","sha512":"6c258fd152cc37d54d08e39a28bcf1e0bf663079f5c49dcd38d4065d9ec74b902de0c65f2bcea0525ed35e4a25da76b0f4c5e88255799e3abca3426d838f86d5","size":1}]}"#;
        assert!(parse_modset(good.as_bytes(), "26.3").is_some());
        assert!(parse_modset(good.as_bytes(), "26.2").is_none());
        assert!(parse_modset(good.replace("https://cdn.modrinth.com/", "https://evil.example/").as_bytes(), "26.3").is_none());
        assert!(parse_modset(good.replace("sodium-fabric-0.9.3+mc26.3.jar", "..\\\\x.jar").as_bytes(), "26.3").is_none());
        assert!(parse_modset(good.replace("6c258fd1", "").as_bytes(), "26.3").is_none());
        // the published set parses
        let published = std::fs::read(concat!(env!("CARGO_MANIFEST_DIR"), "/../glass-mods/modset-26.3.json")).unwrap();
        let set = parse_modset(&published, "26.3").expect("glass-mods/modset-26.3.json");
        assert!(set.mods.iter().any(|m| m.id == "fabric-api"));
    }

    #[test]
    fn migrate_list_toggle_and_reconcile() {
        let d = util::tmp_dir("mods");
        let game = Game::new(d.clone());
        let old = game.old_mods("26.3");
        std::fs::create_dir_all(&old).unwrap();
        fabric_jar(&old.join("fabric-api-0.168.0+26.3.jar"), r#"{"id":"fabric-api","name":"Fabric API","version":"0.168.0"}"#, &[]);
        fabric_jar(&old.join("sodium.jar.disabled"), r#"{"id":"sodium","name":"Sodium","version":"0.9.3"}"#, &[]);
        std::fs::write(old.join("notes.txt"), b"x").unwrap();
        std::fs::create_dir_all(old.join(".perf")).unwrap();

        assert_eq!(migrate(&game, "26.3").unwrap(), 2);
        assert_eq!(migrate(&game, "26.3").unwrap(), 0, "only once");
        assert!(old.join("fabric-api-0.168.0+26.3.jar").exists(), "originals stay");
        let mut cache = MetaCache::default();
        let mods = list(&game, "26.3", Loader::Fabric, &mut cache);
        assert_eq!(mods.len(), 2);
        let api = mods.iter().find(|m| m.name == "Fabric API").unwrap();
        assert!(api.required && api.enabled && api.source == ModSource::User);
        let sodium = mods.iter().find(|m| m.name == "Sodium").unwrap();
        assert!(!sodium.enabled && !sodium.required);

        // toggling
        assert!(set_enabled(&game, "26.3", Loader::Fabric, "fabric-api-0.168.0+26.3.jar", false).is_err(), "required");
        assert_eq!(set_enabled(&game, "26.3", Loader::Fabric, "sodium.jar.disabled", true).unwrap(), "sodium.jar");
        assert_eq!(set_enabled(&game, "26.3", Loader::Fabric, "sodium.jar", false).unwrap(), "sodium.jar.disabled");
        assert!(set_enabled(&game, "26.3", Loader::Fabric, "..\\x.jar", true).is_err());
        assert!(set_enabled(&game, "26.3", Loader::Fabric, "missing.jar", true).is_err());

        // records: a launcher file the player deletes is remembered; one they replace becomes theirs
        let dir = game.instance_mods("26.3");
        fabric_jar(&dir.join("ferritecore.jar"), r#"{"id":"ferritecore"}"#, &[]);
        fabric_jar(&dir.join("glass-26.3.jar"), r#"{"id":"s1mp1e"}"#, &[]);
        let mut st = load_state(&game, "26.3");
        for (f, src, id) in [("ferritecore.jar", Managed::Recommended, "ferritecore"), ("glass-26.3.jar", Managed::Glass, "s1mp1e")] {
            let p = dir.join(f);
            st.files.insert(
                f.into(),
                Record {
                    source: src,
                    sha256: util::hash_file(&p, util::HashKind::Sha256).unwrap(),
                    size: std::fs::metadata(&p).unwrap().len(),
                    mtime: mtime_of(&p),
                    id: Some(id.into()),
                    ..Default::default()
                },
            );
        }
        save_state(&game, "26.3", &st).unwrap();
        let mods = list(&game, "26.3", Loader::Fabric, &mut cache);
        let glass = &mods[0];
        assert!(glass.source == ModSource::Glass && glass.required, "glass first and required");
        assert!(set_enabled(&game, "26.3", Loader::Fabric, "glass-26.3.jar", false).is_err());
        std::fs::remove_file(dir.join("ferritecore.jar")).unwrap();
        std::thread::sleep(std::time::Duration::from_millis(1100));
        fabric_jar(&dir.join("glass-26.3.jar"), r#"{"id":"s1mp1e","version":"player-build"}"#, &[]);
        let mut st = load_state(&game, "26.3");
        assert!(reconcile(&dir, &mut st));
        assert!(st.removed.contains("ferritecore"));
        assert!(!st.files.contains_key("glass-26.3.jar"), "replaced by the player: theirs now");
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn ornithe_stack_is_pinned() {
        let s = ornithe_stack();
        assert_eq!(s.len(), 16);
        assert!(s.iter().all(|(f, u, h)| f.ends_with(".jar") && u.starts_with("https://") && Digest::sha1(h).is_some()));
    }
}
