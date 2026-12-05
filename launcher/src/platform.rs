//! Small Windows services the UI needs: the clipboard, opening a web link, the folder picker and the single-instance
//! guard (audit-02 §13: two launchers at once overwrote each other's settings).

use std::path::PathBuf;

/// The launcher window's class name: how a second start finds the first one's window (a title like "S1mp1e" also
/// matches an Explorer window of a folder with that name, or the old launcher's window).
pub const WINDOW_CLASS: &str = "S1mp1eLauncherWindow";

#[cfg(windows)]
mod imp {
    use super::PathBuf;
    use windows::core::{w, HSTRING, PCWSTR};
    use windows::Win32::Foundation::{CloseHandle, GetLastError, GlobalFree, ERROR_ALREADY_EXISTS, HANDLE, HGLOBAL, HWND};
    use windows::Win32::System::Com::{CoCreateInstance, CoInitializeEx, CoTaskMemFree, CoUninitialize, CLSCTX_INPROC_SERVER, COINIT_APARTMENTTHREADED};
    use windows::Win32::System::DataExchange::{CloseClipboard, EmptyClipboard, GetClipboardData, OpenClipboard, SetClipboardData};
    use windows::Win32::System::Memory::{GlobalAlloc, GlobalLock, GlobalSize, GlobalUnlock, GMEM_MOVEABLE};
    use windows::Win32::System::Ole::CF_UNICODETEXT;
    use windows::Win32::System::Threading::CreateMutexW;
    use windows::Win32::UI::Shell::{
        FileOpenDialog, IFileOpenDialog, IShellItem, ShellExecuteW, FOS_ALLOWMULTISELECT, FOS_FILEMUSTEXIST, FOS_FORCEFILESYSTEM, FOS_PICKFOLDERS,
        SIGDN_FILESYSPATH,
    };
    use windows::Win32::UI::WindowsAndMessaging::{
        FindWindowW, IsIconic, SetForegroundWindow, ShowWindow, SystemParametersInfoW, SPI_GETCLIENTAREAANIMATION, SW_RESTORE, SW_SHOW, SW_SHOWNORMAL,
        SYSTEM_PARAMETERS_INFO_UPDATE_FLAGS,
    };

    /// Longest clipboard text taken (UTF-16 units).
    const CLIPBOARD_MAX: usize = 1 << 16;

    /// Dark or light title bar (DWMWA_USE_IMMERSIVE_DARK_MODE), matching the UI.
    pub fn title_bar_dark(hwnd: isize, dark: bool) {
        use windows::Win32::Graphics::Dwm::{DwmSetWindowAttribute, DWMWA_USE_IMMERSIVE_DARK_MODE};
        let on = windows::Win32::Foundation::BOOL(dark as i32);
        // SAFETY: `hwnd` is this process's live window; `on` is the 4-byte BOOL the attribute takes and outlives the call.
        unsafe {
            let _ = DwmSetWindowAttribute(HWND(hwnd as *mut _), DWMWA_USE_IMMERSIVE_DARK_MODE, &on as *const _ as *const _, 4);
        }
    }

    /// Started with Redirection Guard (an installer runs with it, and its children inherit it): a fresh copy is
    /// started through Explorer, as the Start menu would, and true is returned (this one should exit). The game would
    /// inherit the guard too and then could not open the saves / resourcepacks junctions of its folder.
    pub fn relaunched_outside_redirection_guard() -> bool {
        use windows::Win32::System::Threading::{GetCurrentProcess, GetProcessMitigationPolicy, ProcessRedirectionTrustPolicy};
        let mut flags = 0u32;
        // SAFETY: the policy struct for ProcessRedirectionTrustPolicy is one u32 of flags, which `flags` is.
        let read = unsafe {
            GetProcessMitigationPolicy(GetCurrentProcess(), ProcessRedirectionTrustPolicy, &mut flags as *mut u32 as *mut _, std::mem::size_of::<u32>())
        };
        // bit 0: EnforceRedirectionTrust
        if read.is_err() || flags & 1 == 0 {
            return false;
        }
        let Ok(exe) = std::env::current_exe() else { return false };
        let explorer = std::env::var_os("WINDIR").map_or_else(|| PathBuf::from(r"C:\Windows"), PathBuf::from).join("explorer.exe");
        std::process::Command::new(explorer).arg(exe).spawn().is_ok()
    }

    /// A blocking error message (the launcher cannot go on); used before or instead of the window.
    pub fn fatal(text: &str) {
        use windows::Win32::UI::WindowsAndMessaging::{MessageBoxW, MB_ICONERROR, MB_OK, MB_SETFOREGROUND};
        // SAFETY: two strings that outlive the call; no owner window.
        unsafe {
            MessageBoxW(HWND::default(), &HSTRING::from(text), w!("S1mp1e"), MB_OK | MB_ICONERROR | MB_SETFOREGROUND);
        }
    }

