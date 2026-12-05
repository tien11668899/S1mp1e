//! Turning "install this project" / "update these mods" into a `modops::Plan` with Modrinth (audit-01 §3 "相依"):
//! the version for this Minecraft version and loader, its required dependencies (with the versions they name),
//! refusal when an installed mod is declared incompatible, replacement of older copies of the same project — never
//! of a locked one unless the player said to unlock it.

use super::modlib::Idents;
use super::modops::{Add, Plan, Source};
use super::modrinth::{self, DepKind, Kind, Version};
use super::mods::{self, Managed, MetaCache, Record};
use super::net::Cancel;
use super::paths::Game;
use super::util::{self, Digest};
use super::Loader;
use anyhow::{anyhow, bail, Result};
use std::collections::BTreeSet;
use std::path::PathBuf;

/// A jar in the folder, by what it is on Modrinth.
#[derive(Clone, Debug, Default)]
pub struct Installed {
    pub file: String,
    pub enabled: bool,
    pub name: String,
    pub project: Option<String>,
    pub version_id: Option<String>,
    pub locked: Option<String>,
}

/// The folder's jars with their Modrinth identity (records first, then what Modrinth said about the sha512).
pub fn installed(game: &Game, mc: &str, idents: &Idents, cache: &mut MetaCache) -> Vec<Installed> {
    let st = mods::load_state(game, mc);
    let hashes = super::modlib::Hashes::load(game, mc);
    super::modlib::scan(game, mc, &st, cache, &hashes)
        .into_iter()
        .map(|e| {
            let ident = e.sha512.as_deref().and_then(|h| idents.of(h));
            let rec = e.record.as_ref();
            Installed {
                name: e.jar.name(),
                project: rec.and_then(|r| r.project.clone()).or_else(|| ident.map(|i| i.project.clone())),
                version_id: rec.and_then(|r| r.version_id.clone()).or_else(|| ident.map(|i| i.version.clone())),
                locked: rec.and_then(|r| r.lock.as_ref()).map(|l| l.reason.clone()),
                enabled: e.jar.enabled,
                file: e.jar.file,
            }
        })
        .collect()
}

/// The player has to unlock a mod first: the UI asks, then sends the command again with `unlock`.
#[derive(Debug)]
pub struct NeedsUnlock {
    pub name: String,
    pub reason: String,
}

impl std::fmt::Display for NeedsUnlock {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        if self.reason.is_empty() {
            write!(f, "「{}」已鎖定版本", self.name)
        } else {
            write!(f, "「{}」已鎖定版本（{}）", self.name, self.reason)
        }
    }
}
impl std::error::Error for NeedsUnlock {}

/// What a plan needs that is not in it (dependencies without a version for this Minecraft version, …).
pub type Notes = Vec<String>;

fn add_for(v: &Version, label: &str, dep_of: Option<&str>) -> Result<Add> {
    let f = v.file(Kind::Mod).ok_or_else(|| anyhow!("「{label}」沒有可以安全下載的檔案"))?;
    let sha512 = f.sha512().ok_or_else(|| anyhow!("「{label}」沒有 sha512"))?;
    Ok(Add {
        file: f.filename.clone(),
        enabled: true,
        source: Source::Download { url: f.url.clone(), sha512: sha512.clone(), size: f.size },
        record: Record {
            source: Managed::Player,
            project: Some(v.project_id.clone()),
            version_id: Some(v.id.clone()),
            version_number: Some(v.version_number.clone()),
            sha512: Some(sha512.hex),
            dep_of: dep_of.map(|d| vec![d.to_string()]).unwrap_or_default(),
            added: util::now_secs(),
            ..Default::default()
        },
        label: label.to_string(),
    })
}

/// Resolve a project to the version to install for `mc` / `loader`: `want` if it fits, else the newest release
/// (betas only when allowed, or when there is nothing else).
async fn resolve(cl: &reqwest::Client, project: &str, want: Option<&str>, mc: &str, loader: Loader, beta: bool, cancel: &Cancel) -> Result<Option<Version>> {
    let loaders = modrinth::loaders(Kind::Mod, loader);
    if let Some(id) = want {
        let vs = modrinth::versions(cl, &[id.to_string()], cancel).await?;
        if let Some(v) = vs.into_iter().find(|v| v.supports(mc, &loaders) && v.file(Kind::Mod).is_some()) {
            return Ok(Some(v));
        }
    }
    let vs = modrinth::project_versions(cl, project, mc, &loaders, cancel).await?;
    Ok(modrinth::pick(&vs, Kind::Mod, beta).cloned())
}

