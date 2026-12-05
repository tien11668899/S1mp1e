//! A launch in two steps: `plan` is a pure function (it writes nothing and reads only what it is given) that turns
//! the merged profile, the chosen Java, the identity and the settings into a command line; `apply` performs the side
//! effects the plan needs (instance folders, shared-folder junctions, options.txt, natives) while the caller holds the
//! version lock.

use super::junction;
use super::meta::{rules_allow, ArgEntry, Env, StringOrList};
use super::options;
use super::paths::Game;
use super::profile::{self, LibFile, Merged};
use super::util;
use super::GraphicsApi;
use anyhow::{anyhow, bail, Context, Result};
use std::collections::HashMap;
use std::io::Read;
use std::path::{Path, PathBuf};

// --------------------------------------------------------------------------------------------- JVM arguments

/// The one tokenizer for the player's JVM arguments: whitespace separates, "double quotes" group (and are removed).
pub fn split_jvm_args(s: &str) -> Result<Vec<String>, String> {
    let mut out = Vec::new();
    let mut cur = String::new();
    let (mut quoted, mut has) = (false, false);
    for ch in s.chars() {
        match ch {
            '"' => {
                quoted = !quoted;
                has = true;
            }
            c if c.is_whitespace() && !quoted => {
                if has {
                    out.push(std::mem::take(&mut cur));
                    has = false;
                }
            }
            c => {
                cur.push(c);
                has = true;
            }
        }
    }
    if quoted {
        return Err("JVM 參數的引號沒有成對".into());
    }
    if has {
        out.push(cur);
    }
    Ok(out)
}

/// Options the launcher owns (or that would undo a protection) cannot be overridden.
const DENIED: &[&str] = &[
    "-cp",
    "-classpath",
    "--class-path",
    "-jar",
    "-djava.library.path=",
    "-dlog4j.configurationfile=",
    "-dlog4j2.configurationfile=",
    "-dlog4j2.formatmsgnolookups=false",
    "-dcom.sun.jndi.ldap.object.trusturlcodebase=true",
    "-dcom.sun.jndi.rmi.object.trusturlcodebase=true",
    "-xx:errorfile=",
    "-djava.io.tmpdir=",
    "-dfile.encoding=",
    "-dstdout.encoding=",
    "-dstderr.encoding=",
    "-dsun.stdout.encoding=",
    "-dsun.stderr.encoding=",
];

/// Tokenize and check the player's JVM arguments. Errors are user-facing.
pub fn user_jvm_args(s: &str) -> Result<Vec<String>, String> {
    let tokens = split_jvm_args(s)?;
    for t in &tokens {
        if !t.starts_with('-') {
            return Err(format!("「{t}」不是 JVM 選項（必須以 - 開頭）"));
        }
        let lower = t.to_ascii_lowercase();
        if DENIED.iter().any(|d| if d.ends_with('=') { lower.starts_with(d) } else { lower == *d }) {
            return Err(format!("「{t}」由啟動器管理，不能自行設定"));
        }
        if t.chars().any(|c| c.is_control()) {
            return Err("JVM 參數含有控制字元".into());
        }
    }
    Ok(tokens)
}

// ------------------------------------------------------------------------------------------------------ plan

#[derive(Clone, Debug)]
pub struct Identity {
    pub name: String,
    /// without dashes
    pub uuid: String,
    pub token: String,
    /// "msa" or "legacy"
    pub user_type: String,
}

pub struct PlanInput<'a> {
    pub game: &'a Game,
    pub merged: &'a Merged,
    pub libs: &'a [LibFile],
    pub instance: PathBuf,
    pub natives_dir: PathBuf,
    pub java: PathBuf,
    pub memory_mb: u32,
    pub user_jvm: Vec<String>,
    /// measured JVM flags (performance pack)
    pub extra_jvm: Vec<String>,
    /// game arguments added after the version's own (window size, a server to join)
    pub extra_game: Vec<String>,
    pub identity: &'a Identity,
    pub jvmtmp: PathBuf,
    pub env: &'a Env,
    /// how a path is written on the command line (8.3 form for paths Java's ANSI command line cannot carry)
    pub path_text: &'a dyn Fn(&Path) -> String,
}

#[derive(Clone, Debug)]
pub struct Plan {
    pub java: PathBuf,
    pub args: Vec<String>,
    pub cwd: PathBuf,
    pub env: Vec<(String, String)>,
    /// legacy natives jars to extract (with their exclusions) into `natives_dir`
    pub natives: Vec<(PathBuf, Vec<String>)>,
    pub natives_dir: PathBuf,
    pub logging_config: Option<PathBuf>,
}

