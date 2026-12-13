//! Everything between "Play" and a started JVM, in stages (Metadata → Java → Libraries → Assets → Mods → Loader →
//! Starting), cancellable at every await. The caller holds the version lock for the whole time.

use super::accounts::{Kind, Stored};
use super::auth::{self, AuthError};
use super::game;
use super::glass;
use super::install::{self, Ctx};
use super::java;
use super::launch::{self, Identity, PlanInput};
use super::meta::Env;
use super::mods;
use super::net;
use super::perf;
use super::versions;
use super::{GraphicsApi, JavaChoice, Level, Loader, Settings, Stage};
use anyhow::{anyhow, bail, Context, Result};
use std::path::PathBuf;

pub struct Request {
    pub mc: String,
    pub settings: Settings,
    pub account: Option<Stored>,
    pub perf_disabled: bool,
    /// the player chose "仍要啟動": no check of the mods that will load
    pub skip_mod_check: bool,
    /// a server to join as the game starts ("host" or "host:port")
    pub join: Option<String>,
    /// stop once everything is installed (nothing is started)
    pub install_only: bool,
    /// a world (its folder under saves\) to open as the game starts
    pub world: Option<String>,
    /// open that world to friends once it loads (the S1mp1e mod reads -Ds1mp1e.invite=1)
    pub invite: bool,
}

/// `prepare` stopped after installing, as asked (`Request::install_only`).
#[derive(Debug)]
pub struct InstalledOnly;

impl std::fmt::Display for InstalledOnly {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("已安裝")
    }
}

impl std::error::Error for InstalledOnly {}

/// The mods that would load have problems the loader refuses to start with (missing dependencies, versions,
/// Minecraft version, conflicts): the engine asks the player how to fix them first.
#[derive(Debug, Clone)]
pub struct ModProblems(pub Vec<super::modcheck::Problem>);

impl std::fmt::Display for ModProblems {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "模組有 {} 個問題", self.0.len())
    }
}
impl std::error::Error for ModProblems {}

pub enum AccountUpdate {
    Refreshed { id: String, session: auth::Session },
    NeedsLogin { id: String },
}

pub struct Prepared {
    pub start: game::Start,
    /// tokens on the command line (exact-match redaction)
    pub secrets: Vec<String>,
    pub graphics_written: Option<String>,
    pub perf_flags: bool,
    pub account: Option<AccountUpdate>,
}

pub type Notify = std::sync::Arc<dyn Fn(Level, String, String) + Send + Sync>;

/// The sign-in refresh task stops with the preparation (an error or a cancel ends both).
struct AbortOnDrop<T>(Option<tokio::task::JoinHandle<T>>);

impl<T> Drop for AbortOnDrop<T> {
    fn drop(&mut self) {
        if let Some(h) = self.0.take() {
            h.abort();
        }
    }
}

/// The identity to launch with. Network trouble keeps the cached profile (online servers may refuse); a rejected
/// refresh marks the account for sign-in again and still starts with the cached profile.
pub(crate) async fn identity(acc: Option<Stored>, cl: &reqwest::Client, cancel: &net::Cancel, notify: &Notify) -> Result<(Identity, Option<AccountUpdate>)> {
    let acc = acc.ok_or_else(|| anyhow!("請先登入 Microsoft 帳號或新增離線帳號"))?;
    if acc.kind == Kind::Offline {
        return Ok((Identity { name: acc.name, uuid: acc.uuid, token: "0".into(), user_type: "legacy".into() }, None));
    }
    let cached = |acc: &Stored| Identity {
        name: acc.name.clone(),
        uuid: acc.uuid.clone(),
        token: if acc.mc_token.is_empty() { "0".into() } else { acc.mc_token.clone() },
        user_type: "msa".into(),
    };
    if !acc.mc_token.is_empty() && !auth::needs_refresh(acc.mc_expires_at, super::util::now_secs()) {
        return Ok((cached(&acc), None));
    }
    match auth::refresh(cl, &acc.client_id, &acc.refresh_token, cancel).await {
        Ok(s) => {
            let id = Identity { name: s.name.clone(), uuid: s.uuid.clone(), token: s.mc_token.clone(), user_type: "msa".into() };
            Ok((id, Some(AccountUpdate::Refreshed { id: acc.id.clone(), session: s })))
        }
        Err(AuthError::Cancelled) => Err(net::Cancelled.into()),
        Err(AuthError::NeedsLogin(m)) => {
            notify(Level::Warning, "需要重新登入".into(), format!("{m}。這次先用 {} 的快取資料啟動，線上伺服器會拒絕連線。", acc.name));
            Ok((cached(&acc), Some(AccountUpdate::NeedsLogin { id: acc.id.clone() })))
        }
        Err(AuthError::Network(m)) | Err(AuthError::Other(m)) => {
            notify(Level::Warning, "無法更新登入".into(), format!("{m}。這次用 {} 的快取資料啟動，線上伺服器可能會拒絕連線。", acc.name));
            Ok((cached(&acc), None))
        }
    }
}

