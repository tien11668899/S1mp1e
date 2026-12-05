//! Every change to a version's mods folder goes through one path (audit-01 §3): stage what comes in (downloaded and
//! sha512-checked, or copied and checked to be a mod), check the set that would load afterwards with `modcheck`, then
//! swap the files in one go and record a transaction. What went out is kept in `.s1mp1e\history\<id>\` so a change
//! can be undone and a mod can go back to its previous version; the oldest kept files go to the Recycle Bin.
//!
//! Callers hold the version's lock (`instances\<mc>\.s1mp1e\lock`) while staging and committing.

use super::modcheck::{self, Jar};
use super::modmeta::{self, JarKind};
use super::mods::{self, Change, Managed, Record, State, Tx, HISTORY};
use super::net::{self, Cancel};
use super::paths::Game;
use super::util::{self, Digest};
use super::Loader;
use anyhow::{anyhow, bail, Context, Result};
use std::collections::BTreeSet;
use std::path::{Path, PathBuf};

/// Where a new file comes from.
#[derive(Clone, Debug)]
pub enum Source {
    /// Modrinth's CDN (checked again here), verified by sha512 and size
    Download { url: String, sha512: Digest, size: u64 },
    /// a file on this computer (a dropped jar, another version's folder)
    Copy(PathBuf),
}

/// A file to put in.
#[derive(Clone, Debug)]
pub struct Add {
    /// enabled name (`x.jar`)
    pub file: String,
    pub enabled: bool,
    pub source: Source,
    /// what the records say about it (hashes, size and time are filled in when it is placed)
    pub record: Record,
    /// how the player knows it (messages)
    pub label: String,
}

/// A change to make: put files in, take files out, turn files on or off.
#[derive(Clone, Debug, Default)]
pub struct Plan {
    pub title: String,
    pub adds: Vec<Add>,
    /// files on disk to take out (their names as they are now)
    pub removes: Vec<String>,
    /// (now, then) names: `x.jar` ⇄ `x.jar.disabled`
    pub renames: Vec<(String, String)>,
}

impl Plan {
    pub fn is_empty(&self) -> bool {
        self.adds.is_empty() && self.removes.is_empty() && self.renames.is_empty()
    }
}

/// A plan with its new files on disk (in `staging\<id>\`) and what it would do to the set that loads.
#[derive(Debug)]
pub struct Staged {
    pub plan: Plan,
    pub id: u64,
    pub dir: PathBuf,
    /// staged path per add (same order)
    pub files: Vec<PathBuf>,
    /// fatal problems the change would bring (not there before)
    pub new_problems: Vec<String>,
    /// fatal problems it would solve
    pub fixed: Vec<String>,
}

impl Staged {
    /// Throw away the staged files (the plan was not confirmed).
    pub fn discard(self) {
        let _ = std::fs::remove_dir_all(&self.dir);
    }
}

pub fn history_dir(game: &Game, mc: &str) -> PathBuf {
    game.instance_meta(mc).join("history")
}

fn staging_dir(game: &Game, mc: &str) -> PathBuf {
    game.instance_meta(mc).join("staging")
}

/// A safe file name for the mods folder: plain, `.jar`.
pub fn jar_name_ok(name: &str) -> bool {
    util::plain_file_name(name) && name.to_ascii_lowercase().ends_with(".jar")
}

fn mtime_of(p: &Path) -> u64 {
    std::fs::metadata(p).and_then(|m| m.modified()).ok().and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok()).map(|d| d.as_secs()).unwrap_or(0)
}

/// The jars in the folder as the check sees them (locks and the launcher's pins from the records).
pub(crate) fn current_jars(dir: &Path, st: &State) -> Vec<Jar> {
    mods::jar_files(dir)
        .into_iter()
        .map(|(file, path)| {
            let (base, enabled) = mods::split_name(&file).unwrap_or((file.clone(), true));
            let rec = st.files.get(&base);
            Jar {
                file,
                enabled,
                meta: modmeta::read_jar(&path, true).unwrap_or_default(),
                mtime: mtime_of(&path),
                locked: rec.is_some_and(|r| r.lock.is_some()),
                pinned: rec.is_some_and(|r| r.source.launcher()),
            }
        })
        .collect()
}

