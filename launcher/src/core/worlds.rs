//! The worlds in the shared `saves` folder: what level.dat says about each (name, mode, version, last played), its
//! icon and size; backups as zips in `<game>\s1mp1e-backups\worlds\<folder>_<yyyyMMdd-HHmmss>.zip` (session.lock
//! left out); and a restore that never overwrites — it unpacks into a staging folder and renames the world in place
//! to "<folder> (還原前 <time>)" first. A world the game has open (its session.lock is held) is neither backed up nor
//! restored.

use super::nbt::{self, Tag};
use super::util;
use anyhow::{anyhow, bail, Context, Result};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};

#[derive(Clone, Debug, Default, PartialEq)]
pub struct World {
    /// the folder under saves\
    pub folder: String,
    pub name: String,
    /// 0 survival, 1 creative, 2 adventure, 3 spectator
    pub mode: u8,
    pub hardcore: bool,
    /// the game version that last saved it ("1.21.1"), empty when level.dat does not say
    pub version: String,
    /// Unix seconds
    pub last_played: u64,
    pub icon: Option<PathBuf>,
    pub size: u64,
    pub in_use: bool,
    /// its backups, newest first: (zip, Unix seconds, bytes)
    pub backups: Vec<(PathBuf, u64, u64)>,
}

pub fn backups_root(game_root: &Path) -> PathBuf {
    game_root.join("s1mp1e-backups").join("worlds")
}

/// Every world in `saves` (newest played first), with its backups from `backups`.
pub fn list(saves: &Path, backups: &Path) -> Vec<World> {
    let Ok(rd) = std::fs::read_dir(saves) else { return Vec::new() };
    let all_backups = list_backups(backups);
    let mut out: Vec<World> = rd
        .flatten()
        .filter(|e| e.file_type().is_ok_and(|t| t.is_dir()))
        .filter_map(|e| {
            let folder = e.file_name().to_string_lossy().into_owned();
            if folder.starts_with('.') {
                return None;
            }
            let dir = e.path();
            let level = std::fs::read(dir.join("level.dat")).ok().and_then(|b| nbt::parse_gzip(&b, 64 << 20))?;
            let data = level.get("Data")?;
            let icon = dir.join("icon.png");
            Some(World {
                name: data.get("LevelName").and_then(Tag::str).filter(|s| !s.trim().is_empty()).unwrap_or(&folder).to_string(),
                mode: data.get("GameType").and_then(Tag::int).unwrap_or(0).clamp(0, 3) as u8,
                hardcore: data.get("hardcore").and_then(Tag::int).unwrap_or(0) != 0,
                version: data.get("Version").and_then(|v| v.get("Name")).and_then(Tag::str).unwrap_or("").to_string(),
                last_played: (data.get("LastPlayed").and_then(Tag::int).unwrap_or(0).max(0) / 1000) as u64,
                icon: icon.is_file().then_some(icon),
                size: dir_size(&dir),
                in_use: in_use(&dir),
                backups: all_backups.iter().filter(|(f, _, _, _)| *f == folder).map(|(_, p, t, s)| (p.clone(), *t, *s)).collect(),
                folder,
            })
        })
        .collect();
    out.sort_by_key(|w| std::cmp::Reverse(w.last_played));
    out
}

/// (folder, zip, Unix seconds, bytes) of every backup, newest first.
fn list_backups(backups: &Path) -> Vec<(String, PathBuf, u64, u64)> {
    let Ok(rd) = std::fs::read_dir(backups) else { return Vec::new() };
    let mut v: Vec<(String, PathBuf, u64, u64)> = rd
        .flatten()
        .filter_map(|e| {
            let name = e.file_name().to_string_lossy().into_owned();
            let folder = backup_folder(&name)?;
            let meta = e.metadata().ok()?;
            let t = meta.modified().ok()?.duration_since(std::time::UNIX_EPOCH).ok()?.as_secs();
            Some((folder, e.path(), t, meta.len()))
        })
        .collect();
    v.sort_by_key(|b| std::cmp::Reverse(b.2));
    v
}

/// "<folder>_<yyyyMMdd-HHmmss>.zip" → folder.
fn backup_folder(zip_name: &str) -> Option<String> {
    let stem = zip_name.strip_suffix(".zip")?;
    let (folder, stamp) = stem.rsplit_once('_')?;
    (stamp.len() == 15 && stamp.as_bytes()[8] == b'-' && !folder.is_empty()).then(|| folder.to_string())
}

