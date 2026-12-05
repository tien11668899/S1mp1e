//! A version JSON collapsed across its `inheritsFrom` chain (depth-limited, cycle-checked), and the concrete
//! library files it needs on Windows x64.
//!
//! Library merge rules (from the old launch.rs `resolve`, which the audit calls correct): child first; the dedupe key
//! includes the classifier and the version; a Fabric/Ornithe child replaces the parent's library of the same
//! group:artifact[:classifier]; `s1mp1eExclude` prefixes are dropped from the whole chain. Natives: only the x64
//! Windows classifier is used; LWJGL 3 style `…:natives-windows` libraries stay on the classpath (LWJGL unpacks them
//! itself); legacy `natives` maps are extracted, with `${arch}` = 64.

use super::meta::*;
use super::paths::{join_rel, maven_path, Game};
use super::util::Digest;
use anyhow::{anyhow, bail, Context, Result};
use std::collections::HashSet;
use std::path::PathBuf;

pub const MAX_DEPTH: usize = 8;

pub fn read_json(game: &Game, id: &str) -> Result<VersionJson> {
    let p = game.version_json(id);
    let bytes = std::fs::read(&p).with_context(|| format!("找不到版本資料 {}", p.display()))?;
    serde_json::from_slice(&bytes).with_context(|| format!("版本資料損毀：{}", p.display()))
}

/// The chain child → … → vanilla base, read from the game folder.
pub fn read_chain(game: &Game, id: &str) -> Result<Vec<VersionJson>> {
    let mut chain = Vec::new();
    let mut seen = HashSet::new();
    let mut cur = id.to_string();
    loop {
        if !seen.insert(cur.clone()) {
            bail!("版本 {id} 的 inheritsFrom 形成迴圈（{cur}）");
        }
        if chain.len() >= MAX_DEPTH {
            bail!("版本 {id} 的 inheritsFrom 超過 {MAX_DEPTH} 層");
        }
        let vj = read_json(game, &cur)?;
        let parent = vj.inherits_from.clone();
        chain.push(vj);
        match parent {
            Some(p) => cur = p,
            None => break,
        }
    }
    Ok(chain)
}

#[derive(Clone, Debug)]
pub struct Merged {
    /// the profile launched (child id)
    pub id: String,
    /// the vanilla root that owns the client jar and assets
    pub base_id: String,
    pub main_class: String,
    pub libraries: Vec<Library>,
    pub assets_id: String,
    pub java: JavaVersion,
    /// modern arguments (base first, children appended); for a legacy base: the children's extra arguments
    pub jvm: Vec<ArgEntry>,
    pub game: Vec<ArgEntry>,
    /// the legacy `minecraftArguments` string (closest to the child), when the base is pre-1.13
    pub legacy_args: Option<String>,
    /// `logging.client` (closest to the child that names a file; an empty `logging: {}` does not hide the base's)
    pub logging: Option<LoggingClient>,
    pub version_type: String,
}