/// Add `v`'s required dependencies that are not installed (recursively, at most four deep); refuse when an installed
/// mod is one it declares incompatible.
#[allow(clippy::too_many_arguments)]
async fn add_deps(
    plan: &mut Plan,
    notes: &mut Notes,
    have: &[Installed],
    seen: &mut BTreeSet<String>,
    v: &Version,
    label: &str,
    mc: &str,
    loader: Loader,
    beta: bool,
    depth: u32,
    cl: &reqwest::Client,
    cancel: &Cancel,
) -> Result<()> {
    for d in &v.dependencies {
        cancel.check()?;
        let project = match (&d.project_id, &d.version_id) {
            (Some(p), _) => p.clone(),
            (None, Some(vid)) => match modrinth::versions(cl, std::slice::from_ref(vid), cancel).await?.into_iter().next() {
                Some(x) => x.project_id,
                None => continue,
            },
            _ => continue,
        };
        match d.dependency_type {
            DepKind::Incompatible => {
                if let Some(i) = have.iter().find(|i| i.enabled && i.project.as_deref() == Some(project.as_str())) {
                    bail!("「{label}」和已安裝的「{}」不相容，請先停用或刪除「{}」", i.name, i.name);
                }
            }
            DepKind::Required => {
                if !seen.insert(project.clone()) {
                    continue;
                }
                if have.iter().any(|i| i.enabled && i.project.as_deref() == Some(project.as_str())) {
                    continue;
                }
                if depth >= 4 {
                    notes.push(format!("「{label}」的前置相依太深，沒有全部裝上"));
                    continue;
                }
                match resolve(cl, &project, d.version_id.as_deref(), mc, loader, beta, cancel).await? {
                    Some(dv) => {
                        let title = match modrinth::project(cl, &project, cancel).await {
                            Ok(p) if !p.title.is_empty() => p.title,
                            _ => dv.name.clone(),
                        };
                        plan.adds.push(add_for(&dv, &title, Some(&v.project_id))?);
                        Box::pin(add_deps(plan, notes, have, seen, &dv, &title, mc, loader, beta, depth + 1, cl, cancel)).await?;
                    }
                    None => notes.push(format!("「{label}」需要的前置模組（{project}）沒有支援 {mc} 的版本")),
                }
            }
            _ => {}
        }
    }
    Ok(())
}

/// Install `project` (a specific `version`, or the best one), replacing older copies of it.
#[allow(clippy::too_many_arguments)]
pub async fn install(
    have: &[Installed],
    project: &str,
    title: &str,
    version: Option<&str>,
    mc: &str,
    loader: Loader,
    beta: bool,
    unlock: bool,
    cl: &reqwest::Client,
    cancel: &Cancel,
) -> Result<(Plan, Notes)> {
    let v = resolve(cl, project, version, mc, loader, beta, cancel).await?.ok_or_else(|| anyhow!("「{title}」沒有支援 {mc}（{}）的版本", loader.name()))?;
    let mut plan = Plan { title: format!("安裝 {title}"), ..Default::default() };
    let old: Vec<&Installed> = have.iter().filter(|i| i.project.as_deref() == Some(project)).collect();
    if old.iter().any(|i| i.version_id.as_deref() == Some(v.id.as_str()) && i.enabled) && version.is_none() {
        bail!("「{title}」已經是最新的版本");
    }
    if let Some(l) = old.iter().find(|i| i.locked.is_some()) {
        if !unlock {
            return Err(NeedsUnlock { name: l.name.clone(), reason: l.locked.clone().unwrap_or_default() }.into());
        }
    }
    if !old.is_empty() {
        plan.title = format!("更新 {title}");
    }
    plan.removes.extend(old.iter().map(|i| i.file.clone()));
    plan.adds.push(add_for(&v, title, None)?);
    let mut notes = Vec::new();
    let mut seen = BTreeSet::from([project.to_string()]);
    add_deps(&mut plan, &mut notes, have, &mut seen, &v, title, mc, loader, beta, 1, cl, cancel).await?;
    Ok((plan, notes))
}

