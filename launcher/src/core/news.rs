//! 最近更新: S1mp1e's recent changes, for the widget stack on 開始遊戲. The list compiled in (glass-mods/news.json) is
//! replaced by the same file on GitHub (next to the glass mods) when that one has newer entries; the last good copy is
//! kept in the cache folder. Text only, size-limited and trimmed: it is shown, never followed (no links, no actions).

use super::NewsItem;
use anyhow::{Context, Result};
use serde::Deserialize;
use std::path::Path;

/// The most entries kept (newest first).
pub const MAX_ITEMS: usize = 12;
const MAX_TITLE: usize = 24;
const MAX_BODY: usize = 120;
const MAX_TAGS: usize = 4;
const MAX_TAG: usize = 10;
/// The full write-up shown when the widget is opened: paragraphs, each cut like the body.
const MAX_PARAGRAPHS: usize = 6;
const MAX_PARAGRAPH: usize = 300;
/// The largest file accepted (the shipped one is ~2 KB).
pub const MAX_BYTES: usize = 64 * 1024;

const BUNDLED: &[u8] = include_bytes!("../../../glass-mods/news.json");

#[derive(Deserialize)]
struct File {
    #[serde(default)]
    items: Vec<Raw>,
}

#[derive(Deserialize)]
struct Raw {
    #[serde(default)]
    date: String,
    #[serde(default)]
    title: String,
    #[serde(default)]
    body: String,
    #[serde(default)]
    tags: Vec<String>,
    #[serde(default)]
    detail: Vec<String>,
    #[serde(default)]
    icon: String,
    #[serde(default)]
    color: String,
}

/// A symbol or colour name: lowercase letters, digits and dashes, at most 20 ("" when it is anything else).
fn name(s: &str) -> String {
    let t = s.trim();
    if t.len() <= 20 && t.chars().all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '-') {
        t.to_string()
    } else {
        String::new()
    }
}

fn cut(s: &str, n: usize) -> String {
    let t: String = s.split_whitespace().collect::<Vec<_>>().join(" ");
    if t.chars().count() <= n {
        t
    } else {
        t.chars().take(n.saturating_sub(1)).collect::<String>().trim_end().to_string() + "…"
    }
}

/// "YYYY-MM-DD" with a plausible month and day.
fn valid_date(d: &str) -> bool {
    let b = d.as_bytes();
    if b.len() != 10 || b[4] != b'-' || b[7] != b'-' {
        return false;
    }
    let num = |r: std::ops::Range<usize>| d.get(r).and_then(|s| s.parse::<u32>().ok());
    matches!((num(0..4), num(5..7), num(8..10)), (Some(y), Some(m), Some(dd)) if (2000..=2100).contains(&y) && (1..=12).contains(&m) && (1..=31).contains(&dd))
}

/// The entries of a news file: valid ones only, trimmed, newest first, at most MAX_ITEMS.
pub fn parse(bytes: &[u8]) -> Result<Vec<NewsItem>> {
    if bytes.len() > MAX_BYTES {
        anyhow::bail!("news file too large ({} bytes)", bytes.len());
    }
    let f: File = serde_json::from_slice(bytes).context("news file is not valid JSON")?;
    let mut items: Vec<NewsItem> = f
        .items
        .into_iter()
        .filter(|r| valid_date(r.date.trim()) && !r.title.trim().is_empty())
        .map(|r| NewsItem {
            date: r.date.trim().to_string(),
            title: cut(&r.title, MAX_TITLE),
            body: cut(&r.body, MAX_BODY),
            tags: r.tags.iter().map(|t| cut(t, MAX_TAG)).filter(|t| !t.is_empty()).take(MAX_TAGS).collect(),
            detail: r.detail.iter().map(|t| cut(t, MAX_PARAGRAPH)).filter(|t| !t.is_empty()).take(MAX_PARAGRAPHS).collect(),
            icon: name(&r.icon),
            color: name(&r.color),
        })
        .collect();
    // newest first; the file's own order within a day
    items.sort_by(|a, b| b.date.cmp(&a.date));
    items.truncate(MAX_ITEMS);
    Ok(items)
}

/// The list compiled into this launcher.
pub fn bundled() -> Vec<NewsItem> {
    parse(BUNDLED).unwrap_or_default()
}

