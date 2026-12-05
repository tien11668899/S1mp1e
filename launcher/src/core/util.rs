//! Small shared helpers: time, atomic writes, retrying renames and reads, streaming hashes, hex, disk space, RAM.

use std::io::{self, Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::Duration;

pub fn now_secs() -> u64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0)
}

pub fn now_millis() -> u64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_millis() as u64).unwrap_or(0)
}

static TMP_COUNTER: AtomicU64 = AtomicU64::new(0);

/// A temp name next to `path`, unique per process and call (`<name>.<pid>-<n>.<tag>`), so two launchers never share
/// a temp file and a rename stays on the same volume.
pub fn temp_sibling(path: &Path, tag: &str) -> PathBuf {
    let n = TMP_COUNTER.fetch_add(1, Ordering::Relaxed);
    let name = path.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_else(|| "file".into());
    path.with_file_name(format!("{name}.{}-{n}.{tag}", std::process::id()))
}

/// Rename with a few retries: on Windows an antivirus scanner, the indexer or a reader holding the destination for a
/// moment makes a rename fail transiently (access denied / sharing violation).
pub fn rename_retry(from: &Path, to: &Path) -> io::Result<()> {
    let mut last = None;
    for attempt in 0..6u64 {
        match std::fs::rename(from, to) {
            Ok(()) => return Ok(()),
            Err(e) if e.kind() == io::ErrorKind::NotFound => return Err(e),
            Err(e) => {
                last = Some(e);
                std::thread::sleep(Duration::from_millis(30 * (attempt + 1)));
            }
        }
    }
    Err(last.unwrap_or_else(|| io::Error::other("rename failed")))
}

/// Write `bytes` to `path` through a temp file in the same folder (flushed to disk), then rename over the target.
/// A crash or a full disk never leaves a truncated file behind; on failure the temp file is removed.
pub fn write_atomic(path: &Path, bytes: &[u8]) -> io::Result<()> {
    if let Some(dir) = path.parent() {
        std::fs::create_dir_all(dir)?;
    }
    let tmp = temp_sibling(path, "tmp");
    let res = (|| {
        let mut f = std::fs::File::create(&tmp)?;
        f.write_all(bytes)?;
        f.sync_all()?;
        drop(f);
        rename_retry(&tmp, path)
    })();
    if res.is_err() {
        let _ = std::fs::remove_file(&tmp);
    }
    res
}

/// Read a whole file, retrying a few times when something else holds it for a moment. A missing file is returned at
/// once as `NotFound`.
pub fn read_retry(path: &Path) -> io::Result<Vec<u8>> {
    let mut last = None;
    for attempt in 0..6u64 {
        match std::fs::read(path) {
            Ok(b) => return Ok(b),
            Err(e) if e.kind() == io::ErrorKind::NotFound => return Err(e),
            Err(e) => {
                last = Some(e);
                std::thread::sleep(Duration::from_millis(50 * (attempt + 1)));
            }
        }
    }
    Err(last.unwrap_or_else(|| io::Error::other("read failed")))
}

// ---------------------------------------------------------------------------------------------------------- hashes

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum HashKind {
    Sha1,
    Sha256,
    Sha512,
}

impl HashKind {
    pub fn hex_len(self) -> usize {
        match self {
            HashKind::Sha1 => 40,
            HashKind::Sha256 => 64,
            HashKind::Sha512 => 128,
        }
    }
    pub fn name(self) -> &'static str {
        match self {
            HashKind::Sha1 => "sha1",
            HashKind::Sha256 => "sha256",
            HashKind::Sha512 => "sha512",
        }
    }
}

/// An expected digest (lowercase hex).
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Digest {
    pub kind: HashKind,
    pub hex: String,
}

impl Digest {
    /// None unless `hex` is a well-formed digest of that kind.
    pub fn new(kind: HashKind, hex: &str) -> Option<Digest> {
        let h = hex.trim().to_ascii_lowercase();
        (h.len() == kind.hex_len() && h.bytes().all(|c| c.is_ascii_hexdigit())).then_some(Digest { kind, hex: h })
    }
    pub fn sha1(hex: &str) -> Option<Digest> {
        Digest::new(HashKind::Sha1, hex)
    }
    pub fn sha256(hex: &str) -> Option<Digest> {
        Digest::new(HashKind::Sha256, hex)
    }
    pub fn sha512(hex: &str) -> Option<Digest> {
        Digest::new(HashKind::Sha512, hex)
    }
}

pub enum Hasher {
    Sha1(sha1_smol::Sha1),
    Sha256(sha2::Sha256),
    Sha512(sha2::Sha512),
}

