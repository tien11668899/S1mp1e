//! The mods every Fabric profile gets by default: Fabric API (the glass client needs it),
//! Sodium, MaLiLib, Item Scroller and Entity Culling (plus Reese's Sodium Options on 26.2 / 26.3).
//!
//! They are fetched from Modrinth into the per-version folder the launcher already loads
//! (`.minecraft/s1mp1e-mods/<mc>/`, see `launch::pick_user_mods`), so they show up in the
//! launcher's mod list like any mod the player added and can be updated, disabled or
//! removed there.
//!
//! Rules:
//! - A mod that is already in the folder (any version, also a `.jar.disabled` one) is left
//!   alone — presence is decided by the `id` in the jar's `fabric.mod.json`, not by file name.
//! - Each mod is offered once per version: a `.s1mp1e-defaults` file in the folder lists what
//!   was offered, so a mod the player deleted stays deleted. Fabric API is the exception, it
//!   is restored whenever it is missing (without it the glass client renders nothing).
//! - This runs on every Fabric launch, so installs made by an earlier launcher (no marker
//!   yet) receive the default set on their next launch.
//! - Never fatal: offline, a version Modrinth has no build for, or a failed download keep
//!   whatever is installed; a failed mod is simply tried again next time.
//!
//! Sodium is pinned on the versions whose glass Video Settings page is written against a
//! specific Sodium options screen; everything else takes the newest release for the version.
//! On 26.2 / 26.3 that page is the glass restyle of Reese's Sodium Options, so those also get that
//! mod — with plain Sodium alone the Video Settings button would open Sodium's own unstyled
//! screen.
//!
//! **Recommended set** (推薦組合, 2026-12-04): when the repo publishes `glass-mods/modset-<mc>.json`
//! (scripts/make-modset.ps1: the exact mods and versions the glass jar was tested with), that list
//! replaces the built-in one for the version: every mod in it is installed at exactly that file, and
//! a copy of the same mod in another version is swapped for it (the old jar goes to
//! `s1mp1e-mods/.rollback/<mc>/`). A mod the player removed, disabled or locked in the launcher is
//! left alone. The list is cached next to the glass jars (ETag), so an offline launch still aligns.
//! Why: the launcher's 全部更新 once moved Sodium to a version the glass jar did not support and
//! every player who pressed it — and every friend who copied that set — crashed on world load.

use crate::download::{client, download_file};
use crate::install::{Emit, Progress};
use anyhow::{anyhow, Result};
use serde::Deserialize;
use std::collections::BTreeSet;
use std::io::Read;
use std::path::{Path, PathBuf};

struct DefaultMod {
    /// Modrinth project slug.
    slug: &'static str,
    /// `fabric.mod.json` ids that count as "this mod is installed".
    ids: &'static [&'static str],
    name: &'static str,
    /// Non-empty: only on these game versions.
    only: &'static [&'static str],
}

const MODS: [DefaultMod; 6] = [
    DefaultMod { slug: "fabric-api", ids: &["fabric-api", "fabric"], name: "Fabric API", only: &[] },
    DefaultMod { slug: "sodium", ids: &["sodium"], name: "Sodium", only: &[] },
    DefaultMod { slug: "reeses-sodium-options", ids: &["reeses-sodium-options"], name: "Reese's Sodium Options", only: &["26.2", "26.3"] },
    DefaultMod { slug: "malilib", ids: &["malilib"], name: "MaLiLib", only: &[] },
    DefaultMod { slug: "item-scroller", ids: &["itemscroller"], name: "Item Scroller", only: &[] },
    DefaultMod { slug: "entityculling", ids: &["entityculling"], name: "Entity Culling", only: &[] },
];

/// (slug, mc, Modrinth version_number). The glass restyle of Sodium's settings screen on
/// these versions targets this Sodium line's options GUI; newer Sodium replaced that GUI.
const PINS: [(&str, &str, &str); 10] = [
    ("sodium", "26.2", "mc26.2-0.9.1-fabric"),
    ("reeses-sodium-options", "26.2", "mc26.2-2.2.3+fabric"),
    ("sodium", "26.3", "mc26.3-0.9.2-fabric"),
    ("reeses-sodium-options", "26.3", "mc26.3-2.2.5+fabric"),
    ("sodium", "1.21.1", "mc1.21.1-0.6.13-fabric"),
    // 1.21 runs the 1.21.1 glass jar; this Sodium build lists both versions on Modrinth
    ("sodium", "1.21", "mc1.21.1-0.6.13-fabric"),
    // the 1.21.2-1.21.5 glass jars restyle the same 0.6 options screen as 1.21.1's (1.21.5 has only beta builds)
    ("sodium", "1.21.5", "mc1.21.5-0.6.13-fabric"),
    ("sodium", "1.21.4", "mc1.21.4-0.6.13-fabric"),
    ("sodium", "1.21.3", "mc1.21.3-0.6.13-fabric"),
    // 1.21.2 has no build of its own; the 1.21.3 one lists both versions on Modrinth
    ("sodium", "1.21.2", "mc1.21.3-0.6.13-fabric"),
];

