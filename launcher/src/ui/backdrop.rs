//! The background: which panorama (scene) at which time of day — the picker at the bottom right. The same choice is
//! the game's: S1mp1e's 26.3 title screen reads and writes `.minecraft\s1mp1e-mods\panorama\selection.json`, and finds
//! the lake's pictures next to it (`panorama\lake\<time>\panorama_N.jpg`, written here from the launcher's own copy).

use std::path::{Path, PathBuf};

/// A scene: the lake (S1mp1e's own capture: a 400-block lake ringed by snow-capped peaks up to Y 320 in a vanilla
/// 「巨大化」 world, four times of day, snow falling over it) or the game's own panorama (from the installed game).
#[derive(Clone, Copy, Debug, PartialEq, Eq, Default)]
pub enum Scene {
    #[default]
    Lake,
    Vanilla,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Default)]
pub enum Time {
    /// follows the clock (清晨 5–8, 白天 8–17, 黃昏 17–19, 夜晚 19–5)
    #[default]
    Auto,
    Dawn,
    Day,
    Dusk,
    Night,
}

pub const SCENES: [Scene; 2] = [Scene::Lake, Scene::Vanilla];
pub const TIMES: [Time; 5] = [Time::Auto, Time::Dawn, Time::Day, Time::Dusk, Time::Night];

impl Scene {
    pub fn name(self) -> &'static str {
        match self {
            Scene::Lake => "雪山湖",
            Scene::Vanilla => "Minecraft 原版",
        }
    }

    fn key(self) -> &'static str {
        match self {
            Scene::Lake => "lake",
            Scene::Vanilla => "vanilla",
        }
    }

    fn from_key(s: &str) -> Option<Scene> {
        SCENES.iter().copied().find(|x| x.key() == s)
    }

    /// The scene has pictures for each time of day.
    pub fn has_times(self) -> bool {
        self == Scene::Lake
    }
}

impl Time {
    pub fn name(self) -> &'static str {
        match self {
            Time::Auto => "跟著時間",
            Time::Dawn => "清晨",
            Time::Day => "白天",
            Time::Dusk => "黃昏",
            Time::Night => "夜晚",
        }
    }

    pub fn key(self) -> &'static str {
        match self {
            Time::Auto => "auto",
            Time::Dawn => "dawn",
            Time::Day => "day",
            Time::Dusk => "dusk",
            Time::Night => "night",
        }
    }

    fn from_key(s: &str) -> Option<Time> {
        TIMES.iter().copied().find(|x| x.key() == s)
    }

    /// The time of day to show: `Auto` by the hour (0–23, local).
    pub fn resolve(self, hour: u32) -> Time {
        match self {
            Time::Auto => match hour {
                5..=7 => Time::Dawn,
                8..=16 => Time::Day,
                17..=18 => Time::Dusk,
                _ => Time::Night,
            },
            t => t,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Default)]
pub struct Selection {
    pub scene: Scene,
    pub time: Time,
}

impl Selection {
    /// The capsule's words: "雪山湖 · 黃昏" (the time as chosen; 跟著時間 shows what it is now).
    pub fn label(self, hour: u32) -> String {
        if self.scene.has_times() {
            format!("{} · {}", self.scene.name(), self.time.resolve(hour).name())
        } else {
            self.scene.name().to_string()
        }
    }

    /// What to load: the scene, and the concrete time of day for a scene that has them.
    pub fn shown(self, hour: u32) -> (Scene, Option<Time>) {
        (self.scene, self.scene.has_times().then(|| self.time.resolve(hour)))
    }

    fn to_json(self) -> String {
        format!("{{\n  \"scene\": \"{}\",\n  \"time\": \"{}\"\n}}\n", self.scene.key(), self.time.key())
    }

    fn from_json(text: &str) -> Selection {
        let v: serde_json::Value = serde_json::from_str(text.trim_start_matches('\u{feff}')).unwrap_or(serde_json::Value::Null);
        Selection {
            scene: v.get("scene").and_then(|s| s.as_str()).and_then(Scene::from_key).unwrap_or_default(),
            time: v.get("time").and_then(|s| s.as_str()).and_then(Time::from_key).unwrap_or_default(),
        }
    }
}

