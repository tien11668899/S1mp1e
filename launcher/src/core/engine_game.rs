//! The 遊戲 page's work: the worlds (list, back up, restore), the player's servers (list, ping) and screenshots.
//! Listing, zipping and pinging run off the engine thread; answers come back as `GameMsg`s and leave as events.

use super::super::knives;
use super::super::net::{self, Cancel};
use super::super::servers::{self, Server, Status};
use super::super::shots;
use super::super::skins;
use super::super::worlds;
use super::super::*;
use super::{user_message, Engine, Internal};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;

pub(super) enum GameMsg {
    Content {
        worlds: Vec<worlds::World>,
        servers: Vec<Server>,
        shots: Vec<shots::Shot>,
    },
    Status(String, Result<Status, String>),
    /// a backup / restore finished: (title, result text)
    Done(String, Result<String, String>),
    KnivesManifest(Result<knives::Manifest, String>, bool),
    KnivesProgress(f32),
    KnivesDone(Result<u32, String>),
    Update(Result<Option<super::super::update::Release>, String>, bool),
    UpdateProgress(f32),
    UpdateDone(Result<std::path::PathBuf, String>),
    /// an account's look came back (and maybe a refreshed sign-in to keep)
    Look(String, Result<(skins::Profile, Option<Vec<u8>>), String>, Option<super::super::play::AccountUpdate>),
    /// a skin / cape change finished (account id, result)
    LookChanged(String, Result<String, String>, Option<super::super::play::AccountUpdate>),
}

