//! The engine's mod work: a queue of changes (one at a time per launcher), searches, project details and icons.
//! Every change is planned (`modplan` / `modops` / `modshare`), staged in the background, checked, and committed
//! under the version's lock; a change that would leave mods unable to load — and every import — waits for the
//! player (`Event::Ask`).

use super::super::lock::FileLock;
use super::super::modlib;
use super::super::modops::{self, Add, Plan, Source, Staged};
use super::super::modplan;
use super::super::modrinth;
use super::super::mods::{self, Managed, Record};
use super::super::modshare::{self, Dropped};
use super::super::net::{self, Cancel};
use super::super::util;
use super::super::versions;
use super::super::*;
use super::{user_message, Engine, Internal, INTERNAL_ERROR};
use std::collections::VecDeque;
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;

pub(super) enum ModJob {
    Install {
        kind: ModKind,
        project: String,
        title: String,
        version: Option<String>,
        unlock: bool,
    },
    Update {
        files: Vec<String>,
        unlock: bool,
    },
    /// already planned on the engine thread (delete, rollback, undo, on/off, dedupe); `trust`: the player already
    /// accepted what it breaks (no second question)
    Local {
        key: String,
        plan: Plan,
        trust: bool,
    },
    /// several projects at once (another version's mods, a share code); always shown before it is applied
    Many {
        title: String,
        intro: String,
        items: Vec<(String, Option<String>)>,
    },
    /// dropped / picked files
    Import {
        paths: Vec<PathBuf>,
    },
    Export {
        full: bool,
        folder: PathBuf,
    },
}

impl ModJob {
    fn key_title(&self) -> (String, String) {
        match self {
            ModJob::Install { project, title, .. } => (project.clone(), format!("安裝 {title}")),
            ModJob::Update { files, .. } => (files.first().cloned().unwrap_or_default(), if files.len() == 1 { "更新".into() } else { "全部更新".into() }),
            ModJob::Local { key, plan, .. } => (key.clone(), plan.title.clone()),
            ModJob::Many { title, .. } => (String::new(), title.clone()),
            ModJob::Import { .. } => (String::new(), "匯入".into()),
            ModJob::Export { .. } => (String::new(), "匯出".into()),
        }
    }
    /// the command that asks for this job again (with `unlock`)
    fn retry_unlocked(&self) -> Option<Command> {
        match self {
            ModJob::Install { kind, project, title, version, .. } => {
                Some(Command::InstallProject { kind: *kind, project: project.clone(), title: title.clone(), version: version.clone(), unlock: true })
            }
            ModJob::Update { files, .. } => Some(Command::UpdateMods { files: files.clone(), unlock: true }),
            _ => None,
        }
    }
}

pub(super) struct ModRun {
    pub id: u64,
    pub key: String,
    pub title: String,
    pub done: Arc<AtomicU64>,
    pub total: Arc<AtomicU64>,
    pub retry: Option<Command>,
}

/// The mod state the engine keeps.
#[derive(Default)]
pub(super) struct ModWork {
    pub queue: VecDeque<(u64, String, ModJob)>,
    pub running: Option<ModRun>,
    /// staged changes waiting for the player: id → (version, staged, S1mp1e settings it carries)
    pub pending: Vec<(u64, String, Staged, Option<PathBuf>)>,
    /// S1mp1e settings an applied import carried, waiting for the player's yes
    pub settings: Vec<(u64, PathBuf)>,
    pub undo: Option<String>,
    /// Modrinth projects of resource / shader packs this launcher put in the shared folders
    pub packs: Vec<String>,
    /// files this launcher wrote that "show in Explorer" may point at (exports)
    pub written: Vec<PathBuf>,
    /// the next launch skips the mod check (the player chose "仍要啟動")
    pub skip_check: bool,
    /// a server to join with the next start ("加入"): kept through the mod questions, dropped once the game runs
    pub join: Option<String>,
    /// the next preparation only installs ("下載這個版本")
    pub install_only: bool,
    /// a world to open with the next start ("開始"): kept through the mod questions, dropped once the game runs
    pub world: Option<String>,
    /// open that world to friends once it loads (連機 → 開放世界給朋友)
    pub invite: bool,
    /// the player answered the fullscreen question for this start
    pub skip_perf: bool,
    /// launch when the running fix is done ("補齊後啟動" / "停用後啟動")
    pub play_after: bool,
}

/// When a staged change needs the player's yes.
pub(super) enum Confirm {
    /// the player already accepted it
    Never,
    /// only if it leaves mods unable to load
    IfProblems,
    /// always, with this summary first
    Always(String),
}

pub(super) enum ModMsg {
    Progress(u64, u64, u64),
    Staged(u64, String, Result<(Staged, Vec<String>), String>, Confirm, Option<PathBuf>),
    Done(u64, String, Result<String, String>),
    Emit(Event),
    /// a launch stopped before the loader: the mods that would load have these problems
    Problems(u64, Vec<super::super::modcheck::Problem>),
}

/// A mod job that panicked: finished with an error, so the queue goes on.
fn mod_failed(id: u64) -> Internal {
    Internal::Mod(ModMsg::Done(id, String::new(), Err(INTERNAL_ERROR.into())))
}

fn kind_of(k: ModKind) -> modrinth::Kind {
    match k {
        ModKind::Mod => modrinth::Kind::Mod,
        ModKind::ResourcePack => modrinth::Kind::ResourcePack,
        ModKind::Shader => modrinth::Kind::Shader,
    }
}

fn packs_path(cache: &std::path::Path) -> PathBuf {
    cache.join("modrinth").join("packs.json")
}

pub(super) fn load_packs(cache: &std::path::Path) -> Vec<String> {
    std::fs::read(packs_path(cache)).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default()
}

/// Copy a resource / shader pack into its shared folder (an identical file there counts as done; a different one
/// with the same name gets a free name). Returns the file name used.
fn place_pack(src: &std::path::Path, folder: &std::path::Path, name: &str) -> anyhow::Result<String> {
    std::fs::create_dir_all(folder)?;
    let same = |p: &std::path::Path| {
        std::fs::metadata(p).map(|m| m.len()).ok() == std::fs::metadata(src).map(|m| m.len()).ok()
            && util::hash_file(p, util::HashKind::Sha1).ok() == util::hash_file(src, util::HashKind::Sha1).ok()
    };
    let mut dest = folder.join(name);
    if dest.exists() {
        if same(&dest) {
            return Ok(name.to_string());
        }
        let stem = name.strip_suffix(".zip").unwrap_or(name);
        dest = (2..1000).map(|i| folder.join(format!("{stem} ({i}).zip"))).find(|p| !p.exists()).ok_or_else(|| anyhow::anyhow!("沒有可用的檔名"))?;
    }
    let tmp = util::temp_sibling(&dest, "part");
    std::fs::copy(src, &tmp)?;
    util::rename_retry(&tmp, &dest)?;
    Ok(dest.file_name().map_or_else(|| name.to_string(), |n| n.to_string_lossy().into_owned()))
}

impl Engine {
    pub(super) fn mod_msg(&mut self, m: ModMsg) {
        match m {
            ModMsg::Progress(id, done, total) => {
                if let Some(r) = self.modw.running.as_ref().filter(|r| r.id == id) {
                    r.done.store(done, Ordering::Relaxed);
                    r.total.store(total, Ordering::Relaxed);
                    self.snapshot();
                }
            }
            ModMsg::Staged(id, mc, r, confirm, settings) => self.mod_staged(id, mc, r, confirm, settings),
            ModMsg::Done(id, mc, r) => self.mod_done(id, &mc, r),
            ModMsg::Emit(e) => self.emit(e),
            ModMsg::Problems(id, problems) => self.launch_problems(id, problems),
        }
    }

