//! The mod list as the player sees it: every jar of a version with its metadata, where it came from (the launcher's
//! records, Modrinth by sha512), whether it loads (`modcheck`) and whether a newer version exists.
//!
//! Caches behind it (all rebuilt from the disk if lost):
//! - `<instance>\.s1mp1e\hashes.json` — sha512 per file, valid while its size and time are unchanged;
//! - `<data>\cache\modrinth\files.json` — sha512 → Modrinth project / version (known ones forever, unknown ones
//!   asked again after a day);
//! - `<data>\cache\modrinth\projects.json` — titles, icons and descriptions (a day);
//! - `<instance>\.s1mp1e\updates.json` — the last update check, by the installed file's sha512.

use super::modcheck::{self, Jar};
use super::modmeta::JarKind;
use super::mods::{self, Managed, MetaCache, Record, State};
use super::paths::Game;
use super::util;
use super::{IconSrc, Loader, ModInfo, ModOrigin, ModSource};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashMap};
use std::path::{Path, PathBuf};

pub const DAY: u64 = 86_400;

fn mtime_of(p: &Path) -> u64 {
    std::fs::metadata(p).and_then(|m| m.modified()).ok().and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok()).map(|d| d.as_secs()).unwrap_or(0)
}

fn read_json<T: for<'de> Deserialize<'de> + Default>(p: &Path) -> T {
    std::fs::read(p).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default()
}

fn write_json<T: Serialize>(p: &Path, v: &T) -> std::io::Result<()> {
    if let Some(d) = p.parent() {
        std::fs::create_dir_all(d)?;
    }
    util::write_atomic(p, &serde_json::to_vec(v).map_err(std::io::Error::other)?)
}

// ------------------------------------------------------------------------------------------------ sha512 per file

#[derive(Serialize, Deserialize, Default, Clone, Debug, PartialEq)]
pub struct Hashes {
    /// file name → (size, mtime, sha512)
    #[serde(default)]
    pub files: BTreeMap<String, (u64, u64, String)>,
}

impl Hashes {
    pub fn path(game: &Game, mc: &str) -> PathBuf {
        game.instance_meta(mc).join("hashes.json")
    }
    pub fn load(game: &Game, mc: &str) -> Hashes {
        read_json(&Self::path(game, mc))
    }
    pub fn save(&self, game: &Game, mc: &str) -> std::io::Result<()> {
        write_json(&Self::path(game, mc), self)
    }
    pub fn get(&self, file: &str, size: u64, mtime: u64) -> Option<&str> {
        self.files.get(file).filter(|(s, t, _)| *s == size && *t == mtime).map(|(_, _, h)| h.as_str())
    }
    /// Hash every jar of `dir` that has no valid entry (slow: reads the files). Returns whether anything changed.
    pub fn fill(&mut self, dir: &Path) -> bool {
        let mut changed = false;
        let present: Vec<(String, PathBuf)> = mods::jar_files(dir);
        let names: std::collections::BTreeSet<&String> = present.iter().map(|(n, _)| n).collect();
        let before = self.files.len();
        self.files.retain(|k, _| names.contains(k));
        changed |= self.files.len() != before;
        for (name, path) in &present {
            let size = std::fs::metadata(path).map(|m| m.len()).unwrap_or(0);
            let mtime = mtime_of(path);
            if self.get(name, size, mtime).is_some() {
                continue;
            }
            if let Ok(h) = util::hash_file(path, util::HashKind::Sha512) {
                self.files.insert(name.clone(), (size, mtime, h));
                changed = true;
            }
        }
        changed
    }
}

// --------------------------------------------------------------------------------------------- Modrinth identity

#[derive(Serialize, Deserialize, Default, Clone, Debug, PartialEq)]
pub struct Ident {
    /// project id; empty = Modrinth does not know the file
    #[serde(default, rename = "p")]
    pub project: String,
    #[serde(default, rename = "v")]
    pub version: String,
    #[serde(default, rename = "n")]
    pub number: String,
    #[serde(default, rename = "d")]
    pub date: String,
    /// when it was asked (seconds)
    #[serde(default, rename = "t")]
    pub checked: u64,
}

#[derive(Serialize, Deserialize, Default, Clone, Debug, PartialEq)]
pub struct ProjectLite {
    #[serde(default)]
    pub slug: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub icon: Option<String>,
    #[serde(default)]
    pub description: String,
    #[serde(default)]
    pub client_side: String,
    #[serde(default)]
    pub checked: u64,
}