impl Engine {
    pub(super) fn game_command(&mut self, c: Command) {
        match c {
            Command::GameContent => self.game_content(),
            Command::PingServers => {
                for s in self.servers.clone() {
                    let itx = self.itx.clone();
                    self.spawn_task(async move {
                        let r = servers::ping(&s.addr).await.map_err(|e| e.to_string());
                        let _ = itx.send(Internal::Game(GameMsg::Status(s.addr, r)));
                    });
                }
            }
            Command::BackupWorld(folder) => {
                let (root, itx) = (self.game.root.clone(), self.itx.clone());
                self.spawn_task(async move {
                    let f2 = folder.clone();
                    let r = tokio::task::spawn_blocking(move || {
                        let saves = root.join("saves");
                        worlds::backup(&saves, &worlds::backups_root(&root), &f2, &worlds::stamp())
                    })
                    .await;
                    let r = match r {
                        Ok(Ok(p)) => Ok(format!("備份在 {}", p.display())),
                        Ok(Err(e)) => Err(user_message(&e)),
                        Err(e) => Err(e.to_string()),
                    };
                    let _ = itx.send(Internal::Game(GameMsg::Done(format!("備份「{folder}」"), r)));
                });
            }
            Command::RestoreWorld(zip) => {
                let (root, itx) = (self.game.root.clone(), self.itx.clone());
                self.spawn_task(async move {
                    let r = tokio::task::spawn_blocking(move || {
                        let saves = root.join("saves");
                        worlds::restore(&saves, &worlds::backups_root(&root), &zip, &worlds::stamp())
                    })
                    .await;
                    let r = match r {
                        Ok(Ok(f)) => Ok(format!("「{f}」已還原，原本的世界改名保留在旁邊")),
                        Ok(Err(e)) => Err(user_message(&e)),
                        Err(e) => Err(e.to_string()),
                    };
                    let _ = itx.send(Internal::Game(GameMsg::Done("還原世界".into(), r)));
                });
            }
            Command::CheckUpdate { manual } => {
                let itx = self.itx.clone();
                self.spawn_task(async move {
                    let cl = net::client();
                    let r = super::super::update::check(&cl, &Cancel::new()).await.map_err(|e| user_message(&e));
                    let _ = itx.send(Internal::Game(GameMsg::Update(r, manual)));
                });
            }
            Command::InstallUpdate => {
                let Some(rel) = self.launcher_update.clone() else { return };
                if self.launcher_update_busy.is_some() {
                    return;
                }
                if self.running.is_some() || self.play.is_some() {
                    self.notice(Level::Info, "遊戲進行中".into(), "等遊戲結束後再更新啟動器。".into());
                    return;
                }
                self.launcher_update_busy = Some(0.0);
                self.snapshot();
                let itx = self.itx.clone();
                let done = Arc::new(AtomicU64::new(0));
                let last = Arc::new(AtomicU64::new(0));
                let (size, ptx) = (rel.size.max(1), itx.clone());
                let progress: net::Progress = Arc::new(move |n| {
                    let d = done.fetch_add(n, Ordering::Relaxed) + n;
                    let pct = (d * 100 / size).min(100);
                    if pct != last.swap(pct, Ordering::Relaxed) {
                        let _ = ptx.send(Internal::Game(GameMsg::UpdateProgress(pct as f32 / 100.0)));
                    }
                });
                self.spawn_task(async move {
                    let cl = net::client();
                    let r = super::super::update::download(&cl, &rel, &Cancel::new(), &progress).await.map_err(|e| user_message(&e));
                    let _ = itx.send(Internal::Game(GameMsg::UpdateDone(r)));
                });
            }
            Command::AccountLook(id) => {
                let Some(acc) = self.accounts.get(&id).cloned() else { return };
                if acc.kind != super::super::accounts::Kind::Microsoft {
                    return;
                }
                // the cached skin first, so the face shows at once
                let cached = self.data.cache().join("skins").join(format!("{}.png", acc.uuid));
                if let Ok(b) = std::fs::read(&cached) {
                    if let Some(rgba) = skins::face(&b, 96) {
                        self.emit(Event::Icon { src: IconSrc::Face(id.clone()), rgba: Arc::new(rgba), size: 96 });
                    }
                }
                let (itx, notify) = (self.itx.clone(), self.quiet_notify());
                self.spawn_task(async move {
                    let cl = net::client();
                    let cancel = Cancel::new();
                    let (ident, update) = match super::super::play::identity(Some(acc), &cl, &cancel, &notify).await {
                        Ok(x) => x,
                        Err(e) => {
                            let _ = itx.send(Internal::Game(GameMsg::Look(id, Err(user_message(&e)), None)));
                            return;
                        }
                    };
                    let r = async {
                        let p = skins::profile(&cl, &ident.token, &cancel).await?;
                        let tex = match &p.skin_url {
                            Some(u) => skins::texture(&cl, u, &cancel).await.ok(),
                            None => None,
                        };
                        if let Some(t) = &tex {
                            let _ = super::super::util::create_parent(&cached);
                            let _ = super::super::util::write_atomic(&cached, t);
                        }
                        Ok::<_, anyhow::Error>((p, tex))
                    }
                    .await
                    .map_err(|e| user_message(&e));
                    let _ = itx.send(Internal::Game(GameMsg::Look(id, r, update)));
                });
            }
            Command::SetSkin { id, file } => {
                let Some(acc) = self.accounts.get(&id).cloned() else { return };
                let png = match std::fs::metadata(&file) {
                    Ok(m) if m.len() <= 64 << 10 => std::fs::read(&file).ok(),
                    _ => None,
                };
                let Some(png) = png else {
                    return self.notice(Level::Warning, "無法使用這個外觀".into(), "外觀必須是 64 KB 以內的 PNG".into());
                };
                let slim = match skins::check_skin(&png) {
                    Ok(slim) => slim,
                    Err(e) => return self.notice(Level::Warning, "無法使用這個外觀".into(), user_message(&e)),
                };
                let (itx, notify) = (self.itx.clone(), self.quiet_notify());
                self.spawn_task(async move {
                    let cl = net::client();
                    let cancel = Cancel::new();
                    let r = super::super::play::identity(Some(acc), &cl, &cancel, &notify).await;
                    let (r, update) = match r {
                        Ok((ident, update)) => (
                            skins::upload_skin(&cl, &ident.token, &png, slim, &cancel).await.map(|_| {
                                if slim {
                                    "已換成新外觀（纖細手臂）".to_string()
                                } else {
                                    "已換成新外觀".to_string()
                                }
                            }),
                            update,
                        ),
                        Err(e) => (Err(e), None),
                    };
                    let _ = itx.send(Internal::Game(GameMsg::LookChanged(id, r.map_err(|e| user_message(&e)), update)));
                });
            }
            Command::SetCape { id, cape } => {
                let Some(acc) = self.accounts.get(&id).cloned() else { return };
                let (itx, notify) = (self.itx.clone(), self.quiet_notify());
                self.spawn_task(async move {
                    let cl = net::client();
                    let cancel = Cancel::new();
                    let r = super::super::play::identity(Some(acc), &cl, &cancel, &notify).await;
                    let (r, update) = match r {
                        Ok((ident, update)) => (
                            skins::set_cape(&cl, &ident.token, cape.as_deref(), &cancel).await.map(|_| {
                                if cape.is_some() {
                                    "披風已更換".to_string()
                                } else {
                                    "已隱藏披風".to_string()
                                }
                            }),
                            update,
                        ),
                        Err(e) => (Err(e), None),
                    };
                    let _ = itx.send(Internal::Game(GameMsg::LookChanged(id, r.map_err(|e| user_message(&e)), update)));
                });
            }
            Command::ConvertWorld { folder, to } => {
                let (game, itx) = (self.game.clone(), self.itx.clone());
                self.notice(Level::Info, "正在轉換世界".into(), format!("「{folder}」→ {to}，完成前可以繼續用啟動器。"));
                self.spawn_task(async move {
                    let (f2, t2) = (folder.clone(), to.clone());
                    let r = tokio::task::spawn_blocking(move || super::super::worldconv::convert(&game, &f2, &t2, &|_, _| {})).await;
                    let r = match r {
                        Ok(Ok(name)) => Ok(format!("轉換好的副本是「{name}」，原本的世界沒有動。")),
                        Ok(Err(e)) => Err(user_message(&e)),
                        Err(e) => Err(e.to_string()),
                    };
                    let _ = itx.send(Internal::Game(GameMsg::Done(format!("把「{folder}」轉換成 {to}"), r)));
                });
            }
            Command::KnivesCheck => self.knives_manifest_fetch(false),
            Command::KnivesInstall => {
                if self.knives_cancel.is_some() {
                    return;
                }
                if self.running.is_some() || self.play.is_some() {
                    self.notice(Level::Info, "遊戲進行中".into(), "等遊戲結束後再下載刀模組。".into());
                    return;
                }
                match self.knives_manifest.clone() {
                    Some(m) => self.knives_install(m),
                    None => self.knives_manifest_fetch(true),
                }
            }
            Command::KnivesEnable(on) => {
                if let Err(e) = knives::set_enabled(&self.game.root, on) {
                    self.notice(Level::Warning, "無法切換刀模組".into(), user_message(&e));
                }
                self.knives.enabled = knives::enabled(&self.game.root).unwrap_or(false);
                self.snapshot();
            }
            _ => {}
        }
    }