/// Several projects at once (another version's mods, a share code): (project, wanted version) → one plan of the
/// ones that are not installed and have a version for `mc`; the rest are listed by name in the second list.
#[allow(clippy::too_many_arguments)]
pub async fn install_many(
    have: &[Installed],
    items: &[(String, Option<String>)],
    mc: &str,
    loader: Loader,
    beta: bool,
    title: String,
    cl: &reqwest::Client,
    cancel: &Cancel,
) -> Result<(Plan, Notes, Vec<String>)> {
    let ids: Vec<String> = items.iter().map(|(p, _)| p.clone()).collect();
    let projects = modrinth::projects(cl, &ids, cancel).await?;
    let title_of = |p: &str| projects.iter().find(|x| x.id == p || x.slug == p).map(|x| x.title.clone()).unwrap_or_else(|| p.to_string());
    let mut plan = Plan { title, ..Default::default() };
    let mut notes = Vec::new();
    let mut missing = Vec::new();
    let mut seen: BTreeSet<String> = BTreeSet::new();
    for (p, want) in items {
        cancel.check()?;
        if have.iter().any(|i| i.project.as_deref() == Some(p.as_str())) || !seen.insert(p.clone()) {
            continue;
        }
        let t = title_of(p);
        match resolve(cl, p, want.as_deref(), mc, loader, beta, cancel).await? {
            Some(v) => {
                plan.adds.push(add_for(&v, &t, None)?);
                add_deps(&mut plan, &mut notes, have, &mut seen, &v, &t, mc, loader, beta, 1, cl, cancel).await?;
            }
            None => missing.push(t),
        }
    }
    Ok((plan, notes, missing))
}

/// Update `targets` (file → Modrinth version id) in one plan; locked ones only with `unlock`.
#[allow(clippy::too_many_arguments)]
pub async fn update(
    have: &[Installed],
    targets: &[(String, String)],
    mc: &str,
    loader: Loader,
    beta: bool,
    unlock: bool,
    cl: &reqwest::Client,
    cancel: &Cancel,
) -> Result<(Plan, Notes)> {
    let ids: Vec<String> = targets.iter().map(|(_, v)| v.clone()).collect();
    let versions = modrinth::versions(cl, &ids, cancel).await?;
    let loaders = modrinth::loaders(Kind::Mod, loader);
    let mut plan = Plan::default();
    let mut notes = Vec::new();
    let mut seen: BTreeSet<String> = BTreeSet::new();
    let mut names = Vec::new();
    for (file, vid) in targets {
        let Some(i) = have.iter().find(|i| &i.file == file) else { continue };
        if let Some(reason) = &i.locked {
            if !unlock {
                if targets.len() == 1 {
                    return Err(NeedsUnlock { name: i.name.clone(), reason: reason.clone() }.into());
                }
                continue; // update-all skips locked mods
            }
        }
        let Some(v) = versions.iter().find(|v| &v.id == vid && v.supports(mc, &loaders)) else {
            notes.push(format!("「{}」的新版本不支援 {mc}", i.name));
            continue;
        };
        seen.insert(v.project_id.clone());
        plan.removes.push(i.file.clone());
        // a disabled mod stays disabled
        let mut a = add_for(v, &i.name, None)?;
        a.enabled = i.enabled;
        plan.adds.push(a);
        names.push(i.name.clone());
    }
    for v in versions.iter() {
        if plan.adds.iter().any(|a| a.record.version_id.as_deref() == Some(v.id.as_str())) {
            let label = have.iter().find(|i| i.project.as_deref() == Some(v.project_id.as_str())).map(|i| i.name.clone()).unwrap_or_default();
            add_deps(&mut plan, &mut notes, have, &mut seen, v, &label, mc, loader, beta, 1, cl, cancel).await?;
        }
    }
    plan.title = match names.len() {
        0 => "更新".into(),
        1 => format!("更新 {}", names[0]),
        n => format!("全部更新（{n} 個）"),
    };
    Ok((plan, notes))
}

