//! The launcher's own updates: the newest release of the S1mp1e GitHub repository and its `*setup*.exe` asset,
//! downloaded into `%TEMP%\S1mp1e-update\` and run with Inno Setup's /SILENT /NOCANCEL once the launcher is about to
//! close. Never while a game is being prepared or running.
//!
//! Two checks before anything runs: the SHA-256 digest GitHub publishes for the asset (the download is what was
//! uploaded), and the developer's Ed25519 signature in `<installer>.sig` (what was uploaded is a real S1mp1e release:
//! a hijacked GitHub account cannot sign). The signature covers the installer's SHA-256 and its version, so an old
//! signed installer cannot be passed off as a newer release. No digest or no signature: no update.

use super::net::{self, Cancel, FileSpec, Progress};
use super::util::{self, Digest};
use anyhow::{anyhow, bail, Context, Result};
use ed25519_dalek::{Signature, VerifyingKey};
use std::path::PathBuf;

const LATEST_API: &str = "https://api.github.com/repos/tien11668899/S1mp1e/releases/latest";
const DOWNLOAD_PREFIX: &str = "https://github.com/tien11668899/S1mp1e/releases/download/";

#[derive(Clone, Debug, PartialEq)]
pub struct Release {
    /// "0.3.1"
    pub version: String,
    pub url: String,
    pub name: String,
    pub size: u64,
    pub sha256: String,
    /// the developer's signature beside it (`<name>.sig`)
    pub sig_url: String,
    /// the release notes (first lines)
    pub notes: String,
}

/// What the developer's key signs for a release's installer (domain, installer SHA-256, version).
pub fn signed_message(sha256_hex: &str, version: &str) -> Vec<u8> {
    format!("s1mp1e-update-v1\n{}\n{}\n", sha256_hex.to_ascii_lowercase(), version.trim_start_matches(['v', 'V'])).into_bytes()
}

/// The installer with this SHA-256 is release `version`, signed by `key`.
pub fn verify_signature(sha256_hex: &str, version: &str, sig_hex: &str, key: &VerifyingKey) -> Result<()> {
    let bytes = util::unhex(sig_hex.trim()).ok_or_else(|| anyhow!("更新檔的簽章格式錯誤"))?;
    let sig = Signature::from_slice(&bytes).map_err(|_| anyhow!("更新檔的簽章長度錯誤"))?;
    key.verify_strict(&signed_message(sha256_hex, version), &sig).map_err(|_| anyhow!("更新檔的簽章不符，沒有安裝"))
}

/// "v0.3.1" / "0.3.1-beta" → [0, 3, 1].
fn numbers(v: &str) -> Vec<u64> {
    v.trim().trim_start_matches(['v', 'V']).split(['-', '+']).next().unwrap_or("").split('.').map(|p| p.parse().unwrap_or(0)).collect()
}

pub fn is_newer(candidate: &str, current: &str) -> bool {
    let (a, b) = (numbers(candidate), numbers(current));
    for i in 0..a.len().max(b.len()) {
        let (x, y) = (a.get(i).copied().unwrap_or(0), b.get(i).copied().unwrap_or(0));
        if x != y {
            return x > y;
        }
    }
    false
}

