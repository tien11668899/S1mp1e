//! Installing and verifying a version: Mojang metadata (cached for offline use, every file checked against its sha1),
//! client jar, libraries, assets (16 at a time), the log4j config, the Java runtime (per-file sha1, a completion
//! marker, a cross-process lock per component), and the loader: Fabric (stable loaders only, a newer stable one when
//! the mods need it; LegacyFabric where Fabric has none), Ornithe 1.8.9 (pinned libraries) and Forge 1.12.2 (legacy
//! installer, its sha1 checked against Forge's maven). Writes go through temp files and renames.
//!
//! "Verified" = this launcher's marker `versions/<id>/.s1mp1e-verified` (the sha1 of the JSON it checked); with it a
//! later launch only checks sizes, without it every file is hashed (and fetched when wrong).

use super::lock::FileLock;
use super::logs::Logger;
use super::meta::*;
use super::modmeta;
use super::net::{self, Cancel, FileSpec};
use super::paths::{DataDir, Game};
use super::profile::{self, LibFile};
use super::util::{self, Digest};
use super::Stage;
use anyhow::{anyhow, bail, Context, Result};
use serde::{Deserialize, Serialize};
use std::io::Read;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;
use std::time::Duration;

/// Progress reports for the UI (`GameState::Preparing`), throttled to ~20 per second.
#[derive(Clone)]
pub struct Reporter {
    f: Arc<dyn Fn(Stage, u64, u64) + Send + Sync>,
}

impl Reporter {
    pub fn new(f: impl Fn(Stage, u64, u64) + Send + Sync + 'static) -> Reporter {
        Reporter { f: Arc::new(f) }
    }

    /// Start a stage of `total` units; the returned callback adds units as they are done.
    pub fn stage(&self, stage: Stage, total: u64) -> net::Progress {
        (self.f)(stage, 0, total);
        let done = Arc::new(AtomicU64::new(0));
        let last = Arc::new(AtomicU64::new(0));
        let f = self.f.clone();
        Arc::new(move |n: u64| {
            if total == 0 {
                return;
            }
            let d = done.fetch_add(n, Ordering::SeqCst) + n;
            let now = util::now_millis();
            if now.saturating_sub(last.load(Ordering::SeqCst)) >= 50 || d >= total {
                last.store(now, Ordering::SeqCst);
                f(stage, d.min(total.max(1)), total);
            }
        })
    }
}

pub struct Ctx {
    pub game: Game,
    pub data: DataDir,
    pub cl: reqwest::Client,
    pub cancel: Arc<Cancel>,
    pub log: Logger,
    pub rep: Reporter,
}

#[derive(Serialize, Deserialize, Default, Clone, Debug)]
struct Marker {
    json_sha1: String,
    #[serde(default)]
    verified_at: u64,
}

fn read_marker(path: &Path) -> Option<Marker> {
    std::fs::read(path).ok().and_then(|b| serde_json::from_slice(&b).ok())
}

fn write_marker(path: &Path, json_sha1: &str) -> Result<()> {
    let m = Marker { json_sha1: json_sha1.to_string(), verified_at: util::now_secs() };
    util::write_atomic(path, &serde_json::to_vec(&m)?)?;
    Ok(())
}

/// The version's JSON is the one the marker vouches for.
pub fn marker_ok(game: &Game, id: &str) -> bool {
    let Some(m) = read_marker(&game.version_marker(id)) else { return false };
    util::hash_file(&game.version_json(id), util::HashKind::Sha1).is_ok_and(|h| h == m.json_sha1)
}

/// `id` is installed, for the version list: verified by this launcher, or finished by the old launcher (0.2.x, its
/// `.s1mp1e-complete` marker is only a timestamp) with the JSON and, for a game version (`needs_jar`), the client jar
/// still there. Only what is shown: a launch still hashes every file of an install this launcher has not verified
/// (fetching what is wrong) before writing its own marker.
pub fn installed(game: &Game, id: &str, needs_jar: bool) -> bool {
    if marker_ok(game, id) {
        return true;
    }
    util::plain_file_name(id)
        && game.versions().join(id).join(".s1mp1e-complete").is_file()
        && game.version_json(id).is_file()
        && (!needs_jar || game.version_jar(id).is_file())
}

// ----------------------------------------------------------------------------------------------- metadata

async fn cached_fetch(ctx: &Ctx, url: &str, cache_name: &str, limit: usize) -> Option<Vec<u8>> {
    let cache = ctx.data.cache().join(cache_name);
    match net::get_bytes(&ctx.cl, url, &ctx.cancel, limit).await {
        Ok(b) => {
            let _ = util::write_atomic(&cache, &b);
            Some(b)
        }
        Err(e) => {
            if !net::is_cancelled(&e) {
                ctx.log.info(&format!("{url} not fetched ({e:#}); using the cached copy"));
            }
            std::fs::read(&cache).ok()
        }
    }
}

