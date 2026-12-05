//! What a mod jar says about itself (`fabric.mod.json`, legacy Forge `mcmod.info`), including the Fabric Loader and
//! Java versions it (and the jars nested in it) require, and Fabric's version-predicate rules.

use std::cmp::Ordering;
use std::io::Read;
use std::path::Path;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Default)]
pub enum JarKind {
    Fabric,
    Forge,
    #[default]
    Other,
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct ModMeta {
    pub kind: JarKind,
    pub id: Option<String>,
    pub name: Option<String>,
    pub version: Option<String>,
    pub provides: Vec<String>,
    /// `depends.fabricloader` of the jar and of every jar nested in it: each entry is a list of alternatives
    pub loader_reqs: Vec<Vec<String>>,
    /// `depends.java`
    pub java_reqs: Vec<Vec<String>>,
    /// `depends.minecraft` of the jar itself
    pub mc_reqs: Vec<Vec<String>>,
    /// the jar's own `depends` on other mods (not fabricloader / java / minecraft): (mod id, alternatives)
    pub depends: Vec<(String, Vec<String>)>,
    /// `breaks`: (mod id, alternatives) — the jar refuses to load next to a matching version
    pub breaks: Vec<(String, Vec<String>)>,
    /// every mod id this jar brings with a version: itself, its `provides` and its nested jars (with their provides)
    pub provided: Vec<(String, String)>,
    /// `environment` ("client", "server", "*")
    pub environment: Option<String>,
    pub description: Option<String>,
    pub authors: Vec<String>,
    /// path of the mod's icon inside the jar (PNG)
    pub icon: Option<String>,
}

impl ModMeta {
    pub fn ids(&self) -> impl Iterator<Item = &str> {
        self.id.iter().map(String::as_str).chain(self.provides.iter().map(String::as_str))
    }
    /// A server-only mod (Fabric `environment: "server"`).
    pub fn server_only(&self) -> bool {
        self.environment.as_deref() == Some("server")
    }
}

/// JSON as mods write it: strict first; then with raw control characters inside strings escaped (some mods put
/// literal newlines in their description).
pub fn lenient_json(text: &str) -> Option<serde_json::Value> {
    let text = text.trim_start_matches('\u{feff}');
    if let Ok(v) = serde_json::from_str(text) {
        return Some(v);
    }
    let mut out = String::with_capacity(text.len());
    let (mut in_str, mut esc) = (false, false);
    for c in text.chars() {
        if in_str {
            if esc {
                esc = false;
            } else if c == '\\' {
                esc = true;
            } else if c == '"' {
                in_str = false;
            } else if c.is_control() {
                out.push(' ');
                continue;
            }
        } else if c == '"' {
            in_str = true;
        }
        out.push(c);
    }
    serde_json::from_str(&out).ok()
}

fn str_list(v: Option<&serde_json::Value>) -> Vec<String> {
    match v {
        Some(serde_json::Value::String(s)) => vec![s.clone()],
        Some(serde_json::Value::Array(a)) => a.iter().filter_map(|x| x.as_str().map(str::to_owned)).collect(),
        _ => Vec::new(),
    }
}

fn read_entry<R: Read + std::io::Seek>(zip: &mut zip::ZipArchive<R>, name: &str, limit: u64) -> Option<Vec<u8>> {
    let e = zip.by_name(name).ok()?;
    if e.size() > limit {
        return None;
    }
    let mut buf = Vec::with_capacity(e.size() as usize);
    e.take(limit).read_to_end(&mut buf).ok()?;
    Some(buf)
}

/// Fabric's dependency value: a string or a list of strings (alternatives).
fn dep_map(v: Option<&serde_json::Value>) -> Vec<(String, Vec<String>)> {
    let Some(serde_json::Value::Object(o)) = v else { return Vec::new() };
    o.iter().map(|(k, v)| (k.clone(), str_list(Some(v)))).collect()
}

/// `icon`: a path, or sizes → paths (the largest up to 128 px, else the smallest).
fn icon_path(v: Option<&serde_json::Value>) -> Option<String> {
    match v? {
        serde_json::Value::String(s) => Some(s.clone()),
        serde_json::Value::Object(o) => {
            let mut sizes: Vec<(u32, String)> = o.iter().filter_map(|(k, v)| Some((k.parse::<u32>().ok()?, v.as_str()?.to_owned()))).collect();
            sizes.sort();
            sizes.iter().rev().find(|(n, _)| *n <= 128).or_else(|| sizes.first()).map(|(_, p)| p.clone())
        }
        _ => None,
    }
}

/// `authors` / `authorList`: strings, or objects with a `name`.
fn people(v: Option<&serde_json::Value>) -> Vec<String> {
    match v {
        Some(serde_json::Value::Array(a)) => a
            .iter()
            .filter_map(|x| x.as_str().map(str::to_owned).or_else(|| x.get("name").and_then(|n| n.as_str()).map(str::to_owned)))
            .filter(|s| !s.trim().is_empty())
            .take(16)
            .collect(),
        Some(serde_json::Value::String(s)) => vec![s.clone()],
        _ => Vec::new(),
    }
}

fn clip(s: Option<&str>, n: usize) -> Option<String> {
    let s = s?.trim();
    (!s.is_empty()).then(|| s.chars().take(n).collect())
}

fn fabric_meta<R: Read + std::io::Seek>(zip: &mut zip::ZipArchive<R>, nested: bool) -> Option<ModMeta> {
    let bytes = read_entry(zip, "fabric.mod.json", 1 << 20)?;
    let v = lenient_json(&String::from_utf8_lossy(&bytes))?;
    let id = v.get("id").and_then(|x| x.as_str()).map(str::to_owned);
    let version = v.get("version").and_then(|x| x.as_str()).map(str::to_owned);
    let mut m = ModMeta {
        kind: JarKind::Fabric,
        id: id.clone(),
        name: v.get("name").and_then(|x| x.as_str()).map(str::to_owned),
        version: version.clone(),
        provides: str_list(v.get("provides")),
        environment: v.get("environment").and_then(|x| x.as_str()).map(str::to_owned),
        description: clip(v.get("description").and_then(|x| x.as_str()), 600),
        authors: people(v.get("authors")),
        icon: icon_path(v.get("icon")),
        breaks: dep_map(v.get("breaks")),
        ..ModMeta::default()
    };
    let ver = version.clone().unwrap_or_default();
    m.provided.extend(id.iter().map(|i| (i.clone(), ver.clone())));
    m.provided.extend(m.provides.iter().map(|p| (p.clone(), ver.clone())));
    for (dep, alts) in dep_map(v.get("depends")) {
        match dep.as_str() {
            "fabricloader" => {
                if !alts.is_empty() {
                    m.loader_reqs.push(alts);
                }
            }
            "java" => {
                if !alts.is_empty() {
                    m.java_reqs.push(alts);
                }
            }
            "minecraft" => {
                if !alts.is_empty() {
                    m.mc_reqs.push(alts);
                }
            }
            _ => m.depends.push((dep, alts)),
        }
    }
    if nested {
        let inner: Vec<String> = v
            .get("jars")
            .and_then(|j| j.as_array())
            .map(|a| a.iter().filter_map(|e| e.get("file").and_then(|f| f.as_str()).map(str::to_owned)).collect())
            .unwrap_or_default();
        for file in inner.iter().take(256) {
            let Some(bytes) = read_entry(zip, file, 64 << 20) else { continue };
            let Ok(mut z) = zip::ZipArchive::new(std::io::Cursor::new(bytes)) else { continue };
            if let Some(n) = fabric_meta(&mut z, true) {
                m.loader_reqs.extend(n.loader_reqs);
                m.java_reqs.extend(n.java_reqs);
                m.provides.extend(n.id);
                m.provides.extend(n.provides);
                m.provided.extend(n.provided);
            }
        }
    }
    Some(m)
}

fn forge_meta<R: Read + std::io::Seek>(zip: &mut zip::ZipArchive<R>) -> Option<ModMeta> {
    let bytes = read_entry(zip, "mcmod.info", 1 << 20)?;
    let v = lenient_json(&String::from_utf8_lossy(&bytes))?;
    let first = match &v {
        serde_json::Value::Array(a) => a.first().cloned(),
        serde_json::Value::Object(o) => o.get("modList").and_then(|l| l.as_array()).and_then(|a| a.first().cloned()),
        _ => None,
    }?;
    let id = first.get("modid").and_then(|x| x.as_str()).map(str::to_owned);
    let version = first.get("version").and_then(|x| x.as_str()).map(str::to_owned);
    Some(ModMeta {
        kind: JarKind::Forge,
        provided: id.iter().map(|i| (i.clone(), version.clone().unwrap_or_default())).collect(),
        id,
        name: first.get("name").and_then(|x| x.as_str()).map(str::to_owned),
        version,
        mc_reqs: first
            .get("mcversion")
            .and_then(|x| x.as_str())
            .filter(|s| !s.trim().is_empty() && !s.contains('$'))
            .map(|s| vec![vec![s.to_owned()]])
            .unwrap_or_default(),
        description: clip(first.get("description").and_then(|x| x.as_str()), 600),
        authors: people(first.get("authorList").or_else(|| first.get("authors"))),
        icon: first.get("logoFile").and_then(|x| x.as_str()).filter(|s| !s.trim().is_empty()).map(str::to_owned),
        ..ModMeta::default()
    })
}

/// Read a jar's mod metadata (`nested`: also the requirements of the jars nested inside it).
pub fn read_jar(path: &Path, nested: bool) -> Option<ModMeta> {
    let f = std::fs::File::open(path).ok()?;
    let mut zip = zip::ZipArchive::new(std::io::BufReader::new(f)).ok()?;
    if let Some(m) = fabric_meta(&mut zip, nested) {
        return Some(m);
    }
    if let Some(m) = forge_meta(&mut zip) {
        return Some(m);
    }
    let forge = zip.by_name("META-INF/mods.toml").is_ok();
    Some(ModMeta { kind: if forge { JarKind::Forge } else { JarKind::Other }, ..ModMeta::default() })
}

/// The icon a jar names (PNG, at most 1 MB): its bytes, for the mod list.
pub fn read_icon(path: &Path, icon: &str) -> Option<Vec<u8>> {
    let name = icon.trim_start_matches('/');
    if name.is_empty() || name.contains("..") {
        return None;
    }
    let f = std::fs::File::open(path).ok()?;
    let mut zip = zip::ZipArchive::new(std::io::BufReader::new(f)).ok()?;
    let bytes = read_entry(&mut zip, name, 1 << 20)?;
    bytes.starts_with(b"\x89PNG").then_some(bytes)
}

/// A real mod jar? (zip with a Fabric, Forge or legacy descriptor.)
pub fn looks_like_mod(bytes: &[u8]) -> bool {
    let Ok(mut zip) = zip::ZipArchive::new(std::io::Cursor::new(bytes)) else { return false };
    ["fabric.mod.json", "mcmod.info", "META-INF/mods.toml"].iter().any(|n| zip.by_name(n).is_ok())
}

// ------------------------------------------------------------------------------------------ Fabric version rules

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SemVer {
    pub nums: Vec<u64>,
    pub pre: Vec<String>,
}

pub fn parse_version(s: &str) -> SemVer {
    let s = s.trim().split('+').next().unwrap_or("");
    let (core, pre) = match s.split_once('-') {
        Some((c, p)) => (c, p.split('.').map(str::to_owned).collect()),
        None => (s, Vec::new()),
    };
    SemVer { nums: core.split('.').map(|p| p.parse().unwrap_or(0)).collect(), pre }
}

pub fn cmp_version(a: &SemVer, b: &SemVer) -> Ordering {
    for i in 0..a.nums.len().max(b.nums.len()) {
        let o = a.nums.get(i).copied().unwrap_or(0).cmp(&b.nums.get(i).copied().unwrap_or(0));
        if o != Ordering::Equal {
            return o;
        }
    }
    match (a.pre.is_empty(), b.pre.is_empty()) {
        (true, true) => Ordering::Equal,
        (true, false) => Ordering::Greater,
        (false, true) => Ordering::Less,
        _ => {
            for i in 0..a.pre.len().max(b.pre.len()) {
                let (x, y) = (a.pre.get(i), b.pre.get(i));
                let o = match (x, y) {
                    (None, Some(_)) => Ordering::Less,
                    (Some(_), None) => Ordering::Greater,
                    (Some(x), Some(y)) => match (x.parse::<u64>(), y.parse::<u64>()) {
                        (Ok(m), Ok(n)) => m.cmp(&n),
                        (Ok(_), Err(_)) => Ordering::Less,
                        (Err(_), Ok(_)) => Ordering::Greater,
                        _ => x.cmp(y),
                    },
                    (None, None) => Ordering::Equal,
                };
                if o != Ordering::Equal {
                    return o;
                }
            }
            Ordering::Equal
        }
    }
}

fn matches_one(v: &SemVer, pred: &str) -> bool {
    let p = pred.trim();
    if p.is_empty() || p == "*" {
        return true;
    }
    let (op, rest) = ["<=", ">=", "<", ">", "=", "^", "~"].iter().find_map(|op| p.strip_prefix(op).map(|r| (*op, r.trim()))).unwrap_or(("", p));
    // wildcards: 0.15.x / 0.15.*
    let parts: Vec<&str> = rest.split(['-', '+']).next().unwrap_or("").split('.').collect();
    if let Some(w) = parts.iter().position(|x| *x == "x" || *x == "X" || *x == "*") {
        let fixed: Vec<u64> = parts[..w].iter().map(|x| x.parse().unwrap_or(0)).collect();
        return fixed.iter().enumerate().all(|(i, n)| v.nums.get(i).copied().unwrap_or(0) == *n);
    }
    let t = parse_version(rest);
    let c = cmp_version(v, &t);
    match op {
        ">=" => c != Ordering::Less,
        ">" => c == Ordering::Greater,
        "<=" => c != Ordering::Greater,
        "<" => c == Ordering::Less,
        "^" => {
            let next = SemVer { nums: vec![t.nums.first().copied().unwrap_or(0) + 1], pre: Vec::new() };
            c != Ordering::Less && cmp_version(v, &next) == Ordering::Less
        }
        "~" => {
            let next = SemVer { nums: vec![t.nums.first().copied().unwrap_or(0), t.nums.get(1).copied().unwrap_or(0) + 1], pre: Vec::new() };
            c != Ordering::Less && cmp_version(v, &next) == Ordering::Less
        }
        _ => c == Ordering::Equal,
    }
}

/// Does `version` satisfy a dependency: any alternative whose space-separated predicates all hold.
pub fn satisfies(version: &str, alternatives: &[String]) -> bool {
    let v = parse_version(version);
    alternatives.is_empty() || alternatives.iter().any(|alt| alt.split_whitespace().all(|p| matches_one(&v, p)))
}

/// A minimal Fabric mod jar (tests), optionally with nested jars.
#[cfg(test)]
pub fn fabric_jar(path: &Path, json: &str, nested: &[(&str, &str)]) {
    use std::io::Write;
    let f = std::fs::File::create(path).unwrap();
    let mut z = zip::ZipWriter::new(f);
    let o = zip::write::SimpleFileOptions::default();
    z.start_file("fabric.mod.json", o).unwrap();
    z.write_all(json.as_bytes()).unwrap();
    for (name, inner_json) in nested {
        let mut inner = zip::ZipWriter::new(std::io::Cursor::new(Vec::new()));
        inner.start_file("fabric.mod.json", o).unwrap();
        inner.write_all(inner_json.as_bytes()).unwrap();
        let bytes = inner.finish().unwrap().into_inner();
        z.start_file(*name, o).unwrap();
        z.write_all(&bytes).unwrap();
    }
    z.finish().unwrap();
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn predicates() {
        assert!(satisfies("0.20.1", &[">=0.16.10".into()]));
        assert!(!satisfies("0.15.11", &[">=0.16.10".into()]));
        assert!(satisfies("0.20.1", &["^0.14.0".into()]));
        assert!(!satisfies("1.0.0", &["^0.14.0".into()]));
        assert!(satisfies("0.15.3", &["~0.15.0".into()]));
        assert!(!satisfies("0.16.0", &["~0.15.0".into()]));
        assert!(satisfies("0.15.7", &["0.15.x".into()]));
        assert!(satisfies("0.17.2", &[">=0.17 <0.18".into()]));
        assert!(!satisfies("0.18.0", &[">=0.17 <0.18".into()]));
        assert!(satisfies("0.16.0", &["<0.15".into(), ">=0.16".into()]), "alternatives are OR");
        assert!(satisfies("0.16.0", &["*".into()]));
        assert!(satisfies("0.16.0", &[]));
        assert!(!satisfies("0.17.0-beta.1", &[">=0.17.0".into()]), "a pre-release is below its release");
        assert!(satisfies("0.16.10", &[">0.16.9".into()]));
        assert!(satisfies("21", &[">=17".into()]));
    }

    #[test]
    fn reads_jars_and_nested_requirements() {
        let d = super::super::util::tmp_dir("modmeta");
        let p = d.join("api.jar");
        fabric_jar(
            &p,
            "{\"schemaVersion\":1,\"id\":\"fabric-api\",\"name\":\"Fabric API\",\"version\":\"0.168.0+26.3\",\n\"description\":\"line\nbreak\",\"depends\":{\"fabricloader\":\">=0.17.0\"},\"jars\":[{\"file\":\"META-INF/jars/a.jar\"}]}",
            &[("META-INF/jars/a.jar", r#"{"id":"fabric-resource-loader-v0","version":"1","depends":{"fabricloader":">=0.18.0","java":">=21"}}"#)],
        );
        let m = read_jar(&p, true).unwrap();
        assert_eq!(m.kind, JarKind::Fabric);
        assert_eq!(m.id.as_deref(), Some("fabric-api"));
        assert_eq!(m.version.as_deref(), Some("0.168.0+26.3"));
        assert_eq!(m.loader_reqs, vec![vec![">=0.17.0".to_string()], vec![">=0.18.0".to_string()]]);
        assert_eq!(m.java_reqs, vec![vec![">=21".to_string()]]);
        assert!(m.ids().any(|i| i == "fabric-resource-loader-v0"));
        let bytes = std::fs::read(&p).unwrap();
        assert!(looks_like_mod(&bytes));
        assert!(!looks_like_mod(b"<html>not a jar</html>"));
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn reads_dependencies_environment_icon_and_nested_versions() {
        use std::io::Write;
        let d = super::super::util::tmp_dir("modmeta2");
        let p = d.join("x.jar");
        fabric_jar(
            &p,
            r#"{"schemaVersion":1,"id":"xmod","version":"2.1.0","provides":["xmod-api"],"environment":"client",
                "authors":["Ann",{"name":"Bob"}],"icon":{"16":"assets/x/16.png","64":"assets/x/64.png","256":"assets/x/256.png"},
                "depends":{"fabricloader":">=0.16","minecraft":["1.21.1","1.21"],"java":">=21","sodium":">=0.6 <0.7","fabric-api":"*"},
                "breaks":{"optifabric":"*"},"jars":[{"file":"META-INF/jars/inner.jar"}]}"#,
            &[("META-INF/jars/inner.jar", r#"{"id":"inner-lib","version":"0.3.1","provides":["inner-alias"]}"#)],
        );
        let m = read_jar(&p, true).unwrap();
        assert_eq!(m.environment.as_deref(), Some("client"));
        assert!(!m.server_only());
        assert_eq!(m.authors, vec!["Ann".to_string(), "Bob".to_string()]);
        assert_eq!(m.icon.as_deref(), Some("assets/x/64.png"));
        assert_eq!(m.mc_reqs, vec![vec!["1.21.1".to_string(), "1.21".to_string()]]);
        assert_eq!(m.loader_reqs, vec![vec![">=0.16".to_string()]]);
        let mut deps = m.depends.clone();
        deps.sort();
        assert_eq!(deps, vec![("fabric-api".to_string(), vec!["*".to_string()]), ("sodium".to_string(), vec![">=0.6 <0.7".to_string()])]);
        assert_eq!(m.breaks, vec![("optifabric".to_string(), vec!["*".to_string()])]);
        for want in [("xmod", "2.1.0"), ("xmod-api", "2.1.0"), ("inner-lib", "0.3.1"), ("inner-alias", "0.3.1")] {
            assert!(m.provided.iter().any(|(i, v)| i == want.0 && v == want.1), "{want:?} in {:?}", m.provided);
        }
        // an icon inside the jar
        let q = d.join("icon.jar");
        let f = std::fs::File::create(&q).unwrap();
        let mut z = zip::ZipWriter::new(f);
        let o = zip::write::SimpleFileOptions::default();
        z.start_file("fabric.mod.json", o).unwrap();
        z.write_all(br#"{"id":"y","version":"1","icon":"assets/y/icon.png"}"#).unwrap();
        z.start_file("assets/y/icon.png", o).unwrap();
        z.write_all(b"\x89PNG\r\n\x1a\nrest").unwrap();
        z.start_file("assets/y/fake.png", o).unwrap();
        z.write_all(b"GIF89a").unwrap();
        z.finish().unwrap();
        assert!(read_icon(&q, "assets/y/icon.png").is_some());
        assert!(read_icon(&q, "/assets/y/icon.png").is_some());
        assert!(read_icon(&q, "assets/y/fake.png").is_none(), "not a PNG");
        assert!(read_icon(&q, "../etc/passwd").is_none());
        let _ = std::fs::remove_dir_all(&d);
    }
}
