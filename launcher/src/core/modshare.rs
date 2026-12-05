//! Moving sets of mods around: `.mrpack` export and import (Modrinth's format), share codes (Modrinth project and
//! version ids in one line of text — no server), and what a dropped file is.
//!
//! Rules (audit-01 §8, "匯入 / 匯出"):
//! - export only what loads and is enabled, with sha1 + sha512 + size + env; files Modrinth does not know go in
//!   `overrides/`; the S1mp1e in-game settings only in the "整套" variant;
//! - import: every download needs a sha512 and an https host from the format's list, every path is checked (no zip
//!   slip, only `mods/` jars and `resourcepacks/` / `shaderpacks/` zips), server-only files are skipped, and the plan
//!   is shown before anything changes; a locked mod is never replaced.

use super::modlib::{Hashes, Idents};
use super::modmeta;
use super::modops::{Add, Plan, Source};
use super::modrinth;
use super::mods::{self, Managed, MetaCache, Record, State};
use super::net::Cancel;
use super::paths::Game;
use super::util::{self, Digest};
use super::Loader;
use anyhow::{anyhow, bail, Context, Result};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::io::{Read, Write};
use std::path::{Path, PathBuf};

/// Hosts the `.mrpack` format allows downloads from.
pub const PACK_HOSTS: &[&str] = &["cdn.modrinth.com", "github.com", "raw.githubusercontent.com", "gitlab.com"];

/// An https URL on one of the pack hosts (exact host, no user info, no `..`).
pub fn pack_url_ok(url: &str) -> bool {
    let Some(rest) = url.strip_prefix("https://") else { return false };
    let host = rest.split(['/', '?', '#']).next().unwrap_or("");
    !url.contains("..") && !host.contains('@') && !host.contains(':') && PACK_HOSTS.contains(&host)
}

#[derive(Serialize, Deserialize, Clone, Debug, Default, PartialEq)]
pub struct Env {
    #[serde(default)]
    pub client: String,
    #[serde(default)]
    pub server: String,
}

#[derive(Serialize, Deserialize, Clone, Debug, Default, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct PackFile {
    pub path: String,
    #[serde(default)]
    pub hashes: BTreeMap<String, String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub env: Option<Env>,
    #[serde(default)]
    pub downloads: Vec<String>,
    #[serde(default)]
    pub file_size: u64,
}

#[derive(Serialize, Deserialize, Clone, Debug, Default, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct Index {
    pub format_version: u32,
    pub game: String,
    #[serde(default)]
    pub version_id: String,
    #[serde(default)]
    pub name: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub summary: Option<String>,
    #[serde(default)]
    pub files: Vec<PackFile>,
    #[serde(default)]
    pub dependencies: BTreeMap<String, String>,
}

/// Where a pack path may go: (folder, file name).
fn split_target(path: &str) -> Option<(&'static str, String)> {
    let p = path.replace('\\', "/");
    let (dir, name) = p.rsplit_once('/')?;
    let folder = match dir {
        "mods" => "mods",
        "resourcepacks" => "resourcepacks",
        "shaderpacks" => "shaderpacks",
        _ => return None,
    };
    let lower = name.to_ascii_lowercase();
    let ext_ok = if folder == "mods" { lower.ends_with(".jar") } else { lower.ends_with(".zip") };
    (ext_ok && util::plain_file_name(name)).then(|| (folder, name.to_string()))
}

// ---------------------------------------------------------------------------------------------------- export

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Exported {
    pub path: PathBuf,
    pub linked: usize,
    pub packed: usize,
    pub packs: usize,
    pub settings: bool,
}

/// The loader entry of `dependencies` for this version (None when the format has no name for it: Ornithe).
fn loader_dep(game: &Game, mc: &str, loader: Loader) -> Option<(String, String)> {
    match loader {
        Loader::Fabric => super::install::installed_fabric(game, mc).into_iter().next().map(|(lv, _)| ("fabric-loader".into(), lv)),
        Loader::Forge => super::install::installed_forge(game, mc).and_then(|id| id.split("-forge-").nth(1).map(|v| ("forge".into(), v.to_string()))),
        Loader::Ornithe => None,
    }
}