    /// A launch found problems in the mods: the play job ends and the player picks a fix.
    fn launch_problems(&mut self, id: u64, problems: Vec<super::super::modcheck::Problem>) {
        use super::super::modcheck::Problem;
        if !self.play.as_ref().is_some_and(|p| p.id == id) {
            return;
        }
        self.play = None;
        self.state = GameState::Idle;
        self.recompute(false);
        self.snapshot();
        let mut missing: Vec<String> = Vec::new();
        let mut offenders: Vec<String> = Vec::new();
        for p in &problems {
            match p {
                Problem::Missing { dep, .. } => {
                    if !missing.contains(dep) {
                        missing.push(dep.clone());
                    }
                }
                Problem::WrongVersion { file, .. } | Problem::Breaks { file, .. } | Problem::WrongMc { file, .. } => {
                    if !offenders.contains(file) {
                        offenders.push(file.clone());
                    }
                }
                Problem::Duplicate { .. } => {}
            }
        }
        let mut body = String::new();
        for p in problems.iter().take(6) {
            body.push_str(&format!("• {}\n", p.text()));
        }
        if problems.len() > 6 {
            body.push_str(&format!("…還有 {} 個\n", problems.len() - 6));
        }
        body.push_str("遊戲會拒絕啟動。");
        let (ok, then) = if !missing.is_empty() {
            ("補齊後啟動".to_string(), Command::FixAndPlay(ModFix::Install(missing)))
        } else {
            ("停用後啟動".to_string(), Command::FixAndPlay(ModFix::Disable(offenders)))
        };
        self.emit(Event::Ask(Box::new(Ask {
            title: "模組有問題".into(),
            body,
            ok,
            destructive: false,
            then,
            cancel: None,
            alt: Some(("仍要啟動".into(), Command::PlayAnyway)),
        })));
    }

    /// The snapshot's view of the queue.
    pub(super) fn mod_ops(&self) -> Vec<ModOp> {
        let mut out = Vec::new();
        if let Some(r) = &self.modw.running {
            out.push(ModOp {
                id: r.id,
                key: r.key.clone(),
                title: r.title.clone(),
                done: r.done.load(Ordering::Relaxed),
                total: r.total.load(Ordering::Relaxed),
                queued: false,
            });
        }
        for (id, _, j) in &self.modw.queue {
            let (key, title) = j.key_title();
            out.push(ModOp { id: *id, key, title, done: 0, total: 0, queued: true });
        }
        out
    }

    pub(super) fn installed_projects(&self) -> Vec<String> {
        let mut v: Vec<String> = self.mods.iter().filter_map(|m| m.project.clone()).collect();
        v.extend(self.modw.packs.iter().cloned());
        v.sort();
        v.dedup();
        v
    }

    /// Other versions whose folder has the player's mods (enabled jars that are not glass jars), for "補齊".
    pub(super) fn copy_sources(&self, mc: &str) -> Vec<(String, u32)> {
        versions::SUPPORTED
            .iter()
            .filter(|s| s.mc != mc)
            .filter_map(|s| {
                let n = mods::jar_files(&self.game.instance_mods(s.mc))
                    .iter()
                    .filter(|(f, _)| mods::split_name(f).is_some_and(|(_, on)| on) && !f.to_ascii_lowercase().starts_with("glass-"))
                    .count() as u32;
                (n > 0).then(|| (s.mc.to_string(), n))
            })
            .collect()
    }

    fn refuse_busy(&self, mc: &str) -> bool {
        if self.busy_with(mc) {
            self.notice(Level::Warning, "現在不能變更模組".into(), format!("{mc} 正在準備或執行中，請在遊戲結束後再變更模組。"));
            return true;
        }
        false
    }

    fn enqueue(&mut self, mc: &str, job: ModJob) {
        let id = self.id();
        self.modw.queue.push_back((id, mc.to_string(), job));
        if self.modw.running.is_none() {
            self.mod_next();
        } else {
            self.snapshot();
        }
    }