/// Bytes under `dir` (stops counting after 200 000 files).
pub fn dir_size(dir: &Path) -> u64 {
    let mut total = 0u64;
    let mut files = 0u32;
    let mut stack = vec![dir.to_path_buf()];
    while let Some(d) = stack.pop() {
        let Ok(rd) = std::fs::read_dir(&d) else { continue };
        for e in rd.flatten() {
            let Ok(t) = e.file_type() else { continue };
            if t.is_dir() {
                stack.push(e.path());
            } else if t.is_file() {
                total += e.metadata().map(|m| m.len()).unwrap_or(0);
                files += 1;
                if files > 200_000 {
                    return total;
                }
            }
        }
    }
    total
}

/// The game holds session.lock open while the world is loaded.
pub fn in_use(dir: &Path) -> bool {
    let lock = dir.join("session.lock");
    if !lock.is_file() {
        return false;
    }
    #[cfg(windows)]
    {
        use std::os::windows::fs::OpenOptionsExt;
        // no sharing: fails while the game has it open
        std::fs::OpenOptions::new().read(true).share_mode(0).open(&lock).is_err()
    }
    #[cfg(not(windows))]
    {
        false
    }
}

/// The folder under `saves`, checked: a plain name of an existing world.
fn world_dir(saves: &Path, folder: &str) -> Result<PathBuf> {
    if !util::plain_file_name(folder) {
        bail!("世界資料夾名稱不正確");
    }
    let dir = saves.join(folder);
    if !dir.join("level.dat").is_file() {
        bail!("找不到世界「{folder}」");
    }
    Ok(dir)
}

/// Zip `folder` into `backups` as "<folder>_<stamp>.zip". Returns the zip.
pub fn backup(saves: &Path, backups: &Path, folder: &str, stamp: &str) -> Result<PathBuf> {
    let dir = world_dir(saves, folder)?;
    if in_use(&dir) {
        bail!("「{folder}」正在遊戲裡開著，先離開這個世界再備份");
    }
    std::fs::create_dir_all(backups)?;
    let dest = backups.join(format!("{folder}_{stamp}.zip"));
    let tmp = util::temp_sibling(&dest, "zip");
    let result = (|| -> Result<()> {
        let mut zw = zip::ZipWriter::new(std::io::BufWriter::new(std::fs::File::create(&tmp)?));
        let opts = zip::write::SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated).large_file(true);
        let mut stack = vec![dir.clone()];
        let mut buf = vec![0u8; 1 << 16];
        while let Some(d) = stack.pop() {
            for e in std::fs::read_dir(&d)?.flatten() {
                let p = e.path();
                let t = e.file_type()?;
                let rel = p.strip_prefix(&dir).map_err(|_| anyhow!("bad path"))?.to_string_lossy().replace('\\', "/");
                if t.is_dir() {
                    stack.push(p);
                    continue;
                }
                if !t.is_file() || rel == "session.lock" {
                    continue;
                }
                zw.start_file(format!("{folder}/{rel}"), opts)?;
                let mut f = std::fs::File::open(&p).with_context(|| format!("無法讀取 {}", p.display()))?;
                loop {
                    let n = f.read(&mut buf)?;
                    if n == 0 {
                        break;
                    }
                    zw.write_all(&buf[..n])?;
                }
            }
        }
        zw.finish()?.flush()?;
        Ok(())
    })();
    if let Err(e) = result {
        let _ = std::fs::remove_file(&tmp);
        return Err(e);
    }
    util::rename_retry(&tmp, &dest)?;
    Ok(dest)
}

/// Put a backup back: unpack it next to the worlds, set the world in place aside as "<folder> (還原前 <stamp>)",
/// then move the unpacked one in. Returns the folder.
pub fn restore(saves: &Path, backups: &Path, zip_path: &Path, stamp: &str) -> Result<String> {
    // only this launcher's backups
    let name = zip_path.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
    let folder = backup_folder(&name).filter(|f| util::plain_file_name(f)).ok_or_else(|| anyhow!("這不是 S1mp1e 的世界備份"))?;
    if !util::same_path(zip_path.parent().unwrap_or(Path::new("")), backups) {
        bail!("這不是 S1mp1e 的世界備份");
    }
    let target = saves.join(&folder);
    if target.exists() && in_use(&target) {
        bail!("「{folder}」正在遊戲裡開著，先離開這個世界再還原");
    }
    let staging = saves.join(format!(".s1restore-{stamp}"));
    let _ = std::fs::remove_dir_all(&staging);
    std::fs::create_dir_all(&staging)?;
    let result = (|| -> Result<()> {
        let mut zip = zip::ZipArchive::new(std::io::BufReader::new(std::fs::File::open(zip_path)?)).context("備份檔損毀")?;
        if zip.len() > 500_000 {
            bail!("備份裡的檔案太多");
        }
        let mut total = 0u64;
        for i in 0..zip.len() {
            let mut e = zip.by_index(i)?;
            let Some(rel) = e.enclosed_name() else { continue };
            // entries are "<folder>/<path>"
            let Ok(inner) = rel.strip_prefix(&folder) else { continue };
            if inner.as_os_str().is_empty() {
                continue;
            }
            let out = staging.join(inner);
            if e.is_dir() {
                std::fs::create_dir_all(&out)?;
                continue;
            }
            total += e.size();
            if total > 64 << 30 {
                bail!("備份解開後太大");
            }
            if let Some(parent) = out.parent() {
                std::fs::create_dir_all(parent)?;
            }
            std::io::copy(&mut e, &mut std::fs::File::create(&out)?)?;
        }
        if !staging.join("level.dat").is_file() {
            bail!("備份裡沒有 level.dat");
        }
        Ok(())
    })();
    if let Err(e) = result {
        let _ = std::fs::remove_dir_all(&staging);
        return Err(e);
    }
    if target.exists() {
        util::rename_retry(&target, &saves.join(format!("{folder} (還原前 {stamp})")))?;
    }
    util::rename_retry(&staging, &target)?;
    Ok(folder)
}