/// `.minecraft\s1mp1e-mods\panorama` (the game folder's; the default one when there is none yet).
pub fn shared_dir(game_dir: Option<&Path>) -> Option<PathBuf> {
    let root = match game_dir {
        Some(d) => d.to_path_buf(),
        None => PathBuf::from(std::env::var_os("APPDATA")?).join(".minecraft"),
    };
    Some(root.join("s1mp1e-mods").join("panorama"))
}

/// The choice as the game last left it (defaults when there is none or it cannot be read).
pub fn load(game_dir: Option<&Path>) -> Selection {
    shared_dir(game_dir).and_then(|d| std::fs::read_to_string(d.join("selection.json")).ok()).map(|t| Selection::from_json(&t)).unwrap_or_default()
}

/// Save the choice for the game too (atomically: temp + rename).
pub fn save(game_dir: Option<&Path>, sel: Selection) -> std::io::Result<()> {
    let dir = shared_dir(game_dir).ok_or_else(|| std::io::Error::other("找不到 .minecraft"))?;
    std::fs::create_dir_all(&dir)?;
    let tmp = dir.join("selection.json.tmp");
    std::fs::write(&tmp, sel.to_json())?;
    std::fs::rename(&tmp, dir.join("selection.json"))
}

/// The lake's six faces at a time of day (JPEG, built into the launcher).
pub fn lake_faces(time: Time) -> [&'static [u8]; 6] {
    macro_rules! faces {
        ($t:literal) => {
            [
                include_bytes!(concat!("../../assets/panorama/lake/", $t, "/panorama_0.jpg")).as_slice(),
                include_bytes!(concat!("../../assets/panorama/lake/", $t, "/panorama_1.jpg")).as_slice(),
                include_bytes!(concat!("../../assets/panorama/lake/", $t, "/panorama_2.jpg")).as_slice(),
                include_bytes!(concat!("../../assets/panorama/lake/", $t, "/panorama_3.jpg")).as_slice(),
                include_bytes!(concat!("../../assets/panorama/lake/", $t, "/panorama_4.jpg")).as_slice(),
                include_bytes!(concat!("../../assets/panorama/lake/", $t, "/panorama_5.jpg")).as_slice(),
            ]
        };
    }
    match time {
        Time::Dawn => faces!("dawn"),
        Time::Dusk => faces!("dusk"),
        Time::Night => faces!("night"),
        Time::Day | Time::Auto => faces!("day"),
    }
}

/// Put the lake's pictures where the game looks for them (only files that are missing or differ).
pub fn export_for_game(game_dir: Option<&Path>) -> std::io::Result<usize> {
    let dir = shared_dir(game_dir).ok_or_else(|| std::io::Error::other("找不到 .minecraft"))?;
    let mut written = 0;
    for t in [Time::Dawn, Time::Day, Time::Dusk, Time::Night] {
        let td = dir.join("lake").join(t.key());
        std::fs::create_dir_all(&td)?;
        for (i, bytes) in lake_faces(t).iter().enumerate() {
            let f = td.join(format!("panorama_{i}.jpg"));
            let same = std::fs::metadata(&f).is_ok_and(|m| m.len() == bytes.len() as u64) && std::fs::read(&f).is_ok_and(|b| b == *bytes);
            if !same {
                let tmp = td.join(format!("panorama_{i}.jpg.tmp"));
                std::fs::write(&tmp, bytes)?;
                std::fs::rename(&tmp, &f)?;
                written += 1;
            }
        }
    }
    Ok(written)
}

/// The game's own panorama from the newest installed version (`versions\<id>\<id>.jar`, the six
/// `assets/minecraft/textures/gui/title/background/panorama_N.png`): None when no installed game has one.
pub fn vanilla_faces(game_dir: Option<&Path>) -> Option<[Vec<u8>; 6]> {
    let root = match game_dir {
        Some(d) => d.to_path_buf(),
        None => PathBuf::from(std::env::var_os("APPDATA")?).join(".minecraft"),
    };
    let mut jars: Vec<(std::time::SystemTime, PathBuf)> = std::fs::read_dir(root.join("versions"))
        .ok()?
        .filter_map(|e| e.ok())
        .filter_map(|e| {
            let id = e.file_name().to_string_lossy().to_string();
            let jar = e.path().join(format!("{id}.jar"));
            let modified = std::fs::metadata(&jar).ok()?.modified().ok()?;
            Some((modified, jar))
        })
        .collect();
    jars.sort_by_key(|j| std::cmp::Reverse(j.0));
    for (_, jar) in jars {
        if let Some(f) = read_panorama(&jar) {
            return Some(f);
        }
    }
    None
}

