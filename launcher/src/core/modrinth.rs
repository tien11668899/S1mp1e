//! Modrinth (api.modrinth.com/v2): search, projects, versions, identifying jars by their sha512 and update checks.
//!
//! Everything that comes back is checked before the rest of the core sees it: a file must be served from
//! https://cdn.modrinth.com/, carry a sha512 and have a plain file name with the right extension. Anything else is
//! dropped here, so no other module has to trust the API.

use super::net::{self, Cancel};
use super::util::{self, Digest};
use super::Loader;
use anyhow::{Context, Result};
use serde::{Deserialize, Serialize};
use std::collections::HashMap;

pub const API: &str = "https://api.modrinth.com/v2";
pub const CDN: &str = "https://cdn.modrinth.com/";
const MB: usize = 1 << 20;

/// What a project is (Modrinth's `project_type`).
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize, Default)]
pub enum Kind {
    #[default]
    Mod,
    ResourcePack,
    Shader,
}

impl Kind {
    pub fn api(self) -> &'static str {
        match self {
            Kind::Mod => "mod",
            Kind::ResourcePack => "resourcepack",
            Kind::Shader => "shader",
        }
    }
    pub fn from_api(s: &str) -> Option<Kind> {
        match s {
            "mod" => Some(Kind::Mod),
            "resourcepack" => Some(Kind::ResourcePack),
            "shader" => Some(Kind::Shader),
            _ => None,
        }
    }
    /// the file extension its files must have
    pub fn ext(self) -> &'static str {
        match self {
            Kind::Mod => ".jar",
            Kind::ResourcePack | Kind::Shader => ".zip",
        }
    }
}

/// Search order (Modrinth's `index`).
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Default)]
pub enum Sort {
    #[default]
    Relevance,
    Downloads,
    Newest,
    Updated,
}

impl Sort {
    pub fn api(self) -> &'static str {
        match self {
            Sort::Relevance => "relevance",
            Sort::Downloads => "downloads",
            Sort::Newest => "newest",
            Sort::Updated => "updated",
        }
    }
}

/// The Modrinth loader names a version can use. 1.8.9 runs Ornithe with the Forge compat layer, so both kinds of
/// mod load there; resource packs are "minecraft"; shader packs are for Iris (or OptiFine, which Iris reads too).
pub fn loaders(kind: Kind, loader: Loader) -> Vec<&'static str> {
    match kind {
        Kind::Mod => match loader {
            Loader::Fabric => vec!["fabric"],
            Loader::Ornithe => vec!["ornithe", "forge"],
            Loader::Forge => vec!["forge"],
        },
        Kind::ResourcePack => vec!["minecraft"],
        Kind::Shader => vec!["iris", "optifine"],
    }
}

#[derive(Clone, Debug, PartialEq, Default)]
pub struct Query {
    pub text: String,
    pub kind: Kind,
    pub sort: Sort,
    /// one Modrinth category (e.g. "optimization"), or none
    pub category: Option<String>,
    pub mc: String,
    pub loader: Option<Loader>,
    pub offset: u32,
    pub limit: u32,
    /// only projects that run on the client (server-only ones never load in the game we launch)
    pub client_only: bool,
}

#[derive(Deserialize, Serialize, Clone, Debug, PartialEq, Default)]
pub struct Hit {
    pub project_id: String,
    #[serde(default)]
    pub slug: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub description: String,
    #[serde(default)]
    pub author: String,
    #[serde(default)]
    pub downloads: u64,
    #[serde(default)]
    pub follows: u64,
    #[serde(default)]
    pub icon_url: Option<String>,
    #[serde(default)]
    pub categories: Vec<String>,
    #[serde(default)]
    pub display_categories: Vec<String>,
    #[serde(default)]
    pub project_type: String,
    #[serde(default)]
    pub client_side: String,
    #[serde(default)]
    pub date_modified: String,
    #[serde(default)]
    pub latest_version: Option<String>,
}

#[derive(Deserialize, Clone, Debug, PartialEq, Default)]
pub struct Page {
    #[serde(default)]
    pub hits: Vec<Hit>,
    #[serde(default)]
    pub offset: u32,
    #[serde(default)]
    pub limit: u32,
    #[serde(default)]
    pub total_hits: u32,
}

