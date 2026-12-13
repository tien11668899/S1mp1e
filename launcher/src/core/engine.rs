//! The engine: one thread that owns all state and handles the UI's commands and its workers' results in order, a
//! tokio runtime for the network and disk work, and a snapshot (plus a `wake()`) after every change.

use super::accounts::{self, Kind, Stored};
use super::auth::{self, AuthError};
use super::crash;
use super::game;
use super::glass;
use super::import;
use super::install;
use super::launch;
use super::lock::{self, FileLock, LockInfo};
use super::logs::{Logger, RotatingLog};
use super::modlib;
use super::modrinth;
use super::mods::{self, MetaCache};
use super::net::{self, Cancel};
use super::paths::{self, DataDir, Game};
use super::perf;
use super::play;
use super::playtime;
use super::settings;
use super::shell;
use super::util;
use super::versions;
use super::*;
use std::path::{Path, PathBuf};
use std::sync::mpsc::{Receiver, Sender};
use std::sync::Arc;

#[path = "engine_mods.rs"]
mod engine_mods;
use engine_mods::{ModMsg, ModWork};
#[path = "engine_game.rs"]
mod engine_game;
use engine_game::GameMsg;

/// What the player is told when a background task fails in a way it never should (the details are in the log).
const INTERNAL_ERROR: &str = "啟動器內部錯誤，詳細內容已寫入記錄檔。";

enum Internal {
    Mod(ModMsg),
    Game(GameMsg),
    Cmd(Command),
    UiGone,
    Progress(Stage, u64, u64),
    Notice(Level, String, String),
    /// the LAN listener heard a change
    Lan(Vec<(String, String)>),
    /// 連機: the version a friend's world runs (the server list ping), then join it
    FriendVersion(String, Option<String>),
    Prepared(u64, Result<Box<play::Prepared>, String>, bool),
    /// where the player is in the running game (its log), for Discord
    Scene(u64, game::Scene),
    /// a preparation asked only to install finished
    Installed(u64),
    Exited(u64, game::Exit),
    LoginCode(u64, String, String, u64),
    LoginDone(u64, Box<auth::Session>),
    LoginFailed(u64, Option<String>),
    /// hashes of a version's jars and what Modrinth said about them
    Idents(String, Box<IdentResult>),
    /// an update check finished (`manual`: the player asked for it)
    Updates(String, Result<modlib::Updates, String>, bool),
}

struct IdentResult {
    hashes: modlib::Hashes,
    files: Vec<(String, modlib::Ident)>,
    projects: Vec<(String, modlib::ProjectLite)>,
    /// a network problem (asking again waits a while)
    error: Option<String>,
}

struct PlayJob {
    id: u64,
    cancel: Arc<Cancel>,
    mc: String,
    lock: FileLock,
}

struct RunJob {
    id: u64,
    game: game::Running,
    mc: String,
    lock: Option<FileLock>,
    graphics_written: Option<String>,
    perf: bool,
    secrets: Vec<String>,
}

/// Start the core. Err only when the system refuses a thread or the I/O runtime (nothing works then).
pub fn spawn(rx: Receiver<Command>, tx: Sender<Event>, wake: Box<dyn Fn() + Send + Sync>) -> std::io::Result<()> {
    spawn_with(rx, tx, wake, DataDir::system(), paths::old_config(), None).map(drop)
}

/// The engine with explicit folders (tests use temp folders; `game_override` replaces the default game folder).
pub(crate) fn spawn_with(
    rx: Receiver<Command>,
    tx: Sender<Event>,
    wake: Box<dyn Fn() + Send + Sync>,
    data: DataDir,
    old_config: Option<PathBuf>,
    game_override: Option<PathBuf>,
) -> std::io::Result<std::thread::JoinHandle<()>> {
    let rt = tokio::runtime::Builder::new_multi_thread().worker_threads(4).thread_name("core-io").enable_all().build()?;
    let (itx, irx) = std::sync::mpsc::channel::<Internal>();
    let fwd = itx.clone();
    std::thread::Builder::new().name("core-commands".into()).spawn(move || {
        for c in rx {
            if fwd.send(Internal::Cmd(c)).is_err() {
                return;
            }
        }
        let _ = fwd.send(Internal::UiGone);
    })?;
    std::thread::Builder::new().name("core".into()).spawn(move || {
        let mut e = Engine::start(rt, tx, wake, itx, data, old_config, game_override);
        e.run(irx);
    })
}

struct Engine {
    /// the 連機 page's LAN listener runs (started once)
    lan_started: bool,
    tx: Sender<Event>,
    wake: Box<dyn Fn() + Send + Sync>,
    itx: Sender<Internal>,
    rt: Option<tokio::runtime::Runtime>,
    data: DataDir,
    log: Logger,
    settings: Settings,
    settings_store: settings::Store,
    accounts: accounts::Store,
    game: Game,
    game_override: Option<PathBuf>,
    versions: Vec<VersionInfo>,
    mods: Vec<ModInfo>,
    mod_problems: Vec<String>,
    cache: MetaCache,
    /// what Modrinth said about files and projects (shared by all versions)
    idents: modlib::Idents,
    /// a hashing / identification run is going on
    ident_busy: bool,
    /// an update check is going on
    update_busy: bool,
    /// after a network failure the mod tasks do not ask Modrinth again before this time (seconds)
    net_quiet_until: u64,
    updates_checked: u64,
    /// mod changes: the queue, the running one, the ones waiting for the player
    modw: ModWork,
    state: GameState,
    max_mem: u32,
    /// seconds played per version (<data>\playtime.json)
    play_time: std::collections::BTreeMap<String, u64>,
    /// the player's servers as last listed, and their icons (servers.dat or the status answer)
    servers: Vec<super::servers::Server>,
    server_icons: std::collections::HashMap<String, Vec<u8>>,
    /// the S1mp1e menu key in the shared modules.json (read again with every recompute)
    menu_key: Option<u32>,
    /// the knife pack: installed version and switch (read with every recompute), the newest manifest, a download
    knives: Knives,
    knives_manifest: Option<super::knives::Manifest>,
    knives_cancel: Option<Arc<Cancel>>,
    /// a newer launcher release, and its download's progress
    launcher_update: Option<super::update::Release>,
    launcher_update_busy: Option<f32>,
    /// 最近更新 (core::news): the compiled-in list, the cached download or a newer fetched one
    news: Vec<super::NewsItem>,
    /// Discord Rich Presence (started the first time it is needed) and what it shows: (details, since)
    discord: Option<super::discord::Presence>,
    discord_game: Option<(String, u64)>,
    play: Option<PlayJob>,
    running: Option<RunJob>,
    login: Option<(u64, Arc<Cancel>)>,
    next_id: u64,
}

fn game_root(s: &Settings, over: &Option<PathBuf>) -> PathBuf {
    s.game_dir.clone().or_else(|| over.clone()).unwrap_or_else(paths::default_game_dir)
}

/// An error as the player sees it: the context chain, redacted, not too long.
fn user_message(e: &anyhow::Error) -> String {
    let mut s = format!("{e:#}");
    if net::is_network(e) && !s.contains("網路") {
        s = format!("網路連線有問題：{s}");
    }
    let s = super::redact::redact(&s);
    if s.chars().count() > 600 {
        s.chars().take(600).collect::<String>() + "…"
    } else {
        s
    }
}

impl Engine {
    fn start(
        rt: tokio::runtime::Runtime,
        tx: Sender<Event>,
        wake: Box<dyn Fn() + Send + Sync>,
        itx: Sender<Internal>,
        data: DataDir,
        old_config: Option<PathBuf>,
        game_override: Option<PathBuf>,
    ) -> Engine {
        let _ = std::fs::create_dir_all(&data.root);
        let log = Logger::open(&data.logs());
        log.info(&format!(
            "S1mp1e launcher core {} starting (sign-in app: {})",
            env!("CARGO_PKG_VERSION"),
            if auth::OWN_CLIENT_ID { "S1mp1e" } else { "development fallback" }
        ));
        let max_mem = util::max_memory_mb();
        let (accounts, acc_err) = accounts::Store::load(&data.accounts());
        let idents = modlib::Idents::load(&data.cache());
        let modw = ModWork { packs: engine_mods::load_packs(&data.cache()), ..Default::default() };
        let play_time = playtime::path().map(|p| playtime::load(&p)).unwrap_or_default();
        let mut e = Engine {
            lan_started: false,
            tx,
            wake,
            itx,
            rt: Some(rt),
            settings_store: settings::Store::new(data.settings()),
            data,
            log,
            settings: Settings::default(),
            accounts,
            game: Game::new(PathBuf::new()),
            game_override,
            versions: Vec::new(),
            mods: Vec::new(),
            mod_problems: Vec::new(),
            cache: MetaCache::default(),
            idents,
            ident_busy: false,
            update_busy: false,
            net_quiet_until: 0,
            updates_checked: 0,
            modw,
            state: GameState::Idle,
            max_mem,
            play_time,
            servers: Vec::new(),
            server_icons: Default::default(),
            menu_key: None,
            knives: Knives::default(),
            knives_manifest: None,
            knives_cancel: None,
            launcher_update: None,
            launcher_update_busy: None,
            news: Vec::new(),
            discord: None,
            discord_game: None,
            play: None,
            running: None,
            login: None,
            next_id: 1,
        };
        if let Some(err) = acc_err {
            e.log.warn(&err);
            e.notice(Level::Warning, "帳號資料無法讀取".into(), err);
        }
        e.load_settings(old_config);
        for s in e.accounts.secrets() {
            e.log.add_secret(&s);
        }
        e.game = Game::new(game_root(&e.settings, &e.game_override));
        // tests: a data folder with an `offline` file never asks Modrinth
        #[cfg(test)]
        if e.data.root.join("offline").exists() {
            e.net_quiet_until = u64::MAX;
        }
        e.adopt_running_game();
        e.recompute(true);
        // a newer launcher, quietly (tests never ask)
        #[cfg(not(test))]
        e.game_command(Command::CheckUpdate { manual: false });
        // 最近更新: what this launcher or its cache knows now, a newer list from GitHub when there is one
        e.news = super::news::load(&e.data.cache());
        #[cfg(not(test))]
        e.fetch_news();
        e
    }