    fn mod_next(&mut self) {
        let Some((id, mc, job)) = self.modw.queue.pop_front() else {
            self.snapshot();
            return;
        };
        let Some(sup) = versions::find(&mc) else { return self.mod_next() };
        let touches_folder = !matches!(job, ModJob::Export { .. } | ModJob::Install { kind: ModKind::ResourcePack | ModKind::Shader, .. });
        if touches_folder && self.busy_with(&mc) {
            self.notice(Level::Warning, "現在不能變更模組".into(), format!("{mc} 正在準備或執行中，請在遊戲結束後再變更模組。"));
            return self.mod_next();
        }
        let (key, title) = job.key_title();
        let done = Arc::new(AtomicU64::new(0));
        let total = Arc::new(AtomicU64::new(0));
        self.modw.running = Some(ModRun { id, key, title, done: done.clone(), total: total.clone(), retry: job.retry_unlocked() });
        let (game, itx, loader, beta) = (self.game.clone(), self.itx.clone(), sup.loader, self.settings.mod_betas);
        let progress: net::Progress = {
            let (itx, done, total) = (itx.clone(), done.clone(), total.clone());
            let last = Arc::new(AtomicU64::new(0));
            Arc::new(move |n| {
                let d = done.fetch_add(n, Ordering::Relaxed) + n;
                // a progress message at most every 256 KB
                if d - last.load(Ordering::Relaxed) >= 256 << 10 {
                    last.store(d, Ordering::Relaxed);
                    let _ = itx.send(Internal::Mod(ModMsg::Progress(id, d, total.load(Ordering::Relaxed))));
                }
            })
        };
        let staged =
            move |itx: std::sync::mpsc::Sender<Internal>, mc: String, r: anyhow::Result<(Staged, Vec<String>)>, confirm: Confirm, settings: Option<PathBuf>| {
                let _ = itx.send(Internal::Mod(ModMsg::Staged(id, mc, r.map_err(|e| err_text(&e)), confirm, settings)));
            };
        match job {
            ModJob::Install { kind: k @ (ModKind::ResourcePack | ModKind::Shader), project, title, version, .. } => {
                let cache = self.data.cache();
                self.spawn_or(mod_failed(id), async move {
                    let cl = net::client();
                    let cancel = Cancel::new();
                    let r = modplan::install_pack(&game, kind_of(k), &project, version.as_deref(), &mc, &cl, &cancel, &progress).await;
                    let r = match r {
                        Ok(file) => {
                            let mut packs = load_packs(&cache);
                            if !packs.contains(&project) {
                                packs.push(project.clone());
                                if let Ok(b) = serde_json::to_vec(&packs) {
                                    let _ = util::create_parent(&packs_path(&cache));
                                    let _ = util::write_atomic(&packs_path(&cache), &b);
                                }
                            }
                            let folder = if k == ModKind::Shader { "光影" } else { "資源包" };
                            Ok(format!("已下載「{title}」到{folder}資料夾（{file}），到遊戲的{folder}選單啟用"))
                        }
                        Err(e) => Err(err_text(&e)),
                    };
                    let _ = itx.send(Internal::Mod(ModMsg::Done(id, mc, r)));
                });
            }
            ModJob::Install { project, title, version, unlock, .. } => {
                let have = modplan::installed(&game, &mc, &self.idents, &mut self.cache);
                self.spawn_or(mod_failed(id), async move {
                    let cl = net::client();
                    let cancel = Cancel::new();
                    let r = async {
                        let (plan, notes) = modplan::install(&have, &project, &title, version.as_deref(), &mc, loader, beta, unlock, &cl, &cancel).await?;
                        let staged = modops::stage(&game, &mc, loader, plan, &cl, &cancel, &progress).await?;
                        anyhow::Ok((staged, notes))
                    }
                    .await;
                    staged(itx, mc, r, Confirm::IfProblems, None);
                });
            }
            ModJob::Update { files, unlock } => {
                let have = modplan::installed(&game, &mc, &self.idents, &mut self.cache);
                let updates = modlib::Updates::load(&game, &mc);
                let hashes = modlib::Hashes::load(&game, &mc);
                let targets: Vec<(String, String)> = files
                    .iter()
                    .filter_map(|f| {
                        let (_, _, h) = hashes.files.get(f)?;
                        updates.items.get(h).map(|u| (f.clone(), u.version_id.clone()))
                    })
                    .collect();
                if targets.is_empty() {
                    self.modw.running = None;
                    self.notice(Level::Info, "沒有可以更新的模組".into(), "重新檢查更新後再試一次。".into());
                    return self.mod_next();
                }
                self.spawn_or(mod_failed(id), async move {
                    let cl = net::client();
                    let cancel = Cancel::new();
                    let r = async {
                        let (plan, notes) = modplan::update(&have, &targets, &mc, loader, beta, unlock, &cl, &cancel).await?;
                        if plan.is_empty() {
                            anyhow::bail!("鎖定的模組不會被全部更新；要更新請單獨更新它");
                        }
                        let staged = modops::stage(&game, &mc, loader, plan, &cl, &cancel, &progress).await?;
                        anyhow::Ok((staged, notes))
                    }
                    .await;
                    staged(itx, mc, r, Confirm::IfProblems, None);
                });
            }
            ModJob::Local { plan, trust, .. } => {
                self.spawn_or(mod_failed(id), async move {
                    let cl = net::client();
                    let cancel = Cancel::new();
                    let r = modops::stage(&game, &mc, loader, plan, &cl, &cancel, &progress).await.map(|s| (s, Vec::new()));
                    staged(itx, mc, r, if trust { Confirm::Never } else { Confirm::IfProblems }, None);
                });
            }
            ModJob::Many { title, intro, items } => {
                let have = modplan::installed(&game, &mc, &self.idents, &mut self.cache);
                self.spawn_or(mod_failed(id), async move {
                    let cl = net::client();
                    let cancel = Cancel::new();
                    let r = async {
                        let (plan, notes, missing) = modplan::install_many(&have, &items, &mc, loader, beta, title, &cl, &cancel).await?;
                        let mut body = intro;
                        if !plan.adds.is_empty() {
                            body.push_str(&format!("\n可以下載（{}）：\n", plan.adds.len()));
                            for a in plan.adds.iter().take(12) {
                                body.push_str(&format!("• {}\n", a.label));
                            }
                            if plan.adds.len() > 12 {
                                body.push_str(&format!("…還有 {} 個\n", plan.adds.len() - 12));
                            }
                        }
                        if !missing.is_empty() {
                            body.push_str(&format!("\n沒有 {mc} 的版本（{}）：{}\n", missing.len(), missing.join("、")));
                        }
                        if plan.adds.is_empty() {
                            anyhow::bail!("{}", body.trim());
                        }
                        let staged = modops::stage(&game, &mc, loader, plan, &cl, &cancel, &progress).await?;
                        anyhow::Ok((staged, notes, body))
                    }
                    .await;
                    match r {
                        Ok((s, notes, body)) => staged(itx, mc, Ok((s, notes)), Confirm::Always(body), None),
                        Err(e) => staged(itx, mc, Err(e), Confirm::Never, None),
                    }
                });
            }
            ModJob::Import { paths } => {
                let shared = (game.root.join("resourcepacks"), game.root.join("shaderpacks"));
                self.spawn_or(mod_failed(id), async move {
                    let cl = net::client();
                    let cancel = Cancel::new();
                    let r = async {
                        let work = game.instance_meta(&mc).join("staging").join(format!("import-{id}"));
                        let _ = std::fs::remove_dir_all(&work);
                        let mut plan = Plan { title: "匯入".into(), ..Default::default() };
                        let mut packs_done = Vec::new();
                        let mut skipped: Vec<String> = Vec::new();
                        let mut warn = Vec::new();
                        let mut settings = None;
                        for (n, p) in paths.iter().enumerate() {
                            let name = p.file_name().map(|x| x.to_string_lossy().into_owned()).unwrap_or_default();
                            match modshare::classify(p) {
                                Dropped::Mod => plan.adds.push(Add {
                                    file: name.clone(),
                                    enabled: true,
                                    source: Source::Copy(p.clone()),
                                    record: Record { source: Managed::Player, added: util::now_secs(), ..Default::default() },
                                    label: name.trim_end_matches(".jar").to_string(),
                                }),
                                Dropped::ResourcePack => packs_done.push(place_pack(p, &shared.0, &name).map(|f| format!("資源包 {f}"))?),
                                Dropped::ShaderPack => packs_done.push(place_pack(p, &shared.1, &name).map(|f| format!("光影 {f}"))?),
                                Dropped::Mrpack => {
                                    let pack = modshare::read_pack(p, &work.join(n.to_string()))?;
                                    if let Some(pmc) = pack.mc.as_deref().filter(|v| *v != mc) {
                                        warn.push(format!("「{}」是給 {pmc} 的，你現在選的是 {mc}", pack.name));
                                    }
                                    if let Some(other) = modshare::foreign_loader(pack.loader.as_deref(), loader) {
                                        warn.push(format!("「{}」是 {other} 的模組包，{mc} 用的是 {}，裡面的模組可能載入不了", pack.name, loader.name()));
                                    }
                                    plan.title = modshare::pack_plan(&pack).title;
                                    plan.adds.extend(modshare::pack_plan(&pack).adds);
                                    for (folder, file, src) in &pack.packs {
                                        let dir = if *folder == "shaderpacks" { &shared.1 } else { &shared.0 };
                                        let path = match src {
                                            Source::Copy(x) => x.clone(),
                                            Source::Download { url, sha512, size } => {
                                                let dest = work.join("packs").join(file);
                                                let spec = net::FileSpec {
                                                    url: url.clone(),
                                                    dest: dest.clone(),
                                                    hash: Some(sha512.clone()),
                                                    size: Some(*size).filter(|s| *s > 0),
                                                };
                                                net::download(&cl, &spec, &cancel, &progress).await?;
                                                dest
                                            }
                                        };
                                        packs_done.push(place_pack(&path, dir, file).map(|f| {
                                            if *folder == "shaderpacks" {
                                                format!("光影 {f}")
                                            } else {
                                                format!("資源包 {f}")
                                            }
                                        })?);
                                    }
                                    skipped.extend(pack.skipped.iter().cloned());
                                    settings = pack.settings.clone().or(settings);
                                }
                                Dropped::Unknown => skipped.push(format!("{name}（不是模組、整合包或資源包）")),
                            }
                        }
                        let mut body = String::new();
                        for w in &warn {
                            body.push_str(&format!("⚠ {w}，裝進來可能無法啟動。\n"));
                        }
                        if !packs_done.is_empty() {
                            body.push_str(&format!("已放進共用資料夾：{}（到遊戲的選單啟用）\n", packs_done.join("、")));
                        }
                        if !skipped.is_empty() {
                            body.push_str(&format!("略過 {} 個：{}\n", skipped.len(), skipped.iter().take(5).cloned().collect::<Vec<_>>().join("、")));
                        }
                        if plan.adds.is_empty() {
                            let _ = std::fs::remove_dir_all(&work);
                            let msg = if body.is_empty() { "沒有可以匯入的檔案".to_string() } else { body.trim().to_string() };
                            return anyhow::Ok(Err(msg));
                        }
                        let mut s = modops::stage(&game, &mc, loader, plan, &cl, &cancel, &progress).await?;
                        let notes = modops::replace_same_ids(&game, &mc, loader, &mut s);
                        let replaced = s.plan.removes.len();
                        let mut head = format!("加入 {} 個模組到 {mc}", s.plan.adds.len());
                        if replaced > 0 {
                            head.push_str(&format!("（取代 {replaced} 個舊版本）"));
                        }
                        head.push('\n');
                        for a in s.plan.adds.iter().take(10) {
                            head.push_str(&format!("• {}\n", a.label));
                        }
                        for n in &notes {
                            head.push_str(&format!("• {n}\n"));
                        }
                        anyhow::Ok(Ok((s, notes, format!("{head}{body}"), settings)))
                    }
                    .await;
                    match r {
                        Ok(Ok((s, notes, body, settings))) => staged(itx, mc, Ok((s, notes)), Confirm::Always(body), settings),
                        Ok(Err(msg)) => {
                            let _ = itx.send(Internal::Mod(ModMsg::Done(id, mc, Ok(msg))));
                        }
                        Err(e) => staged(itx, mc, Err(e), Confirm::Never, None),
                    }
                });
            }
            ModJob::Export { full, folder } => {
                let idents = self.idents.clone();
                self.modw.written.push(folder.clone());
                self.spawn_or(mod_failed(id), async move {
                    let cl = net::client();
                    let cancel = Cancel::new();
                    let name = if full { format!("S1mp1e-{mc}-整套.mrpack") } else { format!("S1mp1e-{mc}-模組.mrpack") };
                    let mut dest = folder.join(&name);
                    let mut i = 2;
                    while dest.exists() {
                        dest = folder.join(name.replace(".mrpack", &format!(" ({i}).mrpack")));
                        i += 1;
                    }
                    let r = modshare::export(&game, &mc, loader, &idents, full, &dest, &cl, &cancel).await;
                    let r = match r {
                        Ok(x) => {
                            let mut msg =
                                format!("已匯出 {}：{} 個模組（{} 個連結、{} 個打包）", x.path.display(), x.linked + x.packed - x.packs, x.linked, x.packed);
                            if x.packs > 0 {
                                msg.push_str(&format!("、{} 個資源包", x.packs));
                            }
                            if x.settings {
                                msg.push_str("和 S1mp1e 設定");
                            }
                            Ok(msg)
                        }
                        Err(e) => Err(format!("匯出失敗：{}", err_text(&e))),
                    };
                    let _ = itx.send(Internal::Mod(ModMsg::Emit(Event::Notice {
                        level: if r.is_ok() { Level::Info } else { Level::Warning },
                        title: if r.is_ok() { "匯出完成".into() } else { "匯出失敗".into() },
                        detail: match &r {
                            Ok(m) | Err(m) => m.clone(),
                        },
                    })));
                    let _ = itx.send(Internal::Mod(ModMsg::Done(id, mc, r.map(|_| String::new()).map_err(|_| String::new()))));
                });
            }
        }
        self.snapshot();
    }