fn fatal_texts(jars: &[Jar], mc: &str, loader: Loader) -> BTreeSet<String> {
    modcheck::analyze(jars, mc, loader).fatal().map(|p| p.text()).collect()
}

/// Download or copy the plan's new files into staging, check them, and compare the set that would load with the
/// one that loads now.
pub async fn stage(game: &Game, mc: &str, loader: Loader, plan: Plan, cl: &reqwest::Client, cancel: &Cancel, progress: &net::Progress) -> Result<Staged> {
    let id = util::now_millis();
    let dir = staging_dir(game, mc).join(id.to_string());
    std::fs::create_dir_all(&dir).with_context(|| format!("無法建立 {}", dir.display()))?;
    let r = stage_into(game, mc, loader, plan, id, &dir, cl, cancel, progress).await;
    if r.is_err() {
        let _ = std::fs::remove_dir_all(&dir);
    }
    r
}

#[allow(clippy::too_many_arguments)]
async fn stage_into(
    game: &Game,
    mc: &str,
    loader: Loader,
    plan: Plan,
    id: u64,
    dir: &Path,
    cl: &reqwest::Client,
    cancel: &Cancel,
    progress: &net::Progress,
) -> Result<Staged> {
    let need: u64 = plan.adds.iter().map(|a| if let Source::Download { size, .. } = a.source { size } else { 0 }).sum();
    net::ensure_space(dir, need.max(1 << 20))?;
    let mut files = Vec::new();
    for (i, a) in plan.adds.iter().enumerate() {
        cancel.check()?;
        if !jar_name_ok(&a.file) {
            bail!("檔名不安全：{}", a.file);
        }
        // one folder per add: two adds may share a name
        let dest = dir.join(i.to_string()).join(&a.file);
        util::create_parent(&dest)?;
        match &a.source {
            Source::Download { url, sha512, size } => {
                // Modrinth's CDN for installs and updates; an imported .mrpack may also name the format's other hosts
                if !super::modshare::pack_url_ok(url) {
                    bail!("{} 的下載位置不被允許", a.label);
                }
                let spec = net::FileSpec { url: url.clone(), dest: dest.clone(), hash: Some(sha512.clone()), size: Some(*size).filter(|s| *s > 0) };
                net::download(cl, &spec, cancel, progress).await.with_context(|| format!("{} 下載失敗", a.label))?;
            }
            Source::Copy(src) => {
                std::fs::copy(src, &dest).with_context(|| format!("無法複製 {}", src.display()))?;
            }
        }
        let bytes = std::fs::read(&dest)?;
        if !modmeta::looks_like_mod(&bytes) {
            bail!("「{}」不是模組檔案", a.label);
        }
        files.push(dest);
    }
    let (new_problems, fixed) = check(game, mc, loader, &plan, &files);
    Ok(Staged { new_problems, fixed, plan, id, dir: dir.to_path_buf(), files })
}

/// The fatal problems a staged plan would bring and the ones it would solve.
fn check(game: &Game, mc: &str, loader: Loader, plan: &Plan, files: &[PathBuf]) -> (Vec<String>, Vec<String>) {
    let mods_dir = game.instance_mods(mc);
    let st = mods::load_state(game, mc);
    let before = current_jars(&mods_dir, &st);
    let gone: BTreeSet<&str> = plan.removes.iter().map(|s| s.as_str()).collect();
    let mut after: Vec<Jar> = before.iter().filter(|j| !gone.contains(j.file.as_str())).cloned().collect();
    for (from, to) in &plan.renames {
        if let Some(j) = after.iter_mut().find(|j| &j.file == from) {
            j.file = to.clone();
            j.enabled = mods::split_name(to).is_some_and(|(_, on)| on);
        }
    }
    for (a, path) in plan.adds.iter().zip(files) {
        after.push(Jar {
            file: if a.enabled { a.file.clone() } else { format!("{}.disabled", a.file) },
            enabled: a.enabled,
            meta: modmeta::read_jar(path, true).unwrap_or_default(),
            mtime: util::now_secs(),
            locked: a.record.lock.is_some(),
            pinned: a.record.source.launcher(),
        });
    }
    let (b, a) = (fatal_texts(&before, mc, loader), fatal_texts(&after, mc, loader));
    (a.difference(&b).cloned().collect(), b.difference(&a).cloned().collect())
}

