//! Opening folders and (redacted copies of) files with the Windows shell.

use anyhow::{anyhow, Result};
use std::path::Path;

#[cfg(windows)]
pub fn open(path: &Path) -> Result<()> {
    use windows::core::{w, HSTRING};
    use windows::Win32::UI::Shell::ShellExecuteW;
    use windows::Win32::UI::WindowsAndMessaging::SW_SHOWNORMAL;
    // SAFETY: ShellExecuteW with a NUL-terminated path and no window owner.
    let r = unsafe { ShellExecuteW(None, w!("open"), &HSTRING::from(path), None, None, SW_SHOWNORMAL) };
    if r.0 as isize > 32 {
        Ok(())
    } else {
        Err(anyhow!("無法開啟 {}（錯誤 {}）", path.display(), r.0 as isize))
    }
}

#[cfg(not(windows))]
pub fn open(path: &Path) -> Result<()> {
    Err(anyhow!("cannot open {}", path.display()))
}

/// Show a file selected in an Explorer window (`explorer.exe /select,<path>`): the file itself is never opened, so
/// a jar is not run.
#[cfg(windows)]
pub fn reveal(path: &Path) -> Result<()> {
    use windows::core::{w, HSTRING};
    use windows::Win32::UI::Shell::ShellExecuteW;
    use windows::Win32::UI::WindowsAndMessaging::SW_SHOWNORMAL;
    let abs = std::path::absolute(path)?;
    let s = abs.to_string_lossy().trim_start_matches(r"\\?\").replace('"', "");
    let params = HSTRING::from(format!("/select,\"{s}\""));
    // SAFETY: ShellExecuteW with NUL-terminated strings and no window owner.
    let r = unsafe { ShellExecuteW(None, w!("open"), w!("explorer.exe"), &params, None, SW_SHOWNORMAL) };
    if r.0 as isize > 32 {
        Ok(())
    } else {
        Err(anyhow!("無法顯示 {}（錯誤 {}）", path.display(), r.0 as isize))
    }
}

#[cfg(not(windows))]
pub fn reveal(path: &Path) -> Result<()> {
    Err(anyhow!("cannot show {}", path.display()))
}