#[derive(Deserialize, Serialize, Clone, Debug, PartialEq, Default)]
pub struct Project {
    pub id: String,
    #[serde(default)]
    pub slug: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub description: String,
    #[serde(default)]
    pub project_type: String,
    #[serde(default)]
    pub icon_url: Option<String>,
    #[serde(default)]
    pub downloads: u64,
    #[serde(default)]
    pub followers: u64,
    #[serde(default)]
    pub categories: Vec<String>,
    #[serde(default)]
    pub client_side: String,
    #[serde(default)]
    pub server_side: String,
    #[serde(default)]
    pub updated: String,
    #[serde(default)]
    pub source_url: Option<String>,
}

#[derive(Deserialize, Serialize, Clone, Debug, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub enum DepKind {
    Required,
    Optional,
    Incompatible,
    Embedded,
    #[serde(other)]
    Other,
}

#[derive(Deserialize, Serialize, Clone, Debug, PartialEq)]
pub struct Dep {
    #[serde(default)]
    pub version_id: Option<String>,
    #[serde(default)]
    pub project_id: Option<String>,
    #[serde(default)]
    pub file_name: Option<String>,
    pub dependency_type: DepKind,
}

#[derive(Deserialize, Serialize, Clone, Debug, PartialEq, Default)]
pub struct File {
    pub url: String,
    pub filename: String,
    #[serde(default)]
    pub primary: bool,
    #[serde(default)]
    pub size: u64,
    #[serde(default)]
    pub hashes: HashMap<String, String>,
}

impl File {
    pub fn sha512(&self) -> Option<Digest> {
        self.hashes.get("sha512").and_then(|h| Digest::sha512(h))
    }
}

#[derive(Deserialize, Serialize, Clone, Debug, PartialEq, Default)]
pub struct Version {
    pub id: String,
    pub project_id: String,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub version_number: String,
    #[serde(default)]
    pub version_type: String,
    #[serde(default)]
    pub date_published: String,
    #[serde(default)]
    pub game_versions: Vec<String>,
    #[serde(default)]
    pub loaders: Vec<String>,
    #[serde(default)]
    pub dependencies: Vec<Dep>,
    #[serde(default)]
    pub files: Vec<File>,
}

impl Version {
    /// The file to install: the primary one (or the first) — only when it is a safe Modrinth CDN file of `kind`.
    pub fn file(&self, kind: Kind) -> Option<&File> {
        let f = self.files.iter().find(|f| f.primary).or_else(|| self.files.first())?;
        safe_file(f, kind).then_some(f)
    }
    pub fn is_release(&self) -> bool {
        self.version_type == "release"
    }
    pub fn supports(&self, mc: &str, loaders: &[&str]) -> bool {
        self.game_versions.iter().any(|g| g == mc) && self.loaders.iter().any(|l| loaders.contains(&l.as_str()))
    }
}

/// A file the core may download: Modrinth's CDN over https, a sha512, a plain name with the kind's extension.
pub fn safe_file(f: &File, kind: Kind) -> bool {
    f.url.starts_with(CDN)
        && !f.url.contains("..")
        && f.sha512().is_some()
        && util::plain_file_name(&f.filename)
        && f.filename.to_ascii_lowercase().ends_with(kind.ext())
}

/// A Modrinth id or slug as it may appear in a URL path.
fn safe_id(s: &str) -> bool {
    !s.is_empty() && s.len() <= 64 && s.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_' || b == b'.')
}

/// Percent-encode a query value.
pub fn enc(s: &str) -> String {
    let mut out = String::with_capacity(s.len() * 3);
    for b in s.bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'~') {
            out.push(b as char);
        } else {
            out.push_str(&format!("%{b:02X}"));
        }
    }
    out
}

fn json_list(items: &[&str]) -> String {
    serde_json::to_string(items).unwrap_or_else(|_| "[]".into())
}

/// The search URL for a query (pure; tested).
pub fn search_url(q: &Query) -> String {
    let mut facets: Vec<Vec<String>> = vec![vec![format!("project_type:{}", q.kind.api())]];
    if !q.mc.is_empty() {
        facets.push(vec![format!("versions:{}", q.mc)]);
    }
    if let Some(l) = q.loader {
        facets.push(loaders(q.kind, l).iter().map(|x| format!("categories:{x}")).collect());
    } else if q.kind == Kind::Shader {
        facets.push(loaders(Kind::Shader, Loader::Fabric).iter().map(|x| format!("categories:{x}")).collect());
    }
    if let Some(c) = &q.category {
        facets.push(vec![format!("categories:{c}")]);
    }
    if q.client_only && q.kind == Kind::Mod {
        facets.push(vec!["client_side:optional".into(), "client_side:required".into()]);
    }
    let facets = serde_json::to_string(&facets).unwrap_or_default();
    let limit = q.limit.clamp(1, 100);
    let sort = if q.text.trim().is_empty() && q.sort == Sort::Relevance { Sort::Downloads } else { q.sort };
    format!("{API}/search?query={}&facets={}&index={}&offset={}&limit={limit}", enc(q.text.trim()), enc(&facets), sort.api(), q.offset)
}

