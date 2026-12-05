//! Time played per version, in the file the old launcher keeps too (`%APPDATA%\S1mp1e\playtime.json`:
//! `{ "<mc>": { "seconds", "last", "sessions" } }`), so both launchers add to the same totals. A session counts from
//! the game's window appearing to its end; under 5 s (a start-up crash) it does not count. A file that cannot be read
//! right now is left alone (this session is dropped rather than every earlier one); one that does not parse is kept
//! as `playtime.json.corrupt` and a fresh file starts. Other fields in it are kept as they are.

use serde_json::{json, Map, Value};
use std::collections::BTreeMap;
use std::path::{Path, PathBuf};

/// Sessions shorter than this are start-up failures, not play.
pub const MIN_SESSION: u64 = 5;

pub fn path() -> Option<PathBuf> {
    dirs::config_dir().map(|d| d.join("S1mp1e").join("playtime.json"))
}

/// Seconds per version.
pub fn load(path: &Path) -> BTreeMap<String, u64> {
    let Ok(bytes) = std::fs::read(path) else { return BTreeMap::new() };
    match serde_json::from_slice::<Value>(&bytes) {
        Ok(Value::Object(m)) => m.iter().filter_map(|(k, v)| Some((k.clone(), v.get("seconds")?.as_u64()?))).collect(),
        _ => BTreeMap::new(),
    }
}

/// Add one session of `secs` to `mc` at `now` (Unix seconds) and save; returns the totals as they are now (None
/// when nothing was written: too short, or the file could not be read).
pub fn add(path: &Path, mc: &str, secs: u64, now: u64) -> std::io::Result<Option<BTreeMap<String, u64>>> {
    if secs < MIN_SESSION || mc.is_empty() {
        return Ok(None);
    }
    let mut all: Map<String, Value> = match std::fs::read(path) {
        Ok(bytes) => match serde_json::from_slice::<Value>(&bytes) {
            Ok(Value::Object(m)) => m,
            _ => {
                let _ = std::fs::copy(path, path.with_extension("json.corrupt"));
                Map::new()
            }
        },
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Map::new(),
        Err(_) => return Ok(None),
    };
    let e = super::util::json_object(all.entry(mc.to_string()).or_insert_with(|| json!({})));
    let total = e.get("seconds").and_then(Value::as_u64).unwrap_or(0).saturating_add(secs);
    let sessions = e.get("sessions").and_then(Value::as_u64).unwrap_or(0) + 1;
    e.insert("seconds".into(), json!(total));
    e.insert("sessions".into(), json!(sessions));
    e.insert("last".into(), json!(now));
    if let Some(dir) = path.parent() {
        std::fs::create_dir_all(dir)?;
    }
    let text = serde_json::to_vec_pretty(&Value::Object(all)).map_err(std::io::Error::other)?;
    super::util::write_atomic(path, &text)?;
    Ok(Some(load(path)))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn adds_up_in_the_old_format() {
        let d = std::env::temp_dir().join(format!("s1mp1e-playtime-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        let f = d.join("playtime.json");
        assert!(load(&f).is_empty());
        // the old launcher's file, with a field this one does not know
        std::fs::write(&f, br#"{"26.3":{"seconds":600,"last":1,"sessions":2,"note":"x"}}"#).unwrap();
        assert_eq!(load(&f).get("26.3"), Some(&600));
        let t = add(&f, "26.3", 30, 99).unwrap().unwrap();
        assert_eq!(t.get("26.3"), Some(&630));
        let v: Value = serde_json::from_slice(&std::fs::read(&f).unwrap()).unwrap();
        assert_eq!((v["26.3"]["sessions"].as_u64(), v["26.3"]["last"].as_u64(), v["26.3"]["note"].as_str()), (Some(3), Some(99), Some("x")));
        // too short: not counted, nothing written
        assert!(add(&f, "1.8.9", 4, 100).unwrap().is_none());
        assert!(!load(&f).contains_key("1.8.9"));
        // a broken file is kept aside and a fresh one starts
        std::fs::write(&f, b"{not json").unwrap();
        assert_eq!(add(&f, "26.3", 5, 101).unwrap().unwrap().get("26.3"), Some(&5));
        assert!(f.with_extension("json.corrupt").is_file());
        let _ = std::fs::remove_dir_all(&d);
    }
}