    /// Windows' "Show animations in Windows" is off.
    pub fn reduce_motion() -> bool {
        let mut on = windows::Win32::Foundation::BOOL(1);
        // SAFETY: SPI_GETCLIENTAREAANIMATION writes one BOOL into `on`, which outlives the call.
        unsafe {
            let _ = SystemParametersInfoW(SPI_GETCLIENTAREAANIMATION, 0, Some(&mut on as *mut _ as *mut _), SYSTEM_PARAMETERS_INFO_UPDATE_FLAGS(0));
        }
        !on.as_bool()
    }

    pub fn clipboard_text() -> Option<String> {
        // SAFETY: the clipboard is opened and closed here; its text block is read only while locked, never past the
        // size the system reports for it, and copied out before it is unlocked.
        unsafe {
            OpenClipboard(HWND::default()).ok()?;
            let text = (|| {
                let h = GetClipboardData(CF_UNICODETEXT.0 as u32).ok()?;
                let hg = HGLOBAL(h.0);
                let p = GlobalLock(hg) as *const u16;
                if p.is_null() {
                    return None;
                }
                let cap = (GlobalSize(hg) / 2).min(CLIPBOARD_MAX);
                let mut n = 0usize;
                while n < cap && *p.add(n) != 0 {
                    n += 1;
                }
                let s = String::from_utf16_lossy(std::slice::from_raw_parts(p, n));
                let _ = GlobalUnlock(hg);
                Some(s)
            })();
            let _ = CloseClipboard();
            text
        }
    }

    pub fn set_clipboard_text(s: &str) {
        let wide: Vec<u16> = s.encode_utf16().chain(std::iter::once(0)).collect();
        // SAFETY: the block is allocated for exactly `wide`, written while locked; the clipboard owns it once
        // SetClipboardData succeeds, otherwise it is freed here.
        unsafe {
            if OpenClipboard(HWND::default()).is_err() {
                return;
            }
            let _ = EmptyClipboard();
            if let Ok(hg) = GlobalAlloc(GMEM_MOVEABLE, wide.len() * 2) {
                let p = GlobalLock(hg) as *mut u16;
                let placed = !p.is_null() && {
                    std::ptr::copy_nonoverlapping(wide.as_ptr(), p, wide.len());
                    let _ = GlobalUnlock(hg);
                    SetClipboardData(CF_UNICODETEXT.0 as u32, HANDLE(hg.0)).is_ok()
                };
                if !placed {
                    let _ = GlobalFree(hg);
                }
            }
            let _ = CloseClipboard();
        }
    }

    /// Opens an https link on the hosts `allowed_url` accepts in the default browser; anything else is refused (some
    /// addresses come from network replies, so they are never trusted to be what they say).
    pub fn open_url(url: &str) {
        if !super::allowed_url(url) {
            return;
        }
        // SAFETY: plain strings that outlive the call.
        unsafe {
            ShellExecuteW(HWND::default(), w!("open"), &HSTRING::from(url), PCWSTR::null(), PCWSTR::null(), SW_SHOWNORMAL);
        }
    }

    /// COM for a file dialog on this thread, released again when it was this call that started it.
    struct Com(bool);

    impl Com {
        fn init() -> Com {
            // SAFETY: plain call; S_OK / S_FALSE (already started here) are balanced by Drop, other results are not.
            Com(unsafe { CoInitializeEx(None, COINIT_APARTMENTTHREADED) }.is_ok())
        }
    }

    impl Drop for Com {
        fn drop(&mut self) {
            if self.0 {
                // SAFETY: balances the successful CoInitializeEx in `init` on this thread.
                unsafe { CoUninitialize() };
            }
        }
    }

    pub fn pick_folder(title: &str) -> Option<PathBuf> {
        let _com = Com::init();
        // SAFETY: the dialog and the shell item are COM objects the windows crate releases on drop; the path string
        // the shell hands out is copied, then freed with CoTaskMemFree as its documentation asks.
        unsafe {
            let dlg: IFileOpenDialog = CoCreateInstance(&FileOpenDialog, None, CLSCTX_INPROC_SERVER).ok()?;
            let opts = dlg.GetOptions().ok()?;
            dlg.SetOptions(opts | FOS_PICKFOLDERS | FOS_FORCEFILESYSTEM).ok()?;
            let _ = dlg.SetTitle(&HSTRING::from(title));
            dlg.Show(HWND::default()).ok()?;
            let item: IShellItem = dlg.GetResult().ok()?;
            let p = item.GetDisplayName(SIGDN_FILESYSPATH).ok()?;
            let s = p.to_string().ok();
            CoTaskMemFree(Some(p.0 as *const _));
            s.map(PathBuf::from)
        }
    }