/// After staging files whose mod ids are only known now (imports, dropped jars): older copies of the same mods come
/// out of the folder — except locked ones, which stay while the new copy is dropped — and the set is checked again.
/// Returns notes for the player.
pub fn replace_same_ids(game: &Game, mc: &str, loader: Loader, staged: &mut Staged) -> Vec<String> {
    let st = mods::load_state(game, mc);
    let existing = current_jars(&game.instance_mods(mc), &st);
    let mut notes = Vec::new();
    let mut keep = vec![true; staged.plan.adds.len()];
    for (i, path) in staged.files.iter().enumerate() {
        let Some(id) = modmeta::read_jar(path, false).and_then(|m| m.id) else { continue };
        let same: Vec<&Jar> = existing.iter().filter(|j| j.meta.id.as_deref() == Some(id.as_str())).collect();
        if let Some(l) = same.iter().find(|j| j.locked) {
            notes.push(format!("「{}」已鎖定版本，沒有換掉", l.name()));
            keep[i] = false;
            continue;
        }
        for j in same {
            if !staged.plan.removes.contains(&j.file) {
                staged.plan.removes.push(j.file.clone());
            }
        }
    }
    let mut i = 0;
    staged.plan.adds.retain(|_| {
        i += 1;
        keep[i - 1]
    });
    let mut i = 0;
    staged.files.retain(|p| {
        i += 1;
        if !keep[i - 1] {
            let _ = std::fs::remove_file(p);
        }
        keep[i - 1]
    });
    let (n, f) = check(game, mc, loader, &staged.plan, &staged.files);
    staged.new_problems = n;
    staged.fixed = f;
    notes
}

/// A free name in `dir` for `file` (`x.jar` → `x (2).jar`), also free in its disabled form; `taken` are names this
/// change already uses.
fn free_name(dir: &Path, file: &str, taken: &BTreeSet<String>) -> String {
    let stem = file.strip_suffix(".jar").or_else(|| file.strip_suffix(".JAR")).unwrap_or(file);
    let free = |n: &str| !dir.join(n).exists() && !dir.join(format!("{n}.disabled")).exists() && !taken.contains(&n.to_lowercase());
    if free(file) {
        return file.to_string();
    }
    (2..1000).map(|i| format!("{stem} ({i}).jar")).find(|n| free(n)).unwrap_or_else(|| format!("{stem} ({}).jar", util::now_millis()))
}

