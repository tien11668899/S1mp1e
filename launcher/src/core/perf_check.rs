//! The pre-launch performance check. Borderless fullscreen (26.x's `exclusiveFullscreen:false` with `fullscreen:true`)
//! puts the Windows compositor on every frame: the player is asked before the launch whether to switch to exclusive
//! fullscreen (or never be asked again). After the game starts, running a laptop on battery and other programs keeping
//! the GPU busy are told as notes. Nothing here changes anything but the game's own options.txt, and only when asked.

use std::path::Path;

/// The options ask for borderless fullscreen (versions without `exclusiveFullscreen` are never flagged).
pub fn borderless(options: &[u8]) -> bool {
    let t = String::from_utf8_lossy(options);
    t.lines().any(|l| l.trim() == "fullscreen:true") && t.lines().any(|l| l.trim() == "exclusiveFullscreen:false")
}

/// Switch the file to exclusive fullscreen, every other line (and the line endings) kept. True when it changed.
pub fn make_exclusive(path: &Path) -> std::io::Result<bool> {
    let bytes = std::fs::read(path)?;
    let text = String::from_utf8_lossy(&bytes);
    if !text.contains("exclusiveFullscreen:false") {
        return Ok(false);
    }
    let out = text.replace("exclusiveFullscreen:false", "exclusiveFullscreen:true");
    super::util::write_atomic(path, out.as_bytes())?;
    Ok(true)
}

/// A laptop running on battery (Windows limits the GPU and CPU then).
#[cfg(windows)]
pub fn on_battery() -> bool {
    use windows::Win32::System::Power::{GetSystemPowerStatus, SYSTEM_POWER_STATUS};
    let mut s = SYSTEM_POWER_STATUS::default();
    // SAFETY: fills the struct it is given.
    unsafe { GetSystemPowerStatus(&mut s) }.is_ok() && s.ACLineStatus == 0 && s.BatteryFlag != 128
}

#[cfg(not(windows))]
pub fn on_battery() -> bool {
    false
}

