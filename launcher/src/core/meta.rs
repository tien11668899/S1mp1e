//! Serde models for Mojang piston-meta (version manifest, version JSON, asset index, Java runtimes), Fabric meta and
//! Modrinth, plus the rule evaluation for Windows x64. Only the fields the core uses are modelled; unknown fields
//! are ignored so the 1.8.9 → 26.x schema drift stays tolerated.

use serde::Deserialize;
use std::collections::BTreeMap;

pub const VERSION_MANIFEST: &str = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";
pub const JAVA_RUNTIME_ALL: &str = "https://piston-meta.mojang.com/v1/products/java-runtime/2ec0cc96c44e5a76b9c8b7c39df7210883d12871/all.json";
pub const ASSET_BASE: &str = "https://resources.download.minecraft.net";
pub const MOJANG_LIBRARIES: &str = "https://libraries.minecraft.net/";

#[derive(Deserialize, Clone, Debug)]
pub struct VersionManifest {
    pub versions: Vec<ManifestVersion>,
}

#[derive(Deserialize, Clone, Debug)]
pub struct ManifestVersion {
    pub id: String,
    pub url: String,
    pub sha1: Option<String>,
}

#[derive(Deserialize, Clone, Debug, Default)]
pub struct VersionJson {
    pub id: String,
    #[serde(rename = "inheritsFrom")]
    pub inherits_from: Option<String>,
    #[serde(rename = "mainClass")]
    pub main_class: Option<String>,
    #[serde(default)]
    pub libraries: Vec<Library>,
    pub downloads: Option<VersionDownloads>,
    #[serde(rename = "assetIndex")]
    pub asset_index: Option<AssetIndexRef>,
    pub assets: Option<String>,
    #[serde(rename = "javaVersion")]
    pub java_version: Option<JavaVersion>,
    pub arguments: Option<Arguments>,
    #[serde(rename = "minecraftArguments")]
    pub minecraft_arguments: Option<String>,
    pub logging: Option<Logging>,
    #[serde(rename = "type")]
    pub kind: Option<String>,
    /// S1mp1e's own: library name prefixes dropped from the whole chain (Ornithe 1.8.9 drops LWJGL 2).
    #[serde(default, rename = "s1mp1eExclude")]
    pub s1mp1e_exclude: Vec<String>,
}

#[derive(Deserialize, Clone, Debug, Default)]
pub struct VersionDownloads {
    pub client: Option<Artifact>,
}

#[derive(Deserialize, Clone, Debug)]
pub struct AssetIndexRef {
    pub id: String,
    pub url: String,
    pub sha1: Option<String>,
    pub size: Option<u64>,
}

#[derive(Deserialize, Clone, Debug, PartialEq)]
pub struct JavaVersion {
    pub component: String,
    #[serde(rename = "majorVersion")]
    pub major_version: u32,
}

#[derive(Deserialize, Clone, Debug, Default)]
pub struct Logging {
    pub client: Option<LoggingClient>,
}

#[derive(Deserialize, Clone, Debug)]
pub struct LoggingClient {
    pub argument: Option<String>,
    pub file: Option<LogFile>,
}

#[derive(Deserialize, Clone, Debug)]
pub struct LogFile {
    pub id: String,
    pub sha1: Option<String>,
    pub size: Option<u64>,
    pub url: String,
}

#[derive(Deserialize, Clone, Debug, Default)]
pub struct Arguments {
    #[serde(default)]
    pub jvm: Vec<ArgEntry>,
    #[serde(default)]
    pub game: Vec<ArgEntry>,
}

#[derive(Deserialize, Clone, Debug)]
#[serde(untagged)]
pub enum ArgEntry {
    Plain(String),
    Conditional { rules: Vec<Rule>, value: StringOrList },
}

#[derive(Deserialize, Clone, Debug)]
#[serde(untagged)]
pub enum StringOrList {
    One(String),
    Many(Vec<String>),
}

#[derive(Deserialize, Clone, Debug, Default)]
pub struct Library {
    pub name: String,
    pub downloads: Option<LibraryDownloads>,
    /// maven base URL (Fabric / Ornithe / legacy entries without a downloads block)
    pub url: Option<String>,
    pub sha1: Option<String>,
    pub sha256: Option<String>,
    pub size: Option<u64>,
    #[serde(default)]
    pub rules: Vec<Rule>,
    /// legacy natives: os → classifier (may contain `${arch}`)
    pub natives: Option<BTreeMap<String, String>>,
    pub extract: Option<Extract>,
    /// legacy Forge profiles mark server-only libraries with `clientreq: false`
    pub clientreq: Option<bool>,
}

