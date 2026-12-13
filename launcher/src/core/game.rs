//! The game process: javaw.exe without a console, in a job object (so a stop ends the whole tree), its output read
//! as bytes (invalid UTF-8 never stops the reader), log4j XML events turned back into plain lines, redacted, written
//! to the launcher's game log; the game window watched through the Windows API (never by parsing output); the exit
//! classified from the exit code, the run time and the evidence files the game or the JVM left.

use super::logs::RotatingLog;
use super::redact::Redactor;
use super::Outcome;
use anyhow::{anyhow, Context, Result};
use std::collections::VecDeque;
use std::io::{BufRead, BufReader, Read};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime};

/// What to start.
#[derive(Clone, Debug)]
pub struct Start {
    pub mc: String,
    pub java: PathBuf,
    pub args: Vec<String>,
    pub cwd: PathBuf,
    pub env: Vec<(String, String)>,
    /// the instance folder (crash-reports\ is searched there)
    pub instance: PathBuf,
    /// CreateProcess priority-class flag (Settings::priority)
    pub priority: u32,
    /// told where the player is as the game's log shows it (Discord)
    pub scene: Option<SceneFn>,
}

/// Where the player is, as the game's log tells it.
#[derive(Clone, Debug, PartialEq)]
pub enum Scene {
    Menu,
    Single,
    /// joined a server ("host:port" as the log names it)
    Multi(String),
}

#[derive(Clone)]
pub struct SceneFn(pub Arc<dyn Fn(Scene) + Send + Sync>);

impl std::fmt::Debug for SceneFn {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("SceneFn")
    }
}

/// The scene a log line announces: "Connecting to host, port", "Starting integrated minecraft server", "Stopping server".
pub fn scene_of(line: &str) -> Option<Scene> {
    if let Some(rest) = line.split("Connecting to ").nth(1) {
        let mut parts = rest.split(',').map(str::trim);
        let host = parts.next().unwrap_or("").to_string();
        let port = parts.next().unwrap_or("").trim_end_matches(|c: char| !c.is_ascii_digit()).to_string();
        if !host.is_empty() {
            return Some(Scene::Multi(if port.is_empty() || port == "25565" { host } else { format!("{host}:{port}") }));
        }
    }
    if line.contains("Starting integrated minecraft server") {
        return Some(Scene::Single);
    }
    if line.contains("Stopping server") {
        return Some(Scene::Menu);
    }
    None
}

#[derive(Clone, Debug)]
pub struct Exit {
    pub mc: String,
    pub outcome: Outcome,
    pub summary: String,
    pub report: Option<PathBuf>,
    pub code: Option<i32>,
    pub ran: Duration,
    /// from the game's window appearing to the end (zero when no window was seen)
    pub played: Duration,
    pub window_seen: bool,
    /// every hs_err file this run left (redacted in place afterwards)
    pub hs_err: Vec<PathBuf>,
}

pub struct Running {
    pub pid: u32,
    job: Option<Arc<job::Job>>,
    stop: Arc<AtomicBool>,
}

// ------------------------------------------------------------------------------------------------- job objects

#[cfg(windows)]
mod job {
    use std::ffi::c_void;
    #[link(name = "kernel32")]
    extern "system" {
        fn CreateJobObjectW(attributes: *const c_void, name: *const u16) -> *mut c_void;
        fn AssignProcessToJobObject(job: *mut c_void, process: *mut c_void) -> i32;
        fn TerminateJobObject(job: *mut c_void, exit_code: u32) -> i32;
    }

    pub struct Job(*mut c_void);
    // SAFETY: a job handle is a kernel handle usable from any thread.
    unsafe impl Send for Job {}
    // SAFETY: the handle is only passed to the kernel's job calls, which are safe to make from several threads.
    unsafe impl Sync for Job {}

    impl Job {
        pub fn new() -> Option<Job> {
            // SAFETY: an anonymous job object with default security.
            let h = unsafe { CreateJobObjectW(std::ptr::null(), std::ptr::null()) };
            (!h.is_null()).then_some(Job(h))
        }
        pub fn assign(&self, process: *mut c_void) -> bool {
            // SAFETY: both handles are valid for the duration of the call.
            unsafe { AssignProcessToJobObject(self.0, process) != 0 }
        }
        pub fn terminate(&self) -> bool {
            // SAFETY: ends every process in the job.
            unsafe { TerminateJobObject(self.0, 1) != 0 }
        }
    }

