//! The performance pack's JVM part, only where it was measured (docs/PERFORMANCE.md, old perf.rs): ZGC on Java 25+
//! with a heap of at least 4 GB, for 26.2 / 26.3 on Fabric. Decided by the Java actually used; never added on top
//! of a collector the player chose. A crash whose evidence names ZGC switches it off for that version (with the
//! reason kept in `<data>\perf.json`); a crash without such evidence does not.

use super::util;
use super::Loader;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::path::Path;

const MEASURED: &[&str] = &["26.2", "26.3"];

pub fn user_sets_gc(args: &[String]) -> bool {
    args.iter().any(|a| {
        let a = a.to_ascii_lowercase();
        (a.starts_with("-xx:+use") && a.ends_with("gc"))
            || a.starts_with("-xx:maxgcpausemillis")
            || a.starts_with("-xx:g1")
            || a.starts_with("-xx:+zgenerational")
            || a.starts_with("-xx:-zgenerational")
    })
}

/// The pack's JVM flags for this launch.
pub fn jvm_flags(mc: &str, loader: Loader, java_major: u32, heap_mb: u32, user_args: &[String]) -> Vec<String> {
    if loader == Loader::Fabric && MEASURED.contains(&mc) && java_major >= 25 && heap_mb >= 4096 && !user_sets_gc(user_args) {
        vec!["-XX:+UseZGC".to_string()]
    } else {
        Vec::new()
    }
}

#[derive(Serialize, Deserialize, Default, Debug, PartialEq)]
pub struct State {
    /// mc → why the pack is off there
    #[serde(default)]
    pub disabled: BTreeMap<String, String>,
}

pub fn load(path: &Path) -> State {
    std::fs::read(path).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default()
}

pub fn save(path: &Path, s: &State) -> std::io::Result<()> {
    util::write_atomic(path, &serde_json::to_vec_pretty(s).map_err(std::io::Error::other)?)
}

/// Does a crash report / hs_err file point at the pack? Only the error part counts (the system details list every
/// JVM flag in every report).
pub fn blames_pack(text: &str) -> bool {
    let head = text.split("-- System Details --").next().unwrap_or(text);
    let head = head.split("---------------  S Y S T E M  ---------------").next().unwrap_or(head).to_ascii_lowercase();
    head.contains("zgc") || head.contains("zcollectedheap") || head.contains("zpage")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_where_measured() {
        assert_eq!(jvm_flags("26.3", Loader::Fabric, 25, 4096, &[]), vec!["-XX:+UseZGC".to_string()]);
        assert!(jvm_flags("26.3", Loader::Fabric, 25, 2048, &[]).is_empty(), "too little heap");
        assert!(jvm_flags("1.21.1", Loader::Fabric, 21, 8192, &[]).is_empty(), "not measured");
        assert!(jvm_flags("1.8.9", Loader::Ornithe, 25, 8192, &[]).is_empty(), "Ornithe not measured");
        assert!(jvm_flags("26.3", Loader::Fabric, 21, 8192, &[]).is_empty(), "custom Java 21");
        assert!(jvm_flags("26.3", Loader::Fabric, 25, 8192, &["-XX:+UseG1GC".into()]).is_empty(), "the player's collector");
        assert!(blames_pack("Description: x\n\tat ZCollectedHeap::foo\n-- System Details --\n"));
        assert!(!blames_pack("Description: Rendering\n-- System Details --\nJVM Flags: -XX:+UseZGC"));
    }
}