/// Swap the files and record the transaction. On a failure part-way, what was done is put back.
pub fn commit(game: &Game, mc: &str, staged: Staged) -> Result<Tx> {
    let dir = game.instance_mods(mc);
    std::fs::create_dir_all(&dir)?;
    let mut st = mods::load_state(game, mc);
    mods::reconcile(&dir, &mut st);
    let tx_dir = history_dir(game, mc).join(staged.id.to_string());
    std::fs::create_dir_all(&tx_dir)?;
    let mut tx = Tx { id: staged.id, at: util::now_secs(), title: staged.plan.title.clone(), changes: Vec::new() };
    // undo steps for a failure part-way: (current path, original path)
    let mut done: Vec<(PathBuf, PathBuf)> = Vec::new();
    let incoming: BTreeSet<String> = staged.files.iter().filter_map(|p| modmeta::read_jar(p, false).and_then(|m| m.id)).collect();
    let result = (|| -> Result<()> {
        // ---- out
        for (i, f) in staged.plan.removes.iter().enumerate() {
            if !util::plain_file_name(f) {
                bail!("檔名無效：{f}");
            }
            let p = dir.join(f);
            if !p.is_file() {
                continue; // already gone
            }
            let kept = format!("{i}/{f}");
            let to = tx_dir.join(i.to_string()).join(f);
            util::create_parent(&to)?;
            util::rename_retry(&p, &to).with_context(|| format!("無法移走 {f}（遊戲或其他程式正在使用？）"))?;
            done.push((to.clone(), p.clone()));
            let (base, _) = mods::split_name(f).unwrap_or((f.clone(), true));
            let meta = modmeta::read_jar(&to, false).unwrap_or_default();
            let record = st.files.remove(&base);
            if let Some(r) = &record {
                // a recommended mod the player removes (not one replaced by its newer version) stays away
                if matches!(r.source, Managed::Recommended) {
                    if let Some(id) = r.id.clone().or_else(|| meta.id.clone()) {
                        if !incoming.contains(&id) {
                            st.removed.insert(id);
                        }
                    }
                }
            }
            let version = meta.version.clone().or_else(|| record.as_ref().and_then(|r| r.version_number.clone()));
            tx.changes.push(Change { removed: Some(f.clone()), kept: Some(kept), record, id: meta.id.clone(), version, ..Default::default() });
        }
        // ---- on / off
        for (from, to) in &staged.plan.renames {
            if !util::plain_file_name(from) || !util::plain_file_name(to) {
                bail!("檔名無效");
            }
            let (a, b) = (dir.join(from), dir.join(to));
            if !a.is_file() {
                continue;
            }
            if b.exists() {
                bail!("已經有同名的檔案 {to}");
            }
            util::rename_retry(&a, &b).with_context(|| format!("無法重新命名 {from}（遊戲或其他程式正在使用？）"))?;
            done.push((b, a));
            tx.changes.push(Change { added: Some(to.clone()), removed: Some(from.clone()), ..Default::default() });
        }
        // ---- in
        let mut taken = BTreeSet::new();
        for (a, staged_path) in staged.plan.adds.iter().zip(&staged.files) {
            let base = free_name(&dir, &a.file, &taken);
            taken.insert(base.to_lowercase());
            let name = if a.enabled { base.clone() } else { format!("{base}.disabled") };
            let dest = dir.join(&name);
            util::rename_retry(staged_path, &dest).with_context(|| format!("無法放入 {name}"))?;
            done.push((dest.clone(), staged_path.clone()));
            let mut rec = a.record.clone();
            rec.sha256 = util::hash_file(&dest, util::HashKind::Sha256)?;
            rec.size = std::fs::metadata(&dest)?.len();
            rec.mtime = mtime_of(&dest);
            if rec.sha512.is_none() {
                rec.sha512 = util::hash_file(&dest, util::HashKind::Sha512).ok();
            }
            if rec.added == 0 {
                rec.added = util::now_secs();
            }
            if rec.id.is_none() {
                rec.id = modmeta::read_jar(&dest, false).and_then(|m| m.id);
            }
            st.files.insert(base, rec);
            tx.changes.push(Change { added: Some(name), ..Default::default() });
        }
        Ok(())
    })();
    if let Err(e) = result {
        for (now, was) in done.iter().rev() {
            let _ = util::rename_retry(now, was);
        }
        let _ = std::fs::remove_dir_all(&tx_dir);
        let _ = std::fs::remove_dir_all(&staged.dir);
        return Err(e);
    }
    // a pure rename / add keeps nothing: its folder can go
    if !tx.changes.iter().any(|c| c.kept.is_some()) {
        let _ = std::fs::remove_dir_all(&tx_dir);
    }
    st.history.push(tx.clone());
    prune(game, mc, &mut st);
    mods::save_state(game, mc, &st).context("無法儲存模組紀錄")?;
    let _ = std::fs::remove_dir_all(&staged.dir);
    Ok(tx)
}

/// Keep the last `HISTORY` transactions; older kept files go to the Recycle Bin.
fn prune(game: &Game, mc: &str, st: &mut State) {
    while st.history.len() > HISTORY {
        let old = st.history.remove(0);
        let d = history_dir(game, mc).join(old.id.to_string());
        if d.is_dir() {
            let files: Vec<PathBuf> = walk(&d);
            let trash = game.own().join("trash");
            let _ = util::to_trash(&files, &trash);
            let _ = std::fs::remove_dir_all(&d);
        }
    }
}