pub async fn version_manifest(ctx: &Ctx) -> Option<VersionManifest> {
    let b = cached_fetch(ctx, VERSION_MANIFEST, "version_manifest_v2.json", 16 << 20).await?;
    serde_json::from_slice(&b).ok()
}

/// `versions/<mc>/<mc>.json`, checked against the sha1 the manifest gives (offline: the copy our marker vouches for).
pub async fn ensure_base_json(ctx: &Ctx, mc: &str, manifest: Option<&VersionManifest>) -> Result<VersionJson> {
    let path = ctx.game.version_json(mc);
    let entry = manifest.and_then(|m| m.versions.iter().find(|v| v.id == mc));
    match entry {
        Some(e) => {
            let want = e.sha1.as_deref().and_then(Digest::sha1);
            let ok = want.as_ref().is_some_and(|d| util::file_matches(&path, d, None));
            if !ok {
                let bytes = match &want {
                    Some(d) => net::get_verified(&ctx.cl, &e.url, d, &ctx.cancel, 8 << 20).await?,
                    None => net::get_bytes(&ctx.cl, &e.url, &ctx.cancel, 8 << 20).await?,
                };
                serde_json::from_slice::<VersionJson>(&bytes).context("版本資料格式錯誤")?;
                util::write_atomic(&path, &bytes).with_context(|| format!("無法寫入 {}", path.display()))?;
            }
        }
        None => {
            if manifest.is_some() {
                bail!("Mojang 的版本清單裡沒有 {mc}");
            }
            if !marker_ok(&ctx.game, mc) {
                bail!("無法連線取得 {mc} 的版本資料（第一次安裝需要網路）");
            }
        }
    }
    profile::read_json(&ctx.game, mc)
}

// --------------------------------------------------------------------------------------------- base files

fn lib_specs(files: &[LibFile]) -> Vec<FileSpec> {
    files.iter().map(|f| FileSpec { url: f.url.clone(), dest: f.path.clone(), hash: f.hash.clone(), size: f.size }).collect()
}

/// Client jar, libraries and the log4j config of the vanilla base.
pub async fn ensure_base_files(ctx: &Ctx, base: &VersionJson, quick: bool) -> Result<()> {
    let mut specs = Vec::new();
    if let Some(c) = base.downloads.as_ref().and_then(|d| d.client.as_ref()) {
        specs.push(FileSpec { url: c.url.clone(), dest: ctx.game.version_jar(&base.id), hash: c.sha1.as_deref().and_then(Digest::sha1), size: c.size });
    } else if !ctx.game.version_jar(&base.id).exists() {
        bail!("{} 沒有遊戲主程式的下載資訊", base.id);
    }
    let files = profile::library_files(&ctx.game, &base.libraries, &Env::windows_x64())?;
    specs.extend(lib_specs(&files));
    if let Some(f) = base.logging.as_ref().and_then(|l| l.client.as_ref()).and_then(|c| c.file.as_ref()) {
        if !util::plain_file_name(&f.id) {
            bail!("log4j 設定檔名稱無效");
        }
        specs.push(FileSpec { url: f.url.clone(), dest: ctx.game.log_config(&f.id), hash: f.sha1.as_deref().and_then(Digest::sha1), size: f.size });
    }
    let total: u64 = specs.iter().map(|s| s.size.unwrap_or(0)).sum();
    let p = ctx.rep.stage(Stage::Libraries, total);
    net::ensure_files(&ctx.cl, specs, quick, 8, &ctx.cancel, &p).await?;
    Ok(())
}

pub async fn ensure_assets(ctx: &Ctx, base: &VersionJson, quick: bool) -> Result<()> {
    let Some(idx) = &base.asset_index else { return Ok(()) };
    if !util::plain_file_name(&format!("{}.json", idx.id)) {
        bail!("資源索引名稱無效");
    }
    let index_path = ctx.game.asset_index(&idx.id);
    let spec = FileSpec { url: idx.url.clone(), dest: index_path.clone(), hash: idx.sha1.as_deref().and_then(Digest::sha1), size: idx.size };
    net::ensure_files(&ctx.cl, vec![spec], false, 1, &ctx.cancel, &net::no_progress()).await.context("資源索引下載失敗")?;
    let index: AssetIndex = serde_json::from_slice(&std::fs::read(&index_path)?).context("資源索引格式錯誤")?;
    let mut specs: Vec<FileSpec> = Vec::with_capacity(index.objects.len());
    let mut seen = std::collections::HashSet::new();
    for o in index.objects.values() {
        let Some(d) = Digest::sha1(&o.hash) else { bail!("資源索引裡有無效的雜湊") };
        if !seen.insert(o.hash.clone()) {
            continue;
        }
        specs.push(FileSpec { url: format!("{ASSET_BASE}/{}/{}", &d.hex[..2], d.hex), dest: ctx.game.asset_object(&d.hex), hash: Some(d), size: Some(o.size) });
    }
    let total: u64 = specs.iter().map(|s| s.size.unwrap_or(0)).sum();
    let p = ctx.rep.stage(Stage::Assets, total);
    net::ensure_files(&ctx.cl, specs, quick, 16, &ctx.cancel, &p).await?;
    Ok(())
}