impl Hasher {
    pub fn new(kind: HashKind) -> Hasher {
        use sha2::Digest as _;
        match kind {
            HashKind::Sha1 => Hasher::Sha1(sha1_smol::Sha1::new()),
            HashKind::Sha256 => Hasher::Sha256(sha2::Sha256::new()),
            HashKind::Sha512 => Hasher::Sha512(sha2::Sha512::new()),
        }
    }
    pub fn update(&mut self, data: &[u8]) {
        use sha2::Digest as _;
        match self {
            Hasher::Sha1(h) => h.update(data),
            Hasher::Sha256(h) => h.update(data),
            Hasher::Sha512(h) => h.update(data),
        }
    }
    pub fn finish(self) -> String {
        use sha2::Digest as _;
        match self {
            Hasher::Sha1(h) => h.digest().to_string(),
            Hasher::Sha256(h) => hex(&h.finalize()),
            Hasher::Sha512(h) => hex(&h.finalize()),
        }
    }
}

pub fn hash_bytes(kind: HashKind, data: &[u8]) -> String {
    let mut h = Hasher::new(kind);
    h.update(data);
    h.finish()
}

/// Streaming hash of a file (64 KB at a time, never the whole file in memory).
pub fn hash_file(path: &Path, kind: HashKind) -> io::Result<String> {
    let mut f = std::fs::File::open(path)?;
    let mut h = Hasher::new(kind);
    let mut buf = vec![0u8; 1 << 16];
    loop {
        let n = f.read(&mut buf)?;
        if n == 0 {
            break;
        }
        h.update(&buf[..n]);
    }
    Ok(h.finish())
}

/// The file exists and matches `want` (size first when known, then the digest).
pub fn file_matches(path: &Path, want: &Digest, size: Option<u64>) -> bool {
    let Ok(md) = std::fs::metadata(path) else { return false };
    if !md.is_file() {
        return false;
    }
    if let Some(s) = size {
        if md.len() != s {
            return false;
        }
    }
    hash_file(path, want.kind).map(|h| h == want.hex).unwrap_or(false)
}

pub fn hex(bytes: &[u8]) -> String {
    const D: &[u8; 16] = b"0123456789abcdef";
    let mut s = String::with_capacity(bytes.len() * 2);
    for b in bytes {
        s.push(D[(b >> 4) as usize] as char);
        s.push(D[(b & 15) as usize] as char);
    }
    s
}

pub fn unhex(s: &str) -> Option<Vec<u8>> {
    let s = s.trim();
    if !s.len().is_multiple_of(2) {
        return None;
    }
    (0..s.len()).step_by(2).map(|i| u8::from_str_radix(s.get(i..i + 2)?, 16).ok()).collect()
}

// ------------------------------------------------------------------------------------------------------ file names

/// A plain file name that came from the network or the UI: no folders, no leading dot, no reserved device name, no
/// characters Windows refuses, at most 200 characters.
pub fn plain_file_name(name: &str) -> bool {
    if name.is_empty() || name.len() > 200 || name.starts_with('.') || name.ends_with('.') || name.ends_with(' ') {
        return false;
    }
    if name.chars().any(|c| c.is_control() || matches!(c, '/' | '\\' | ':' | '*' | '?' | '"' | '<' | '>' | '|')) {
        return false;
    }
    let stem = name.split('.').next().unwrap_or("").to_ascii_uppercase();
    let reserved = ["CON", "PRN", "AUX", "NUL"].contains(&stem.as_str())
        || ((stem.starts_with("COM") || stem.starts_with("LPT")) && stem.len() == 4 && stem.as_bytes()[3].is_ascii_digit());
    !reserved
}