pub fn merge(chain: &[VersionJson]) -> Result<Merged> {
    let (Some(child), Some(base)) = (chain.first(), chain.last()) else { return Err(anyhow!("空的版本資料")) };
    let main_class = chain.iter().find_map(|v| v.main_class.clone()).ok_or_else(|| anyhow!("版本資料沒有 mainClass"))?;
    let java = chain.iter().find_map(|v| v.java_version.clone()).unwrap_or(JavaVersion { component: "jre-legacy".into(), major_version: 8 });
    let assets_id = base.asset_index.as_ref().map(|a| a.id.clone()).or_else(|| base.assets.clone()).unwrap_or_else(|| "legacy".into());

    // ---- libraries
    let exclude: Vec<String> = chain.iter().flat_map(|v| v.s1mp1e_exclude.iter().cloned()).collect();
    let fabric_child = child.id.starts_with("fabric-loader-");
    let ga = |name: &str| -> String { name.split(':').take(2).collect::<Vec<_>>().join(":") };
    let gac = |name: &str| -> String {
        let p: Vec<&str> = name.split(':').collect();
        match p.as_slice() {
            [g, a, _, c, ..] => format!("{g}:{a}:{c}"),
            [g, a, ..] => format!("{g}:{a}"),
            _ => name.to_string(),
        }
    };
    let mut libraries = Vec::new();
    let mut seen = HashSet::new();
    let mut child_ga: HashSet<String> = HashSet::new();
    let mut child_gac: HashSet<String> = HashSet::new();
    for (depth, vj) in chain.iter().enumerate() {
        for lib in &vj.libraries {
            if exclude.iter().any(|e| lib.name.starts_with(e.as_str())) {
                continue;
            }
            if depth > 0 && lib.natives.is_none() {
                if !exclude.is_empty() && child_ga.contains(&ga(&lib.name)) {
                    continue;
                }
                if fabric_child && child_gac.contains(&gac(&lib.name)) {
                    continue;
                }
            }
            let parts: Vec<&str> = lib.name.split(':').collect();
            let mut key = match parts.as_slice() {
                [g, a, v, c, ..] => format!("{g}:{a}:{c}:{v}"),
                [g, a, v, ..] => format!("{g}:{a}:{v}"),
                _ => lib.name.clone(),
            };
            if lib.natives.is_some() {
                key.push_str("!natives");
            }
            if seen.insert(key) {
                libraries.push(lib.clone());
            }
        }
        for lib in &vj.libraries {
            if lib.natives.is_none() {
                child_ga.insert(ga(&lib.name));
                child_gac.insert(gac(&lib.name));
            }
        }
    }

    // ---- arguments
    let mut jvm = Vec::new();
    let mut game = Vec::new();
    for vj in chain.iter().rev() {
        if let Some(a) = &vj.arguments {
            jvm.extend(a.jvm.iter().cloned());
            game.extend(a.game.iter().cloned());
        }
    }
    let legacy_args = if base.arguments.is_none() { chain.iter().find_map(|v| v.minecraft_arguments.clone()) } else { None };
    if base.arguments.is_some() && legacy_args.is_none() && jvm.is_empty() && game.is_empty() {
        bail!("版本資料沒有啟動參數");
    }
    if base.arguments.is_none() && legacy_args.is_none() {
        bail!("版本資料沒有啟動參數");
    }

    let logging = chain.iter().filter_map(|v| v.logging.as_ref().and_then(|l| l.client.clone())).find(|c| c.file.is_some());

    Ok(Merged {
        id: child.id.clone(),
        base_id: base.id.clone(),
        main_class,
        libraries,
        assets_id,
        java,
        jvm,
        game,
        legacy_args,
        logging,
        version_type: base.kind.clone().unwrap_or_else(|| "release".into()),
    })
}

/// One library file on disk.
#[derive(Clone, Debug, PartialEq)]
pub struct LibFile {
    pub name: String,
    pub path: PathBuf,
    /// empty: the file comes out of an installer and must already be there
    pub url: String,
    pub hash: Option<Digest>,
    pub size: Option<u64>,
    /// Some(excludes): a legacy natives jar to extract; None: a classpath entry
    pub extract: Option<Vec<String>>,
}

/// The x64 Windows natives classifier? (`natives-windows`, never `-arm64` / `-x86`, never another OS.)
pub fn is_x64_windows_natives(classifier: &str) -> bool {
    matches!(classifier, "natives-windows" | "natives-windows-64" | "natives-windows-x64" | "natives-windows-x86_64")
}

/// Every library file the merged profile needs on this machine, classpath order preserved.
pub fn library_files(game: &Game, libs: &[Library], env: &Env) -> Result<Vec<LibFile>> {
    let root = game.libraries();
    let rel_path = |rel: &str| join_rel(&root, rel).ok_or_else(|| anyhow!("函式庫路徑無效：{rel}"));
    let mut out: Vec<LibFile> = Vec::new();
    for lib in libs {
        if !rules_allow(&lib.rules, env) || lib.clientreq == Some(false) {
            continue;
        }
        let parts: Vec<&str> = lib.name.split(':').collect();
        if let Some(cls) = parts.get(3) {
            if cls.starts_with("natives-") && !is_x64_windows_natives(cls) {
                continue; // arm64 / x86 / other OS builds of LWJGL 3 style natives
            }
        }
        let sha = |s: &Option<String>| s.as_deref().and_then(Digest::sha1);
        match &lib.downloads {
            Some(dl) => {
                if let Some(a) = &dl.artifact {
                    let rel = a.path.clone().or_else(|| maven_path(&lib.name)).ok_or_else(|| anyhow!("函式庫名稱無效：{}", lib.name))?;
                    out.push(LibFile { name: lib.name.clone(), path: rel_path(&rel)?, url: a.url.clone(), hash: sha(&a.sha1), size: a.size, extract: None });
                }
                if let (Some(map), Some(classifiers)) = (&lib.natives, &dl.classifiers) {
                    if let Some(cls) = map.get("windows") {
                        let cls = cls.replace("${arch}", "64");
                        if let Some(a) = classifiers.get(&cls) {
                            let rel =
                                a.path.clone().or_else(|| maven_path(&format!("{}:{cls}", lib.name))).ok_or_else(|| anyhow!("函式庫名稱無效：{}", lib.name))?;
                            out.push(LibFile {
                                name: format!("{}:{cls}", lib.name),
                                path: rel_path(&rel)?,
                                url: a.url.clone(),
                                hash: sha(&a.sha1),
                                size: a.size,
                                extract: Some(excludes(lib)),
                            });
                        }
                    }
                }
            }
            None => {
                let (coord, extract) = match lib.natives.as_ref().and_then(|m| m.get("windows")) {
                    Some(cls) => (format!("{}:{}", lib.name, cls.replace("${arch}", "64")), Some(excludes(lib))),
                    None if lib.natives.is_some() => continue, // natives for other systems only
                    None => (lib.name.clone(), None),
                };
                let rel = maven_path(&coord).ok_or_else(|| anyhow!("函式庫名稱無效：{}", lib.name))?;
                let base = lib.url.clone().unwrap_or_else(|| MOJANG_LIBRARIES.to_string());
                let base = if base.ends_with('/') { base } else { format!("{base}/") };
                let hash = sha(&lib.sha1).or_else(|| lib.sha256.as_deref().and_then(Digest::sha256));
                out.push(LibFile {
                    name: coord,
                    path: rel_path(&rel)?,
                    url: format!("{base}{rel}"),
                    hash: if extract.is_some() { None } else { hash },
                    size: if extract.is_some() { None } else { lib.size },
                    extract,
                });
            }
        }
    }
    // the same file listed twice (two names, one path) is fetched and put on the classpath once
    let mut paths = HashSet::new();
    out.retain(|f| paths.insert((f.path.clone(), f.extract.is_some())));
    Ok(out)
}