fn walk(d: &Path) -> Vec<PathBuf> {
    let mut out = Vec::new();
    if let Ok(rd) = std::fs::read_dir(d) {
        for e in rd.flatten() {
            let p = e.path();
            if p.is_dir() {
                out.extend(walk(&p));
            } else {
                out.push(p);
            }
        }
    }
    out
}

/// The plan that reverses transaction `id`: what it added goes out, what it took out comes back, renames go back.
pub fn undo_plan(game: &Game, mc: &str, id: u64) -> Result<Plan> {
    let st = mods::load_state(game, mc);
    let tx = st.history.iter().find(|t| t.id == id).ok_or_else(|| anyhow!("找不到這筆變更"))?;
    let dir = game.instance_mods(mc);
    let tx_dir = history_dir(game, mc).join(id.to_string());
    let mut plan = Plan { title: format!("復原「{}」", tx.title), ..Default::default() };
    for c in tx.changes.iter().rev() {
        match (&c.added, &c.removed, &c.kept) {
            // a rename: back
            (Some(now), Some(then), None) => {
                if dir.join(now).is_file() && !dir.join(then).exists() {
                    plan.renames.push((now.clone(), then.clone()));
                }
            }
            // an add: out (if it is still there)
            (Some(now), None, _) => {
                if dir.join(now).is_file() {
                    plan.removes.push(now.clone());
                }
            }
            // a removal: back in
            (None, Some(name), Some(kept)) => {
                let src = tx_dir.join(kept);
                if !src.is_file() {
                    bail!("找不到保存的 {name}");
                }
                let (base, on) = mods::split_name(name).unwrap_or((name.clone(), true));
                plan.adds.push(Add {
                    file: base.clone(),
                    enabled: on,
                    source: Source::Copy(src),
                    record: c.record.clone().map(|r| Record { added: r.added, ..r }).unwrap_or_default(),
                    label: base,
                });
            }
            _ => {}
        }
    }
    if plan.is_empty() {
        bail!("這筆變更已經沒有可以復原的檔案");
    }
    Ok(plan)
}

/// "退回上一版": the newest transaction that put `file` (its enabled name) in by taking out another copy of the same
/// mod; the plan swaps them back. The old version does not get locked (audit-01 §9): the player can lock it.
pub fn rollback_plan(game: &Game, mc: &str, file: &str) -> Result<Plan> {
    let st = mods::load_state(game, mc);
    let (base, _) = mods::split_name(file).unwrap_or((file.to_string(), true));
    let dir = game.instance_mods(mc);
    for tx in st.history.iter().rev() {
        let put_in = tx.changes.iter().any(|c| c.added.as_deref().map(|a| mods::split_name(a).map(|x| x.0).unwrap_or_default()) == Some(base.clone()));
        if !put_in {
            continue;
        }
        let id_now = modmeta::read_jar(&dir.join(file), false).and_then(|m| m.id);
        let Some(old) = tx.changes.iter().find(|c| c.kept.is_some() && (c.id == id_now || id_now.is_none())) else { continue };
        let (Some(name), Some(kept)) = (&old.removed, &old.kept) else { continue };
        let src = history_dir(game, mc).join(tx.id.to_string()).join(kept);
        if !src.is_file() {
            bail!("找不到上一版的檔案");
        }
        let (old_base, on) = mods::split_name(name).unwrap_or((name.clone(), true));
        let label = old.version.clone().unwrap_or_else(|| old_base.clone());
        return Ok(Plan {
            title: format!("退回 {label}"),
            removes: vec![file.to_string()],
            adds: vec![Add {
                file: old_base.clone(),
                enabled: on,
                source: Source::Copy(src),
                record: Record { lock: None, ..old.record.clone().unwrap_or_default() },
                label: old_base,
            }],
            renames: Vec::new(),
        });
    }
    bail!("沒有上一版可以退回")
}

