//! The 世界 tab's state: the worlds (存檔), the player's servers with how each answered, and the screenshots.
//! Asked for when the tab first shows (and again after a backup or restore); servers are pinged once per listing.

use crate::core::servers::Status;
use crate::core::worlds::World;
use std::collections::HashMap;
use std::path::PathBuf;

#[derive(Default)]
pub struct WorldState {
    /// 0 存檔, 1 伺服器, 2 截圖
    pub tab: u8,
    pub worlds: Vec<World>,
    /// (name, address)
    pub servers: Vec<(String, String)>,
    /// address → its answer (absent: still asking)
    pub status: HashMap<String, Result<Status, String>>,
    /// (path, Unix seconds), newest first
    pub shots: Vec<(PathBuf, u64)>,
    /// a listing was asked for and has not come back yet
    pub waiting: bool,
    /// a listing came back at least once
    pub loaded: bool,
}

/// "1.2 GB", "350 MB", "12 KB".
pub fn size_text(bytes: u64) -> String {
    let b = bytes as f64;
    if b >= 1024.0 * 1024.0 * 1024.0 {
        format!("{:.1} GB", b / (1024.0 * 1024.0 * 1024.0))
    } else if b >= 1024.0 * 1024.0 {
        format!("{:.0} MB", b / (1024.0 * 1024.0))
    } else {
        format!("{:.0} KB", (b / 1024.0).max(1.0))
    }
}

pub fn mode_name(mode: u8, hardcore: bool) -> &'static str {
    if hardcore {
        return "極限";
    }
    match mode {
        1 => "創造",
        2 => "冒險",
        3 => "旁觀",
        _ => "生存",
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sizes_and_modes() {
        assert_eq!(size_text(1536 * 1024 * 1024), "1.5 GB");
        assert_eq!(size_text(350 * 1024 * 1024), "350 MB");
        assert_eq!(size_text(10), "1 KB");
        assert_eq!(mode_name(1, false), "創造");
        assert_eq!(mode_name(0, true), "極限");
    }
}
