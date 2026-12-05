//! Which jars of a version's mods folder the game will load, and what is wrong with that set. This is the one rule
//! the mod list, "整理重複", every planned change and the pre-launch check all use (audit-01 §11, §16): the old
//! launcher had three rules that disagreed.
//!
//! Pure functions over jar metadata; nothing here touches the disk.

use super::modmeta::{self, JarKind, ModMeta};
use super::Loader;
use std::cmp::Ordering;
use std::collections::HashMap;

/// One jar as the check sees it.
#[derive(Clone, Debug, Default)]
pub struct Jar {
    /// file name on disk (`x.jar` or `x.jar.disabled`)
    pub file: String,
    pub enabled: bool,
    pub meta: ModMeta,
    pub mtime: u64,
    /// the player locked this version
    pub locked: bool,
    /// the launcher wants exactly this file (glass jar, the recommended set's pick, the Ornithe stack)
    pub pinned: bool,
}

impl Jar {
    pub fn name(&self) -> String {
        self.meta.name.clone().filter(|n| !n.trim().is_empty()).unwrap_or_else(|| stem(&self.file))
    }
    /// the id duplicates are grouped by: the mod id, or the file name for jars without one
    pub fn key(&self) -> String {
        self.meta.id.clone().unwrap_or_else(|| format!("file:{}", stem(&self.file).to_lowercase()))
    }
}

/// `x.jar.disabled` → `x`
pub fn stem(file: &str) -> String {
    let lower = file.to_ascii_lowercase();
    let cut = if lower.ends_with(".jar.disabled") {
        file.len() - ".jar.disabled".len()
    } else if lower.ends_with(".jar") {
        file.len() - 4
    } else {
        file.len()
    };
    file[..cut].to_string()
}

/// Why a jar does not load.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Why {
    Disabled,
    /// a jar for another loader ("Forge" / "Fabric")
    OtherLoader(&'static str),
    /// a zip with no mod descriptor the loader understands
    NotAMod,
    /// a server-only Fabric mod (the client skips it)
    ServerOnly,
    /// another copy of the same mod loads instead
    Duplicate {
        winner: String,
    },
}