pub fn mark_verified(game: &Game, id: &str) -> Result<()> {
    let sha1 = util::hash_file(&game.version_json(id), util::HashKind::Sha1)?;
    write_marker(&game.version_marker(id), &sha1)
}

// ---------------------------------------------------------------------------------------------- Java runtime

#[derive(Serialize, Deserialize)]
struct RuntimeMarker {
    manifest_sha1: String,
    #[serde(default)]
    version: String,
}

/// The runtime is installed (our marker with its saved file list, or the old launcher's completion marker).
pub fn runtime_ready(game: &Game, component: &str) -> bool {
    let dir = game.runtime(component);
    let exe = dir.join("bin").join("javaw.exe");
    exe.is_file() && (dir.join(".s1mp1e-verified").exists() || dir.join(".s1mp1e-complete").exists())
}

/// Install or repair the managed Java runtime `component`; returns its javaw.exe.
pub async fn ensure_runtime(ctx: &Ctx, component: &str) -> Result<PathBuf> {
    if !component.chars().all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_') || component.is_empty() {
        bail!("無效的 Java 元件名稱：{component}");
    }
    let dir = ctx.game.runtime(component);
    let exe = dir.join("bin").join("javaw.exe");
    let lock_path = ctx.game.runtimes().join(format!(".{component}.lock"));
    let _lock = FileLock::acquire_wait(&lock_path, &ctx.cancel, Duration::from_secs(900)).await?;
    let saved = dir.join(".s1mp1e-manifest.json");
    let marker = dir.join(".s1mp1e-verified");

    if marker.exists() {
        if let Ok(m) = std::fs::read(&saved).map_err(anyhow::Error::from).and_then(|b| Ok(serde_json::from_slice::<JavaRuntimeManifest>(&b)?)) {
            let specs = runtime_specs(&dir, &m)?;
            let total: u64 = specs.iter().map(|s| s.size.unwrap_or(0)).sum();
            let p = ctx.rep.stage(Stage::Java, total);
            let fetched = net::ensure_files(&ctx.cl, specs, true, 8, &ctx.cancel, &p).await?;
            if fetched > 0 {
                ctx.log.info(&format!("Java runtime {component}: repaired {fetched} files"));
            }
            return Ok(exe);
        }
    }
    // installed (file by file against Mojang's sha1s) by the old launcher
    let old_complete = dir.join(".s1mp1e-complete").exists() && exe.is_file() && !marker.exists();

    let fetched = async {
        let all_bytes =
            cached_fetch(ctx, JAVA_RUNTIME_ALL, "java-runtimes.json", 4 << 20).await.ok_or_else(|| anyhow!("無法取得 Java 執行環境清單（需要網路）"))?;
        let all: JavaRuntimeAll = serde_json::from_slice(&all_bytes).context("Java 執行環境清單格式錯誤")?;
        let entry = all
            .get("windows-x64")
            .and_then(|m| m.get(component))
            .and_then(|v| v.first())
            .cloned()
            .ok_or_else(|| anyhow!("Mojang 沒有提供 {component} 的 Windows x64 版本"))?;
        let want = entry.manifest.sha1.as_deref().and_then(Digest::sha1).ok_or_else(|| anyhow!("Java 清單缺少 sha1"))?;
        let mbytes = net::get_verified(&ctx.cl, &entry.manifest.url, &want, &ctx.cancel, 16 << 20).await?;
        Ok::<_, anyhow::Error>((entry, want, mbytes))
    }
    .await;
    let (entry, want, mbytes) = match fetched {
        Ok(x) => x,
        Err(e) if old_complete && !net::is_cancelled(&e) => {
            ctx.log.info(&format!("Java runtime {component}: list not reachable ({e:#}); using the old launcher's install"));
            ctx.rep.stage(Stage::Java, 1)(1);
            return Ok(exe);
        }
        Err(e) => return Err(e),
    };
    let name = entry.version.as_ref().and_then(|v| v.name.clone()).unwrap_or_default();
    if old_complete {
        // the same build as the list: check sizes, fetch what is missing, and take it over; another build: leave it
        let installed = std::fs::read_to_string(dir.join("release"))
            .ok()
            .and_then(|t| t.lines().find_map(|l| l.strip_prefix("JAVA_VERSION=").map(|v| v.trim_matches('"').to_string())));
        if !installed.as_deref().is_some_and(|v| !v.is_empty() && name.starts_with(v)) {
            ctx.log.info(&format!("Java runtime {component}: {installed:?} installed, list names {name}; kept as it is"));
            ctx.rep.stage(Stage::Java, 1)(1);
            return Ok(exe);
        }
    }
    let manifest: JavaRuntimeManifest = serde_json::from_slice(&mbytes).context("Java 清單格式錯誤")?;
    let specs = runtime_specs(&dir, &manifest)?;
    let total: u64 = specs.iter().map(|s| s.size.unwrap_or(0)).sum();
    let p = ctx.rep.stage(Stage::Java, total);
    for (rel, f) in &manifest.files {
        if f.kind == "directory" {
            if let Some(d) = super::paths::join_rel(&dir, rel) {
                std::fs::create_dir_all(d)?;
            }
        }
    }
    net::ensure_files(&ctx.cl, specs, old_complete, 8, &ctx.cancel, &p).await?;
    util::write_atomic(&saved, &mbytes)?;
    let rm = RuntimeMarker { manifest_sha1: want.hex, version: name };
    util::write_atomic(&marker, &serde_json::to_vec(&rm)?)?;
    if !exe.is_file() {
        bail!("{component} 安裝後找不到 javaw.exe");
    }
    Ok(exe)
}