    fn mod_staged(&mut self, id: u64, mc: String, r: Result<(Staged, Vec<String>), String>, confirm: Confirm, settings: Option<PathBuf>) {
        let retry = self.modw.running.as_ref().filter(|r| r.id == id).and_then(|r| r.retry.clone());
        match r {
            Err(e) if e.starts_with(LOCKED) => {
                self.modw.running = None;
                let reason = e.trim_start_matches(LOCKED).to_string();
                if let Some(then) = retry {
                    self.emit(Event::Ask(Box::new(Ask {
                        title: "這個模組已鎖定版本".into(),
                        body: format!("{reason}\n要解除鎖定並換成新版本嗎？"),
                        ok: "解除鎖定並更新".into(),
                        destructive: false,
                        then,
                        cancel: None,
                        alt: None,
                    })));
                }
                self.mod_next();
            }
            Err(e) => {
                self.modw.running = None;
                if e != net::Cancelled.to_string() {
                    self.notice(Level::Warning, "模組沒有變更".into(), e);
                }
                self.mod_next();
            }
            Ok((staged, notes)) => {
                for n in &notes {
                    self.log.info(&format!("{mc}: {n}"));
                }
                let problems = !staged.new_problems.is_empty();
                let ask = match &confirm {
                    Confirm::Never => None,
                    Confirm::IfProblems => problems.then(String::new),
                    Confirm::Always(body) => Some(body.clone()),
                };
                match ask {
                    None => self.commit_staged(id, mc, staged, notes, settings),
                    Some(mut body) => {
                        if problems {
                            body.push_str("\n套用後這些模組會無法載入：\n");
                            for p in staged.new_problems.iter().take(6) {
                                body.push_str(&format!("• {p}\n"));
                            }
                            body.push_str("仍要套用嗎？（之後可以按「復原」改回來）");
                        }
                        let title = staged.plan.title.clone();
                        self.modw.pending.push((id, mc, staged, settings));
                        self.modw.running = None;
                        self.emit(Event::Ask(Box::new(Ask {
                            title: if problems { format!("「{title}」會造成問題") } else { title },
                            body: body.trim().to_string(),
                            ok: if problems { "仍要套用".into() } else { "套用".into() },
                            destructive: problems,
                            then: Command::ConfirmPlan(id),
                            cancel: Some(Command::DiscardPlan(id)),
                            alt: None,
                        })));
                        self.mod_next();
                    }
                }
            }
        }
    }

    fn commit_staged(&mut self, id: u64, mc: String, staged: Staged, notes: Vec<String>, settings: Option<PathBuf>) {
        if self.refuse_busy(&mc) {
            staged.discard();
            self.modw.running = None;
            return self.mod_next();
        }
        let lock_path = self.game.instance_meta(&mc).join("lock");
        let lock = match FileLock::try_acquire(&lock_path) {
            Ok(Some(l)) => l,
            Ok(None) => {
                staged.discard();
                self.modw.running = None;
                self.notice(Level::Warning, "現在不能變更模組".into(), format!("另一個 S1mp1e 正在使用 {mc}。"));
                return self.mod_next();
            }
            Err(e) => {
                staged.discard();
                self.modw.running = None;
                self.notice(Level::Error, "無法變更模組".into(), e.to_string());
                return self.mod_next();
            }
        };
        if self.modw.running.is_none() {
            let title = staged.plan.title.clone();
            self.modw.running = Some(ModRun { id, key: String::new(), title, done: Default::default(), total: Default::default(), retry: None });
        }
        if let Some(s) = settings {
            self.modw.settings.push((id, s));
        }
        let (game, itx) = (self.game.clone(), self.itx.clone());
        self.spawn_or(mod_failed(id), async move {
            let r = tokio::task::spawn_blocking(move || {
                let _held = lock;
                let title = staged.plan.title.clone();
                let adds: Vec<String> = staged.plan.adds.iter().skip(1).map(|a| a.label.clone()).collect();
                modops::commit(&game, &mc, staged).map(|_| {
                    let mut msg = format!("已{title}");
                    if !adds.is_empty() && title.starts_with("安裝") {
                        msg.push_str(&format!("（一起裝了前置：{}）", adds.join("、")));
                    }
                    for n in notes.iter().take(2) {
                        msg.push_str(&format!("\n{n}"));
                    }
                    (mc, msg)
                })
            })
            .await;
            let (mc, r) = match r {
                Ok(Ok((mc, msg))) => (mc, Ok(msg)),
                Ok(Err(e)) => (String::new(), Err(format!("{e:#}"))),
                Err(e) => (String::new(), Err(e.to_string())),
            };
            let _ = itx.send(Internal::Mod(ModMsg::Done(id, mc, r)));
        });
        self.snapshot();
    }