/// Case-insensitive path equality after removing a `\\?\` prefix and trailing separators (Windows paths).
pub fn same_path(a: &Path, b: &Path) -> bool {
    fn norm(p: &Path) -> String {
        let s = p.to_string_lossy().replace('/', "\\");
        let s = s.strip_prefix(r"\\?\").unwrap_or(&s).to_string();
        s.trim_end_matches('\\').to_lowercase()
    }
    norm(a) == norm(b)
}

// ------------------------------------------------------------------------------------------------- system queries

/// Free bytes for the current user on the volume holding `path` (or its nearest existing ancestor).
pub fn free_space(path: &Path) -> Option<u64> {
    let mut p = path.to_path_buf();
    while !p.exists() {
        if !p.pop() {
            return None;
        }
    }
    free_space_impl(&p)
}

#[cfg(windows)]
fn free_space_impl(p: &Path) -> Option<u64> {
    use windows::core::HSTRING;
    use windows::Win32::Storage::FileSystem::GetDiskFreeSpaceExW;
    let mut free = 0u64;
    // SAFETY: valid NUL-terminated path, out pointer to a local u64.
    unsafe { GetDiskFreeSpaceExW(&HSTRING::from(p), Some(&mut free), None, None) }.ok()?;
    Some(free)
}

#[cfg(not(windows))]
fn free_space_impl(_p: &Path) -> Option<u64> {
    None
}

/// Installed physical memory in MB.
pub fn physical_ram_mb() -> Option<u64> {
    #[cfg(windows)]
    {
        #[repr(C)]
        struct MemoryStatusEx {
            length: u32,
            memory_load: u32,
            total_phys: u64,
            avail_phys: u64,
            total_page_file: u64,
            avail_page_file: u64,
            total_virtual: u64,
            avail_virtual: u64,
            avail_extended_virtual: u64,
        }
        #[link(name = "kernel32")]
        extern "system" {
            fn GlobalMemoryStatusEx(buffer: *mut MemoryStatusEx) -> i32;
        }
        let mut m = MemoryStatusEx {
            length: std::mem::size_of::<MemoryStatusEx>() as u32,
            memory_load: 0,
            total_phys: 0,
            avail_phys: 0,
            total_page_file: 0,
            avail_page_file: 0,
            total_virtual: 0,
            avail_virtual: 0,
            avail_extended_virtual: 0,
        };
        // SAFETY: a correctly sized MEMORYSTATUSEX with its length set, as the API requires.
        let ok = unsafe { GlobalMemoryStatusEx(&mut m) } != 0;
        if ok && m.total_phys > 0 {
            Some(m.total_phys / (1024 * 1024))
        } else {
            None
        }
    }
    #[cfg(not(windows))]
    {
        None
    }
}

/// The memory slider's maximum: physical RAM minus 1 GB, never below 1 GB.
pub fn max_memory_mb() -> u32 {
    match physical_ram_mb() {
        Some(p) => p.saturating_sub(1024).clamp(1024, u32::MAX as u64) as u32,
        None => 8192,
    }
}

/// Keep `mb` within [1024, max].
pub fn clamp_memory(mb: u32, max: u32) -> u32 {
    mb.max(1024).min(max.max(1024))
}

/// Move a file to `dir` (made if needed) under a free name; across volumes by copy + delete.
pub fn move_into(path: &Path, dir: &Path) -> io::Result<PathBuf> {
    std::fs::create_dir_all(dir)?;
    let name = path.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_else(|| "file".into());
    let mut dest = dir.join(&name);
    let mut n = 2;
    while dest.exists() {
        dest = dir.join(format!("{n} {name}"));
        n += 1;
    }
    if rename_retry(path, &dest).is_err() {
        std::fs::copy(path, &dest)?;
        std::fs::remove_file(path)?;
    }
    Ok(dest)
}

/// Throw files away so the player can still get them back: the Recycle Bin on local fixed drives, otherwise (USB
/// sticks and network shares have none) `fallback\d<day>\`, kept 30 days. Never deletes outright.
pub fn to_trash(paths: &[PathBuf], fallback: &Path) -> io::Result<()> {
    let day = now_secs() / 86_400;
    let mut rest: Vec<&PathBuf> = Vec::new();
    for p in paths.iter().filter(|p| p.exists()) {
        if !recycle(p) {
            rest.push(p);
        }
    }
    for p in rest {
        move_into(p, &fallback.join(format!("d{day}")))?;
    }
    // the launcher's own bin: 30 days
    if let Ok(rd) = std::fs::read_dir(fallback) {
        for e in rd.flatten() {
            let n = e.file_name().to_string_lossy().into_owned();
            if let Some(d) = n.strip_prefix('d').and_then(|x| x.parse::<u64>().ok()) {
                if d + 30 < day {
                    let _ = std::fs::remove_dir_all(e.path());
                }
            }
        }
    }
    Ok(())
}

#[cfg(windows)]
fn recycle(p: &Path) -> bool {
    use windows::core::PCWSTR;
    use windows::Win32::Storage::FileSystem::GetDriveTypeW;
    use windows::Win32::UI::Shell::{SHFileOperationW, FOF_ALLOWUNDO, FOF_NOCONFIRMATION, FOF_NOERRORUI, FOF_SILENT, FO_DELETE, SHFILEOPSTRUCTW};
    let Ok(abs) = std::path::absolute(p) else { return false };
    let s = abs.to_string_lossy().trim_start_matches(r"\\?\").to_string();
    // only local fixed drives have a Recycle Bin (elsewhere FO_DELETE would delete for good)
    let root: Vec<u16> = s.chars().take(3).collect::<String>().encode_utf16().chain([0]).collect();
    // SAFETY: `root` is a NUL-terminated UTF-16 string that outlives the call.
    if s.get(1..3) != Some(":\\") || unsafe { GetDriveTypeW(PCWSTR(root.as_ptr())) } != 3 {
        return false;
    }
    let from: Vec<u16> = s.encode_utf16().chain([0, 0]).collect();
    let mut op = SHFILEOPSTRUCTW {
        wFunc: FO_DELETE,
        pFrom: PCWSTR(from.as_ptr()),
        fFlags: (FOF_ALLOWUNDO.0 | FOF_NOCONFIRMATION.0 | FOF_SILENT.0 | FOF_NOERRORUI.0) as u16,
        ..Default::default()
    };
    // SAFETY: `from` is the double-NUL-terminated list SHFILEOPSTRUCTW wants, and it and `op` outlive the call.
    let r = unsafe { SHFileOperationW(&mut op) };
    r == 0 && !op.fAnyOperationsAborted.as_bool() && !p.exists()
}

#[cfg(not(windows))]
fn recycle(_p: &Path) -> bool {
    false
}

/// A fresh, empty folder under the system temp folder for one test.
#[cfg(test)]
pub fn tmp_dir(tag: &str) -> PathBuf {
    let n = TMP_COUNTER.fetch_add(1, Ordering::Relaxed);
    let d = std::env::temp_dir().join(format!("s1mp1e-core-{tag}-{}-{}-{n}", std::process::id(), now_millis()));
    let _ = std::fs::remove_dir_all(&d);
    std::fs::create_dir_all(&d).unwrap();
    d
}

/// Create the folder `path` goes into (nothing to do for a bare file name).
pub fn create_parent(path: &Path) -> std::io::Result<()> {
    match path.parent() {
        Some(d) if !d.as_os_str().is_empty() => std::fs::create_dir_all(d),
        _ => Ok(()),
    }
}

/// `v` as a JSON object; anything else in its place is replaced by an empty object first.
pub fn json_object(v: &mut serde_json::Value) -> &mut serde_json::Map<String, serde_json::Value> {
    if !v.is_object() {
        *v = serde_json::Value::Object(serde_json::Map::new());
    }
    match v {
        serde_json::Value::Object(m) => m,
        _ => unreachable!("replaced by an object just above"),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn atomic_write_replaces_and_leaves_no_temp() {
        let d = tmp_dir("atomic");
        let p = d.join("sub").join("a.json");
        write_atomic(&p, b"one").unwrap();
        write_atomic(&p, b"two two").unwrap();
        assert_eq!(std::fs::read(&p).unwrap(), b"two two");
        let names: Vec<String> = std::fs::read_dir(d.join("sub")).unwrap().flatten().map(|e| e.file_name().to_string_lossy().into()).collect();
        assert_eq!(names, vec!["a.json".to_string()], "only the target remains");
        // a target that is a directory cannot be replaced: the error is returned and the temp file removed
        std::fs::create_dir_all(d.join("dir.json")).unwrap();
        assert!(write_atomic(&d.join("dir.json"), b"x").is_err());
        let left: Vec<String> = std::fs::read_dir(&d).unwrap().flatten().map(|e| e.file_name().to_string_lossy().into()).collect();
        assert!(left.iter().all(|n| !n.ends_with(".tmp")), "{left:?}");
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn hashes_and_hex() {
        assert_eq!(hash_bytes(HashKind::Sha1, b"abc"), "a9993e364706816aba3e25717850c26c9cd0d89d");
        assert_eq!(hash_bytes(HashKind::Sha256, b"abc"), "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assert!(hash_bytes(HashKind::Sha512, b"abc").starts_with("ddaf35a193617aba"));
        assert_eq!(unhex(&hex(&[0, 1, 0xab, 0xff])).unwrap(), vec![0, 1, 0xab, 0xff]);
        assert!(unhex("abc").is_none());
        assert!(Digest::sha1("A9993E364706816ABA3E25717850C26C9CD0D89D").is_some());
        assert!(Digest::sha1("xyz").is_none());
        let d = tmp_dir("hash");
        let p = d.join("f");
        std::fs::write(&p, b"abc").unwrap();
        assert!(file_matches(&p, &Digest::sha1("a9993e364706816aba3e25717850c26c9cd0d89d").unwrap(), Some(3)));
        assert!(!file_matches(&p, &Digest::sha1("a9993e364706816aba3e25717850c26c9cd0d89d").unwrap(), Some(4)));
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn file_names_from_outside_are_checked() {
        assert!(plain_file_name("sodium-fabric-0.9.3+mc26.3.jar"));
        assert!(!plain_file_name("..\\x.jar"));
        assert!(!plain_file_name("a/b.jar"));
        assert!(!plain_file_name(".hidden.jar"));
        assert!(!plain_file_name("CON.jar"));
        assert!(!plain_file_name("com1.jar"));
        assert!(plain_file_name("command.jar"));
        assert!(!plain_file_name(""));
    }

    #[test]
    fn memory_clamp() {
        assert_eq!(clamp_memory(65536, 15360), 15360);
        assert_eq!(clamp_memory(0, 15360), 1024);
        assert_eq!(clamp_memory(4096, 15360), 4096);
        assert_eq!(clamp_memory(4096, 512), 1024);
    }
}