/// `${name}` → value, in one pass (a value is never substituted again); unknown names stay as they are.
pub fn substitute(s: &str, vars: &HashMap<&str, String>) -> String {
    let mut out = String::with_capacity(s.len());
    let mut rest = s;
    while let Some(i) = rest.find("${") {
        out.push_str(&rest[..i]);
        match rest[i + 2..].find('}') {
            Some(j) => {
                let key = &rest[i + 2..i + 2 + j];
                match vars.get(key) {
                    Some(v) => out.push_str(v),
                    None => out.push_str(&rest[i..i + 3 + j]),
                }
                rest = &rest[i + 3 + j..];
            }
            None => {
                out.push_str(&rest[i..]);
                rest = "";
            }
        }
    }
    out.push_str(rest);
    out
}

/// Arguments whose rules allow them here, flattened.
pub fn eval_args(entries: &[ArgEntry], env: &Env) -> Vec<String> {
    let mut out = Vec::new();
    for e in entries {
        match e {
            ArgEntry::Plain(s) => out.push(s.clone()),
            ArgEntry::Conditional { rules, value } => {
                if rules_allow(rules, env) {
                    match value {
                        StringOrList::One(s) => out.push(s.clone()),
                        StringOrList::Many(v) => out.extend(v.iter().cloned()),
                    }
                }
            }
        }
    }
    out
}

/// The game arguments that join `addr` ("host", "host:port", "[v6]:port") as the game starts: 1.20 and later take
/// `--quickPlayMultiplayer`, older versions `--server` / `--port`. Empty when the address is not a plain host name
/// or IP with an optional port (it comes from servers.dat: nothing that could read as another argument).
pub fn join_args(mc: &str, addr: &str) -> Vec<String> {
    let addr = addr.trim();
    let plain = !addr.is_empty()
        && addr.len() <= 255
        && !addr.starts_with('-')
        && addr.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | '_' | ':' | '[' | ']'));
    if !plain {
        return Vec::new();
    }
    let parts: Vec<u32> = mc.split('.').filter_map(|p| p.parse().ok()).collect();
    let quick_play = match parts.as_slice() {
        [1, minor, ..] => *minor >= 20,
        [major, ..] => *major > 1,
        _ => false,
    };
    if quick_play {
        return vec!["--quickPlayMultiplayer".into(), addr.into()];
    }
    // host and port: "[v6]:port", "host:port", or a host alone (25565)
    let (host, port) = if let Some(rest) = addr.strip_prefix('[') {
        match rest.split_once(']') {
            Some((h, tail)) => (h.to_string(), tail.strip_prefix(':').unwrap_or("")),
            None => return Vec::new(),
        }
    } else if let Some((h, p)) = addr.split_once(':').filter(|(_, p)| !p.contains(':')) {
        (h.to_string(), p)
    } else {
        (addr.to_string(), "")
    };
    let port: u16 = if port.is_empty() {
        25565
    } else {
        match port.parse() {
            Ok(p) if p > 0 => p,
            _ => return Vec::new(),
        }
    };
    if host.is_empty() {
        return Vec::new();
    }
    vec!["--server".into(), host, "--port".into(), port.to_string()]
}

/// The game arguments that open the world in `saves\<folder>` as the game starts: `--quickPlaySingleplayer` on 1.20
/// and later; empty for older versions or a folder name that is not a plain name.
pub fn world_args(mc: &str, folder: &str) -> Vec<String> {
    let parts: Vec<u32> = mc.split('.').filter_map(|p| p.parse().ok()).collect();
    let quick_play = match parts.as_slice() {
        [1, minor, ..] => *minor >= 20,
        [major, ..] => *major > 1,
        _ => false,
    };
    if !quick_play || folder.starts_with('-') || !super::util::plain_file_name(folder) {
        return Vec::new();
    }
    vec!["--quickPlaySingleplayer".into(), folder.into()]
}

