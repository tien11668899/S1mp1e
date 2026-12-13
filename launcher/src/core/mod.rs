//! The launcher's core: accounts, versions, installs, launches, mods and settings — everything that touches the disk,
//! the network or the game process. It runs on its own threads; the UI talks to it only through `Command`s and gets
//! `Event`s back, so control never depends on parsing game output (audit-02 §19).
//!
//! Security rules (launcher/docs/audit-02-launch.md §3, "日誌與隱私" and "自我更新"):
//! - tokens live only in DPAPI-encrypted storage, never in settings, logs, events or error text;
//! - everything shown to the player or offered for sharing is redacted first;
//! - every download is hash-verified, and code that runs (glass jars) needs a signed manifest or a local pin.
//!
//! This file is the contract with the UI. `engine` implements it.

use std::path::PathBuf;

pub mod engine;

// the engine's parts (launcher/docs/core.md)
pub(crate) mod accounts;
pub(crate) mod auth;
pub(crate) mod crash;
pub(crate) mod discord;
pub(crate) mod dpapi;
pub(crate) mod forge_deps;
pub(crate) mod game;
pub(crate) mod glass;
pub(crate) mod gpu;
pub(crate) mod import;
pub(crate) mod install;
pub(crate) mod java;
pub(crate) mod junction;
pub(crate) mod knives;
pub(crate) mod lan;
pub(crate) mod launch;
pub(crate) mod lock;
pub(crate) mod logs;
pub(crate) mod mcping;
pub(crate) mod meta;
pub(crate) mod modcheck;
pub(crate) mod modlib;
pub(crate) mod modmeta;
pub(crate) mod modops;
pub(crate) mod modplan;
pub(crate) mod modprofiles;
pub(crate) mod modrinth;
pub(crate) mod mods;
pub(crate) mod modshare;
pub(crate) mod modules_cfg;
pub(crate) mod nbt;
pub(crate) mod net;
pub(crate) mod news;
pub(crate) mod options;
pub(crate) mod paths;
pub(crate) mod perf;
pub(crate) mod perf_check;
pub(crate) mod play;
pub(crate) mod playtime;
pub(crate) mod profile;
pub(crate) mod redact;
pub(crate) mod servers;
pub(crate) mod settings;
pub(crate) mod shell;
pub(crate) mod shots;
pub(crate) mod skin_edit;
pub(crate) mod skins;
pub(crate) mod translate;
pub(crate) mod update;
pub(crate) mod util;
pub(crate) mod versions;
pub(crate) mod worldconv;
pub(crate) mod worlds;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, serde::Serialize, serde::Deserialize)]
pub enum Loader {
    Fabric,
    Ornithe,
    Forge,
}

impl Loader {
    pub fn name(self) -> &'static str {
        match self {
            Loader::Fabric => "Fabric",
            Loader::Ornithe => "Ornithe",
            Loader::Forge => "Forge",
        }
    }
}

/// One playable version (a game version with the loader S1mp1e runs it on).
#[derive(Clone, Debug, PartialEq)]
pub struct VersionInfo {
    /// game version, e.g. "26.3"
    pub id: String,
    pub loader: Loader,
    /// the version and its loader are installed and verified
    pub installed: bool,
    /// the liquid-glass jar for it is present and trusted
    pub glass: bool,
}