const MARKER: &str = ".s1mp1e-defaults";
const MODRINTH: &str = "https://api.modrinth.com/v2";

#[derive(Deserialize)]
struct MrVersion {
    version_number: String,
    version_type: String,
    files: Vec<MrFile>,
}

#[derive(Deserialize)]
struct MrFile {
    url: String,
    filename: String,
    #[serde(default)]
    primary: bool,
    #[serde(default)]
    hashes: MrHashes,
}

#[derive(Deserialize, Default)]
struct MrHashes {
    #[serde(default)]
    sha1: Option<String>,
}

fn tick(emit: &Emit, message: String, done: u64, total: u64) {
    emit(Progress { phase: "mods".into(), message, done, total });
}

/// The `version` string of a Fabric mod jar's `fabric.mod.json`, or None.
pub(crate) fn fabric_mod_version(jar: &Path) -> Option<String> {
    let f = std::fs::File::open(jar).ok()?;
    let mut zip = zip::ZipArchive::new(f).ok()?;
    let mut entry = zip.by_name("fabric.mod.json").ok()?;
    let mut text = String::new();
    entry.read_to_string(&mut text).ok()?;
    serde_json::from_str::<serde_json::Value>(&text)
        .ok()?
        .get("version")
        .and_then(|v| v.as_str())
        .map(str::to_owned)
}

/// Compare two mod version strings the way people read them: dot/dash/plus separated parts, numeric parts as
/// numbers (so 0.16.10 > 0.16.9 and beta.10 > beta.9), a release above its own pre-release (1.0.0 > 1.0.0-beta.1).
pub fn compare_versions(a: &str, b: &str) -> std::cmp::Ordering {
    use std::cmp::Ordering;
    fn split(s: &str) -> (Vec<&str>, Vec<&str>) {
        let core_end = s.find(['-', '+']).unwrap_or(s.len());
        let core: Vec<&str> = s[..core_end].split('.').collect();
        let pre: Vec<&str> = if s[core_end..].starts_with('-') {
            let rest = &s[core_end + 1..];
            rest[..rest.find('+').unwrap_or(rest.len())].split(['.', '-']).collect()
        } else {
            Vec::new()
        };
        (core, pre)
    }
    fn cmp_parts(x: &[&str], y: &[&str]) -> Ordering {
        for i in 0..x.len().max(y.len()) {
            let (p, q) = (x.get(i).copied().unwrap_or("0"), y.get(i).copied().unwrap_or("0"));
            let o = match (p.parse::<u64>(), q.parse::<u64>()) {
                (Ok(m), Ok(n)) => m.cmp(&n),
                (Ok(_), Err(_)) => Ordering::Less,
                (Err(_), Ok(_)) => Ordering::Greater,
                _ => p.cmp(q),
            };
            if o != Ordering::Equal {
                return o;
            }
        }
        Ordering::Equal
    }
    let ((ca, pa), (cb, pb)) = (split(a), split(b));
    match cmp_parts(&ca, &cb) {
        Ordering::Equal => match (pa.is_empty(), pb.is_empty()) {
            (true, true) => Ordering::Equal,
            (true, false) => Ordering::Greater,
            (false, true) => Ordering::Less,
            _ => cmp_parts(&pa, &pb),
        },
        o => o,
    }
}

/// The `id` of a Fabric mod jar, or None when it is not one / unreadable.
pub(crate) fn fabric_mod_id(jar: &Path) -> Option<String> {
    let f = std::fs::File::open(jar).ok()?;
    let mut zip = zip::ZipArchive::new(f).ok()?;
    let mut entry = zip.by_name("fabric.mod.json").ok()?;
    let mut text = String::new();
    entry.read_to_string(&mut text).ok()?;
    if let Ok(v) = serde_json::from_str::<serde_json::Value>(&text) {
        return v.get("id").and_then(|i| i.as_str()).map(str::to_owned);
    }
    // Some mods ship a fabric.mod.json strict JSON rejects (raw newlines in the description):
    // take the first top-level-looking "id": "…" pair instead.
    let at = text.find("\"id\"")?;
    let rest = &text[at + 4..];
    let start = rest.find('"')? + 1;
    let end = rest[start..].find('"')? + start;
    Some(rest[start..end].to_owned())
}