fn excludes(lib: &Library) -> Vec<String> {
    let mut ex = lib.extract.as_ref().map(|e| e.exclude.clone()).unwrap_or_default();
    if !ex.iter().any(|e| e == "META-INF/") {
        ex.push("META-INF/".into());
    }
    ex
}

/// The lowest log4j-core version on the classpath, as (major, minor, patch, is_prerelease).
pub fn log4j_core_versions(files: &[LibFile]) -> Vec<String> {
    files
        .iter()
        .filter(|f| f.extract.is_none())
        .filter_map(|f| {
            let p: Vec<&str> = f.name.split(':').collect();
            (p.len() >= 3 && p[0] == "org.apache.logging.log4j" && p[1] == "log4j-core").then(|| p[2].to_string())
        })
        .collect()
}

/// log4j-core below 2.17 (the Log4Shell fixes), including the 2.0 betas.
pub fn log4j_vulnerable(version: &str) -> bool {
    let core = version.split(['-', '+']).next().unwrap_or(version);
    let nums: Vec<u64> = core.split('.').map(|p| p.parse().unwrap_or(0)).collect();
    let (major, minor) = (nums.first().copied().unwrap_or(0), nums.get(1).copied().unwrap_or(0));
    major < 2 || (major == 2 && minor < 17)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn vj(json: &str) -> VersionJson {
        serde_json::from_str(json).unwrap()
    }

    const BASE: &str = r#"{"id":"26.3","type":"release","mainClass":"net.minecraft.client.main.Main",
        "javaVersion":{"component":"java-runtime-epsilon","majorVersion":25},
        "assetIndex":{"id":"34","url":"https://x/34.json","sha1":"5f17bbc481450244cde803db58ecfc9c7fae2bc1","size":1,"totalSize":2},
        "logging":{"client":{"argument":"-Dlog4j.configurationFile=${path}","file":{"id":"client-1.21.2.xml","sha1":"39384bd14c0606d812afec88d8aff595b2587dd9","size":1073,"url":"https://x/c.xml"}}},
        "arguments":{"jvm":["-cp","${classpath}"],"game":["--username","${auth_player_name}"]},
        "libraries":[
          {"name":"org.ow2.asm:asm:9.6","downloads":{"artifact":{"path":"org/ow2/asm/asm/9.6/asm-9.6.jar","url":"https://l/asm-9.6.jar","sha1":"aa1ea7deb0566a53f7bb8b6e16cd3b39ba0cc5ac","size":1}}},
          {"name":"org.lwjgl:lwjgl:3.4.3","downloads":{"artifact":{"path":"org/lwjgl/lwjgl/3.4.3/lwjgl-3.4.3.jar","url":"https://l/l.jar","sha1":"aa1ea7deb0566a53f7bb8b6e16cd3b39ba0cc5ac","size":1}}},
          {"name":"org.lwjgl:lwjgl:3.4.3:natives-windows","rules":[{"action":"allow","os":{"name":"windows"}}],"downloads":{"artifact":{"path":"org/lwjgl/lwjgl/3.4.3/lwjgl-3.4.3-natives-windows.jar","url":"https://l/n.jar","sha1":"aa1ea7deb0566a53f7bb8b6e16cd3b39ba0cc5ac","size":1}}},
          {"name":"org.lwjgl:lwjgl:3.4.3:natives-windows-arm64","rules":[{"action":"allow","os":{"name":"windows"}}],"downloads":{"artifact":{"path":"org/lwjgl/lwjgl/3.4.3/lwjgl-3.4.3-natives-windows-arm64.jar","url":"https://l/a.jar","sha1":"aa1ea7deb0566a53f7bb8b6e16cd3b39ba0cc5ac","size":1}}},
          {"name":"org.lwjgl:lwjgl:3.3.1:natives-windows-x86","rules":[{"action":"allow","os":{"name":"windows"}}],"downloads":{"artifact":{"path":"org/lwjgl/lwjgl/3.3.1/lwjgl-3.3.1-natives-windows-x86.jar","url":"https://l/x.jar","sha1":"aa1ea7deb0566a53f7bb8b6e16cd3b39ba0cc5ac","size":1}}},
          {"name":"org.lwjgl:lwjgl:3.4.3:natives-linux","rules":[{"action":"allow","os":{"name":"linux"}}],"downloads":{"artifact":{"path":"org/lwjgl/lwjgl/3.4.3/lwjgl-3.4.3-natives-linux.jar","url":"https://l/lx.jar","sha1":"aa1ea7deb0566a53f7bb8b6e16cd3b39ba0cc5ac","size":1}}},
          {"name":"org.apache.logging.log4j:log4j-core:2.24.1","downloads":{"artifact":{"path":"org/apache/logging/log4j/log4j-core/2.24.1/log4j-core-2.24.1.jar","url":"https://l/l4j.jar","sha1":"aa1ea7deb0566a53f7bb8b6e16cd3b39ba0cc5ac","size":1}}}
        ]}"#;

    const FABRIC: &str = r#"{"id":"fabric-loader-0.20.1-26.3","inheritsFrom":"26.3","mainClass":"net.fabricmc.loader.impl.launch.knot.KnotClient",
        "arguments":{"jvm":["-DFabricMcEmu= net.minecraft.client.main.Main "],"game":[]},
        "libraries":[{"name":"org.ow2.asm:asm:9.10.1","url":"https://maven.fabricmc.net/","sha1":"ada2141c0cc52ee8f5c48cd5fa4ce0e794f22236","size":126151},
                     {"name":"net.fabricmc:fabric-loader:0.20.1","url":"https://maven.fabricmc.net"}]}"#;

    #[test]
    fn fabric_child_replaces_and_natives_are_filtered() {
        let chain = vec![vj(FABRIC), vj(BASE)];
        let m = merge(&chain).unwrap();
        assert_eq!(m.id, "fabric-loader-0.20.1-26.3");
        assert_eq!(m.base_id, "26.3");
        assert_eq!(m.main_class, "net.fabricmc.loader.impl.launch.knot.KnotClient");
        assert_eq!(m.java.major_version, 25);
        assert!(m.logging.as_ref().unwrap().file.is_some());
        let names: Vec<&str> = m.libraries.iter().map(|l| l.name.as_str()).collect();
        assert!(names.contains(&"org.ow2.asm:asm:9.10.1") && !names.contains(&"org.ow2.asm:asm:9.6"), "{names:?}");
        // child args come after the base's
        assert_eq!(m.jvm.len(), 3);

        let game = Game::new(PathBuf::from(r"C:\g"));
        let files = library_files(&game, &m.libraries, &Env::windows_x64()).unwrap();
        let fnames: Vec<&str> = files.iter().map(|f| f.name.as_str()).collect();
        assert!(fnames.contains(&"org.lwjgl:lwjgl:3.4.3:natives-windows"), "{fnames:?}");
        assert!(!fnames.iter().any(|n| n.ends_with("arm64") || n.ends_with("-x86") || n.ends_with("linux")), "{fnames:?}");
        assert!(files.iter().all(|f| f.extract.is_none()), "LWJGL 3 natives stay on the classpath");
        let asm = files.iter().find(|f| f.name == "org.ow2.asm:asm:9.10.1").unwrap();
        assert_eq!(asm.url, "https://maven.fabricmc.net/org/ow2/asm/asm/9.10.1/asm-9.10.1.jar");
        assert_eq!(asm.hash.as_ref().unwrap().hex, "ada2141c0cc52ee8f5c48cd5fa4ce0e794f22236");
        let loader = files.iter().find(|f| f.name == "net.fabricmc:fabric-loader:0.20.1").unwrap();
        assert!(loader.url.starts_with("https://maven.fabricmc.net/net/fabricmc/"), "{}", loader.url);
        assert!(loader.hash.is_none());
    }

    #[test]
    fn legacy_natives_use_the_arch_and_are_extracted() {
        let base = vj(r#"{"id":"1.8.9","mainClass":"net.minecraft.client.main.Main","minecraftArguments":"--username ${auth_player_name}",
            "logging":{"client":{"argument":"-Dlog4j.configurationFile=${path}","file":{"id":"client-1.7.xml","url":"https://x"}}},
            "libraries":[
              {"name":"tv.twitch:twitch-platform:6.5","natives":{"windows":"natives-windows-${arch}","osx":"natives-osx"},
               "extract":{"exclude":["META-INF/"]},"rules":[{"action":"allow"},{"action":"disallow","os":{"name":"linux"}}],
               "downloads":{"classifiers":{"natives-windows-32":{"path":"t/32.jar","url":"https://x/32","sha1":"aa1ea7deb0566a53f7bb8b6e16cd3b39ba0cc5ac","size":1},
                                           "natives-windows-64":{"path":"t/64.jar","url":"https://x/64","sha1":"aa1ea7deb0566a53f7bb8b6e16cd3b39ba0cc5ac","size":1}}}},
              {"name":"ca.weblite:java-objc-bridge:1.0.0","natives":{"osx":"natives-osx"},"rules":[{"action":"allow","os":{"name":"osx"}}],
               "downloads":{"classifiers":{"natives-osx":{"path":"o.jar","url":"https://x/o","size":1}}}},
              {"name":"org.apache.logging.log4j:log4j-core:2.0-beta9","downloads":{"artifact":{"path":"l/c.jar","url":"https://x/c","size":1}}}
            ]}"#);
        let m = merge(&[base]).unwrap();
        assert_eq!(m.java.component, "jre-legacy");
        assert!(m.legacy_args.is_some());
        let files = library_files(&Game::new(PathBuf::from(r"C:\g")), &m.libraries, &Env::windows_x64()).unwrap();
        let natives: Vec<&LibFile> = files.iter().filter(|f| f.extract.is_some()).collect();
        assert_eq!(natives.len(), 1);
        assert!(natives[0].path.ends_with("64.jar"), "{:?}", natives[0].path);
        assert!(!files.iter().any(|f| f.name.contains("objc")));
        let l4j = log4j_core_versions(&files);
        assert_eq!(l4j, vec!["2.0-beta9".to_string()]);
        assert!(log4j_vulnerable("2.0-beta9") && log4j_vulnerable("2.15.0") && log4j_vulnerable("2.8.1"));
        assert!(!log4j_vulnerable("2.17.0") && !log4j_vulnerable("2.19.0") && !log4j_vulnerable("2.24.1"));
    }

    #[test]
    fn empty_child_logging_keeps_the_base_config_and_chains_are_bounded() {
        let forge = vj(r#"{"id":"1.12.2-forge","inheritsFrom":"1.8.9","logging":{},"mainClass":"net.minecraft.launchwrapper.Launch",
            "minecraftArguments":"--tweakClass x","libraries":[{"name":"a:server-only:1","clientreq":false,"url":"https://m/"}]}"#);
        let base = vj(r#"{"id":"1.8.9","mainClass":"m","minecraftArguments":"--a b",
            "logging":{"client":{"argument":"-Dlog4j.configurationFile=${path}","file":{"id":"client-1.12.xml","url":"https://x"}}}}"#);
        let m = merge(&[forge, base]).unwrap();
        assert_eq!(m.logging.unwrap().file.unwrap().id, "client-1.12.xml");
        assert_eq!(m.legacy_args.as_deref(), Some("--tweakClass x"));
        assert!(library_files(&Game::new(PathBuf::from("C:\\g")), &m.libraries, &Env::windows_x64()).unwrap().is_empty());

        // a cycle in inheritsFrom is an error, not a hang
        let d = super::super::util::tmp_dir("chain");
        let game = Game::new(d.clone());
        for (id, parent) in [("a", "b"), ("b", "a")] {
            std::fs::create_dir_all(game.version_dir(id)).unwrap();
            std::fs::write(game.version_json(id), format!(r#"{{"id":"{id}","inheritsFrom":"{parent}"}}"#)).unwrap();
        }
        assert!(read_chain(&game, "a").unwrap_err().to_string().contains("迴圈"));
        let _ = std::fs::remove_dir_all(&d);
    }
}
