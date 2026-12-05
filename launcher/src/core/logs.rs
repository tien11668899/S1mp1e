//! The launcher's own logs under `<data>\logs\`: `launcher.log` (size cap, rotated into `launcher.1.log` …) and one
//! `game.log` per launch (the previous launches kept as `game.1.log` …, each capped). Every line is redacted first.

use super::redact::Redactor;
use std::fs::{File, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};

/// `base.log` → `base.1.log` → … → `base.<keep>.log` (the oldest is dropped).
pub fn rotate(path: &Path, keep: usize) {
    let numbered = |n: usize| -> PathBuf {
        let stem = path.file_stem().map(|s| s.to_string_lossy().into_owned()).unwrap_or_default();
        let ext = path.extension().map(|s| s.to_string_lossy().into_owned()).unwrap_or_else(|| "log".into());
        path.with_file_name(format!("{stem}.{n}.{ext}"))
    };
    if keep == 0 {
        let _ = std::fs::remove_file(path);
        return;
    }
    let _ = std::fs::remove_file(numbered(keep));
    for n in (1..keep).rev() {
        let _ = std::fs::rename(numbered(n), numbered(n + 1));
    }
    let _ = std::fs::rename(path, numbered(1));
}

/// Local wall-clock time as `YYYY-MM-DD HH:MM:SS`.
pub fn timestamp() -> String {
    #[cfg(windows)]
    {
        #[repr(C)]
        #[derive(Default)]
        struct SystemTime {
            year: u16,
            month: u16,
            day_of_week: u16,
            day: u16,
            hour: u16,
            minute: u16,
            second: u16,
            millis: u16,
        }
        #[link(name = "kernel32")]
        extern "system" {
            fn GetLocalTime(t: *mut SystemTime);
        }
        let mut t = SystemTime::default();
        // SAFETY: GetLocalTime fills the SYSTEMTIME it is given.
        unsafe { GetLocalTime(&mut t) };
        format!("{:04}-{:02}-{:02} {:02}:{:02}:{:02}", t.year, t.month, t.day, t.hour, t.minute, t.second)
    }
    #[cfg(not(windows))]
    {
        format!("{}", super::util::now_secs())
    }
}

pub struct RotatingLog {
    path: PathBuf,
    max: u64,
    keep: usize,
    file: Option<File>,
    size: u64,
    /// stop writing once `max` is reached (game logs) instead of rotating
    cap_only: bool,
    capped: bool,
}

impl RotatingLog {
    /// Append to `path`, rotating whenever it grows past `max` bytes.
    pub fn open(path: PathBuf, max: u64, keep: usize) -> RotatingLog {
        let mut log = RotatingLog { path, max, keep, file: None, size: 0, cap_only: false, capped: false };
        log.reopen();
        if log.size >= log.max {
            log.roll();
        }
        log
    }

    /// A fresh file for one game session: the previous ones are rotated away, and writing stops at `max` bytes.
    pub fn fresh(path: PathBuf, max: u64, keep: usize) -> RotatingLog {
        if path.exists() {
            rotate(&path, keep);
        }
        let mut log = RotatingLog { path, max, keep, file: None, size: 0, cap_only: true, capped: false };
        log.reopen();
        log
    }

    fn reopen(&mut self) {
        if let Some(dir) = self.path.parent() {
            let _ = std::fs::create_dir_all(dir);
        }
        self.file = OpenOptions::new().create(true).append(true).open(&self.path).ok();
        self.size = std::fs::metadata(&self.path).map(|m| m.len()).unwrap_or(0);
    }

    fn roll(&mut self) {
        self.file = None;
        rotate(&self.path, self.keep);
        self.reopen();
    }