/// A pack's loader (its `dependencies` key) that is not the one this version runs on: its name, for the warning.
/// Fabric packs fit Fabric and Ornithe (Ornithe runs Fabric Loader); Quilt mods need Quilt, so they do not.
pub fn foreign_loader(pack: Option<&str>, loader: Loader) -> Option<&'static str> {
    let (name, fits) = match pack? {
        "fabric-loader" => ("Fabric", matches!(loader, Loader::Fabric | Loader::Ornithe)),
        "forge" => ("Forge", loader == Loader::Forge),
        "quilt-loader" => ("Quilt", false),
        "neoforge" => ("NeoForge", false),
        _ => return None,
    };
    (!fits).then_some(name)
}

/// Resource packs a version's options.txt turns on that are single files in the shared folder.
pub fn enabled_resource_packs(game: &Game, mc: &str) -> Vec<PathBuf> {
    let opts = game.instance(mc).join("options.txt");
    let Ok(text) = std::fs::read_to_string(&opts) else { return Vec::new() };
    let Some(line) = text.lines().find(|l| l.starts_with("resourcePacks:")) else { return Vec::new() };
    let list: Vec<String> = serde_json::from_str(line.trim_start_matches("resourcePacks:")).unwrap_or_default();
    list.iter()
        .filter_map(|e| e.strip_prefix("file/"))
        .filter(|n| util::plain_file_name(n))
        .map(|n| game.root.join("resourcepacks").join(n))
        .filter(|p| p.is_file())
        .collect()
}

/// The S1mp1e in-game settings shared by every version (`<game>\s1mp1e-mods\modules.json`).
pub fn settings_file(game: &Game) -> PathBuf {
    game.root.join("s1mp1e-mods").join("modules.json")
}