/// Ids of every Fabric mod in `dir` (enabled or `.disabled`).
fn installed_ids(dir: &Path) -> BTreeSet<String> {
    let mut out = BTreeSet::new();
    if let Ok(rd) = std::fs::read_dir(dir) {
        for e in rd.flatten() {
            let p = e.path();
            let name = p.file_name().and_then(|n| n.to_str()).unwrap_or("").to_ascii_lowercase();
            // Only real jars and the player's disabled ones: a leftover `.jar.part` / `.jar.s1part` from an interrupted
            // download must not count as "installed", or a missing Fabric API would never be restored.
            if name.ends_with(".jar") || name.ends_with(".jar.disabled") {
                if let Some(id) = fabric_mod_id(&p) {
                    out.insert(id);
                }
            }
        }
    }
    out
}

fn read_marker(dir: &Path) -> BTreeSet<String> {
    std::fs::read_to_string(dir.join(MARKER))
        .map(|s| s.lines().map(|l| l.trim().to_owned()).filter(|l| !l.is_empty()).collect())
        .unwrap_or_default()
}

fn write_marker(dir: &Path, offered: &BTreeSet<String>) {
    let body: String = offered.iter().map(|s| format!("{s}\n")).collect();
    let _ = std::fs::write(dir.join(MARKER), body);
}

/// The file to install for `m` on `mc`: Ok(None) = Modrinth has no Fabric build for it.
async fn resolve(cl: &reqwest::Client, m: &DefaultMod, mc: &str) -> Result<Option<MrFile>> {
    let url = format!("{MODRINTH}/project/{}/version", m.slug);
    let versions: Vec<MrVersion> = cl
        .get(&url)
        .query(&[("game_versions", format!("[\"{mc}\"]")), ("loaders", "[\"fabric\"]".to_owned())])
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?;
    let pin = PINS.iter().find(|(slug, v, _)| *slug == m.slug && *v == mc).map(|(_, _, n)| *n);
    let chosen = pin
        .and_then(|n| versions.iter().position(|v| v.version_number == n))
        .or_else(|| versions.iter().position(|v| v.version_type == "release"))
        .or(if versions.is_empty() { None } else { Some(0) });
    let Some(i) = chosen else { return Ok(None) };
    let mut files = versions.into_iter().nth(i).map(|v| v.files).unwrap_or_default();
    if files.is_empty() {
        return Ok(None);
    }
    let at = files.iter().position(|f| f.primary).unwrap_or(0);
    Ok(Some(files.swap_remove(at)))
}

/// Make sure the default Fabric mods are in `.minecraft/s1mp1e-mods/<mc>/`. See the module doc.
pub async fn ensure_default_mods(root: &PathBuf, mc: &str, emit: &Emit) -> Result<()> {
    if let Some(set) = load_modset(root, mc).await {
        return ensure_modset(root, mc, &set, emit).await;
    }
    let dir = root.join("s1mp1e-mods").join(mc);
    let present = installed_ids(&dir);
    let mut offered = read_marker(&dir);
    let set: Vec<&DefaultMod> = MODS.iter().filter(|m| m.only.is_empty() || m.only.contains(&mc)).collect();
    let wanted: Vec<&DefaultMod> = set
        .iter()
        .copied()
        .filter(|m| !m.ids.iter().any(|id| present.contains(*id)))
        .filter(|m| m.slug == "fabric-api" || !offered.contains(m.slug))
        .collect();
    if wanted.is_empty() {
        // everything is here (or was declined): remember that the set was offered
        if set.iter().any(|m| !offered.contains(m.slug)) && dir.exists() {
            offered.extend(set.iter().map(|m| m.slug.to_owned()));
            write_marker(&dir, &offered);
        }
        return Ok(());
    }

    let cl = client();
    let total = wanted.len() as u64;
    let mut dirty = false;
    for (n, m) in wanted.iter().enumerate() {
        tick(emit, format!("準備預設模組 {}", m.name), n as u64, total);
        match install_one(&cl, m, mc, &dir).await {
            Ok(_) => {
                offered.insert(m.slug.to_owned());
                dirty = true;
            }
            Err(_) => {} // offline / download failed: try again on the next launch
        }
    }
    // mods that were already present count as offered too, so deleting one later sticks
    for m in set.iter() {
        if m.ids.iter().any(|id| present.contains(*id)) && offered.insert(m.slug.to_owned()) {
            dirty = true;
        }
    }
    if dirty {
        let _ = std::fs::create_dir_all(&dir);
        write_marker(&dir, &offered);
    }
    tick(emit, "預設模組就緒".into(), total, total);
    Ok(())
}

