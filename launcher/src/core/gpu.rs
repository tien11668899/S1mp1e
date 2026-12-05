//! Windows' per-app graphics preference (Settings → System → Display → Graphics): a string value under
//! `HKCU\Software\Microsoft\DirectX\UserGpuPreferences` named by the program's full path, data like
//! `GpuPreference=2;` (0 = let Windows decide, 1 = power saving, 2 = high performance). Windows keeps other entries
//! in the same value (`SwapEffectUpgradeEnable=1;`), so only the GpuPreference entry is changed.

/// The value with `GpuPreference` set to `pref` (other entries kept, in their order).
pub fn with_pref(old: &str, pref: u8) -> String {
    let mut parts = others(old);
    parts.push(format!("GpuPreference={pref}"));
    parts.iter().map(|p| format!("{p};")).collect()
}

/// The value with its high-performance choice taken out: None when the value is not ours to change (no
/// `GpuPreference=2`), Some("") when nothing else is left (the value can be deleted).
pub fn without_high(old: &str) -> Option<String> {
    let high = old.split(';').map(str::trim).any(|p| p.eq_ignore_ascii_case("GpuPreference=2"));
    high.then(|| others(old).iter().map(|p| format!("{p};")).collect())
}

fn others(old: &str) -> Vec<String> {
    old.split(';').map(str::trim).filter(|p| !p.is_empty() && !p.to_ascii_lowercase().starts_with("gpupreference=")).map(String::from).collect()
}

#[cfg(windows)]
mod reg {
    use std::path::Path;
    use windows::core::HSTRING;
    use windows::Win32::Foundation::ERROR_FILE_NOT_FOUND;
    use windows::Win32::System::Registry::{RegDeleteKeyValueW, RegGetValueW, RegSetKeyValueW, HKEY_CURRENT_USER, REG_SZ, RRF_RT_REG_SZ};

    const KEY: &str = r"Software\Microsoft\DirectX\UserGpuPreferences";

    pub fn read(exe: &Path) -> std::io::Result<Option<String>> {
        let (key, name) = (HSTRING::from(KEY), HSTRING::from(exe.as_os_str()));
        let mut buf = vec![0u16; 1024];
        let mut len = (buf.len() * 2) as u32;
        // SAFETY: buf is valid for `len` bytes; the strings live for the call.
        let r = unsafe { RegGetValueW(HKEY_CURRENT_USER, &key, &name, RRF_RT_REG_SZ, None, Some(buf.as_mut_ptr().cast()), Some(&mut len)) };
        if r == ERROR_FILE_NOT_FOUND {
            return Ok(None);
        }
        r.ok().map_err(std::io::Error::other)?;
        let n = (len as usize / 2).saturating_sub(1).min(buf.len());
        Ok(Some(String::from_utf16_lossy(&buf[..n])))
    }

    pub fn write(exe: &Path, value: &str) -> std::io::Result<()> {
        let (key, name) = (HSTRING::from(KEY), HSTRING::from(exe.as_os_str()));
        let data: Vec<u16> = value.encode_utf16().chain(std::iter::once(0)).collect();
        // SAFETY: data is a NUL-terminated UTF-16 string of the given byte length.
        let r = unsafe { RegSetKeyValueW(HKEY_CURRENT_USER, &key, &name, REG_SZ.0, Some(data.as_ptr().cast()), (data.len() * 2) as u32) };
        r.ok().map_err(std::io::Error::other)
    }

    pub fn delete(exe: &Path) -> std::io::Result<()> {
        let (key, name) = (HSTRING::from(KEY), HSTRING::from(exe.as_os_str()));
        // SAFETY: plain strings for the call.
        let r = unsafe { RegDeleteKeyValueW(HKEY_CURRENT_USER, &key, &name) };
        if r == ERROR_FILE_NOT_FOUND {
            return Ok(());
        }
        r.ok().map_err(std::io::Error::other)
    }
}

/// Run `exe` on the high-performance GPU (`on`), or give the choice back to Windows when this launcher's
/// high-performance choice is what is there (`off`; a power-saving choice the player made is left alone).
/// Returns true when the value changed.
#[cfg(windows)]
pub fn apply(exe: &std::path::Path, on: bool) -> std::io::Result<bool> {
    let old = reg::read(exe)?;
    if on {
        let old = old.unwrap_or_default();
        // the player chose power saving for this Java in Windows: theirs to keep
        if old.split(';').map(str::trim).any(|p| p.eq_ignore_ascii_case("GpuPreference=1")) {
            return Ok(false);
        }
        let new = with_pref(&old, 2);
        if new == old {
            return Ok(false);
        }
        reg::write(exe, &new)?;
        return Ok(true);
    }
    match old.as_deref().and_then(without_high) {
        None => Ok(false),
        Some(rest) if rest.is_empty() => reg::delete(exe).map(|_| true),
        Some(rest) => reg::write(exe, &rest).map(|_| true),
    }
}

#[cfg(not(windows))]
pub fn apply(_exe: &std::path::Path, _on: bool) -> std::io::Result<bool> {
    Ok(false)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keeps_other_entries() {
        assert_eq!(with_pref("", 2), "GpuPreference=2;");
        assert_eq!(with_pref("SwapEffectUpgradeEnable=1;", 2), "SwapEffectUpgradeEnable=1;GpuPreference=2;");
        assert_eq!(with_pref("GpuPreference=1;SwapEffectUpgradeEnable=1;", 2), "SwapEffectUpgradeEnable=1;GpuPreference=2;");
        assert_eq!(without_high("GpuPreference=2;"), Some(String::new()));
        assert_eq!(without_high("SwapEffectUpgradeEnable=1;GpuPreference=2;"), Some("SwapEffectUpgradeEnable=1;".into()));
        // the player's own power-saving choice is not ours to undo
        assert_eq!(without_high("GpuPreference=1;"), None);
        assert_eq!(without_high(""), None);
    }
}