    impl Drop for Job {
        fn drop(&mut self) {
            // SAFETY: closing our own handle; the processes keep running (no kill-on-close limit is set).
            unsafe {
                let _ = windows::Win32::Foundation::CloseHandle(windows::Win32::Foundation::HANDLE(self.0));
            }
        }
    }
}

#[cfg(not(windows))]
mod job {
    pub struct Job;
    impl Job {
        pub fn new() -> Option<Job> {
            None
        }
        pub fn assign(&self, _p: *mut std::ffi::c_void) -> bool {
            false
        }
        pub fn terminate(&self) -> bool {
            false
        }
    }
}

/// End one process (no tree).
pub fn kill_pid(pid: u32) {
    #[cfg(windows)]
    {
        use windows::Win32::Foundation::{CloseHandle, FALSE};
        use windows::Win32::System::Threading::{OpenProcess, TerminateProcess, PROCESS_TERMINATE};
        // SAFETY: terminate-only handle, closed right away.
        unsafe {
            if let Ok(h) = OpenProcess(PROCESS_TERMINATE, FALSE, pid) {
                let _ = TerminateProcess(h, 1);
                let _ = CloseHandle(h);
            }
        }
    }
    #[cfg(not(windows))]
    let _ = pid;
}

/// Wait up to `ms` for `pid` to end. True if it ended (or cannot be found).
fn wait_pid(pid: u32, ms: u32) -> bool {
    #[cfg(windows)]
    {
        use windows::Win32::Foundation::{CloseHandle, FALSE, WAIT_TIMEOUT};
        use windows::Win32::System::Threading::{OpenProcess, WaitForSingleObject, PROCESS_SYNCHRONIZE};
        // SAFETY: synchronize-only handle, closed right away.
        unsafe {
            let Ok(h) = OpenProcess(PROCESS_SYNCHRONIZE, FALSE, pid) else { return true };
            let r = WaitForSingleObject(h, ms);
            let _ = CloseHandle(h);
            r != WAIT_TIMEOUT
        }
    }
    #[cfg(not(windows))]
    {
        let _ = (pid, ms);
        true
    }
}

/// Visible top-level windows owned by `pid`.
#[cfg(windows)]
fn windows_of(pid: u32) -> Vec<isize> {
    use windows::Win32::Foundation::{BOOL, HWND, LPARAM, TRUE};
    use windows::Win32::UI::WindowsAndMessaging::{EnumWindows, GetWindowThreadProcessId, IsWindowVisible};
    struct Ctx {
        pid: u32,
        found: Vec<isize>,
    }
    unsafe extern "system" fn cb(hwnd: HWND, lparam: LPARAM) -> BOOL {
        // SAFETY: lparam is the &mut Ctx passed below, alive for the whole EnumWindows call.
        let ctx = unsafe { &mut *(lparam.0 as *mut Ctx) };
        let mut owner = 0u32;
        // SAFETY: plain queries on a window handle EnumWindows gave us.
        unsafe {
            GetWindowThreadProcessId(hwnd, Some(&mut owner));
            if owner == ctx.pid && IsWindowVisible(hwnd).as_bool() {
                ctx.found.push(hwnd.0 as isize);
            }
        }
        TRUE
    }
    let mut ctx = Ctx { pid, found: Vec::new() };
    // SAFETY: the callback only touches `ctx`, which outlives the call.
    unsafe {
        let _ = EnumWindows(Some(cb), LPARAM(&mut ctx as *mut Ctx as isize));
    }
    ctx.found
}

#[cfg(not(windows))]
fn windows_of(_pid: u32) -> Vec<isize> {
    Vec::new()
}

#[cfg(windows)]
fn close_windows(pid: u32) -> bool {
    use windows::Win32::Foundation::{HWND, LPARAM, WPARAM};
    use windows::Win32::UI::WindowsAndMessaging::{PostMessageW, WM_CLOSE};
    let wins = windows_of(pid);
    for w in &wins {
        // SAFETY: posting WM_CLOSE to a window of the game; harmless if it is already gone.
        unsafe {
            let _ = PostMessageW(HWND(*w as *mut std::ffi::c_void), WM_CLOSE, WPARAM(0), LPARAM(0));
        }
    }
    !wins.is_empty()
}

#[cfg(not(windows))]
fn close_windows(_pid: u32) -> bool {
    false
}