pub fn plan(i: &PlanInput) -> Result<Plan, String> {
    let m = i.merged;
    let p = i.path_text;
    // classpath: every library jar (not the legacy natives to extract), then the client jar
    let mut cp: Vec<String> = i.libs.iter().filter(|f| f.extract.is_none()).map(|f| p(&f.path)).collect();
    cp.push(p(&i.game.version_jar(&m.base_id)));
    let classpath = cp.join(";");

    // log4j: refuse a vulnerable log4j-core without Mojang's patched configuration
    let l4j = profile::log4j_core_versions(i.libs);
    let vulnerable: Vec<&String> = l4j.iter().filter(|v| profile::log4j_vulnerable(v)).collect();
    let logging_config = m.logging.as_ref().and_then(|l| l.file.as_ref()).map(|f| i.game.log_config(&f.id));
    if !vulnerable.is_empty() && logging_config.is_none() {
        return Err(format!(
            "這個版本使用 log4j-core {}（有 Log4Shell 漏洞），而且沒有 Mojang 的修補設定，已拒絕啟動",
            vulnerable.iter().map(|s| s.as_str()).collect::<Vec<_>>().join("、")
        ));
    }

    let mut vars: HashMap<&str, String> = HashMap::new();
    vars.insert("auth_player_name", i.identity.name.clone());
    vars.insert("version_name", m.id.clone());
    vars.insert("game_directory", p(&i.instance));
    vars.insert("assets_root", p(&i.game.assets()));
    vars.insert("game_assets", p(&i.game.assets().join("virtual").join("legacy")));
    vars.insert("assets_index_name", m.assets_id.clone());
    vars.insert("auth_uuid", i.identity.uuid.clone());
    vars.insert("auth_access_token", i.identity.token.clone());
    vars.insert("auth_session", format!("token:{}:{}", i.identity.token, i.identity.uuid));
    vars.insert("clientid", String::new());
    vars.insert("auth_xuid", String::new());
    vars.insert("user_type", i.identity.user_type.clone());
    vars.insert("version_type", m.version_type.clone());
    vars.insert("user_properties", "{}".into());
    vars.insert("natives_directory", p(&i.natives_dir));
    vars.insert("launcher_name", "S1mp1e".into());
    vars.insert("launcher_version", env!("CARGO_PKG_VERSION").into());
    vars.insert("classpath", classpath.clone());
    vars.insert("library_directory", p(&i.game.libraries()));
    vars.insert("classpath_separator", ";".into());

    let mut args: Vec<String> = Vec::new();
    let user_xmx = i.user_jvm.iter().any(|a| a.starts_with("-Xmx"));
    let user_xms = i.user_jvm.iter().any(|a| a.starts_with("-Xms"));
    if !user_xmx {
        args.push(format!("-Xmx{}M", i.memory_mb));
    }
    if !user_xmx && !user_xms {
        args.push(format!("-Xms{}M", (i.memory_mb / 2).max(512).min(i.memory_mb)));
    }
    for prop in ["file.encoding", "stdout.encoding", "stderr.encoding", "sun.stdout.encoding", "sun.stderr.encoding"] {
        args.push(format!("-D{prop}=UTF-8"));
    }
    args.push(format!("-XX:ErrorFile={}", p(&i.instance.join("crash-reports")) + "\\hs_err_pid%p.log"));
    if let Some(cfg) = &logging_config {
        let arg = m.logging.as_ref().and_then(|l| l.argument.clone()).unwrap_or_else(|| "-Dlog4j.configurationFile=${path}".into());
        let mut v = HashMap::new();
        v.insert("path", p(cfg));
        args.push(substitute(&arg, &v));
    }
    if !vulnerable.is_empty() {
        args.push("-Dlog4j2.formatMsgNoLookups=true".into());
    }
    args.push(format!("-Djava.io.tmpdir={}", p(&i.jvmtmp)));
    args.extend(i.extra_jvm.iter().cloned());
    args.extend(i.user_jvm.iter().cloned());

    let version_jvm = eval_args(&m.jvm, i.env);
    if m.legacy_args.is_none() {
        args.extend(version_jvm.iter().map(|a| substitute(a, &vars)));
    } else {
        args.extend(version_jvm.iter().map(|a| substitute(a, &vars)));
        args.push(format!("-Djava.library.path={}", p(&i.natives_dir)));
        args.push("-cp".into());
        args.push(classpath);
    }
    args.push(m.main_class.clone());
    match &m.legacy_args {
        Some(legacy) => {
            args.extend(legacy.split_whitespace().map(|t| substitute(t, &vars)));
            args.extend(eval_args(&m.game, i.env).iter().map(|a| substitute(a, &vars)));
        }
        None => args.extend(eval_args(&m.game, i.env).iter().map(|a| substitute(a, &vars))),
    }
    args.extend(i.extra_game.iter().cloned());

    let tmp = p(&i.jvmtmp);
    Ok(Plan {
        java: i.java.clone(),
        args,
        cwd: i.instance.clone(),
        env: vec![("TEMP".into(), tmp.clone()), ("TMP".into(), tmp)],
        natives: i.libs.iter().filter_map(|f| f.extract.clone().map(|ex| (f.path.clone(), ex))).collect(),
        natives_dir: i.natives_dir.clone(),
        logging_config,
    })
}

/// A content-named natives folder: `versions/<id>/natives-<hash>` (a running game never sees it change).
pub fn natives_dir(game: &Game, id: &str, libs: &[LibFile]) -> PathBuf {
    let mut key = String::new();
    for f in libs.iter().filter(|f| f.extract.is_some()) {
        key.push_str(&f.path.to_string_lossy());
        key.push('|');
        key.push_str(f.hash.as_ref().map(|h| h.hex.as_str()).unwrap_or(""));
        key.push('\n');
    }
    let h = util::hash_bytes(util::HashKind::Sha1, key.as_bytes());
    game.version_dir(id).join(format!("natives-{}", &h[..12]))
}

/// The path as Java should see it: unchanged when ASCII, else its 8.3 short form when Windows has one.
pub fn path_text(p: &Path) -> String {
    let s = p.to_string_lossy().into_owned();
    if s.is_ascii() {
        return s;
    }
    short_path(p).filter(|x| x.is_ascii()).unwrap_or(s)
}