    /// Pick one or more files (`patterns` like "*.jar;*.mrpack;*.zip", described as `kind`).
    pub fn pick_files(title: &str, kind: &str, patterns: &str) -> Vec<PathBuf> {
        let mut out = Vec::new();
        let _com = Com::init();
        // SAFETY: as in `pick_folder`; the filter strings outlive the dialog that reads them.
        unsafe {
            let Ok(dlg) = CoCreateInstance::<_, IFileOpenDialog>(&FileOpenDialog, None, CLSCTX_INPROC_SERVER) else { return out };
            let Ok(opts) = dlg.GetOptions() else { return out };
            if dlg.SetOptions(opts | FOS_ALLOWMULTISELECT | FOS_FORCEFILESYSTEM | FOS_FILEMUSTEXIST).is_err() {
                return out;
            }
            let _ = dlg.SetTitle(&HSTRING::from(title));
            let (name, spec) = (HSTRING::from(kind), HSTRING::from(patterns));
            let types = [windows::Win32::UI::Shell::Common::COMDLG_FILTERSPEC { pszName: PCWSTR(name.as_ptr()), pszSpec: PCWSTR(spec.as_ptr()) }];
            let _ = dlg.SetFileTypes(&types);
            if dlg.Show(HWND::default()).is_err() {
                return out;
            }
            let Ok(items) = dlg.GetResults() else { return out };
            let n = items.GetCount().unwrap_or(0);
            for i in 0..n {
                let Ok(item) = items.GetItemAt(i) else { continue };
                let Ok(p) = item.GetDisplayName(SIGDN_FILESYSPATH) else { continue };
                if let Ok(s) = p.to_string() {
                    out.push(PathBuf::from(s));
                }
                CoTaskMemFree(Some(p.0 as *const _));
            }
        }
        out
    }

    pub struct Instance(HANDLE);

    impl Drop for Instance {
        fn drop(&mut self) {
            // SAFETY: the mutex handle this guard owns, closed once.
            unsafe {
                let _ = CloseHandle(self.0);
            }
        }
    }

    /// None when another launcher is already open (that window is brought to the front, restored if minimized).
    pub fn single_instance() -> Option<Instance> {
        // SAFETY: a named mutex owned by the returned guard; the window found by class name belongs to the other
        // launcher and is only shown and brought forward.
        unsafe {
            let h = CreateMutexW(None, true, w!("Local\\S1mp1e-Launcher-v2")).ok()?;
            if GetLastError() == ERROR_ALREADY_EXISTS {
                if let Ok(hwnd) = FindWindowW(&HSTRING::from(super::WINDOW_CLASS), PCWSTR::null()) {
                    let _ = ShowWindow(hwnd, if IsIconic(hwnd).as_bool() { SW_RESTORE } else { SW_SHOW });
                    let _ = SetForegroundWindow(hwnd);
                }
                let _ = CloseHandle(h);
                return None;
            }
            Some(Instance(h))
        }
    }
}

/// https only, on the hosts the launcher links to: Microsoft's sign-in pages, Modrinth project pages and the source
/// / issue pages projects name there (GitHub, GitLab).
pub fn allowed_url(url: &str) -> bool {
    let Some(rest) = url.strip_prefix("https://") else { return false };
    let host = rest.split(['/', '?', '#']).next().unwrap_or("").to_ascii_lowercase();
    if host.contains('@') || host.contains(':') {
        return false;
    }
    ["microsoft.com", "live.com", "microsoftonline.com", "modrinth.com", "github.com", "gitlab.com"]
        .iter()
        .any(|d| host == *d || host.ends_with(&format!(".{d}")))
}

#[cfg(not(windows))]
mod imp {
    use super::PathBuf;
    pub fn reduce_motion() -> bool {
        false
    }
    pub fn title_bar_dark(_: isize, _: bool) {}
    pub fn clipboard_text() -> Option<String> {
        None
    }
    pub fn set_clipboard_text(_: &str) {}
    pub fn fatal(_: &str) {}
    pub fn relaunched_outside_redirection_guard() -> bool {
        false
    }
    pub fn open_url(_: &str) {}
    pub fn pick_files(_: &str, _: &str, _: &str) -> Vec<PathBuf> {
        Vec::new()
    }
    pub fn pick_folder(_: &str) -> Option<PathBuf> {
        None
    }
    pub struct Instance;
    pub fn single_instance() -> Option<Instance> {
        Some(Instance)
    }
}

pub use imp::{
    clipboard_text, fatal, open_url, pick_files, pick_folder, reduce_motion, relaunched_outside_redirection_guard, set_clipboard_text, single_instance,
    title_bar_dark,
};

#[cfg(test)]
mod tests {
    #[test]
    fn only_microsoft_sign_in_pages_open() {
        assert!(super::allowed_url("https://www.microsoft.com/link"));
        assert!(super::allowed_url("https://login.live.com/oauth20_remoteconnect.srf"));
        assert!(!super::allowed_url("http://www.microsoft.com/link"));
        assert!(!super::allowed_url("https://microsoft.com.evil.example/link"));
        assert!(!super::allowed_url("https://evil.example/?microsoft.com"));
        assert!(!super::allowed_url("https://user@evil.example"));
        assert!(!super::allowed_url("https://www.microsoft.com:444/link"));
        assert!(!super::allowed_url("file:///C:/Windows/System32/calc.exe"));
        assert!(super::allowed_url("https://modrinth.com/mod/sodium"));
        assert!(super::allowed_url("https://github.com/CaffeineMC/sodium"));
        assert!(!super::allowed_url("https://modrinth.com.evil.example/mod/x"));
    }
}