impl Running {
    /// Ask the game to close (its windows get WM_CLOSE, so it can save); after 15 seconds end the process tree.
    pub fn stop(&self) {
        self.stop.store(true, Ordering::SeqCst);
        let pid = self.pid;
        let job = self.job.clone();
        std::thread::spawn(move || {
            // a window that got WM_CLOSE may be saving the world: give it time; a game with no window yet is ended now
            if close_windows(pid) && wait_pid(pid, 15_000) {
                return;
            }
            let killed = job.as_ref().is_some_and(|j| j.terminate());
            if !killed {
                kill_pid(pid);
            }
        });
    }
}

// ---------------------------------------------------------------------------------------------- output handling

/// What the output said, for the classification (first line of each kind, redacted).
#[derive(Default, Debug, Clone)]
pub struct Evidence {
    pub oom: Option<String>,
    pub jvm: Option<String>,
    pub loader: Option<String>,
}

const JVM_MARKERS: &[&str] = &[
    "Error: Could not create the Java Virtual Machine",
    "Error occurred during initialization of VM",
    "Unrecognized VM option",
    "Unrecognized option:",
    "Invalid maximum heap size",
    "Invalid initial heap size",
    "Could not reserve enough space",
    "UnsupportedClassVersionError",
    "Error: Could not find or load main class",
    "Error: A JNI error has occurred",
];

const LOADER_MARKERS: &[&str] = &[
    "net.fabricmc.loader.impl.FormattedException",
    "Incompatible mods found",
    "Mod resolution encountered an incompatible mod set",
    "ModResolutionException",
    "Some of your mods are incompatible",
    "net.minecraftforge.fml.common.MissingModsException",
    "DuplicateModsFoundException",
    "net.minecraftforge.fml.common.LoaderException",
    "Mod discovery failed",
];

impl Evidence {
    pub fn scan(&mut self, line: &str) {
        let short = || line.trim().chars().take(300).collect::<String>();
        if self.oom.is_none() && line.contains("java.lang.OutOfMemoryError") {
            self.oom = Some(short());
        }
        if self.jvm.is_none() && JVM_MARKERS.iter().any(|m| line.contains(m)) {
            self.jvm = Some(short());
        }
        if self.loader.is_none() && LOADER_MARKERS.iter().any(|m| line.contains(m)) {
            self.loader = Some(short());
        }
    }
}

/// log4j's XML console layout (`<log4j:Event …><log4j:Message><![CDATA[…]]>…`) back into plain lines.
#[derive(Default)]
pub struct XmlEvents {
    buf: Vec<String>,
    open: bool,
}

fn attr(tag: &str, name: &str) -> Option<String> {
    let key = format!("{name}=\"");
    let at = tag.find(&key)? + key.len();
    let end = tag[at..].find('"')? + at;
    Some(tag[at..end].replace("&quot;", "\"").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">"))
}

fn cdata(body: &str, element: &str) -> Option<String> {
    let open = format!("<log4j:{element}><![CDATA[");
    let at = body.find(&open)? + open.len();
    let end = body[at..].find("]]>")? + at;
    Some(body[at..end].to_string())
}

impl XmlEvents {
    /// Feed one line; returns the plain lines that are complete.
    pub fn feed(&mut self, line: &str) -> Vec<String> {
        let t = line.trim_start();
        if !self.open {
            if t.starts_with("<log4j:Event") {
                self.open = true;
                self.buf.clear();
            } else {
                return vec![line.to_string()];
            }
        }
        self.buf.push(line.to_string());
        if line.contains("</log4j:Event>") || self.buf.len() > 4000 {
            self.open = false;
            let body = self.buf.join("\n");
            self.buf.clear();
            let head = body.lines().next().unwrap_or("");
            let (level, thread) = (attr(head, "level").unwrap_or_default(), attr(head, "thread").unwrap_or_default());
            match cdata(&body, "Message") {
                Some(msg) => {
                    let mut out: Vec<String> = Vec::new();
                    for (i, l) in msg.lines().enumerate() {
                        out.push(if i == 0 { format!("[{thread}/{level}]: {l}") } else { l.to_string() });
                    }
                    if let Some(th) = cdata(&body, "Throwable") {
                        out.extend(th.lines().map(str::to_owned));
                    }
                    if out.is_empty() {
                        out.push(format!("[{thread}/{level}]:"));
                    }
                    return out;
                }
                None => return body.lines().map(str::to_owned).collect(),
            }
        }
        Vec::new()
    }
}