#[cfg(windows)]
fn short_path(p: &Path) -> Option<String> {
    use windows::core::HSTRING;
    use windows::Win32::Storage::FileSystem::GetShortPathNameW;
    let long = HSTRING::from(p);
    // SAFETY: first call asks for the size, second fills a buffer of that size.
    unsafe {
        let n = GetShortPathNameW(&long, None);
        if n == 0 {
            return None;
        }
        let mut buf = vec![0u16; n as usize];
        let got = GetShortPathNameW(&long, Some(&mut buf));
        if got == 0 || got as usize >= buf.len() {
            return None;
        }
        Some(String::from_utf16_lossy(&buf[..got as usize]))
    }
}

#[cfg(not(windows))]
fn short_path(_p: &Path) -> Option<String> {
    None
}

// ------------------------------------------------------------------------------------------------------- apply

#[derive(Debug, Default)]
pub struct Applied {
    /// where options.txt was seeded from
    pub seeded_from: Option<PathBuf>,
    /// the graphics backend written into options.txt ("opengl"/"vulkan")
    pub graphics_written: Option<String>,
    /// notes for the player (merged folders)
    pub notes: Vec<String>,
}

/// The folders every version shares through junctions; everything else stays per version.
pub const SHARED: [&str; 3] = ["saves", "resourcepacks", "shaderpacks"];

/// Side effects of a plan. Requires the version lock.
pub fn apply(game: &Game, mc: &str, plan: &Plan, graphics: GraphicsApi, jvmtmp: &Path) -> Result<Applied> {
    let mut out = Applied::default();
    let inst = &plan.cwd;
    for d in [inst.clone(), inst.join("mods"), inst.join("crash-reports"), jvmtmp.to_path_buf()] {
        std::fs::create_dir_all(&d).with_context(|| format!("無法建立 {}", d.display()))?;
    }
    for name in SHARED {
        match junction::ensure(&inst.join(name), &game.root.join(name))? {
            junction::Outcome::Merged(n) if n > 0 => out.notes.push(format!("已把 {mc} 的 {name} 裡的 {n} 個項目移到共用資料夾")),
            _ => {}
        }
    }
    // The S1mp1e mod keeps its in-game settings (HUD, crosshair, glass…) in `<.minecraft>\s1mp1e-mods\modules.json`,
    // found two levels above the game folder (S1mp1eConfig.sharedFile: instances\<mc> → instances → .minecraft).
    // Our instances sit one level deeper (`s1mp1e\instances\<mc>`): `s1mp1e\s1mp1e-mods` points at the shared folder,
    // or every version would start from the defaults with a settings file of its own.
    if let Some(own) = inst.parent().and_then(|p| p.parent()) {
        if let Err(e) = junction::ensure(&own.join("s1mp1e-mods"), &game.root.join("s1mp1e-mods")) {
            out.notes.push(format!("S1mp1e 的遊戲內設定無法和其他版本共用：{e:#}"));
        }
    }
    let carried = adopt_old_instance(game, mc, inst).context("無法帶入舊啟動器的遊戲設定")?;
    if !carried.is_empty() {
        out.notes.push(format!("已從舊啟動器的 {mc} 帶入：{}", carried.join("、")));
    }
    out.seeded_from = options::seed_new_instance(game, mc, inst).context("無法建立 options.txt")?;
    if super::versions::is_26x(mc) && graphics != GraphicsApi::Default {
        let backend = if graphics == GraphicsApi::Vulkan { "vulkan" } else { "opengl" };
        let path = inst.join("options.txt");
        let old = match std::fs::read(&path) {
            Ok(b) => b,
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => Vec::new(),
            Err(e) => bail!("無法讀取 {}：{e}", path.display()),
        };
        if let Some(new) = options::with_graphics_backend(&old, backend) {
            util::write_atomic(&path, &new).with_context(|| format!("無法寫入 {}", path.display()))?;
        }
        out.graphics_written = Some(backend.into());
    }
    extract_natives(&plan.natives, &plan.natives_dir)?;
    Ok(out)
}

/// First use of a version here: copy the old launcher's same-version game settings (options, server list, mod
/// configs) into the new instance. The old instance is only read; nothing that exists is overwritten; once per
/// instance. Returns what was carried over.
pub fn adopt_old_instance(game: &Game, mc: &str, inst: &Path) -> Result<Vec<String>> {
    let marker = inst.join(".s1mp1e").join("old-instance-copied");
    if marker.exists() {
        return Ok(Vec::new());
    }
    let old = game.old_instances().join(mc);
    let mut carried = Vec::new();
    if old.is_dir() && !util::same_path(&old, inst) {
        for name in ["options.txt", "optionsof.txt", "optionsshaders.txt", "servers.dat"] {
            let (src, dst) = (old.join(name), inst.join(name));
            if src.is_file() && !dst.exists() {
                util::write_atomic(&dst, &std::fs::read(&src)?)?;
                carried.push(name.to_string());
            }
        }
        let mut budget: u64 = 64 << 20;
        let n = copy_missing(&old.join("config"), &inst.join("config"), 0, &mut budget)?;
        if n > 0 {
            carried.push(format!("config（{n} 個檔案）"));
        }
    }
    util::write_atomic(&marker, util::now_secs().to_string().as_bytes())?;
    Ok(carried)
}