pub async fn search(cl: &reqwest::Client, q: &Query, cancel: &Cancel) -> Result<Page> {
    let bytes = net::get_bytes(cl, &search_url(q), cancel, 4 * MB).await.context("Modrinth 搜尋失敗")?;
    let mut page: Page = serde_json::from_slice(&bytes).context("Modrinth 回應格式錯誤")?;
    page.hits.retain(|h| safe_id(&h.project_id));
    for h in &mut page.hits {
        if !h.icon_url.as_deref().is_some_and(safe_icon) {
            h.icon_url = None;
        }
    }
    Ok(page)
}

/// Icons come from Modrinth's CDN only.
pub fn safe_icon(url: &str) -> bool {
    url.starts_with(CDN) && !url.contains("..") && url.len() < 512
}

pub async fn project(cl: &reqwest::Client, id: &str, cancel: &Cancel) -> Result<Project> {
    anyhow::ensure!(safe_id(id), "專案代號無效");
    let bytes = net::get_bytes(cl, &format!("{API}/project/{id}"), cancel, 4 * MB).await?;
    let mut p: Project = serde_json::from_slice(&bytes).context("Modrinth 回應格式錯誤")?;
    if !p.icon_url.as_deref().is_some_and(safe_icon) {
        p.icon_url = None;
    }
    Ok(p)
}

pub async fn projects(cl: &reqwest::Client, ids: &[String], cancel: &Cancel) -> Result<Vec<Project>> {
    let ids: Vec<&str> = ids.iter().map(|s| s.as_str()).filter(|s| safe_id(s)).collect();
    let mut out = Vec::new();
    for chunk in ids.chunks(100) {
        let url = format!("{API}/projects?ids={}", enc(&json_list(chunk)));
        let bytes = net::get_bytes(cl, &url, cancel, 16 * MB).await?;
        let mut ps: Vec<Project> = serde_json::from_slice(&bytes).context("Modrinth 回應格式錯誤")?;
        for p in &mut ps {
            if !p.icon_url.as_deref().is_some_and(safe_icon) {
                p.icon_url = None;
            }
        }
        out.extend(ps);
    }
    Ok(out)
}

/// A project's versions for one game version and loader set, newest first (as Modrinth lists them).
pub async fn project_versions(cl: &reqwest::Client, id: &str, mc: &str, loaders: &[&str], cancel: &Cancel) -> Result<Vec<Version>> {
    anyhow::ensure!(safe_id(id), "專案代號無效");
    let url = format!("{API}/project/{id}/version?game_versions={}&loaders={}&include_changelog=false", enc(&json_list(&[mc])), enc(&json_list(loaders)));
    let bytes = net::get_bytes(cl, &url, cancel, 16 * MB).await?;
    let vs: Vec<Version> = serde_json::from_slice(&bytes).context("Modrinth 回應格式錯誤")?;
    Ok(vs.into_iter().filter(|v| safe_id(&v.id) && safe_id(&v.project_id)).collect())
}

pub async fn versions(cl: &reqwest::Client, ids: &[String], cancel: &Cancel) -> Result<Vec<Version>> {
    let ids: Vec<&str> = ids.iter().map(|s| s.as_str()).filter(|s| safe_id(s)).collect();
    let mut out = Vec::new();
    for chunk in ids.chunks(100) {
        let url = format!("{API}/versions?ids={}&include_changelog=false", enc(&json_list(chunk)));
        let bytes = net::get_bytes(cl, &url, cancel, 16 * MB).await?;
        let vs: Vec<Version> = serde_json::from_slice(&bytes).context("Modrinth 回應格式錯誤")?;
        out.extend(vs.into_iter().filter(|v| safe_id(&v.id) && safe_id(&v.project_id)));
    }
    Ok(out)
}

fn hashes_ok(hashes: &[String]) -> Vec<String> {
    hashes.iter().filter(|h| Digest::sha512(h).is_some()).map(|h| h.to_ascii_lowercase()).collect()
}