struct Sink {
    log: RotatingLog,
    redactor: Redactor,
    xml: XmlEvents,
    evidence: Evidence,
    tail: VecDeque<String>,
    scene: Option<SceneFn>,
}

impl Sink {
    fn line(&mut self, raw: &[u8], stderr: bool) {
        let text = String::from_utf8_lossy(raw);
        let lines = if stderr { vec![text.into_owned()] } else { self.xml.feed(&text) };
        for l in lines {
            let clean = self.redactor.redact(&l);
            self.evidence.scan(&clean);
            if let (Some(f), false) = (&self.scene, stderr) {
                if let Some(s) = scene_of(&clean) {
                    (f.0)(s);
                }
            }
            if stderr {
                self.log.write_line(&format!("[stderr] {clean}"));
            } else {
                self.log.write_line(&clean);
            }
            if self.tail.len() >= 40 {
                self.tail.pop_front();
            }
            self.tail.push_back(clean);
        }
    }
}

/// Read a stream line by line as bytes (at most 64 KB per line); never stops on bad bytes.
fn pump(stream: impl Read, sink: Arc<Mutex<Sink>>, stderr: bool) {
    let mut r = BufReader::with_capacity(64 * 1024, stream);
    let mut line: Vec<u8> = Vec::new();
    loop {
        let (done, used) = {
            let buf = match r.fill_buf() {
                Ok(b) => b,
                Err(e) if e.kind() == std::io::ErrorKind::Interrupted => continue,
                Err(_) => break,
            };
            if buf.is_empty() {
                break;
            }
            match buf.iter().position(|b| *b == b'\n') {
                Some(i) => {
                    line.extend_from_slice(&buf[..i]);
                    (true, i + 1)
                }
                None => {
                    line.extend_from_slice(buf);
                    (line.len() >= 64 * 1024, buf.len())
                }
            }
        };
        r.consume(used);
        if done {
            if line.last() == Some(&b'\r') {
                line.pop();
            }
            if let Ok(mut s) = sink.lock() {
                s.line(&line, stderr);
            }
            line.clear();
        }
    }
    if !line.is_empty() {
        if let Ok(mut s) = sink.lock() {
            s.line(&line, stderr);
        }
    }
    if let Ok(mut s) = sink.lock() {
        s.log.flush();
    }
}