/// Copy the files of `from` that `to` lacks (no links followed, bounded depth and size).
fn copy_missing(from: &Path, to: &Path, depth: u32, budget: &mut u64) -> Result<usize> {
    let Ok(rd) = std::fs::read_dir(from) else { return Ok(0) };
    if depth > 12 {
        return Ok(0);
    }
    let mut n = 0;
    for e in rd.flatten() {
        let Ok(ft) = e.file_type() else { continue };
        let (src, dst) = (e.path(), to.join(e.file_name()));
        if ft.is_symlink() {
            continue; // links and junctions stay behind
        }
        if ft.is_dir() {
            n += copy_missing(&src, &dst, depth + 1, budget)?;
        } else if ft.is_file() && !dst.exists() {
            let len = e.metadata().map(|m| m.len()).unwrap_or(0);
            if len > *budget {
                continue;
            }
            *budget -= len;
            util::write_atomic(&dst, &std::fs::read(&src)?)?;
            n += 1;
        }
    }
    Ok(n)
}

/// Extract the legacy natives jars into `dir` (once; the folder is content-named). A damaged jar is an error.
pub fn extract_natives(jars: &[(PathBuf, Vec<String>)], dir: &Path) -> Result<()> {
    let done = dir.join(".s1mp1e-complete");
    if done.exists() {
        return Ok(());
    }
    let tmp = util::temp_sibling(dir, "tmp");
    std::fs::create_dir_all(&tmp)?;
    let result = (|| -> Result<()> {
        for (jar, excludes) in jars {
            let f = std::fs::File::open(jar).with_context(|| format!("找不到 natives {}", jar.display()))?;
            let mut zip = zip::ZipArchive::new(f).with_context(|| format!("natives 檔案損毀：{}", jar.display()))?;
            for n in 0..zip.len() {
                let mut e = zip.by_index(n)?;
                let name = e.name().to_string();
                if e.is_dir() || excludes.iter().any(|x| name.starts_with(x.as_str())) {
                    continue;
                }
                let Some(rel) = e.enclosed_name() else { continue };
                let out = tmp.join(rel);
                if let Some(parent) = out.parent() {
                    std::fs::create_dir_all(parent)?;
                }
                let mut buf = Vec::new();
                e.read_to_end(&mut buf).with_context(|| format!("natives 檔案損毀：{}", jar.display()))?;
                std::fs::write(&out, &buf)?;
            }
        }
        std::fs::write(tmp.join(".s1mp1e-complete"), b"")?;
        if dir.exists() {
            std::fs::remove_dir_all(dir).with_context(|| format!("無法清除 {}", dir.display()))?;
        }
        util::rename_retry(&tmp, dir)?;
        Ok(())
    })();
    if result.is_err() {
        let _ = std::fs::remove_dir_all(&tmp);
    }
    result
}

/// After the game: the graphics backend options.txt now names, if the player changed it in game.
pub fn graphics_after(instance: &Path, written: &str) -> Option<GraphicsApi> {
    let text = std::fs::read(instance.join("options.txt")).ok()?;
    let now = options::graphics_backend_of(&text)?;
    if now == written {
        return None;
    }
    match now.as_str() {
        "vulkan" => Some(GraphicsApi::Vulkan),
        "opengl" => Some(GraphicsApi::OpenGl),
        _ => None,
    }
}

/// Resolve the profile and its library files from the game folder.
pub fn resolve(game: &Game, id: &str) -> Result<(Merged, Vec<LibFile>)> {
    let chain = profile::read_chain(game, id)?;
    let merged = profile::merge(&chain)?;
    let libs = profile::library_files(game, &merged.libraries, &Env::windows_x64())?;
    if libs.iter().any(|f| !f.path.is_file()) {
        let missing: Vec<String> = libs.iter().filter(|f| !f.path.is_file()).map(|f| f.name.clone()).take(3).collect();
        return Err(anyhow!("缺少函式庫：{}", missing.join("、")));
    }
    Ok((merged, libs))
}

#[cfg(test)]
mod tests {
    use super::super::meta::VersionJson;
    use super::*;

