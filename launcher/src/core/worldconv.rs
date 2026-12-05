//! 「轉換版本」: a converted copy of a world for another version (26.3, 26.2 or 1.21.1), made by tools/worldconv
//! (`worldconv.jar`) running on the installed 26.3's own classpath — its DataFixerUpper knows every older format. The
//! copy goes next to the world as "<folder> (<version>)"; the original is never touched, and a failed conversion
//! leaves nothing behind. The converter's log is kept next to the copy only when it fails.

use super::launch;
use super::paths::Game;
use anyhow::{anyhow, bail, Result};
use std::io::BufRead;
use std::path::PathBuf;

/// The versions a world can be converted to.
pub const TARGETS: [&str; 3] = ["26.3", "26.2", "1.21.1"];

/// worldconv.jar: next to the launcher when installed, `tools\worldconv\build\` in a source checkout above it.
pub fn jar() -> Option<PathBuf> {
    let exe = std::env::current_exe().ok()?;
    let dir = exe.parent()?;
    let installed = dir.join("worldconv.jar");
    if installed.is_file() {
        return Some(installed);
    }
    dir.ancestors().take(6).map(|d| d.join("tools").join("worldconv").join("build").join("worldconv.jar")).find(|p| p.is_file())
}

/// Convert `saves\<folder>` for `to`; `progress(done, total)` follows the converter. Returns the copy's folder.
pub fn convert(game: &Game, folder: &str, to: &str, progress: &dyn Fn(u64, u64)) -> Result<String> {
    if !TARGETS.contains(&to) {
        bail!("不能轉換成 {to}");
    }
    if !super::util::plain_file_name(folder) {
        bail!("世界資料夾名稱不正確");
    }
    let saves = game.root.join("saves");
    let src = saves.join(folder);
    if !src.join("level.dat").is_file() {
        bail!("找不到世界「{folder}」");
    }
    if super::worlds::in_use(&src) {
        bail!("「{folder}」正在遊戲裡開著，先離開這個世界再轉換");
    }
    let (merged, libs) = launch::resolve(game, "26.3").map_err(|_| anyhow!("轉換世界需要先安裝 26.3（在「開始遊戲」選 26.3 下載一次）"))?;
    let java = game.runtime(&merged.java.component).join("bin").join("java.exe");
    if !java.is_file() {
        bail!("轉換世界需要先安裝 26.3（在「開始遊戲」選 26.3 下載一次）");
    }
    let jar = jar().ok_or_else(|| anyhow!("找不到世界轉換元件 worldconv.jar"))?;
    let mut cp: Vec<String> = libs.iter().filter(|f| f.extract.is_none()).map(|f| f.path.display().to_string()).collect();
    cp.push(game.version_jar(&merged.base_id).display().to_string());
    cp.push(jar.display().to_string());
    // a free name for the copy
    let mut name = format!("{folder} ({to})");
    let mut n = 2;
    while saves.join(&name).exists() {
        name = format!("{folder} ({to}) {n}");
        n += 1;
    }
    let dst = saves.join(&name);
    // not with_extension: "World (1.21.1)" would lose ".1)" as its "extension"
    let log = saves.join(format!("{name}.worldconv.log"));
    let mut cmd = std::process::Command::new(&java);
    cmd.arg("-Xmx4G").arg("-cp").arg(cp.join(";")).arg("dev.s1mp1e.worldconv.Main").arg("convert").arg(&src).arg(&dst).arg(to);
    cmd.stdout(std::process::Stdio::piped()).stdin(std::process::Stdio::null());
    if let Ok(f) = std::fs::File::create(&log) {
        cmd.stderr(f);
    }
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        cmd.creation_flags(0x0800_0000); // CREATE_NO_WINDOW
    }
    let mut child = cmd.spawn().map_err(|e| anyhow!("無法啟動 Java：{e}"))?;
    let mut done = false;
    let mut err = None;
    if let Some(out) = child.stdout.take() {
        for line in std::io::BufReader::new(out).lines().map_while(Result::ok) {
            if let Some(rest) = line.strip_prefix("PROGRESS ") {
                let mut it = rest.split_whitespace().filter_map(|x| x.parse::<u64>().ok());
                if let (Some(a), Some(b)) = (it.next(), it.next()) {
                    progress(a, b);
                }
            } else if line.starts_with("DONE ") {
                done = true;
            } else if let Some(m) = line.strip_prefix("ERR ") {
                err = Some(m.to_string());
            }
        }
    }
    let ok = child.wait().map(|s| s.success()).unwrap_or(false) && done;
    if ok {
        let _ = std::fs::remove_file(&log);
        Ok(name)
    } else {
        let _ = std::fs::remove_dir_all(&dst);
        Err(anyhow!("轉換失敗：{}（詳細記錄：{}）", err.unwrap_or_else(|| "轉換程式沒有完成".into()), log.display()))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn refuses_what_it_cannot_do() {
        let d = crate::core::util::tmp_dir("worldconv");
        let g = Game::new(d.clone());
        assert!(convert(&g, "x", "1.8.9", &|_, _| {}).is_err());
        assert!(convert(&g, "..", "26.3", &|_, _| {}).is_err());
        assert!(convert(&g, "missing", "26.3", &|_, _| {}).unwrap_err().to_string().contains("找不到世界"));
        let _ = std::fs::remove_dir_all(&d);
    }
}