pub async fn prepare(ctx: Ctx, store: glass::Store, req: Request, notify: Notify) -> Result<Prepared> {
    let sup = versions::find(&req.mc).ok_or_else(|| anyhow!("不支援的版本 {}", req.mc))?;
    let (mc, loader, game) = (req.mc.clone(), sup.loader, ctx.game.clone());
    let settings = &req.settings;

    // the sign-in refresh runs next to the downloads
    let (acl, acancel, anotify, aacc) = (ctx.cl.clone(), ctx.cancel.clone(), notify.clone(), req.account.clone());
    let mut auth_task = AbortOnDrop(Some(tokio::spawn(async move { identity(aacc, &acl, &acancel, &anotify).await })));

    // ---- Metadata
    let step = ctx.rep.stage(Stage::Metadata, 3);
    let manifest = install::version_manifest(&ctx).await;
    ctx.cancel.check()?;
    step(1);
    let base = install::ensure_base_json(&ctx, &mc, manifest.as_ref()).await?;
    step(1);
    let gmanifest = store.manifest(&ctx.cl, &ctx.cancel, &ctx.log).await;
    ctx.cancel.check()?;
    step(1);
    let quick_base = install::marker_ok(&game, &mc);

    // ---- Java
    let (component, required) = if loader == Loader::Ornithe {
        ("java-runtime-epsilon".to_string(), 25)
    } else {
        base.java_version.as_ref().map(|j| (j.component.clone(), j.major_version)).unwrap_or(("jre-legacy".into(), 8))
    };
    let launchwrapper = loader == Loader::Forge;
    let mut java_exe: Option<(PathBuf, u32)> = None;
    if let JavaChoice::Custom(p) = &settings.java {
        let exe = java::windowless(p);
        let probe = exe.clone();
        let info = tokio::task::spawn_blocking(move || if probe.is_file() { java::detect(&probe) } else { None }).await?;
        match info {
            Some(info) => match java::fits(&info, required, launchwrapper) {
                Ok(()) => java_exe = Some((exe, info.major)),
                Err(why) => notify(Level::Warning, "沒有使用自訂 Java".into(), format!("{why}，這次改用內建的 Java {required}。")),
            },
            None => notify(Level::Warning, "沒有使用自訂 Java".into(), format!("無法辨識 {} 的版本，這次改用內建的 Java {required}。", exe.display())),
        }
    }
    let custom_java = java_exe.is_some();
    let (java, java_major) = match java_exe {
        Some(j) => j,
        None => (install::ensure_runtime(&ctx, &component).await.context("Java 準備失敗")?, required),
    };

    // ---- Libraries, Assets (the vanilla base)
    install::ensure_base_files(&ctx, &base, quick_base).await.context("函式庫下載失敗")?;
    install::ensure_assets(&ctx, &base, quick_base).await.context("遊戲資源下載失敗")?;
    install::mark_verified(&game, &mc)?;

    // ---- Mods (sizes are not known up front: the stage shows no fraction)
    let _ = ctx.rep.stage(Stage::Mods, 0);
    let g2 = game.clone();
    let m2 = mc.clone();
    let copied = tokio::task::spawn_blocking(move || mods::migrate(&g2, &m2)).await??;
    if copied > 0 {
        notify(Level::Info, "已帶入舊的模組".into(), format!("從舊啟動器複製了 {copied} 個 {mc} 的模組（原檔保留）。"));
    }
    let mut trusted = Vec::new();
    // the player turned the liquid glass off: its jar is set aside (mods::ensure), nothing is fetched
    for key in sup.glass.iter().copied().filter(|_| settings.glass) {
        let (t, note) = store.ensure(&game, key, gmanifest.as_ref(), &ctx.cl, &ctx.cancel).await;
        ctx.cancel.check()?;
        if let Some(n) = note {
            notify(Level::Warning, "液態玻璃".into(), n);
        }
        if let Some(t) = &t {
            let from = if t.source == glass::Source::Pin { "a developer pin" } else { "the signed manifest" };
            ctx.log.info(&format!("glass {key}: {} ({from})", t.path.display()));
        }
        trusted.extend(t);
    }
    let modset = if loader == Loader::Fabric {
        store.modset(&mc, gmanifest.as_ref(), &ctx.cl, &ctx.cancel).await.and_then(|b| mods::parse_modset(&b, &mc))
    } else {
        None
    };
    let progress = net::no_progress();
    let notes = mods::ensure(&mods::EnsureCtx {
        game: &game,
        mc: &mc,
        loader,
        glass: trusted,
        glass_keys: sup.glass.iter().map(|k| k.to_string()).collect(),
        glass_off: !settings.glass,
        modset,
        cl: &ctx.cl,
        cancel: &ctx.cancel,
        progress: &progress,
    })
    .await?;
    for n in notes {
        notify(Level::Warning, "模組".into(), n);
    }

    // ---- the set that will load: what the loader would refuse to start with is asked about first
    if !req.skip_mod_check {
        let (g2, mc2) = (game.clone(), mc.clone());
        let fatal = tokio::task::spawn_blocking(move || {
            let st = mods::load_state(&g2, &mc2);
            let jars = super::modops::current_jars(&g2.instance_mods(&mc2), &st);
            super::modcheck::analyze(&jars, &mc2, loader).problems.into_iter().filter(|p| p.fatal()).collect::<Vec<_>>()
        })
        .await?;
        if !fatal.is_empty() {
            return Err(ModProblems(fatal).into());
        }
    }

    // ---- Loader
    let mut profile_id = match loader {
        Loader::Fabric => {
            let dir = game.instance_mods(&mc);
            let metas = tokio::task::spawn_blocking(move || mods::enabled_metas(&dir)).await?;
            let reqs: Vec<Vec<String>> = metas.iter().flat_map(|(_, m)| m.loader_reqs.clone()).collect();
            let installed = install::installed_fabric(&game, &mc);
            let versions_installed: Vec<String> = installed.iter().map(|(lv, _)| lv.clone()).collect();
            let meta = install::fabric_loaders(&ctx, &mc).await;
            ctx.cancel.check()?;
            let (lv, fresh) = install::choose_loader(&versions_installed, meta.as_ref().map(|(_, s)| s.as_slice()), &reqs).map_err(|e| anyhow!("{e}"))?;
            let id = format!("fabric-loader-{lv}-{mc}");
            // a profile this launcher has not verified (another launcher wrote it) is fetched again when possible
            let unverified = !install::marker_ok(&game, &id);
            if fresh || !game.version_json(&id).is_file() || (unverified && meta.is_some()) {
                let host = meta.as_ref().map(|(h, _)| h.clone()).ok_or_else(|| anyhow!("無法取得 Fabric Loader（需要網路）"))?;
                install::install_fabric_profile(&ctx, &host, &mc, &lv).await?;
            }
            id
        }
        Loader::Ornithe => install::ensure_ornithe_profile(&ctx).await?,
        Loader::Forge => match install::installed_forge(&game, &mc) {
            Some(id) => id,
            None => install::install_forge(&ctx, &mc).await.context("Forge 安裝失敗")?,
        },
    };
    let quick_loader = install::marker_ok(&game, &profile_id);
    if let Err(e) = install::ensure_profile_libraries(&ctx, &profile_id, quick_loader).await {
        // Forge's own jar comes out of its installer: a damaged or missing one means installing Forge again
        if loader != Loader::Forge || net::is_cancelled(&e) {
            return Err(e.context("載入器函式庫下載失敗"));
        }
        ctx.log.warn(&format!("Forge libraries failed ({e:#}); reinstalling Forge"));
        profile_id = install::install_forge(&ctx, &mc).await.context("Forge 安裝失敗")?;
        install::ensure_profile_libraries(&ctx, &profile_id, false).await.context("載入器函式庫下載失敗")?;
    }

    if req.install_only {
        return Err(InstalledOnly.into());
    }

    // ---- Starting
    let _ = ctx.rep.stage(Stage::Starting, 0);
    let auth = auth_task.0.take().ok_or_else(|| anyhow!("登入工作已經結束"))?;
    let (identity, account) = auth.await.map_err(|e| anyhow!("{e}"))??;
    ctx.cancel.check()?;
    let (merged, libs) = launch::resolve(&game, &profile_id)?;
    // the loader profile decides the Java in the end (child first): a managed runtime other than the one prepared
    // above is installed now
    let (java, java_major) = if custom_java || merged.java.component == component {
        (java, java_major)
    } else {
        ctx.log.info(&format!("{profile_id} needs {} instead of {component}", merged.java.component));
        (install::ensure_runtime(&ctx, &merged.java.component).await.context("Java 準備失敗")?, merged.java.major_version)
    };
    let natives_dir = launch::natives_dir(&game, &merged.id, &libs);
    let user_jvm = match launch::user_jvm_args(&settings.jvm_args) {
        Ok(a) => a,
        Err(e) => {
            notify(Level::Warning, "JVM 參數沒有使用".into(), e);
            Vec::new()
        }
    };
    let mut extra_jvm =
        if settings.perf_pack && !req.perf_disabled { perf::jvm_flags(&mc, loader, java_major, settings.memory_mb, &user_jvm) } else { Vec::new() };
    if req.invite {
        extra_jvm.push("-Ds1mp1e.invite=1".to_string());
    }
    // the window size, and a server to join as the game starts
    let mut extra_game = Vec::new();
    if let Some([w, h]) = settings.resolution {
        extra_game.extend(["--width".to_string(), w.to_string(), "--height".to_string(), h.to_string()]);
    }
    if let Some(folder) = &req.world {
        let a = launch::world_args(&mc, folder);
        if a.is_empty() {
            notify(Level::Info, "開啟遊戲後選擇世界".into(), format!("{mc} 不能直接進入世界，遊戲開啟後到「單人遊戲」選「{folder}」。"));
        }
        extra_game.extend(a);
    }
    if let Some(addr) = &req.join {
        let a = launch::join_args(&mc, addr);
        if a.is_empty() {
            notify(Level::Warning, "無法直接加入".into(), format!("伺服器位址「{addr}」格式不對，這次只開啟遊戲。"));
        }
        extra_game.extend(a);
    }
    let env = Env::windows_x64();
    let instance = game.instance(&mc);
    let mk = |path_text: &dyn Fn(&std::path::Path) -> String| {
        launch::plan(&PlanInput {
            game: &game,
            merged: &merged,
            libs: &libs,
            instance: instance.clone(),
            natives_dir: natives_dir.clone(),
            java: java.clone(),
            memory_mb: settings.memory_mb,
            user_jvm: user_jvm.clone(),
            extra_jvm: extra_jvm.clone(),
            extra_game: extra_game.clone(),
            identity: &identity,
            jvmtmp: ctx.data.jvmtmp.clone(),
            env: &env,
            path_text,
        })
        .map_err(|e| anyhow!("{e}"))
    };
    let plan = mk(&launch::path_text)?;
    if let Some(cfg) = &plan.logging_config {
        if !cfg.is_file() {
            bail!("缺少 log4j 設定檔 {}", cfg.display());
        }
    }
    let (g3, m3, p3, gr, tmp) = (game.clone(), mc.clone(), plan.clone(), settings.graphics, ctx.data.jvmtmp.clone());
    let applied = tokio::task::spawn_blocking(move || launch::apply(&g3, &m3, &p3, gr, &tmp)).await??;
    for n in &applied.notes {
        notify(Level::Info, "共用資料夾".into(), n.clone());
    }
    // a new instance took its settings from another version: say which
    if let Some(from) = &applied.seeded_from {
        let src = from.parent().and_then(|d| d.file_name()).map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
        let what = if src.is_empty() { String::new() } else { format!("（從 {src}）") };
        notify(Level::Info, "沿用了你的遊戲設定".into(), format!("{mc} 第一次啟動，按鍵與畫面設定沿用你玩過的版本{what}。"));
    }
    let mut plan = mk(&launch::path_text)?; // again, now that every folder exists (8.3 names)
                                            // Windows caps a command line at 32767 characters: move the classpath (never a secret) into an @argfile
    let len: usize = plan.args.iter().map(|a| a.len() + 3).sum::<usize>() + plan.java.as_os_str().len();
    if len > 30_000 {
        if java_major < 9 {
            bail!("啟動命令太長（{len} 個字元），請把遊戲資料夾移到較短的路徑");
        }
        let at = plan.args.iter().position(|a| a == "-cp").ok_or_else(|| anyhow!("啟動命令太長（{len} 個字元）"))?;
        let file = ctx.data.jvmtmp.join(format!("classpath-{mc}.txt"));
        let body = format!("-cp \"{}\"\n", plan.args[at + 1].replace('\\', "\\\\"));
        super::util::write_atomic(&file, body.as_bytes())?;
        plan.args.splice(at..at + 2, [format!("@{}", launch::path_text(&file))]);
    }
    let mut secrets = vec![identity.token.clone()];
    secrets.retain(|s| s.len() >= 8);
    // Windows' graphics preference for this Java (a failure only costs the preference)
    if let Err(e) = super::gpu::apply(&plan.java, settings.gpu_high_performance) {
        notify(Level::Info, "高效能顯示卡".into(), format!("無法設定 Windows 的顯示卡偏好：{e}"));
    }
    Ok(Prepared {
        start: game::Start {
            mc: mc.clone(),
            java: plan.java,
            args: plan.args,
            cwd: plan.cwd,
            env: plan.env,
            instance,
            priority: settings.priority.flag(),
            scene: None,
        },
        secrets,
        graphics_written: if settings.graphics == GraphicsApi::Default { None } else { applied.graphics_written },
        perf_flags: !extra_jvm.is_empty(),
        account,
    })
}