    fn load_settings(&mut self, old_config: Option<PathBuf>) {
        match settings::load(&self.data.settings()) {
            settings::Loaded::Ok(mut s) => {
                let notes = settings::sanitize(&mut s, self.max_mem, versions::is_supported);
                self.settings = s;
                if !notes.is_empty() {
                    self.save_settings();
                    self.notice(Level::Info, "設定已調整".into(), notes.join("\n"));
                }
            }
            settings::Loaded::Missing => {
                if !self.data.import_marker().exists() {
                    if let Some(imp) = old_config.as_deref().and_then(|p| import::read_old_config(p, self.max_mem)) {
                        let mut s = imp.settings;
                        settings::sanitize(&mut s, self.max_mem, versions::is_supported);
                        self.settings = s;
                        let n = imp.accounts.len();
                        if self.accounts.is_empty() && n > 0 {
                            for a in imp.accounts {
                                self.accounts.upsert(a, false);
                            }
                            if let Some(a) = imp.active {
                                self.accounts.select(&a);
                            }
                            if let Err(err) = self.accounts.save() {
                                self.notice(Level::Error, "無法儲存帳號".into(), user_message(&err));
                            }
                        }
                        self.log.info(&format!("imported the old launcher's settings and {n} accounts"));
                        self.notice(
                            Level::Info,
                            "已帶入舊啟動器的設定".into(),
                            "記憶體、Java、遊戲資料夾、圖形 API 與帳號已匯入；舊的設定檔沒有被修改。".into(),
                        );
                    }
                    let _ = util::write_atomic(&self.data.import_marker(), util::now_secs().to_string().as_bytes());
                }
                self.save_settings();
            }
            settings::Loaded::Broken(msg) => {
                self.log.warn(&msg);
                self.settings_store.mark_broken();
                self.notice(Level::Warning, "設定檔無法讀取".into(), format!("{msg}\n已暫時使用預設設定；原檔留在原處，下次儲存前會先備份。"));
            }
        }
    }

    fn save_settings(&mut self) {
        match self.settings_store.save(&self.settings) {
            Ok(Some(kept)) => self.log.info(&format!("kept the unreadable settings file as {}", kept.display())),
            Ok(None) => {}
            Err(e) => self.notice(Level::Error, "無法儲存設定".into(), e.to_string()),
        }
    }

    fn run(&mut self, irx: Receiver<Internal>) {
        self.snapshot();
        while let Ok(msg) = irx.recv() {
            match msg {
                Internal::Cmd(c) => self.command(c),
                Internal::UiGone => {
                    if let Some(p) = &self.play {
                        p.cancel.cancel();
                    }
                    if let Some((_, c)) = &self.login {
                        c.cancel();
                    }
                    self.log.info("UI closed; core stopping (a running game keeps running)");
                    if let Some(rt) = self.rt.take() {
                        rt.shutdown_timeout(std::time::Duration::from_millis(500));
                    }
                    break;
                }
                Internal::Progress(stage, done, total) => {
                    if self.play.is_some() {
                        self.state = GameState::Preparing { stage, done, total };
                        self.snapshot();
                    }
                }
                Internal::Notice(l, t, d) => self.notice(l, t, d),
                Internal::Lan(list) => self.emit(Event::LanWorlds(list)),
                Internal::FriendVersion(addr, v) => self.join_friend(addr, v),
                Internal::Prepared(id, r, cancelled) => self.prepared(id, r, cancelled),
                Internal::Scene(id, scene) => {
                    if self.running.as_ref().is_some_and(|r| r.id == id) {
                        let state = match scene {
                            game::Scene::Menu => "主選單".to_string(),
                            game::Scene::Single => "單人遊戲".to_string(),
                            // the name the player gave the server, never its address
                            game::Scene::Multi(addr) => match self.server_name(&addr) {
                                Some(n) => format!("多人遊戲 · {n}"),
                                None => "多人遊戲".to_string(),
                            },
                        };
                        self.discord_state(Some(state));
                    }
                }
                Internal::Installed(id) => {
                    if let Some(job) = self.play.take_if(|p| p.id == id) {
                        self.state = GameState::Idle;
                        self.notice(Level::Info, format!("{} 已安裝", job.mc), "之後按 Play 就能直接開始。".into());
                        drop(job);
                        self.recompute(true);
                        self.snapshot();
                    }
                }
                Internal::Exited(id, exit) => self.exited(id, exit),
                Internal::LoginCode(id, user_code, verification_uri, expires_in) => {
                    if self.login.as_ref().is_some_and(|(i, _)| *i == id) {
                        self.emit(Event::Login(LoginEvent::Code { user_code, verification_uri, expires_in }));
                    }
                }
                Internal::LoginDone(id, s) => self.login_done(id, *s),
                Internal::LoginFailed(id, msg) => {
                    if self.login.as_ref().is_some_and(|(i, _)| *i == id) {
                        self.login = None;
                        if let Some(message) = msg {
                            self.emit(Event::Login(LoginEvent::Failed { message }));
                        }
                    }
                }
                Internal::Mod(m) => self.mod_msg(m),
                Internal::Game(m) => self.game_msg(m),
                Internal::Idents(mc, r) => self.idents_done(&mc, *r),
                Internal::Updates(mc, r, manual) => self.updates_done(&mc, r, manual),
            }
        }
    }

    // ------------------------------------------------------------------------------------------------- events

    /// The 26.3 connection mods for the 連機 page: which of e4mc, Geyser and Floodgate are in its mods folder, with
    /// the version read from the file name ("" when one is not there).
    /// 連機: a friend's world only takes players of its own version (26.3 and 26.4 turn each other away). The ping told
    /// which one it runs: switch to it when this launcher has it, then join like 伺服器 → 加入.
    fn join_friend(&mut self, addr: String, v: Option<String>) {
        match v {
            Some(v) if super::versions::SUPPORTED.iter().any(|s| s.mc == v) => {
                if self.settings.version != v {
                    self.log.info(&format!("join: the friend's world runs {v}, switching to it"));
                    let mut s = self.settings.clone();
                    s.version = v;
                    self.set_settings(s);
                }
            }
            Some(v) => {
                self.log.info(&format!("join: the friend's world runs {v}, which this launcher has no build for; joining with {}", self.settings.version))
            }
            None => self.log.info("join: no answer to the version ping; joining with the selected version"),
        }
        self.modw.join = Some(addr);
        self.modw.world = None;
        self.modw.invite = false;
        self.play();
    }

    fn connect_mods(&self) -> Vec<(String, String, String)> {
        // the selected 26.x version's mods (the connection mods live on 26.3 and 26.4)
        let mc = if self.settings.version.starts_with("26.") { self.settings.version.clone() } else { super::versions::DEFAULT.to_owned() };
        let names: Vec<String> = std::fs::read_dir(self.game.instance_mods(&mc))
            .map(|rd| rd.filter_map(|e| e.ok()).map(|e| e.file_name().to_string_lossy().to_ascii_lowercase()).filter(|n| n.ends_with(".jar")).collect())
            .unwrap_or_default();
        let find = |prefix: &str| -> String {
            names
                .iter()
                .find(|n| n.starts_with(prefix))
                .map(|n| {
                    let rest = &n[prefix.len()..];
                    let start = rest.find(|c: char| c.is_ascii_digit()).unwrap_or(rest.len());
                    rest[start..].chars().take_while(|c| c.is_ascii_digit() || *c == '.').collect::<String>().trim_end_matches('.').to_owned()
                })
                .unwrap_or_default()
        };
        vec![
            ("e4mc".into(), "Java 版朋友的中繼網址".into(), find("e4mc-")),
            ("Geyser".into(), "基岩版朋友的入口".into(), find("geyser-fabric-")),
            ("Floodgate".into(), "基岩版用 Xbox 帳號登入".into(), find("floodgate-fabric-")),
        ]
    }

    fn emit(&self, e: Event) {
        let _ = self.tx.send(e);
        (self.wake)();
    }

    fn notice(&self, level: Level, title: String, detail: String) {
        let r = self.log.redactor();
        let (title, detail) = (r.redact(&title), r.redact(&detail));
        self.log.info(&format!("notice [{level:?}] {title}: {detail}"));
        self.emit(Event::Notice { level, title, detail });
    }

    fn snapshot(&self) {
        let s = Snapshot {
            versions: self.versions.clone(),
            accounts: self.accounts.infos(),
            settings: self.settings.clone(),
            mods: self.mods.clone(),
            mod_problems: self.mod_problems.clone(),
            mod_status: if self.update_busy {
                Some("正在檢查更新…".into())
            } else if self.ident_busy {
                Some("正在辨識模組…".into())
            } else {
                None
            },
            updates_checked: self.updates_checked,
            mod_ops: self.mod_ops(),
            mod_undo: self.modw.undo.clone(),
            installed_projects: self.installed_projects(),
            copy_sources: self.copy_sources(&self.settings.version),
            game: self.state.clone(),
            max_memory_mb: self.max_mem,
            launcher_version: env!("CARGO_PKG_VERSION").into(),
            game_dir: self.game.root.clone(),
            play_time: self.play_time.clone(),
            menu_key: self.menu_key,
            knives: self.knives.clone(),
            update: self.launcher_update.as_ref().map(|r| (r.version.clone(), r.notes.clone(), self.launcher_update_busy)),
            mod_profiles: super::modprofiles::load(&self.game, &self.settings.version).into_keys().collect(),
            news: self.news.clone(),
        };
        self.emit(Event::Snapshot(Box::new(s)));
    }

    /// A background task. If it panics (the panic itself goes to the log through the panic hook), the player is
    /// told instead of nothing happening.
    fn spawn_task(&self, f: impl std::future::Future<Output = ()> + Send + 'static) {
        self.spawn_or(Internal::Notice(Level::Warning, "背景工作失敗".into(), INTERNAL_ERROR.into()), f);
    }

    /// A background task whose answer the engine waits for: if it panics, `on_panic` is delivered in its place, so
    /// nothing stays "in progress" for ever.
    fn spawn_or(&self, on_panic: Internal, f: impl std::future::Future<Output = ()> + Send + 'static) {
        use futures_util::FutureExt;
        let Some(rt) = &self.rt else { return };
        let itx = self.itx.clone();
        rt.spawn(async move {
            if std::panic::AssertUnwindSafe(f).catch_unwind().await.is_err() {
                let _ = itx.send(on_panic);
            }
        });
    }

    fn id(&mut self) -> u64 {
        self.next_id += 1;
        self.next_id
    }

    // --------------------------------------------------------------------------------------- versions & mods

    fn installed(&self, s: &versions::Supported) -> bool {
        version_installed(&self.game, s)
    }