#[derive(Deserialize, Clone, Debug, Default)]
pub struct Extract {
    #[serde(default)]
    pub exclude: Vec<String>,
}

#[derive(Deserialize, Clone, Debug, Default)]
pub struct LibraryDownloads {
    pub artifact: Option<Artifact>,
    pub classifiers: Option<BTreeMap<String, Artifact>>,
}

#[derive(Deserialize, Clone, Debug, Default)]
pub struct Artifact {
    pub path: Option<String>,
    /// empty for files that come out of an installer (Forge's universal jar)
    #[serde(default)]
    pub url: String,
    pub sha1: Option<String>,
    pub size: Option<u64>,
}

#[derive(Deserialize, Clone, Debug)]
pub struct Rule {
    pub action: String,
    pub os: Option<OsRule>,
    pub features: Option<serde_json::Map<String, serde_json::Value>>,
}

#[derive(Deserialize, Clone, Debug)]
pub struct OsRule {
    pub name: Option<String>,
    pub arch: Option<String>,
    pub version: Option<String>,
}

/// The machine rules are evaluated for.
#[derive(Clone, Debug)]
pub struct Env {
    /// "windows"
    pub os_name: &'static str,
    /// e.g. "10.0"
    pub os_version: String,
    /// a 64-bit x86 machine (S1mp1e only runs there)
    pub x64: bool,
}

impl Env {
    pub fn windows_x64() -> Env {
        Env { os_name: "windows", os_version: "10.0".into(), x64: true }
    }
}

impl Rule {
    fn matches(&self, env: &Env) -> bool {
        // features: every feature we do not implement is false, and we implement none of them (demo user, custom
        // resolution, quick play) — a rule matches only if each feature it names is wanted false
        if let Some(f) = &self.features {
            if f.values().any(|v| v.as_bool() != Some(false)) {
                return false;
            }
        }
        if let Some(os) = &self.os {
            if let Some(n) = &os.name {
                if n != env.os_name {
                    return false;
                }
            }
            if let Some(a) = &os.arch {
                let ok = match a.to_ascii_lowercase().as_str() {
                    "x86" | "i386" | "i686" => !env.x64, // a 32-bit rule only matches a 32-bit system
                    "x64" | "x86_64" | "amd64" => env.x64,
                    _ => false, // arm64 and friends
                };
                if !ok {
                    return false;
                }
            }
            if let Some(v) = &os.version {
                if !simple_regex_prefix(v, &env.os_version) {
                    return false;
                }
            }
        }
        true
    }
}

/// The OS version rules Mojang uses are anchored prefixes like `^10\.`; anything fancier does not match.
fn simple_regex_prefix(pattern: &str, value: &str) -> bool {
    let Some(p) = pattern.strip_prefix('^') else { return false };
    let lit = p.replace("\\.", ".");
    if lit.chars().any(|c| "\\[]()*+?{}|$".contains(c)) {
        return false;
    }
    value.starts_with(&lit)
}

/// Mojang's rule semantics: no rules = allowed; otherwise the last matching rule decides, default disallow.
pub fn rules_allow(rules: &[Rule], env: &Env) -> bool {
    if rules.is_empty() {
        return true;
    }
    let mut allowed = false;
    for r in rules {
        if r.matches(env) {
            allowed = r.action == "allow";
        }
    }
    allowed
}

// ------------------------------------------------------------------------------------------------- asset index

#[derive(Deserialize, Clone, Debug)]
pub struct AssetIndex {
    pub objects: BTreeMap<String, AssetObject>,
}

#[derive(Deserialize, Clone, Debug)]
pub struct AssetObject {
    pub hash: String,
    pub size: u64,
}

// ---------------------------------------------------------------------------------------------- Java runtimes

/// platform ("windows-x64") → component → builds
pub type JavaRuntimeAll = BTreeMap<String, BTreeMap<String, Vec<JavaRuntimeEntry>>>;

#[derive(Deserialize, Clone, Debug)]
pub struct JavaRuntimeEntry {
    pub manifest: ManifestRef,
    pub version: Option<JavaRuntimeVersion>,
}