/// Start the game. `on_exit` runs on a monitor thread once it has ended and been classified.
pub fn spawn(start: Start, mut log: RotatingLog, redactor: Redactor, on_exit: impl FnOnce(Exit) + Send + 'static) -> Result<Running> {
    use std::process::{Command, Stdio};
    let mut cmd = Command::new(&start.java);
    cmd.args(&start.args).current_dir(&start.cwd).stdin(Stdio::null()).stdout(Stdio::piped()).stderr(Stdio::piped());
    for (k, v) in &start.env {
        cmd.env(k, v);
    }
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        cmd.creation_flags(0x0800_0000 | start.priority); // CREATE_NO_WINDOW + the priority class
    }
    log.write_line(&redactor.redact(&format!("$ {} {}", start.java.display(), start.args.join(" "))));
    let wall_start = SystemTime::now();
    let mut child = cmd.spawn().with_context(|| format!("無法啟動 {}", start.java.display()))?;
    let pid = child.id();
    let job = job::Job::new().map(Arc::new);
    #[cfg(windows)]
    if let Some(j) = &job {
        use std::os::windows::io::AsRawHandle;
        j.assign(child.as_raw_handle());
    }
    let stop = Arc::new(AtomicBool::new(false));
    let started = Instant::now();
    let sink = Arc::new(Mutex::new(Sink {
        log,
        redactor,
        xml: XmlEvents::default(),
        evidence: Evidence::default(),
        tail: VecDeque::new(),
        scene: start.scene.clone(),
    }));
    let out = child.stdout.take().ok_or_else(|| anyhow!("no stdout"))?;
    let err = child.stderr.take().ok_or_else(|| anyhow!("no stderr"))?;
    let (s1, s2) = (sink.clone(), sink.clone());
    let t1 = std::thread::Builder::new().name("game-stdout".into()).spawn(move || pump(out, s1, false))?;
    let t2 = std::thread::Builder::new().name("game-stderr".into()).spawn(move || pump(err, s2, true))?;
    let window_seen = Arc::new(AtomicBool::new(false));
    // milliseconds from the start to the window appearing (play time counts from there)
    let window_ms = Arc::new(std::sync::atomic::AtomicU64::new(u64::MAX));
    let exited = Arc::new(AtomicBool::new(false));
    {
        let (seen, exited, at, scene) = (window_seen.clone(), exited.clone(), window_ms.clone(), start.scene.clone());
        std::thread::Builder::new().name("game-window".into()).spawn(move || {
            while !exited.load(Ordering::SeqCst) {
                if !windows_of(pid).is_empty() {
                    at.store(started.elapsed().as_millis() as u64, Ordering::SeqCst);
                    seen.store(true, Ordering::SeqCst);
                    if let Some(f) = &scene {
                        (f.0)(Scene::Menu);
                    }
                    return;
                }
                std::thread::sleep(Duration::from_millis(500));
            }
        })?;
    }
    let stop2 = stop.clone();
    std::thread::Builder::new().name("game-wait".into()).spawn(move || {
        let status = child.wait();
        exited.store(true, Ordering::SeqCst);
        let ran = started.elapsed();
        // the readers end when the pipes close; do not hang on a grandchild that kept them open
        let deadline = Instant::now() + Duration::from_secs(3);
        for t in [t1, t2] {
            while !t.is_finished() && Instant::now() < deadline {
                std::thread::sleep(Duration::from_millis(20));
            }
        }
        let code = status.ok().and_then(|s| s.code());
        let (evidence, tail) = match sink.lock() {
            Ok(mut s) => {
                s.log.write_line(&format!("[S1mp1e] game exited with code {code:?} after {} s", ran.as_secs()));
                s.log.flush();
                (s.evidence.clone(), s.tail.iter().cloned().collect::<Vec<_>>())
            }
            Err(_) => (Evidence::default(), Vec::new()),
        };
        let files = find_evidence(&start.instance, pid, wall_start);
        let (outcome, summary, report) = classify(&Facts {
            code,
            ran,
            window_seen: window_seen.load(Ordering::SeqCst),
            stopped: stop2.load(Ordering::SeqCst),
            evidence: &evidence,
            files: &files,
            tail: &tail,
        });
        let at = window_ms.load(Ordering::SeqCst);
        let played = if at == u64::MAX { Duration::ZERO } else { ran.saturating_sub(Duration::from_millis(at)) };
        on_exit(Exit {
            mc: start.mc.clone(),
            outcome,
            summary,
            report,
            code,
            ran,
            played,
            window_seen: window_seen.load(Ordering::SeqCst),
            hs_err: files.hs_err.iter().map(|(p, _)| p.clone()).collect(),
        });
    })?;
    Ok(Running { pid, job, stop })
}

/// A game an earlier session of the launcher started (found through its version lock): wait for it to end, then
/// classify it from its exit code and the evidence files (its output was not seen by this session).
pub fn watch(pid: u32, mc: String, instance: PathBuf, since: SystemTime, on_exit: impl FnOnce(Exit) + Send + 'static) -> Option<Running> {
    #[cfg(windows)]
    {
        use windows::Win32::Foundation::{CloseHandle, FALSE, HANDLE};
        use windows::Win32::System::Threading::{
            GetExitCodeProcess, OpenProcess, WaitForSingleObject, INFINITE, PROCESS_QUERY_LIMITED_INFORMATION, PROCESS_SYNCHRONIZE,
        };
        // SAFETY: a query + synchronize handle, closed by the watcher thread.
        let h = unsafe { OpenProcess(PROCESS_SYNCHRONIZE | PROCESS_QUERY_LIMITED_INFORMATION, FALSE, pid) }.ok()?;
        let raw = h.0 as isize;
        let stop = Arc::new(AtomicBool::new(false));
        let stop2 = stop.clone();
        let started = Instant::now();
        std::thread::Builder::new()
            .name("game-watch".into())
            .spawn(move || {
                let h = HANDLE(raw as *mut std::ffi::c_void);
                let mut code = 0u32;
                // SAFETY: waiting on and querying the handle opened above, then closing it.
                let code = unsafe {
                    WaitForSingleObject(h, INFINITE);
                    let ok = GetExitCodeProcess(h, &mut code).is_ok();
                    let _ = CloseHandle(h);
                    ok.then_some(code as i32)
                };
                let files = find_evidence(&instance, pid, since);
                let evidence = Evidence::default();
                let ran = since.elapsed().unwrap_or(started.elapsed());
                let (outcome, summary, report) =
                    classify(&Facts { code, ran, window_seen: true, stopped: stop2.load(Ordering::SeqCst), evidence: &evidence, files: &files, tail: &[] });
                on_exit(Exit {
                    mc,
                    outcome,
                    summary,
                    report,
                    code,
                    ran,
                    played: ran,
                    window_seen: true,
                    hs_err: files.hs_err.iter().map(|(p, _)| p.clone()).collect(),
                });
            })
            .ok()?;
        Some(Running { pid, job: None, stop })
    }
    #[cfg(not(windows))]
    {
        let _ = (pid, mc, instance, since, on_exit);
        None
    }
}