    fn recompute(&mut self, versions_too: bool) {
        self.menu_key = super::modules_cfg::menu_key(&self.game.root);
        self.knives.installed = super::knives::installed(&self.game.root);
        self.knives.enabled = super::knives::enabled(&self.game.root).unwrap_or(false);
        if versions_too {
            let store = glass::Store::new(self.data.glass(), self.data.cache());
            self.versions = versions::SUPPORTED
                .iter()
                .map(|s| VersionInfo {
                    id: s.mc.to_string(),
                    loader: s.loader,
                    installed: self.installed(s),
                    glass: store.trusted(&self.game, s.glass[0]).is_some(),
                })
                .collect();
        }
        let mc = self.settings.version.clone();
        let Some(sup) = versions::find(&mc) else { return };
        // first use of a version: bring the old launcher's mods over (needs the version not to be in use)
        if !mods::load_state(&self.game, &mc).migrated && !self.busy_with(&mc) {
            let lock_path = self.game.instance_meta(&mc).join("lock");
            if let Ok(Some(_l)) = FileLock::try_acquire(&lock_path) {
                match mods::migrate(&self.game, &mc) {
                    Ok(n) if n > 0 => self.notice(Level::Info, "已帶入舊的模組".into(), format!("從舊啟動器複製了 {n} 個 {mc} 的模組（原檔保留）。")),
                    Ok(_) => {}
                    Err(e) => self.notice(Level::Warning, "無法帶入舊的模組".into(), user_message(&e)),
                }
            }
        }
        let dir = self.game.instance_mods(&mc);
        let mut st = mods::load_state(&self.game, &mc);
        if mods::reconcile(&dir, &mut st) && !self.busy_with(&mc) {
            let _ = mods::save_state(&self.game, &mc, &st);
        }
        let hashes = modlib::Hashes::load(&self.game, &mc);
        let entries = modlib::scan(&self.game, &mc, &st, &mut self.cache, &hashes);
        let updates = modlib::Updates::load(&self.game, &mc);
        self.updates_checked = updates.checked;
        let (list, problems) = modlib::infos(&mc, sup.loader, &st, &entries, &self.idents, &updates);
        self.mods = list;
        self.mod_problems = problems;
        self.modw.undo = st.history.last().map(|t| t.title.clone());
        // jars without a known hash, or hashes Modrinth was not asked about yet: find out in the background
        let now = util::now_secs();
        let unhashed = entries.iter().any(|e| e.sha512.is_none());
        let online = now >= self.net_quiet_until;
        let to_ask = online && !self.idents.to_ask(entries.iter().filter_map(|e| e.sha512.as_deref()), now).is_empty();
        // an update check only when there is something Modrinth knows that the player installed
        let checkable =
            entries.iter().any(|e| !e.record.as_ref().is_some_and(|r| r.source.launcher()) && e.sha512.as_deref().is_some_and(|h| self.idents.of(h).is_some()));
        if unhashed || to_ask {
            self.identify(&mc);
        } else if online && checkable && updates.due(now, self.settings.mod_betas, 6) {
            self.check_updates(&mc, false, false);
        }
    }

    fn busy_with(&self, mc: &str) -> bool {
        self.play.as_ref().is_some_and(|p| p.mc == mc) || self.running.as_ref().is_some_and(|r| r.mc == mc)
    }

    // ----------------------------------------------------------------------------------- mod identity & updates

    /// Hash `mc`'s jars and ask Modrinth what they are (in the background; one run at a time).
    fn identify(&mut self, mc: &str) {
        if self.ident_busy || self.rt.is_none() {
            return;
        }
        self.ident_busy = true;
        let (game, mc, itx, known) = (self.game.clone(), mc.to_string(), self.itx.clone(), self.idents.clone());
        let online = util::now_secs() >= self.net_quiet_until;
        self.spawn_task(async move {
            let (g2, mc2) = (game.clone(), mc.clone());
            let hashes = tokio::task::spawn_blocking(move || {
                let mut h = modlib::Hashes::load(&g2, &mc2);
                if h.fill(&g2.instance_mods(&mc2)) {
                    let _ = h.save(&g2, &mc2);
                }
                h
            })
            .await
            .unwrap_or_default();
            let mut r = IdentResult { hashes, files: Vec::new(), projects: Vec::new(), error: None };
            if online {
                let now = util::now_secs();
                let ask = known.to_ask(r.hashes.files.values().map(|(_, _, h)| h.as_str()), now);
                let cl = net::client();
                let cancel = Cancel::new();
                let mut merged = known.clone();
                if !ask.is_empty() {
                    match modrinth::identify(&cl, &ask, &cancel).await {
                        Ok(map) => {
                            for h in &ask {
                                let id = match map.get(h) {
                                    Some(v) => modlib::Ident {
                                        project: v.project_id.clone(),
                                        version: v.id.clone(),
                                        number: v.version_number.clone(),
                                        date: v.date_published.clone(),
                                        checked: now,
                                    },
                                    None => modlib::Ident { checked: now, ..Default::default() },
                                };
                                merged.files.insert(h.clone(), id.clone());
                                r.files.push((h.clone(), id));
                            }
                        }
                        Err(e) => r.error = Some(format!("{e:#}")),
                    }
                }
                let projects = merged.projects_to_ask(now);
                if r.error.is_none() && !projects.is_empty() {
                    match modrinth::projects(&cl, &projects, &cancel).await {
                        Ok(ps) => {
                            for p in ps {
                                let lite = modlib::ProjectLite {
                                    slug: p.slug,
                                    title: p.title,
                                    icon: p.icon_url,
                                    description: p.description,
                                    client_side: p.client_side,
                                    checked: now,
                                };
                                r.projects.push((p.id, lite));
                            }
                        }
                        Err(e) => r.error = Some(format!("{e:#}")),
                    }
                }
            }
            let _ = itx.send(Internal::Idents(mc, Box::new(r)));
        });
        self.snapshot();
    }

    fn idents_done(&mut self, mc: &str, r: IdentResult) {
        self.ident_busy = false;
        let now = util::now_secs();
        if let Some(e) = &r.error {
            self.log.warn(&format!("mod identification for {mc}: {e}"));
            self.net_quiet_until = now + 600;
        }
        let changed = !r.files.is_empty() || !r.projects.is_empty();
        for (h, id) in r.files {
            self.idents.files.insert(h, id);
        }
        for (p, lite) in r.projects {
            self.idents.projects.insert(p, lite);
        }
        if changed {
            if let Err(e) = self.idents.save(&self.data.cache()) {
                self.log.warn(&format!("cannot save the Modrinth cache: {e}"));
            }
        }
        let _ = r.hashes;
        if mc == self.settings.version {
            self.recompute(false);
        }
        self.snapshot();
    }

    /// Ask Modrinth for newer versions of `mc`'s loaded mods (`force`: even when checked recently).
    fn check_updates(&mut self, mc: &str, force: bool, manual: bool) {
        let Some(sup) = versions::find(mc) else { return };
        if self.update_busy || self.rt.is_none() {
            return;
        }
        let now = util::now_secs();
        let beta = self.settings.mod_betas;
        let old = modlib::Updates::load(&self.game, mc);
        if !force && !old.due(now, beta, 6) {
            return;
        }
        if !manual && now < self.net_quiet_until {
            return;
        }
        let st = mods::load_state(&self.game, mc);
        let hashes = modlib::Hashes::load(&self.game, mc);
        let entries = modlib::scan(&self.game, mc, &st, &mut self.cache, &hashes);
        // the launcher's own files follow the recommended set, not Modrinth's newest
        let player_hashes: Vec<String> = modlib::loaded_hashes(mc, sup.loader, &entries)
            .into_iter()
            .filter(|h| entries.iter().any(|e| e.sha512.as_deref() == Some(h.as_str()) && !e.record.as_ref().is_some_and(|r| r.source.launcher())))
            .collect();
        let installed: Vec<(String, modlib::Ident)> = player_hashes.iter().filter_map(|h| self.idents.of(h).map(|i| (h.clone(), i.clone()))).collect();
        self.update_busy = true;
        let (itx, mc, loader) = (self.itx.clone(), mc.to_string(), sup.loader);
        self.spawn_task(async move {
            let r = async {
                let cl = net::client();
                let cancel = Cancel::new();
                let loaders = modrinth::loaders(modrinth::Kind::Mod, loader);
                let hashes: Vec<String> = installed.iter().map(|(h, _)| h.clone()).collect();
                let latest = if hashes.is_empty() { Default::default() } else { modrinth::latest(&cl, &hashes, &mc, &loaders, &cancel).await? };
                let mut items = std::collections::BTreeMap::new();
                for (h, cur) in &installed {
                    let Some(mut cand) = latest.get(h).cloned() else { continue };
                    if !beta && !cand.is_release() {
                        // the newest is a beta: the newest release instead
                        let vs = modrinth::project_versions(&cl, &cur.project, &mc, &loaders, &cancel).await?;
                        match modrinth::pick(&vs, modrinth::Kind::Mod, false).filter(|v| v.is_release()) {
                            Some(v) => cand = v.clone(),
                            None => continue,
                        }
                    }
                    if cand.id == cur.version || cand.file(modrinth::Kind::Mod).is_none() {
                        continue;
                    }
                    if super::modcheck::is_newer(&cand.version_number, &cand.date_published, &cur.number, &cur.date, &mc) {
                        items.insert(
                            h.clone(),
                            modlib::Update {
                                project: cand.project_id.clone(),
                                version_id: cand.id.clone(),
                                number: cand.version_number.clone(),
                                date: cand.date_published.clone(),
                                kind: cand.version_type.clone(),
                            },
                        );
                    }
                }
                anyhow::Ok(modlib::Updates { checked: util::now_secs(), beta, items })
            }
            .await
            .map_err(|e| format!("{e:#}"));
            let _ = itx.send(Internal::Updates(mc, r, manual));
        });
        self.snapshot();
    }

    fn updates_done(&mut self, mc: &str, r: Result<modlib::Updates, String>, manual: bool) {
        self.update_busy = false;
        match r {
            Ok(u) => {
                let n = u.items.len();
                if let Err(e) = u.save(&self.game, mc) {
                    self.log.warn(&format!("cannot save the update check: {e}"));
                }
                self.log.info(&format!("update check {mc}: {n} newer"));
                if manual && n == 0 {
                    self.notice(Level::Info, "模組都是最新的".into(), format!("{mc} 的模組沒有可以更新的版本。"));
                }
            }
            Err(e) => {
                self.log.warn(&format!("update check {mc}: {e}"));
                self.net_quiet_until = util::now_secs() + 600;
                if manual {
                    self.notice(Level::Warning, "無法檢查更新".into(), format!("連不上 Modrinth：{}", super::redact::redact(&e)));
                }
            }
        }
        if mc == self.settings.version {
            self.recompute(false);
        }
        self.snapshot();
    }

    // ---------------------------------------------------------------------------------------------- commands

