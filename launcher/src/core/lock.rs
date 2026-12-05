//! Cross-process locks: a lock file opened with no sharing (Windows frees it if the holder dies), with JSON inside
//! naming the launcher's PID and, for a version lock, the running game's PID — so a launcher started later (or after
//! this one closed with the game still open) can tell that the version is in use.

use super::net::{Cancel, Cancelled};
use anyhow::{bail, Result};
use serde::{Deserialize, Serialize};
use std::io::{Seek, Write};
use std::path::{Path, PathBuf};
use std::time::Duration;

#[derive(Serialize, Deserialize, Default, Clone, Debug, PartialEq)]
pub struct LockInfo {
    pub launcher_pid: u32,
    #[serde(default)]
    pub game_pid: Option<u32>,
    #[serde(default)]
    pub mc: String,
    #[serde(default)]
    pub since: u64,
}

pub struct FileLock {
    file: std::fs::File,
    path: PathBuf,
}

impl std::fmt::Debug for FileLock {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "FileLock({})", self.path.display())
    }
}

impl FileLock {
    /// Ok(None): another process holds it.
    pub fn try_acquire(path: &Path) -> std::io::Result<Option<FileLock>> {
        if let Some(dir) = path.parent() {
            std::fs::create_dir_all(dir)?;
        }
        let mut opts = std::fs::OpenOptions::new();
        opts.read(true).write(true).create(true).truncate(false);
        #[cfg(windows)]
        {
            use std::os::windows::fs::OpenOptionsExt;
            opts.share_mode(0);
        }
        match opts.open(path) {
            Ok(file) => Ok(Some(FileLock { file, path: path.to_path_buf() })),
            Err(e) if matches!(e.raw_os_error(), Some(32) | Some(33)) => Ok(None),
            Err(e) => Err(e),
        }
    }

    /// Wait (polling) until the lock is free, at most `max`.
    pub async fn acquire_wait(path: &Path, cancel: &Cancel, max: Duration) -> Result<FileLock> {
        let start = std::time::Instant::now();
        loop {
            if let Some(l) = FileLock::try_acquire(path)? {
                return Ok(l);
            }
            if cancel.is_cancelled() {
                return Err(Cancelled.into());
            }
            if start.elapsed() > max {
                bail!("等待 {} 逾時（另一個啟動器正在使用）", path.display());
            }
            tokio::time::sleep(Duration::from_millis(250)).await;
        }
    }

    pub fn write_info(&mut self, info: &LockInfo) -> std::io::Result<()> {
        let json = serde_json::to_vec(info).map_err(std::io::Error::other)?;
        self.file.set_len(0)?;
        self.file.rewind()?;
        self.file.write_all(&json)?;
        self.file.sync_data()
    }

    /// What the previous holder wrote (read through our own handle).
    pub fn info(&mut self) -> Option<LockInfo> {
        use std::io::Read;
        self.file.rewind().ok()?;
        let mut buf = Vec::new();
        self.file.read_to_end(&mut buf).ok()?;
        serde_json::from_slice(&buf).ok()
    }
}

/// Is `pid` a running Java process (javaw.exe / java.exe)?
pub fn java_alive(pid: u32) -> bool {
    process_image(pid).is_some_and(|img| {
        let lower = img.to_ascii_lowercase();
        lower.ends_with("\\javaw.exe") || lower.ends_with("\\java.exe")
    })
}

/// Full image path of a running process.
#[cfg(windows)]
pub fn process_image(pid: u32) -> Option<String> {
    use windows::core::PWSTR;
    use windows::Win32::Foundation::{CloseHandle, FALSE};
    use windows::Win32::System::Threading::{
        GetExitCodeProcess, OpenProcess, QueryFullProcessImageNameW, PROCESS_NAME_WIN32, PROCESS_QUERY_LIMITED_INFORMATION,
    };
    if pid == 0 {
        return None;
    }
    // SAFETY: query-only handle, closed before returning; buffers are local.
    unsafe {
        let h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, pid).ok()?;
        let mut code = 0u32;
        let alive = GetExitCodeProcess(h, &mut code).is_ok() && code == 259; // STILL_ACTIVE
        let mut buf = [0u16; 1024];
        let mut len = buf.len() as u32;
        let named = QueryFullProcessImageNameW(h, PROCESS_NAME_WIN32, PWSTR(buf.as_mut_ptr()), &mut len).is_ok();
        let _ = CloseHandle(h);
        (alive && named).then(|| String::from_utf16_lossy(&buf[..len as usize]))
    }
}

#[cfg(not(windows))]
pub fn process_image(_pid: u32) -> Option<String> {
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn exclusive_and_readable_when_free() {
        let d = super::super::util::tmp_dir("lock");
        let p = d.join("x.lock");
        let mut a = FileLock::try_acquire(&p).unwrap().expect("free");
        assert!(FileLock::try_acquire(&p).unwrap().is_none(), "held by the first handle");
        a.write_info(&LockInfo { launcher_pid: std::process::id(), game_pid: Some(42), mc: "26.3".into(), since: 1 }).unwrap();
        drop(a);
        let mut b = FileLock::try_acquire(&p).unwrap().expect("free again once dropped");
        let info = b.info().unwrap();
        assert_eq!(info.game_pid, Some(42));
        assert!(!java_alive(0));
        assert!(process_image(std::process::id()).is_some(), "this test process is alive");
        drop(b);
        let _ = std::fs::remove_dir_all(&d);
    }
}