/// Write `<dest>` as a `.mrpack` of `mc`'s mods that load (`full`: also the enabled resource packs and the S1mp1e
/// settings). Files Modrinth knows are linked; offline, or for unknown files, they are packed in.
#[allow(clippy::too_many_arguments)]
pub async fn export(
    game: &Game,
    mc: &str,
    loader: Loader,
    idents: &Idents,
    full: bool,
    dest: &Path,
    cl: &reqwest::Client,
    cancel: &Cancel,
) -> Result<Exported> {
    let st = mods::load_state(game, mc);
    let mut hashes = Hashes::load(game, mc);
    hashes.fill(&game.instance_mods(mc));
    let mut cache = MetaCache::default();
    let entries = super::modlib::scan(game, mc, &st, &mut cache, &hashes);
    let jars: Vec<super::modcheck::Jar> = entries.iter().map(|e| e.jar.clone()).collect();
    let an = super::modcheck::analyze(&jars, mc, loader);
    // what goes in: loading jars, not the launcher's glass / Ornithe stack (S1mp1e brings those itself)
    let chosen: Vec<&super::modlib::Entry> = entries
        .iter()
        .enumerate()
        .filter(|(i, e)| an.loads(*i) && !e.record.as_ref().is_some_and(|r| matches!(r.source, Managed::Glass | Managed::Stack)))
        .map(|(_, e)| e)
        .collect();
    if chosen.is_empty() {
        bail!("這個版本沒有可以匯出的模組");
    }
    let mut files_in: Vec<(PathBuf, String)> = chosen.iter().map(|e| (e.path.clone(), format!("mods/{}", e.base))).collect();
    if full {
        for p in enabled_resource_packs(game, mc) {
            let Some(name) = p.file_name().map(|n| n.to_string_lossy().into_owned()) else { continue };
            files_in.push((p, format!("resourcepacks/{name}")));
        }
    }
    // Modrinth links for the files it knows (by sha512)
    let mut want: Vec<String> = Vec::new();
    let mut digests: Vec<(String, String, u64)> = Vec::new(); // sha1, sha512, size
    for (p, _) in &files_in {
        let sha1 = util::hash_file(p, util::HashKind::Sha1)?;
        let sha512 = util::hash_file(p, util::HashKind::Sha512)?;
        let size = std::fs::metadata(p)?.len();
        if let Some(i) = idents.of(&sha512) {
            want.push(i.version.clone());
        }
        digests.push((sha1, sha512, size));
    }
    let versions = if want.is_empty() { Vec::new() } else { modrinth::versions(cl, &want, cancel).await.unwrap_or_default() };
    let url_of = |sha512: &str| -> Option<String> {
        versions
            .iter()
            .flat_map(|v| v.files.iter())
            .find(|f| f.hashes.get("sha512").is_some_and(|h| h.eq_ignore_ascii_case(sha512)) && pack_url_ok(&f.url))
            .map(|f| f.url.clone())
    };
    let mut index =
        Index { format_version: 1, game: "minecraft".into(), version_id: util::now_secs().to_string(), name: format!("S1mp1e {mc}"), ..Default::default() };
    index.dependencies.insert("minecraft".into(), mc.into());
    if let Some((k, v)) = loader_dep(game, mc, loader) {
        index.dependencies.insert(k, v);
    }
    let mut out = Exported { path: dest.to_path_buf(), ..Default::default() };
    let tmp = util::temp_sibling(dest, "part");
    let r = (|| -> Result<()> {
        let f = std::fs::File::create(&tmp).with_context(|| format!("無法寫入 {}", dest.display()))?;
        let mut z = zip::ZipWriter::new(f);
        let o = zip::write::SimpleFileOptions::default();
        for ((p, rel), (sha1, sha512, size)) in files_in.iter().zip(&digests) {
            let client_only = rel.starts_with("mods/") && modmeta::read_jar(p, false).is_some_and(|m| m.environment.as_deref() == Some("client"));
            match url_of(sha512) {
                Some(url) => {
                    index.files.push(PackFile {
                        path: rel.clone(),
                        hashes: BTreeMap::from([("sha1".to_string(), sha1.clone()), ("sha512".to_string(), sha512.clone())]),
                        env: Some(Env {
                            client: "required".into(),
                            server: if client_only || rel.starts_with("resourcepacks/") { "unsupported".into() } else { "optional".into() },
                        }),
                        downloads: vec![url],
                        file_size: *size,
                    });
                    out.linked += 1;
                }
                None => {
                    z.start_file(format!("overrides/{rel}"), o)?;
                    std::io::copy(&mut std::fs::File::open(p)?, &mut z)?;
                    out.packed += 1;
                }
            }
            if rel.starts_with("resourcepacks/") {
                out.packs += 1;
            }
        }
        if full {
            let s = settings_file(game);
            if s.is_file() {
                z.start_file("overrides/s1mp1e/modules.json", o)?;
                z.write_all(&std::fs::read(&s)?)?;
                out.settings = true;
            }
        }
        z.start_file("modrinth.index.json", o)?;
        z.write_all(&serde_json::to_vec_pretty(&index)?)?;
        z.finish()?.sync_all()?;
        Ok(())
    })();
    if let Err(e) = r {
        let _ = std::fs::remove_file(&tmp);
        return Err(e);
    }
    util::rename_retry(&tmp, dest).with_context(|| format!("無法寫入 {}", dest.display()))?;
    Ok(out)
}

// ---------------------------------------------------------------------------------------------------- import