/// Liquid glass's prerequisite on its own: from 1.17 the glass shaders are resources that only Fabric API's
/// resource loader registers, so a glass launch without Fabric API silently renders no glass. Called when the
/// default mod set is switched off; Modrinth having no build for this version (1.13.2) is a quiet no-op.
pub async fn ensure_fabric_api(root: &PathBuf, mc: &str, emit: &Emit) -> Result<()> {
    let dir = root.join("s1mp1e-mods").join(mc);
    let present = installed_ids(&dir);
    let Some(api) = MODS.iter().find(|m| m.slug == "fabric-api") else { return Ok(()) };
    if api.ids.iter().any(|id| present.contains(*id)) {
        return Ok(());
    }
    tick(emit, "準備液態玻璃前置 Fabric API".into(), 0, 1);
    let _ = install_one(&client(), api, mc, &dir).await; // offline / failed: try again on the next launch
    tick(emit, "液態玻璃前置就緒".into(), 1, 1);
    Ok(())
}

/// Ok(true) = downloaded, Ok(false) = no build for this version (still counts as offered).
async fn install_one(cl: &reqwest::Client, m: &DefaultMod, mc: &str, dir: &Path) -> Result<bool> {
    let Some(file) = resolve(cl, m, mc).await? else { return Ok(false) };
    // The name comes from the network: keep it a plain file name, and only take Modrinth's CDN.
    let name = Path::new(&file.filename)
        .file_name()
        .and_then(|n| n.to_str())
        .filter(|n| n.to_ascii_lowercase().ends_with(".jar"))
        .ok_or_else(|| anyhow!("unexpected file name for {}", m.slug))?
        .to_owned();
    if !file.url.starts_with("https://cdn.modrinth.com/") {
        return Err(anyhow!("unexpected download host for {}", m.slug));
    }
    download_file(cl, &file.url, &dir.join(&name), file.hashes.sha1.as_deref(), |_| {}).await?;
    Ok(true)
}

// ---------------------------------------------------------------- recommended set (推薦組合)

/// Where the published recommended sets live: next to the glass jars (see `install::ensure_glass`).
const MODSET_BASE_URL: &str = "https://raw.githubusercontent.com/tien11668899/S1mp1e/main/glass-mods";

/// `glass-mods/modset-<mc>.json`, written by scripts/make-modset.ps1.
#[derive(Deserialize, Clone, Debug)]
pub struct ModSet {
    pub format: u32,
    pub mc: String,
    #[serde(default)]
    pub mods: Vec<ModSetMod>,
}

#[derive(Deserialize, Clone, Debug)]
pub struct ModSetMod {
    /// `fabric.mod.json` id: "this mod is installed", whatever the file is called.
    pub id: String,
    #[serde(default)]
    pub name: String,
    /// Modrinth slug: the key in the `.s1mp1e-defaults` marker (the same keys the built-in list uses).
    pub slug: String,
    #[serde(default)]
    pub version_number: String,
    pub file: String,
    pub url: String,
    pub sha1: String,
    #[serde(default)]
    pub size: u64,
}

fn modset_cache(root: &Path, mc: &str) -> PathBuf {
    root.join("s1mp1e-mods").join(format!("modset-{mc}.json"))
}

/// A plain `*.jar` file name, no folders: the name comes from the network.
fn plain_jar_name(name: &str) -> bool {
    !name.is_empty()
        && Path::new(name).file_name().and_then(|n| n.to_str()) == Some(name)
        && name.to_ascii_lowercase().ends_with(".jar")
}

/// The set, if it is one for `mc` that only points at Modrinth's CDN with a sha1 to check every file against.
fn parse_modset(bytes: &[u8], mc: &str) -> Option<ModSet> {
    let set: ModSet = serde_json::from_slice(bytes).ok()?;
    let sane = set.format == 1
        && set.mc == mc
        && !set.mods.is_empty()
        && set.mods.iter().all(|m| {
            !m.id.is_empty()
                && !m.slug.is_empty()
                && m.url.starts_with("https://cdn.modrinth.com/")
                && m.sha1.len() == 40
                && m.sha1.chars().all(|c| c.is_ascii_hexdigit())
                && plain_jar_name(&m.file)
        });
    if sane { Some(set) } else { None }
}

