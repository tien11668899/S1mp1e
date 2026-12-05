//! Where everything lives.
//!
//! - The game folder (`Settings.game_dir`, default `%APPDATA%\.minecraft`) keeps the vanilla layout (versions,
//!   libraries, assets) shared with the official launcher, the Java runtimes under `s1mp1e-runtimes\`, and this
//!   launcher's own per-version instances under `s1mp1e\instances\<mc>\` (never the old launcher's `instances\`).
//! - The launcher's data (`%LOCALAPPDATA%\S1mp1e\launcher\`): settings, the encrypted account store, caches, logs,
//!   redacted copies and the verified glass jars.

use std::path::{Path, PathBuf};

#[derive(Clone, Debug)]
pub struct DataDir {
    pub root: PathBuf,
    /// The JVM's temp folder (`%LOCALAPPDATA%\S1mp1e\jvmtmp`): short, writable, never `C:\Temp`.
    pub jvmtmp: PathBuf,
}

impl DataDir {
    pub fn system() -> DataDir {
        let local = dirs::data_local_dir().unwrap_or_else(std::env::temp_dir);
        DataDir { root: local.join("S1mp1e").join("launcher"), jvmtmp: local.join("S1mp1e").join("jvmtmp") }
    }

    /// A data folder somewhere else (tests).
    #[cfg(test)]
    pub fn at(root: &Path) -> DataDir {
        DataDir { root: root.to_path_buf(), jvmtmp: root.join("jvmtmp") }
    }

    pub fn settings(&self) -> PathBuf {
        self.root.join("settings.json")
    }
    pub fn accounts(&self) -> PathBuf {
        self.root.join("accounts.dat")
    }
    pub fn cache(&self) -> PathBuf {
        self.root.join("cache")
    }
    pub fn logs(&self) -> PathBuf {
        self.root.join("logs")
    }
    pub fn redacted(&self) -> PathBuf {
        self.root.join("redacted")
    }
    pub fn glass(&self) -> PathBuf {
        self.root.join("glass")
    }
    pub fn import_marker(&self) -> PathBuf {
        self.root.join("imported-v1")
    }
    pub fn perf_state(&self) -> PathBuf {
        self.root.join("perf.json")
    }
}

/// The old launcher's config (read only, for the first-run import): `%APPDATA%\S1mp1e\config.json`.
pub fn old_config() -> Option<PathBuf> {
    dirs::config_dir().map(|d| d.join("S1mp1e").join("config.json"))
}

/// `%APPDATA%\.minecraft`.
pub fn default_game_dir() -> PathBuf {
    dirs::data_dir().unwrap_or_else(|| PathBuf::from(".")).join(".minecraft")
}

/// The game folder.
#[derive(Clone, Debug, PartialEq)]
pub struct Game {
    pub root: PathBuf,
}