/// Programs other than the game (and Windows' own compositor) using at least 3 % of the GPU's 3D or video-decode
/// engines: (name, percent), busiest first, from the "GPU Engine" performance counters sampled over half a second.
#[cfg(windows)]
pub fn gpu_hogs(skip: &[u32]) -> Vec<(String, f64)> {
    use std::collections::HashMap;
    use windows::core::{w, PCWSTR, PWSTR};
    use windows::Win32::Foundation::CloseHandle;
    use windows::Win32::System::Performance::{
        PdhAddEnglishCounterW, PdhCloseQuery, PdhCollectQueryData, PdhGetFormattedCounterArrayW, PdhOpenQueryW, PDH_FMT, PDH_FMT_COUNTERVALUE_ITEM_W,
    };
    use windows::Win32::System::Threading::{OpenProcess, QueryFullProcessImageNameW, PROCESS_NAME_WIN32, PROCESS_QUERY_LIMITED_INFORMATION};
    const PDH_MORE_DATA: u32 = 0x8000_07D2;
    // fmt (utilisation can pass 100 on a multi-engine GPU)
    let fmt = PDH_FMT(0x0000_0200 | 0x0000_8000);
    let mut by_pid: HashMap<u32, f64> = HashMap::new();
    // SAFETY: a PDH query opened, sampled and closed here; the item buffer is sized as PDH asks.
    unsafe {
        let mut q: isize = 0;
        if PdhOpenQueryW(PCWSTR::null(), 0, &mut q) != 0 {
            return Vec::new();
        }
        let mut c: isize = 0;
        if PdhAddEnglishCounterW(q, w!("\\GPU Engine(*)\\Utilization Percentage"), 0, &mut c) == 0 {
            let _ = PdhCollectQueryData(q);
            std::thread::sleep(std::time::Duration::from_millis(500));
            let _ = PdhCollectQueryData(q);
            let (mut size, mut count) = (0u32, 0u32);
            if PdhGetFormattedCounterArrayW(c, fmt, &mut size, &mut count, None) == PDH_MORE_DATA && size > 0 {
                let n = (size as usize).div_ceil(std::mem::size_of::<PDH_FMT_COUNTERVALUE_ITEM_W>());
                let mut buf: Vec<PDH_FMT_COUNTERVALUE_ITEM_W> = vec![std::mem::zeroed(); n];
                if PdhGetFormattedCounterArrayW(c, fmt, &mut size, &mut count, Some(buf.as_mut_ptr())) == 0 {
                    for item in buf.iter().take(count as usize) {
                        if item.FmtValue.CStatus != 0 {
                            continue;
                        }
                        let name = item.szName.to_string().unwrap_or_default();
                        if !(name.contains("engtype_3D") || name.contains("engtype_VideoDecode")) {
                            continue;
                        }
                        let Some(pid) = name.split("pid_").nth(1).and_then(|r| r.split('_').next()).and_then(|p| p.parse::<u32>().ok()) else { continue };
                        *by_pid.entry(pid).or_insert(0.0) += item.FmtValue.Anonymous.doubleValue;
                    }
                }
            }
        }
        let _ = PdhCloseQuery(q);
    }
    let me = std::process::id();
    let mut by_name: HashMap<String, f64> = HashMap::new();
    for (pid, v) in by_pid {
        if pid == me || skip.contains(&pid) || v < 0.5 {
            continue;
        }
        // SAFETY: a query handle opened and closed here; the buffer holds `len` UTF-16 units.
        let name = unsafe {
            let Ok(h) = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, false, pid) else { continue };
            let mut buf = [0u16; 520];
            let mut len = buf.len() as u32;
            let ok = QueryFullProcessImageNameW(h, PROCESS_NAME_WIN32, PWSTR(buf.as_mut_ptr()), &mut len).is_ok();
            let _ = CloseHandle(h);
            if !ok {
                continue;
            }
            String::from_utf16_lossy(&buf[..len as usize])
        };
        let stem = std::path::Path::new(&name).file_stem().map(|s| s.to_string_lossy().into_owned()).unwrap_or_default();
        if ["dwm", "csrss", "System", "javaw", "java", "s1mp1e"].iter().any(|s| stem.eq_ignore_ascii_case(s)) {
            continue;
        }
        *by_name.entry(stem).or_insert(0.0) += v;
    }
    let mut v: Vec<(String, f64)> = by_name.into_iter().filter(|(_, p)| *p >= 3.0).collect();
    v.sort_by(|a, b| b.1.total_cmp(&a.1));
    v
}

#[cfg(not(windows))]
pub fn gpu_hogs(_skip: &[u32]) -> Vec<(String, f64)> {
    Vec::new()
}

/// What to tell the player once the game runs (game pid `game`).
pub fn notes(game: u32) -> Vec<String> {
    let mut out = Vec::new();
    if on_battery() {
        out.push("筆電目前沒有插電：Windows 會限制效能，FPS 會明顯變低。".to_string());
    }
    let hogs = gpu_hogs(&[game]);
    if !hogs.is_empty() {
        let list: Vec<String> = hogs.iter().take(4).map(|(n, p)| format!("{n} {p:.0}%")).collect();
        out.push(format!("這些程式正在使用顯示卡，遊戲 FPS 會被分走：{}", list.join("、")));
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn borderless_is_found_and_switched() {
        assert!(borderless(b"version:4189\nfullscreen:true\nexclusiveFullscreen:false\n"));
        assert!(!borderless(b"fullscreen:true\nexclusiveFullscreen:true\n"));
        assert!(!borderless(b"fullscreen:false\nexclusiveFullscreen:false\n"));
        assert!(!borderless(b"fullscreen:true\n"));
        let d = crate::core::util::tmp_dir("perf-check");
        let f = d.join("options.txt");
        std::fs::write(&f, b"fov:0.5\r\nfullscreen:true\r\nexclusiveFullscreen:false\r\n").unwrap();
        assert!(make_exclusive(&f).unwrap());
        assert_eq!(std::fs::read(&f).unwrap(), b"fov:0.5\r\nfullscreen:true\r\nexclusiveFullscreen:true\r\n");
        assert!(!make_exclusive(&f).unwrap());
        let _ = std::fs::remove_dir_all(&d);
    }

    /// The counters answer on this machine (whatever they say).
    #[test]
    fn notes_can_be_read() {
        let _ = notes(0);
    }
}