fn runtime_specs(dir: &Path, m: &JavaRuntimeManifest) -> Result<Vec<FileSpec>> {
    let mut out = Vec::new();
    for (rel, f) in &m.files {
        if f.kind != "file" {
            continue;
        }
        let raw = f.downloads.as_ref().and_then(|d| d.raw.as_ref()).ok_or_else(|| anyhow!("Java 清單缺少 {rel} 的下載資訊"))?;
        let dest = super::paths::join_rel(dir, rel).ok_or_else(|| anyhow!("Java 清單路徑無效：{rel}"))?;
        out.push(FileSpec { url: raw.url.clone(), dest, hash: raw.sha1.as_deref().and_then(Digest::sha1), size: raw.size });
    }
    Ok(out)
}

// ------------------------------------------------------------------------------------------------------ Fabric

pub const FABRIC_META: &str = "https://meta.fabricmc.net";
pub const LEGACY_FABRIC_META: &str = "https://meta.legacyfabric.net";

/// Stable loader versions for `mc` (newest first) and the meta host serving them; None offline without a cache.
pub async fn fabric_loaders(ctx: &Ctx, mc: &str) -> Option<(String, Vec<String>)> {
    for host in [FABRIC_META, LEGACY_FABRIC_META] {
        let url = format!("{host}/v2/versions/loader/{mc}");
        let cache = format!("fabric-loaders-{}-{mc}.json", if host == FABRIC_META { "fabric" } else { "legacy" });
        let Some(b) = cached_fetch(ctx, &url, &cache, 8 << 20).await else { continue };
        let Ok(list) = serde_json::from_slice::<Vec<FabricLoaderEntry>>(&b) else { continue };
        let stable: Vec<String> = list.into_iter().filter(|e| e.loader.stable).map(|e| e.loader.version).collect();
        if !stable.is_empty() {
            return Some((host.to_string(), stable));
        }
    }
    None
}

/// Installed Fabric profiles for `mc`: (loader version, profile id), newest first.
pub fn installed_fabric(game: &Game, mc: &str) -> Vec<(String, String)> {
    let suffix = format!("-{mc}");
    let mut out: Vec<(String, String)> = std::fs::read_dir(game.versions())
        .map(|rd| {
            rd.flatten()
                .filter_map(|e| {
                    let id = e.file_name().to_string_lossy().into_owned();
                    let lv = id.strip_prefix("fabric-loader-")?.strip_suffix(suffix.as_str())?.to_string();
                    (!lv.contains("ornithe") && game.version_json(&id).is_file()).then_some((lv, id))
                })
                .collect()
        })
        .unwrap_or_default();
    out.sort_by(|a, b| modmeta::cmp_version(&modmeta::parse_version(&b.0), &modmeta::parse_version(&a.0)));
    out
}

/// Which Fabric loader to run: the newest installed one that is stable (when the list is known) and satisfies every
/// mod's `fabricloader` range; otherwise the newest stable one that does. Err names what was needed.
pub fn choose_loader(installed: &[String], stable: Option<&[String]>, reqs: &[Vec<String>]) -> Result<(String, bool), String> {
    let ok = |v: &str| reqs.iter().all(|alts| modmeta::satisfies(v, alts));
    for lv in installed {
        if stable.is_none_or(|s| s.iter().any(|x| x == lv)) && ok(lv) {
            return Ok((lv.clone(), false));
        }
    }
    if let Some(s) = stable {
        if let Some(lv) = s.iter().find(|v| ok(v)) {
            return Ok((lv.clone(), true));
        }
    }
    let need: Vec<String> = reqs.iter().map(|a| a.join(" 或 ")).collect();
    Err(if stable.is_none() && installed.is_empty() {
        "沒有安裝 Fabric Loader，且無法連線取得".into()
    } else {
        format!("模組需要的 Fabric Loader（{}）沒有符合的穩定版", need.join("、"))
    })
}