/// The release JSON → a release newer than `current` with a verifiable installer, if any.
pub fn parse(bytes: &[u8], current: &str) -> Result<Option<Release>> {
    let v: serde_json::Value = serde_json::from_slice(bytes).context("更新資訊格式錯誤")?;
    let tag = v.get("tag_name").and_then(|t| t.as_str()).unwrap_or("");
    if v.get("draft").and_then(|d| d.as_bool()) == Some(true) || v.get("prerelease").and_then(|d| d.as_bool()) == Some(true) || !is_newer(tag, current) {
        return Ok(None);
    }
    let assets = v.get("assets").and_then(|a| a.as_array()).cloned().unwrap_or_default();
    let url_of = |want: &str| {
        assets.iter().find(|a| a.get("name").and_then(|n| n.as_str()) == Some(want)).and_then(|a| a.get("browser_download_url")).and_then(|u| u.as_str())
    };
    for a in &assets {
        let name = a.get("name").and_then(|n| n.as_str()).unwrap_or("");
        let lower = name.to_ascii_lowercase();
        if !(lower.contains("setup") && lower.ends_with(".exe")) {
            continue;
        }
        let url = a.get("browser_download_url").and_then(|u| u.as_str()).unwrap_or("");
        let sha = a.get("digest").and_then(|d| d.as_str()).and_then(|d| d.strip_prefix("sha256:")).unwrap_or("").to_ascii_lowercase();
        let size = a.get("size").and_then(|s| s.as_u64()).unwrap_or(0);
        let plain = !name.contains(['/', '\\']) && !name.contains("..");
        if !url.starts_with(DOWNLOAD_PREFIX) || url.contains("..") || Digest::sha256(&sha).is_none() || size == 0 || !plain {
            bail!("更新檔沒有可驗證的雜湊值，沒有下載");
        }
        let sig_url = url_of(&format!("{name}.sig"))
            .filter(|u| u.starts_with(DOWNLOAD_PREFIX) && !u.contains(".."))
            .ok_or_else(|| anyhow!("更新檔沒有開發者簽章，沒有下載"))?;
        let notes: String =
            v.get("body").and_then(|b| b.as_str()).unwrap_or("").lines().filter(|l| !l.trim().is_empty()).take(4).collect::<Vec<_>>().join("\n");
        return Ok(Some(Release {
            version: tag.trim_start_matches(['v', 'V']).to_string(),
            url: url.to_string(),
            name: name.to_string(),
            size,
            sha256: sha,
            sig_url: sig_url.to_string(),
            notes,
        }));
    }
    Ok(None)
}

pub async fn check(cl: &reqwest::Client, cancel: &Cancel) -> Result<Option<Release>> {
    let bytes = net::get_bytes(cl, LATEST_API, cancel, 2 << 20).await.context("無法檢查更新")?;
    parse(&bytes, env!("CARGO_PKG_VERSION"))
}

pub fn dir() -> PathBuf {
    std::env::temp_dir().join("S1mp1e-update")
}

/// Download the installer and check both its digest and the developer's signature; returns its path.
pub async fn download(cl: &reqwest::Client, r: &Release, cancel: &Cancel, progress: &Progress) -> Result<PathBuf> {
    let key = super::glass::trusted_key().ok_or_else(|| anyhow!("這個版本沒有內建簽章金鑰，不能自動更新"))?;
    let sig = net::get_bytes(cl, &r.sig_url, cancel, 1024).await.context("無法取得更新檔的簽章")?;
    verify_signature(&r.sha256, &r.version, &String::from_utf8_lossy(&sig), &key)?;
    let d = dir();
    let _ = std::fs::remove_dir_all(&d);
    std::fs::create_dir_all(&d)?;
    let dest = d.join(&r.name);
    // the digest the signature covers is the one the download is checked against
    let spec = FileSpec { url: r.url.clone(), dest: dest.clone(), hash: Digest::sha256(&r.sha256), size: Some(r.size) };
    net::download(cl, &spec, cancel, progress).await?;
    Ok(dest)
}