    fn command(&mut self, c: Command) {
        match c {
            Command::Refresh => {
                if self.data.accounts().exists() {
                    let (accounts, err) = accounts::Store::load(&self.data.accounts());
                    if err.is_none() {
                        self.accounts = accounts;
                    }
                }
                self.recompute(true);
                self.snapshot();
            }
            Command::Play => {
                self.modw.join = None;
                self.modw.world = None;
                self.modw.invite = false;
                self.play();
            }
            Command::JoinServer(addr) => {
                self.modw.join = Some(addr);
                self.modw.world = None;
                self.modw.invite = false;
                self.play();
            }
            Command::JoinFriend(addr) => {
                let itx = self.itx.clone();
                let _ = std::thread::Builder::new().name("friend ping".into()).spawn(move || {
                    let v = super::mcping::version(&addr, std::time::Duration::from_secs(3)).map(|(name, _)| name);
                    let _ = itx.send(Internal::FriendVersion(addr, v));
                });
            }
            Command::HostWorld(folder) => {
                self.modw.world = Some(folder);
                self.modw.join = None;
                self.modw.invite = true;
                self.play();
            }
            Command::Connect => {
                if !self.lan_started {
                    self.lan_started = true;
                    let itx = self.itx.clone();
                    if let Err(e) = super::lan::spawn(move |list| {
                        let _ = itx.send(Internal::Lan(list));
                    }) {
                        self.log.warn(&format!("LAN listener: {e}"));
                    }
                }
                self.emit(Event::ConnectMods(self.connect_mods()));
            }
            Command::FullscreenAnswer { exclusive, never_again } => {
                let mc = self.settings.version.clone();
                if exclusive {
                    if let Err(e) = super::perf_check::make_exclusive(&self.game.instance(&mc).join("options.txt")) {
                        self.notice(Level::Warning, "沒有改成獨佔全螢幕".into(), e.to_string());
                    }
                }
                if never_again {
                    self.settings.fullscreen_check = false;
                    self.save_settings();
                }
                self.modw.skip_perf = true;
                self.play();
            }
            Command::PlayWorld(folder) => {
                self.modw.world = Some(folder);
                self.modw.join = None;
                self.modw.invite = false;
                self.play();
            }
            Command::MoveSettings { from, to } => {
                let busy: Vec<String> = self.play.iter().map(|p| p.mc.clone()).chain(self.running.iter().map(|r| r.mc.clone())).collect();
                let mut done = Vec::new();
                let mut problems = Vec::new();
                for mc in to.iter().filter(|m| **m != from && versions::is_supported(m)) {
                    if busy.contains(mc) {
                        problems.push(format!("{mc} 正在使用中"));
                        continue;
                    }
                    match super::options::move_settings(&self.game, &from, mc) {
                        Ok(n) => done.push(format!("{mc}（{n} 項）")),
                        Err(e) => problems.push(format!("{mc}：{}", user_message(&e))),
                    }
                }
                if !done.is_empty() {
                    self.notice(Level::Info, format!("已搬移 {from} 的遊戲設定"), format!("套用到 {}。原本的設定留在 options.txt.bak。", done.join("、")));
                }
                if !problems.is_empty() {
                    self.notice(Level::Warning, "有些版本沒有搬移".into(), problems.join("\n"));
                }
            }
            Command::SetMenuKey(code) => {
                let r = super::modules_cfg::set_menu_key(&self.game.root, code);
                self.menu_key = super::modules_cfg::menu_key(&self.game.root);
                match r {
                    Ok(()) => self.notice(
                        Level::Info,
                        "選單按鍵".into(),
                        format!("遊戲裡按 {} 打開 S1mp1e 選單（下次進遊戲生效）。", super::modules_cfg::label(code)),
                    ),
                    Err(e) => self.notice(Level::Warning, "無法設定選單按鍵".into(), user_message(&e)),
                }
                self.snapshot();
            }
            Command::InstallVersion => {
                self.modw.install_only = true;
                self.modw.join = None;
                self.play();
            }
            Command::PlayAnyway => {
                self.modw.skip_check = true;
                self.play();
            }
            c @ Command::FixAndPlay(_) => self.mod_command(c),
            c @ (Command::GameContent
            | Command::PingServers
            | Command::BackupWorld(_)
            | Command::RestoreWorld(_)
            | Command::KnivesCheck
            | Command::KnivesInstall
            | Command::KnivesEnable(_)
            | Command::CheckUpdate { .. }
            | Command::InstallUpdate
            | Command::AccountLook(_)
            | Command::SetSkin { .. }
            | Command::SetCape { .. }
            | Command::ConvertWorld { .. }) => self.game_command(c),
            Command::Cancel => {
                if let Some(p) = &self.play {
                    p.cancel.cancel();
                }
            }
            Command::StopGame => {
                if let Some(r) = &self.running {
                    self.log.info(&format!("stop requested for {}", r.mc));
                    r.game.stop();
                } else if let Some(p) = &self.play {
                    p.cancel.cancel();
                }
            }
            Command::LoginMicrosoft => self.login(),
            Command::CancelLogin => {
                if let Some((_, c)) = self.login.take() {
                    c.cancel();
                }
            }
            Command::AddOffline(name) => match self.accounts.add_offline(name.trim()) {
                Ok(_) => {
                    self.save_accounts();
                    self.snapshot();
                }
                Err(msg) => self.notice(Level::Warning, "離線名稱無效".into(), msg),
            },
            Command::SelectAccount(id) => {
                if self.accounts.select(&id) {
                    self.save_accounts();
                }
                self.snapshot();
            }
            Command::RemoveAccount(id) => {
                if self.accounts.remove(&id) {
                    self.save_accounts();
                }
                self.snapshot();
            }
            Command::SetSettings(s) => self.set_settings(s),
            Command::SetModEnabled { file, enabled } => self.set_mod_enabled(&file, enabled),
            Command::CheckModUpdates { force } => {
                let mc = self.settings.version.clone();
                self.check_updates(&mc, force, true);
            }
            c @ (Command::SearchMods(_)
            | Command::ProjectDetails(_)
            | Command::InstallProject { .. }
            | Command::UpdateMods { .. }
            | Command::DeleteMods { .. }
            | Command::LockMod { .. }
            | Command::RollbackMod(_)
            | Command::UndoMods
            | Command::SetAllMods(_)
            | Command::SaveModProfile(_)
            | Command::ApplyModProfile(_)
            | Command::DeleteModProfile(_)
            | Command::DedupeMods
            | Command::ConfirmPlan(_)
            | Command::DiscardPlan(_)
            | Command::ExportMods { .. }
            | Command::ImportFiles(_)
            | Command::CopyModsFrom(_)
            | Command::ShareCode
            | Command::ApplyShareCode(_)
            | Command::InstallEverywhere { .. }
            | Command::ApplySharedSettings(_)
            | Command::Icon(_)
            | Command::Translate(_)) => self.mod_command(c),
            Command::Open(place) => self.open(place),
            Command::Note(line) => self.log.info(&line),
        }
    }

    fn save_accounts(&mut self) {
        if let Err(e) = self.accounts.save() {
            self.notice(Level::Error, "無法儲存帳號".into(), user_message(&e));
        }
    }

    fn set_settings(&mut self, mut s: Settings) {
        let mut notes = Vec::new();
        if s.game_dir != self.settings.game_dir && (self.play.is_some() || self.running.is_some()) {
            notes.push("遊戲正在準備或執行中，不能更換遊戲資料夾".to_string());
            s.game_dir = self.settings.game_dir.clone();
        }
        // a new game folder must take files: write and remove a probe first
        if s.game_dir != self.settings.game_dir {
            if let Some(d) = &s.game_dir {
                let probe = d.join(format!(".s1mp1e-write-test-{}", std::process::id()));
                let ok = std::fs::create_dir_all(d).and_then(|_| std::fs::write(&probe, b"ok")).and_then(|_| std::fs::remove_file(&probe));
                if let Err(e) = ok {
                    notes.push(format!("無法寫入 {}（{e}），沒有更換遊戲資料夾", d.display()));
                    s.game_dir = self.settings.game_dir.clone();
                }
            }
        }
        if let Err(e) = launch::user_jvm_args(&s.jvm_args) {
            notes.push(format!("JVM 參數沒有套用：{e}"));
            s.jvm_args = self.settings.jvm_args.clone();
        }
        notes.extend(settings::sanitize(&mut s, self.max_mem, versions::is_supported));
        if let JavaChoice::Custom(p) = &s.java {
            if s.java != self.settings.java && !p.is_file() {
                notes.push(format!("找不到 {}，啟動時會改用內建的 Java", p.display()));
            }
        }
        let dir_changed = s.game_dir != self.settings.game_dir;
        let ver_changed = s.version != self.settings.version;
        self.settings = s;
        self.save_settings();
        if dir_changed {
            self.game = Game::new(game_root(&self.settings, &self.game_override));
        }
        if dir_changed || ver_changed {
            self.recompute(dir_changed);
        }
        if !notes.is_empty() {
            self.notice(Level::Warning, "設定".into(), notes.join("\n"));
        }
        self.snapshot();
    }

    fn set_mod_enabled(&mut self, file: &str, enabled: bool) {
        let mc = self.settings.version.clone();
        let Some(sup) = versions::find(&mc) else { return };
        if self.busy_with(&mc) {
            self.notice(Level::Warning, "現在不能變更模組".into(), format!("{mc} 正在準備或執行中，請在遊戲結束後再開關模組。"));
            return;
        }
        let lock_path = self.game.instance_meta(&mc).join("lock");
        let mut held = match FileLock::try_acquire(&lock_path) {
            Ok(Some(l)) => l,
            Ok(None) => {
                self.notice(Level::Warning, "現在不能變更模組".into(), format!("另一個 S1mp1e 正在使用 {mc}。"));
                return;
            }
            Err(e) => {
                self.notice(Level::Error, "無法變更模組".into(), e.to_string());
                return;
            }
        };
        if held.info().and_then(|i| i.game_pid).is_some_and(lock::java_alive) {
            self.notice(Level::Warning, "現在不能變更模組".into(), format!("{mc} 的遊戲還在執行中。"));
            return;
        }
        match mods::set_enabled(&self.game, &mc, sup.loader, file, enabled) {
            Ok(new) => self.log.info(&format!("{mc}: {file} → {new}")),
            Err(msg) => self.notice(Level::Warning, "無法變更模組".into(), msg),
        }
        drop(held);
        self.recompute(false);
        self.snapshot();
    }