impl VersionInfo {
    pub fn label(&self) -> String {
        format!("{} · {}", self.id, self.loader.name())
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum AccountKind {
    Microsoft,
    Offline,
}

#[derive(Clone, Debug, PartialEq)]
pub struct AccountInfo {
    /// stable id (Minecraft profile UUID without dashes, or "offline:<name>")
    pub id: String,
    pub name: String,
    pub kind: AccountKind,
    pub active: bool,
    /// the refresh token was rejected: the player has to sign in again
    pub needs_login: bool,
}

#[derive(Clone, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
pub enum JavaChoice {
    /// the managed runtime Mojang names for the version (always correct)
    Auto,
    /// a java.exe / javaw.exe the player picked; used only when its major version and architecture fit
    Custom(PathBuf),
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
pub enum GraphicsApi {
    /// whatever the game chooses
    Default,
    OpenGl,
    Vulkan,
}

/// Light or dark UI (iOS Display & Brightness: Light, Dark, Automatic). Automatic follows Windows' app theme.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Default, serde::Serialize, serde::Deserialize)]
pub enum Appearance {
    #[default]
    Auto,
    Light,
    Dark,
}

/// The game's Windows priority class.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Default, serde::Serialize, serde::Deserialize)]
pub enum Priority {
    Normal,
    #[default]
    AboveNormal,
    High,
}

impl Priority {
    /// The CreateProcess priority-class flag.
    pub fn flag(self) -> u32 {
        match self {
            Priority::Normal => 0x0000_0020,
            Priority::AboveNormal => 0x0000_8000,
            Priority::High => 0x0000_0080,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
pub enum AfterLaunch {
    Keep,
    Hide,
    Close,
}

/// Player settings (no secrets; saved atomically as JSON).
#[derive(Clone, Debug, PartialEq, serde::Serialize, serde::Deserialize)]
#[serde(default)]
pub struct Settings {
    /// selected game version id
    pub version: String,
    pub memory_mb: u32,
    pub java: JavaChoice,
    /// 26.x only (older versions are OpenGL)
    pub graphics: GraphicsApi,
    /// None = %APPDATA%\.minecraft
    pub game_dir: Option<PathBuf>,
    pub after_launch: AfterLaunch,
    /// the measured performance pack (mods + JVM flags) where one exists
    pub perf_pack: bool,
    /// extra JVM arguments (validated before use)
    pub jvm_args: String,
    /// UI appearance (the UI's own; the core only stores it)
    pub appearance: Appearance,
    /// mod updates include beta and alpha versions (「模組更新含測試版」)
    pub mod_betas: bool,
    /// translate mod descriptions into Traditional Chinese (sends the description text to Google Translate)
    pub translate: bool,
    /// the game's Windows priority class (「遊戲優先順序」)
    pub priority: Priority,
    /// ask Windows to run the game's Java on the high-performance GPU (「高效能顯示卡」)
    pub gpu_high_performance: bool,
    /// the game window's size (`--width` / `--height`); None = the game's own
    pub resolution: Option<[u32; 2]>,
    /// load the S1mp1e liquid-glass mod (off: its jar is set aside, the rest of the mods load as they are)
    pub glass: bool,
    /// show the running game on the player's Discord profile (「Discord 狀態」)
    pub discord: bool,
    /// the colour of buttons, selections and the selected tab (「強調色」)
    pub accent: Accent,
    /// glass drawn nearly opaque (「降低透明度」)
    pub reduce_transparency: bool,
    /// ask before a launch when the game is set to borderless fullscreen (「無邊框全螢幕提醒」)
    pub fullscreen_check: bool,
    /// the 注意事項 the player has seen (ui::TIPS_VERSION): shown once by a launcher that changes them
    pub tips_seen: u32,
    /// the home page's update card the player closed (its version, e.g. "26.4"): it stays closed
    pub promo_closed: String,
}

/// The accent colours iOS offers as system colours.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Default, serde::Serialize, serde::Deserialize)]
pub enum Accent {
    #[default]
    Blue,
    Purple,
    Pink,
    Orange,
    Green,
    Graphite,
}

impl Default for Settings {
    fn default() -> Self {
        Settings {
            version: "26.3".into(),
            memory_mb: 4096,
            java: JavaChoice::Auto,
            graphics: GraphicsApi::Default,
            game_dir: None,
            after_launch: AfterLaunch::Keep,
            perf_pack: true,
            jvm_args: String::new(),
            appearance: Appearance::Auto,
            mod_betas: false,
            translate: true,
            priority: Priority::AboveNormal,
            gpu_high_performance: true,
            resolution: None,
            glass: true,
            discord: true,
            accent: Accent::Blue,
            reduce_transparency: false,
            fullscreen_check: true,
            tips_seen: 0,
            promo_closed: String::new(),
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Default)]
pub enum ModSource {
    /// the S1mp1e liquid-glass jar
    Glass,
    /// part of the recommended set (glass-mods/modset-<mc>.json)
    Recommended,
    /// the player's own
    #[default]
    User,
}

/// Where a mod came from, as the list says it ("Modrinth" / "手動加入" / the launcher's own).
#[derive(Clone, Copy, Debug, PartialEq, Eq, Default)]
pub enum ModOrigin {
    /// placed by the launcher (glass, Fabric API, the recommended set, the Ornithe stack)
    Launcher,
    /// a Modrinth file (installed here or recognised by its sha512)
    Modrinth,
    /// a file Modrinth does not know (dropped in, copied by hand)
    #[default]
    Manual,
}

/// An image the UI may ask the core for: a PNG inside a mod jar, or a project icon from Modrinth's CDN.
#[derive(Clone, Debug, PartialEq, Eq, Hash)]
pub enum IconSrc {
    Jar {
        mc: String,
        file: String,
        entry: String,
    },
    Url(String),
    /// a PNG in the game folder (a world's icon, a screenshot)
    File(PathBuf),
    /// a server's icon (from servers.dat or its status answer), by address
    Server(String),
    /// an account's face, drawn from its skin, by account id
    Face(String),
    /// a picture the UI draws itself (the title bar's window buttons); never asked of the core
    Chrome(u16),
    /// the launcher's own icon (its dark-mode version or not) at a pixel size, made by the UI; never asked of the core
    AppIcon {
        dark: bool,
        px: u32,
    },
}

#[derive(Clone, Debug, PartialEq, Default)]
pub struct ModInfo {
    /// file name in the version's mods folder
    pub file: String,
    pub name: String,
    /// as players read it (Minecraft and loader tags taken out)
    pub version: String,
    pub source: ModSource,
    pub origin: ModOrigin,
    pub enabled: bool,
    /// cannot be turned off (the glass jar, Fabric API on Fabric)
    pub required: bool,
    /// mod id
    pub id: Option<String>,
    /// the game loads it (enabled, for this loader, not a losing duplicate, not server-only)
    pub loads: bool,
    /// why it does not load, or its first problem
    pub note: Option<String>,
    /// everything wrong with it (missing dependencies, versions, Minecraft version, conflicts)
    pub problems: Vec<String>,
    /// Modrinth project id
    pub project: Option<String>,
    pub icon: Option<IconSrc>,
    pub size: u64,
    /// when it was added (seconds)
    pub added: u64,
    /// a newer version on Modrinth (its version number, cleaned)
    pub update: Option<String>,
    /// locked by the player (the reason; empty when none was given)
    pub locked: Option<String>,
    /// the version "退回上一版" brings back
    pub rollback: Option<String>,
    /// names of the mods it was installed for
    pub dep_of: Vec<String>,
    /// copies of this mod in the folder (2+ = duplicates; set on the copy that loads)
    pub copies: u32,
    pub description: Option<String>,
    pub authors: Vec<String>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Stage {
    Metadata,
    Java,
    Libraries,
    Assets,
    Loader,
    Mods,
    Starting,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Outcome {
    /// exit code 0
    Normal,
    /// the player stopped it (stop button, or killed before the window opened)
    Stopped,
    /// the JVM never started (bad Java, bad arguments)
    JvmFailed,
    /// the mod loader refused to start (missing or incompatible mods)
    LoaderError,
    /// the game wrote a crash report
    Crashed,
    /// the JVM crashed (hs_err file)
    NativeCrash,
    OutOfMemory,
}

#[derive(Clone, Debug, PartialEq)]
pub enum GameState {
    Idle,
    Preparing { stage: Stage, done: u64, total: u64 },
    Running { version: String },
    Exited { outcome: Outcome, summary: String, report: Option<PathBuf> },
}

#[derive(Clone, Debug, PartialEq)]
pub struct Snapshot {
    pub versions: Vec<VersionInfo>,
    pub accounts: Vec<AccountInfo>,
    pub settings: Settings,
    /// mods of the selected version
    pub mods: Vec<ModInfo>,
    /// what is wrong with the set of mods that would load (the game refuses to start with the fatal ones; they come
    /// first), in Traditional Chinese
    pub mod_problems: Vec<String>,
    /// background work on the mods ("正在辨識模組…", "正在檢查更新…"); None when idle
    pub mod_status: Option<String>,
    /// when the last update check of this version finished (seconds; 0 = never)
    pub updates_checked: u64,
    /// mod work in progress or waiting (installs, updates, …), first = running
    pub mod_ops: Vec<ModOp>,
    /// the latest change to this version's mods that can be undone (its title)
    pub mod_undo: Option<String>,
    /// Modrinth projects installed for this version (mods) and in the shared folders (resource / shader packs)
    pub installed_projects: Vec<String>,
    /// other versions with mods of the player's that this one could get ("從其他版本補齊"): (version, how many)
    pub copy_sources: Vec<(String, u32)>,
    pub game: GameState,
    /// installed physical memory minus 1 GB, in MB (the memory slider's maximum)
    pub max_memory_mb: u32,
    pub launcher_version: String,
    /// the game folder in use
    pub game_dir: PathBuf,
    /// seconds played per version (the game's window was up)
    pub play_time: std::collections::BTreeMap<String, u64>,
    /// the S1mp1e in-game menu's key (GLFW code) as the shared modules.json holds it; None = the mod's default
    pub menu_key: Option<u32>,
    pub knives: Knives,
    /// a newer launcher: (version, notes, download progress 0..1 while it downloads)
    pub update: Option<(String, String, Option<f32>)>,
    /// the selected version's mod profiles (names)
    pub mod_profiles: Vec<String>,
    /// 最近更新: S1mp1e's recent changes, newest first (core::news)
    pub news: Vec<NewsItem>,
}

/// One entry of 最近更新 (glass-mods/news.json): a day, a short title, a sentence or two, the versions it is for.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct NewsItem {
    /// "YYYY-MM-DD"
    pub date: String,
    pub title: String,
    pub body: String,
    /// what it is for ("啟動器", "26.4", …)
    pub tags: Vec<String>,
    /// the full write-up, in paragraphs (shown when the widget is opened; the body when there is none)
    pub detail: Vec<String>,
    /// its symbol and the colour it is drawn in, by name (ui::news_view::entry_icon / entry_color)
    pub icon: String,
    pub color: String,
}

/// The CS2 knife pack: what is installed, the newest one, the module's switch, a download in progress (0..1).
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Knives {
    pub installed: Option<u32>,
    pub latest: Option<u32>,
    pub enabled: bool,
    pub busy: Option<f32>,
}

impl Default for Snapshot {
    fn default() -> Self {
        Snapshot {
            versions: Vec::new(),
            accounts: Vec::new(),
            settings: Settings::default(),
            mods: Vec::new(),
            mod_problems: Vec::new(),
            mod_status: None,
            updates_checked: 0,
            mod_ops: Vec::new(),
            mod_undo: None,
            installed_projects: Vec::new(),
            copy_sources: Vec::new(),
            game: GameState::Idle,
            max_memory_mb: 8192,
            launcher_version: env!("CARGO_PKG_VERSION").into(),
            game_dir: PathBuf::new(),
            play_time: Default::default(),
            menu_key: None,
            knives: Knives::default(),
            update: None,
            mod_profiles: Vec::new(),
            news: news::bundled(),
        }
    }
}

#[derive(Clone, Debug, PartialEq)]
pub enum Place {
    GameDir,
    ModsDir,
    /// a redacted copy of the selected version's latest.log
    LatestLog,
    /// a redacted crash report (path from GameState::Exited)
    Report(PathBuf),
    /// show a file in Explorer (selected; never opened): a mod of the selected version or a file this launcher wrote
    Reveal(PathBuf),
    /// open a screenshot (a PNG in the game folder) with the picture viewer
    Picture(PathBuf),
    /// the third-party licences installed next to the launcher (THIRD-PARTY-NOTICES.txt)
    Notices,
}

#[derive(Clone, Debug, PartialEq)]
pub enum Command {
    /// re-read everything and send a Snapshot
    Refresh,
    /// install what is missing for the selected version, then launch it with the active account
    Play,
    /// launch even though the mods have problems (the player saw them)
    PlayAnyway,
    /// launch and join this server ("host" / "host:port") as the game starts
    JoinServer(String),
    /// 連機: join a friend at the version their world runs (asked with a server list ping; else the selected one)
    JoinFriend(String),
    /// launch straight into this world (its folder under saves\) — 1.20 and later; older versions just start
    PlayWorld(String),
    /// launch straight into this world and open it to friends once it loads (連機 → 開放世界給朋友; the S1mp1e mod
    /// reads -Ds1mp1e.invite=1 and shows its 邀請朋友 sheet)
    HostWorld(String),
    /// the 連機 page showed: start listening for LAN worlds (once) and say which connection mods 26.3 has; answered by
    /// `Event::ConnectMods`, then `Event::LanWorlds` whenever the LAN list changes
    Connect,
    /// the answer to the borderless-fullscreen question: switch to exclusive fullscreen, stop asking; then launch
    FullscreenAnswer {
        exclusive: bool,
        never_again: bool,
    },
    /// a converted copy of a world for another version (`worldconv::TARGETS`)
    ConvertWorld {
        folder: String,
        to: String,
    },
    /// download and install the selected version without starting it (no account needed)
    InstallVersion,
    /// the S1mp1e in-game menu's key (a GLFW code from `modules_cfg::KEYS`)
    SetMenuKey(u32),
    /// ask the S1mp1e release which CS2 knife pack is the newest
    KnivesCheck,
    /// download (or update to) the newest knife pack
    KnivesInstall,
    /// turn the mod's CS2 knife module on or off
    KnivesEnable(bool),
    /// look for a newer launcher (`manual`: say so when there is none)
    CheckUpdate {
        manual: bool,
    },
    /// download the newer launcher, verify it, start its installer and close
    InstallUpdate,
    /// an account's skin and capes; answered by `Event::Skin` (a Microsoft account's own skin, or the game's default
    /// skin for an offline name), `Event::Look` and the face as `Event::Icon`
    AccountLook(String),
    /// upload a skin (a 64 × 64 PNG's bytes) for a Microsoft account, with its arms: slim or classic (the player
    /// confirmed it)
    SetSkin {
        id: String,
        png: Vec<u8>,
        slim: bool,
    },
    /// show one of the account's capes, or none
    SetCape {
        id: String,
        cape: Option<String>,
    },
    /// copy a version's game settings (options.txt: keys, video, sound…) onto other versions, converting key bindings
    /// between 1.12.2-and-older and 1.13+ (a .bak of each target is kept)
    MoveSettings {
        from: String,
        to: Vec<String>,
    },
    /// list the worlds, the player's servers and the screenshots; answered by `Event::GameContent`
    GameContent,
    /// ask every listed server how it is; answered by an `Event::ServerStatus` each
    PingServers,
    /// zip a world (its folder under saves\) into the backups
    BackupWorld(String),
    /// put a world back from one of its backups (the player confirmed)
    RestoreWorld(PathBuf),
    /// fix the mods, then launch
    FixAndPlay(ModFix),
    /// cancel an install in progress
    Cancel,
    /// end the running game
    StopGame,
    /// start the Microsoft device-code sign-in
    LoginMicrosoft,
    CancelLogin,
    /// add (or switch to) an offline account; the name must match [A-Za-z0-9_]{3,16}
    AddOffline(String),
    SelectAccount(String),
    RemoveAccount(String),
    SetSettings(Settings),
    SetModEnabled {
        file: String,
        enabled: bool,
    },
    /// check Modrinth for newer versions of the selected version's mods (`force`: even if checked recently)
    CheckModUpdates {
        force: bool,
    },
    /// search Modrinth; answered by `Event::ModResults` with the same `seq`
    SearchMods(ModQuery),
    /// a project's details and versions for the selected version; answered by `Event::ModProject`
    ProjectDetails(String),
    /// install a project (mod: with its required dependencies; packs: into the shared folder). `version` = a
    /// specific Modrinth version id; `unlock` = the player agreed to replace a locked copy
    InstallProject {
        kind: ModKind,
        project: String,
        title: String,
        version: Option<String>,
        unlock: bool,
    },
    /// update these files to their newer versions (empty = every mod with an update that is not locked)
    UpdateMods {
        files: Vec<String>,
        unlock: bool,
    },
    /// take these files out (kept for undo); `force` = the player saw which mods need them
    DeleteMods {
        files: Vec<String>,
        force: bool,
    },
    /// lock / unlock a mod's version (`reason` shown on its row)
    LockMod {
        file: String,
        lock: bool,
        reason: String,
    },
    /// bring back the version a file replaced
    RollbackMod(String),
    /// undo the latest change
    UndoMods,
    /// turn every mod (except the required ones) on or off
    SetAllMods(bool),
    /// keep which mods are on now as a profile (「儲存為方案」), switch to one, or forget one
    SaveModProfile(String),
    ApplyModProfile(String),
    DeleteModProfile(String),
    /// take out every copy that does not load because another copy of the same mod does
    DedupeMods,
    /// apply / throw away a change waiting for the player (`Event::Ask` named it)
    ConfirmPlan(u64),
    DiscardPlan(u64),
    /// write a `.mrpack` of the selected version's mods into `folder` (`full`: with the enabled resource packs and
    /// the S1mp1e settings — "匯出整套給朋友")
    ExportMods {
        full: bool,
        folder: PathBuf,
    },
    /// dropped or picked files: `.jar` mods, `.mrpack` packs, resource / shader pack `.zip`s
    ImportFiles(Vec<PathBuf>),
    /// install, for the selected version, the player's Modrinth mods another version has and this one lacks
    CopyModsFrom(String),
    /// a share code of the selected version's mods; answered by `Event::CopyText`
    ShareCode,
    /// install the mods a share code lists
    ApplyShareCode(String),
    /// install a project into every installed version (asks first)
    InstallEverywhere {
        project: String,
        title: String,
        confirmed: bool,
    },
    /// take the S1mp1e settings an imported pack carried (the old ones are backed up)
    ApplySharedSettings(u64),
    /// an image for the list; answered by `Event::Icon`
    Icon(IconSrc),
    /// a mod description in Traditional Chinese (Settings::translate); answered by `Event::Translated`
    Translate(String),
    Open(Place),
    /// a line for the launcher's log from the UI (which GPU draws the window, a switch to software drawing)
    Note(String),
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Default)]
pub enum ModKind {
    #[default]
    Mod,
    ResourcePack,
    Shader,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Default)]
pub enum ModSort {
    #[default]
    Relevance,
    Downloads,
    Newest,
    Updated,
}

#[derive(Clone, Debug, PartialEq, Default)]
pub struct ModQuery {
    /// answers carry it back (older answers are dropped by the UI)
    pub seq: u64,
    pub text: String,
    pub kind: ModKind,
    pub sort: ModSort,
    /// a Modrinth category ("optimization"), or none
    pub category: Option<String>,
    /// for the next page
    pub offset: u32,
}

#[derive(Clone, Debug, PartialEq, Default)]
pub struct SearchHit {
    pub project: String,
    pub slug: String,
    pub title: String,
    pub author: String,
    pub description: String,
    pub downloads: u64,
    pub icon: Option<String>,
    pub categories: Vec<String>,
}

#[derive(Clone, Debug, PartialEq, Default)]
pub struct VersionLite {
    pub id: String,
    pub number: String,
    /// "release" / "beta" / "alpha"
    pub kind: String,
    pub date: String,
    pub size: u64,
}

#[derive(Clone, Debug, PartialEq, Default)]
pub struct ProjectView {
    pub project: String,
    pub kind: ModKind,
    pub slug: String,
    pub title: String,
    pub description: String,
    pub downloads: u64,
    pub followers: u64,
    pub icon: Option<String>,
    pub categories: Vec<String>,
    /// versions for the selected game version and loader, newest first
    pub versions: Vec<VersionLite>,
    /// the newest version's dependencies: (title or project id, "required" / "optional" / "incompatible")
    pub dependencies: Vec<(String, String)>,
    pub source_url: Option<String>,
    /// set when the project could not be read
    pub error: Option<String>,
}

/// A piece of mod work for the list: which project or file it is about, how far along.
#[derive(Clone, Debug, PartialEq, Default)]
pub struct ModOp {
    pub id: u64,
    /// the project id (installs) or file name it is about
    pub key: String,
    pub title: String,
    pub done: u64,
    pub total: u64,
    /// waiting behind another one
    pub queued: bool,
}

/// A question for the player: OK sends `then`, cancel sends `cancel` (if any).
#[derive(Clone, Debug, PartialEq)]
pub struct Ask {
    pub title: String,
    pub body: String,
    pub ok: String,
    pub destructive: bool,
    pub then: Command,
    pub cancel: Option<Command>,
    /// a second answer (its button text and command), shown between cancel and OK
    pub alt: Option<(String, Command)>,
}

/// How to fix the mods before a launch ("補齊後啟動" / "停用後啟動").
#[derive(Clone, Debug, PartialEq)]
pub enum ModFix {
    /// install the Modrinth projects for these missing mod ids
    Install(Vec<String>),
    /// turn these files off
    Disable(Vec<String>),
}

#[derive(Clone, Debug, PartialEq)]
pub enum LoginEvent {
    /// show this code and open the address
    Code {
        user_code: String,
        verification_uri: String,
        expires_in: u64,
    },
    Done {
        name: String,
    },
    Failed {
        message: String,
    },
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Level {
    Info,
    Warning,
    Error,
}

#[derive(Clone, Debug, PartialEq)]
pub enum Event {
    Snapshot(Box<Snapshot>),
    Login(LoginEvent),
    /// a message for the player (already redacted, Traditional Chinese)
    Notice {
        level: Level,
        title: String,
        detail: String,
    },
    /// a question for the player (confirm a change, unlock a mod, …)
    Ask(Box<Ask>),
    /// search results for `query` (`append`: the next page)
    ModResults {
        query: ModQuery,
        hits: Vec<SearchHit>,
        total: u32,
        append: bool,
        error: Option<String>,
    },
    ModProject(Box<ProjectView>),
    /// an image: premultiplied RGBA, `size`×`size`
    Icon {
        src: IconSrc,
        rgba: std::sync::Arc<Vec<u8>>,
        size: u32,
    },
    /// put `text` on the clipboard and tell the player `notice`
    CopyText {
        text: String,
        notice: String,
    },
    /// `source` in Traditional Chinese (`text` = None: could not translate, show the original)
    Translated {
        source: String,
        text: Option<String>,
    },
    /// the worlds, the servers (name, address) and the screenshots (path, Unix seconds), newest first
    GameContent {
        worlds: Vec<worlds::World>,
        servers: Vec<(String, String)>,
        shots: Vec<(PathBuf, u64)>,
    },
    /// how a server answered (`Err`: why it did not)
    /// the LAN worlds heard on this network: (name, "ip:port")
    LanWorlds(Vec<(String, String)>),
    /// the 26.3 connection mods: (mod, what it is for, version or "" when it is not installed)
    ConnectMods(Vec<(String, String, String)>),
    ServerStatus {
        addr: String,
        status: Result<servers::Status, String>,
    },
    /// the launcher should close now (its updater is running)
    Exit,
    /// an account's capes and whether its skin is slim
    Look {
        id: String,
        capes: Vec<skins::Cape>,
        slim: bool,
    },
    /// an account's skin (a PNG's bytes: its own, or the game's default for it) and whether its arms are slim
    Skin {
        id: String,
        png: std::sync::Arc<Vec<u8>>,
        slim: bool,
    },
}

/// Handle the UI holds. Dropping it stops the core (a running game keeps running).
pub struct Core {
    tx: std::sync::mpsc::Sender<Command>,
    rx: std::sync::mpsc::Receiver<Event>,
}

impl Core {
    /// Start the core threads. `wake` is called (from any thread) after each event so the UI can redraw.
    pub fn start(wake: impl Fn() + Send + Sync + 'static) -> std::io::Result<Core> {
        let (tx, cmd_rx) = std::sync::mpsc::channel();
        let (ev_tx, rx) = std::sync::mpsc::channel();
        engine::spawn(cmd_rx, ev_tx, Box::new(wake))?;
        Ok(Core { tx, rx })
    }

    pub fn send(&self, c: Command) {
        let _ = self.tx.send(c);
    }

    /// Every event that arrived since the last call.
    pub fn poll(&self) -> Vec<Event> {
        self.rx.try_iter().collect()
    }
}
