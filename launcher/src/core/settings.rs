//! Player settings in `<data>\settings.json`: read with retries, written atomically (temp + rename, retried), never
//! holding a secret. A missing file means defaults; a file that cannot be read or parsed is reported and left exactly
//! where it is — the first save after that keeps a copy (`settings.json.corrupt-<time>`) before replacing it.

use super::util;
use super::Settings;
use std::path::{Path, PathBuf};

#[derive(Debug)]
pub enum Loaded {
    Missing,
    Ok(Settings),
    /// the file exists but could not be read or parsed: defaults are used and the file is left in place
    Broken(String),
}

pub fn load(path: &Path) -> Loaded {
    match util::read_retry(path) {
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Loaded::Missing,
        Err(e) => Loaded::Broken(format!("無法讀取 {}：{e}", path.display())),
        Ok(bytes) => {
            let text = String::from_utf8_lossy(&bytes);
            let text = text.trim_start_matches('\u{feff}');
            match serde_json::from_str::<Settings>(text) {
                Ok(s) => Loaded::Ok(s),
                Err(e) => Loaded::Broken(format!("{} 格式錯誤（第 {} 行）：{e}", path.display(), e.line())),
            }
        }
    }
}

/// Writes settings; remembers whether a broken file has to be kept aside before the first save.
pub struct Store {
    pub path: PathBuf,
    keep_broken: bool,
}

impl Store {
    pub fn new(path: PathBuf) -> Store {
        Store { path, keep_broken: false }
    }

    /// The file on disk is broken: keep a copy of it before it is replaced.
    pub fn mark_broken(&mut self) {
        self.keep_broken = true;
    }

    /// Save atomically. Returns the path of the copy kept of a broken file, if one was made.
    pub fn save(&mut self, s: &Settings) -> std::io::Result<Option<PathBuf>> {
        let mut kept = None;
        if self.keep_broken && self.path.exists() {
            let copy = self.path.with_file_name(format!("settings.json.corrupt-{}", util::now_secs()));
            std::fs::copy(&self.path, &copy)?;
            kept = Some(copy);
        }
        let json = serde_json::to_vec_pretty(s).map_err(std::io::Error::other)?;
        util::write_atomic(&self.path, &json)?;
        self.keep_broken = false;
        Ok(kept)
    }
}

/// Bring loaded or received settings into range. Returns what was corrected (Traditional Chinese, for a notice).
pub fn sanitize(s: &mut Settings, max_memory: u32, known_version: impl Fn(&str) -> bool) -> Vec<String> {
    let mut notes = Vec::new();
    let mem = util::clamp_memory(s.memory_mb, max_memory);
    if mem != s.memory_mb {
        notes.push(format!("記憶體 {} MB 超出這台電腦可用的範圍，已改為 {mem} MB", s.memory_mb));
        s.memory_mb = mem;
    }
    if !known_version(&s.version) {
        notes.push(format!("不支援的版本「{}」，已改為 {}", s.version, super::versions::DEFAULT));
        s.version = super::versions::DEFAULT.into();
    }
    if let Some(dir) = &s.game_dir {
        if dir.as_os_str().is_empty() {
            s.game_dir = None;
        } else if !dir.is_absolute() {
            notes.push(format!("遊戲資料夾必須是完整路徑：{}，已改回預設", dir.display()));
            s.game_dir = None;
        }
    }
    notes
}

#[cfg(test)]
mod tests {
    use super::super::{AfterLaunch, Appearance, GraphicsApi, JavaChoice};
    use super::*;

    #[test]
    fn round_trip() {
        let d = util::tmp_dir("settings");
        let p = d.join("settings.json");
        assert!(matches!(load(&p), Loaded::Missing));
        let s = Settings {
            version: "1.21.1".into(),
            memory_mb: 6144,
            java: JavaChoice::Custom(PathBuf::from(r"C:\Java\jdk-21\bin\javaw.exe")),
            graphics: GraphicsApi::Vulkan,
            game_dir: Some(PathBuf::from(r"D:\Games\.minecraft")),
            after_launch: AfterLaunch::Hide,
            perf_pack: false,
            jvm_args: "-XX:+UseG1GC -Dx=\"a b\"".into(),
            appearance: Appearance::Dark,
            mod_betas: true,
            translate: false,
            priority: crate::core::Priority::High,
            gpu_high_performance: false,
            resolution: Some([1920, 1080]),
            glass: false,
            discord: false,
            accent: crate::core::Accent::Green,
            reduce_transparency: true,
            fullscreen_check: false,
            tips_seen: 1,
            promo_closed: "26.4".into(),
        };
        let mut store = Store::new(p.clone());
        assert!(store.save(&s).unwrap().is_none());
        match load(&p) {
            Loaded::Ok(back) => assert_eq!(back, s),
            other => panic!("{other:?}"),
        }
        // fields missing from an older file take their defaults
        std::fs::write(&p, r#"{"memory_mb": 3072}"#).unwrap();
        match load(&p) {
            Loaded::Ok(back) => {
                assert_eq!(back.memory_mb, 3072);
                assert_eq!(back.version, "26.3");
            }
            other => panic!("{other:?}"),
        }
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn broken_file_is_reported_left_in_place_and_kept_on_save() {
        let d = util::tmp_dir("settings-bad");
        let p = d.join("settings.json");
        std::fs::write(&p, b"{ \"memory_mb\": -5, oops").unwrap();
        let msg = match load(&p) {
            Loaded::Broken(m) => m,
            other => panic!("{other:?}"),
        };
        assert!(msg.contains("格式錯誤"), "{msg}");
        assert_eq!(std::fs::read(&p).unwrap(), b"{ \"memory_mb\": -5, oops", "never renamed or rewritten by a read");
        let mut store = Store::new(p.clone());
        store.mark_broken();
        let kept = store.save(&Settings::default()).unwrap().expect("a copy of the broken file");
        assert_eq!(std::fs::read(&kept).unwrap(), b"{ \"memory_mb\": -5, oops");
        assert!(matches!(load(&p), Loaded::Ok(_)));
        assert!(store.save(&Settings::default()).unwrap().is_none(), "only the first save keeps a copy");
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn sanitize_clamps_and_resets() {
        let mut s = Settings { memory_mb: 999_999, version: "9.9".into(), ..Settings::default() };
        let notes = sanitize(&mut s, 15360, |v| v == "26.3");
        assert_eq!(s.memory_mb, 15360);
        assert_eq!(s.version, "26.3");
        assert_eq!(notes.len(), 2);
        let mut s = Settings { memory_mb: 100, game_dir: Some(PathBuf::from("relative")), ..Settings::default() };
        sanitize(&mut s, 15360, |_| true);
        assert_eq!(s.memory_mb, 1024);
        assert_eq!(s.game_dir, None);
    }
}