    fn open(&mut self, place: Place) {
        let mc = self.settings.version.clone();
        let r = match place {
            Place::GameDir => std::fs::create_dir_all(&self.game.root).map_err(anyhow::Error::from).and_then(|_| shell::open(&self.game.root)),
            Place::ModsDir => {
                let d = self.game.instance_mods(&mc);
                std::fs::create_dir_all(&d).map_err(anyhow::Error::from).and_then(|_| shell::open(&d))
            }
            Place::LatestLog => {
                let src = self.game.instance(&mc).join("logs").join("latest.log");
                self.open_redacted(&src, &format!("{mc}-latest.log"))
            }
            Place::Report(p) => {
                let ok = p.is_file()
                    && p.extension().is_some_and(|x| x.eq_ignore_ascii_case("txt") || x.eq_ignore_ascii_case("log"))
                    && match (p.canonicalize(), self.game.root.canonicalize()) {
                        (Ok(a), Ok(b)) => a.starts_with(b),
                        _ => false,
                    };
                if ok {
                    let name = p.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_else(|| "report".into());
                    self.open_redacted(&p, &name)
                } else {
                    Err(anyhow::anyhow!("只能開啟遊戲資料夾裡的報告檔"))
                }
            }
            // a screenshot: only PNGs inside the game folder
            Place::Picture(p) => {
                let ok = p.extension().is_some_and(|x| x.eq_ignore_ascii_case("png")) && self.may_reveal(&p);
                if ok {
                    shell::open(&p)
                } else {
                    Err(anyhow::anyhow!("只能開啟遊戲資料夾裡的截圖"))
                }
            }
            Place::Notices => match std::env::current_exe().ok().and_then(|e| e.parent().map(|d| d.join("THIRD-PARTY-NOTICES.txt"))) {
                Some(p) if p.is_file() => shell::open(&p),
                _ => Err(anyhow::anyhow!("找不到授權檔（THIRD-PARTY-NOTICES.txt 會和安裝版一起安裝）")),
            },
            // selected in Explorer, never opened (a jar would run)
            Place::Reveal(p) => {
                if self.may_reveal(&p) {
                    shell::reveal(&p)
                } else {
                    Err(anyhow::anyhow!("只能顯示遊戲資料夾裡或啟動器匯出的檔案"))
                }
            }
        };
        if let Err(e) = r {
            self.notice(Level::Warning, "無法開啟".into(), user_message(&e));
        }
    }

    /// A redacted copy under `<data>\redacted\`, opened with the shell; the original is never opened.
    fn open_redacted(&self, src: &Path, name: &str) -> anyhow::Result<()> {
        let bytes = std::fs::read(src).map_err(|e| anyhow::anyhow!("找不到 {}（{e}）", src.display()))?;
        let red = self.log.redactor().redact_bytes_preserving(&bytes);
        let dir = self.data.redacted();
        std::fs::create_dir_all(&dir)?;
        let mut old: Vec<(std::time::SystemTime, PathBuf)> =
            std::fs::read_dir(&dir)?.flatten().filter_map(|e| Some((e.metadata().ok()?.modified().ok()?, e.path()))).collect();
        old.sort();
        while old.len() >= 20 {
            let (_, p) = old.remove(0);
            let _ = std::fs::remove_file(p);
        }
        let safe: String = name.chars().map(|c| if c.is_ascii_alphanumeric() || "._-".contains(c) { c } else { '_' }).collect();
        let dest = dir.join(format!("{}-{safe}.txt", util::now_secs()));
        util::write_atomic(&dest, &red)?;
        shell::open(&dest)
    }

    // ------------------------------------------------------------------------------------------------- login

    fn login(&mut self) {
        if let Some((_, c)) = self.login.take() {
            c.cancel();
        }
        let id = self.id();
        let cancel = Cancel::new();
        self.login = Some((id, cancel.clone()));
        let itx = self.itx.clone();
        self.spawn_or(Internal::LoginFailed(id, Some(INTERNAL_ERROR.into())), async move {
            let cl = net::client();
            let code_tx = itx.clone();
            let r = auth::sign_in(&cl, &cancel, move |dc| {
                let _ = code_tx.send(Internal::LoginCode(id, dc.user_code.clone(), dc.verification_uri.clone(), dc.expires_in));
            })
            .await;
            let _ = itx.send(match r {
                Ok(s) => Internal::LoginDone(id, Box::new(s)),
                Err(AuthError::Cancelled) => Internal::LoginFailed(id, None),
                Err(e) => Internal::LoginFailed(id, Some(e.message())),
            });
        });
    }

    fn login_done(&mut self, id: u64, s: auth::Session) {
        if !self.login.as_ref().is_some_and(|(i, _)| *i == id) {
            return;
        }
        self.login = None;
        self.log.add_secret(&s.refresh_token);
        self.log.add_secret(&s.mc_token);
        let name = s.name.clone();
        self.accounts.upsert(
            Stored {
                id: s.uuid.clone(),
                name: s.name,
                kind: Kind::Microsoft,
                uuid: s.uuid,
                refresh_token: s.refresh_token,
                mc_token: s.mc_token,
                mc_expires_at: s.mc_expires_at,
                client_id: auth::CLIENT_ID.into(),
                needs_login: false,
            },
            true,
        );
        self.save_accounts();
        self.log.info(&format!("signed in as {name}"));
        self.emit(Event::Login(LoginEvent::Done { name }));
        self.snapshot();
    }

    // -------------------------------------------------------------------------------------------------- play

    fn play(&mut self) {
        if self.play.is_some() || self.running.is_some() {
            self.notice(Level::Info, "遊戲已在進行中".into(), "請等目前的遊戲結束，或先停止它。".into());
            return;
        }
        let mc = self.settings.version.clone();
        let install_only = std::mem::take(&mut self.modw.install_only);
        // borderless fullscreen costs frames: ask once per launch (the answer comes back as FullscreenAnswer)
        let answered = std::mem::take(&mut self.modw.skip_perf);
        if !install_only && !answered && self.settings.fullscreen_check {
            let opts = self.game.instance(&mc).join("options.txt");
            if std::fs::read(&opts).is_ok_and(|b| super::perf_check::borderless(&b)) {
                self.emit(Event::Ask(Box::new(Ask {
                    title: "無邊框全螢幕會降低 FPS".into(),
                    body: format!("{mc} 設定成無邊框全螢幕，Windows 的畫面合成會加在每一幀上。改成獨佔全螢幕通常更順。"),
                    ok: "改成獨佔全螢幕".into(),
                    destructive: false,
                    then: Command::FullscreenAnswer { exclusive: true, never_again: false },
                    cancel: Some(Command::FullscreenAnswer { exclusive: false, never_again: false }),
                    alt: Some(("不再提醒".into(), Command::FullscreenAnswer { exclusive: false, never_again: true })),
                })));
                return;
            }
        }
        let account = self.accounts.active().cloned();
        if account.is_none() && !install_only {
            self.notice(Level::Warning, "還沒有帳號".into(), "請先登入 Microsoft 帳號，或新增一個離線帳號。".into());
            return;
        }
        let lock_path = self.game.instance_meta(&mc).join("lock");
        let mut lock = match FileLock::try_acquire(&lock_path) {
            Ok(Some(l)) => l,
            Ok(None) => {
                self.notice(Level::Warning, "這個版本正在使用中".into(), format!("另一個 S1mp1e 正在準備或執行 {mc}。"));
                return;
            }
            Err(e) => {
                self.notice(Level::Error, "無法開始遊戲".into(), format!("無法建立 {}：{e}", lock_path.display()));
                return;
            }
        };
        if lock.info().and_then(|i| i.game_pid).is_some_and(lock::java_alive) {
            self.notice(Level::Warning, "遊戲還在執行".into(), format!("{mc} 的遊戲還開著（由之前的啟動器開啟）。"));
            return;
        }
        let me = std::process::id();
        if let Err(e) = lock.write_info(&LockInfo { launcher_pid: me, game_pid: None, mc: mc.clone(), since: util::now_secs() }) {
            self.log.warn(&format!("lock info not written: {e}"));
        }
        let id = self.id();
        let cancel = Cancel::new();
        let rep_tx = self.itx.clone();
        let ctx = install::Ctx {
            game: self.game.clone(),
            data: self.data.clone(),
            cl: net::client(),
            cancel: cancel.clone(),
            log: self.log.clone(),
            rep: install::Reporter::new(move |s, d, t| {
                let _ = rep_tx.send(Internal::Progress(s, d, t));
            }),
        };
        let perf_disabled = perf::load(&self.data.perf_state()).disabled.contains_key(&mc);
        let skip_mod_check = std::mem::take(&mut self.modw.skip_check);
        let req = play::Request {
            mc: mc.clone(),
            settings: self.settings.clone(),
            account,
            perf_disabled,
            skip_mod_check,
            join: self.modw.join.clone(),
            install_only,
            world: self.modw.world.clone(),
            invite: self.modw.invite && self.modw.world.is_some(),
        };
        let ntx = self.itx.clone();
        let notify: play::Notify = Arc::new(move |l, t, d| {
            let _ = ntx.send(Internal::Notice(l, t, d));
        });
        let store = glass::Store::new(self.data.glass(), self.data.cache());
        let done_tx = self.itx.clone();
        let log = self.log.clone();
        self.log.info(&format!("play {mc}"));
        self.spawn_or(Internal::Prepared(id, Err(INTERNAL_ERROR.into()), false), async move {
            let r = play::prepare(ctx, store, req, notify).await;
            let cancelled = r.as_ref().err().is_some_and(net::is_cancelled);
            if let Err(e) = &r {
                if !cancelled {
                    log.error(&format!("prepare failed: {e:#}"));
                }
            }
            if let Some(mp) = r.as_ref().err().and_then(|e| e.downcast_ref::<play::ModProblems>()) {
                let _ = done_tx.send(Internal::Mod(ModMsg::Problems(id, mp.0.clone())));
                return;
            }
            if r.as_ref().err().is_some_and(|e| e.downcast_ref::<play::InstalledOnly>().is_some()) {
                let _ = done_tx.send(Internal::Installed(id));
                return;
            }
            let _ = done_tx.send(Internal::Prepared(id, r.map(Box::new).map_err(|e| user_message(&e)), cancelled));
        });
        self.play = Some(PlayJob { id, cancel, mc, lock });
        self.state = GameState::Preparing { stage: Stage::Metadata, done: 0, total: 0 };
        self.snapshot();
    }