/// The recommended set for `mc`: refreshed from the repo (ETag, one tiny 304 when unchanged) and cached as
/// `s1mp1e-mods/modset-<mc>.json` (the launcher UI reads the same file); offline or on a server error the cached copy
/// is used. None when the repo has no set for this version (a 404 also drops a cached one) — the built-in list applies.
/// `S1MP1E_MODSET_DIR` (testing): read `modset-<mc>.json` from that folder instead of the repo.
pub async fn load_modset(root: &Path, mc: &str) -> Option<ModSet> {
    if let Ok(dir) = std::env::var("S1MP1E_MODSET_DIR") {
        if !dir.is_empty() {
            let bytes = std::fs::read(Path::new(&dir).join(format!("modset-{mc}.json"))).ok()?;
            return parse_modset(&bytes, mc);
        }
    }
    let cache = modset_cache(root, mc);
    let etag_path = cache.with_extension("json.etag");
    let known = if cache.exists() {
        std::fs::read_to_string(&etag_path).ok().map(|s| s.trim().to_owned()).filter(|s| !s.is_empty())
    } else {
        None
    };
    let cl = client();
    let mut req = cl.get(format!("{MODSET_BASE_URL}/modset-{mc}.json"));
    if let Some(tag) = &known {
        req = req.header(reqwest::header::IF_NONE_MATCH, tag.as_str());
    }
    match req.send().await {
        Ok(r) if r.status() == reqwest::StatusCode::NOT_FOUND => {
            let _ = std::fs::remove_file(&cache);
            let _ = std::fs::remove_file(&etag_path);
            return None;
        }
        Ok(r) if r.status().is_success() => {
            let etag = r.headers().get(reqwest::header::ETAG).and_then(|v| v.to_str().ok()).map(str::to_owned);
            if let Ok(body) = r.bytes().await {
                if let Some(set) = parse_modset(&body, mc) {
                    if let Some(p) = cache.parent() {
                        let _ = std::fs::create_dir_all(p);
                    }
                    let tmp = cache.with_extension("json.part");
                    if std::fs::write(&tmp, &body).is_ok() && std::fs::rename(&tmp, &cache).is_ok() {
                        match etag {
                            Some(t) => {
                                let _ = std::fs::write(&etag_path, t);
                            }
                            None => {
                                let _ = std::fs::remove_file(&etag_path);
                            }
                        }
                    } else {
                        let _ = std::fs::remove_file(&tmp);
                    }
                    return Some(set);
                }
            }
        }
        _ => {} // 304, offline or a server error: the cached copy
    }
    parse_modset(&std::fs::read(&cache).ok()?, mc)
}

/// A mod jar in the version folder (enabled or `.jar.disabled`).
struct Jar {
    path: PathBuf,
    id: Option<String>,
    disabled: bool,
}

fn scan_jars(dir: &Path) -> Vec<Jar> {
    let mut out = Vec::new();
    if let Ok(rd) = std::fs::read_dir(dir) {
        for e in rd.flatten() {
            let p = e.path();
            let name = p.file_name().and_then(|n| n.to_str()).unwrap_or("").to_ascii_lowercase();
            let disabled = name.ends_with(".jar.disabled");
            if (name.ends_with(".jar") || disabled) && p.is_file() {
                out.push(Jar { id: fabric_mod_id(&p), path: p, disabled });
            }
        }
    }
    out
}

/// File names (lower case) the player locked in the launcher's mod list (`s1mp1e-mods/.s1mp1e-index.json`).
fn locked_files(root: &Path, mc: &str) -> BTreeSet<String> {
    let mut out = BTreeSet::new();
    let Ok(text) = std::fs::read_to_string(root.join("s1mp1e-mods").join(".s1mp1e-index.json")) else { return out };
    let Ok(v) = serde_json::from_str::<serde_json::Value>(&text) else { return out };
    for r in v.get("records").and_then(|r| r.as_array()).into_iter().flatten() {
        if r.get("mc").and_then(|m| m.as_str()) == Some(mc) && r.get("locked").and_then(|l| l.as_bool()) == Some(true) {
            if let Some(f) = r.get("file").and_then(|f| f.as_str()) {
                out.insert(f.to_ascii_lowercase());
            }
        }
    }
    out
}

/// Is `jar` exactly the file the set asks for? Same size and (same name, or the same sha1 under another name).
fn is_set_file(jar: &Path, m: &ModSetMod) -> bool {
    let size = std::fs::metadata(jar).map(|md| md.len()).unwrap_or(0);
    if m.size != 0 && size != m.size {
        return false;
    }
    let same_name = jar.file_name().and_then(|n| n.to_str()).map(|n| n == m.file).unwrap_or(false);
    (same_name && m.size != 0)
        || crate::download::file_sha1(jar).map(|h| h.eq_ignore_ascii_case(&m.sha1)).unwrap_or(false)
}

/// Move a replaced jar into `s1mp1e-mods/.rollback/<mc>/` (where the launcher keeps previous versions).
fn move_to_rollback(root: &Path, mc: &str, jar: &Path) -> bool {
    let dir = root.join("s1mp1e-mods").join(".rollback").join(mc);
    let Some(name) = jar.file_name() else { return false };
    if std::fs::create_dir_all(&dir).is_err() {
        return false;
    }
    let dest = dir.join(name);
    let _ = std::fs::remove_file(&dest);
    std::fs::rename(jar, &dest).is_ok()
}

