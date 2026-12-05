//! The liquid-glass jars are code that runs inside the game, so one is used only when it is trusted:
//!
//! 1. a developer pin: `<game>\s1mp1e-mods\glass-<key>.jar` with `glass-<key>.jar.pin` next to it (a local build);
//! 2. a jar whose sha256 and size are listed in `glass-mods/manifest.json`, signed with Ed25519
//!    (`manifest.json.sig`, hex) by the key whose public half is compiled in from `launcher/keys/glass.pub`.
//!
//! Verified jars live in `<data>\glass\` (download to temp → size + sha256 → rename; the previous verified jar is kept
//! as `.prev` for rollback). A manifest with a lower `sequence` than one already accepted is refused (no replay of an
//! old signed manifest). No valid manifest and no pin: the last verified jar is kept; without one the game starts
//! without glass and the player is told. The manifest also signs the recommended sets (`modset-<mc>.json`).

use super::net::{self, Cancel};
use super::paths::Game;
use super::util::{self, Digest};
use anyhow::{anyhow, bail, Context, Result};
use ed25519_dalek::{Signature, Signer, SigningKey, VerifyingKey};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::path::{Path, PathBuf};

/// `GLASS_BASE_URL` of the old launcher (install.rs): owner tien11668899, repo S1mp1e, branch main.
pub const BASE_URL: &str = "https://raw.githubusercontent.com/tien11668899/S1mp1e/main/glass-mods/";
const PUBKEY_HEX: &str = include_str!("../../keys/glass.pub");
pub const FORMAT: u32 = 1;

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Eq)]
pub struct Entry {
    pub sha256: String,
    pub size: u64,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Eq)]
pub struct Manifest {
    pub format: u32,
    /// grows with every signing; an older manifest is never accepted after a newer one
    pub sequence: u64,
    #[serde(default)]
    pub jars: BTreeMap<String, Entry>,
    #[serde(default)]
    pub modsets: BTreeMap<String, Entry>,
}

pub fn parse_key_hex(hex: &str) -> Option<VerifyingKey> {
    let bytes: [u8; 32] = util::unhex(hex.trim())?.try_into().ok()?;
    VerifyingKey::from_bytes(&bytes).ok()
}

/// The compiled-in public key (None if `keys/glass.pub` is empty or invalid: then no manifest is ever accepted).
pub fn trusted_key() -> Option<VerifyingKey> {
    parse_key_hex(PUBKEY_HEX)
}

#[allow(dead_code)] // used by s1mp1e-sign
pub fn sign(manifest: &[u8], key: &SigningKey) -> String {
    util::hex(&key.sign(manifest).to_bytes())
}

/// Check the signature over the exact manifest bytes, then parse and validate it.
pub fn verify(manifest: &[u8], sig_hex: &str, key: &VerifyingKey) -> Result<Manifest> {
    let sig_bytes = util::unhex(sig_hex.trim()).ok_or_else(|| anyhow!("簽章格式錯誤"))?;
    let sig = Signature::from_slice(&sig_bytes).map_err(|_| anyhow!("簽章長度錯誤"))?;
    key.verify_strict(manifest, &sig).map_err(|_| anyhow!("簽章不符"))?;
    let m: Manifest = serde_json::from_slice(manifest).context("清單格式錯誤")?;
    if m.format != FORMAT {
        bail!("不支援的清單格式 {}", m.format);
    }
    for (name, e) in m.jars.iter().chain(m.modsets.iter()) {
        let ok_name =
            util::plain_file_name(name) && ((name.starts_with("glass-") && name.ends_with(".jar")) || (name.starts_with("modset-") && name.ends_with(".json")));
        if !ok_name || Digest::sha256(&e.sha256).is_none() || e.size == 0 {
            bail!("清單項目無效：{name}");
        }
    }
    Ok(m)
}