    fn mod_done(&mut self, id: u64, mc: &str, r: Result<String, String>) {
        if self.modw.running.as_ref().is_some_and(|r| r.id == id) {
            self.modw.running = None;
        }
        let ok = r.is_ok();
        match r {
            Ok(msg) if msg.is_empty() => {}
            Ok(msg) => {
                self.log.info(&format!("mods {mc}: {msg}"));
                self.notice(Level::Info, "模組已更新".into(), msg);
            }
            Err(e) if e.is_empty() => {}
            Err(e) => self.notice(Level::Warning, "模組沒有變更".into(), super::super::redact::redact(&e)),
        }
        // "補齊後啟動" / "停用後啟動": the fix went in, now the launch (checked again)
        if std::mem::take(&mut self.modw.play_after) && ok {
            self.modw.packs = load_packs(&self.data.cache());
            self.recompute(false);
            self.mod_next();
            return self.play();
        }
        // an import that carried S1mp1e settings: offer them now
        if let Some(i) = self.modw.settings.iter().position(|(sid, _)| *sid == id) {
            let (sid, _) = self.modw.settings[i].clone();
            self.emit(Event::Ask(Box::new(Ask {
                title: "套用朋友的 S1mp1e 設定？".into(),
                body: "這個整合包附帶分享者的遊戲內設定（HUD 位置、準星、液態玻璃等）。\n你現在的設定會先備份。".into(),
                ok: "套用".into(),
                destructive: false,
                then: Command::ApplySharedSettings(sid),
                cancel: None,
                alt: None,
            })));
        }
        self.modw.packs = load_packs(&self.data.cache());
        self.recompute(false);
        self.mod_next();
    }

    // ------------------------------------------------------------------------------------------------- commands