    fn knives_manifest_fetch(&mut self, then_install: bool) {
        let itx = self.itx.clone();
        self.spawn_task(async move {
            let cl = net::client();
            let r = knives::manifest(&cl, &Cancel::new()).await.map_err(|e| user_message(&e));
            let _ = itx.send(Internal::Game(GameMsg::KnivesManifest(r, then_install)));
        });
    }

    fn knives_install(&mut self, m: knives::Manifest) {
        let cancel = Cancel::new();
        self.knives_cancel = Some(cancel.clone());
        self.knives.busy = Some(0.0);
        self.snapshot();
        let (itx, root) = (self.itx.clone(), self.game.root.clone());
        let done = Arc::new(AtomicU64::new(0));
        let last = Arc::new(AtomicU64::new(0));
        let (size, ptx) = (m.size.max(1), itx.clone());
        let progress: net::Progress = Arc::new(move |n| {
            let d = done.fetch_add(n, Ordering::Relaxed) + n;
            let pct = (d * 100 / size).min(100);
            if pct != last.swap(pct, Ordering::Relaxed) {
                let _ = ptx.send(Internal::Game(GameMsg::KnivesProgress(pct as f32 / 100.0)));
            }
        });
        self.spawn_task(async move {
            let cl = net::client();
            let r = knives::install(&cl, &root, &m, &cancel, &progress).await.map(|_| m.version).map_err(|e| user_message(&e));
            let _ = itx.send(Internal::Game(GameMsg::KnivesDone(r)));
        });
    }

    /// Notices from a sign-in refresh made for the look go to the log only (the launch path tells the player).
    fn quiet_notify(&self) -> super::super::play::Notify {
        let log = self.log.clone();
        Arc::new(move |_, t, d| log.info(&format!("{t}: {d}")))
    }

    /// Keep what a sign-in refresh made for the look returned (new tokens, or "sign in again").
    fn keep_account_update(&mut self, u: Option<super::super::play::AccountUpdate>) {
        use super::super::play::AccountUpdate;
        match u {
            Some(AccountUpdate::Refreshed { id, session }) => {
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
                self.snapshot();
            }
            Some(AccountUpdate::NeedsLogin { id }) => {
                self.accounts.update(&id, |a| a.needs_login = true);
                self.save_accounts();
                self.snapshot();
            }
            None => {}
        }
    }

    fn game_content(&mut self) {
        let (root, itx) = (self.game.root.clone(), self.itx.clone());
        self.spawn_task(async move {
            let r = tokio::task::spawn_blocking(move || {
                let worlds = worlds::list(&root.join("saves"), &worlds::backups_root(&root));
                (worlds, servers::list(&root), shots::list(&root))
            })
            .await;
            if let Ok((worlds, servers, shots)) = r {
                let _ = itx.send(Internal::Game(GameMsg::Content { worlds, servers, shots }));
            }
        });
    }