#[cfg(test)]
mod tests {
    use super::super::install::{self, Ctx, Reporter};
    use super::super::launch::{self, Identity, PlanInput};
    use super::super::logs::Logger;
    use super::super::meta::Env;
    use super::super::net;
    use super::super::paths::{self, DataDir, Game};
    use super::super::profile;
    use super::super::versions;
    use super::super::Loader;

    /// Read-only: plan every version installed in the real game folder (offline identity, nothing written) and check
    /// the command lines. `cargo test real_profiles -- --ignored --nocapture`
    #[test]
    #[ignore]
    fn real_profiles_plan() {
        let game = Game::new(paths::default_game_dir());
        let env = Env::windows_x64();
        let id = Identity { name: "Player".into(), uuid: "00000000000000000000000000000000".into(), token: "0".into(), user_type: "legacy".into() };
        let pt = |p: &std::path::Path| p.to_string_lossy().into_owned();
        for s in versions::SUPPORTED {
            let pid = match s.loader {
                Loader::Fabric => install::installed_fabric(&game, s.mc).first().map(|(_, id)| id.clone()),
                Loader::Ornithe => Some(install::ornithe_profile_id()).filter(|i| game.version_json(i).is_file()),
                Loader::Forge => install::installed_forge(&game, s.mc),
            };
            let Some(pid) = pid else {
                println!("{:8} not installed", s.mc);
                continue;
            };
            let (merged, libs) = match launch::resolve(&game, &pid) {
                Ok(x) => x,
                Err(e) => {
                    println!("{:8} {pid}: {e:#}", s.mc);
                    continue;
                }
            };
            let plan = launch::plan(&PlanInput {
                game: &game,
                merged: &merged,
                libs: &libs,
                instance: game.instance(s.mc),
                natives_dir: launch::natives_dir(&game, &merged.id, &libs),
                java: game.runtime(&merged.java.component).join("bin").join("javaw.exe"),
                memory_mb: 4096,
                user_jvm: vec![],
                extra_jvm: vec![],
                extra_game: vec![],
                identity: &id,
                jvmtmp: DataDir::system().jvmtmp,
                env: &env,
                path_text: &pt,
            })
            .unwrap_or_else(|e| panic!("{}: {e}", s.mc));
            let cp_at = plan.args.iter().position(|a| a == "-cp").expect("-cp");
            let cp: Vec<&str> = plan.args[cp_at + 1].split(';').collect();
            assert!(cp.iter().all(|p| std::path::Path::new(p).is_file()), "{}: classpath entry missing", s.mc);
            assert!(!cp.iter().any(|p| p.contains("natives-windows-arm64") || p.contains("natives-windows-x86")), "{}", s.mc);
            assert!(plan.args.iter().any(|a| a == &merged.main_class));
            let l4j = profile::log4j_core_versions(&libs);
            println!(
                "{:8} {:40} java {:22} cp {:3} natives {} log4j {:?} config {}",
                s.mc,
                pid,
                merged.java.component,
                cp.len(),
                plan.natives.len(),
                l4j,
                plan.logging_config.as_ref().and_then(|p| p.file_name()).map(|n| n.to_string_lossy().into_owned()).unwrap_or_else(|| "-".into())
            );
        }
    }