    pub(super) fn mod_command(&mut self, c: Command) {
        let mc = self.settings.version.clone();
        let Some(sup) = versions::find(&mc) else { return };
        match c {
            Command::InstallProject { kind, project, title, version, unlock } => {
                if kind == ModKind::Mod && self.refuse_busy(&mc) {
                    return;
                }
                self.enqueue(&mc, ModJob::Install { kind, project, title, version, unlock });
            }
            Command::InstallEverywhere { project, title, confirmed } => {
                let targets: Vec<String> = self.versions.iter().filter(|v| v.installed).map(|v| v.id.clone()).collect();
                if targets.is_empty() {
                    return self.notice(Level::Info, "還沒有安裝任何版本".into(), "先在「開始遊戲」裝好版本。".into());
                }
                if !confirmed {
                    return self.emit(Event::Ask(Box::new(Ask {
                        title: format!("把「{title}」裝到所有已安裝的版本？"),
                        body: format!("會裝到：{}\n沒有對應版本的會略過，需要的前置會一起裝。", targets.join("、")),
                        ok: "安裝".into(),
                        destructive: false,
                        then: Command::InstallEverywhere { project, title, confirmed: true },
                        cancel: None,
                        alt: None,
                    })));
                }
                for t in targets {
                    if self.busy_with(&t) {
                        continue;
                    }
                    self.enqueue(&t, ModJob::Install { kind: ModKind::Mod, project: project.clone(), title: title.clone(), version: None, unlock: false });
                }
            }
            Command::UpdateMods { files, unlock } => {
                if self.refuse_busy(&mc) {
                    return;
                }
                let files = if files.is_empty() {
                    self.mods.iter().filter(|m| m.update.is_some() && m.locked.is_none() && m.loads).map(|m| m.file.clone()).collect()
                } else {
                    files
                };
                if files.is_empty() {
                    return self.notice(Level::Info, "沒有可以更新的模組".into(), "鎖定的模組不會被全部更新。".into());
                }
                self.enqueue(&mc, ModJob::Update { files, unlock });
            }
            Command::DeleteMods { files, force } => {
                if self.refuse_busy(&mc) {
                    return;
                }
                if let Some(m) = self.mods.iter().find(|m| files.contains(&m.file) && m.required) {
                    return self.notice(Level::Warning, "不能刪除".into(), format!("「{}」是啟動器必要的模組。", m.name));
                }
                let names: Vec<String> = self.mods.iter().filter(|m| files.contains(&m.file)).map(|m| m.name.clone()).collect();
                if !force {
                    let mut need: Vec<String> = Vec::new();
                    for f in &files {
                        for d in modops::dependents(&self.game, &mc, sup.loader, f) {
                            if !names.contains(&d) && !need.contains(&d) {
                                need.push(d);
                            }
                        }
                    }
                    if !need.is_empty() {
                        return self.emit(Event::Ask(Box::new(Ask {
                            title: format!("刪除「{}」？", names.join("、")),
                            body: format!("「{}」需要它，刪除後會無法載入。", need.join("」「")),
                            ok: "仍要刪除".into(),
                            destructive: true,
                            then: Command::DeleteMods { files, force: true },
                            cancel: None,
                            alt: None,
                        })));
                    }
                }
                let title = if names.len() == 1 { format!("刪除 {}", names[0]) } else { format!("刪除 {} 個模組", files.len()) };
                let key = files.first().cloned().unwrap_or_default();
                self.enqueue(&mc, ModJob::Local { key, plan: Plan { title, removes: files, ..Default::default() }, trust: force });
            }
            Command::LockMod { file, lock, reason } => self.lock_mod(&mc, &file, lock, reason),
            Command::RollbackMod(file) => {
                if self.refuse_busy(&mc) {
                    return;
                }
                match modops::rollback_plan(&self.game, &mc, &file) {
                    Ok(plan) => self.enqueue(&mc, ModJob::Local { key: file, plan, trust: false }),
                    Err(e) => self.notice(Level::Warning, "無法退回".into(), user_message(&e)),
                }
            }
            Command::UndoMods => {
                if self.refuse_busy(&mc) {
                    return;
                }
                let st = mods::load_state(&self.game, &mc);
                let Some(tx) = st.history.last() else {
                    return self.notice(Level::Info, "沒有可以復原的變更".into(), String::new());
                };
                match modops::undo_plan(&self.game, &mc, tx.id) {
                    Ok(plan) => self.enqueue(&mc, ModJob::Local { key: String::new(), plan, trust: false }),
                    Err(e) => self.notice(Level::Warning, "無法復原".into(), user_message(&e)),
                }
            }
            Command::SetAllMods(on) => {
                if self.refuse_busy(&mc) {
                    return;
                }
                let plan = modops::set_all_plan(&self.game, &mc, sup.loader, on);
                if plan.is_empty() {
                    return self.notice(Level::Info, if on { "模組都已經啟用" } else { "模組都已經停用" }.into(), String::new());
                }
                self.enqueue(&mc, ModJob::Local { key: String::new(), plan, trust: false });
            }
            Command::SaveModProfile(name) => {
                match super::super::modprofiles::save(&self.game, &mc, &name) {
                    Ok(n) => self.notice(Level::Info, "已儲存方案".into(), format!("「{}」記下了目前開著的 {n} 個模組。", name.trim())),
                    Err(e) => self.notice(Level::Warning, "無法儲存方案".into(), user_message(&e)),
                }
                self.snapshot();
            }
            Command::DeleteModProfile(name) => {
                if let Err(e) = super::super::modprofiles::delete(&self.game, &mc, &name) {
                    self.notice(Level::Warning, "無法刪除方案".into(), user_message(&e));
                }
                self.snapshot();
            }
            Command::ApplyModProfile(name) => {
                if self.refuse_busy(&mc) {
                    return;
                }
                let Some(on) = super::super::modprofiles::load(&self.game, &mc).get(&name).cloned() else {
                    return self.notice(Level::Warning, "找不到方案".into(), name);
                };
                let plan = modops::profile_plan(&self.game, &mc, sup.loader, &name, &on);
                if plan.is_empty() {
                    return self.notice(Level::Info, format!("已經是「{name}」"), String::new());
                }
                self.enqueue(&mc, ModJob::Local { key: String::new(), plan, trust: false });
            }
            Command::DedupeMods => {
                if self.refuse_busy(&mc) {
                    return;
                }
                let plan = modops::dedupe_plan(&self.game, &mc, sup.loader);
                if plan.is_empty() {
                    return self.notice(Level::Info, "沒有重複的模組".into(), String::new());
                }
                self.enqueue(&mc, ModJob::Local { key: String::new(), plan, trust: false });
            }
            Command::ConfirmPlan(id) => {
                if let Some(i) = self.modw.pending.iter().position(|(p, _, _, _)| *p == id) {
                    if self.modw.running.is_some() {
                        self.notice(Level::Info, "稍後套用".into(), "等目前的模組工作完成後再按一次。".into());
                    } else {
                        let (id, mc, staged, settings) = self.modw.pending.remove(i);
                        self.commit_staged(id, mc, staged, Vec::new(), settings);
                    }
                }
            }
            Command::DiscardPlan(id) => {
                if let Some(i) = self.modw.pending.iter().position(|(p, _, _, _)| *p == id) {
                    let (_, _, staged, _) = self.modw.pending.remove(i);
                    staged.discard();
                }
            }
            Command::ExportMods { full, folder } => {
                if !folder.is_dir() {
                    return self.notice(Level::Warning, "無法匯出".into(), "選的位置不是資料夾。".into());
                }
                self.enqueue(&mc, ModJob::Export { full, folder });
            }
            Command::ImportFiles(paths) => {
                let paths: Vec<PathBuf> = paths.into_iter().filter(|p| p.is_file()).take(200).collect();
                if paths.is_empty() {
                    return;
                }
                if self.refuse_busy(&mc) {
                    return;
                }
                self.enqueue(&mc, ModJob::Import { paths });
            }
            Command::CopyModsFrom(src) => {
                if !versions::is_supported(&src) || src == mc {
                    return;
                }
                if self.refuse_busy(&mc) {
                    return;
                }
                let Some(src_sup) = versions::find(&src) else { return };
                let have: Vec<String> = self.mods.iter().filter_map(|m| m.project.clone()).collect();
                let items: Vec<(String, Option<String>)> = modshare::share_items(&self.game, &src, src_sup.loader, &self.idents)
                    .into_iter()
                    .filter(|(p, _)| !have.contains(p))
                    .map(|(p, _)| (p, None))
                    .collect();
                if items.is_empty() {
                    return self.notice(Level::Info, format!("{mc} 已經有 {src} 的模組"), format!("{src} 能從 Modrinth 下載的模組，{mc} 都有了。"));
                }
                let intro = format!("{src} 有 {} 個模組是 {mc} 沒有的，會下載 {mc} 專用的版本（不複製檔案）。", items.len());
                self.enqueue(&mc, ModJob::Many { title: format!("從 {src} 補齊"), intro, items });
            }
            Command::ShareCode => {
                let items = modshare::share_items(&self.game, &mc, sup.loader, &self.idents);
                if items.is_empty() {
                    return self.notice(Level::Info, "沒有可以分享的模組".into(), "分享碼只包含 Modrinth 上找得到的模組。".into());
                }
                let n = items.len();
                let text = modshare::encode_code(&mc, &items);
                self.emit(Event::CopyText { text, notice: format!("已複製 {mc} 的分享碼（{n} 個模組），貼給朋友就能一鍵安裝") });
            }
            Command::ApplyShareCode(code) => match modshare::decode_code(&code) {
                Ok((code_mc, items)) => {
                    if self.refuse_busy(&mc) {
                        return;
                    }
                    let same = code_mc == mc;
                    let items: Vec<(String, Option<String>)> = items.into_iter().map(|(p, v)| (p, same.then_some(v))).collect();
                    let intro = if same {
                        format!("分享碼有 {} 個模組。", items.len())
                    } else {
                        format!("分享碼是 {code_mc} 的 {} 個模組，會找 {mc} 的對應版本。", items.len())
                    };
                    self.enqueue(&mc, ModJob::Many { title: "從分享碼加入".into(), intro, items });
                }
                Err(e) => self.notice(Level::Warning, "分享碼無法使用".into(), user_message(&e)),
            },
            Command::ApplySharedSettings(id) => {
                let Some(i) = self.modw.settings.iter().position(|(sid, _)| *sid == id) else { return };
                let (_, src) = self.modw.settings.remove(i);
                let dest = modshare::settings_file(&self.game);
                let r = (|| -> anyhow::Result<()> {
                    if dest.is_file() {
                        let bak = dest.with_file_name(format!("modules.json.bak-{}", util::now_secs()));
                        std::fs::copy(&dest, bak)?;
                    }
                    util::create_parent(&dest)?;
                    util::write_atomic(&dest, &std::fs::read(&src)?)?;
                    Ok(())
                })();
                match r {
                    Ok(()) => self.notice(Level::Info, "已套用 S1mp1e 設定".into(), "舊的設定已備份在同一個資料夾。".into()),
                    Err(e) => self.notice(Level::Warning, "無法套用設定".into(), user_message(&e)),
                }
            }
            Command::FixAndPlay(fix) => {
                if self.refuse_busy(&mc) {
                    return;
                }
                match fix {
                    ModFix::Install(ids) => {
                        let items: Vec<(String, Option<String>)> =
                            ids.iter().map(|i| (project_for_mod_id(i), None)).collect::<std::collections::BTreeSet<_>>().into_iter().collect();
                        let intro = format!("缺少的前置模組：{}", ids.join("、"));
                        self.modw.play_after = true;
                        self.enqueue(&mc, ModJob::Many { title: "補齊前置".into(), intro, items });
                    }
                    ModFix::Disable(files) => {
                        let renames: Vec<(String, String)> =
                            files.iter().filter(|f| !f.ends_with(".disabled")).map(|f| (f.clone(), format!("{f}.disabled"))).collect();
                        self.modw.play_after = true;
                        let key = files.first().cloned().unwrap_or_default();
                        self.enqueue(&mc, ModJob::Local { key, plan: Plan { title: "停用有問題的模組".into(), renames, ..Default::default() }, trust: true });
                    }
                }
            }
            Command::SearchMods(q) => self.search(&mc, sup.loader, q),
            Command::ProjectDetails(p) => self.project_details(&mc, sup.loader, p),
            Command::Icon(src) => self.icon(src),
            Command::Translate(text) => {
                use super::super::translate;
                if !self.settings.translate || !translate::needs(&text) {
                    return self.emit(Event::Translated { source: text, text: None });
                }
                let cache = self.data.cache();
                if let Some(t) = translate::cached(&cache, &text) {
                    return self.emit(Event::Translated { source: text, text: Some(t) });
                }
                let itx = self.itx.clone();
                self.spawn_task(async move {
                    let cl = net::client();
                    let r = translate::translate(&cl, &text, &Cancel::new()).await.ok();
                    if let Some(t) = &r {
                        translate::remember(&cache, &text, t);
                    }
                    let _ = itx.send(Internal::Mod(ModMsg::Emit(Event::Translated { source: text, text: r })));
                });
            }
            _ => {}
        }
    }