impl Why {
    pub fn text(&self) -> String {
        match self {
            Why::Disabled => "已停用".into(),
            Why::OtherLoader(l) => format!("這是 {l} 模組，這個版本不會載入"),
            Why::NotAMod => "不是這個版本能載入的模組".into(),
            Why::ServerOnly => "伺服器專用模組，客戶端不會載入".into(),
            Why::Duplicate { winner } => format!("重複：載入的是 {winner}"),
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Problem {
    /// `file` needs a mod nothing provides
    Missing { file: String, name: String, dep: String, want: Vec<String> },
    /// `file` needs `dep` in a version the loaded `by` does not have
    WrongVersion { file: String, name: String, dep: String, want: Vec<String>, have: String, by: String },
    /// `file` refuses to load next to `other`
    Breaks { file: String, name: String, other: String, other_name: String, other_version: String },
    /// `file` is for other Minecraft versions
    WrongMc { file: String, name: String, want: Vec<String> },
    /// copies of one mod; `winner` loads
    Duplicate { id: String, winner: String, others: Vec<String> },
}

impl Problem {
    /// the jar the problem is about
    pub fn file(&self) -> &str {
        match self {
            Problem::Missing { file, .. } | Problem::WrongVersion { file, .. } | Problem::Breaks { file, .. } | Problem::WrongMc { file, .. } => file,
            Problem::Duplicate { winner, .. } => winner,
        }
    }
    /// stops the game from starting (Fabric refuses to load a set with any of these)
    pub fn fatal(&self) -> bool {
        !matches!(self, Problem::Duplicate { .. })
    }
    pub fn text(&self) -> String {
        let alts = |w: &[String]| if w.is_empty() || w.iter().all(|a| a.trim() == "*") { String::new() } else { format!(" {}", w.join(" 或 ")) };
        match self {
            Problem::Missing { name, dep, want, .. } => format!("「{name}」需要「{dep}」{}，但沒有安裝", alts(want)),
            Problem::WrongVersion { name, dep, want, have, .. } => format!("「{name}」需要「{dep}」{}，目前是 {have}", alts(want)),
            Problem::Breaks { name, other_name, other_version, .. } => format!("「{name}」和「{other_name}」{other_version} 不相容"),
            Problem::WrongMc { name, want, .. } => format!("「{name}」不支援這個 Minecraft 版本（它要 {}）", want.join(" 或 ")),
            Problem::Duplicate { id, winner, others } => format!("「{id}」有 {} 份，只會載入 {winner}", others.len() + 1),
        }
    }
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Analysis {
    /// per jar (same order as the input): loads, or why not
    pub why: Vec<Option<Why>>,
    pub problems: Vec<Problem>,
}

impl Analysis {
    pub fn loads(&self, i: usize) -> bool {
        self.why.get(i).is_some_and(|w| w.is_none())
    }
    pub fn fatal(&self) -> impl Iterator<Item = &Problem> {
        self.problems.iter().filter(|p| p.fatal())
    }
}

/// The loader a jar kind runs on, for the "other loader" reason.
fn runs_on(kind: JarKind, loader: Loader) -> Result<(), Why> {
    match (loader, kind) {
        (Loader::Fabric, JarKind::Fabric) => Ok(()),
        (Loader::Fabric, JarKind::Forge) => Err(Why::OtherLoader("Forge")),
        (Loader::Fabric, JarKind::Other) => Err(Why::NotAMod),
        // 1.8.9: Ornithe mods (fabric.mod.json) and, through the compat layer, Forge mods
        (Loader::Ornithe, JarKind::Fabric | JarKind::Forge) => Ok(()),
        (Loader::Ornithe, JarKind::Other) => Err(Why::NotAMod),
        (Loader::Forge, JarKind::Fabric) => Err(Why::OtherLoader("Fabric")),
        // Forge loads coremods and libraries without mcmod.info too
        (Loader::Forge, _) => Ok(()),
    }
}

/// Which copy of a mod wins: locked > pinned by the launcher > highest version > newest file.
pub fn better(a: &Jar, b: &Jar) -> Ordering {
    let va = modmeta::parse_version(a.meta.version.as_deref().unwrap_or(""));
    let vb = modmeta::parse_version(b.meta.version.as_deref().unwrap_or(""));
    a.locked.cmp(&b.locked).then(a.pinned.cmp(&b.pinned)).then(modmeta::cmp_version(&va, &vb)).then(a.mtime.cmp(&b.mtime)).then(b.file.cmp(&a.file))
}

/// Does `mc` satisfy a `minecraft` dependency? (Fabric compares normalized versions; "1.21" = "1.21.0".)
pub fn mc_ok(mc: &str, alts: &[String]) -> bool {
    modmeta::satisfies(mc, alts)
}

pub fn analyze(jars: &[Jar], mc: &str, loader: Loader) -> Analysis {
    let mut why: Vec<Option<Why>> = jars
        .iter()
        .map(|j| {
            if !j.enabled {
                return Some(Why::Disabled);
            }
            if let Err(w) = runs_on(j.meta.kind, loader) {
                return Some(w);
            }
            if j.meta.kind == JarKind::Fabric && j.meta.server_only() {
                return Some(Why::ServerOnly);
            }
            None
        })
        .collect();
    let mut problems = Vec::new();

    // ---- duplicates: one copy per mod id
    let mut groups: HashMap<String, Vec<usize>> = HashMap::new();
    for (i, j) in jars.iter().enumerate() {
        if why[i].is_none() {
            groups.entry(j.key()).or_default().push(i);
        }
    }
    let mut keys: Vec<&String> = groups.keys().collect();
    keys.sort();
    for k in keys {
        let idx = &groups[k];
        if idx.len() < 2 {
            continue;
        }
        let Some(&best) = idx.iter().max_by(|a, b| better(&jars[**a], &jars[**b])) else { continue };
        let mut others = Vec::new();
        for &i in idx {
            if i != best {
                why[i] = Some(Why::Duplicate { winner: jars[best].file.clone() });
                others.push(jars[i].file.clone());
            }
        }
        others.sort();
        let id = jars[best].meta.id.clone().unwrap_or_else(|| jars[best].name());
        problems.push(Problem::Duplicate { id, winner: jars[best].file.clone(), others });
    }

    // ---- what the loaded set provides (id → version, file)
    let mut provided: HashMap<String, (String, usize)> = HashMap::new();
    for (i, j) in jars.iter().enumerate() {
        if why[i].is_some() {
            continue;
        }
        for (id, v) in &j.meta.provided {
            provided.entry(id.clone()).or_insert((v.clone(), i));
        }
        if let Some(id) = &j.meta.id {
            provided.entry(id.clone()).or_insert((j.meta.version.clone().unwrap_or_default(), i));
        }
    }

    // ---- requirements of every loaded Fabric / Ornithe mod
    for (i, j) in jars.iter().enumerate() {
        if why[i].is_some() || j.meta.kind != JarKind::Fabric {
            continue;
        }
        let name = j.name();
        for alts in &j.meta.mc_reqs {
            if !mc_ok(mc, alts) {
                problems.push(Problem::WrongMc { file: j.file.clone(), name: name.clone(), want: alts.clone() });
            }
        }
        for (dep, alts) in &j.meta.depends {
            if builtin(dep) {
                continue;
            }
            match provided.get(dep) {
                None => problems.push(Problem::Missing { file: j.file.clone(), name: name.clone(), dep: dep.clone(), want: alts.clone() }),
                Some((have, by)) if !modmeta::satisfies(have, alts) => problems.push(Problem::WrongVersion {
                    file: j.file.clone(),
                    name: name.clone(),
                    dep: dep.clone(),
                    want: alts.clone(),
                    have: have.clone(),
                    by: jars[*by].file.clone(),
                }),
                _ => {}
            }
        }
        for (dep, alts) in &j.meta.breaks {
            if let Some((have, by)) = provided.get(dep) {
                if *by != i && modmeta::satisfies(have, alts) {
                    problems.push(Problem::Breaks {
                        file: j.file.clone(),
                        name: name.clone(),
                        other: jars[*by].file.clone(),
                        other_name: jars[*by].name(),
                        other_version: have.clone(),
                    });
                }
            }
        }
    }
    Analysis { why, problems }
}

/// Dependencies the loader itself provides.
fn builtin(dep: &str) -> bool {
    matches!(dep, "minecraft" | "java" | "fabricloader" | "fabric-loader" | "mixinextras")
}

/// A version as players read it: the Minecraft version and loader tags taken out
/// ("mc1.21.1-0.8.13-fabric" → "0.8.13", "0.116.17+1.21.1" → "0.116.17"). Falls back to the original.
pub fn clean_version(v: &str, mc: &str) -> String {
    let v = v.trim();
    if v.is_empty() {
        return String::new();
    }
    // semver build metadata (after '+') is almost always the Minecraft version
    let core = match v.split_once('+') {
        Some((c, _)) if !c.is_empty() => c,
        _ => v,
    };
    let is_mc = |p: &str| {
        let lower = p.to_ascii_lowercase();
        p == mc || lower.strip_prefix("mc").is_some_and(|r| r.starts_with(|c: char| c.is_ascii_digit()))
    };
    let loaderish = |p: &str| matches!(p.to_ascii_lowercase().as_str(), "fabric" | "forge" | "neoforge" | "quilt" | "ornithe" | "build" | "release");
    let parts: Vec<&str> = core.split('-').filter(|p| !p.is_empty() && !is_mc(p) && !loaderish(p)).collect();
    if parts.is_empty() {
        return v.trim_start_matches('v').to_string();
    }
    parts.join("-").trim_start_matches('v').to_string()
}

/// Is `candidate` strictly newer than `installed`? (Version numbers as semantic versions after cleaning; equal or
/// unreadable numbers fall back to the publication dates, RFC 3339 text.)
pub fn is_newer(candidate: &str, cand_date: &str, installed: &str, inst_date: &str, mc: &str) -> bool {
    let (c, i) = (clean_version(candidate, mc), clean_version(installed, mc));
    let readable = |s: &str| s.chars().next().is_some_and(|ch| ch.is_ascii_digit());
    if readable(&c) && readable(&i) {
        match modmeta::cmp_version(&modmeta::parse_version(&c), &modmeta::parse_version(&i)) {
            Ordering::Greater => return true,
            Ordering::Less => return false,
            Ordering::Equal => {}
        }
        if c == i {
            return false;
        }
    }
    !cand_date.is_empty() && !inst_date.is_empty() && cand_date > inst_date
}

#[cfg(test)]
mod tests {
    use super::*;

    fn fabric(file: &str, id: &str, version: &str) -> Jar {
        Jar {
            file: file.into(),
            enabled: !file.ends_with(".disabled"),
            meta: ModMeta {
                kind: JarKind::Fabric,
                id: Some(id.into()),
                name: Some(id.to_uppercase()),
                version: Some(version.into()),
                provided: vec![(id.into(), version.into())],
                ..Default::default()
            },
            ..Default::default()
        }
    }

    #[test]
    fn duplicates_pick_one_by_lock_pin_version_time() {
        let mut a = fabric("sodium-0.6.jar", "sodium", "0.6.0");
        let b = fabric("sodium-0.5.jar", "sodium", "0.5.11");
        let r = analyze(&[a.clone(), b.clone()], "1.21.1", Loader::Fabric);
        assert!(r.loads(0) && !r.loads(1));
        assert_eq!(r.why[1], Some(Why::Duplicate { winner: "sodium-0.6.jar".into() }));
        assert!(
            matches!(&r.problems[0], Problem::Duplicate { winner, others, .. } if winner == "sodium-0.6.jar" && others == &vec!["sodium-0.5.jar".to_string()])
        );
        // a lock beats the higher version
        let mut b2 = b.clone();
        b2.locked = true;
        let r = analyze(&[a.clone(), b2], "1.21.1", Loader::Fabric);
        assert!(!r.loads(0) && r.loads(1));
        // the launcher's pin beats the version too
        let mut b3 = b.clone();
        b3.pinned = true;
        assert!(analyze(&[a.clone(), b3], "1.21.1", Loader::Fabric).loads(1));
        // same version: the newer file
        a.meta.version = Some("0.5.11".into());
        a.mtime = 5;
        let mut b4 = b.clone();
        b4.mtime = 9;
        assert!(analyze(&[a, b4], "1.21.1", Loader::Fabric).loads(1));
        // a disabled copy is no duplicate
        let r = analyze(&[fabric("s.jar", "sodium", "1"), fabric("s2.jar.disabled", "sodium", "2")], "1.21.1", Loader::Fabric);
        assert!(r.loads(0) && r.problems.is_empty());
        assert_eq!(r.why[1], Some(Why::Disabled));
    }

    #[test]
    fn loaders_and_environments() {
        let mut forge = fabric("jei.jar", "jei", "1");
        forge.meta.kind = JarKind::Forge;
        let mut server = fabric("srv.jar", "srv", "1");
        server.meta.environment = Some("server".into());
        let mut other = fabric("lib.jar", "lib", "1");
        other.meta = ModMeta::default();
        let jars = [forge.clone(), server, other.clone(), fabric("ok.jar", "ok", "1")];
        let r = analyze(&jars, "1.21.1", Loader::Fabric);
        assert_eq!(r.why[0], Some(Why::OtherLoader("Forge")));
        assert_eq!(r.why[1], Some(Why::ServerOnly));
        assert_eq!(r.why[2], Some(Why::NotAMod));
        assert!(r.loads(3));
        // 1.8.9 Ornithe loads Forge mods through the compat layer
        assert!(analyze(&[forge.clone()], "1.8.9", Loader::Ornithe).loads(0));
        // Forge 1.12.2: Fabric jars do not load, plain jars do
        let r = analyze(&[fabric("f.jar", "f", "1"), other], "1.12.2", Loader::Forge);
        assert_eq!(r.why[0], Some(Why::OtherLoader("Fabric")));
        assert!(r.loads(1));
    }

    #[test]
    fn requirements_breaks_and_minecraft() {
        let mut rso = fabric("rso.jar", "reeses-sodium-options", "2.2.6");
        rso.meta.depends = vec![("sodium".into(), vec!["0.9.3".into()]), ("minecraft".into(), vec!["*".into()])];
        let mut extra = fabric("extra.jar", "sodium-extra", "0.9.6");
        extra.meta.depends = vec![("sodium".into(), vec![">=0.9.3".into()]), ("fabric-api".into(), vec!["*".into()])];
        let mut api = fabric("api.jar", "fabric-api", "0.168.0+26.3");
        api.meta.provided.push(("fabric-resource-loader-v0".into(), "1.3.0".into()));
        let mut glass = fabric("glass.jar", "s1mp1e", "1");
        glass.meta.depends = vec![("fabric-resource-loader-v0".into(), vec!["*".into()])];
        glass.meta.mc_reqs = vec![vec!["26.3".into()]];
        let mut old = fabric("old.jar", "oldmod", "1");
        old.meta.mc_reqs = vec![vec![">=1.20 <1.21".into()]];
        let mut hater = fabric("hater.jar", "hater", "1");
        hater.meta.breaks = vec![("sodium".into(), vec![">=0.9".into()])];
        let sodium = fabric("sodium.jar", "sodium", "0.9.2");
        let jars = [rso, extra, api, glass, old, hater, sodium];
        let r = analyze(&jars, "26.3", Loader::Fabric);
        let texts: Vec<String> = r.problems.iter().map(|p| p.text()).collect();
        assert!(r.problems.iter().any(|p| matches!(p, Problem::WrongVersion { file, have, .. } if file == "rso.jar" && have == "0.9.2")), "{texts:?}");
        assert!(r.problems.iter().any(|p| matches!(p, Problem::WrongVersion { file, .. } if file == "extra.jar")), "{texts:?}");
        assert!(!r.problems.iter().any(|p| p.file() == "glass.jar"), "nested Fabric API modules count: {texts:?}");
        assert!(r.problems.iter().any(|p| matches!(p, Problem::WrongMc { file, .. } if file == "old.jar")), "{texts:?}");
        assert!(r.problems.iter().any(|p| matches!(p, Problem::Breaks { file, other, .. } if file == "hater.jar" && other == "sodium.jar")), "{texts:?}");
        assert_eq!(r.fatal().count(), 4);
        // without Fabric API the extra mod and the glass jar miss their dependencies
        let jars2: Vec<Jar> = jars.iter().filter(|j| j.file != "api.jar").cloned().collect();
        let r2 = analyze(&jars2, "26.3", Loader::Fabric);
        assert!(r2.problems.iter().any(|p| matches!(p, Problem::Missing { file, dep, .. } if file == "extra.jar" && dep == "fabric-api")));
        assert!(r2.problems.iter().any(|p| matches!(p, Problem::Missing { file, dep, .. } if file == "glass.jar" && dep == "fabric-resource-loader-v0")));
        // a disabled provider does not count
        let mut jars3 = jars.to_vec();
        jars3[2].enabled = false;
        assert!(analyze(&jars3, "26.3", Loader::Fabric).problems.iter().any(|p| matches!(p, Problem::Missing { dep, .. } if dep == "fabric-api")));
    }

    #[test]
    fn versions_read_like_players_read_them() {
        assert_eq!(clean_version("mc1.21.1-0.8.13-fabric", "1.21.1"), "0.8.13");
        assert_eq!(clean_version("0.116.17+1.21.1", "1.21.1"), "0.116.17");
        assert_eq!(clean_version("fabric-0.6.0-beta.1+mc1.21", "1.21"), "0.6.0-beta.1");
        assert_eq!(clean_version("1.21.1-0.5.11", "1.21.1"), "0.5.11");
        assert_eq!(clean_version("1.20.1-1.2.3", "1.21"), "1.20.1-1.2.3", "another version's tag stays");
        assert_eq!(clean_version("v2.1.0", "26.3"), "2.1.0");
        assert_eq!(clean_version("0.168.0+26.3", "26.3"), "0.168.0");
        assert_eq!(clean_version("1.0", "1.8.9"), "1.0");
        assert_eq!(clean_version("", "1.8.9"), "");
        assert!(is_newer("0.6.1+mc1.21.1", "", "mc1.21.1-0.6.0", "", "1.21.1"));
        assert!(!is_newer("0.6.0", "2026-02-01", "0.6.1", "2026-01-01", "1.21.1"), "a lower number is never an update");
        assert!(!is_newer("0.6.1", "2026-01-01", "0.6.1", "2026-01-01", "1.21.1"));
        assert!(is_newer("build-b", "2026-02-01T00:00:00Z", "build-a", "2026-01-01T00:00:00Z", "1.21.1"), "unreadable numbers: by date");
        assert!(!is_newer("0.6.0+1.21.1", "2026-02-01", "0.6.0+1.21", "2026-01-01", "1.21.1"), "same version re-tagged is not newer");
    }
}