/// Turn every mod on or off except the required ones (the glass jar, Fabric API, the Ornithe stack).
pub fn set_all_plan(game: &Game, mc: &str, loader: Loader, on: bool) -> Plan {
    let st = mods::load_state(game, mc);
    let mut plan = Plan { title: if on { "全部啟用".into() } else { "全部停用".into() }, ..Default::default() };
    for (file, path) in mods::jar_files(&game.instance_mods(mc)) {
        let Some((base, is_on)) = mods::split_name(&file) else { continue };
        if is_on == on {
            continue;
        }
        let managed = st.files.get(&base).map(|r| r.source);
        let meta = modmeta::read_jar(&path, false).unwrap_or_default();
        let api = loader == Loader::Fabric && meta.id.as_deref().is_some_and(|i| i == "fabric-api" || i == "fabric");
        if !on && (matches!(managed, Some(Managed::Glass) | Some(Managed::Stack)) || api) {
            continue;
        }
        let to = if on { base.clone() } else { format!("{base}.disabled") };
        plan.renames.push((file, to));
    }
    plan
}

/// Switch to a profile: the files it lists on, the others off; the launcher's own stay as they are.
pub fn profile_plan(game: &Game, mc: &str, loader: Loader, name: &str, on: &[String]) -> Plan {
    let st = mods::load_state(game, mc);
    let mut plan = Plan { title: format!("套用方案「{name}」"), ..Default::default() };
    for (file, path) in mods::jar_files(&game.instance_mods(mc)) {
        let Some((base, is_on)) = mods::split_name(&file) else { continue };
        let managed = st.files.get(&base).map(|r| r.source);
        let meta = modmeta::read_jar(&path, false).unwrap_or_default();
        let api = loader == Loader::Fabric && meta.id.as_deref().is_some_and(|i| i == "fabric-api" || i == "fabric");
        if matches!(managed, Some(Managed::Glass) | Some(Managed::Stack)) || api {
            continue;
        }
        let want = on.contains(&base);
        if want != is_on {
            let to = if want { base.clone() } else { format!("{base}.disabled") };
            plan.renames.push((file, to));
        }
    }
    plan
}

/// Take out every copy that does not load because another copy of the same mod does (`modcheck`'s rule).
pub fn dedupe_plan(game: &Game, mc: &str, loader: Loader) -> Plan {
    let st = mods::load_state(game, mc);
    let jars = current_jars(&game.instance_mods(mc), &st);
    let an = modcheck::analyze(&jars, mc, loader);
    let removes: Vec<String> =
        jars.iter().enumerate().filter(|(i, _)| matches!(an.why[*i], Some(modcheck::Why::Duplicate { .. }))).map(|(_, j)| j.file.clone()).collect();
    Plan { title: "整理重複".into(), removes, ..Default::default() }
}

/// Mods (enabled ones that load) that need `file`: deleting or turning it off breaks them.
pub fn dependents(game: &Game, mc: &str, loader: Loader, file: &str) -> Vec<String> {
    let st = mods::load_state(game, mc);
    let jars = current_jars(&game.instance_mods(mc), &st);
    let Some(target) = jars.iter().find(|j| j.file == file) else { return Vec::new() };
    let ids: BTreeSet<String> = target.meta.provided.iter().map(|(i, _)| i.clone()).chain(target.meta.id.clone()).collect();
    let an = modcheck::analyze(&jars, mc, loader);
    jars.iter()
        .enumerate()
        .filter(|(i, j)| an.loads(*i) && j.file != file && j.meta.kind == JarKind::Fabric)
        .filter(|(_, j)| j.meta.depends.iter().any(|(d, _)| ids.contains(d)))
        .map(|(_, j)| j.name())
        .collect()
}

#[cfg(test)]
mod tests {
    use super::super::modmeta::fabric_jar;
    use super::*;

    fn setup(tag: &str) -> (PathBuf, Game, PathBuf) {
        let root = util::tmp_dir(tag);
        let game = Game::new(root.join("game"));
        let dir = game.instance_mods("1.21.1");
        std::fs::create_dir_all(&dir).unwrap();
        (root, game, dir)
    }