/// What a `.mrpack` brings, after the checks.
#[derive(Clone, Debug, Default)]
pub struct Pack {
    pub name: String,
    pub mc: Option<String>,
    pub loader: Option<String>,
    /// mods: (file name, source)
    pub mods: Vec<(String, Source)>,
    /// resource / shader packs: (folder, file name, source)
    pub packs: Vec<(&'static str, String, Source)>,
    /// the S1mp1e settings it carries (extracted)
    pub settings: Option<PathBuf>,
    pub skipped: Vec<String>,
}

const MAX_ENTRY: u64 = 256 << 20;

/// Read and check a `.mrpack`; files in `overrides/` are extracted into `work` (a fresh folder).
pub fn read_pack(path: &Path, work: &Path) -> Result<Pack> {
    let f = std::fs::File::open(path).with_context(|| format!("無法開啟 {}", path.display()))?;
    let mut zip = zip::ZipArchive::new(std::io::BufReader::new(f)).context("這不是有效的 .mrpack（不是 zip）")?;
    let index: Index = {
        let mut e = zip.by_name("modrinth.index.json").map_err(|_| anyhow!("這不是有效的 .mrpack（缺 modrinth.index.json）"))?;
        if e.size() > 8 << 20 {
            bail!("modrinth.index.json 過大");
        }
        let mut buf = Vec::new();
        e.read_to_end(&mut buf)?;
        serde_json::from_slice(&buf).context("modrinth.index.json 格式錯誤")?
    };
    if index.format_version != 1 || index.game != "minecraft" {
        bail!("不支援的整合包格式");
    }
    let mut pack = Pack {
        name: if index.name.trim().is_empty() { "整合包".into() } else { index.name.chars().take(80).collect() },
        mc: index.dependencies.get("minecraft").cloned(),
        loader: ["fabric-loader", "quilt-loader", "forge", "neoforge"].iter().find(|k| index.dependencies.contains_key(**k)).map(|k| k.to_string()),
        ..Default::default()
    };
    for f in index.files.iter().take(2000) {
        if f.env.as_ref().is_some_and(|e| e.client == "unsupported") {
            pack.skipped.push(format!("{}（伺服器專用）", f.path));
            continue;
        }
        let Some((folder, name)) = split_target(&f.path) else {
            pack.skipped.push(f.path.clone());
            continue;
        };
        let Some(sha512) = f.hashes.get("sha512").and_then(|h| Digest::sha512(h)) else {
            pack.skipped.push(format!("{}（沒有 sha512）", f.path));
            continue;
        };
        let Some(url) = f.downloads.iter().find(|u| pack_url_ok(u)) else {
            pack.skipped.push(format!("{}（下載來源不被允許）", f.path));
            continue;
        };
        let src = Source::Download { url: url.clone(), sha512, size: f.file_size };
        if folder == "mods" {
            pack.mods.push((name, src));
        } else {
            pack.packs.push((folder, name, src));
        }
    }
    // overrides (client-overrides win over overrides for the same path)
    std::fs::create_dir_all(work)?;
    let mut seen: BTreeMap<String, PathBuf> = BTreeMap::new();
    for pass in ["overrides/", "client-overrides/"] {
        for i in 0..zip.len() {
            let mut e = zip.by_index(i)?;
            if e.is_dir() {
                continue;
            }
            let Some(name) = e.enclosed_name() else { continue };
            let raw = name.to_string_lossy().replace('\\', "/");
            let Some(rel) = raw.strip_prefix(pass) else { continue };
            if rel == "s1mp1e/modules.json" {
                if e.size() > 4 << 20 {
                    continue;
                }
                let dest = work.join("modules.json");
                std::io::copy(&mut (&mut e).take(4 << 20), &mut std::fs::File::create(&dest)?)?;
                pack.settings = Some(dest);
                continue;
            }
            let Some((folder, file)) = split_target(rel) else {
                pack.skipped.push(rel.to_string());
                continue;
            };
            if e.size() > MAX_ENTRY {
                pack.skipped.push(format!("{rel}（過大）"));
                continue;
            }
            let dest = work.join(seen.len().to_string());
            std::fs::create_dir_all(&dest)?;
            let dest = dest.join(&file);
            std::io::copy(&mut (&mut e).take(MAX_ENTRY), &mut std::fs::File::create(&dest)?)?;
            seen.insert(format!("{folder}/{file}"), dest);
        }
    }
    for (key, p) in seen {
        let Some((folder, file)) = split_target(&key) else { continue };
        if folder == "mods" {
            pack.mods.retain(|(n, _)| n != &file);
            pack.mods.push((file, Source::Copy(p)));
        } else {
            pack.packs.retain(|(_, n, _)| n != &file);
            pack.packs.push((folder, file, Source::Copy(p)));
        }
    }
    Ok(pack)
}

/// The mods part of an import as a plan (replacements of the same mod ids are added after staging, see
/// `modops::replace_same_ids`).
pub fn pack_plan(pack: &Pack) -> Plan {
    Plan {
        title: format!("匯入「{}」", pack.name),
        adds: pack
            .mods
            .iter()
            .map(|(name, src)| Add {
                file: name.clone(),
                enabled: true,
                source: src.clone(),
                record: Record {
                    source: Managed::Player,
                    sha512: match src {
                        Source::Download { sha512, .. } => Some(sha512.hex.clone()),
                        _ => None,
                    },
                    added: util::now_secs(),
                    ..Default::default()
                },
                label: name.trim_end_matches(".jar").to_string(),
            })
            .collect(),
        ..Default::default()
    }
}

// ------------------------------------------------------------------------------------------------ share codes

const CODE_PREFIX: &str = "S1MP1E-";

fn b64() -> base64::engine::GeneralPurpose {
    base64::engine::general_purpose::URL_SAFE_NO_PAD
}

/// A share code for `items` (Modrinth project id, version id) of `mc`: plain text, no server involved.
pub fn encode_code(mc: &str, items: &[(String, String)]) -> String {
    use base64::Engine as _;
    let body = format!("{mc};{}", items.iter().map(|(p, v)| format!("{p}:{v}")).collect::<Vec<_>>().join(","));
    format!("{CODE_PREFIX}{}", b64().encode(body.as_bytes()))
}

/// Read a share code (spaces and line breaks around it are fine).
pub fn decode_code(code: &str) -> Result<(String, Vec<(String, String)>)> {
    use base64::Engine as _;
    let code: String = code.chars().filter(|c| !c.is_whitespace()).collect();
    let body = code.strip_prefix(CODE_PREFIX).ok_or_else(|| anyhow!("這不是 S1mp1e 的分享碼"))?;
    if body.len() > 16 << 10 {
        bail!("分享碼過長");
    }
    let bytes = b64().decode(body).map_err(|_| anyhow!("分享碼不完整"))?;
    let text = String::from_utf8(bytes).map_err(|_| anyhow!("分享碼不完整"))?;
    let (mc, list) = text.split_once(';').ok_or_else(|| anyhow!("分享碼不完整"))?;
    let ok = |s: &str| !s.is_empty() && s.len() <= 64 && s.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_');
    if !super::versions::is_supported(mc) {
        bail!("分享碼的版本 {mc} 不受支援");
    }
    let mut items = Vec::new();
    for it in list.split(',').filter(|s| !s.is_empty()).take(300) {
        let (p, v) = it.split_once(':').ok_or_else(|| anyhow!("分享碼不完整"))?;
        if !ok(p) || !ok(v) {
            bail!("分享碼不完整");
        }
        items.push((p.to_string(), v.to_string()));
    }
    if items.is_empty() {
        bail!("分享碼裡沒有模組");
    }
    Ok((mc.to_string(), items))
}

/// The items a share code of `mc` lists: Modrinth-known mods that load, not the launcher's own files.
pub fn share_items(game: &Game, mc: &str, loader: Loader, idents: &Idents) -> Vec<(String, String)> {
    let st: State = mods::load_state(game, mc);
    let hashes = Hashes::load(game, mc);
    let mut cache = MetaCache::default();
    let entries = super::modlib::scan(game, mc, &st, &mut cache, &hashes);
    let jars: Vec<super::modcheck::Jar> = entries.iter().map(|e| e.jar.clone()).collect();
    let an = super::modcheck::analyze(&jars, mc, loader);
    let mut out: Vec<(String, String)> = entries
        .iter()
        .enumerate()
        .filter(|(i, e)| an.loads(*i) && !e.record.as_ref().is_some_and(|r| matches!(r.source, Managed::Glass | Managed::Stack)))
        .filter_map(|(_, e)| {
            let rec = e.record.as_ref();
            let ident = e.sha512.as_deref().and_then(|h| idents.of(h));
            let p = rec.and_then(|r| r.project.clone()).or_else(|| ident.map(|i| i.project.clone()))?;
            let v = rec.and_then(|r| r.version_id.clone()).or_else(|| ident.map(|i| i.version.clone()))?;
            Some((p, v))
        })
        .collect();
    out.sort();
    out.dedup_by(|a, b| a.0 == b.0);
    out
}

// --------------------------------------------------------------------------------------------- dropped files

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Dropped {
    Mod,
    Mrpack,
    ResourcePack,
    ShaderPack,
    Unknown,
}

/// What a dropped file is: by extension, and for `.zip` by what is inside (`pack.mcmeta` / `shaders/`).
pub fn classify(path: &Path) -> Dropped {
    let lower = path.to_string_lossy().to_ascii_lowercase();
    if lower.ends_with(".mrpack") {
        return Dropped::Mrpack;
    }
    let Ok(f) = std::fs::File::open(path) else { return Dropped::Unknown };
    let Ok(mut zip) = zip::ZipArchive::new(std::io::BufReader::new(f)) else { return Dropped::Unknown };
    if lower.ends_with(".jar") {
        return if ["fabric.mod.json", "mcmod.info", "META-INF/mods.toml"].iter().any(|n| zip.by_name(n).is_ok()) { Dropped::Mod } else { Dropped::Unknown };
    }
    if lower.ends_with(".zip") {
        if zip.by_name("pack.mcmeta").is_ok() {
            return Dropped::ResourcePack;
        }
        if (0..zip.len())
            .any(|i| zip.by_index(i).ok().and_then(|e| e.enclosed_name()).is_some_and(|n| n.to_string_lossy().replace('\\', "/").starts_with("shaders/")))
        {
            return Dropped::ShaderPack;
        }
    }
    Dropped::Unknown
}

#[cfg(test)]
mod tests {
    use super::super::modmeta::fabric_jar;
    use super::*;

