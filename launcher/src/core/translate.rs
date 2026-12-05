//! Mod descriptions in Traditional Chinese, as the old launcher showed them: Google Translate's public web endpoint,
//! sent only the description text (never anything about the player), cached on disk. Off with
//! `Settings::translate`.

use super::net::{self, Cancel};
use super::util;
use anyhow::{Context, Result};
use std::collections::BTreeMap;
use std::path::{Path, PathBuf};

const MAX_CHARS: usize = 1500;
const MAX_CACHED: usize = 800;

/// Worth translating: has Latin letters and no Chinese / Japanese / Korean already.
pub fn needs(text: &str) -> bool {
    let cjk = text.chars().any(|c| matches!(c as u32, 0x3040..=0x30ff | 0x3400..=0x4dbf | 0x4e00..=0x9fff | 0xac00..=0xd7af | 0xf900..=0xfaff));
    !cjk && text.chars().filter(|c| c.is_ascii_alphabetic()).count() >= 3
}

fn key(text: &str) -> String {
    util::hash_bytes(util::HashKind::Sha1, text.as_bytes())
}

fn path(cache: &Path) -> PathBuf {
    cache.join("translate.json")
}

pub fn cached(cache: &Path, text: &str) -> Option<String> {
    let map: BTreeMap<String, String> = std::fs::read(path(cache)).ok().and_then(|b| serde_json::from_slice(&b).ok())?;
    map.get(&key(text)).cloned()
}

pub fn remember(cache: &Path, text: &str, translated: &str) {
    let p = path(cache);
    let mut map: BTreeMap<String, String> = std::fs::read(&p).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default();
    while map.len() >= MAX_CACHED {
        map.pop_first();
    }
    map.insert(key(text), translated.to_string());
    if let Ok(b) = serde_json::to_vec(&map) {
        let _ = std::fs::create_dir_all(cache);
        let _ = util::write_atomic(&p, &b);
    }
}

/// The URL for `text` (pure; tested).
pub fn url(text: &str) -> String {
    let t: String = text.chars().take(MAX_CHARS).collect();
    format!("https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=zh-TW&dt=t&q={}", super::modrinth::enc(&t))
}

/// The translation out of the endpoint's answer: `[[["譯文","原文",…],…],…]`.
pub fn parse(bytes: &[u8]) -> Option<String> {
    let v: serde_json::Value = serde_json::from_slice(bytes).ok()?;
    let parts = v.get(0)?.as_array()?;
    let out: String = parts.iter().filter_map(|p| p.get(0).and_then(|s| s.as_str())).collect();
    (!out.trim().is_empty()).then_some(out)
}

pub async fn translate(cl: &reqwest::Client, text: &str, cancel: &Cancel) -> Result<String> {
    let bytes = net::get_bytes(cl, &url(text), cancel, 256 << 10).await.context("翻譯失敗")?;
    parse(&bytes).context("翻譯的回應格式不對")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn what_gets_translated_and_how_answers_are_read() {
        assert!(needs("Rendering engine replacement"));
        assert!(!needs("渲染引擎"));
        assert!(!needs("Sodium 渲染"), "already has Chinese");
        assert!(!needs("1.2"));
        let u = url("a b&c");
        assert!(u.starts_with("https://translate.googleapis.com/") && u.ends_with("q=a%20b%26c"));
        assert_eq!(parse(r#"[[["你好","Hello",null],["世界","world",null]],null,"en"]"#.as_bytes()).as_deref(), Some("你好世界"));
        assert!(parse(b"<html>").is_none());
        let d = util::tmp_dir("translate");
        assert!(cached(&d, "x").is_none());
        remember(&d, "Hello", "你好");
        assert_eq!(cached(&d, "Hello").as_deref(), Some("你好"));
        let _ = std::fs::remove_dir_all(&d);
    }
}