    pub(super) fn game_msg(&mut self, m: GameMsg) {
        match m {
            GameMsg::Content { worlds, servers, shots } => {
                for s in &servers {
                    if let Some(icon) = &s.icon {
                        self.server_icons.insert(s.addr.clone(), icon.clone());
                    }
                }
                self.servers = servers.clone();
                self.emit(Event::GameContent {
                    worlds,
                    servers: servers.into_iter().map(|s| (s.name, s.addr)).collect(),
                    shots: shots.into_iter().map(|s| (s.path, s.time)).collect(),
                });
            }
            GameMsg::Status(addr, r) => {
                if let Ok(st) = &r {
                    if let Some(f) = &st.favicon {
                        // the server's own icon wins over the one servers.dat kept
                        let fresh = self.server_icons.get(&addr) != Some(f);
                        self.server_icons.insert(addr.clone(), f.clone());
                        if fresh {
                            self.icon(IconSrc::Server(addr.clone()));
                        }
                    }
                }
                let r = r.map(|mut s| {
                    s.favicon = None;
                    s
                });
                self.emit(Event::ServerStatus { addr, status: r });
            }
            GameMsg::KnivesManifest(r, then_install) => match r {
                Ok(m) => {
                    self.knives.latest = Some(m.version);
                    self.knives_manifest = Some(m.clone());
                    self.snapshot();
                    if then_install {
                        self.knives_install(m);
                    }
                }
                Err(e) => {
                    if then_install {
                        self.notice(Level::Warning, "無法下載刀模組".into(), e);
                    }
                }
            },
            GameMsg::KnivesProgress(f) => {
                if self.knives.busy.is_some() {
                    self.knives.busy = Some(f);
                    self.snapshot();
                }
            }
            GameMsg::KnivesDone(r) => {
                self.knives_cancel = None;
                self.knives.busy = None;
                match r {
                    Ok(v) => {
                        // a fresh pack starts switched on
                        if knives::enabled(&self.game.root).is_none() {
                            let _ = knives::set_enabled(&self.game.root, true);
                        }
                        self.notice(Level::Info, "刀模組已就緒".into(), format!("CS2 刀模組第 {v} 版已安裝，在 26.3、26.2、1.8.9 的遊戲裡可以用。"));
                    }
                    Err(e) => self.notice(Level::Warning, "刀模組下載失敗".into(), e),
                }
                self.knives.installed = knives::installed(&self.game.root);
                self.knives.enabled = knives::enabled(&self.game.root).unwrap_or(false);
                self.snapshot();
            }
            GameMsg::Update(r, manual) => match r {
                Ok(Some(rel)) => {
                    let fresh = self.launcher_update.as_ref().map(|u| &u.version) != Some(&rel.version);
                    self.log.info(&format!("launcher {} is available", rel.version));
                    self.launcher_update = Some(rel.clone());
                    self.snapshot();
                    if fresh || manual {
                        self.notice(
                            Level::Info,
                            format!("有新版啟動器 {}", rel.version),
                            if rel.notes.is_empty() { "到「設定」→「關於」更新。".into() } else { rel.notes.clone() },
                        );
                    }
                }
                Ok(None) => {
                    if manual {
                        self.notice(Level::Info, "已是最新版本".into(), format!("S1mp1e 啟動器 {}", env!("CARGO_PKG_VERSION")));
                    }
                }
                Err(e) => {
                    if manual {
                        self.notice(Level::Warning, "無法檢查更新".into(), e);
                    } else {
                        self.log.warn(&format!("update check: {e}"));
                    }
                }
            },
            GameMsg::UpdateProgress(f) => {
                if self.launcher_update_busy.is_some() {
                    self.launcher_update_busy = Some(f);
                    self.snapshot();
                }
            }
            GameMsg::UpdateDone(r) => {
                self.launcher_update_busy = None;
                let started = r.and_then(|p| super::super::update::run(&p).map_err(|e| user_message(&e)));
                match started {
                    Ok(()) => {
                        self.log.info("launcher update started; closing");
                        self.emit(Event::Exit);
                    }
                    Err(e) => self.notice(Level::Warning, "更新失敗".into(), e),
                }
                self.snapshot();
            }
            GameMsg::Look(id, r, update) => {
                self.keep_account_update(update);
                match r {
                    Ok((p, tex)) => {
                        if let Some(rgba) = tex.as_deref().and_then(|t| skins::face(t, 96)) {
                            self.emit(Event::Icon { src: IconSrc::Face(id.clone()), rgba: Arc::new(rgba), size: 96 });
                        }
                        self.emit(Event::Look { id, capes: p.capes, slim: p.slim });
                    }
                    Err(e) => self.log.warn(&format!("account look: {e}")),
                }
            }
            GameMsg::LookChanged(id, r, update) => {
                self.keep_account_update(update);
                match r {
                    Ok(t) => {
                        self.notice(Level::Info, "外觀".into(), t);
                        self.game_command(Command::AccountLook(id));
                    }
                    Err(e) => self.notice(Level::Warning, "無法更換".into(), e),
                }
            }
            GameMsg::Done(title, r) => {
                match r {
                    Ok(t) => self.notice(Level::Info, format!("{title}完成"), t),
                    Err(e) => self.notice(Level::Warning, format!("無法{title}"), e),
                }
                self.game_content();
            }
        }
    }
}