/// Evidence files this run left.
#[derive(Default, Debug)]
pub struct Files {
    /// newest crash report: path, its "Description:" line, mentions OutOfMemoryError
    pub crash: Option<(PathBuf, String, bool)>,
    /// hs_err files: path, mentions running out of memory
    pub hs_err: Vec<(PathBuf, bool)>,
}

fn modified_after(p: &Path, since: SystemTime) -> bool {
    std::fs::metadata(p).and_then(|m| m.modified()).is_ok_and(|t| t + Duration::from_secs(2) >= since)
}

pub fn find_evidence(instance: &Path, pid: u32, since: SystemTime) -> Files {
    let mut files = Files::default();
    let reports = instance.join("crash-reports");
    let mut crashes: Vec<(SystemTime, PathBuf)> = Vec::new();
    for dir in [reports.clone(), instance.to_path_buf()] {
        let Ok(rd) = std::fs::read_dir(&dir) else { continue };
        for e in rd.flatten() {
            let name = e.file_name().to_string_lossy().into_owned();
            let p = e.path();
            if !modified_after(&p, since) {
                continue;
            }
            if name.starts_with("hs_err_pid") && name.ends_with(".log") {
                let mine = name == format!("hs_err_pid{pid}.log");
                let text = std::fs::read(&p).map(|b| String::from_utf8_lossy(&b).into_owned()).unwrap_or_default();
                let oom = text.contains("Out of Memory Error") || text.contains("insufficient memory") || text.contains("OutOfMemory");
                if mine {
                    files.hs_err.insert(0, (p, oom));
                } else {
                    files.hs_err.push((p, oom));
                }
            } else if dir == reports && name.starts_with("crash-") && name.ends_with(".txt") {
                if let Ok(t) = e.metadata().and_then(|m| m.modified()) {
                    crashes.push((t, p));
                }
            }
        }
    }
    crashes.sort();
    if let Some((_, p)) = crashes.pop() {
        let text = std::fs::read(&p).map(|b| String::from_utf8_lossy(&b).into_owned()).unwrap_or_default();
        let desc = text.lines().find_map(|l| l.strip_prefix("Description:").map(|d| d.trim().to_string())).unwrap_or_default();
        let oom = text.contains("java.lang.OutOfMemoryError");
        files.crash = Some((p, desc, oom));
    }
    files
}

pub struct Facts<'a> {
    pub code: Option<i32>,
    pub ran: Duration,
    pub window_seen: bool,
    pub stopped: bool,
    pub evidence: &'a Evidence,
    pub files: &'a Files,
    pub tail: &'a [String],
}

