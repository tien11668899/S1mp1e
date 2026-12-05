//! `s1mp1e-sign`: the developer's tool for the signed glass manifest.
//!
//!   s1mp1e-sign keygen [--force]        new Ed25519 key, stored DPAPI-encrypted in %USERPROFILE%\.s1mp1e\glass-signing.key;
//!                                       prints the public key (hex) for launcher\keys\glass.pub
//!   s1mp1e-sign pubkey                  prints the public key of the stored key
//!   s1mp1e-sign manifest <glass-mods>   writes manifest.json (sha256 + size of every glass-*.jar and modset-*.json) and
//!                                       manifest.json.sig (hex Ed25519 signature over the exact manifest bytes)
//!   s1mp1e-sign verify <glass-mods>     checks the folder against its manifest (signature, every file, nothing left out)
//!   s1mp1e-sign update <installer> <version>
//!                                       writes <installer>.sig: the launcher's updater runs an installer only with it
//!                                       (signature over its SHA-256 and version, core::update::signed_message)
//!
//! The private key is never printed and never leaves the DPAPI-encrypted file.

#![allow(clippy::print_stdout, clippy::print_stderr, reason = "a command-line tool: printing is how it answers")]

#[path = "../core/mod.rs"]
#[allow(dead_code)]
mod core;

use crate::core::{dpapi, glass, util};
use anyhow::{anyhow, bail, Context, Result};
use ed25519_dalek::SigningKey;
use std::path::{Path, PathBuf};

const KEY_MAGIC: &[u8; 4] = b"S1GK";
const KEY_ENTROPY: &[u8] = b"S1mp1e glass signing key v1";

fn key_path() -> Result<PathBuf> {
    let home = dirs::home_dir().ok_or_else(|| anyhow!("no home folder"))?;
    Ok(home.join(".s1mp1e").join("glass-signing.key"))
}

#[cfg(windows)]
fn random_seed() -> Result<[u8; 32]> {
    use windows::Win32::Security::Cryptography::{BCryptGenRandom, BCRYPT_ALG_HANDLE, BCRYPT_USE_SYSTEM_PREFERRED_RNG};
    let mut seed = [0u8; 32];
    // SAFETY: fills the local buffer from the system RNG.
    let st = unsafe { BCryptGenRandom(BCRYPT_ALG_HANDLE::default(), &mut seed, BCRYPT_USE_SYSTEM_PREFERRED_RNG) };
    if st.0 < 0 {
        bail!("BCryptGenRandom failed ({:#x})", st.0);
    }
    if seed.iter().all(|b| *b == 0) {
        bail!("the system RNG returned zeros");
    }
    Ok(seed)
}

#[cfg(not(windows))]
fn random_seed() -> Result<[u8; 32]> {
    bail!("keygen needs Windows")
}

fn load_key() -> Result<SigningKey> {
    let path = key_path()?;
    let bytes = std::fs::read(&path).with_context(|| format!("no signing key at {} (run `s1mp1e-sign keygen`)", path.display()))?;
    if bytes.len() < 5 || &bytes[..4] != KEY_MAGIC {
        bail!("{} is not a signing key file", path.display());
    }
    let mut seed = dpapi::unprotect(&bytes[4..], KEY_ENTROPY).context("cannot decrypt the signing key (another Windows user?)")?;
    let arr: [u8; 32] = seed.as_slice().try_into().map_err(|_| anyhow!("damaged signing key"))?;
    seed.iter_mut().for_each(|b| *b = 0);
    Ok(SigningKey::from_bytes(&arr))
}

fn keygen(force: bool) -> Result<()> {
    let path = key_path()?;
    if path.exists() && !force {
        bail!("{} already exists; `keygen --force` replaces it (every manifest signed with the old key stops verifying)", path.display());
    }
    let mut seed = random_seed()?;
    let key = SigningKey::from_bytes(&seed);
    let blob = dpapi::protect(&seed, KEY_ENTROPY)?;
    seed.iter_mut().for_each(|b| *b = 0);
    let mut out = KEY_MAGIC.to_vec();
    out.extend_from_slice(&blob);
    util::write_atomic(&path, &out)?;
    eprintln!("private key stored DPAPI-encrypted in {}", path.display());
    eprintln!("public key (put it in launcher\\keys\\glass.pub):");
    println!("{}", util::hex(key.verifying_key().as_bytes()));
    Ok(())
}