/// The newest date of a list ("" when empty).
fn newest(items: &[NewsItem]) -> &str {
    items.first().map_or("", |i| i.date.as_str())
}

/// Whether `other` should replace `current`: it has entries at least as new (a fetched list wins a tie).
pub fn is_newer(other: &[NewsItem], current: &[NewsItem]) -> bool {
    !other.is_empty() && newest(other) >= newest(current)
}

/// What to show at start: the compiled-in list, or the cached download when that one is newer.
pub fn load(cache_dir: &Path) -> Vec<NewsItem> {
    let mut items = bundled();
    if let Ok(b) = std::fs::read(cache_dir.join("news.json")) {
        if let Ok(cached) = parse(&b) {
            if is_newer(&cached, &items) {
                items = cached;
            }
        }
    }
    items
}

/// The file on GitHub, next to the glass mods.
#[cfg_attr(test, allow(dead_code))]
pub fn url() -> String {
    format!("{}news.json", super::glass::BASE_URL)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_bundled_list_parses_newest_first() {
        let items = bundled();
        assert!(!items.is_empty());
        assert!(items.windows(2).all(|w| w[0].date >= w[1].date));
    }

    #[test]
    fn bad_entries_are_dropped_and_long_text_cut() {
        let long = "字".repeat(300);
        let j = format!(
            r#"{{"items":[{{"date":"2026-13-01","title":"x"}},{{"date":"2026-12-01","title":""}},{{"date":"2026-12-02","title":"{long}","body":"{long}","tags":["a","b","c","d","e"]}}]}}"#
        );
        let items = parse(j.as_bytes()).unwrap();
        assert_eq!(items.len(), 1);
        assert_eq!(items[0].title.chars().count(), MAX_TITLE);
        assert!(items[0].title.ends_with('…'));
        assert_eq!(items[0].body.chars().count(), MAX_BODY);
        assert_eq!(items[0].tags.len(), MAX_TAGS);
    }

    #[test]
    fn the_write_up_keeps_its_paragraphs_within_limits() {
        let long = "字".repeat(400);
        let paras: Vec<String> = (0..9)
            .map(|i| {
                if i == 1 {
                    long.clone()
                } else if i == 2 {
                    "  ".into()
                } else {
                    format!("第 {i} 段")
                }
            })
            .collect();
        let j = serde_json::json!({"items": [{"date": "2026-12-02", "title": "t", "detail": paras}]}).to_string();
        let items = parse(j.as_bytes()).unwrap();
        let d = &items[0].detail;
        assert_eq!(d.len(), MAX_PARAGRAPHS, "the blank one dropped, then six kept");
        assert_eq!(d[0], "第 0 段");
        assert_eq!(d[1].chars().count(), MAX_PARAGRAPH);
        assert_eq!(d[2], "第 3 段");
        // the bundled entries all have one, and a symbol in a colour
        assert!(bundled().iter().all(|i| !i.detail.is_empty() && !i.icon.is_empty() && !i.color.is_empty()));
    }

    #[test]
    fn symbol_and_colour_names_are_plain_words_or_nothing() {
        let j =
            r#"{"items":[{"date":"2026-12-02","title":"t","icon":"blossom","color":"pink"},{"date":"2026-12-01","title":"u","icon":"../x","color":"Pink "}]}"#;
        let items = parse(j.as_bytes()).unwrap();
        assert_eq!((items[0].icon.as_str(), items[0].color.as_str()), ("blossom", "pink"));
        assert_eq!((items[1].icon.as_str(), items[1].color.as_str()), ("", ""));
    }

    #[test]
    fn a_fetched_list_replaces_an_older_one_only() {
        let a = parse(br#"{"items":[{"date":"2026-12-10","title":"a"}]}"#).unwrap();
        let b = parse(br#"{"items":[{"date":"2026-12-11","title":"b"}]}"#).unwrap();
        assert!(is_newer(&b, &a));
        assert!(!is_newer(&a, &b));
        assert!(is_newer(&a, &a));
        assert!(!is_newer(&[], &a));
    }

    #[test]
    fn oversized_files_are_refused() {
        assert!(parse(&vec![b' '; MAX_BYTES + 1]).is_err());
    }
}