    fn prepared(&mut self, id: u64, r: Result<Box<play::Prepared>, String>, cancelled: bool) {
        if !self.play.as_ref().is_some_and(|p| p.id == id) {
            return;
        }
        let Some(job) = self.play.take() else { return };
        let prep = match r {
            Ok(p) => p,
            Err(msg) => {
                self.state = GameState::Idle;
                if cancelled {
                    self.notice(Level::Info, "已取消".into(), "已停止準備遊戲。".into());
                } else {
                    self.notice(Level::Error, "無法開始遊戲".into(), msg);
                }
                self.recompute(true);
                self.snapshot();
                return;
            }
        };
        let mut prep = *prep;
        if job.cancel.is_cancelled() {
            self.state = GameState::Idle;
            self.notice(Level::Info, "已取消".into(), "已停止準備遊戲。".into());
            self.snapshot();
            return;
        }
        for s in &prep.secrets {
            self.log.add_secret(s);
        }
        match prep.account.take() {
            Some(play::AccountUpdate::Refreshed { id, session }) => {
                self.log.add_secret(&session.refresh_token);
                self.log.add_secret(&session.mc_token);
                self.accounts.update(&id, |a| {
                    a.name = session.name.clone();
                    a.refresh_token = session.refresh_token.clone();
                    a.mc_token = session.mc_token.clone();
                    a.mc_expires_at = session.mc_expires_at;
                    a.needs_login = false;
                });
                self.save_accounts();
            }
            Some(play::AccountUpdate::NeedsLogin { id }) => {
                self.accounts.update(&id, |a| a.needs_login = true);
                self.save_accounts();
            }
            None => {}
        }
        let run_id = self.id();
        let mc = job.mc.clone();
        let log = RotatingLog::fresh(self.data.logs().join("game.log"), 32 << 20, 4);
        let mut redactor = self.log.redactor();
        for s in &prep.secrets {
            redactor.add_secret(s);
        }
        let itx = self.itx.clone();
        let mut lock = job.lock;
        let mut prep = prep;
        let stx = self.itx.clone();
        prep.start.scene = Some(game::SceneFn(Arc::new(move |s| {
            let _ = stx.send(Internal::Scene(run_id, s));
        })));
        let joining = self.modw.join.clone();
        match game::spawn(prep.start, log, redactor, move |exit| {
            let _ = itx.send(Internal::Exited(run_id, exit));
        }) {
            Ok(running) => {
                let _ = lock.write_info(&LockInfo { launcher_pid: std::process::id(), game_pid: Some(running.pid), mc: mc.clone(), since: util::now_secs() });
                self.log.info(&format!("{mc} started (pid {})", running.pid));
                self.modw.join = None;
                self.modw.invite = false;
                let into_world = self.modw.world.take().is_some();
                // once the game is up: on battery, other programs on the GPU
                let (ntx, game_pid) = (self.itx.clone(), running.pid);
                let _ = std::thread::Builder::new().name("perf-notes".into()).spawn(move || {
                    std::thread::sleep(std::time::Duration::from_secs(8));
                    for n in super::perf_check::notes(game_pid) {
                        let _ = ntx.send(Internal::Notice(Level::Info, "效能提醒".into(), n));
                    }
                });
                let loader = versions::find(&mc).map(|v| v.loader.name().to_string()).unwrap_or_default();
                self.discord_game = Some((format!("Minecraft {mc} · {loader}"), util::now_secs()));
                let first = joining.as_deref().and_then(|a| self.server_name(a)).map(|n| format!("多人遊戲 · {n}"));
                let first = first.or_else(|| into_world.then(|| "單人遊戲".to_string()));
                self.discord_state(Some(first.unwrap_or_else(|| "啟動中…".into())));
                self.running = Some(RunJob {
                    id: run_id,
                    game: running,
                    mc: mc.clone(),
                    lock: Some(lock),
                    graphics_written: prep.graphics_written,
                    perf: prep.perf_flags,
                    secrets: prep.secrets,
                });
                self.state = GameState::Running { version: mc };
            }
            Err(e) => {
                self.state = GameState::Exited { outcome: Outcome::JvmFailed, summary: format!("Java 無法啟動：{}", user_message(&e)), report: None };
            }
        }
        self.recompute(true);
        self.snapshot();
    }

    fn exited(&mut self, id: u64, exit: game::Exit) {
        if !self.running.as_ref().is_some_and(|r| r.id == id) {
            return;
        }
        let Some(run) = self.running.take() else { return };
        self.discord_game = None;
        self.discord_state(None);
        self.log.info(&format!(
            "{} exited: {:?} code {:?} after {} s (window seen: {})",
            exit.mc,
            exit.outcome,
            exit.code,
            exit.ran.as_secs(),
            exit.window_seen
        ));
        if let Some(mut l) = run.lock {
            let _ = l.write_info(&LockInfo { launcher_pid: std::process::id(), game_pid: None, mc: run.mc.clone(), since: util::now_secs() });
        }
        // evidence files carry the token on their command line, and 1.8.9 prints the session: redact in place
        let mut redactor = self.log.redactor();
        for s in &run.secrets {
            redactor.add_secret(s);
        }
        let inst = self.game.instance(&run.mc);
        let mut files: Vec<PathBuf> = exit.hs_err.clone();
        files.push(inst.join("logs").join("latest.log"));
        files.push(inst.join("logs").join("debug.log"));
        for f in files {
            if let Ok(bytes) = std::fs::read(&f) {
                let red = redactor.redact_bytes_preserving(&bytes);
                if red != bytes {
                    if let Err(e) = util::write_atomic(&f, &red) {
                        self.log.warn(&format!("could not redact {}: {e}", f.display()));
                    }
                }
            }
        }
        // the player switched the graphics API in game: the launcher follows
        if let Some(written) = &run.graphics_written {
            if let Some(g) = launch::graphics_after(&inst, written) {
                if g != self.settings.graphics {
                    self.settings.graphics = g;
                    self.save_settings();
                }
            }
        }
        // the performance pack goes off only when the crash evidence names it
        if run.perf && matches!(exit.outcome, Outcome::Crashed | Outcome::NativeCrash) {
            let text = exit.report.as_ref().and_then(|p| std::fs::read(p).ok()).map(|b| String::from_utf8_lossy(&b).into_owned()).unwrap_or_default();
            if perf::blames_pack(&text) {
                let mut st = perf::load(&self.data.perf_state());
                st.disabled.insert(run.mc.clone(), format!("{} 的崩潰報告指向 ZGC", run.mc));
                let _ = perf::save(&self.data.perf_state(), &st);
                self.notice(Level::Warning, "效能設定已暫停".into(), format!("{} 的崩潰和 ZGC 有關，下次啟動不再加入 ZGC。", run.mc));
            }
        }
        // time played: from the window appearing to the end, in the file the old launcher shares
        if let Some(path) = playtime::path() {
            match playtime::add(&path, &run.mc, exit.played.as_secs(), util::now_secs()) {
                Ok(Some(t)) => self.play_time = t,
                Ok(None) => {}
                Err(e) => self.log.warn(&format!("could not save the play time: {e}")),
            }
        }
        let mut summary = exit.summary.clone();
        if matches!(exit.outcome, Outcome::Crashed | Outcome::NativeCrash | Outcome::OutOfMemory) {
            if let Some(driver) = self.crash_doctor(&run.mc, &exit) {
                summary = format!("{summary} 崩潰發生在 {driver} 顯示卡驅動程式裡，請更新驅動程式。");
            }
        }
        self.state = GameState::Exited { outcome: exit.outcome, summary, report: exit.report };
        self.recompute(true);
        self.snapshot();
    }

    /// The name servers.dat gives a server address (as typed or as the log names it), if the player has it.
    fn server_name(&mut self, addr: &str) -> Option<String> {
        if self.servers.is_empty() {
            self.servers = super::servers::list(&self.game.root);
        }
        let want = addr.trim().to_ascii_lowercase();
        let bare = want.strip_suffix(":25565").unwrap_or(&want).to_string();
        self.servers
            .iter()
            .find(|s| {
                let a = s.addr.trim().to_ascii_lowercase();
                a == want || a == bare || a.strip_suffix(":25565") == Some(bare.as_str())
            })
            .map(|s| s.name.clone())
    }

    /// Show the running game on Discord with `state` (None: show nothing).
    fn discord_state(&mut self, state: Option<String>) {
        use super::discord::{Presence, Show};
        let show = match (&self.discord_game, state) {
            (Some((details, since)), Some(state)) if self.settings.discord => Show::Playing { details: details.clone(), state, since: *since },
            _ => Show::Nothing,
        };
        if show == Show::Nothing && self.discord.is_none() {
            return;
        }
        self.discord.get_or_insert_with(Presence::start).show(show);
    }

    /// The crash doctor: read what the crash left (report, hs_err, the end of the game's output), and offer the fix
    /// that fits — turn the suspect mod off or take it back a version, turn the liquid glass off, give the game more
    /// memory. Returns the graphics driver a native crash happened in (no fix to offer, the summary names it).
    fn crash_doctor(&mut self, mc: &str, exit: &game::Exit) -> Option<&'static str> {
        let mut text = String::new();
        for p in exit.report.iter().chain(exit.hs_err.iter()) {
            if let Ok(b) = std::fs::read(p) {
                text.push_str(&String::from_utf8_lossy(&b[..b.len().min(4 << 20)]));
                text.push('\n');
            }
        }
        if let Ok(b) = std::fs::read(self.data.logs().join("game.log")) {
            text.push_str(&String::from_utf8_lossy(&b[b.len().saturating_sub(256 << 10)..]));
        }
        let d = crash::diagnose(&text);
        self.log.info(&format!("crash doctor for {mc}: suspects {:?}, driver {:?}, glass {}, oom {}", d.suspects, d.driver, d.glass, d.oom));
        // the suspects among this version's own mods (the loaded, optional ones)
        let mods: Vec<ModInfo> = if self.settings.version == mc { self.mods.clone() } else { Vec::new() };
        let suspect = d.suspects.iter().find_map(|id| {
            mods.iter().find(|m| m.enabled && !m.required && m.source != ModSource::Glass && m.id.as_deref().is_some_and(|i| i.eq_ignore_ascii_case(id)))
        });
        let ask = if let Some(m) = suspect {
            let back = m.rollback.clone().map(|v| (format!("退回 {v}"), Command::RollbackMod(m.file.clone())));
            Some(Ask {
                title: "遊戲當掉了".into(),
                body: format!("崩潰報告指向「{}」。先停用它再試一次{}。", m.name, if back.is_some() { "，或退回它的上一個版本" } else { "" }),
                ok: format!("停用「{}」", m.name),
                destructive: false,
                then: Command::SetModEnabled { file: m.file.clone(), enabled: false },
                cancel: None,
                alt: back,
            })
        } else if d.glass && self.settings.glass {
            let mut s = self.settings.clone();
            s.glass = false;
            Some(Ask {
                title: "遊戲當掉了".into(),
                body: "崩潰發生在 S1mp1e 模組裡。可以先關閉液態玻璃再玩（設定裡隨時能打開）。".into(),
                ok: "關閉液態玻璃".into(),
                destructive: false,
                then: Command::SetSettings(s),
                cancel: None,
                alt: None,
            })
        } else if (d.oom || exit.outcome == Outcome::OutOfMemory) && self.settings.memory_mb + 1024 <= self.max_mem {
            let mut s = self.settings.clone();
            s.memory_mb = (s.memory_mb + 2048).min(self.max_mem) / 512 * 512;
            Some(Ask {
                title: "記憶體不足".into(),
                body: format!("遊戲用完了分配的 {} GB 記憶體。", self.settings.memory_mb as f32 / 1024.0),
                ok: format!("提高到 {} GB", s.memory_mb as f32 / 1024.0),
                destructive: false,
                then: Command::SetSettings(s),
                cancel: None,
                alt: None,
            })
        } else {
            None
        };
        if let Some(a) = ask {
            self.emit(Event::Ask(Box::new(a)));
        }
        if exit.outcome == Outcome::NativeCrash {
            d.driver
        } else {
            None
        }
    }

    /// A game an earlier launcher session started is still running: show it and watch it.
    fn adopt_running_game(&mut self) {
        for s in versions::SUPPORTED {
            let path = self.game.instance_meta(s.mc).join("lock");
            if !path.is_file() {
                continue;
            }
            let Ok(Some(mut l)) = FileLock::try_acquire(&path) else { continue };
            let Some(info) = l.info() else { continue };
            let Some(pid) = info.game_pid.filter(|p| lock::java_alive(*p)) else { continue };
            let run_id = self.id();
            let itx = self.itx.clone();
            let since = std::time::UNIX_EPOCH + std::time::Duration::from_secs(info.since);
            let Some(running) = game::watch(pid, s.mc.to_string(), self.game.instance(s.mc), since, move |exit| {
                let _ = itx.send(Internal::Exited(run_id, exit));
            }) else {
                continue;
            };
            let _ = l.write_info(&LockInfo { launcher_pid: std::process::id(), ..info });
            self.log.info(&format!("{} is still running (pid {pid}); watching it", s.mc));
            self.running =
                Some(RunJob { id: run_id, game: running, mc: s.mc.to_string(), lock: Some(l), graphics_written: None, perf: false, secrets: Vec::new() });
            self.state = GameState::Running { version: s.mc.to_string() };
            return;
        }
    }
}