    /// Network (metadata only, a few hundred KB) into a temp game folder: manifest → 26.3 JSON (sha1) → Fabric
    /// stable loaders → profile → merged libraries; LegacyFabric for 1.13.2; the Ornithe profile rewrite.
    /// `cargo test metadata_online -- --ignored --nocapture`
    #[tokio::test]
    #[ignore]
    async fn metadata_online() {
        let d = super::super::util::tmp_dir("online");
        let ctx = Ctx {
            game: Game::new(d.join("game")),
            data: DataDir::at(&d.join("data")),
            cl: net::client(),
            cancel: net::Cancel::new(),
            log: Logger::open(&d.join("logs")),
            rep: Reporter::new(|_, _, _| {}),
        };
        let manifest = install::version_manifest(&ctx).await.expect("manifest");
        let base = install::ensure_base_json(&ctx, "26.3", Some(&manifest)).await.unwrap();
        assert_eq!(base.java_version.as_ref().unwrap().major_version, 25);
        assert!(install::ensure_base_json(&ctx, "26.3", None).await.is_err(), "offline without a marker: refused");
        let (host, stable) = install::fabric_loaders(&ctx, "26.3").await.expect("fabric loaders");
        assert_eq!(host, install::FABRIC_META);
        let (lv, fresh) = install::choose_loader(&[], Some(&stable), &[]).unwrap();
        assert!(fresh);
        let id = install::install_fabric_profile(&ctx, &host, "26.3", &lv).await.unwrap();
        let chain = profile::read_chain(&ctx.game, &id).unwrap();
        let merged = profile::merge(&chain).unwrap();
        let libs = profile::library_files(&ctx.game, &merged.libraries, &Env::windows_x64()).unwrap();
        assert!(libs.iter().all(|f| !f.name.ends_with("arm64") && !f.name.ends_with("-x86")));
        // Fabric lists its own loader jar without a hash: the maven .sha1 next to it is used
        for f in libs.iter().filter(|f| f.hash.is_none()) {
            assert!(net::companion_sha1(&ctx.cl, &f.url, &ctx.cancel).await.is_some(), "no hash at all for {}", f.name);
            println!("{}: verified through the maven .sha1", f.name);
        }
        println!("26.3: Fabric {lv} ({} stable), {} libraries, log4j {:?}", stable.len(), libs.len(), profile::log4j_core_versions(&libs));
        let (h2, s2) = install::fabric_loaders(&ctx, "1.13.2").await.expect("legacy fabric");
        assert_eq!(h2, install::LEGACY_FABRIC_META);
        println!("1.13.2: LegacyFabric, newest stable {}", s2[0]);
        let bytes =
            net::get_bytes(&ctx.cl, "https://meta.ornithemc.net/v3/versions/fabric-loader/1.8.9/0.19.3/profile/json", &ctx.cancel, 1 << 20).await.unwrap();
        let rewritten: super::super::meta::VersionJson = serde_json::from_slice(&install::rewrite_ornithe(&bytes).unwrap()).unwrap();
        assert_eq!(rewritten.id, install::ornithe_profile_id());
        let _ = std::fs::remove_dir_all(&d);
    }
}
