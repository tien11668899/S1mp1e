//! The supported versions (glass-mods/README.md and the old `GLASS_SHARED` table, in one place): which loader each
//! game version runs on and which glass jar(s) it loads. Newest first; 26.3 stays the default until 26.4 has everything
//! (the home page's card invites players to switch).

use super::Loader;

pub struct Supported {
    pub mc: &'static str,
    pub loader: Loader,
    /// glass jar keys (`glass-<key>.jar`); the first one is "the" glass jar of the version
    pub glass: &'static [&'static str],
}

pub const DEFAULT: &str = "26.3";

/// Newest first. 1.21, 1.21.2, 1.21.6/7 and 1.21.9 run another version's glass jar (each was checked in game).
pub const SUPPORTED: &[Supported] = &[
    Supported { mc: "26.4", loader: Loader::Fabric, glass: &["26.4"] },
    Supported { mc: "26.3", loader: Loader::Fabric, glass: &["26.3"] },
    Supported { mc: "26.2", loader: Loader::Fabric, glass: &["26.2"] },
    Supported { mc: "1.21.11", loader: Loader::Fabric, glass: &["1.21.11"] },
    Supported { mc: "1.21.10", loader: Loader::Fabric, glass: &["1.21.10"] },
    Supported { mc: "1.21.9", loader: Loader::Fabric, glass: &["1.21.10"] },
    Supported { mc: "1.21.8", loader: Loader::Fabric, glass: &["1.21.8"] },
    Supported { mc: "1.21.7", loader: Loader::Fabric, glass: &["1.21.8"] },
    Supported { mc: "1.21.6", loader: Loader::Fabric, glass: &["1.21.8"] },
    Supported { mc: "1.21.5", loader: Loader::Fabric, glass: &["1.21.5"] },
    Supported { mc: "1.21.4", loader: Loader::Fabric, glass: &["1.21.4"] },
    Supported { mc: "1.21.3", loader: Loader::Fabric, glass: &["1.21.3"] },
    Supported { mc: "1.21.2", loader: Loader::Fabric, glass: &["1.21.3"] },
    Supported { mc: "1.21.1", loader: Loader::Fabric, glass: &["1.21.1"] },
    Supported { mc: "1.21", loader: Loader::Fabric, glass: &["1.21.1"] },
    Supported { mc: "1.20.1", loader: Loader::Fabric, glass: &["1.20.1"] },
    Supported { mc: "1.19.2", loader: Loader::Fabric, glass: &["1.19.2"] },
    Supported { mc: "1.18.2", loader: Loader::Fabric, glass: &["1.18.2"] },
    Supported { mc: "1.17.1", loader: Loader::Fabric, glass: &["1.17.1"] },
    Supported { mc: "1.16.5", loader: Loader::Fabric, glass: &["1.16.5"] },
    Supported { mc: "1.15.2", loader: Loader::Fabric, glass: &["1.15.2"] },
    Supported { mc: "1.14.4", loader: Loader::Fabric, glass: &["1.14.4"] },
    Supported { mc: "1.13.2", loader: Loader::Fabric, glass: &["1.13.2"] },
    Supported { mc: "1.12.2", loader: Loader::Forge, glass: &["1.12.2"] },
    // the Ornithe line: its own glass build plus the Forge 1.8.9 compat layer (loads the player's Forge mods)
    Supported { mc: "1.8.9", loader: Loader::Ornithe, glass: &["1.8.9-ornithe", "1.8.9-forgecompat"] },
];

pub fn find(mc: &str) -> Option<&'static Supported> {
    SUPPORTED.iter().find(|s| s.mc == mc)
}

pub fn is_supported(mc: &str) -> bool {
    find(mc).is_some()
}

/// 26.x (the graphics-API option exists only there).
pub fn is_26x(mc: &str) -> bool {
    mc.starts_with("26.")
}

/// Compare dotted numeric versions (`1.21.10` > `1.21.9`).
#[cfg(test)]
pub fn cmp_mc(a: &str, b: &str) -> std::cmp::Ordering {
    let pa: Vec<u64> = a.split('.').map(|p| p.parse().unwrap_or(0)).collect();
    let pb: Vec<u64> = b.split('.').map(|p| p.parse().unwrap_or(0)).collect();
    for i in 0..pa.len().max(pb.len()) {
        let o = pa.get(i).copied().unwrap_or(0).cmp(&pb.get(i).copied().unwrap_or(0));
        if o != std::cmp::Ordering::Equal {
            return o;
        }
    }
    std::cmp::Ordering::Equal
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn table_is_newest_first_and_complete() {
        assert_eq!(SUPPORTED.len(), 25);
        for w in SUPPORTED.windows(2) {
            assert_eq!(cmp_mc(w[0].mc, w[1].mc), std::cmp::Ordering::Greater, "{} before {}", w[0].mc, w[1].mc);
        }
        assert_eq!(SUPPORTED[0].mc, "26.4");
        assert!(find(DEFAULT).is_some());
        assert_eq!(find("1.21").unwrap().glass, &["1.21.1"]);
        assert_eq!(find("1.21.2").unwrap().glass, &["1.21.3"]);
        assert_eq!(find("1.21.7").unwrap().glass, &["1.21.8"]);
        assert_eq!(find("1.21.9").unwrap().glass, &["1.21.10"]);
        assert_eq!(find("1.8.9").unwrap().loader, Loader::Ornithe);
        assert_eq!(find("1.12.2").unwrap().loader, Loader::Forge);
        assert!(find("1.8.8").is_none());
    }
}