/// Install the Fabric profile `fabric-loader-<lv>-<mc>` from `host`; returns its id.
pub async fn install_fabric_profile(ctx: &Ctx, host: &str, mc: &str, lv: &str) -> Result<String> {
    let url = format!("{host}/v2/versions/loader/{mc}/{lv}/profile/json");
    let bytes = net::get_bytes(&ctx.cl, &url, &ctx.cancel, 4 << 20).await.context("無法取得 Fabric 設定檔")?;
    let vj: VersionJson = serde_json::from_slice(&bytes).context("Fabric 設定檔格式錯誤")?;
    let id = vj.id.clone();
    if id != format!("fabric-loader-{lv}-{mc}") || vj.inherits_from.as_deref() != Some(mc) {
        bail!("Fabric 設定檔內容不符（{id}）");
    }
    util::write_atomic(&ctx.game.version_json(&id), &bytes)?;
    Ok(id)
}

/// Verify a loader profile's own libraries, then mark it verified.
pub async fn ensure_profile_libraries(ctx: &Ctx, id: &str, quick: bool) -> Result<()> {
    let vj = profile::read_json(&ctx.game, id)?;
    let files = profile::library_files(&ctx.game, &vj.libraries, &Env::windows_x64())?;
    let specs = lib_specs(&files);
    let total: u64 = specs.iter().map(|s| s.size.unwrap_or(0)).sum();
    let p = ctx.rep.stage(Stage::Loader, total.max(specs.len() as u64));
    net::ensure_files(&ctx.cl, specs, quick, 8, &ctx.cancel, &p).await?;
    mark_verified(&ctx.game, id)
}

// ----------------------------------------------------------------------------------------------------- Ornithe

pub const ORNITHE_MC: &str = "1.8.9";
pub const ORNITHE_LOADER: &str = "0.19.3";

pub fn ornithe_profile_id() -> String {
    format!("fabric-loader-{ORNITHE_LOADER}-ornithe-{ORNITHE_MC}")
}

/// Ornithe gen2's library upgrades (Loom's library-upgrades.json): (coordinate, maven, sha1).
const ORNITHE_UPGRADES: &[(&str, &str, &str)] = &[
    ("org.slf4j:slf4j-api:2.0.17", "https://repo1.maven.org/maven2/", "d9e58ac9c7779ba3bf8142aff6c830617a7fe60f"),
    ("org.apache.logging.log4j:log4j-slf4j2-impl:2.19.0", "https://repo1.maven.org/maven2/", "5c04bfdd63ce9dceb2e284b81e96b6a70010ee10"),
    ("org.apache.logging.log4j:log4j-api:2.19.0", "https://repo1.maven.org/maven2/", "ea1b37f38c327596b216542bc636cfdc0b8036fa"),
    ("org.apache.logging.log4j:log4j-core:2.19.0", "https://repo1.maven.org/maven2/", "3b6eeb4de4c49c0fe38a4ee27188ff5fee44d0bb"),
    ("it.unimi.dsi:fastutil:8.5.9", "https://repo1.maven.org/maven2/", "bb7ea75ecdb216654237830b3a96d87ad91f8cc5"),
    ("com.google.code.gson:gson:2.10", "https://repo1.maven.org/maven2/", "dd9b193aef96e973d5a11ab13cd17430c2e4306b"),
    ("net.ornithemc:log4j-patch:1.0.0", "https://maven.ornithemc.net/releases/", "00bf01289838da1061d03a249cca149f3d98c0a0"),
    ("net.sf.jopt-simple:jopt-simple:5.0.4", "https://repo1.maven.org/maven2/", "4fdac2fbe92dfad86aa6e9301736f6b4342a3f5c"),
];

/// Rewrite Ornithe meta's profile into S1mp1e's: its own id, inheriting the plain 1.8.9, Java 25, no LWJGL 2, the
/// gen2 library upgrades and the JVM switches Pylon and Argentum need.
pub fn rewrite_ornithe(profile: &[u8]) -> Result<Vec<u8>> {
    let mut v: serde_json::Value = serde_json::from_slice(profile).context("Ornithe 設定檔格式錯誤")?;
    v["id"] = ornithe_profile_id().into();
    v["inheritsFrom"] = ORNITHE_MC.into();
    v["javaVersion"] = serde_json::json!({ "component": "java-runtime-epsilon", "majorVersion": 25 });
    v["s1mp1eExclude"] = serde_json::json!(["org.lwjgl.lwjgl:"]);
    let libs = v["libraries"].as_array_mut().ok_or_else(|| anyhow!("Ornithe 設定檔沒有 libraries"))?;
    for (name, repo, sha1) in ORNITHE_UPGRADES {
        libs.push(serde_json::json!({ "name": name, "url": repo, "sha1": sha1 }));
    }
    let args = util::json_object(&mut v["arguments"]);
    let jvm = args.entry("jvm").or_insert_with(|| serde_json::json!([]));
    if !jvm.is_array() {
        *jvm = serde_json::json!([]);
    }
    let Some(jvm) = jvm.as_array_mut() else { bail!("Ornithe 設定檔的 arguments 格式錯誤") };
    for a in ["--enable-native-access=ALL-UNNAMED", "--sun-misc-unsafe-memory-access=allow"] {
        if !jvm.iter().any(|x| x.as_str() == Some(a)) {
            jvm.push(a.into());
        }
    }
    Ok(serde_json::to_vec_pretty(&v)?)
}