    /// Write one already-redacted line.
    pub fn write_line(&mut self, line: &str) {
        if self.capped {
            return;
        }
        if self.size + line.len() as u64 + 1 > self.max {
            if self.cap_only {
                if let Some(f) = self.file.as_mut() {
                    let _ = f.write_all("[S1mp1e] log size limit reached; further output is not recorded\n".as_bytes());
                }
                self.capped = true;
                return;
            }
            self.roll();
        }
        if let Some(f) = self.file.as_mut() {
            // one write with its newline: a process ending right after it (closed for an update, say) cannot leave
            // a line without its end, and two processes appending at once cannot interleave inside a line
            let mut buf = Vec::with_capacity(line.len() + 1);
            buf.extend_from_slice(line.as_bytes());
            buf.push(b'\n');
            if f.write_all(&buf).is_ok() {
                self.size += buf.len() as u64;
            }
        }
    }

    pub fn flush(&mut self) {
        if let Some(f) = self.file.as_mut() {
            let _ = f.flush();
        }
    }
}

/// The launcher log, shared by every thread. Cheap to clone.
#[derive(Clone)]
pub struct Logger {
    inner: Arc<Mutex<Option<RotatingLog>>>,
    redactor: Arc<Mutex<Redactor>>,
}

impl Logger {
    pub fn open(dir: &Path) -> Logger {
        let log = RotatingLog::open(dir.join("launcher.log"), 2 * 1024 * 1024, 3);
        Logger { inner: Arc::new(Mutex::new(Some(log))), redactor: Arc::new(Mutex::new(Redactor::new())) }
    }

    /// Exact secrets to remove from everything logged from now on (tokens in use).
    pub fn add_secret(&self, s: &str) {
        if let Ok(mut r) = self.redactor.lock() {
            r.add_secret(s);
        }
    }

    pub fn redactor(&self) -> Redactor {
        self.redactor.lock().map(|r| r.clone()).unwrap_or_default()
    }

    pub fn info(&self, msg: &str) {
        self.write("INFO", msg);
    }
    pub fn warn(&self, msg: &str) {
        self.write("WARN", msg);
    }
    pub fn error(&self, msg: &str) {
        self.write("ERROR", msg);
    }

    fn write(&self, level: &str, msg: &str) {
        let clean = self.redactor().redact(msg);
        if let Ok(mut g) = self.inner.lock() {
            if let Some(log) = g.as_mut() {
                for (i, line) in clean.lines().enumerate() {
                    if i == 0 {
                        log.write_line(&format!("{} [{level}] {line}", timestamp()));
                    } else {
                        log.write_line(&format!("    {line}"));
                    }
                }
                log.flush();
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rotation_keeps_the_newest_files() {
        let d = super::super::util::tmp_dir("logs");
        let p = d.join("launcher.log");
        let mut log = RotatingLog::open(p.clone(), 100, 2);
        for i in 0..30 {
            log.write_line(&format!("line number {i:04}"));
        }
        log.flush();
        assert!(p.exists() && d.join("launcher.1.log").exists() && d.join("launcher.2.log").exists());
        assert!(!d.join("launcher.3.log").exists(), "only `keep` old files");
        assert!(std::fs::metadata(&p).unwrap().len() <= 100);
        let last = std::fs::read_to_string(&p).unwrap();
        assert!(last.contains("line number 0029"));

        let g = d.join("game.log");
        std::fs::write(&g, "old session\n").unwrap();
        let mut game = RotatingLog::fresh(g.clone(), 64, 3);
        for _ in 0..10 {
            game.write_line("0123456789");
        }
        game.flush();
        assert_eq!(std::fs::read_to_string(d.join("game.1.log")).unwrap(), "old session\n");
        let text = std::fs::read_to_string(&g).unwrap();
        assert!(text.contains("size limit") && text.len() < 200, "{text}");
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn logger_redacts() {
        let d = super::super::util::tmp_dir("logger");
        let l = Logger::open(&d);
        l.add_secret("super-secret-token-value");
        l.info("start --accessToken abcdefghijkl and super-secret-token-value");
        let text = std::fs::read_to_string(d.join("launcher.log")).unwrap();
        assert!(!text.contains("abcdefghijkl") && !text.contains("super-secret"), "{text}");
        let _ = std::fs::remove_dir_all(&d);
    }
}