/// Which Modrinth version each file (by sha512) is. Unknown files are simply missing from the map.
pub async fn identify(cl: &reqwest::Client, sha512s: &[String], cancel: &Cancel) -> Result<HashMap<String, Version>> {
    let hashes = hashes_ok(sha512s);
    let mut out = HashMap::new();
    for chunk in hashes.chunks(200) {
        let body = serde_json::json!({ "hashes": chunk, "algorithm": "sha512" });
        let bytes = net::post_json(cl, &format!("{API}/version_files"), &body, cancel, 32 * MB).await?;
        let map: HashMap<String, Version> = serde_json::from_slice(&bytes).context("Modrinth 回應格式錯誤")?;
        out.extend(map.into_iter().map(|(k, v)| (k.to_ascii_lowercase(), v)));
    }
    Ok(out)
}

/// The newest version for each file (by sha512) on `mc` with `loaders` (Modrinth's update check).
pub async fn latest(cl: &reqwest::Client, sha512s: &[String], mc: &str, loaders: &[&str], cancel: &Cancel) -> Result<HashMap<String, Version>> {
    let hashes = hashes_ok(sha512s);
    let mut out = HashMap::new();
    for chunk in hashes.chunks(200) {
        let body = serde_json::json!({ "hashes": chunk, "algorithm": "sha512", "loaders": loaders, "game_versions": [mc] });
        let bytes = net::post_json(cl, &format!("{API}/version_files/update"), &body, cancel, 32 * MB).await?;
        let map: HashMap<String, Version> = serde_json::from_slice(&bytes).context("Modrinth 回應格式錯誤")?;
        out.extend(map.into_iter().map(|(k, v)| (k.to_ascii_lowercase(), v)));
    }
    Ok(out)
}

/// An icon (PNG / JPEG / WebP / GIF) from the CDN, size-capped.
pub async fn icon_bytes(cl: &reqwest::Client, url: &str, cancel: &Cancel) -> Result<Vec<u8>> {
    anyhow::ensure!(safe_icon(url), "圖示位置不正確");
    net::get_bytes(cl, url, cancel, 2 * MB).await
}

