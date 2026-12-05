//! Screenshots: `<game>\screenshots`, this launcher's instances' and the old launcher's instances' `screenshots`
//! folders, newest first (at most 120). Only listed here; the UI asks for thumbnails (`IconSrc::File`) and opens them.

use std::path::{Path, PathBuf};

#[derive(Clone, Debug, PartialEq)]
pub struct Shot {
    pub path: PathBuf,
    /// Unix seconds (the file's modified time)
    pub time: u64,
}

pub const MAX: usize = 120;

pub fn list(game_root: &Path) -> Vec<Shot> {
    let mut dirs = vec![game_root.join("screenshots")];
    for root in [game_root.join("s1mp1e").join("instances"), game_root.join("instances")] {
        if let Ok(rd) = std::fs::read_dir(&root) {
            dirs.extend(rd.flatten().map(|e| e.path().join("screenshots")));
        }
    }
    let mut out: Vec<Shot> = Vec::new();
    for d in dirs {
        let Ok(rd) = std::fs::read_dir(&d) else { continue };
        for e in rd.flatten() {
            let p = e.path();
            if !p.extension().is_some_and(|x| x.eq_ignore_ascii_case("png")) {
                continue;
            }
            let Ok(meta) = e.metadata() else { continue };
            if !meta.is_file() {
                continue;
            }
            let time = meta.modified().ok().and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok()).map_or(0, |d| d.as_secs());
            out.push(Shot { path: p, time });
        }
    }
    // the same picture reached through a junction is listed once
    out.sort_by(|a, b| b.time.cmp(&a.time).then(a.path.cmp(&b.path)));
    out.dedup_by(|a, b| a.time == b.time && a.path.file_name() == b.path.file_name());
    out.truncate(MAX);
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn newest_first_from_every_folder() {
        let d = crate::core::util::tmp_dir("shots");
        let a = d.join("screenshots");
        let b = d.join("s1mp1e").join("instances").join("26.3").join("screenshots");
        std::fs::create_dir_all(&a).unwrap();
        std::fs::create_dir_all(&b).unwrap();
        std::fs::write(a.join("old.png"), b"p").unwrap();
        std::fs::write(a.join("notes.txt"), b"t").unwrap();
        std::thread::sleep(std::time::Duration::from_millis(1100));
        std::fs::write(b.join("new.PNG"), b"p").unwrap();
        let l = list(&d);
        let names: Vec<String> = l.iter().map(|s| s.path.file_name().unwrap().to_string_lossy().into_owned()).collect();
        assert_eq!(names, vec!["new.PNG", "old.png"]);
        let _ = std::fs::remove_dir_all(&d);
    }
}