#[derive(Deserialize, Clone, Debug)]
pub struct JavaRuntimeVersion {
    pub name: Option<String>,
}

#[derive(Deserialize, Clone, Debug)]
pub struct ManifestRef {
    pub url: String,
    pub sha1: Option<String>,
}

#[derive(Deserialize, Clone, Debug)]
pub struct JavaRuntimeManifest {
    pub files: BTreeMap<String, JavaRuntimeFile>,
}

#[derive(Deserialize, Clone, Debug)]
pub struct JavaRuntimeFile {
    #[serde(rename = "type")]
    pub kind: String,
    pub downloads: Option<JavaFileDownloads>,
}

#[derive(Deserialize, Clone, Debug)]
pub struct JavaFileDownloads {
    pub raw: Option<Artifact>,
}

// --------------------------------------------------------------------------------------------------- Fabric meta

#[derive(Deserialize, Clone, Debug)]
pub struct FabricLoaderEntry {
    pub loader: FabricLoaderVersion,
}

#[derive(Deserialize, Clone, Debug)]
pub struct FabricLoaderVersion {
    pub version: String,
    #[serde(default)]
    pub stable: bool,
}

// ------------------------------------------------------------------------------------------------------ Modrinth

#[derive(Deserialize, Clone, Debug)]
pub struct MrVersion {
    #[serde(default)]
    pub version_type: String,
    #[serde(default)]
    pub files: Vec<MrFile>,
}

#[derive(Deserialize, Clone, Debug)]
pub struct MrFile {
    pub url: String,
    pub filename: String,
    #[serde(default)]
    pub primary: bool,
    #[serde(default)]
    pub size: u64,
    #[serde(default)]
    pub hashes: BTreeMap<String, String>,
}

#[cfg(test)]
mod tests {
    use super::*;

    fn rules(json: &str) -> Vec<Rule> {
        serde_json::from_str(json).unwrap()
    }

    #[test]
    fn rule_evaluation_for_windows_x64() {
        let env = Env::windows_x64();
        assert!(rules_allow(&[], &env));
        assert!(rules_allow(&rules(r#"[{"action":"allow","os":{"name":"windows"}}]"#), &env));
        assert!(!rules_allow(&rules(r#"[{"action":"allow","os":{"name":"osx"}}]"#), &env));
        // allow everywhere except osx
        assert!(rules_allow(&rules(r#"[{"action":"allow"},{"action":"disallow","os":{"name":"osx"}}]"#), &env));
        // x86 rules only match 32-bit systems (26.3 lists -Xss1M etc. for x86)
        assert!(!rules_allow(&rules(r#"[{"action":"allow","os":{"arch":"x86"}}]"#), &env));
        assert!(!rules_allow(&rules(r#"[{"action":"allow","os":{"name":"windows","arch":"arm64"}}]"#), &env));
        // Windows 10 version rule (1.13 – 1.18 add -Dos.name=Windows 10 with it)
        assert!(rules_allow(&rules(r#"[{"action":"allow","os":{"name":"windows","version":"^10\\."}}]"#), &env));
        assert!(!rules_allow(&rules(r#"[{"action":"allow","os":{"name":"windows","version":"^6\\."}}]"#), &env));
        // features: none of them is enabled
        assert!(!rules_allow(&rules(r#"[{"action":"allow","features":{"is_demo_user":true}}]"#), &env));
        assert!(!rules_allow(&rules(r#"[{"action":"allow","features":{"has_custom_resolution":true}}]"#), &env));
        assert!(rules_allow(&rules(r#"[{"action":"allow","features":{"is_demo_user":false}}]"#), &env));
    }

    #[test]
    fn version_json_shapes_parse() {
        let v: VersionJson = serde_json::from_str(
            r#"{"id":"x","logging":{},"libraries":[{"name":"a:b:1","downloads":{"artifact":{"path":"a/b.jar","url":"","sha1":"00","size":1}}}],
                "arguments":{"jvm":["-a",{"rules":[{"action":"allow","os":{"name":"windows"}}],"value":["-b","-c"]}],"game":[]}}"#,
        )
        .unwrap();
        assert!(v.logging.unwrap().client.is_none());
        assert_eq!(v.libraries[0].downloads.as_ref().unwrap().artifact.as_ref().unwrap().url, "");
        assert_eq!(v.arguments.unwrap().jvm.len(), 2);
    }
}