    fn stage_now(game: &Game, plan: Plan) -> Staged {
        let rt = tokio::runtime::Builder::new_current_thread().enable_all().build().unwrap();
        rt.block_on(stage(game, "1.21.1", Loader::Fabric, plan, &net::client(), &Cancel::new(), &net::no_progress())).unwrap()
    }

    #[test]
    fn stage_check_commit_undo_and_rollback() {
        let (root, game, dir) = setup("modops");
        let src = root.join("src");
        std::fs::create_dir_all(&src).unwrap();
        fabric_jar(&dir.join("sodium-0.5.jar"), r#"{"id":"sodium","name":"Sodium","version":"0.5.11"}"#, &[]);
        fabric_jar(&dir.join("rso.jar"), r#"{"id":"rso","name":"RSO","version":"1","depends":{"sodium":"<0.6"}}"#, &[]);
        fabric_jar(&src.join("sodium-0.6.jar"), r#"{"id":"sodium","name":"Sodium","version":"0.6.0"}"#, &[]);
        std::fs::write(src.join("evil.jar"), b"<html>not a jar</html>").unwrap();

        // an update that breaks RSO's requirement: staged, the check finds the new problem
        let plan = Plan {
            title: "更新 Sodium".into(),
            removes: vec!["sodium-0.5.jar".into()],
            adds: vec![Add {
                file: "sodium-0.6.jar".into(),
                enabled: true,
                source: Source::Copy(src.join("sodium-0.6.jar")),
                record: Record { project: Some("AANobbMI".into()), ..Default::default() },
                label: "Sodium".into(),
            }],
            renames: Vec::new(),
        };
        let staged = stage_now(&game, plan.clone());
        assert_eq!(staged.new_problems.len(), 1, "{:?}", staged.new_problems);
        assert!(staged.new_problems[0].contains("RSO"));
        assert!(dir.join("sodium-0.5.jar").is_file(), "staging does not touch the folder");
        let tx = commit(&game, "1.21.1", staged).unwrap();
        assert!(dir.join("sodium-0.6.jar").is_file() && !dir.join("sodium-0.5.jar").exists());
        let st = mods::load_state(&game, "1.21.1");
        assert_eq!(st.files["sodium-0.6.jar"].project.as_deref(), Some("AANobbMI"));
        assert!(st.files["sodium-0.6.jar"].sha512.is_some());
        assert_eq!(st.history.len(), 1);
        assert!(!staging_dir(&game, "1.21.1").join(tx.id.to_string()).exists(), "staging cleaned up");

        // 退回上一版: 0.5.11 comes back, 0.6 is kept in its turn
        let back = rollback_plan(&game, "1.21.1", "sodium-0.6.jar").unwrap();
        assert_eq!(back.title, "退回 0.5.11");
        let staged = stage_now(&game, back);
        assert!(staged.new_problems.is_empty() && staged.fixed.len() == 1, "{:?} / {:?}", staged.new_problems, staged.fixed);
        commit(&game, "1.21.1", staged).unwrap();
        assert!(dir.join("sodium-0.5.jar").is_file() && !dir.join("sodium-0.6.jar").exists());
        // ...and forward again (the rollback itself can be rolled back)
        let again = rollback_plan(&game, "1.21.1", "sodium-0.5.jar").unwrap();
        commit(&game, "1.21.1", stage_now(&game, again)).unwrap();
        assert!(dir.join("sodium-0.6.jar").is_file());

        // undo the first transaction's effect via the last one: back to 0.5
        let st = mods::load_state(&game, "1.21.1");
        let last = st.history.last().unwrap().id;
        let undo = undo_plan(&game, "1.21.1", last).unwrap();
        commit(&game, "1.21.1", stage_now(&game, undo)).unwrap();
        assert!(dir.join("sodium-0.5.jar").is_file() && !dir.join("sodium-0.6.jar").exists());

        // not a jar: refused at staging, nothing changes
        let bad = Plan {
            title: "x".into(),
            adds: vec![Add {
                file: "evil.jar".into(),
                enabled: true,
                source: Source::Copy(src.join("evil.jar")),
                record: Record::default(),
                label: "evil".into(),
            }],
            ..Default::default()
        };
        let rt = tokio::runtime::Builder::new_current_thread().enable_all().build().unwrap();
        let r = rt.block_on(stage(&game, "1.21.1", Loader::Fabric, bad, &net::client(), &Cancel::new(), &net::no_progress()));
        assert!(r.unwrap_err().to_string().contains("不是模組檔案"));
        assert!(!dir.join("evil.jar").exists());
        // unsafe names and foreign hosts are refused
        let bad = Plan {
            title: "x".into(),
            adds: vec![Add {
                file: "..\\x.jar".into(),
                enabled: true,
                source: Source::Copy(src.join("sodium-0.6.jar")),
                record: Record::default(),
                label: "x".into(),
            }],
            ..Default::default()
        };
        assert!(rt.block_on(stage(&game, "1.21.1", Loader::Fabric, bad, &net::client(), &Cancel::new(), &net::no_progress())).is_err());
        let bad = Plan {
            title: "x".into(),
            adds: vec![Add {
                file: "x.jar".into(),
                enabled: true,
                source: Source::Download { url: "https://evil.example/x.jar".into(), sha512: Digest::sha512(&"a".repeat(128)).unwrap(), size: 1 },
                record: Record::default(),
                label: "x".into(),
            }],
            ..Default::default()
        };
        assert!(rt
            .block_on(stage(&game, "1.21.1", Loader::Fabric, bad, &net::client(), &Cancel::new(), &net::no_progress()))
            .unwrap_err()
            .to_string()
            .contains("不被允許"));
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn toggles_duplicates_dependents_and_history_limit() {
        let (root, game, dir) = setup("modops2");
        fabric_jar(&dir.join("api.jar"), r#"{"id":"fabric-api","version":"1"}"#, &[]);
        fabric_jar(&dir.join("a.jar"), r#"{"id":"a","name":"A","version":"1","depends":{"b":"*"}}"#, &[]);
        fabric_jar(&dir.join("b.jar"), r#"{"id":"b","name":"B","version":"2"}"#, &[]);
        fabric_jar(&dir.join("b-old.jar"), r#"{"id":"b","name":"B","version":"1"}"#, &[]);
        assert_eq!(dependents(&game, "1.21.1", Loader::Fabric, "b.jar"), vec!["A".to_string()]);
        let d = dedupe_plan(&game, "1.21.1", Loader::Fabric);
        assert_eq!(d.removes, vec!["b-old.jar".to_string()]);
        commit(&game, "1.21.1", stage_now(&game, d)).unwrap();
        assert!(!dir.join("b-old.jar").exists());
        // all off keeps Fabric API on; undo turns them back on
        let off = set_all_plan(&game, "1.21.1", Loader::Fabric, false);
        assert_eq!(off.renames.len(), 2);
        let tx = commit(&game, "1.21.1", stage_now(&game, off)).unwrap();
        assert!(dir.join("api.jar").is_file() && dir.join("a.jar.disabled").is_file());
        commit(&game, "1.21.1", stage_now(&game, undo_plan(&game, "1.21.1", tx.id).unwrap())).unwrap();
        assert!(dir.join("a.jar").is_file() && dir.join("b.jar").is_file());
        // a name already taken gets " (2)"
        let src = root.join("a.jar");
        fabric_jar(&src, r#"{"id":"a2","version":"1"}"#, &[]);
        let p = Plan {
            title: "加入".into(),
            adds: vec![Add { file: "a.jar".into(), enabled: true, source: Source::Copy(src), record: Record::default(), label: "a".into() }],
            ..Default::default()
        };
        commit(&game, "1.21.1", stage_now(&game, p)).unwrap();
        assert!(dir.join("a (2).jar").is_file());
        // history keeps the last ten
        for i in 0..12 {
            let on = i % 2 == 0;
            let p = set_all_plan(&game, "1.21.1", Loader::Fabric, !on);
            if !p.is_empty() {
                commit(&game, "1.21.1", stage_now(&game, p)).unwrap();
            }
        }
        assert!(mods::load_state(&game, "1.21.1").history.len() <= HISTORY);
        let _ = std::fs::remove_dir_all(&root);
    }
}