/// Local time as "yyyyMMdd-HHmmss" (backup names).
pub fn stamp() -> String {
    #[cfg(windows)]
    {
        // SAFETY: GetLocalTime only writes the struct it is given.
        let t = unsafe { windows::Win32::System::SystemInformation::GetLocalTime() };
        format!("{:04}{:02}{:02}-{:02}{:02}{:02}", t.wYear, t.wMonth, t.wDay, t.wHour, t.wMinute, t.wSecond)
    }
    #[cfg(not(windows))]
    {
        format!("{}", util::now_secs())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::core::nbt::tests::{b, c, i, l, root, s};

    fn gz(bytes: &[u8]) -> Vec<u8> {
        let mut e = flate2::write::GzEncoder::new(Vec::new(), flate2::Compression::fast());
        e.write_all(bytes).unwrap();
        e.finish().unwrap()
    }

    fn make_world(saves: &Path, folder: &str, name: &str, played_ms: i64) {
        let d = saves.join(folder);
        std::fs::create_dir_all(d.join("region")).unwrap();
        let level = root(&[(
            "Data",
            c(&[("LevelName", s(name)), ("GameType", i(1)), ("hardcore", b(0)), ("LastPlayed", l(played_ms)), ("Version", c(&[("Name", s("1.21.1"))]))]),
        )]);
        std::fs::write(d.join("level.dat"), gz(&level)).unwrap();
        std::fs::write(d.join("region").join("r.0.0.mca"), vec![7u8; 5000]).unwrap();
        std::fs::write(d.join("session.lock"), b"x").unwrap();
    }

    #[test]
    fn list_backup_restore() {
        let d = util::tmp_dir("worlds");
        let (saves, bk) = (d.join("saves"), d.join("backups"));
        make_world(&saves, "New World", "我的世界", 2_000_000);
        make_world(&saves, "Old", "Old", 1_000_000);
        std::fs::create_dir_all(saves.join("not a world")).unwrap();
        let w = list(&saves, &bk);
        assert_eq!(w.len(), 2);
        assert_eq!(
            (w[0].folder.as_str(), w[0].name.as_str(), w[0].mode, w[0].version.as_str(), w[0].last_played),
            ("New World", "我的世界", 1, "1.21.1", 2000)
        );
        assert!(w[0].size >= 5000 && !w[0].in_use);

        let zip = backup(&saves, &bk, "New World", "20261205-120000").unwrap();
        assert_eq!(zip.file_name().unwrap().to_string_lossy(), "New World_20261205-120000.zip");
        assert_eq!(list(&saves, &bk)[0].backups.len(), 1);
        // the world changes, then the backup comes back; the changed one is kept aside
        std::fs::write(saves.join("New World").join("region").join("r.0.0.mca"), b"changed").unwrap();
        assert_eq!(restore(&saves, &bk, &zip, "20261205-130000").unwrap(), "New World");
        assert_eq!(std::fs::read(saves.join("New World").join("region").join("r.0.0.mca")).unwrap().len(), 5000);
        assert!(!saves.join("New World").join("session.lock").exists());
        assert_eq!(std::fs::read(saves.join("New World (還原前 20261205-130000)").join("region").join("r.0.0.mca")).unwrap(), b"changed");
        // only backups from the backup folder, by name
        assert!(restore(&saves, &bk, &d.join("New World_20261205-120000.zip"), "x").is_err());
        assert!(backup(&saves, &bk, "..", "x").is_err());
        assert!(backup(&saves, &bk, "missing", "x").is_err());
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn backup_names() {
        assert_eq!(backup_folder("New World_20261205-120000.zip").as_deref(), Some("New World"));
        assert_eq!(backup_folder("a_b_20261205-120000.zip").as_deref(), Some("a_b"));
        assert_eq!(backup_folder("x.zip"), None);
        assert_eq!(backup_folder("x_2026.zip"), None);
    }
}