/// The best version of a list for installing, among those with a safe file: with betas allowed (「模組更新含測試版」)
/// the newest of any type; otherwise the newest release, and only when there is no release at all the newest of any
/// type. Dates are RFC 3339, which sorts as text.
pub fn pick<'a>(vs: &'a [Version], kind: Kind, allow_beta: bool) -> Option<&'a Version> {
    let usable = || vs.iter().filter(move |v| v.file(kind).is_some());
    let newest = |it: &mut dyn Iterator<Item = &'a Version>| it.max_by(|a, b| a.date_published.cmp(&b.date_published));
    if allow_beta {
        return newest(&mut usable());
    }
    newest(&mut usable().filter(|v| v.is_release())).or_else(|| newest(&mut usable()))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn file(url: &str, name: &str, sha512: Option<&str>) -> File {
        let mut hashes = HashMap::new();
        if let Some(h) = sha512 {
            hashes.insert("sha512".to_string(), h.to_string());
        }
        File { url: url.into(), filename: name.into(), primary: true, size: 10, hashes }
    }

    #[test]
    fn only_safe_cdn_files_are_used() {
        let h = "a".repeat(128);
        assert!(safe_file(&file("https://cdn.modrinth.com/data/x/versions/y/a.jar", "a.jar", Some(&h)), Kind::Mod));
        assert!(!safe_file(&file("http://cdn.modrinth.com/data/x/a.jar", "a.jar", Some(&h)), Kind::Mod));
        assert!(!safe_file(&file("https://evil.example/a.jar", "a.jar", Some(&h)), Kind::Mod));
        assert!(!safe_file(&file("https://cdn.modrinth.com.evil.example/a.jar", "a.jar", Some(&h)), Kind::Mod));
        assert!(!safe_file(&file("https://cdn.modrinth.com/../a.jar", "a.jar", Some(&h)), Kind::Mod));
        assert!(!safe_file(&file("https://cdn.modrinth.com/data/a.jar", "a.jar", None), Kind::Mod));
        assert!(!safe_file(&file("https://cdn.modrinth.com/data/a.jar", "..\\a.jar", Some(&h)), Kind::Mod));
        assert!(!safe_file(&file("https://cdn.modrinth.com/data/a.zip", "a.zip", Some(&h)), Kind::Mod));
        assert!(safe_file(&file("https://cdn.modrinth.com/data/a.zip", "a.zip", Some(&h)), Kind::Shader));
        assert!(!safe_file(&file("https://cdn.modrinth.com/data/a.jar", ".a.jar", Some(&h)), Kind::Mod));
    }

    #[test]
    fn search_urls() {
        let q = Query {
            text: "sodium extra".into(),
            kind: Kind::Mod,
            sort: Sort::Relevance,
            category: Some("optimization".into()),
            mc: "1.21.1".into(),
            loader: Some(Loader::Fabric),
            offset: 20,
            limit: 20,
            client_only: false,
        };
        let u = search_url(&q);
        assert!(u.starts_with("https://api.modrinth.com/v2/search?query=sodium%20extra&facets="));
        assert!(u.contains("index=relevance&offset=20&limit=20"));
        let facets = u.split("facets=").nth(1).unwrap().split('&').next().unwrap();
        let decoded = String::from_utf8(
            facets
                .split('%')
                .enumerate()
                .flat_map(|(i, p)| {
                    if i == 0 {
                        p.as_bytes().to_vec()
                    } else {
                        let mut v = vec![u8::from_str_radix(&p[..2], 16).unwrap()];
                        v.extend_from_slice(&p.as_bytes()[2..]);
                        v
                    }
                })
                .collect(),
        )
        .unwrap();
        assert_eq!(decoded, r#"[["project_type:mod"],["versions:1.21.1"],["categories:fabric"],["categories:optimization"]]"#);
        // client mods only
        let qc = Query { client_only: true, ..q.clone() };
        assert!(search_url(&qc).contains("client_side%3Aoptional%22%2C%22client_side%3Arequired"));
        // an empty query is sorted by downloads (Modrinth's relevance needs words)
        let q2 = Query { text: " ".into(), kind: Kind::Shader, mc: "26.3".into(), loader: None, limit: 500, ..Default::default() };
        let u2 = search_url(&q2);
        assert!(u2.contains("index=downloads") && u2.contains("limit=100"));
        assert!(u2.contains("categories%3Airis"));
        let q3 = Query { kind: Kind::Mod, mc: "1.8.9".into(), loader: Some(Loader::Ornithe), limit: 20, ..Default::default() };
        assert!(search_url(&q3).contains("categories%3Aornithe%22%2C%22categories%3Aforge"));
    }

    #[test]
    fn picks_newest_release_with_a_safe_file() {
        let h = "b".repeat(128);
        let mk = |id: &str, ty: &str, date: &str, safe: bool| Version {
            id: id.into(),
            project_id: "p".into(),
            version_type: ty.into(),
            date_published: date.into(),
            files: vec![file(if safe { "https://cdn.modrinth.com/x.jar" } else { "https://x.example/x.jar" }, "x.jar", Some(&h))],
            ..Default::default()
        };
        let vs = vec![
            mk("a", "release", "2026-01-01T00:00:00Z", true),
            mk("b", "beta", "2026-03-01T00:00:00Z", true),
            mk("c", "release", "2026-02-01T00:00:00Z", false),
        ];
        // "c" is newer but its file is not on cdn.modrinth.com
        assert_eq!(pick(&vs, Kind::Mod, false).unwrap().id, "a");
        // betas allowed: the newest of any type
        assert_eq!(pick(&vs, Kind::Mod, true).unwrap().id, "b");
        // only betas: the newest one even when betas are not wanted (nothing else to install)
        let betas = vec![mk("b", "beta", "2026-03-01T00:00:00Z", true), mk("d", "alpha", "2026-01-01T00:00:00Z", true)];
        assert_eq!(pick(&betas, Kind::Mod, false).unwrap().id, "b");
        assert!(pick(&[], Kind::Mod, true).is_none());
    }

    #[test]
    fn version_json_parses_with_unknown_dependency_types() {
        let j = r#"{"id":"AAA","project_id":"P1","version_number":"1.0","version_type":"release","date_published":"2026-01-01T00:00:00Z",
            "game_versions":["1.21.1"],"loaders":["fabric"],"dependencies":[{"project_id":"P2","dependency_type":"required"},
            {"project_id":"P3","dependency_type":"something-new"}],"files":[]}"#;
        let v: Version = serde_json::from_str(j).unwrap();
        assert_eq!(v.dependencies[0].dependency_type, DepKind::Required);
        assert_eq!(v.dependencies[1].dependency_type, DepKind::Other);
        assert!(v.supports("1.21.1", &["fabric"]) && !v.supports("1.21", &["fabric"]));
    }
}