/// What Modrinth said about files and projects (shared by every version).
#[derive(Default, Clone, Debug, PartialEq)]
pub struct Idents {
    pub files: BTreeMap<String, Ident>,
    pub projects: BTreeMap<String, ProjectLite>,
}

impl Idents {
    fn dir(cache: &Path) -> PathBuf {
        cache.join("modrinth")
    }
    pub fn load(cache: &Path) -> Idents {
        let d = Self::dir(cache);
        Idents { files: read_json(&d.join("files.json")), projects: read_json(&d.join("projects.json")) }
    }
    pub fn save(&self, cache: &Path) -> std::io::Result<()> {
        let d = Self::dir(cache);
        write_json(&d.join("files.json"), &self.files)?;
        write_json(&d.join("projects.json"), &self.projects)
    }
    /// The known identity of a file (None: unknown or never asked).
    pub fn of(&self, sha512: &str) -> Option<&Ident> {
        self.files.get(sha512).filter(|i| !i.project.is_empty())
    }
    /// Files to ask Modrinth about: never asked, or unknown for more than a day.
    pub fn to_ask<'a>(&self, hashes: impl Iterator<Item = &'a str>, now: u64) -> Vec<String> {
        let mut v: Vec<String> = hashes
            .filter(|h| match self.files.get(*h) {
                None => true,
                Some(i) => i.project.is_empty() && now.saturating_sub(i.checked) > DAY,
            })
            .map(str::to_owned)
            .collect();
        v.sort();
        v.dedup();
        v
    }
    /// Projects whose title / icon is missing or older than a day.
    pub fn projects_to_ask(&self, now: u64) -> Vec<String> {
        let mut v: Vec<String> = self
            .files
            .values()
            .filter(|i| !i.project.is_empty())
            .map(|i| i.project.clone())
            .filter(|p| self.projects.get(p).is_none_or(|x| now.saturating_sub(x.checked) > DAY))
            .collect();
        v.sort();
        v.dedup();
        v
    }
}

// ------------------------------------------------------------------------------------------------- update checks

#[derive(Serialize, Deserialize, Default, Clone, Debug, PartialEq)]
pub struct Update {
    pub project: String,
    pub version_id: String,
    pub number: String,
    #[serde(default)]
    pub date: String,
    #[serde(default)]
    pub kind: String,
}

#[derive(Serialize, Deserialize, Default, Clone, Debug, PartialEq)]
pub struct Updates {
    /// when the check finished (seconds), and whether it included betas
    #[serde(default)]
    pub checked: u64,
    #[serde(default)]
    pub beta: bool,
    /// the installed file's sha512 → the newer version
    #[serde(default)]
    pub items: BTreeMap<String, Update>,
}

impl Updates {
    pub fn path(game: &Game, mc: &str) -> PathBuf {
        game.instance_meta(mc).join("updates.json")
    }
    pub fn load(game: &Game, mc: &str) -> Updates {
        read_json(&Self::path(game, mc))
    }
    pub fn save(&self, game: &Game, mc: &str) -> std::io::Result<()> {
        write_json(&Self::path(game, mc), self)
    }
    /// Is a check due (`hours` since the last one, or the beta setting changed)?
    pub fn due(&self, now: u64, beta: bool, hours: u64) -> bool {
        self.checked == 0 || self.beta != beta || now.saturating_sub(self.checked) > hours * 3600
    }
}

// --------------------------------------------------------------------------------------------------- the list

/// One jar with everything known about it.
#[derive(Clone, Debug, Default)]
pub struct Entry {
    pub jar: Jar,
    pub path: PathBuf,
    /// enabled name (`x.jar`)
    pub base: String,
    pub size: u64,
    pub sha512: Option<String>,
    pub record: Option<Record>,
}

/// Read the folder: jars, their metadata (cached), sizes, known hashes and records.
pub fn scan(game: &Game, mc: &str, st: &State, cache: &mut MetaCache, hashes: &Hashes) -> Vec<Entry> {
    let dir = game.instance_mods(mc);
    mods::jar_files(&dir)
        .into_iter()
        .map(|(file, path)| {
            let (base, enabled) = mods::split_name(&file).unwrap_or((file.clone(), true));
            let meta = cache.get(&path);
            let size = std::fs::metadata(&path).map(|m| m.len()).unwrap_or(0);
            let mtime = mtime_of(&path);
            let record = st.files.get(&base).cloned();
            let sha512 = hashes
                .get(&file, size, mtime)
                .map(str::to_owned)
                .or_else(|| record.as_ref().filter(|r| r.size == size && r.mtime == mtime).and_then(|r| r.sha512.clone()));
            let jar = Jar {
                file: file.clone(),
                enabled,
                meta,
                mtime,
                locked: record.as_ref().is_some_and(|r| r.lock.is_some()),
                pinned: record.as_ref().is_some_and(|r| r.source.launcher()),
            };
            Entry { jar, path, base, size, sha512, record }
        })
        .collect()
}