/// The Ornithe profile: fetched and rewritten when missing or not yet verified by this launcher (an unverified copy
/// is kept when Ornithe meta cannot be reached).
pub async fn ensure_ornithe_profile(ctx: &Ctx) -> Result<String> {
    let id = ornithe_profile_id();
    let have = ctx.game.version_json(&id).is_file();
    if !have || !marker_ok(&ctx.game, &id) {
        let url = format!("https://meta.ornithemc.net/v3/versions/fabric-loader/{ORNITHE_MC}/{ORNITHE_LOADER}/profile/json");
        match net::get_bytes(&ctx.cl, &url, &ctx.cancel, 4 << 20).await {
            Ok(bytes) => {
                let out = rewrite_ornithe(&bytes)?;
                util::write_atomic(&ctx.game.version_json(&id), &out)?;
            }
            Err(e) if have && !net::is_cancelled(&e) => ctx.log.info(&format!("Ornithe meta not reached ({e:#}); keeping the installed profile")),
            Err(e) => return Err(e.context("無法取得 Ornithe 設定檔")),
        }
    }
    Ok(id)
}

// ------------------------------------------------------------------------------------------------------- Forge

/// The installed Forge profile for `mc` (newest by build).
pub fn installed_forge(game: &Game, mc: &str) -> Option<String> {
    let prefix = format!("{mc}-forge");
    let mut ids: Vec<String> = std::fs::read_dir(game.versions())
        .ok()?
        .flatten()
        .map(|e| e.file_name().to_string_lossy().into_owned())
        .filter(|id| id.starts_with(&prefix) && game.version_json(id).is_file())
        .collect();
    ids.sort_by(|a, b| modmeta::cmp_version(&modmeta::parse_version(a.trim_start_matches(&prefix)), &modmeta::parse_version(b.trim_start_matches(&prefix))));
    ids.pop()
}

/// What a legacy Forge installer carries.
pub struct ForgeInstaller {
    /// the version profile (JSON) and its id
    pub profile: Vec<u8>,
    pub id: String,
    /// the universal jar and its path under libraries
    pub jar: Vec<u8>,
    pub jar_path: String,
    /// the sha1 the profile gives for the jar
    pub jar_sha1: Option<String>,
}

/// The profile and the universal jar out of a legacy Forge installer.
pub fn read_forge_installer(bytes: &[u8]) -> Result<ForgeInstaller> {
    let mut zip = zip::ZipArchive::new(std::io::Cursor::new(bytes)).context("Forge 安裝檔不是 zip")?;
    let read = |zip: &mut zip::ZipArchive<std::io::Cursor<&[u8]>>, name: &str| -> Result<Vec<u8>> {
        let mut e = zip.by_name(name).with_context(|| format!("Forge 安裝檔裡沒有 {name}"))?;
        let mut b = Vec::new();
        e.read_to_end(&mut b)?;
        Ok(b)
    };
    if zip.by_name("version.json").is_ok() {
        let vtext = read(&mut zip, "version.json")?;
        let vj: VersionJson = serde_json::from_slice(&vtext).context("Forge version.json 格式錯誤")?;
        let lib = vj.libraries.iter().find(|l| l.name.starts_with("net.minecraftforge:forge:")).ok_or_else(|| anyhow!("Forge 設定檔裡沒有 forge 函式庫"))?;
        let art = lib.downloads.as_ref().and_then(|d| d.artifact.as_ref());
        let rel = art.and_then(|a| a.path.clone()).or_else(|| super::paths::maven_path(&lib.name)).ok_or_else(|| anyhow!("Forge 函式庫路徑無效"))?;
        let jar = read(&mut zip, &format!("maven/{rel}"))?;
        Ok(ForgeInstaller { profile: vtext, id: vj.id, jar, jar_path: rel, jar_sha1: art.and_then(|a| a.sha1.clone()) })
    } else {
        let prof = read(&mut zip, "install_profile.json")?;
        let pj: serde_json::Value = serde_json::from_slice(&prof).context("install_profile.json 格式錯誤")?;
        let vi = pj.get("versionInfo").ok_or_else(|| anyhow!("install_profile.json 沒有 versionInfo"))?;
        let id = vi["id"].as_str().ok_or_else(|| anyhow!("Forge 設定檔沒有 id"))?.to_string();
        let coord = pj["install"]["path"].as_str().ok_or_else(|| anyhow!("install_profile.json 沒有 install.path"))?;
        let file = pj["install"]["filePath"].as_str().ok_or_else(|| anyhow!("install_profile.json 沒有 install.filePath"))?;
        let rel = super::paths::maven_path(coord).ok_or_else(|| anyhow!("Forge 座標無效"))?;
        let jar = read(&mut zip, file)?;
        Ok(ForgeInstaller { profile: serde_json::to_vec_pretty(vi)?, id, jar, jar_path: rel, jar_sha1: None })
    }
}

