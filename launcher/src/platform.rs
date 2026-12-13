//! Small Windows services the UI needs: the clipboard, opening a web link, the folder picker and the single-instance
//! guard (audit-02 §13: two launchers at once overwrote each other's settings).

use std::path::PathBuf;

/// The launcher window's class name: how a second start finds the first one's window (a title like "S1mp1e" also
/// matches an Explorer window of a folder with that name, or the old launcher's window).
pub const WINDOW_CLASS: &str = "S1mp1eLauncherWindow";

/// The window class and the single-instance mutex in use: a devtools run may set S1MP1E_INSTANCE to keep apart from
/// the launcher the player has open.
pub fn instance_names() -> (String, String) {
    let suffix = crate::dev::var("S1MP1E_INSTANCE").map(|s| format!("-{s}")).unwrap_or_default();
    (format!("{WINDOW_CLASS}{suffix}"), format!(r"Local\S1mp1e-Launcher-v2{suffix}"))
}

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
        FileOpenDialog, FileSaveDialog, IFileOpenDialog, IFileSaveDialog, IShellItem, ShellExecuteW, FOS_ALLOWMULTISELECT, FOS_FILEMUSTEXIST,
        FOS_FORCEFILESYSTEM, FOS_OVERWRITEPROMPT, FOS_PICKFOLDERS, SIGDN_FILESYSPATH,
    };
    use windows::Win32::UI::WindowsAndMessaging::{
        FindWindowW, IsHungAppWindow, IsIconic, MessageBoxW, SetForegroundWindow, ShowWindow, SystemParametersInfoW, IDYES, MB_ICONWARNING, MB_SETFOREGROUND,
        MB_YESNO, SPI_GETCLIENTAREAANIMATION, SW_RESTORE, SW_SHOW, SW_SHOWNORMAL, SYSTEM_PARAMETERS_INFO_UPDATE_FLAGS,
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

    /// Where to save a file: Windows' save dialog (`patterns` like "*.png", described as `kind`, `name` suggested,
    /// `extension` added when the name has none); None when it was cancelled.
    pub fn save_file(title: &str, kind: &str, patterns: &str, name: &str, extension: &str) -> Option<PathBuf> {
        let _com = Com::init();
        // SAFETY: as in `pick_folder`; the filter strings outlive the dialog that reads them.
        unsafe {
            let dlg: IFileSaveDialog = CoCreateInstance(&FileSaveDialog, None, CLSCTX_INPROC_SERVER).ok()?;
            let opts = dlg.GetOptions().ok()?;
            dlg.SetOptions(opts | FOS_FORCEFILESYSTEM | FOS_OVERWRITEPROMPT).ok()?;
            let _ = dlg.SetTitle(&HSTRING::from(title));
            let (k, spec) = (HSTRING::from(kind), HSTRING::from(patterns));
            let types = [windows::Win32::UI::Shell::Common::COMDLG_FILTERSPEC { pszName: PCWSTR(k.as_ptr()), pszSpec: PCWSTR(spec.as_ptr()) }];
            let _ = dlg.SetFileTypes(&types);
            let _ = dlg.SetFileName(&HSTRING::from(name));
            let _ = dlg.SetDefaultExtension(&HSTRING::from(extension));
            dlg.Show(HWND::default()).ok()?;
            let item: IShellItem = dlg.GetResult().ok()?;
            let p = item.GetDisplayName(SIGDN_FILESYSPATH).ok()?;
            let s = p.to_string().ok();
            CoTaskMemFree(Some(p.0 as *const _));
            s.map(PathBuf::from)
        }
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

    /// None when another launcher is already open: its window is brought to the front (restored if minimized). One
    /// that has stopped answering (Windows calls a window hung after 5 s without handling messages), or that never
    /// made its window, would keep every later start from opening: the player is asked whether to end it, and on yes
    /// it is ended and this start goes on.
    pub fn single_instance() -> Option<Instance> {
        let (class, mutex) = super::instance_names();
        for attempt in 0..2 {
            // SAFETY: a named mutex, owned by the returned guard or closed here.
            let h = unsafe { CreateMutexW(None, true, &HSTRING::from(mutex.as_str())) }.ok()?;
            // SAFETY: reads the calling thread's last error, set by CreateMutexW just above.
            if unsafe { GetLastError() } != ERROR_ALREADY_EXISTS {
                return Some(Instance(h));
            }
            // SAFETY: the handle just opened, closed once.
            unsafe {
                let _ = CloseHandle(h);
            }
            if attempt == 1 {
                return None;
            }
            // the other start may still be making its window
            let mut window = None;
            for _ in 0..30 {
                // SAFETY: a lookup by class name; no pointers are kept.
                if let Ok(hwnd) = unsafe { FindWindowW(&HSTRING::from(class.as_str()), PCWSTR::null()) } {
                    window = Some(hwnd);
                    break;
                }
                std::thread::sleep(std::time::Duration::from_millis(100));
            }
            match window {
                // SAFETY: the other launcher's window, only asked whether it answers, shown and brought forward.
                Some(hwnd) if !unsafe { IsHungAppWindow(hwnd) }.as_bool() => unsafe {
                    let _ = ShowWindow(hwnd, if IsIconic(hwnd).as_bool() { SW_RESTORE } else { SW_SHOW });
                    let _ = SetForegroundWindow(hwnd);
                    return None;
                },
                found => {
                    let ask = "S1mp1e 已經在執行，但沒有回應。\n\n要結束它，重新開啟 S1mp1e 嗎？";
                    // SAFETY: two strings that outlive the call; no owner window.
                    let answer = unsafe { MessageBoxW(HWND::default(), &HSTRING::from(ask), w!("S1mp1e"), MB_YESNO | MB_ICONWARNING | MB_SETFOREGROUND) };
                    if answer != IDYES || !end_other_launchers(found) {
                        return None;
                    }
                }
            }
        }
        None
    }

    /// End the launcher that does not answer: the one owning `window`, or — with no window — every other process of
    /// this same executable. True when they are gone.
    fn end_other_launchers(window: Option<HWND>) -> bool {
        use windows::Win32::System::ProcessStatus::EnumProcesses;
        use windows::Win32::System::Threading::{
            GetCurrentProcessId, OpenProcess, QueryFullProcessImageNameW, TerminateProcess, WaitForSingleObject, PROCESS_NAME_WIN32,
            PROCESS_QUERY_LIMITED_INFORMATION, PROCESS_SYNCHRONIZE, PROCESS_TERMINATE,
        };
        use windows::Win32::UI::WindowsAndMessaging::GetWindowThreadProcessId;
        let pids: Vec<u32> = match window {
            Some(hwnd) => {
                let mut pid = 0u32;
                // SAFETY: writes the owning process id into `pid`, which outlives the call.
                unsafe { GetWindowThreadProcessId(hwnd, Some(&mut pid)) };
                vec![pid]
            }
            None => {
                let Ok(me) = std::env::current_exe() else { return false };
                let mut all = vec![0u32; 4096];
                let mut bytes = 0u32;
                // SAFETY: `all` holds 4096 ids and its size in bytes is passed; `bytes` receives how many were written.
                if unsafe { EnumProcesses(all.as_mut_ptr(), (all.len() * 4) as u32, &mut bytes) }.is_err() {
                    return false;
                }
                all.truncate(bytes as usize / 4);
                // SAFETY: reads this process's id.
                let mine = unsafe { GetCurrentProcessId() };
                all.into_iter()
                    .filter(|&pid| pid != mine && pid != 0)
                    .filter(|&pid| {
                        // SAFETY: a query-only handle, closed below; the name buffer and its length are passed together.
                        unsafe {
                            let Ok(h) = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, false, pid) else { return false };
                            let mut buf = [0u16; 1024];
                            let mut len = buf.len() as u32;
                            let named = QueryFullProcessImageNameW(h, PROCESS_NAME_WIN32, windows::core::PWSTR(buf.as_mut_ptr()), &mut len).is_ok();
                            let _ = CloseHandle(h);
                            named && me == std::path::Path::new(&String::from_utf16_lossy(&buf[..len as usize]))
                        }
                    })
                    .collect()
            }
        };
        let mut ended = !pids.is_empty();
        for pid in pids.into_iter().filter(|&p| p != 0) {
            // SAFETY: a terminate + wait handle on the process the player agreed to end, closed once.
            unsafe {
                match OpenProcess(PROCESS_TERMINATE | PROCESS_SYNCHRONIZE, false, pid) {
                    Ok(h) => {
                        let gone = TerminateProcess(h, 1).is_ok() && WaitForSingleObject(h, 5000) == windows::Win32::Foundation::WAIT_OBJECT_0;
                        ended &= gone;
                        let _ = CloseHandle(h);
                    }
                    Err(_) => ended = false,
                }
            }
        }
        ended
    }

    /// The start-up picture, painted with GDI while the renderer is made on its own thread: the window in the
    /// appearance's background colour with the app icon in the middle.
    pub fn paint_splash(hwnd: isize, dark: bool, scale: f32) {
        use windows::Win32::Foundation::{COLORREF, LPARAM, RECT, WPARAM};
        use windows::Win32::Graphics::Gdi::{CreateSolidBrush, DeleteObject, FillRect, GetDC, ReleaseDC};
        use windows::Win32::UI::WindowsAndMessaging::{DrawIconEx, GetClientRect, SendMessageW, DI_NORMAL, HICON, ICON_SMALL, WM_GETICON};
        let hwnd = HWND(hwnd as *mut _);
        // SAFETY: GDI on this process's own window: its client rectangle, a device context released below, a brush
        // deleted below, and the icon the window was given (owned by the window, only drawn).
        unsafe {
            let mut rc = RECT::default();
            if GetClientRect(hwnd, &mut rc).is_err() {
                return;
            }
            let dc = GetDC(hwnd);
            if dc.is_invalid() {
                return;
            }
            // BGR: black, or iOS's grouped background (242, 242, 247)
            let brush = CreateSolidBrush(COLORREF(if dark { 0x0000_0000 } else { 0x00F7_F2F2 }));
            FillRect(dc, &rc, brush);
            let _ = DeleteObject(brush);
            let icon = SendMessageW(hwnd, WM_GETICON, WPARAM(ICON_SMALL as usize), LPARAM(0));
            if icon.0 != 0 {
                let side = (64.0 * scale).round() as i32;
                let (x, y) = ((rc.right - side) / 2, (rc.bottom - side) / 2);
                let _ = DrawIconEx(dc, x, y, HICON(icon.0 as *mut _), side, side, 0, None, DI_NORMAL);
            }
            ReleaseDC(hwnd, dc);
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
    pub fn save_file(_: &str, _: &str, _: &str, _: &str, _: &str) -> Option<PathBuf> {
        None
    }
    pub struct Instance;
    pub fn single_instance() -> Option<Instance> {
        Some(Instance)
    }
    pub fn paint_splash(_: isize, _: bool, _: f32) {}
}

pub use imp::{
    clipboard_text, fatal, open_url, paint_splash, pick_files, pick_folder, reduce_motion, relaunched_outside_redirection_guard, save_file, set_clipboard_text,
    single_instance, title_bar_dark,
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