/// What a version's list shows, plus the set-level problems (fatal first).
pub fn infos(mc: &str, loader: Loader, st: &State, entries: &[Entry], idents: &Idents, updates: &Updates) -> (Vec<ModInfo>, Vec<String>) {
    let jars: Vec<Jar> = entries.iter().map(|e| e.jar.clone()).collect();
    let an = modcheck::analyze(&jars, mc, loader);
    // the version each current file replaced (退回上一版): the newest change that put this file in
    let mut rollback: HashMap<&str, &str> = HashMap::new();
    for tx in st.history.iter() {
        for c in &tx.changes {
            if let (Some(added), Some(_), Some(v)) = (&c.added, &c.removed, &c.version) {
                rollback.insert(added.as_str(), v.as_str());
            }
        }
    }
    let project_title = |p: &str| idents.projects.get(p).map(|x| x.title.clone()).filter(|t| !t.is_empty());
    let mut out: Vec<ModInfo> = entries
        .iter()
        .enumerate()
        .map(|(i, e)| {
            let rec = e.record.as_ref();
            let ident = e.sha512.as_deref().and_then(|h| idents.of(h));
            let project = rec.and_then(|r| r.project.clone()).or_else(|| ident.map(|x| x.project.clone()));
            let lite = project.as_deref().and_then(|p| idents.projects.get(p));
            let managed = rec.map(|r| r.source);
            let source = match managed {
                Some(Managed::Glass) => ModSource::Glass,
                Some(Managed::Player) | None => ModSource::User,
                Some(_) => ModSource::Recommended,
            };
            let origin = match managed {
                Some(m) if m.launcher() => ModOrigin::Launcher,
                _ if project.is_some() => ModOrigin::Modrinth,
                _ => ModOrigin::Manual,
            };
            let meta = &e.jar.meta;
            let is_api = meta.id.as_deref().is_some_and(|i| i == "fabric-api" || i == "fabric");
            let required = matches!(managed, Some(Managed::Glass) | Some(Managed::Stack)) || (loader == Loader::Fabric && is_api && e.jar.enabled);
            let raw_version = meta
                .version
                .clone()
                .filter(|v| !v.contains("${"))
                .or_else(|| rec.and_then(|r| r.version_number.clone()))
                .or_else(|| ident.map(|x| x.number.clone()));
            let version = modcheck::clean_version(raw_version.as_deref().unwrap_or(""), mc);
            let name = meta
                .name
                .clone()
                .filter(|n| !n.trim().is_empty())
                .or_else(|| project.as_deref().and_then(project_title))
                .unwrap_or_else(|| modcheck::stem(&e.jar.file));
            let problems: Vec<String> = an.problems.iter().filter(|p| p.file() == e.jar.file && p.fatal()).map(|p| p.text()).collect();
            let why = an.why.get(i).cloned().flatten();
            let note = why.as_ref().map(|w| w.text()).or_else(|| problems.first().cloned());
            let copies = an
                .problems
                .iter()
                .find_map(|p| match p {
                    modcheck::Problem::Duplicate { winner, others, .. } if winner == &e.jar.file => Some(others.len() as u32 + 1),
                    _ => None,
                })
                .unwrap_or(0);
            let icon = match &meta.icon {
                Some(entry) => Some(IconSrc::Jar { mc: mc.to_string(), file: e.jar.file.clone(), entry: entry.clone() }),
                None => lite.and_then(|l| l.icon.clone()).map(IconSrc::Url),
            };
            let update = e
                .sha512
                .as_deref()
                .and_then(|h| updates.items.get(h))
                .filter(|u| e.jar.enabled && an.loads(i) && !rec.and_then(|r| r.version_id.as_deref()).is_some_and(|v| v == u.version_id))
                .map(|u| modcheck::clean_version(&u.number, mc));
            let dep_of = rec.map(|r| r.dep_of.iter().map(|d| project_title(d).unwrap_or_else(|| d.clone())).collect()).unwrap_or_default();
            ModInfo {
                file: e.jar.file.clone(),
                name,
                version,
                source,
                origin,
                enabled: e.jar.enabled,
                required,
                id: meta.id.clone(),
                loads: an.loads(i),
                note,
                problems,
                project,
                icon,
                size: e.size,
                added: rec.map(|r| r.added).filter(|a| *a > 0).unwrap_or(e.jar.mtime),
                update,
                locked: rec.and_then(|r| r.lock.as_ref()).map(|l| l.reason.clone()),
                rollback: rollback.get(e.base.as_str()).map(|v| modcheck::clean_version(v, mc)),
                dep_of,
                copies,
                description: meta.description.clone().or_else(|| lite.map(|l| l.description.clone()).filter(|d| !d.is_empty())),
                authors: meta.authors.clone(),
            }
        })
        .collect();
    out.sort_by_cached_key(|m| (m.source != ModSource::Glass, m.name.to_lowercase()));
    let mut problems: Vec<(bool, String)> = an.problems.iter().map(|p| (!p.fatal(), p.text())).collect();
    problems.sort();
    (out, problems.into_iter().map(|(_, t)| t).collect())
}