    /// May "show in Explorer" point at `p`? A file inside the game folder, or one this launcher exported.
    pub(super) fn may_reveal(&self, p: &std::path::Path) -> bool {
        let Ok(c) = p.canonicalize() else { return false };
        let inside = |root: &std::path::Path| root.canonicalize().is_ok_and(|r| c.starts_with(r));
        inside(&self.game.root) || self.modw.written.iter().any(|w| inside(w))
    }

    fn lock_mod(&mut self, mc: &str, file: &str, lock: bool, reason: String) {
        let dir = self.game.instance_mods(mc);
        let path = dir.join(file);
        if !util::plain_file_name(file) || !path.is_file() {
            return self.notice(Level::Warning, "無法鎖定".into(), format!("找不到 {file}"));
        }
        let (base, _) = mods::split_name(file).unwrap_or((file.to_string(), true));
        let mut st = mods::load_state(&self.game, mc);
        let rec = st.files.entry(base).or_insert_with(|| Record {
            source: Managed::Player,
            sha256: util::hash_file(&path, util::HashKind::Sha256).unwrap_or_default(),
            size: std::fs::metadata(&path).map(|m| m.len()).unwrap_or(0),
            mtime: std::fs::metadata(&path)
                .and_then(|m| m.modified())
                .ok()
                .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
                .map(|d| d.as_secs())
                .unwrap_or(0),
            sha512: util::hash_file(&path, util::HashKind::Sha512).ok(),
            ..Default::default()
        });
        rec.lock = lock.then(|| mods::Lock { reason, at: util::now_secs() });
        if let Err(e) = mods::save_state(&self.game, mc, &st) {
            return self.notice(Level::Error, "無法儲存".into(), user_message(&e));
        }
        self.recompute(false);
        self.snapshot();
    }

    fn search(&mut self, mc: &str, loader: Loader, q: ModQuery) {
        let itx = self.itx.clone();
        let query = modrinth::Query {
            text: q.text.clone(),
            kind: kind_of(q.kind),
            sort: match q.sort {
                ModSort::Relevance => modrinth::Sort::Relevance,
                ModSort::Downloads => modrinth::Sort::Downloads,
                ModSort::Newest => modrinth::Sort::Newest,
                ModSort::Updated => modrinth::Sort::Updated,
            },
            category: q.category.clone(),
            mc: mc.to_string(),
            loader: (q.kind == ModKind::Mod).then_some(loader),
            offset: q.offset,
            limit: 30,
            client_only: true,
        };
        self.spawn_task(async move {
            let cl = net::client();
            let cancel = Cancel::new();
            let ev = match modrinth::search(&cl, &query, &cancel).await {
                Ok(page) => Event::ModResults {
                    append: q.offset > 0,
                    total: page.total_hits,
                    hits: page
                        .hits
                        .into_iter()
                        .map(|h| SearchHit {
                            project: h.project_id,
                            slug: h.slug,
                            title: h.title,
                            author: h.author,
                            description: h.description,
                            downloads: h.downloads,
                            icon: h.icon_url,
                            categories: h.display_categories,
                        })
                        .collect(),
                    query: q,
                    error: None,
                },
                Err(e) => Event::ModResults {
                    append: q.offset > 0,
                    total: 0,
                    hits: Vec::new(),
                    query: q,
                    error: Some(if net::is_network(&e) { "連不上 Modrinth，請檢查網路後再試".into() } else { format!("搜尋失敗：{e:#}") }),
                },
            };
            let _ = itx.send(Internal::Mod(ModMsg::Emit(ev)));
        });
    }

    fn project_details(&mut self, mc: &str, loader: Loader, project: String) {
        let (itx, mc) = (self.itx.clone(), mc.to_string());
        self.spawn_task(async move {
            let cl = net::client();
            let cancel = Cancel::new();
            let r = async {
                let p = modrinth::project(&cl, &project, &cancel).await?;
                let kind = modrinth::Kind::from_api(&p.project_type).unwrap_or_default();
                let vs = modrinth::project_versions(&cl, &p.id, &mc, &modrinth::loaders(kind, loader), &cancel).await?;
                let mut deps = Vec::new();
                if let Some(v) = vs.iter().max_by(|a, b| a.date_published.cmp(&b.date_published)) {
                    let ids: Vec<String> = v.dependencies.iter().filter_map(|d| d.project_id.clone()).collect();
                    let titles = if ids.is_empty() { Vec::new() } else { modrinth::projects(&cl, &ids, &cancel).await.unwrap_or_default() };
                    for d in &v.dependencies {
                        let Some(pid) = &d.project_id else { continue };
                        let t = titles.iter().find(|x| &x.id == pid).map(|x| x.title.clone()).unwrap_or_else(|| pid.clone());
                        let k = match d.dependency_type {
                            modrinth::DepKind::Required => "required",
                            modrinth::DepKind::Optional => "optional",
                            modrinth::DepKind::Incompatible => "incompatible",
                            _ => continue,
                        };
                        deps.push((t, k.to_string()));
                    }
                }
                let mut versions: Vec<VersionLite> = vs
                    .iter()
                    .filter(|v| v.file(kind).is_some())
                    .map(|v| VersionLite {
                        id: v.id.clone(),
                        number: v.version_number.clone(),
                        kind: v.version_type.clone(),
                        date: v.date_published.clone(),
                        size: v.file(kind).map(|f| f.size).unwrap_or(0),
                    })
                    .collect();
                versions.sort_by(|a, b| b.date.cmp(&a.date));
                anyhow::Ok(ProjectView {
                    project: p.id.clone(),
                    kind: match kind {
                        modrinth::Kind::Mod => ModKind::Mod,
                        modrinth::Kind::ResourcePack => ModKind::ResourcePack,
                        modrinth::Kind::Shader => ModKind::Shader,
                    },
                    slug: p.slug,
                    title: p.title,
                    description: p.description,
                    downloads: p.downloads,
                    followers: p.followers,
                    icon: p.icon_url,
                    categories: p.categories,
                    versions,
                    dependencies: deps,
                    source_url: p.source_url.filter(|u| u.starts_with("https://")),
                    error: None,
                })
            }
            .await;
            let view = r.unwrap_or_else(|e| ProjectView { project, error: Some(err_text(&e)), ..Default::default() });
            let _ = itx.send(Internal::Mod(ModMsg::Emit(Event::ModProject(Box::new(view)))));
        });
    }