    /// A pack for another loader is named in the import warning; Fabric packs fit Ornithe too.
    #[test]
    fn foreign_loaders_are_named() {
        assert_eq!(foreign_loader(None, Loader::Fabric), None);
        assert_eq!(foreign_loader(Some("fabric-loader"), Loader::Fabric), None);
        assert_eq!(foreign_loader(Some("fabric-loader"), Loader::Ornithe), None);
        assert_eq!(foreign_loader(Some("fabric-loader"), Loader::Forge), Some("Fabric"));
        assert_eq!(foreign_loader(Some("forge"), Loader::Forge), None);
        assert_eq!(foreign_loader(Some("forge"), Loader::Fabric), Some("Forge"));
        assert_eq!(foreign_loader(Some("quilt-loader"), Loader::Fabric), Some("Quilt"));
        assert_eq!(foreign_loader(Some("neoforge"), Loader::Fabric), Some("NeoForge"));
        assert_eq!(foreign_loader(Some("something-new"), Loader::Fabric), None);
    }

    #[test]
    fn pack_hosts_and_paths() {
        assert!(pack_url_ok("https://cdn.modrinth.com/data/x/versions/y/a.jar"));
        assert!(pack_url_ok("https://github.com/o/r/releases/download/v1/a.jar"));
        assert!(!pack_url_ok("http://cdn.modrinth.com/a.jar"));
        assert!(!pack_url_ok("https://cdn.modrinth.com.evil.example/a.jar"));
        assert!(!pack_url_ok("https://evil@github.com/a.jar"));
        assert!(!pack_url_ok("https://github.com:444/a.jar"));
        assert!(!pack_url_ok("https://github.com/../a.jar"));
        assert_eq!(split_target("mods/a.jar"), Some(("mods", "a.jar".into())));
        assert_eq!(split_target("resourcepacks/f.zip"), Some(("resourcepacks", "f.zip".into())));
        assert_eq!(split_target("mods/../evil.jar"), None);
        assert_eq!(split_target("config/a.json"), None);
        assert_eq!(split_target("mods/a.zip"), None);
        assert_eq!(split_target("mods/sub/a.jar"), None);
    }