/// Hashes of the enabled jars that load and are Fabric/Forge mods, for the update check.
pub fn loaded_hashes(mc: &str, loader: Loader, entries: &[Entry]) -> Vec<String> {
    let jars: Vec<Jar> = entries.iter().map(|e| e.jar.clone()).collect();
    let an = modcheck::analyze(&jars, mc, loader);
    entries.iter().enumerate().filter(|(i, e)| an.loads(*i) && e.jar.meta.kind != JarKind::Other).filter_map(|(_, e)| e.sha512.clone()).collect()
}

#[cfg(test)]
mod tests {
    use super::super::modmeta::fabric_jar;
    use super::*;

    #[test]
    fn list_merges_records_idents_updates_and_analysis() {
        let root = util::tmp_dir("modlib");
        let game = Game::new(root.clone());
        let mc = "1.21.1";
        let dir = game.instance_mods(mc);
        std::fs::create_dir_all(&dir).unwrap();
        fabric_jar(&dir.join("sodium.jar"), r#"{"id":"sodium","name":"Sodium","version":"mc1.21.1-0.6.0-fabric","icon":"assets/sodium/icon.png"}"#, &[]);
        fabric_jar(&dir.join("sodium-old.jar"), r#"{"id":"sodium","name":"Sodium","version":"0.5.11"}"#, &[]);
        fabric_jar(&dir.join("hud.jar"), r#"{"id":"hud","version":"1.0","depends":{"cloth-config":"*"}}"#, &[]);
        fabric_jar(&dir.join("off.jar.disabled"), r#"{"id":"off","version":"2"}"#, &[]);
        let mut hashes = Hashes::default();
        assert!(hashes.fill(&dir));
        assert!(!hashes.fill(&dir), "nothing to do the second time");
        let h_sodium = hashes.files["sodium.jar"].2.clone();
        let mut st = State::default();
        st.files.insert(
            "sodium.jar".into(),
            Record {
                source: Managed::Player,
                project: Some("AANobbMI".into()),
                version_id: Some("v060".into()),
                lock: Some(mods::Lock { reason: "玻璃".into(), at: 1 }),
                ..Default::default()
            },
        );
        st.history.push(mods::Tx {
            id: 1,
            at: 1,
            title: "更新 Sodium".into(),
            changes: vec![mods::Change {
                added: Some("sodium.jar".into()),
                removed: Some("sodium-0.5.jar".into()),
                version: Some("0.5.11+mc1.21.1".into()),
                ..Default::default()
            }],
        });
        let mut idents = Idents::default();
        idents
            .files
            .insert(h_sodium.clone(), Ident { project: "AANobbMI".into(), version: "v060".into(), number: "0.6.0".into(), checked: 1, ..Default::default() });
        idents
            .projects
            .insert("AANobbMI".into(), ProjectLite { title: "Sodium".into(), icon: Some("https://cdn.modrinth.com/i.png".into()), ..Default::default() });
        let mut updates = Updates::default();
        updates.items.insert(
            h_sodium.clone(),
            Update { project: "AANobbMI".into(), version_id: "v061".into(), number: "mc1.21.1-0.6.1-fabric".into(), ..Default::default() },
        );
        let mut cache = MetaCache::default();
        let entries = scan(&game, mc, &st, &mut cache, &hashes);
        let (list, problems) = infos(mc, Loader::Fabric, &st, &entries, &idents, &updates);
        let get = |f: &str| list.iter().find(|m| m.file == f).unwrap();
        let s = get("sodium.jar");
        assert!(s.loads && s.locked.as_deref() == Some("玻璃") && s.copies == 2);
        assert_eq!(s.version, "0.6.0");
        assert_eq!(s.update.as_deref(), Some("0.6.1"));
        assert_eq!(s.rollback.as_deref(), Some("0.5.11"));
        assert_eq!(s.origin, ModOrigin::Modrinth);
        assert!(matches!(&s.icon, Some(IconSrc::Jar { entry, .. }) if entry == "assets/sodium/icon.png"));
        let old = get("sodium-old.jar");
        assert!(!old.loads && old.note.as_deref().is_some_and(|n| n.contains("sodium.jar")));
        let hud = get("hud.jar");
        assert!(hud.loads && hud.origin == ModOrigin::Manual && hud.problems.len() == 1, "{hud:?}");
        assert!(!get("off.jar.disabled").loads);
        assert!(problems.first().is_some_and(|p| p.contains("cloth-config")), "fatal first: {problems:?}");
        let lh = loaded_hashes(mc, Loader::Fabric, &entries);
        assert_eq!(lh.len(), 2, "sodium.jar and hud.jar");
        // identity cache: what to ask
        let now = 10 * DAY;
        let all: Vec<String> = hashes.files.values().map(|(_, _, h)| h.clone()).collect();
        let ask = idents.to_ask(all.iter().map(|s| s.as_str()), now);
        assert_eq!(ask.len(), 3, "sodium.jar is known");
        idents.files.insert(ask[0].clone(), Ident { checked: now - 3600, ..Default::default() });
        assert_eq!(idents.to_ask(all.iter().map(|s| s.as_str()), now).len(), 2, "asked an hour ago: not again");
        assert_eq!(idents.projects_to_ask(now), vec!["AANobbMI".to_string()]);
        idents.save(&root.join("cache")).unwrap();
        assert_eq!(Idents::load(&root.join("cache")), idents);
        let _ = std::fs::remove_dir_all(&root);
    }

    /// Real jars (read only) against the real Modrinth API: S1MP1E_TEST_MODS=<folder> [S1MP1E_TEST_MC=26.3]
    /// cargo test --release real_jars -- --ignored --nocapture
    #[test]
    #[ignore]
    fn real_jars_against_modrinth() {
        use super::super::{modmeta, modrinth, net};
        let Ok(dir) = std::env::var("S1MP1E_TEST_MODS") else { return };
        let dir = PathBuf::from(dir);
        let mc = std::env::var("S1MP1E_TEST_MC").unwrap_or_else(|_| "26.3".into());
        let mut h = Hashes::default();
        h.fill(&dir);
        let hashes: Vec<String> = h.files.values().map(|v| v.2.clone()).collect();
        let rt = tokio::runtime::Builder::new_current_thread().enable_all().build().unwrap();
        rt.block_on(async {
            let cl = net::client();
            let c = net::Cancel::new();
            let ids = modrinth::identify(&cl, &hashes, &c).await.unwrap();
            let latest = modrinth::latest(&cl, &hashes, &mc, &["fabric"], &c).await.unwrap();
            let pids: Vec<String> = ids.values().map(|v| v.project_id.clone()).collect();
            let ps = modrinth::projects(&cl, &pids, &c).await.unwrap();
            let title = |p: &str| ps.iter().find(|x| x.id == p).map(|x| x.title.clone()).unwrap_or_default();
            for (file, (_, _, sha)) in &h.files {
                match ids.get(sha) {
                    Some(v) => {
                        let l = latest.get(sha);
                        let newer = l.is_some_and(|l| {
                            l.id != v.id && super::super::modcheck::is_newer(&l.version_number, &l.date_published, &v.version_number, &v.date_published, &mc)
                        });
                        println!(
                            "{file}: {} {} ({}) latest {:?}{}",
                            v.project_id,
                            title(&v.project_id),
                            v.version_number,
                            l.map(|l| (&l.version_number, &l.version_type)),
                            if newer { " → 有更新" } else { "" }
                        );
                    }
                    None => println!("{file}: Modrinth 不認得"),
                }
            }
        });
        let jars: Vec<Jar> = mods::jar_files(&dir)
            .iter()
            .map(|(f, p)| Jar {
                file: f.clone(),
                enabled: !f.ends_with(".disabled"),
                meta: modmeta::read_jar(p, true).unwrap_or_default(),
                ..Default::default()
            })
            .collect();
        let an = modcheck::analyze(&jars, &mc, Loader::Fabric);
        for (i, j) in jars.iter().enumerate() {
            if !an.loads(i) {
                println!("不載入 {}: {:?}", j.file, an.why[i]);
            }
        }
        for p in &an.problems {
            println!("問題：{}", p.text());
        }
    }
}