impl Game {
    pub fn new(root: PathBuf) -> Game {
        Game { root }
    }
    pub fn versions(&self) -> PathBuf {
        self.root.join("versions")
    }
    pub fn version_dir(&self, id: &str) -> PathBuf {
        self.versions().join(id)
    }
    pub fn version_json(&self, id: &str) -> PathBuf {
        self.version_dir(id).join(format!("{id}.json"))
    }
    pub fn version_jar(&self, id: &str) -> PathBuf {
        self.version_dir(id).join(format!("{id}.jar"))
    }
    /// This launcher's "verified" marker of a version or loader profile (not the old launcher's `.s1mp1e-complete`).
    pub fn version_marker(&self, id: &str) -> PathBuf {
        self.version_dir(id).join(".s1mp1e-verified")
    }
    pub fn libraries(&self) -> PathBuf {
        self.root.join("libraries")
    }
    pub fn assets(&self) -> PathBuf {
        self.root.join("assets")
    }
    pub fn asset_index(&self, id: &str) -> PathBuf {
        self.assets().join("indexes").join(format!("{id}.json"))
    }
    pub fn asset_object(&self, hash: &str) -> PathBuf {
        self.assets().join("objects").join(hash.get(..2).unwrap_or("00")).join(hash)
    }
    pub fn log_config(&self, file_id: &str) -> PathBuf {
        self.assets().join("log_configs").join(file_id)
    }
    pub fn runtimes(&self) -> PathBuf {
        self.root.join("s1mp1e-runtimes")
    }
    pub fn runtime(&self, component: &str) -> PathBuf {
        self.runtimes().join(component)
    }
    /// This launcher's own folder inside the game folder.
    pub fn own(&self) -> PathBuf {
        self.root.join("s1mp1e")
    }
    pub fn instances(&self) -> PathBuf {
        self.own().join("instances")
    }
    pub fn instance(&self, mc: &str) -> PathBuf {
        self.instances().join(mc)
    }
    pub fn instance_mods(&self, mc: &str) -> PathBuf {
        self.instance(mc).join("mods")
    }
    /// Launcher bookkeeping inside an instance (lock, mod records, staging).
    pub fn instance_meta(&self, mc: &str) -> PathBuf {
        self.instance(mc).join(".s1mp1e")
    }
    /// The Ornithe 1.8.9 stack (Pylon, OSL, Argentum), verified against pinned sha1s.
    pub fn ornithe_stack(&self) -> PathBuf {
        self.own().join("ornithe-1.8.9")
    }
    /// The old launcher's mod folder for a version (read only: copied on first use, never moved or deleted).
    pub fn old_mods(&self, mc: &str) -> PathBuf {
        self.root.join("s1mp1e-mods").join(mc)
    }
    /// The old launcher's instance of a version (read only: a source for options.txt seeding).
    pub fn old_instances(&self) -> PathBuf {
        self.root.join("instances")
    }
    /// A developer's local glass build: trusted only with a `.jar.pin` next to it.
    pub fn pin_jar(&self, key: &str) -> PathBuf {
        self.root.join("s1mp1e-mods").join(format!("glass-{key}.jar"))
    }
}

/// `group:artifact:version[:classifier][@ext]` → `group/as/path/artifact/version/artifact-version[-classifier].ext`.
pub fn maven_path(coord: &str) -> Option<String> {
    let (coord, ext) = match coord.split_once('@') {
        Some((c, e)) => (c, e),
        None => (coord, "jar"),
    };
    let parts: Vec<&str> = coord.split(':').collect();
    if parts.len() < 3 || parts.iter().any(|p| p.is_empty() || p.contains("..") || p.contains('/') || p.contains('\\')) {
        return None;
    }
    let group = parts[0].replace('.', "/");
    let (artifact, version) = (parts[1], parts[2]);
    let classifier = parts.get(3).map(|c| format!("-{c}")).unwrap_or_default();
    Some(format!("{group}/{artifact}/{version}/{artifact}-{version}{classifier}.{ext}"))
}

/// Join a relative path from metadata (always `/`-separated) onto `base`, refusing anything that could leave it.
pub fn join_rel(base: &Path, rel: &str) -> Option<PathBuf> {
    let mut out = base.to_path_buf();
    for part in rel.split(['/', '\\']) {
        if part.is_empty() || part == "." {
            continue;
        }
        if part == ".." || part.contains(':') {
            return None;
        }
        out.push(part);
    }
    (out != base).then_some(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn maven_paths() {
        assert_eq!(maven_path("net.fabricmc:fabric-loader:0.20.1").unwrap(), "net/fabricmc/fabric-loader/0.20.1/fabric-loader-0.20.1.jar");
        assert_eq!(maven_path("org.lwjgl:lwjgl:3.4.3:natives-windows").unwrap(), "org/lwjgl/lwjgl/3.4.3/lwjgl-3.4.3-natives-windows.jar");
        assert_eq!(maven_path("a.b:c:1@zip").unwrap(), "a/b/c/1/c-1.zip");
        assert!(maven_path("a:b").is_none());
        assert!(maven_path("a:..:1").is_none());
    }

    #[test]
    fn relative_paths_cannot_escape() {
        let base = Path::new(r"C:\g\libraries");
        assert_eq!(join_rel(base, "a/b/c.jar").unwrap(), base.join("a").join("b").join("c.jar"));
        assert!(join_rel(base, "../x.jar").is_none());
        assert!(join_rel(base, "a/../../x").is_none());
        assert!(join_rel(base, "C:/x").is_none());
        assert!(join_rel(base, "").is_none());
    }
}