    #[test]
    fn share_codes_round_trip_and_reject_junk() {
        let items = vec![("AANobbMI".to_string(), "abc123".to_string()), ("P7dR8mSH".to_string(), "def_456".to_string())];
        let code = encode_code("26.3", &items);
        assert!(code.starts_with("S1MP1E-"));
        assert_eq!(decode_code(&format!("  {code}\n")).unwrap(), ("26.3".to_string(), items));
        assert!(decode_code("hello").is_err());
        use base64::Engine as _;
        assert!(decode_code(&format!("S1MP1E-{}", b64().encode("9.9;a:b"))).is_err(), "unsupported version");
        assert!(decode_code(&format!("S1MP1E-{}", b64().encode("26.3;../x:b"))).is_err());
        assert!(decode_code(&format!("S1MP1E-{}", b64().encode("26.3;"))).is_err());
    }

    #[test]
    fn mrpack_export_then_import() {
        let root = util::tmp_dir("modshare");
        let game = Game::new(root.join("game"));
        let dir = game.instance_mods("1.21.1");
        std::fs::create_dir_all(&dir).unwrap();
        fabric_jar(&dir.join("a.jar"), r#"{"id":"a","version":"1","environment":"client"}"#, &[]);
        fabric_jar(&dir.join("b.jar.disabled"), r#"{"id":"b","version":"1"}"#, &[]);
        std::fs::create_dir_all(game.root.join("s1mp1e-mods")).unwrap();
        std::fs::write(settings_file(&game), br#"{"hud":1}"#).unwrap();
        let dest = root.join("out.mrpack");
        let rt = tokio::runtime::Builder::new_current_thread().enable_all().build().unwrap();
        let ex = rt.block_on(export(&game, "1.21.1", Loader::Fabric, &Idents::default(), true, &dest, &crate::core::net::client(), &Cancel::new())).unwrap();
        assert_eq!((ex.linked, ex.packed, ex.settings), (0, 1, true), "the disabled jar is left out; unknown files are packed in");
        let pack = read_pack(&dest, &root.join("work")).unwrap();
        assert_eq!(pack.mc.as_deref(), Some("1.21.1"));
        assert_eq!(pack.mods.len(), 1);
        assert!(matches!(&pack.mods[0], (n, Source::Copy(p)) if n == "a.jar" && p.is_file()));
        assert!(pack.settings.as_ref().is_some_and(|p| std::fs::read(p).unwrap() == br#"{"hud":1}"#));
        let plan = pack_plan(&pack);
        assert_eq!(plan.adds.len(), 1);

        // a hostile pack: bad hosts, traversal, server-only files are all skipped
        let evil = root.join("evil.mrpack");
        {
            let mut z = zip::ZipWriter::new(std::fs::File::create(&evil).unwrap());
            let o = zip::write::SimpleFileOptions::default();
            let h = "a".repeat(128);
            let idx = serde_json::json!({"formatVersion":1,"game":"minecraft","name":"x","dependencies":{"minecraft":"1.21.1"},"files":[
                {"path":"mods/ok.jar","hashes":{"sha512":h},"downloads":["https://cdn.modrinth.com/data/a/ok.jar"],"fileSize":1},
                {"path":"mods/bad.jar","hashes":{"sha512":h},"downloads":["https://evil.example/bad.jar"],"fileSize":1},
                {"path":"../../evil.jar","hashes":{"sha512":h},"downloads":["https://cdn.modrinth.com/x.jar"],"fileSize":1},
                {"path":"mods/srv.jar","hashes":{"sha512":h},"env":{"client":"unsupported","server":"required"},"downloads":["https://cdn.modrinth.com/s.jar"],"fileSize":1},
                {"path":"mods/nohash.jar","hashes":{},"downloads":["https://cdn.modrinth.com/n.jar"],"fileSize":1}]});
            z.start_file("modrinth.index.json", o).unwrap();
            z.write_all(idx.to_string().as_bytes()).unwrap();
            z.start_file("overrides/config/evil.cfg", o).unwrap();
            z.write_all(b"x").unwrap();
            z.finish().unwrap();
        }
        let p = read_pack(&evil, &root.join("work2")).unwrap();
        assert_eq!(p.mods.len(), 1, "{:?}", p.mods);
        assert_eq!(p.skipped.len(), 5, "{:?}", p.skipped);
        // dropped files
        assert_eq!(classify(&dir.join("a.jar")), Dropped::Mod);
        assert_eq!(classify(&dest), Dropped::Mrpack);
        let _ = std::fs::remove_dir_all(&root);
    }
}
