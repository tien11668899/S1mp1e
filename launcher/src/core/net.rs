//! HTTP for the core: a rustls client with short timeouts and a generic User-Agent, cancellation, metadata fetches
//! with retries and size limits, and verified downloads (temp file per process → hash check → rename; a failed or
//! cancelled download never leaves its temp file behind).

use super::util::{self, Digest, Hasher};
use anyhow::{anyhow, bail, Context, Result};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::Duration;
use tokio::io::AsyncWriteExt;

pub fn user_agent() -> String {
    format!("S1mp1e-Launcher/{}", env!("CARGO_PKG_VERSION"))
}

/// A client for one job (a Play, a sign-in). Not shared across tokio runtimes.
pub fn client() -> reqwest::Client {
    let builder =
        || reqwest::Client::builder().user_agent(user_agent()).connect_timeout(Duration::from_secs(5)).read_timeout(Duration::from_secs(30)).https_only(true);
    // proxy settings from the environment that cannot be used: go direct rather than not at all
    builder().build().or_else(|_| builder().no_proxy().build()).unwrap_or_default()
}

/// Old metadata still names some maven hosts with http://; every host the core talks to serves https.
pub fn https(url: &str) -> String {
    match url.strip_prefix("http://") {
        Some(rest) => format!("https://{rest}"),
        None => url.to_string(),
    }
}

#[derive(Debug)]
pub struct Cancelled;

impl std::fmt::Display for Cancelled {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("已取消")
    }
}
impl std::error::Error for Cancelled {}

pub fn is_cancelled(e: &anyhow::Error) -> bool {
    e.chain().any(|c| c.downcast_ref::<Cancelled>().is_some())
}

/// A non-2xx answer.
#[derive(Debug)]
pub struct HttpStatus {
    pub status: u16,
    pub url: String,
}

impl std::fmt::Display for HttpStatus {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "伺服器回應 HTTP {}（{}）", self.status, self.url)
    }
}
impl std::error::Error for HttpStatus {}

pub fn http_status(e: &anyhow::Error) -> Option<u16> {
    e.chain().find_map(|c| c.downcast_ref::<HttpStatus>().map(|h| h.status))
}

/// A connection problem, a timeout, a 5xx or a 429: worth another try, and "offline" rather than "wrong".
pub fn is_network(e: &anyhow::Error) -> bool {
    if let Some(s) = http_status(e) {
        return s >= 500 || s == 429;
    }
    e.chain().any(|c| {
        c.downcast_ref::<reqwest::Error>().is_some_and(|r| r.is_connect() || r.is_timeout() || r.is_request() || r.is_body())
            || c.downcast_ref::<std::io::Error>().is_some_and(|io| {
                matches!(io.kind(), std::io::ErrorKind::TimedOut | std::io::ErrorKind::ConnectionReset | std::io::ErrorKind::ConnectionAborted)
            })
    })
}

#[derive(Default)]
pub struct Cancel {
    flag: AtomicBool,
}

impl Cancel {
    pub fn new() -> Arc<Cancel> {
        Arc::new(Cancel::default())
    }
    pub fn cancel(&self) {
        self.flag.store(true, Ordering::SeqCst);
    }
    pub fn is_cancelled(&self) -> bool {
        self.flag.load(Ordering::SeqCst)
    }
    pub fn check(&self) -> Result<()> {
        if self.is_cancelled() {
            Err(Cancelled.into())
        } else {
            Ok(())
        }
    }
    /// Resolves once cancelled (polled every 100 ms).
    pub async fn cancelled(&self) {
        while !self.is_cancelled() {
            tokio::time::sleep(Duration::from_millis(100)).await;
        }
    }
    /// Run `fut` unless cancelled first.
    pub async fn run<T>(&self, fut: impl std::future::Future<Output = Result<T>>) -> Result<T> {
        self.check()?;
        tokio::select! {
            r = fut => r,
            _ = self.cancelled() => Err(Cancelled.into()),
        }
    }
}