/// The manifest for every `glass-*.jar` and `modset-*.json` in `dir` (the signing tool).
#[allow(dead_code)] // used by s1mp1e-sign
pub fn build_manifest(dir: &Path, sequence: u64) -> Result<(Vec<u8>, Manifest)> {
    let mut m = Manifest { format: FORMAT, sequence, jars: BTreeMap::new(), modsets: BTreeMap::new() };
    for e in std::fs::read_dir(dir).with_context(|| format!("讀取 {}", dir.display()))?.flatten() {
        let name = e.file_name().to_string_lossy().into_owned();
        let target = if name.starts_with("glass-") && name.ends_with(".jar") {
            &mut m.jars
        } else if name.starts_with("modset-") && name.ends_with(".json") {
            &mut m.modsets
        } else {
            continue;
        };
        if !e.path().is_file() {
            continue;
        }
        let sha256 = util::hash_file(&e.path(), util::HashKind::Sha256)?;
        target.insert(name, Entry { sha256, size: e.metadata()?.len() });
    }
    if m.jars.is_empty() {
        bail!("{} 裡沒有 glass-*.jar", dir.display());
    }
    let mut bytes = serde_json::to_vec_pretty(&m)?;
    bytes.push(b'\n');
    Ok((bytes, m))
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Source {
    Pin,
    Verified,
}

#[derive(Clone, Debug)]
pub struct Trusted {
    pub key: String,
    pub path: PathBuf,
    pub source: Source,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
struct Record {
    sha256: String,
    size: u64,
    mtime: u64,
}

#[derive(Serialize, Deserialize, Default)]
struct State {
    #[serde(default)]
    last_sequence: u64,
    #[serde(default)]
    current: BTreeMap<String, Record>,
    #[serde(default)]
    prev: BTreeMap<String, Record>,
}

fn mtime_of(p: &Path) -> u64 {
    std::fs::metadata(p).and_then(|m| m.modified()).ok().and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok()).map(|d| d.as_secs()).unwrap_or(0)
}

fn record_of(p: &Path) -> Result<Record> {
    Ok(Record { sha256: util::hash_file(p, util::HashKind::Sha256)?, size: std::fs::metadata(p)?.len(), mtime: mtime_of(p) })
}

pub struct Store {
    dir: PathBuf,
    cache: PathBuf,
    key: Option<VerifyingKey>,
    base_url: String,
}

impl Store {
    pub fn new(data_glass: PathBuf, cache: PathBuf) -> Store {
        Store { dir: data_glass, cache, key: trusted_key(), base_url: BASE_URL.to_string() }
    }

    #[cfg(test)]
    fn with_key(data_glass: PathBuf, cache: PathBuf, key: VerifyingKey, base_url: &str) -> Store {
        Store { dir: data_glass, cache, key: Some(key), base_url: base_url.to_string() }
    }

    fn jar(&self, key: &str) -> PathBuf {
        self.dir.join(format!("glass-{key}.jar"))
    }
    fn prev_jar(&self, key: &str) -> PathBuf {
        self.dir.join(format!("glass-{key}.prev.jar"))
    }
    fn state_path(&self) -> PathBuf {
        self.dir.join("state.json")
    }
    fn load_state(&self) -> State {
        std::fs::read(self.state_path()).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default()
    }
    fn save_state(&self, s: &State) -> Result<()> {
        util::write_atomic(&self.state_path(), &serde_json::to_vec_pretty(s)?)?;
        Ok(())
    }

    /// Quick answer for the version list: a pin, or a verified jar whose size and time still match its record.
    pub fn trusted(&self, game: &Game, key: &str) -> Option<Trusted> {
        let pin = game.pin_jar(key);
        if pin.is_file() && pin.with_extension("jar.pin").exists() {
            return Some(Trusted { key: key.into(), path: pin, source: Source::Pin });
        }
        let st = self.load_state();
        let rec = st.current.get(key)?;
        let p = self.jar(key);
        let md = std::fs::metadata(&p).ok()?;
        (md.len() == rec.size && mtime_of(&p) == rec.mtime).then(|| Trusted { key: key.into(), path: p, source: Source::Verified })
    }

    /// The signed manifest: fetched and verified, or the cached copy (verified again). None when neither exists.
    pub async fn manifest(&self, cl: &reqwest::Client, cancel: &Cancel, log: &super::logs::Logger) -> Option<Manifest> {
        let key = self.key.as_ref()?;
        let fetched = async {
            let m = net::get_bytes(cl, &format!("{}manifest.json", self.base_url), cancel, 1 << 20).await?;
            let s = net::get_bytes(cl, &format!("{}manifest.json.sig", self.base_url), cancel, 4096).await?;
            Ok::<_, anyhow::Error>((m, s))
        };
        match fetched.await {
            Ok((m, s)) => match verify(&m, &String::from_utf8_lossy(&s), key) {
                Ok(man) => {
                    let mut st = self.load_state();
                    if man.sequence < st.last_sequence {
                        log.warn(&format!("glass manifest sequence {} is older than {}: refused", man.sequence, st.last_sequence));
                    } else {
                        let _ = util::write_atomic(&self.cache.join("glass-manifest.json"), &m);
                        let _ = util::write_atomic(&self.cache.join("glass-manifest.json.sig"), &s);
                        if man.sequence > st.last_sequence {
                            st.last_sequence = man.sequence;
                            let _ = self.save_state(&st);
                        }
                        return Some(man);
                    }
                }
                Err(e) => log.warn(&format!("glass manifest rejected: {e:#}")),
            },
            Err(e) => log.info(&format!("glass manifest not fetched: {e:#}")),
        }
        self.cached_manifest()
    }

    pub fn cached_manifest(&self) -> Option<Manifest> {
        let key = self.key.as_ref()?;
        let m = std::fs::read(self.cache.join("glass-manifest.json")).ok()?;
        let s = std::fs::read_to_string(self.cache.join("glass-manifest.json.sig")).ok()?;
        let man = verify(&m, &s, key).ok()?;
        (man.sequence >= self.load_state().last_sequence).then_some(man)
    }

    /// Make the jar for `key` trusted and current. Returns the trusted jar (None: there is none) and a note for the
    /// player when an update could not be applied.
    pub async fn ensure(
        &self,
        game: &Game,
        key: &str,
        manifest: Option<&Manifest>,
        cl: &reqwest::Client,
        cancel: &Cancel,
    ) -> (Option<Trusted>, Option<String>) {
        let pin = game.pin_jar(key);
        if pin.is_file() && pin.with_extension("jar.pin").exists() {
            return (Some(Trusted { key: key.into(), path: pin, source: Source::Pin }), None);
        }
        let want = manifest.and_then(|m| m.jars.get(&format!("glass-{key}.jar")));
        let mut note = None;
        if let Some(want) = want {
            match self.update(key, want, cl, cancel).await {
                Ok(()) => {}
                Err(e) if net::is_cancelled(&e) => return (None, None),
                Err(e) => note = Some(format!("液態玻璃 {key} 更新失敗，沿用上一個驗證過的版本（{e:#}）")),
            }
        }
        // the current jar, re-hashed against its record
        let st = self.load_state();
        let p = self.jar(key);
        let ok = st.current.get(key).is_some_and(|rec| {
            util::hash_file(&p, util::HashKind::Sha256).is_ok_and(|h| h == rec.sha256) && std::fs::metadata(&p).is_ok_and(|m| m.len() == rec.size)
        });
        if ok {
            (Some(Trusted { key: key.into(), path: p, source: Source::Verified }), note)
        } else {
            (None, note)
        }
    }

    async fn update(&self, key: &str, want: &Entry, cl: &reqwest::Client, cancel: &Cancel) -> Result<()> {
        let mut st = self.load_state();
        let cur = self.jar(key);
        let prev = self.prev_jar(key);
        let digest = Digest::sha256(&want.sha256).ok_or_else(|| anyhow::anyhow!("清單裡 {key} 的 sha256 格式不正確"))?;
        if st.current.get(key).is_some_and(|r| r.sha256 == want.sha256) && util::file_matches(&cur, &digest, Some(want.size)) {
            return Ok(());
        }
        std::fs::create_dir_all(&self.dir)?;
        // rollback without a download: the previous verified jar is the one wanted now
        if st.prev.get(key).is_some_and(|r| r.sha256 == want.sha256) && util::file_matches(&prev, &digest, Some(want.size)) {
            let tmp = util::temp_sibling(&cur, "swap");
            if cur.exists() {
                util::rename_retry(&cur, &tmp)?;
            }
            util::rename_retry(&prev, &cur)?;
            if tmp.exists() {
                util::rename_retry(&tmp, &prev)?;
            }
            let (a, b) = (st.prev.remove(key), st.current.remove(key));
            if let Some(a) = a {
                st.current.insert(key.into(), Record { mtime: mtime_of(&cur), ..a });
            }
            if let Some(b) = b {
                st.prev.insert(key.into(), Record { mtime: mtime_of(&prev), ..b });
            }
            return self.save_state(&st);
        }
        let staged = self.dir.join(format!("glass-{key}.jar.new"));
        let spec =
            net::FileSpec { url: format!("{}glass-{key}.jar", self.base_url), dest: staged.clone(), hash: Digest::sha256(&want.sha256), size: Some(want.size) };
        net::ensure_space(&self.dir, want.size)?;
        net::download(cl, &spec, cancel, &net::no_progress()).await?;
        if cur.exists() && st.current.contains_key(key) {
            util::rename_retry(&cur, &prev)?;
            if let Some(r) = st.current.remove(key) {
                st.prev.insert(key.into(), Record { mtime: mtime_of(&prev), ..r });
            }
        }
        util::rename_retry(&staged, &cur)?;
        st.current.insert(key.into(), record_of(&cur)?);
        self.save_state(&st)
    }

    /// The recommended set for `mc`, only when the signed manifest lists it (fetched and checked, or the copy cached
    /// when it was last verified).
    pub async fn modset(&self, mc: &str, manifest: Option<&Manifest>, cl: &reqwest::Client, cancel: &Cancel) -> Option<Vec<u8>> {
        let name = format!("modset-{mc}.json");
        let cached = self.cache.join(&name);
        let want = manifest.and_then(|m| m.modsets.get(&name));
        if let Some(want) = want {
            let d = Digest::sha256(&want.sha256)?;
            if util::file_matches(&cached, &d, Some(want.size)) {
                return std::fs::read(&cached).ok();
            }
            if let Ok(bytes) = net::get_verified(cl, &format!("{}{name}", self.base_url), &d, cancel, 4 << 20).await {
                let _ = util::write_atomic(&cached, &bytes);
                return Some(bytes);
            }
        }
        // offline, or the manifest no longer lists it: the copy verified earlier (written only after verification)
        let st = self.load_state();
        (st.last_sequence > 0).then(|| std::fs::read(&cached).ok()).flatten()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn key(seed: u8) -> SigningKey {
        SigningKey::from_bytes(&[seed; 32])
    }

    fn sample_dir() -> PathBuf {
        let d = util::tmp_dir("glass-sign");
        std::fs::write(d.join("glass-26.3.jar"), b"jar bytes 26.3").unwrap();
        std::fs::write(d.join("glass-1.8.9-ornithe.jar"), b"jar bytes 1.8.9").unwrap();
        std::fs::write(d.join("modset-26.3.json"), br#"{"format":1}"#).unwrap();
        std::fs::write(d.join("README.md"), b"ignored").unwrap();
        d
    }

    #[test]
    fn manifest_signature_good_tampered_and_wrong_key() {
        let d = sample_dir();
        let (bytes, m) = build_manifest(&d, 7).unwrap();
        assert_eq!(m.jars.len(), 2);
        assert_eq!(m.modsets.len(), 1);
        assert_eq!(m.jars["glass-26.3.jar"].size, 14);
        let k = key(1);
        let sig = sign(&bytes, &k);
        assert_eq!(sig.len(), 128);

        // good
        assert_eq!(verify(&bytes, &sig, &k.verifying_key()).unwrap(), m);
        // the hex public key round-trips the way keys/glass.pub stores it
        let pk = parse_key_hex(&util::hex(k.verifying_key().as_bytes())).unwrap();
        assert!(verify(&bytes, &format!("{sig}\n"), &pk).is_ok());
        // tampered: one byte of the manifest changed
        let mut bad = bytes.clone();
        let i = bad.iter().position(|b| *b == b'7').unwrap();
        bad[i] = b'8';
        assert!(verify(&bad, &sig, &k.verifying_key()).is_err());
        // tampered signature
        let mut bad_sig = sig.clone().into_bytes();
        bad_sig[10] = if bad_sig[10] == b'0' { b'1' } else { b'0' };
        assert!(verify(&bytes, &String::from_utf8(bad_sig).unwrap(), &k.verifying_key()).is_err());
        // wrong key
        assert!(verify(&bytes, &sig, &key(2).verifying_key()).is_err());
        // malformed
        assert!(verify(&bytes, "zz", &k.verifying_key()).is_err());
        assert!(parse_key_hex("").is_none() && parse_key_hex("abcd").is_none());

        // a correctly signed manifest with a bad entry is still refused
        let evil = br#"{"format":1,"sequence":9,"jars":{"..\\x.jar":{"sha256":"00","size":1}}}"#;
        assert!(verify(evil, &sign(evil, &k), &k.verifying_key()).is_err());
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn pins_and_records_decide_trust() {
        let d = util::tmp_dir("glass-store");
        let game = Game::new(d.join("game"));
        let k = key(3);
        let store = Store::with_key(d.join("data").join("glass"), d.join("data").join("cache"), k.verifying_key(), "https://invalid.invalid/");
        assert!(store.trusted(&game, "26.3").is_none());
        // a jar in the old store without a pin is NOT trusted
        std::fs::create_dir_all(game.root.join("s1mp1e-mods")).unwrap();
        std::fs::write(game.pin_jar("26.3"), b"dev build").unwrap();
        assert!(store.trusted(&game, "26.3").is_none());
        std::fs::write(game.pin_jar("26.3").with_extension("jar.pin"), b"").unwrap();
        assert_eq!(store.trusted(&game, "26.3").unwrap().source, Source::Pin);

        // a verified jar with a record; a changed file loses its trust
        std::fs::create_dir_all(&store.dir).unwrap();
        std::fs::write(store.jar("1.21.1"), b"verified jar").unwrap();
        let mut st = State::default();
        st.current.insert("1.21.1".into(), record_of(&store.jar("1.21.1")).unwrap());
        st.last_sequence = 5;
        store.save_state(&st).unwrap();
        assert_eq!(store.trusted(&game, "1.21.1").unwrap().source, Source::Verified);
        std::fs::write(store.jar("1.21.1"), b"tampered jar!").unwrap();
        assert!(store.trusted(&game, "1.21.1").is_none());

        // cached manifests are verified again, and an older sequence is refused
        std::fs::create_dir_all(d.join("data").join("cache")).unwrap();
        let m =
            br#"{"format":1,"sequence":4,"jars":{"glass-26.3.jar":{"sha256":"0000000000000000000000000000000000000000000000000000000000000000","size":1}}}"#;
        std::fs::write(store.cache.join("glass-manifest.json"), m).unwrap();
        std::fs::write(store.cache.join("glass-manifest.json.sig"), sign(m, &k)).unwrap();
        assert!(store.cached_manifest().is_none(), "sequence 4 < accepted 5");
        let m6 =
            br#"{"format":1,"sequence":6,"jars":{"glass-26.3.jar":{"sha256":"0000000000000000000000000000000000000000000000000000000000000000","size":1}}}"#;
        std::fs::write(store.cache.join("glass-manifest.json"), m6).unwrap();
        assert!(store.cached_manifest().is_none(), "the old signature does not cover the new bytes");
        std::fs::write(store.cache.join("glass-manifest.json.sig"), sign(m6, &k)).unwrap();
        assert_eq!(store.cached_manifest().unwrap().sequence, 6);
        let _ = std::fs::remove_dir_all(&d);
    }
}

#[cfg(test)]
mod repo_tests {
    use super::*;

    /// The committed glass-mods/manifest.json verifies with the compiled-in key (re-sign after changing a jar).
    #[test]
    fn repository_manifest_verifies_with_the_compiled_key() {
        let dir = Path::new(concat!(env!("CARGO_MANIFEST_DIR"), "/../glass-mods"));
        let (Ok(m), Ok(s)) = (std::fs::read(dir.join("manifest.json")), std::fs::read_to_string(dir.join("manifest.json.sig"))) else {
            return; // not signed yet
        };
        let key = trusted_key().expect("launcher/keys/glass.pub holds a valid key");
        let man = verify(&m, &s, &key).expect("glass-mods/manifest.json is signed by the key in keys/glass.pub");
        assert!(man.jars.contains_key("glass-26.3.jar"));
    }
}