fn manifest(dir: &Path) -> Result<()> {
    let key = load_key()?;
    let public = key.verifying_key();
    match glass::trusted_key() {
        Some(k) if k == public => {}
        Some(_) => eprintln!("warning: launcher\\keys\\glass.pub is a different key; launchers built from it will reject this manifest"),
        None => eprintln!("warning: launcher\\keys\\glass.pub is empty or invalid in this build"),
    }
    // the sequence only grows: never below an existing manifest's
    let previous = std::fs::read(dir.join("manifest.json"))
        .ok()
        .and_then(|b| serde_json::from_slice::<serde_json::Value>(&b).ok())
        .and_then(|v| v["sequence"].as_u64())
        .unwrap_or(0);
    let sequence = util::now_secs().max(previous + 1);
    let (bytes, m) = glass::build_manifest(dir, sequence)?;
    let sig = glass::sign(&bytes, &key);
    glass::verify(&bytes, &sig, &public).context("self-check of the new signature failed")?;
    util::write_atomic(&dir.join("manifest.json"), &bytes)?;
    util::write_atomic(&dir.join("manifest.json.sig"), format!("{sig}\n").as_bytes())?;
    println!(
        "manifest.json: {} glass jars, {} recommended sets, sequence {}; signed with {}",
        m.jars.len(),
        m.modsets.len(),
        m.sequence,
        util::hex(public.as_bytes())
    );
    Ok(())
}

/// The folder matches its manifest: signed by the key this build trusts, every listed jar / recommended set present
/// with that SHA-256 and size, and none left out of it.
fn verify_dir(dir: &Path) -> Result<()> {
    let key = glass::trusted_key().ok_or_else(|| anyhow!("launcher\\keys\\glass.pub is empty or invalid in this build"))?;
    let bytes = std::fs::read(dir.join("manifest.json")).context("no manifest.json")?;
    let sig = std::fs::read_to_string(dir.join("manifest.json.sig")).context("no manifest.json.sig")?;
    let m = glass::verify(&bytes, &sig, &key)?;
    let mut bad = Vec::new();
    for (name, e) in m.jars.iter().chain(m.modsets.iter()) {
        let p = dir.join(name);
        match (util::hash_file(&p, util::HashKind::Sha256), std::fs::metadata(&p).map(|m| m.len())) {
            (Ok(h), Ok(size)) if h == e.sha256 && size == e.size => {}
            (Ok(_), Ok(_)) => bad.push(format!("{name}: not the file the manifest lists (sign again)")),
            _ => bad.push(format!("{name}: missing")),
        }
    }
    for entry in std::fs::read_dir(dir)?.flatten() {
        let n = entry.file_name().to_string_lossy().into_owned();
        let kept = (n.starts_with("glass-") && n.ends_with(".jar")) || (n.starts_with("modset-") && n.ends_with(".json"));
        if kept && !m.jars.contains_key(&n) && !m.modsets.contains_key(&n) {
            bad.push(format!("{n}: not in the manifest (sign again)"));
        }
    }
    if !bad.is_empty() {
        bail!("{} does not match its manifest:\n  {}", dir.display(), bad.join("\n  "));
    }
    println!("manifest.json: sequence {}, {} glass jars and {} recommended sets match; signature valid", m.sequence, m.jars.len(), m.modsets.len());
    Ok(())
}

fn update(installer: &Path, version: &str) -> Result<()> {
    use ed25519_dalek::Signer;
    let key = load_key()?;
    let sha = util::hash_file(installer, util::HashKind::Sha256).with_context(|| format!("cannot read {}", installer.display()))?;
    let sig = util::hex(&key.sign(&core::update::signed_message(&sha, version)).to_bytes());
    core::update::verify_signature(&sha, version, &sig, &key.verifying_key()).context("self-check of the new signature failed")?;
    let mut out = installer.as_os_str().to_owned();
    out.push(".sig");
    let out = PathBuf::from(out);
    util::write_atomic(&out, format!("{sig}\n").as_bytes())?;
    println!("{}: release {version}, sha256 {sha}", out.display());
    Ok(())
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let r = match args.get(1).map(String::as_str) {
        Some("keygen") => keygen(args.iter().any(|a| a == "--force")),
        Some("pubkey") => load_key().map(|k| println!("{}", util::hex(k.verifying_key().as_bytes()))),
        Some("manifest") => match args.get(2) {
            Some(d) => manifest(Path::new(d)),
            None => Err(anyhow!("usage: s1mp1e-sign manifest <glass-mods folder>")),
        },
        Some("verify") => match args.get(2) {
            Some(d) => verify_dir(Path::new(d)),
            None => Err(anyhow!("usage: s1mp1e-sign verify <glass-mods folder>")),
        },
        Some("update") => match (args.get(2), args.get(3)) {
            (Some(f), Some(v)) => update(Path::new(f), v),
            _ => Err(anyhow!("usage: s1mp1e-sign update <installer.exe> <version>")),
        },
        _ => Err(anyhow!(
            "usage: s1mp1e-sign keygen [--force] | pubkey | manifest <glass-mods folder> | verify <glass-mods folder> | update <installer.exe> <version>"
        )),
    };
    if let Err(e) = r {
        eprintln!("error: {e:#}");
        std::process::exit(1);
    }
}