/// GET a (small) resource with up to three attempts on network trouble. `limit` caps the body size.
pub async fn get_bytes(cl: &reqwest::Client, url: &str, cancel: &Cancel, limit: usize) -> Result<Vec<u8>> {
    let url = https(url);
    let mut last = None;
    for attempt in 0..3u64 {
        if attempt > 0 {
            cancel
                .run(async {
                    tokio::time::sleep(Duration::from_millis(400 * attempt * attempt)).await;
                    Ok(())
                })
                .await?;
        }
        match cancel.run(get_once(cl, &url, limit)).await {
            Ok(b) => return Ok(b),
            Err(e) if is_cancelled(&e) => return Err(e),
            Err(e) if is_network(&e) => last = Some(e),
            Err(e) => return Err(e),
        }
    }
    Err(last.unwrap_or_else(|| anyhow!("下載失敗：{url}")))
}

async fn get_once(cl: &reqwest::Client, url: &str, limit: usize) -> Result<Vec<u8>> {
    let mut resp = cl.get(url).send().await?;
    if !resp.status().is_success() {
        return Err(HttpStatus { status: resp.status().as_u16(), url: url.to_string() }.into());
    }
    let mut out = Vec::new();
    while let Some(chunk) = resp.chunk().await? {
        if out.len() + chunk.len() > limit {
            bail!("回應過大：{url}");
        }
        out.extend_from_slice(&chunk);
    }
    Ok(out)
}

/// POST a JSON body and read a (small) JSON answer, with the same retries and size cap as `get_bytes`.
pub async fn post_json(cl: &reqwest::Client, url: &str, body: &serde_json::Value, cancel: &Cancel, limit: usize) -> Result<Vec<u8>> {
    let url = https(url);
    let mut last = None;
    for attempt in 0..3u64 {
        if attempt > 0 {
            cancel
                .run(async {
                    tokio::time::sleep(Duration::from_millis(400 * attempt * attempt)).await;
                    Ok(())
                })
                .await?;
        }
        let once = async {
            let mut resp = cl.post(&url).json(body).send().await?;
            if !resp.status().is_success() {
                return Err(HttpStatus { status: resp.status().as_u16(), url: url.clone() }.into());
            }
            let mut out = Vec::new();
            while let Some(chunk) = resp.chunk().await? {
                if out.len() + chunk.len() > limit {
                    bail!("回應過大：{url}");
                }
                out.extend_from_slice(&chunk);
            }
            Ok(out)
        };
        match cancel.run(once).await {
            Ok(b) => return Ok(b),
            Err(e) if is_cancelled(&e) => return Err(e),
            Err(e) if is_network(&e) => last = Some(e),
            Err(e) => return Err(e),
        }
    }
    Err(last.unwrap_or_else(|| anyhow!("連線失敗：{url}")))
}

/// GET and verify against `want`.
pub async fn get_verified(cl: &reqwest::Client, url: &str, want: &Digest, cancel: &Cancel, limit: usize) -> Result<Vec<u8>> {
    let bytes = get_bytes(cl, url, cancel, limit).await?;
    let got = util::hash_bytes(want.kind, &bytes);
    if got != want.hex {
        bail!("{} 不符：{url}", want.kind.name());
    }
    Ok(bytes)
}

/// The `.sha1` a maven repository publishes next to a file, if any.
pub async fn companion_sha1(cl: &reqwest::Client, url: &str, cancel: &Cancel) -> Option<Digest> {
    let text = get_bytes(cl, &format!("{url}.sha1"), cancel, 1024).await.ok()?;
    let s = String::from_utf8_lossy(&text);
    Digest::sha1(s.split_whitespace().next()?)
}

/// One file to have on disk.
#[derive(Clone, Debug)]
pub struct FileSpec {
    pub url: String,
    pub dest: PathBuf,
    pub hash: Option<Digest>,
    pub size: Option<u64>,
}

pub type Progress = Arc<dyn Fn(u64) + Send + Sync>;