/// Install and align the recommended set (see the module doc). Never fatal: a download that fails keeps what is
/// installed and is tried again on the next launch.
async fn ensure_modset(root: &Path, mc: &str, set: &ModSet, emit: &Emit) -> Result<()> {
    let dir = root.join("s1mp1e-mods").join(mc);
    let jars = scan_jars(&dir);
    let locked = locked_files(root, mc);
    let mut offered = read_marker(&dir);
    let mut dirty = false;
    // (mod, other copies of it to move aside once the set's file is in place)
    let mut todo: Vec<(&ModSetMod, Vec<PathBuf>)> = Vec::new();
    for m in &set.mods {
        let mine: Vec<&Jar> = jars.iter().filter(|j| j.id.as_deref() == Some(m.id.as_str())).collect();
        if mine.is_empty() {
            // removed by the player after it was offered: stays removed (Fabric API always returns, glass needs it)
            if offered.contains(&m.slug) && m.id != "fabric-api" {
                continue;
            }
            todo.push((m, Vec::new()));
            continue;
        }
        if offered.insert(m.slug.clone()) {
            dirty = true;
        }
        // disabled or locked by the player: their choice
        let is_locked = |j: &&Jar| {
            j.path.file_name().and_then(|n| n.to_str()).map(|n| locked.contains(&n.to_ascii_lowercase())).unwrap_or(false)
        };
        if mine.iter().any(|j| j.disabled) || mine.iter().any(is_locked) {
            continue;
        }
        let exact: Vec<&PathBuf> = mine.iter().filter(|j| is_set_file(&j.path, m)).map(|j| &j.path).collect();
        let others: Vec<PathBuf> = mine.iter().filter(|j| !exact.contains(&&j.path)).map(|j| j.path.clone()).collect();
        if !exact.is_empty() {
            // the right file is here; another version of the same mod next to it would win the launch-time dedupe
            for o in &others {
                let _ = move_to_rollback(root, mc, o);
            }
            continue;
        }
        todo.push((m, others));
    }
    if todo.is_empty() {
        if dirty && dir.exists() {
            write_marker(&dir, &offered);
        }
        return Ok(());
    }

    let cl = client();
    let total = todo.len() as u64;
    for (n, (m, olds)) in todo.iter().enumerate() {
        let label = if m.name.is_empty() { m.slug.as_str() } else { m.name.as_str() };
        tick(emit, format!("準備推薦模組 {label}"), n as u64, total);
        let dest = dir.join(&m.file);
        // an old copy under the very same file name is overwritten by the download: keep it as the previous version
        if olds.iter().any(|o| o == &dest) {
            let rb = root.join("s1mp1e-mods").join(".rollback").join(mc);
            let _ = std::fs::create_dir_all(&rb);
            let _ = std::fs::copy(&dest, rb.join(&m.file));
        }
        if download_file(&cl, &m.url, &dest, Some(&m.sha1), |_| {}).await.is_ok() {
            for o in olds.iter().filter(|o| *o != &dest) {
                let _ = move_to_rollback(root, mc, o);
            }
            offered.insert(m.slug.clone());
            dirty = true;
        }
    }
    if dirty {
        let _ = std::fs::create_dir_all(&dir);
        write_marker(&dir, &offered);
    }
    tick(emit, "推薦模組就緒".into(), total, total);
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn quiet() -> Emit {
        std::sync::Arc::new(|_| {})
    }

    fn jars(dir: &Path) -> Vec<String> {
        let mut v: Vec<String> = std::fs::read_dir(dir)
            .map(|rd| rd.flatten().map(|e| e.file_name().to_string_lossy().into_owned()).collect())
            .unwrap_or_default();
        v.retain(|n| n.ends_with(".jar"));
        v.sort();
        v
    }

    /// A minimal Fabric mod jar with the given id and version.
    fn fake_jar(path: &Path, id: &str, version: &str) {
        use std::io::Write;
        let f = std::fs::File::create(path).unwrap();
        let mut z = zip::ZipWriter::new(f);
        z.start_file("fabric.mod.json", zip::write::SimpleFileOptions::default()).unwrap();
        write!(z, r#"{{"schemaVersion":1,"id":"{id}","version":"{version}"}}"#).unwrap();
        z.finish().unwrap();
    }

    const TEST_SET: &str = r#"{"format":1,"mc":"26.3","loader":"fabric","mods":[
        {"id":"ferritecore","name":"FerriteCore","slug":"ferrite-core","version_number":"9.0.0-fabric","file":"ferritecore-9.0.0-fabric.jar","url":"https://cdn.modrinth.com/data/uXXizFIs/versions/d5ddUdiB/ferritecore-9.0.0-fabric.jar","sha1":"eac76ff0f3753422c61b2c44487d0d195d88d4bc","size":72677},
        {"id":"placeholder-api","name":"Placeholder API","slug":"placeholder-api","version_number":"3.2.0+26.3","file":"placeholder-api-3.2.0+26.3.jar","url":"https://cdn.modrinth.com/data/eXts2L7r/versions/lXytLqWj/placeholder-api-3.2.0%2B26.3.jar","sha1":"4c455faa6333dbaef72cedbb91fe4a2a03176741","size":254959}]}"#;

    #[test]
    fn modset_rejects_what_it_must_not_download() {
        assert!(parse_modset(TEST_SET.as_bytes(), "26.3").is_some());
        assert!(parse_modset(TEST_SET.as_bytes(), "26.2").is_none(), "a set for another version");
        let evil_host = TEST_SET.replace("https://cdn.modrinth.com/data/uXXizFIs", "https://example.com/x");
        assert!(parse_modset(evil_host.as_bytes(), "26.3").is_none(), "only Modrinth's CDN");
        let evil_name = TEST_SET.replace("\"file\":\"ferritecore-9.0.0-fabric.jar\"", "\"file\":\"..\\\\..\\\\x.jar\"");
        assert!(parse_modset(evil_name.as_bytes(), "26.3").is_none(), "only a plain file name");
        let no_hash = TEST_SET.replace("eac76ff0f3753422c61b2c44487d0d195d88d4bc", "");
        assert!(parse_modset(no_hash.as_bytes(), "26.3").is_none(), "every file needs its sha1");
    }

    /// Network test (about 330 KB from Modrinth's CDN): the recommended set installs, aligns other versions of its mods,
    /// and leaves the player's removals, disabled and locked mods alone.
    #[tokio::test]
    async fn recommended_set_installs_aligns_and_respects_choices() {
        let root = std::env::temp_dir().join(format!("s1mp1e-modset-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&root);
        let dir = root.join("s1mp1e-mods").join("26.3");
        let rollback = root.join("s1mp1e-mods").join(".rollback").join("26.3");
        let set = parse_modset(TEST_SET.as_bytes(), "26.3").unwrap();
        std::fs::create_dir_all(&dir).unwrap();

        // 1) an older FerriteCore and a mod outside the set: FerriteCore is swapped (old one kept for rollback),
        //    Placeholder API arrives, the extra mod stays
        fake_jar(&dir.join("ferritecore-8.0.0-fabric.jar"), "ferritecore", "8.0.0");
        fake_jar(&dir.join("my-own-mod.jar"), "myownmod", "1.0");
        ensure_modset(&root, "26.3", &set, &quiet()).await.unwrap();
        assert_eq!(jars(&dir), vec!["ferritecore-9.0.0-fabric.jar", "my-own-mod.jar", "placeholder-api-3.2.0+26.3.jar"]);
        assert!(rollback.join("ferritecore-8.0.0-fabric.jar").exists(), "the replaced jar is kept as the previous version");
        for m in &set.mods {
            assert!(is_set_file(&dir.join(&m.file), m), "{} must be exactly the set's file", m.file);
        }

        // 2) again: nothing changes
        ensure_modset(&root, "26.3", &set, &quiet()).await.unwrap();
        assert_eq!(jars(&dir).len(), 3);

        // 3) the player deletes Placeholder API: it stays deleted
        std::fs::remove_file(dir.join("placeholder-api-3.2.0+26.3.jar")).unwrap();
        ensure_modset(&root, "26.3", &set, &quiet()).await.unwrap();
        assert!(!jars(&dir).iter().any(|n| n.contains("placeholder")), "a removed mod must not come back");

        // 4) a FerriteCore the player locked in the launcher is not replaced
        std::fs::remove_file(dir.join("ferritecore-9.0.0-fabric.jar")).unwrap();
        fake_jar(&dir.join("ferritecore-7.0.0-fabric.jar"), "ferritecore", "7.0.0");
        std::fs::write(
            root.join("s1mp1e-mods").join(".s1mp1e-index.json"),
            r#"{"records":[{"mc":"26.3","file":"ferritecore-7.0.0-fabric.jar","locked":true}]}"#,
        )
        .unwrap();
        ensure_modset(&root, "26.3", &set, &quiet()).await.unwrap();
        assert!(jars(&dir).contains(&"ferritecore-7.0.0-fabric.jar".to_owned()), "a locked version stays");
        assert!(!jars(&dir).contains(&"ferritecore-9.0.0-fabric.jar".to_owned()));

        // 5) unlocked but disabled: still the player's choice
        std::fs::remove_file(root.join("s1mp1e-mods").join(".s1mp1e-index.json")).unwrap();
        std::fs::rename(dir.join("ferritecore-7.0.0-fabric.jar"), dir.join("ferritecore-7.0.0-fabric.jar.disabled")).unwrap();
        ensure_modset(&root, "26.3", &set, &quiet()).await.unwrap();
        assert!(dir.join("ferritecore-7.0.0-fabric.jar.disabled").exists());
        assert!(!jars(&dir).iter().any(|n| n.contains("ferritecore")), "a disabled mod is not re-enabled or replaced");

        let _ = std::fs::remove_dir_all(&root);
    }

    /// Network test: glass's prerequisite alone (default set off) — only Fabric API, once; no build = quiet no-op.
    #[tokio::test]
    async fn fabric_api_alone_for_glass() {
        let root = std::env::temp_dir().join(format!("s1mp1e-glassapi-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&root);
        let dir = root.join("s1mp1e-mods").join("26.3");
        ensure_fabric_api(&root, "26.3", &quiet()).await.unwrap();
        let first = jars(&dir);
        assert_eq!(first.len(), 1, "exactly Fabric API: {first:?}");
        assert!(first[0].contains("fabric-api"), "{first:?}");
        ensure_fabric_api(&root, "26.3", &quiet()).await.unwrap();
        assert_eq!(jars(&dir), first, "second call must not download again");
        ensure_fabric_api(&root, "1.13.2", &quiet()).await.unwrap();
        assert!(jars(&root.join("s1mp1e-mods").join("1.13.2")).is_empty());
        let _ = std::fs::remove_dir_all(&root);
    }

    /// Network test against Modrinth (about 6 MB).
    #[tokio::test]
    async fn default_set_is_installed_once_and_respects_removal() {
        let root = std::env::temp_dir().join(format!("s1mp1e-defmods-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&root);
        let dir = root.join("s1mp1e-mods").join("1.21.1");

        // 1) a profile with no mods: all five arrive, Sodium is the pinned line
        ensure_default_mods(&root, "1.21.1", &quiet()).await.unwrap();
        let ids = installed_ids(&dir);
        for id in ["fabric-api", "sodium", "malilib", "itemscroller", "entityculling"] {
            assert!(ids.contains(id), "{id} should be installed, have {ids:?}");
        }
        let first = jars(&dir);
        assert_eq!(first.len(), 5, "{first:?}");
        assert!(first.iter().any(|n| n.contains("sodium") && n.contains("0.6.13")), "{first:?}");

        // 2) again: nothing changes
        ensure_default_mods(&root, "1.21.1", &quiet()).await.unwrap();
        assert_eq!(jars(&dir), first);

        // 3) the player removes Sodium and Fabric API: Sodium stays gone, Fabric API returns
        for n in &first {
            if n.contains("sodium") || n.contains("fabric-api") {
                std::fs::remove_file(dir.join(n)).unwrap();
            }
        }
        ensure_default_mods(&root, "1.21.1", &quiet()).await.unwrap();
        let ids = installed_ids(&dir);
        assert!(!ids.contains("sodium"), "a removed mod must not come back");
        assert!(ids.contains("fabric-api"), "Fabric API must be restored");

        // 4) a mod that is present under another file name / version is not duplicated
        let other = root.join("s1mp1e-mods").join("1.20.1");
        std::fs::create_dir_all(&other).unwrap();
        let api = jars(&dir).into_iter().find(|n| n.contains("fabric-api")).unwrap();
        std::fs::copy(dir.join(&api), other.join("my own api.jar")).unwrap();
        ensure_default_mods(&root, "1.20.1", &quiet()).await.unwrap();
        let apis = jars(&other).into_iter().filter(|n| fabric_mod_id(&other.join(n)).as_deref() == Some("fabric-api")).count();
        assert_eq!(apis, 1, "an existing Fabric API must not be duplicated");

        // 5) 26.2 also gets Reese's Sodium Options, next to the pinned Sodium
        let d262 = root.join("s1mp1e-mods").join("26.2");
        ensure_default_mods(&root, "26.2", &quiet()).await.unwrap();
        let ids = installed_ids(&d262);
        assert!(ids.contains("reeses-sodium-options") && ids.contains("sodium"), "{ids:?}");
        assert!(jars(&d262).iter().any(|n| n.contains("sodium-fabric-0.9.1")), "{:?}", jars(&d262));
        assert!(!jars(&d262).iter().any(|n| n.contains("-dev")), "the dev jar must not be taken");

        // 6) a version Modrinth has nothing for is not an error
        ensure_default_mods(&root, "1.13.2", &quiet()).await.unwrap();

        let _ = std::fs::remove_dir_all(&root);
    }
}