/// Install the recommended legacy Forge for `mc` (installer verified with the maven's .sha1).
pub async fn install_forge(ctx: &Ctx, mc: &str) -> Result<String> {
    let promos = net::get_bytes(&ctx.cl, "https://files.minecraftforge.net/net/minecraftforge/forge/promotions_slim.json", &ctx.cancel, 4 << 20)
        .await
        .context("無法取得 Forge 版本清單")?;
    let promos: serde_json::Value = serde_json::from_slice(&promos)?;
    let build = promos["promos"]
        .get(format!("{mc}-recommended"))
        .or_else(|| promos["promos"].get(format!("{mc}-latest")))
        .and_then(|v| v.as_str())
        .ok_or_else(|| anyhow!("Forge 沒有 {mc} 的版本"))?
        .to_string();
    let mut last = None;
    for cand in [format!("{mc}-{build}"), format!("{mc}-{build}-{mc}")] {
        let url = format!("https://maven.minecraftforge.net/net/minecraftforge/forge/{cand}/forge-{cand}-installer.jar");
        let Some(sha1) = net::companion_sha1(&ctx.cl, &url, &ctx.cancel).await else {
            last = Some(anyhow!("Forge 安裝檔 {cand} 沒有 sha1"));
            continue;
        };
        let bytes = match net::get_verified(&ctx.cl, &url, &sha1, &ctx.cancel, 64 << 20).await {
            Ok(b) => b,
            Err(e) => {
                last = Some(e);
                continue;
            }
        };
        let ForgeInstaller { profile, id, jar, jar_path: rel, jar_sha1 } = read_forge_installer(&bytes)?;
        if let Some(want) = jar_sha1.as_deref().and_then(Digest::sha1) {
            if util::hash_bytes(want.kind, &jar) != want.hex {
                bail!("Forge 安裝檔裡的 forge jar 雜湊不符");
            }
        }
        if !util::plain_file_name(&id) {
            bail!("Forge 設定檔 id 無效");
        }
        let jar_path = super::paths::join_rel(&ctx.game.libraries(), &rel).ok_or_else(|| anyhow!("Forge 路徑無效"))?;
        util::write_atomic(&jar_path, &jar)?;
        util::write_atomic(&ctx.game.version_json(&id), &profile)?;
        return Ok(id);
    }
    Err(last.unwrap_or_else(|| anyhow!("找不到 Forge {build} 的安裝檔")))
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The old launcher's finished installs count as installed (the list showed every version as not installed);
    /// half-finished ones and ones without their jar do not.
    #[test]
    fn old_launcher_installs_count_as_installed() {
        let d = util::tmp_dir("installed-old");
        let g = Game::new(d.clone());
        let put = |id: &str, files: &[&str]| {
            let dir = g.versions().join(id);
            std::fs::create_dir_all(&dir).unwrap();
            for f in files {
                std::fs::write(dir.join(f.replace("{id}", id)), b"{}").unwrap();
            }
        };
        put("1.21.1", &["{id}.json", "{id}.jar", ".s1mp1e-complete"]);
        put("fabric-loader-0.20.1-1.21.1", &["{id}.json", ".s1mp1e-complete"]);
        put("1.20.1", &["{id}.json", ".s1mp1e-complete"]);
        put("1.19.2", &["{id}.json", "{id}.jar"]);
        assert!(installed(&g, "1.21.1", true));
        assert!(installed(&g, "fabric-loader-0.20.1-1.21.1", false));
        // no client jar: not installed
        assert!(!installed(&g, "1.20.1", true));
        // no marker of either launcher: not installed
        assert!(!installed(&g, "1.19.2", true));
        assert!(!installed(&g, "26.3", true));
        assert!(!installed(&g, "..", false));
        // this launcher's own marker: only while the JSON is the one it checked
        mark_verified(&g, "1.19.2").unwrap();
        assert!(installed(&g, "1.19.2", true));
        std::fs::write(g.version_json("1.19.2"), b"{ }").unwrap();
        assert!(!installed(&g, "1.19.2", true));
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn loader_choice() {
        let stable = vec!["0.20.1".to_string(), "0.19.3".to_string(), "0.16.14".to_string()];
        // keep the installed one when it satisfies everything
        assert_eq!(choose_loader(&["0.16.14".into()], Some(&stable), &[vec![">=0.15".into()]]).unwrap(), ("0.16.14".into(), false));
        // a mod needs newer: install the newest stable that satisfies
        assert_eq!(choose_loader(&["0.16.14".into()], Some(&stable), &[vec![">=0.17.0".into()]]).unwrap(), ("0.20.1".into(), true));
        assert_eq!(choose_loader(&[], Some(&stable), &[vec!["<0.20".into()]]).unwrap(), ("0.19.3".into(), true));
        // an installed loader that is not a stable release is not used
        assert_eq!(choose_loader(&["0.21.0-beta.2".into()], Some(&stable), &[]).unwrap(), ("0.20.1".into(), true));
        // offline: whatever is installed and fits
        assert_eq!(choose_loader(&["0.20.1".into()], None, &[]).unwrap(), ("0.20.1".into(), false));
        assert!(choose_loader(&["0.16.14".into()], None, &[vec![">=0.17".into()]]).is_err());
        assert!(choose_loader(&[], Some(&stable), &[vec![">=1.0".into()]]).unwrap_err().contains(">=1.0"));
    }

    #[test]
    fn ornithe_rewrite_matches_the_old_launcher() {
        let meta = br#"{"id":"fabric-loader-0.19.3-1.8.9-ornithe-gen2","inheritsFrom":"1.8.9-vanilla","mainClass":"net.fabricmc.loader.impl.launch.knot.KnotClient",
            "arguments":{"jvm":["-Dfabric.gameVersion=1.8.9"],"game":[]},"libraries":[{"name":"net.fabricmc:fabric-loader:0.19.3","url":"https://maven.fabricmc.net/"}]}"#;
        let out: VersionJson = serde_json::from_slice(&rewrite_ornithe(meta).unwrap()).unwrap();
        assert_eq!(out.id, "fabric-loader-0.19.3-ornithe-1.8.9");
        assert_eq!(out.inherits_from.as_deref(), Some("1.8.9"));
        assert_eq!(out.java_version.unwrap().major_version, 25);
        assert_eq!(out.s1mp1e_exclude, vec!["org.lwjgl.lwjgl:".to_string()]);
        assert_eq!(out.libraries.len(), 1 + ORNITHE_UPGRADES.len());
        assert!(out.libraries.iter().any(|l| l.name == "org.apache.logging.log4j:log4j-core:2.19.0" && l.sha1.is_some()));
        let jvm = out.arguments.unwrap().jvm;
        assert_eq!(jvm.len(), 3);
    }

    #[test]
    fn forge_installer_both_layouts() {
        use std::io::Write;
        let o = zip::write::SimpleFileOptions::default();
        // modern layout: version.json + maven/
        let mut z = zip::ZipWriter::new(std::io::Cursor::new(Vec::new()));
        z.start_file("version.json", o).unwrap();
        z.write_all(br#"{"id":"1.12.2-forge-14.23.5.2859","inheritsFrom":"1.12.2","libraries":[{"name":"net.minecraftforge:forge:1.12.2-14.23.5.2859","downloads":{"artifact":{"path":"net/minecraftforge/forge/1.12.2-14.23.5.2859/forge-1.12.2-14.23.5.2859.jar","url":"","sha1":"a9993e364706816aba3e25717850c26c9cd0d89d"}}}]}"#).unwrap();
        z.start_file("maven/net/minecraftforge/forge/1.12.2-14.23.5.2859/forge-1.12.2-14.23.5.2859.jar", o).unwrap();
        z.write_all(b"abc").unwrap();
        let bytes = z.finish().unwrap().into_inner();
        let ForgeInstaller { id, jar, jar_path: rel, jar_sha1: sha1, .. } = read_forge_installer(&bytes).unwrap();
        assert_eq!(id, "1.12.2-forge-14.23.5.2859");
        assert_eq!(jar, b"abc");
        assert!(rel.ends_with("forge-1.12.2-14.23.5.2859.jar"));
        assert_eq!(sha1.as_deref(), Some("a9993e364706816aba3e25717850c26c9cd0d89d"));
        // legacy layout: install_profile.json with versionInfo, jar at the root
        let mut z = zip::ZipWriter::new(std::io::Cursor::new(Vec::new()));
        z.start_file("install_profile.json", o).unwrap();
        z.write_all(br#"{"install":{"path":"net.minecraftforge:forge:1.8.9-11.15.1.2318-1.8.9","filePath":"forge-1.8.9-universal.jar"},"versionInfo":{"id":"1.8.9-forge1.8.9-11.15.1.2318-1.8.9","inheritsFrom":"1.8.9"}}"#).unwrap();
        z.start_file("forge-1.8.9-universal.jar", o).unwrap();
        z.write_all(b"xyz").unwrap();
        let bytes = z.finish().unwrap().into_inner();
        let ForgeInstaller { profile, id, jar, jar_path: rel, .. } = read_forge_installer(&bytes).unwrap();
        assert_eq!(id, "1.8.9-forge1.8.9-11.15.1.2318-1.8.9");
        assert_eq!(jar, b"xyz");
        assert_eq!(rel, "net/minecraftforge/forge/1.8.9-11.15.1.2318-1.8.9/forge-1.8.9-11.15.1.2318-1.8.9.jar");
        assert!(serde_json::from_slice::<VersionJson>(&profile).is_ok());
    }
}