pub fn no_progress() -> Progress {
    Arc::new(|_| {})
}

/// Removes a temp file when dropped (a cancelled or failed download).
struct TempGuard(PathBuf, bool);

impl Drop for TempGuard {
    fn drop(&mut self) {
        if self.1 {
            let _ = std::fs::remove_file(&self.0);
        }
    }
}

/// Download `spec` (temp file → verify → rename), up to three attempts.
pub async fn download(cl: &reqwest::Client, spec: &FileSpec, cancel: &Cancel, progress: &Progress) -> Result<()> {
    if spec.url.is_empty() {
        bail!("缺少檔案 {}（沒有下載來源）", spec.dest.display());
    }
    let url = https(&spec.url);
    if let Some(dir) = spec.dest.parent() {
        tokio::fs::create_dir_all(dir).await.with_context(|| format!("建立資料夾 {}", dir.display()))?;
    }
    let mut last = None;
    for attempt in 0..3u64 {
        if attempt > 0 {
            cancel
                .run(async {
                    tokio::time::sleep(Duration::from_millis(500 * attempt)).await;
                    Ok(())
                })
                .await?;
        }
        match cancel.run(download_once(cl, &url, spec, progress)).await {
            Ok(()) => return Ok(()),
            Err(e) if is_cancelled(&e) => return Err(e),
            Err(e) if http_status(&e).is_some_and(|s| s == 404 || s == 403 || s == 410) => return Err(e),
            Err(e) => last = Some(e),
        }
    }
    Err(last.unwrap_or_else(|| anyhow!("下載失敗：{url}")))
}

async fn download_once(cl: &reqwest::Client, url: &str, spec: &FileSpec, progress: &Progress) -> Result<()> {
    let mut resp = cl.get(url).send().await?;
    if !resp.status().is_success() {
        return Err(HttpStatus { status: resp.status().as_u16(), url: url.to_string() }.into());
    }
    let tmp = util::temp_sibling(&spec.dest, "s1part");
    let mut guard = TempGuard(tmp.clone(), true);
    let mut file = tokio::fs::File::create(&tmp).await.with_context(|| format!("寫入 {}", tmp.display()))?;
    let mut hasher = spec.hash.as_ref().map(|h| Hasher::new(h.kind));
    let mut got: u64 = 0;
    while let Some(chunk) = resp.chunk().await? {
        got += chunk.len() as u64;
        if let Some(max) = spec.size {
            if got > max {
                bail!("檔案大小不符：{url}");
            }
        }
        if let Some(h) = hasher.as_mut() {
            h.update(&chunk);
        }
        file.write_all(&chunk).await.with_context(|| format!("寫入 {}", tmp.display()))?;
        progress(chunk.len() as u64);
    }
    file.flush().await?;
    file.sync_all().await?;
    drop(file);
    if let Some(max) = spec.size {
        if got != max {
            bail!("檔案大小不符：{url}（{got} / {max}）");
        }
    }
    if let (Some(want), Some(h)) = (&spec.hash, hasher) {
        let have = h.finish();
        if have != want.hex {
            bail!("{} 不符：{url}", want.kind.name());
        }
    }
    let dest = spec.dest.clone();
    tokio::task::spawn_blocking(move || util::rename_retry(&tmp, &dest))
        .await?
        .with_context(|| format!("無法取代 {}（檔案正在使用中？）", spec.dest.display()))?;
    guard.1 = false;
    Ok(())
}

/// Already on disk and good? `quick`: existence and size only (a verified install's fast path).
pub fn check_file(spec: &FileSpec, quick: bool) -> bool {
    let Ok(md) = std::fs::metadata(&spec.dest) else { return false };
    if !md.is_file() {
        return false;
    }
    if spec.size.is_some_and(|s| s != md.len()) {
        return false;
    }
    if quick {
        return true;
    }
    match &spec.hash {
        Some(h) => util::hash_file(&spec.dest, h.kind).map(|got| got == h.hex).unwrap_or(false),
        None => true,
    }
}