/// Start the verified installer quietly (the launcher closes right after).
pub fn run(installer: &std::path::Path) -> Result<()> {
    if !installer.starts_with(dir()) || !installer.is_file() {
        bail!("找不到更新檔");
    }
    std::process::Command::new(installer).args(["/SILENT", "/NOCANCEL"]).spawn().map(|_| ()).map_err(|e| anyhow!("無法執行更新檔：{e}"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn versions() {
        assert!(is_newer("v0.3.1", "0.3.0"));
        assert!(is_newer("1.0", "0.9.9"));
        assert!(!is_newer("v0.2.14", "0.3.0"));
        assert!(!is_newer("0.3.0", "0.3.0"));
    }

    #[test]
    fn releases() {
        let ok = br#"{"tag_name":"v0.4.0","body":"New\n\nThings","assets":[
            {"name":"notes.txt","browser_download_url":"https://github.com/tien11668899/S1mp1e/releases/download/v0.4.0/notes.txt","size":1},
            {"name":"S1mp1e-setup-0.4.0.exe","browser_download_url":"https://github.com/tien11668899/S1mp1e/releases/download/v0.4.0/S1mp1e-setup-0.4.0.exe","size":5000,"digest":"sha256:AB12AB12AB12AB12AB12AB12AB12AB12AB12AB12AB12AB12AB12AB12AB12AB12"},
            {"name":"S1mp1e-setup-0.4.0.exe.sig","browser_download_url":"https://github.com/tien11668899/S1mp1e/releases/download/v0.4.0/S1mp1e-setup-0.4.0.exe.sig","size":129}]}"#;
        let r = parse(ok, "0.3.0").unwrap().unwrap();
        assert_eq!((r.version.as_str(), r.size, r.notes.as_str()), ("0.4.0", 5000, "New\nThings"));
        assert!(r.sig_url.ends_with("/S1mp1e-setup-0.4.0.exe.sig"));
        // without the developer's signature beside it: refused
        let unsigned = String::from_utf8_lossy(ok).replace(r#""name":"S1mp1e-setup-0.4.0.exe.sig""#, r#""name":"other.sig""#);
        assert!(parse(unsigned.as_bytes(), "0.3.0").is_err());
        assert_eq!(r.sha256, "ab12ab12ab12ab12ab12ab12ab12ab12ab12ab12ab12ab12ab12ab12ab12ab12");
        // older, or a pre-release: nothing
        assert!(parse(ok, "0.4.0").unwrap().is_none());
        assert!(parse(br#"{"tag_name":"v9","prerelease":true,"assets":[]}"#, "0.3.0").unwrap().is_none());
        // no digest, or another host: refused
        let nodigest = br#"{"tag_name":"v0.4.0","assets":[{"name":"S1mp1e-setup.exe","browser_download_url":"https://github.com/tien11668899/S1mp1e/releases/download/v0.4.0/S1mp1e-setup.exe","size":5}]}"#;
        assert!(parse(nodigest, "0.3.0").is_err());
        let elsewhere = br#"{"tag_name":"v0.4.0","assets":[{"name":"S1mp1e-setup.exe","browser_download_url":"https://evil.example/S1mp1e-setup.exe","size":5,"digest":"sha256:ab12ab12ab12ab12ab12ab12ab12ab12ab12ab12ab12ab12ab12ab12ab12ab12"}]}"#;
        assert!(parse(elsewhere, "0.3.0").is_err());
    }

    /// The signature binds the installer's digest and its version.
    #[test]
    fn signatures() {
        use ed25519_dalek::{Signer, SigningKey};
        let key = SigningKey::from_bytes(&[7u8; 32]);
        let sha = "ab".repeat(32);
        let sig = util::hex(&key.sign(&signed_message(&sha, "0.4.0")).to_bytes());
        let public = key.verifying_key();
        assert!(verify_signature(&sha, "0.4.0", &sig, &public).is_ok());
        assert!(verify_signature(&sha, "v0.4.0", &format!("{sig}\n"), &public).is_ok(), "a tag's v and a newline do not matter");
        assert!(verify_signature(&"cd".repeat(32), "0.4.0", &sig, &public).is_err(), "another installer");
        assert!(verify_signature(&sha, "0.5.0", &sig, &public).is_err(), "an old installer passed off as a newer release");
        assert!(verify_signature(&sha, "0.4.0", "zz", &public).is_err());
        let other = SigningKey::from_bytes(&[8u8; 32]).verifying_key();
        assert!(verify_signature(&sha, "0.4.0", &sig, &other).is_err(), "another key");
    }
}