/// Resource packs and shader packs: one verified `.zip` into the shared folder (`resourcepacks` / `shaderpacks`).
/// Returns the file name. An identical file already there counts as installed.
#[expect(clippy::too_many_arguments, reason = "what to install, where, and the network context it runs in")]
pub async fn install_pack(
    game: &Game,
    kind: Kind,
    project: &str,
    version: Option<&str>,
    mc: &str,
    cl: &reqwest::Client,
    cancel: &Cancel,
    progress: &super::net::Progress,
) -> Result<String> {
    let folder = match kind {
        Kind::ResourcePack => "resourcepacks",
        Kind::Shader => "shaderpacks",
        Kind::Mod => bail!("模組要用模組的安裝流程"),
    };
    let loaders = modrinth::loaders(kind, Loader::Fabric);
    let vs = match version {
        Some(id) => modrinth::versions(cl, &[id.to_string()], cancel).await?,
        None => modrinth::project_versions(cl, project, mc, &loaders, cancel).await?,
    };
    let v = modrinth::pick(&vs, kind, false).ok_or_else(|| anyhow!("沒有支援 {mc} 的版本"))?;
    let f = v.file(kind).ok_or_else(|| anyhow!("沒有可以安全下載的檔案"))?;
    let sha512: Digest = f.sha512().ok_or_else(|| anyhow!("沒有 sha512"))?;
    let dir: PathBuf = game.root.join(folder);
    std::fs::create_dir_all(&dir)?;
    let dest = dir.join(&f.filename);
    if util::file_matches(&dest, &sha512, Some(f.size)) {
        return Ok(f.filename.clone());
    }
    if dest.exists() {
        bail!("{folder} 裡已經有不同內容的 {}", f.filename);
    }
    super::net::ensure_space(&dir, f.size)?;
    let spec = super::net::FileSpec { url: f.url.clone(), dest, hash: Some(sha512), size: Some(f.size).filter(|s| *s > 0) };
    super::net::download(cl, &spec, cancel, progress).await?;
    Ok(f.filename.clone())
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Plans only (Modrinth metadata, no downloads): cargo test --release plans_against -- --ignored --nocapture
    #[test]
    #[ignore]
    fn plans_against_modrinth() {
        let rt = tokio::runtime::Builder::new_current_thread().enable_all().build().unwrap();
        rt.block_on(async {
            let cl = crate::core::net::client();
            let c = Cancel::new();
            // RSO needs Sodium: both come in
            let (p, notes) =
                install(&[], "reeses-sodium-options", "Reese's Sodium Options", None, "1.21.1", Loader::Fabric, false, false, &cl, &c).await.unwrap();
            let names: Vec<String> = p.adds.iter().map(|a| format!("{} [{}] dep_of={:?}", a.label, a.file, a.record.dep_of)).collect();
            println!("{} → {names:#?} {notes:?}", p.title);
            assert!(p.adds.len() >= 2 && p.adds.iter().any(|a| a.label.contains("Sodium") && !a.record.dep_of.is_empty()));
            // with Sodium installed only RSO comes in
            let have =
                vec![Installed { file: "sodium.jar".into(), enabled: true, name: "Sodium".into(), project: Some("AANobbMI".into()), ..Default::default() }];
            let (p, _) = install(&have, "reeses-sodium-options", "RSO", None, "1.21.1", Loader::Fabric, false, false, &cl, &c).await.unwrap();
            assert_eq!(p.adds.len(), 1, "{:?}", p.adds.iter().map(|a| &a.label).collect::<Vec<_>>());
            // a locked older copy needs the player's go-ahead
            let have = vec![Installed {
                file: "rso-old.jar".into(),
                enabled: true,
                name: "RSO".into(),
                project: Some("Bh37bMuy".into()),
                version_id: Some("x".into()),
                locked: Some("玻璃".into()),
            }];
            let e = install(&have, "Bh37bMuy", "RSO", None, "1.21.1", Loader::Fabric, false, false, &cl, &c).await.unwrap_err();
            assert!(e.downcast_ref::<NeedsUnlock>().is_some(), "{e:#}");
            let (p, _) = install(&have, "Bh37bMuy", "RSO", None, "1.21.1", Loader::Fabric, false, true, &cl, &c).await.unwrap();
            assert_eq!(p.removes, vec!["rso-old.jar".to_string()]);
            assert!(p.title.starts_with("更新"));
            // a project without a build for the version
            let e = install(&[], "sodium", "Sodium", None, "1.8.9", Loader::Ornithe, false, false, &cl, &c).await.unwrap_err();
            println!("1.8.9: {e:#}");
        });
    }
}