/// Make every file present and verified: check them all (in parallel), check the free space for what is missing,
/// then download the missing ones with at most `limit` at a time. Returns how many were downloaded.
pub async fn ensure_files(cl: &reqwest::Client, files: Vec<FileSpec>, quick: bool, limit: usize, cancel: &Arc<Cancel>, progress: &Progress) -> Result<usize> {
    use futures_util::{stream, StreamExt, TryStreamExt};
    cancel.check()?;
    let checked: Vec<(FileSpec, bool)> = stream::iter(files.into_iter().map(|f| {
        let progress = progress.clone();
        async move {
            let spec = f.clone();
            let ok = tokio::task::spawn_blocking(move || check_file(&spec, quick)).await.unwrap_or(false);
            if ok {
                let n = f.size.unwrap_or_else(|| std::fs::metadata(&f.dest).map(|m| m.len()).unwrap_or(0));
                progress(n);
            }
            (f, ok)
        }
    }))
    .buffer_unordered(limit.max(1))
    .collect()
    .await;
    cancel.check()?;
    let missing: Vec<FileSpec> = checked.into_iter().filter(|(_, ok)| !ok).map(|(f, _)| f).collect();
    if missing.is_empty() {
        return Ok(0);
    }
    let need: u64 = missing.iter().map(|f| f.size.unwrap_or(1 << 20)).sum();
    if let Some(dir) = missing[0].dest.parent() {
        ensure_space(dir, need)?;
    }
    let n = missing.len();
    stream::iter(missing.into_iter().map(Ok::<FileSpec, anyhow::Error>))
        .try_for_each_concurrent(limit.max(1), |mut spec| {
            let cl = cl.clone();
            let cancel = cancel.clone();
            let progress = progress.clone();
            async move {
                if spec.hash.is_none() && !spec.url.is_empty() {
                    spec.hash = companion_sha1(&cl, &spec.url, &cancel).await;
                }
                download(&cl, &spec, &cancel, &progress).await
            }
        })
        .await?;
    Ok(n)
}

/// Refuse to start downloading `need` bytes into `dir` without that much room plus 256 MB to spare.
pub fn ensure_space(dir: &Path, need: u64) -> Result<()> {
    const SPARE: u64 = 256 << 20;
    if let Some(free) = util::free_space(dir) {
        if free < need + SPARE {
            bail!("磁碟空間不足：需要約 {} MB，{} 只剩 {} MB", (need + SPARE) >> 20, dir.display(), free >> 20);
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn errors_are_classified() {
        let e: anyhow::Error = HttpStatus { status: 503, url: "u".into() }.into();
        assert!(is_network(&e));
        let e: anyhow::Error = HttpStatus { status: 429, url: "u".into() }.into();
        assert!(is_network(&e));
        let e: anyhow::Error = HttpStatus { status: 404, url: "u".into() }.into();
        assert!(!is_network(&e) && http_status(&e) == Some(404));
        let e = anyhow::Error::from(Cancelled).context("while downloading");
        assert!(is_cancelled(&e));
        assert_eq!(https("http://files.minecraftforge.net/maven/"), "https://files.minecraftforge.net/maven/");
    }

    #[test]
    fn check_file_quick_and_full() {
        let d = util::tmp_dir("net-check");
        let p = d.join("f.bin");
        std::fs::write(&p, b"abc").unwrap();
        let good = FileSpec { url: String::new(), dest: p.clone(), hash: Digest::sha1("a9993e364706816aba3e25717850c26c9cd0d89d"), size: Some(3) };
        assert!(check_file(&good, false) && check_file(&good, true));
        let wrong = FileSpec { hash: Digest::sha1("0000000000000000000000000000000000000000"), ..good.clone() };
        assert!(!check_file(&wrong, false));
        assert!(check_file(&wrong, true), "quick mode trusts the size");
        let short = FileSpec { size: Some(4), ..good };
        assert!(!check_file(&short, true));
        let _ = std::fs::remove_dir_all(&d);
    }
}