/// A supported version can start without downloading: the game version, its loader profile and its Java runtime are
/// all there. The old launcher's installs count too (the first launch here verifies them).
pub(crate) fn version_installed(g: &Game, s: &versions::Supported) -> bool {
    if !install::installed(g, s.mc, true) {
        return false;
    }
    let loader_ok = match s.loader {
        Loader::Fabric => install::installed_fabric(g, s.mc).iter().any(|(_, id)| install::installed(g, id, false)),
        Loader::Ornithe => install::installed(g, &install::ornithe_profile_id(), false),
        Loader::Forge => install::installed_forge(g, s.mc).is_some_and(|id| install::installed(g, &id, false)),
    };
    let component = if s.loader == Loader::Ornithe {
        Some("java-runtime-epsilon".to_string())
    } else {
        super::profile::read_json(g, s.mc).ok().map(|v| v.java_version.map(|j| j.component).unwrap_or_else(|| "jre-legacy".into()))
    };
    loader_ok && component.is_some_and(|c| install::runtime_ready(g, &c))
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Read only, on this PC's real game folder: which supported versions the list shows as installed.
    #[test]
    #[ignore]
    fn real_game_versions_installed() {
        let g = Game::new(paths::default_game_dir());
        let mut missing = Vec::new();
        for s in versions::SUPPORTED {
            let ok = version_installed(&g, s);
            println!("{:8} {:?} installed={ok}", s.mc, s.loader);
            if !ok {
                missing.push(s.mc);
            }
        }
        println!("not installed: {missing:?}");
    }
    use std::time::Duration;

    struct Harness {
        tx: Option<Sender<Command>>,
        rx: Receiver<Event>,
        thread: Option<std::thread::JoinHandle<()>>,
    }

    impl Harness {
        fn start(data: &Path, game: &Path, old_config: Option<PathBuf>) -> Harness {
            let (tx, cmd_rx) = std::sync::mpsc::channel();
            let (ev_tx, rx) = std::sync::mpsc::channel();
            let thread = spawn_with(cmd_rx, ev_tx, Box::new(|| {}), DataDir::at(data), old_config, Some(game.to_path_buf())).unwrap();
            Harness { tx: Some(tx), rx, thread: Some(thread) }
        }
        fn send(&self, c: Command) {
            self.tx.as_ref().unwrap().send(c).unwrap();
        }
        /// Events until one matches.
        fn wait<T>(&self, mut f: impl FnMut(&Event) -> Option<T>) -> T {
            let deadline = std::time::Instant::now() + Duration::from_secs(20);
            loop {
                let e = self.rx.recv_timeout(deadline.saturating_duration_since(std::time::Instant::now())).expect("event");
                if let Some(t) = f(&e) {
                    return t;
                }
            }
        }
        fn snapshot(&self) -> Snapshot {
            self.wait(|e| match e {
                Event::Snapshot(s) => Some((**s).clone()),
                _ => None,
            })
        }
    }

    impl Drop for Harness {
        fn drop(&mut self) {
            self.tx.take();
            if let Some(t) = self.thread.take() {
                let _ = t.join();
            }
        }
    }

    #[test]
    fn engine_starts_imports_and_handles_accounts_and_settings() {
        let d = util::tmp_dir("engine");
        let (data, game) = (d.join("data"), d.join("game"));
        let old = d.join("config.json");
        std::fs::write(&old, r#"{"client_id":"","account":null,"accounts":[],"settings":{"ram_mb":3072,"graphics_backend":"vulkan","offline_name":"Player"}}"#)
            .unwrap();
        let h = Harness::start(&data, &game, Some(old.clone()));
        let s = h.snapshot();
        assert_eq!(s.versions.len(), 25);
        assert_eq!(s.versions[0].id, "26.4");
        assert!(s.versions.iter().all(|v| !v.installed && !v.glass));
        assert_eq!(s.settings.memory_mb, 3072);
        assert_eq!(s.settings.graphics, GraphicsApi::Vulkan);
        assert_eq!(s.game_dir, game);
        assert_eq!(s.accounts.len(), 1);
        assert!(s.accounts[0].active && s.accounts[0].kind == AccountKind::Offline);
        assert!(data.join("settings.json").exists() && data.join("imported-v1").exists());

        h.send(Command::AddOffline("x y".into()));
        h.wait(|e| matches!(e, Event::Notice { level: Level::Warning, .. }).then_some(()));
        h.send(Command::AddOffline("Steve".into()));
        let s = h.snapshot();
        assert!(s.accounts.iter().any(|a| a.name == "Steve" && a.active && a.id == "offline:Steve"));

        let mut ns = s.settings.clone();
        ns.version = "1.21.1".into();
        ns.memory_mb = 1_000_000;
        ns.jvm_args = "-cp evil".into();
        h.send(Command::SetSettings(ns));
        let s = h.snapshot();
        assert_eq!(s.settings.version, "1.21.1");
        assert!(s.settings.memory_mb <= util::max_memory_mb());
        assert_eq!(s.settings.jvm_args, "", "invalid JVM arguments are not applied");

        h.send(Command::RemoveAccount("offline:Steve".into()));
        // (background mod work may send snapshots of its own in between)
        h.wait(|e| match e {
            Event::Snapshot(s) if s.accounts.iter().all(|a| a.name != "Steve") => Some(()),
            _ => None,
        });
        drop(h);

        // a second start reads what the first saved and does not import again
        std::fs::write(&old, r#"{"settings":{"ram_mb":8192}}"#).unwrap();
        let h = Harness::start(&data, &game, Some(old));
        let s = h.snapshot();
        assert_eq!(s.settings.version, "1.21.1");
        assert_ne!(s.settings.memory_mb, 8192);
        drop(h);
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn play_without_an_account_is_refused_and_mods_toggle() {
        let d = util::tmp_dir("engine-play");
        let (data, game) = (d.join("data"), d.join("game"));
        let old_mods = game.join("s1mp1e-mods").join("26.3");
        std::fs::create_dir_all(&old_mods).unwrap();
        super::super::modmeta::fabric_jar(&old_mods.join("sodium.jar"), r#"{"id":"sodium","name":"Sodium","version":"0.9.3"}"#, &[]);
        let h = Harness::start(&data, &game, None);
        let s = h.snapshot();
        assert_eq!(s.mods.len(), 1, "copied from the old launcher on first use");
        assert!(old_mods.join("sodium.jar").exists());
        h.send(Command::Play);
        let title = h.wait(|e| match e {
            Event::Notice { title, .. } => Some(title.clone()),
            _ => None,
        });
        assert_eq!(title, "還沒有帳號");
        h.send(Command::SetModEnabled { file: "sodium.jar".into(), enabled: false });
        h.wait(|e| match e {
            Event::Snapshot(s) if s.mods.first().is_some_and(|m| !m.enabled && m.file == "sodium.jar.disabled") => Some(()),
            _ => None,
        });
        // a corrupt settings file is reported and left in place
        drop(h);
        std::fs::write(data.join("settings.json"), b"{broken").unwrap();
        let h = Harness::start(&data, &game, None);
        let title = h.wait(|e| match e {
            Event::Notice { title, .. } => Some(title.clone()),
            _ => None,
        });
        assert_eq!(title, "設定檔無法讀取");
        assert_eq!(std::fs::read(data.join("settings.json")).unwrap(), b"{broken");
        drop(h);
        let _ = std::fs::remove_dir_all(&d);
    }

    /// The 世界 tab, the new settings and the files they write, end to end through the engine (temp folders only).
    #[test]
    fn worlds_servers_settings_and_profiles_work_through_the_engine() {
        use super::super::modmeta::fabric_jar;
        use super::super::nbt::tests::{c, i, l, list_of_compounds, root, s};
        let d = util::tmp_dir("engine-game");
        let (data, game) = (d.join("data"), d.join("game"));
        std::fs::create_dir_all(&data).unwrap();
        std::fs::write(data.join("offline"), b"").unwrap();
        // a world, a server, a screenshot, two versions' settings, two mods
        let world = game.join("saves").join("World1");
        std::fs::create_dir_all(world.join("region")).unwrap();
        let level = root(&[(
            "Data",
            c(&[("LevelName", s("生存島")), ("GameType", i(0)), ("LastPlayed", l(1_700_000_000_000)), ("Version", c(&[("Name", s("26.3"))]))]),
        )]);
        let mut gz = flate2::write::GzEncoder::new(Vec::new(), flate2::Compression::fast());
        std::io::Write::write_all(&mut gz, &level).unwrap();
        std::fs::write(world.join("level.dat"), gz.finish().unwrap()).unwrap();
        std::fs::write(world.join("region").join("r.0.0.mca"), vec![1u8; 3000]).unwrap();
        std::fs::write(game.join("servers.dat"), root(&[("servers", list_of_compounds(&[vec![("name", s("本機")), ("ip", s("127.0.0.1:1"))]]))])).unwrap();
        std::fs::create_dir_all(game.join("screenshots")).unwrap();
        std::fs::write(game.join("screenshots").join("a.png"), b"png").unwrap();
        let g = Game::new(game.clone());
        for (mc, text) in [("26.3", "version:4189\nfov:0.7\nkey_key.jump:key.keyboard.j\n"), ("1.8.9", "version:1343\nfov:0.0\nkey_key.jump:57\n")] {
            std::fs::create_dir_all(g.instance(mc)).unwrap();
            std::fs::write(g.instance(mc).join("options.txt"), text).unwrap();
        }
        let mods = g.instance_mods("26.3");
        std::fs::create_dir_all(&mods).unwrap();
        fabric_jar(&mods.join("a.jar"), r#"{"id":"a","name":"A","version":"1"}"#, &[]);
        fabric_jar(&mods.join("b.jar"), r#"{"id":"b","name":"B","version":"1"}"#, &[]);

        let h = Harness::start(&data, &game, None);
        let first = h.snapshot();
        let snap_where = |f: &dyn Fn(&Snapshot) -> bool| {
            h.wait(|e| match e {
                Event::Snapshot(s) if f(s) => Some((**s).clone()),
                _ => None,
            })
        };

        // settings: every new one is kept and saved
        let mut ns = first.settings.clone();
        ns.priority = Priority::High;
        ns.gpu_high_performance = false;
        ns.resolution = Some([1280, 720]);
        ns.glass = false;
        ns.discord = false;
        ns.mod_betas = true;
        ns.translate = false;
        h.send(Command::SetSettings(ns.clone()));
        let s1 = snap_where(&|s| s.settings.resolution == Some([1280, 720]));
        assert_eq!(
            (s1.settings.priority, s1.settings.gpu_high_performance, s1.settings.glass, s1.settings.discord, s1.settings.mod_betas, s1.settings.translate),
            (Priority::High, false, false, false, true, false)
        );
        let saved: Settings = serde_json::from_slice(&std::fs::read(data.join("settings.json")).unwrap()).unwrap();
        assert_eq!(saved, s1.settings);

        // the S1mp1e menu key and the knife module's switch land in the shared modules.json
        h.send(Command::SetMenuKey(345));
        snap_where(&|s| s.menu_key == Some(345));
        h.send(Command::KnivesEnable(true));
        snap_where(&|s| s.knives.enabled);
        let m: serde_json::Value = serde_json::from_slice(&std::fs::read(game.join("s1mp1e-mods").join("modules.json")).unwrap()).unwrap();
        assert_eq!((m["menuKey"].as_u64(), m["modules"]["CS2Knife"]["enabled"].as_bool()), (Some(345), Some(true)));

        // the 世界 tab: the world, the server, the screenshot
        h.send(Command::GameContent);
        let (worlds, servers, shots) = h.wait(|e| match e {
            Event::GameContent { worlds, servers, shots } => Some((worlds.clone(), servers.clone(), shots.clone())),
            _ => None,
        });
        assert_eq!((worlds.len(), worlds[0].name.as_str(), worlds[0].version.as_str()), (1, "生存島", "26.3"));
        assert_eq!(servers, vec![("本機".to_string(), "127.0.0.1:1".to_string())]);
        assert_eq!(shots.len(), 1);
        h.send(Command::PingServers);
        let st = h.wait(|e| match e {
            Event::ServerStatus { addr, status } if addr == "127.0.0.1:1" => Some(status.clone()),
            _ => None,
        });
        assert!(st.is_err(), "nothing listens there");

        // back up, change the world, restore: the backup comes back and the changed world is kept aside
        h.send(Command::BackupWorld("World1".into()));
        let worlds = h.wait(|e| match e {
            Event::GameContent { worlds, .. } if worlds.first().is_some_and(|w| w.backups.len() == 1) => Some(worlds.clone()),
            _ => None,
        });
        std::fs::write(world.join("region").join("r.0.0.mca"), b"changed").unwrap();
        h.send(Command::RestoreWorld(worlds[0].backups[0].0.clone()));
        h.wait(|e| matches!(e, Event::Notice { title, .. } if title.contains("還原")).then_some(()));
        assert_eq!(std::fs::read(world.join("region").join("r.0.0.mca")).unwrap().len(), 3000);
        assert!(std::fs::read_dir(game.join("saves")).unwrap().flatten().any(|e| e.file_name().to_string_lossy().contains("還原前")));

        // moving 26.3's settings onto 1.8.9 converts its key names to LWJGL 2 codes
        h.send(Command::MoveSettings { from: "26.3".into(), to: vec!["1.8.9".into()] });
        h.wait(|e| matches!(e, Event::Notice { title, .. } if title.contains("搬移")).then_some(()));
        let t = std::fs::read_to_string(g.instance("1.8.9").join("options.txt")).unwrap();
        assert!(t.contains("fov:0.7") && t.contains("key_key.jump:36") && t.contains("version:1343"), "{t}");
        assert!(g.instance("1.8.9").join("options.txt.bak").is_file());

        // a mod profile is kept for the version and listed
        h.send(Command::SaveModProfile("PvP".into()));
        snap_where(&|s| s.mod_profiles == vec!["PvP".to_string()]);
        h.send(Command::DeleteModProfile("PvP".into()));
        snap_where(&|s| s.mod_profiles.is_empty());
        drop(h);
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn mod_changes_go_through_the_queue_and_can_be_undone() {
        use super::super::modmeta::fabric_jar;
        let d = util::tmp_dir("engine-modops");
        let (data, game) = (d.join("data"), d.join("game"));
        std::fs::create_dir_all(&data).unwrap();
        std::fs::write(data.join("offline"), b"").unwrap();
        let g = Game::new(game.clone());
        let dir = g.instance_mods("26.3");
        std::fs::create_dir_all(&dir).unwrap();
        fabric_jar(&dir.join("a.jar"), r#"{"id":"a","name":"A","version":"1","depends":{"b":"*"}}"#, &[]);
        fabric_jar(&dir.join("b.jar"), r#"{"id":"b","name":"B","version":"2"}"#, &[]);
        fabric_jar(&dir.join("b-old.jar"), r#"{"id":"b","name":"B","version":"1"}"#, &[]);
        let h = Harness::start(&data, &game, None);
        let snap_where = |f: &dyn Fn(&Snapshot) -> bool| {
            h.wait(|e| match e {
                Event::Snapshot(s) if f(s) => Some((**s).clone()),
                _ => None,
            })
        };
        let s = snap_where(&|s| s.mods.len() == 3);
        let old = s.mods.iter().find(|m| m.file == "b-old.jar").unwrap();
        assert!(!old.loads && old.note.as_deref().is_some_and(|n| n.contains("b.jar")));
        assert!(s.mods.iter().find(|m| m.file == "b.jar").unwrap().copies == 2);

        // A needs B: deleting B asks first
        h.send(Command::DeleteMods { files: vec!["b.jar".into(), "b-old.jar".into()], force: false });
        let ask = h.wait(|e| match e {
            Event::Ask(a) => Some((**a).clone()),
            _ => None,
        });
        assert!(ask.body.contains("「A」") && ask.destructive);
        h.send(ask.then.clone());
        let s = snap_where(&|s| s.mods.len() == 1 && s.mod_ops.is_empty());
        assert!(s.mod_problems.iter().any(|p| p.contains("「b」")), "{:?}", s.mod_problems);
        assert_eq!(s.mod_undo.as_deref(), Some("刪除 2 個模組"));
        // undo brings both back
        h.send(Command::UndoMods);
        snap_where(&|s| s.mods.len() == 3 && s.mod_ops.is_empty());
        // dedupe takes the losing copy out
        h.send(Command::DedupeMods);
        let s = snap_where(&|s| s.mods.len() == 2 && s.mod_ops.is_empty());
        assert!(s.mods.iter().all(|m| m.loads) && s.mod_problems.is_empty());
        // lock, then everything off (the lock stays), then the undo
        h.send(Command::LockMod { file: "a.jar".into(), lock: true, reason: "測試".into() });
        snap_where(&|s| s.mods.iter().any(|m| m.file == "a.jar" && m.locked.as_deref() == Some("測試")));
        h.send(Command::SetAllMods(false));
        let s = snap_where(&|s| s.mods.iter().all(|m| !m.enabled) && s.mod_ops.is_empty());
        assert!(s.mods.iter().any(|m| m.file == "a.jar.disabled" && m.locked.is_some()));
        h.send(Command::UndoMods);
        snap_where(&|s| s.mods.iter().all(|m| m.enabled) && s.mod_ops.is_empty());
        drop(h);
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn dropped_files_are_shown_first_then_imported_and_exported() {
        use super::super::modmeta::fabric_jar;
        let d = util::tmp_dir("engine-import");
        let (data, game) = (d.join("data"), d.join("game"));
        std::fs::create_dir_all(&data).unwrap();
        std::fs::write(data.join("offline"), b"").unwrap();
        let g = Game::new(game.clone());
        let dir = g.instance_mods("26.3");
        std::fs::create_dir_all(&dir).unwrap();
        fabric_jar(&dir.join("old-b.jar"), r#"{"id":"b","name":"B","version":"1"}"#, &[]);
        let drop_dir = d.join("drop");
        std::fs::create_dir_all(&drop_dir).unwrap();
        fabric_jar(&drop_dir.join("new-b.jar"), r#"{"id":"b","name":"B","version":"2"}"#, &[]);
        fabric_jar(&drop_dir.join("c.jar"), r#"{"id":"c","name":"C","version":"1"}"#, &[]);
        std::fs::write(drop_dir.join("notes.txt"), b"hi").unwrap();
        let h = Harness::start(&data, &game, None);
        h.wait(|e| matches!(e, Event::Snapshot(s) if s.mods.len() == 1).then_some(()));
        h.send(Command::ImportFiles(vec![drop_dir.join("new-b.jar"), drop_dir.join("c.jar"), drop_dir.join("notes.txt")]));
        let ask = h.wait(|e| match e {
            Event::Ask(a) => Some((**a).clone()),
            _ => None,
        });
        assert!(ask.body.contains("加入 2 個模組") && ask.body.contains("取代 1 個舊版本") && ask.body.contains("略過 1 個"), "{}", ask.body);
        assert!(!ask.destructive);
        h.send(ask.then.clone());
        let s = h.wait(|e| match e {
            Event::Snapshot(s) if s.mods.len() == 2 && s.mod_ops.is_empty() => Some((**s).clone()),
            _ => None,
        });
        assert!(s.mods.iter().any(|m| m.file == "new-b.jar") && !dir.join("old-b.jar").exists());
        assert!(drop_dir.join("c.jar").exists(), "dropped files are copied, not moved");
        // no Modrinth mods: nothing to share
        h.send(Command::ShareCode);
        h.wait(|e| matches!(e, Event::Notice { title, .. } if title == "沒有可以分享的模組").then_some(()));
        // export into a folder
        let out = d.join("out");
        std::fs::create_dir_all(&out).unwrap();
        h.send(Command::ExportMods { full: false, folder: out.clone() });
        h.wait(|e| matches!(e, Event::Notice { title, .. } if title == "匯出完成").then_some(()));
        assert!(out.join("S1mp1e-26.3-模組.mrpack").is_file());
        drop(h);
        let _ = std::fs::remove_dir_all(&d);
    }
}