    #[test]
    fn jvm_argument_tokenizer_and_rules() {
        assert_eq!(split_jvm_args(r#"-Xss2m  -Dpath="C:\My Folder\x" -XX:+UseG1GC"#).unwrap(), vec!["-Xss2m", r"-Dpath=C:\My Folder\x", "-XX:+UseG1GC"]);
        assert!(split_jvm_args("   ").unwrap().is_empty());
        assert!(split_jvm_args(r#"-Dx="open"#).is_err());
        assert!(user_jvm_args("-XX:+UseZGC -Xmx6G").is_ok());
        assert!(user_jvm_args("-cp evil.jar").is_err());
        assert!(user_jvm_args("-Dlog4j.configurationFile=x.xml").is_err());
        assert!(user_jvm_args("-Dlog4j2.formatMsgNoLookups=false").is_err());
        assert!(user_jvm_args("notanoption").is_err());
        assert!(user_jvm_args("@args.txt").is_err());
        assert!(user_jvm_args("-XX:ErrorFile=C:\\x.log").is_err());
    }

    #[test]
    fn substitution_is_single_pass() {
        let mut v = HashMap::new();
        v.insert("a", "${b}".to_string());
        v.insert("b", "B".to_string());
        assert_eq!(substitute("x=${a} y=${b} z=${c} ${", &v), "x=${b} y=B z=${c} ${");
    }

    fn merged(json_child: Option<&str>, json_base: &str) -> Merged {
        let mut chain: Vec<VersionJson> = Vec::new();
        if let Some(c) = json_child {
            chain.push(serde_json::from_str(c).unwrap());
        }
        chain.push(serde_json::from_str(json_base).unwrap());
        profile::merge(&chain).unwrap()
    }

    const MODERN: &str = r#"{"id":"26.3","type":"release","mainClass":"net.minecraft.client.main.Main",
        "javaVersion":{"component":"java-runtime-epsilon","majorVersion":25},"assetIndex":{"id":"34","url":"u"},
        "logging":{"client":{"argument":"-Dlog4j.configurationFile=${path}","file":{"id":"client-1.21.2.xml","url":"u"}}},
        "arguments":{
          "jvm":[{"rules":[{"action":"allow","os":{"name":"osx"}}],"value":["-XstartOnFirstThread"]},
                 {"rules":[{"action":"allow","os":{"name":"windows"}}],"value":"-XX:HeapDumpPath=MojangTricksIntelDriversForPerformance_javaw.exe_minecraft.exe.heapdump"},
                 {"rules":[{"action":"allow","os":{"arch":"x86"}}],"value":["-Xss1M"]},
                 "-Djava.library.path=${natives_directory}","-cp","${classpath}"],
          "game":["--username","${auth_player_name}","--uuid","${auth_uuid}","--accessToken","${auth_access_token}","--versionType","${version_type}",
                  {"rules":[{"action":"allow","features":{"is_demo_user":true}}],"value":"--demo"},
                  {"rules":[{"action":"allow","features":{"has_custom_resolution":true}}],"value":["--width","${resolution_width}"]}]},
        "libraries":[{"name":"org.apache.logging.log4j:log4j-core:2.24.1","downloads":{"artifact":{"path":"l/core.jar","url":"u","size":1}}}]}"#;

    fn input<'a>(game: &'a Game, m: &'a Merged, libs: &'a [LibFile], id: &'a Identity, env: &'a Env, pt: &'a dyn Fn(&Path) -> String) -> PlanInput<'a> {
        PlanInput {
            game,
            merged: m,
            libs,
            instance: game.instance("26.3"),
            natives_dir: game.version_dir("26.3").join("natives-x"),
            java: PathBuf::from(r"C:\g\s1mp1e-runtimes\java-runtime-epsilon\bin\javaw.exe"),
            memory_mb: 4096,
            user_jvm: vec![],
            extra_jvm: vec![],
            extra_game: vec![],
            identity: id,
            jvmtmp: PathBuf::from(r"C:\Users\u\AppData\Local\S1mp1e\jvmtmp"),
            env,
            path_text: pt,
        }
    }

    #[test]
    fn world_arguments() {
        assert_eq!(world_args("26.3", "New World"), vec!["--quickPlaySingleplayer", "New World"]);
        assert_eq!(world_args("1.21.1", "生存島"), vec!["--quickPlaySingleplayer", "生存島"]);
        assert!(world_args("1.8.9", "New World").is_empty());
        assert!(world_args("26.3", "../x").is_empty());
        assert!(world_args("26.3", "--demo").is_empty());
    }

    #[test]
    fn join_arguments() {
        assert_eq!(join_args("26.3", "mc.example.com"), vec!["--quickPlayMultiplayer", "mc.example.com"]);
        assert_eq!(join_args("1.20.1", "1.2.3.4:25570"), vec!["--quickPlayMultiplayer", "1.2.3.4:25570"]);
        assert_eq!(join_args("1.8.9", "mc.example.com"), vec!["--server", "mc.example.com", "--port", "25565"]);
        assert_eq!(join_args("1.12.2", "play.x.net:19132"), vec!["--server", "play.x.net", "--port", "19132"]);
        assert_eq!(join_args("1.19.2", "[::1]:25566"), vec!["--server", "::1", "--port", "25566"]);
        // nothing that could read as another argument or carry spaces
        assert!(join_args("26.3", "--demo").is_empty());
        assert!(join_args("26.3", "a b").is_empty());
        assert!(join_args("1.8.9", "host:99999").is_empty());
        assert!(join_args("26.3", "").is_empty());
    }

    #[test]
    fn modern_plan() {
        let game = Game::new(PathBuf::from(r"C:\g"));
        let m = merged(None, MODERN);
        let libs = profile::library_files(&game, &m.libraries, &Env::windows_x64()).unwrap();
        let id = Identity { name: "Steve".into(), uuid: "0123".into(), token: "tok-secret".into(), user_type: "msa".into() };
        let env = Env::windows_x64();
        let pt = |p: &Path| p.to_string_lossy().into_owned();
        let plan = plan(&input(&game, &m, &libs, &id, &env, &pt)).unwrap();
        let a = &plan.args;
        let has = |s: &str| a.iter().any(|x| x == s);
        assert!(has("-Xmx4096M") && has("-Xms2048M"));
        for p in ["file.encoding", "stdout.encoding", "stderr.encoding", "sun.stdout.encoding", "sun.stderr.encoding"] {
            assert!(has(&format!("-D{p}=UTF-8")), "{p}");
        }
        assert!(has(r"-XX:ErrorFile=C:\g\s1mp1e\instances\26.3\crash-reports\hs_err_pid%p.log"), "{a:?}");
        assert!(has(r"-Dlog4j.configurationFile=C:\g\assets\log_configs\client-1.21.2.xml"));
        assert!(has(r"-Djava.io.tmpdir=C:\Users\u\AppData\Local\S1mp1e\jvmtmp"));
        // argument rules: windows yes, osx and x86 no, features no
        assert!(a.iter().any(|x| x.starts_with("-XX:HeapDumpPath=")));
        assert!(!has("-XstartOnFirstThread") && !has("-Xss1M") && !has("--demo") && !has("--width"));
        let cp = a.iter().position(|x| x == "-cp").unwrap();
        assert!(a[cp + 1].ends_with(r"C:\g\versions\26.3\26.3.jar"));
        let main = a.iter().position(|x| x == "net.minecraft.client.main.Main").unwrap();
        assert!(cp < main);
        assert_eq!(a[main + 1..main + 3], ["--username".to_string(), "Steve".to_string()]);
        assert!(has("tok-secret") && has("release"));
        assert_eq!(plan.env[0].0, "TEMP");
        // the player's -Xmx replaces ours (and no -Xms above it)
        let mut i2 = input(&game, &m, &libs, &id, &env, &pt);
        i2.user_jvm = vec!["-Xmx2G".into()];
        let a2 = super::plan(&i2).unwrap().args;
        assert!(!a2.iter().any(|x| x.starts_with("-Xmx4096") || x.starts_with("-Xms")));
    }

    #[test]
    fn legacy_plan_and_log4j_refusal() {
        let game = Game::new(PathBuf::from(r"C:\g"));
        let base = r#"{"id":"1.8.9","mainClass":"net.minecraft.client.main.Main","minecraftArguments":"--username ${auth_player_name} --accessToken ${auth_access_token} --userType ${user_type}","assets":"1.8",
            "logging":{"client":{"argument":"-Dlog4j.configurationFile=${path}","file":{"id":"client-1.7.xml","url":"u"}}},
            "libraries":[{"name":"org.apache.logging.log4j:log4j-core:2.0-beta9","downloads":{"artifact":{"path":"l/c.jar","url":"u","size":1}}}]}"#;
        let m = merged(None, base);
        let libs = profile::library_files(&game, &m.libraries, &Env::windows_x64()).unwrap();
        let id = Identity { name: "Steve".into(), uuid: "0123".into(), token: "0".into(), user_type: "legacy".into() };
        let env = Env::windows_x64();
        let pt = |p: &Path| p.to_string_lossy().into_owned();
        let plan = plan(&input(&game, &m, &libs, &id, &env, &pt)).unwrap();
        let a = &plan.args;
        assert!(a.iter().any(|x| x.starts_with("-Djava.library.path=")));
        assert!(a.iter().any(|x| x == "-Dlog4j2.formatMsgNoLookups=true"), "old log4j gets the extra switch too");
        assert!(a.iter().any(|x| x.ends_with("client-1.7.xml")));
        let main = a.iter().position(|x| x == "net.minecraft.client.main.Main").unwrap();
        assert_eq!(a[main + 1..], ["--username", "Steve", "--accessToken", "0", "--userType", "legacy"].map(String::from));

        // the same log4j without a logging config: refused
        let no_cfg = base.replace(r#""logging":{"client":{"argument":"-Dlog4j.configurationFile=${path}","file":{"id":"client-1.7.xml","url":"u"}}},"#, "");
        let m = merged(None, &no_cfg);
        let err = super::plan(&input(&game, &m, &libs, &id, &env, &pt)).unwrap_err();
        assert!(err.contains("Log4Shell"), "{err}");
    }

    #[test]
    fn apply_shares_folders_and_the_s1mp1e_settings() {
        let d = util::tmp_dir("apply");
        let game = Game::new(d.clone());
        std::fs::create_dir_all(game.root.join("s1mp1e-mods")).unwrap();
        std::fs::write(game.root.join("s1mp1e-mods").join("modules.json"), b"{\"hud\":1}").unwrap();
        let m = merged(None, MODERN);
        let libs = profile::library_files(&game, &m.libraries, &Env::windows_x64()).unwrap();
        let id = Identity { name: "Steve".into(), uuid: "0123".into(), token: "t".into(), user_type: "msa".into() };
        let env = Env::windows_x64();
        let pt = |p: &Path| p.to_string_lossy().into_owned();
        let plan = plan(&input(&game, &m, &libs, &id, &env, &pt)).unwrap();
        apply(&game, "26.3", &plan, GraphicsApi::Default, &d.join("jvmtmp")).unwrap();
        // what the S1mp1e mod sees from its game folder: instances\26.3 → instances → s1mp1e → s1mp1e-mods
        let seen = plan.cwd.parent().unwrap().parent().unwrap().join("s1mp1e-mods").join("modules.json");
        assert_eq!(std::fs::read(&seen).unwrap(), b"{\"hud\":1}");
        for name in SHARED {
            assert!(plan.cwd.join(name).is_dir(), "{name}");
        }
        // a second launch leaves the links as they are
        apply(&game, "26.3", &plan, GraphicsApi::Default, &d.join("jvmtmp")).unwrap();
        assert!(seen.is_file());
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn old_instance_settings_are_carried_once() {
        let d = util::tmp_dir("adopt");
        let game = Game::new(d.clone());
        let old = game.old_instances().join("26.3");
        std::fs::create_dir_all(old.join("config").join("sub")).unwrap();
        std::fs::write(old.join("options.txt"), b"key_key.jump:key.keyboard.space\n").unwrap();
        std::fs::write(old.join("servers.dat"), b"\x0a\x00\x00").unwrap();
        std::fs::write(old.join("config").join("sodium-options.json"), b"{\"old\":1}").unwrap();
        std::fs::write(old.join("config").join("sub").join("x.txt"), b"x").unwrap();
        let inst = game.instance("26.3");
        std::fs::create_dir_all(inst.join("config")).unwrap();
        std::fs::write(inst.join("config").join("sodium-options.json"), b"{\"new\":1}").unwrap();
        let carried = adopt_old_instance(&game, "26.3", &inst).unwrap();
        assert_eq!(carried.len(), 3, "{carried:?}"); // options.txt, servers.dat, config (1 file)
        assert_eq!(std::fs::read(inst.join("config").join("sodium-options.json")).unwrap(), b"{\"new\":1}", "never overwritten");
        assert_eq!(std::fs::read(inst.join("config").join("sub").join("x.txt")).unwrap(), b"x");
        assert!(old.join("options.txt").exists(), "the old instance is only read");
        std::fs::remove_file(inst.join("servers.dat")).unwrap();
        assert!(adopt_old_instance(&game, "26.3", &inst).unwrap().is_empty(), "once per instance");
        assert!(!inst.join("servers.dat").exists());
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn natives_extract_and_name() {
        let d = util::tmp_dir("natives");
        let jar = d.join("n.jar");
        {
            use std::io::Write;
            let mut z = zip::ZipWriter::new(std::fs::File::create(&jar).unwrap());
            let o = zip::write::SimpleFileOptions::default();
            z.start_file("lwjgl64.dll", o).unwrap();
            z.write_all(b"dll").unwrap();
            z.start_file("META-INF/MANIFEST.MF", o).unwrap();
            z.write_all(b"m").unwrap();
            z.start_file("../escape.dll", o).unwrap();
            z.write_all(b"x").unwrap();
            z.finish().unwrap();
        }
        let out = d.join("natives-abc");
        extract_natives(&[(jar.clone(), vec!["META-INF/".into()])], &out).unwrap();
        assert_eq!(std::fs::read(out.join("lwjgl64.dll")).unwrap(), b"dll");
        assert!(!out.join("META-INF").exists() && !d.join("escape.dll").exists());
        extract_natives(&[(jar, vec![])], &out).unwrap(); // already complete: untouched
        std::fs::write(d.join("bad.jar"), b"not a zip").unwrap();
        assert!(extract_natives(&[(d.join("bad.jar"), vec![])], &d.join("natives-bad")).is_err());
        assert!(!d.join("natives-bad").exists());
        let game = Game::new(d.clone());
        let lf =
            |p: &str, ex: bool| LibFile { name: "n".into(), path: PathBuf::from(p), url: String::new(), hash: None, size: None, extract: ex.then(Vec::new) };
        let a = natives_dir(&game, "1.8.9", &[lf("a.jar", true)]);
        let b = natives_dir(&game, "1.8.9", &[lf("b.jar", true)]);
        assert_ne!(a, b);
        assert_eq!(natives_dir(&game, "1.8.9", &[lf("a.jar", true), lf("c.jar", false)]), a, "classpath jars do not change the name");
        assert_eq!(path_text(Path::new(r"C:\plain")), r"C:\plain");
        let _ = std::fs::remove_dir_all(&d);
    }
}