    pub(super) fn icon(&mut self, src: IconSrc) {
        // a server's icon is already here (servers.dat or its status answer)
        let server_icon = match &src {
            IconSrc::Server(addr) => self.server_icons.get(addr).cloned(),
            _ => None,
        };
        // a picture from the game folder only (world icons, screenshots)
        let file_ok = match &src {
            IconSrc::File(p) => p.extension().is_some_and(|x| x.eq_ignore_ascii_case("png")) && self.may_reveal(p),
            _ => false,
        };
        let (itx, game, cache) = (self.itx.clone(), self.game.clone(), self.data.cache().join("icons"));
        self.spawn_task(async move {
            let bytes: Option<Vec<u8>> = match &src {
                IconSrc::Jar { mc, file, entry } => {
                    let p = game.instance_mods(mc).join(file);
                    if util::plain_file_name(file) && versions::is_supported(mc) {
                        let entry = entry.clone();
                        tokio::task::spawn_blocking(move || super::super::modmeta::read_icon(&p, &entry)).await.ok().flatten()
                    } else {
                        None
                    }
                }
                IconSrc::Server(_) => server_icon,
                // faces come with the account's look (Command::AccountLook); the UI draws its own chrome
                IconSrc::Face(_) | IconSrc::Chrome(_) | IconSrc::AppIcon { .. } => None,
                IconSrc::File(p) => {
                    let p = p.clone();
                    if file_ok {
                        tokio::task::spawn_blocking(move || std::fs::read(&p).ok().filter(|b| b.len() <= 64 << 20)).await.ok().flatten()
                    } else {
                        None
                    }
                }
                IconSrc::Url(url) => {
                    let key = util::hash_bytes(util::HashKind::Sha1, url.as_bytes());
                    let path = cache.join(&key);
                    match std::fs::read(&path) {
                        Ok(b) => Some(b),
                        Err(_) => {
                            let cl = net::client();
                            match modrinth::icon_bytes(&cl, url, &Cancel::new()).await {
                                Ok(b) => {
                                    let _ = std::fs::create_dir_all(&cache);
                                    let _ = util::write_atomic(&path, &b);
                                    Some(b)
                                }
                                Err(_) => None,
                            }
                        }
                    }
                }
            };
            let Some(bytes) = bytes else { return };
            let decoded = tokio::task::spawn_blocking(move || decode_icon(&bytes, ICON_PX)).await.ok().flatten();
            if let Some(rgba) = decoded {
                let _ = itx.send(Internal::Mod(ModMsg::Emit(Event::Icon { src, rgba: Arc::new(rgba), size: ICON_PX })));
            }
        });
    }
}

/// The Modrinth project (slug) that provides a mod id a jar depends on: Fabric API's modules come from Fabric API,
/// a few libraries publish under another name; otherwise the id itself (Modrinth accepts slugs where ids go).
pub fn project_for_mod_id(id: &str) -> String {
    match id {
        "fabric" | "fabric-api" => "fabric-api".into(),
        "fabric-language-kotlin" => "fabric-language-kotlin".into(),
        x if x.starts_with("fabric-") && (x.ends_with("-v0") || x.ends_with("-v1") || x.ends_with("-v2") || x.ends_with("-v3") || x.ends_with("-api")) => {
            "fabric-api".into()
        }
        "cloth_config" | "cloth-config2" | "cloth-config" => "cloth-config".into(),
        "yet_another_config_lib_v3" | "yacl" => "yacl".into(),
        "architectury" => "architectury-api".into(),
        "itemscroller" => "item-scroller".into(),
        "owo" => "owo-lib".into(),
        "geckolib" => "geckolib".into(),
        x => x.replace('_', "-"),
    }
}

/// Icons are decoded to this square size (40 pt rows at up to 2.4× scale).
pub const ICON_PX: u32 = 96;

const LOCKED: &str = "\u{1}locked:";

/// An error for the player; a locked mod is marked so the engine can ask to unlock it.
fn err_text(e: &anyhow::Error) -> String {
    if let Some(l) = e.chain().find_map(|c| c.downcast_ref::<modplan::NeedsUnlock>()) {
        return format!("{LOCKED}{l}");
    }
    if net::is_cancelled(e) {
        return net::Cancelled.to_string();
    }
    let s = format!("{e:#}");
    if net::is_network(e) {
        format!("連不上 Modrinth：{s}")
    } else {
        s
    }
}

/// Decode PNG / JPEG / WebP / GIF (first frame) into `px`×`px` premultiplied RGBA, cropped to a square. Refuses
/// images over 4096 px a side (decompression bombs).
pub fn decode_icon(bytes: &[u8], px: u32) -> Option<Vec<u8>> {
    let mut reader = image::ImageReader::new(std::io::Cursor::new(bytes)).with_guessed_format().ok()?;
    let mut limits = image::Limits::default();
    limits.max_image_width = Some(4096);
    limits.max_image_height = Some(4096);
    limits.max_alloc = Some(64 << 20);
    reader.limits(limits);
    let img = reader.decode().ok()?;
    let img = img.resize_to_fill(px, px, image::imageops::FilterType::Triangle).to_rgba8();
    let mut out = img.into_raw();
    for p in out.as_chunks_mut::<4>().0 {
        let a = p[3] as u32;
        for c in &mut p[..3] {
            *c = ((*c as u32 * a + 127) / 255) as u8;
        }
    }
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn icons_decode_crop_and_premultiply() {
        let mut img = image::RgbaImage::new(40, 20);
        for (x, _, p) in img.enumerate_pixels_mut() {
            *p = if x < 20 { image::Rgba([255, 0, 0, 255]) } else { image::Rgba([0, 0, 255, 128]) };
        }
        let mut png = Vec::new();
        image::DynamicImage::ImageRgba8(img).write_to(&mut std::io::Cursor::new(&mut png), image::ImageFormat::Png).unwrap();
        let out = decode_icon(&png, 16).unwrap();
        assert_eq!(out.len(), 16 * 16 * 4);
        // the centre crop holds both halves; a half-transparent blue pixel is premultiplied
        let right = &out[(8 * 16 + 15) * 4..(8 * 16 + 16) * 4];
        assert!(right[2] <= right[3] && right[3] > 100 && right[3] < 160, "{right:?}");
        assert!(decode_icon(b"not an image", 16).is_none());
    }

    #[test]
    fn packs_go_into_their_folder_once() {
        let d = util::tmp_dir("place-pack");
        let src = d.join("p.zip");
        std::fs::write(&src, b"pack").unwrap();
        let folder = d.join("resourcepacks");
        assert_eq!(place_pack(&src, &folder, "p.zip").unwrap(), "p.zip");
        assert_eq!(place_pack(&src, &folder, "p.zip").unwrap(), "p.zip", "identical: nothing new");
        let other = d.join("q.zip");
        std::fs::write(&other, b"other").unwrap();
        assert_eq!(place_pack(&other, &folder, "p.zip").unwrap(), "p (2).zip");
        let _ = std::fs::remove_dir_all(&d);
    }
}