/// The outcome of a run, a summary for the player (Traditional Chinese) and the evidence file to show.
pub fn classify(f: &Facts) -> (Outcome, String, Option<PathBuf>) {
    let code = f.code.map(|c| c.to_string()).unwrap_or_else(|| "未知".into());
    if f.stopped {
        return (Outcome::Stopped, "已停止遊戲".into(), None);
    }
    if f.code == Some(0) {
        return (Outcome::Normal, "遊戲已結束".into(), None);
    }
    if let Some((p, oom)) = f.files.hs_err.first() {
        if *oom {
            return (Outcome::OutOfMemory, "記憶體不足，Java 無法繼續執行。請關閉其他程式，或在設定調整記憶體。".into(), Some(p.clone()));
        }
        return (Outcome::NativeCrash, "Java 虛擬機崩潰（原生錯誤），已留下錯誤報告。".into(), Some(p.clone()));
    }
    if let Some((p, desc, oom)) = &f.files.crash {
        if *oom || f.evidence.oom.is_some() {
            return (Outcome::OutOfMemory, "遊戲記憶體不足而崩潰，請在設定提高記憶體。".into(), Some(p.clone()));
        }
        let what = if desc.is_empty() { String::new() } else { format!("：{desc}") };
        return (Outcome::Crashed, format!("遊戲崩潰了{what}"), Some(p.clone()));
    }
    if let Some(l) = &f.evidence.oom {
        return (Outcome::OutOfMemory, format!("遊戲記憶體不足：{l}"), None);
    }
    if let Some(l) = &f.evidence.loader {
        return (Outcome::LoaderError, format!("模組載入器拒絕啟動（缺少或不相容的模組）：{l}"), None);
    }
    if let Some(l) = &f.evidence.jvm {
        return (Outcome::JvmFailed, format!("Java 無法啟動：{l}"), None);
    }
    if !f.window_seen {
        if f.ran < Duration::from_secs(3) {
            let last = f.tail.iter().rev().find(|l| !l.trim().is_empty()).cloned().unwrap_or_default();
            let what = if last.is_empty() { String::new() } else { format!("：{last}") };
            return (Outcome::JvmFailed, format!("Java 沒有啟動成功（結束碼 {code}）{what}"), None);
        }
        return (Outcome::Stopped, format!("遊戲在視窗出現前結束了（結束碼 {code}）"), None);
    }
    // The game ran its own shutdown (Minecraft logs "Stopping!" as it closes) and left no report: a non-zero code after
    // that is not a crash. A player who had joined a friend's world through e4mc quit cleanly and still got 127 (12-10
    // test, both genuine accounts on one PC).
    if f.tail.iter().any(|l| l.ends_with("/INFO]: Stopping!")) {
        return (Outcome::Normal, "遊戲已結束".into(), None);
    }
    (Outcome::Crashed, format!("遊戲異常結束（結束碼 {code}），沒有留下崩潰報告"), None)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn scenes_from_the_log() {
        assert_eq!(scene_of("[Render thread/INFO]: Connecting to mc.hypixel.net, 25565"), Some(Scene::Multi("mc.hypixel.net".into())));
        assert_eq!(scene_of("[Server Connector #1/INFO]: Connecting to 1.2.3.4, 25570"), Some(Scene::Multi("1.2.3.4:25570".into())));
        assert_eq!(scene_of("[Server thread/INFO]: Starting integrated minecraft server version 1.21.1"), Some(Scene::Single));
        assert_eq!(scene_of("[Server thread/INFO]: Stopping server"), Some(Scene::Menu));
        assert_eq!(scene_of("[Render thread/INFO]: Loaded 12 recipes"), None);
    }

    #[test]
    fn xml_events_become_plain_lines() {
        let mut x = XmlEvents::default();
        assert_eq!(x.feed("plain line"), vec!["plain line".to_string()]);
        assert!(x.feed(r#"<log4j:Event logger="net.minecraft.client.Minecraft" timestamp="1" level="INFO" thread="Render thread">"#).is_empty());
        assert!(x.feed("  <log4j:Message><![CDATA[Setting user: Steve]]></log4j:Message>").is_empty());
        assert_eq!(x.feed("</log4j:Event>"), vec!["[Render thread/INFO]: Setting user: Steve".to_string()]);
        let lines = [
            r#"<log4j:Event logger="x" timestamp="1" level="ERROR" thread="main">"#,
            "<log4j:Message><![CDATA[boom",
            "second]]></log4j:Message>",
            "<log4j:Throwable><![CDATA[java.lang.OutOfMemoryError: Java heap space",
            "\tat x.y]]></log4j:Throwable>",
            "</log4j:Event>",
        ];
        let mut out = Vec::new();
        for l in lines {
            out.extend(x.feed(l));
        }
        assert_eq!(out[0], "[main/ERROR]: boom");
        assert_eq!(out[1], "second");
        assert!(out[2].contains("OutOfMemoryError"));
    }

    fn facts<'a>(code: Option<i32>, secs: u64, window: bool, ev: &'a Evidence, files: &'a Files) -> Facts<'a> {
        Facts { code, ran: Duration::from_secs(secs), window_seen: window, stopped: false, evidence: ev, files, tail: &[] }
    }

    #[test]
    fn classification() {
        let none = Evidence::default();
        let nofiles = Files::default();
        assert_eq!(classify(&facts(Some(0), 600, true, &none, &nofiles)).0, Outcome::Normal);
        let mut f = facts(Some(1), 600, true, &none, &nofiles);
        f.stopped = true;
        assert_eq!(classify(&f).0, Outcome::Stopped);
        assert_eq!(classify(&facts(Some(1), 1, false, &none, &nofiles)).0, Outcome::JvmFailed);
        assert_eq!(classify(&facts(Some(1), 20, false, &none, &nofiles)).0, Outcome::Stopped, "killed before the window");
        assert_eq!(classify(&facts(Some(-1), 300, true, &none, &nofiles)).0, Outcome::Crashed);
        let jvm = Evidence { jvm: Some("Unrecognized VM option 'Foo'".into()), ..Evidence::default() };
        assert_eq!(classify(&facts(Some(1), 1, false, &jvm, &nofiles)).0, Outcome::JvmFailed);
        let loader = Evidence { loader: Some("Incompatible mods found!".into()), ..Evidence::default() };
        assert_eq!(classify(&facts(Some(1), 8, true, &loader, &nofiles)).0, Outcome::LoaderError);
        let crash = Files { crash: Some((PathBuf::from("crash-1.txt"), "Rendering overlay".into(), false)), hs_err: vec![] };
        let (o, s, r) = classify(&facts(Some(-1), 60, true, &none, &crash));
        assert_eq!(o, Outcome::Crashed);
        assert!(s.contains("Rendering overlay") && r.is_some());
        let oom = Files { crash: Some((PathBuf::from("c.txt"), String::new(), true)), hs_err: vec![] };
        assert_eq!(classify(&facts(Some(-1), 60, true, &none, &oom)).0, Outcome::OutOfMemory);
        let native = Files { crash: None, hs_err: vec![(PathBuf::from("hs_err_pid1.log"), false)] };
        assert_eq!(classify(&facts(Some(-1), 60, true, &none, &native)).0, Outcome::NativeCrash);
        let mut ev = Evidence::default();
        ev.scan("Exception in thread \"main\" java.lang.OutOfMemoryError: Java heap space");
        assert_eq!(classify(&facts(Some(-1), 60, true, &ev, &nofiles)).0, Outcome::OutOfMemory);
        // a clean shutdown that still ended with a non-zero code (127 after joining an e4mc world) is a normal end
        let closed = ["[Render thread/INFO]: Stopping!".to_string(), "[Render thread/INFO]: Stopping worker threads".to_string()];
        let mut f = facts(Some(127), 95, true, &none, &nofiles);
        f.tail = &closed;
        assert_eq!(classify(&f).0, Outcome::Normal);
        // …but a report still wins, and without the shutdown line it stays a crash
        f.files = &native;
        assert_eq!(classify(&f).0, Outcome::NativeCrash);
        assert_eq!(classify(&facts(Some(127), 95, true, &none, &nofiles)).0, Outcome::Crashed);
    }

    #[test]
    fn evidence_files_newer_than_the_start() {
        let d = super::super::util::tmp_dir("evidence");
        let before = SystemTime::now() - Duration::from_secs(60);
        std::fs::create_dir_all(d.join("crash-reports")).unwrap();
        std::fs::write(d.join("crash-reports").join("crash-2026-12-05_10.00.00-client.txt"), "---- Minecraft Crash Report ----\nDescription: Ticking entity\n")
            .unwrap();
        std::fs::write(d.join("crash-reports").join("hs_err_pid77.log"), "# There is insufficient memory for the Java Runtime Environment").unwrap();
        let f = find_evidence(&d, 77, before);
        assert_eq!(f.crash.as_ref().unwrap().1, "Ticking entity");
        assert!(f.hs_err[0].1);
        let later = find_evidence(&d, 77, SystemTime::now() + Duration::from_secs(60));
        assert!(later.crash.is_none() && later.hs_err.is_empty());
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn output_reader_survives_bad_bytes() {
        let d = super::super::util::tmp_dir("pump");
        let log = RotatingLog::fresh(d.join("game.log"), 1 << 20, 2);
        let sink = Arc::new(Mutex::new(Sink {
            log,
            redactor: Redactor::new(),
            xml: XmlEvents::default(),
            evidence: Evidence::default(),
            tail: VecDeque::new(),
            scene: None,
        }));
        let data: &[u8] = b"first \xff\xfe line\r\n[Client thread/INFO]: (Session ID is token:abcdefghijkl:0123abcd)\nUnrecognized VM option 'X'\nlast";
        pump(data, sink.clone(), true);
        let s = sink.lock().unwrap();
        assert_eq!(s.tail.len(), 4);
        assert!(s.evidence.jvm.is_some());
        drop(s);
        let text = std::fs::read_to_string(d.join("game.log")).unwrap();
        assert!(text.contains("first") && text.contains("last") && !text.contains("abcdefghijkl"), "{text}");
        let _ = std::fs::remove_dir_all(&d);
    }
}