fn read_panorama(jar: &Path) -> Option<[Vec<u8>; 6]> {
    use std::io::Read;
    let file = std::fs::File::open(jar).ok()?;
    let mut zip = zip::ZipArchive::new(file).ok()?;
    let mut out: Vec<Vec<u8>> = Vec::with_capacity(6);
    for i in 0..6 {
        let mut e = zip.by_name(&format!("assets/minecraft/textures/gui/title/background/panorama_{i}.png")).ok()?;
        let mut b = Vec::with_capacity(e.size() as usize);
        e.read_to_end(&mut b).ok()?;
        out.push(b);
    }
    out.try_into().ok()
}

/// Whether an installed game has a panorama for the 原版 scene: unknown until `probe_vanilla` has looked.
static VANILLA: std::sync::OnceLock<bool> = std::sync::OnceLock::new();

pub fn vanilla_known() -> Option<bool> {
    VANILLA.get().copied()
}

/// Look (on a thread of its own: it opens game jars) whether the 原版 scene can be shown.
pub fn probe_vanilla(game_dir: Option<PathBuf>) {
    let _ = std::thread::Builder::new().name("backdrop probe".into()).spawn(move || {
        let _ = VANILLA.set(vanilla_faces(game_dir.as_deref()).is_some());
    });
}

/// Decode what a background choice shows: the lake at a time of day, or the game's own panorama (faces up to `max`
/// px). The 原版 scene without an installed game shows the lake by day.
pub fn decode(what: (Scene, Option<Time>), game_dir: Option<&Path>, max: u32) -> anyhow::Result<crate::render::PanoImage> {
    if what.0 == Scene::Vanilla {
        if let Some(f) = vanilla_faces(game_dir) {
            let refs: [&[u8]; 6] = std::array::from_fn(|i| f[i].as_slice());
            return crate::render::PanoImage::decode(refs, max);
        }
    }
    crate::render::PanoImage::decode(lake_faces(what.1.unwrap_or(Time::Day)), max)
}

/// The local hour (0–23).
pub fn local_hour() -> u32 {
    #[cfg(windows)]
    {
        // SAFETY: GetLocalTime only writes the SYSTEMTIME it is given.
        let st = unsafe { windows::Win32::System::SystemInformation::GetLocalTime() };
        st.wHour as u32
    }
    #[cfg(not(windows))]
    {
        12
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn auto_follows_the_hour() {
        assert_eq!(Time::Auto.resolve(6), Time::Dawn);
        assert_eq!(Time::Auto.resolve(12), Time::Day);
        assert_eq!(Time::Auto.resolve(18), Time::Dusk);
        assert_eq!(Time::Auto.resolve(23), Time::Night);
        assert_eq!(Time::Auto.resolve(3), Time::Night);
        assert_eq!(Time::Dusk.resolve(12), Time::Dusk);
    }

    #[test]
    fn selection_round_trips_and_survives_junk() {
        let s = Selection { scene: Scene::Vanilla, time: Time::Night };
        assert_eq!(Selection::from_json(&s.to_json()), s);
        assert_eq!(Selection::from_json("not json"), Selection::default());
        assert_eq!(Selection::from_json("{\"scene\":\"lake\",\"time\":\"bogus\"}"), Selection { scene: Scene::Lake, time: Time::Auto });
    }

    #[test]
    fn labels() {
        let s = Selection { scene: Scene::Lake, time: Time::Dusk };
        assert_eq!(s.label(9), "雪山湖 · 黃昏");
        assert_eq!(Selection { scene: Scene::Lake, time: Time::Auto }.label(9), "雪山湖 · 白天");
        assert_eq!(Selection { scene: Scene::Vanilla, time: Time::Dusk }.label(9), "Minecraft 原版");
    }

    #[test]
    fn lake_faces_are_jpegs() {
        for t in [Time::Dawn, Time::Day, Time::Dusk, Time::Night] {
            for f in lake_faces(t) {
                assert_eq!(&f[..2], &[0xFF, 0xD8]);
            }
        }
    }
}
