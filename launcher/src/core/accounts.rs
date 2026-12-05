//! Accounts. Microsoft accounts keep their refresh token, Minecraft access token and its expiry ONLY in
//! `<data>\accounts.dat`, which is DPAPI-encrypted as a whole (names included). Offline accounts get the vanilla
//! offline UUID. Nothing here is ever written to settings.json, a log, an event or an error text.

use super::{dpapi, util, AccountInfo, AccountKind};
use serde::{Deserialize, Serialize};
use std::path::{Path, PathBuf};

const MAGIC: &[u8; 4] = b"S1MA";
const FORMAT: u8 = 1;
const ENTROPY: &[u8] = b"S1mp1e launcher accounts v1";

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq)]
pub enum Kind {
    Microsoft,
    Offline,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Stored {
    /// Minecraft profile UUID without dashes, or "offline:<name>"
    pub id: String,
    pub name: String,
    pub kind: Kind,
    /// UUID without dashes (the profile id, or the vanilla offline UUID)
    pub uuid: String,
    #[serde(default)]
    pub refresh_token: String,
    #[serde(default)]
    pub mc_token: String,
    /// unix seconds
    #[serde(default)]
    pub mc_expires_at: u64,
    /// the Azure client that issued the refresh token (a refresh must use the same one)
    #[serde(default)]
    pub client_id: String,
    #[serde(default)]
    pub needs_login: bool,
}

#[derive(Serialize, Deserialize, Default, Clone, Debug, PartialEq)]
struct File {
    #[serde(default)]
    active: Option<String>,
    #[serde(default)]
    accounts: Vec<Stored>,
}

pub struct Store {
    path: PathBuf,
    file: File,
    /// the file on disk could not be decrypted or parsed: keep a copy before the first save replaces it
    keep_broken: bool,
}

impl Store {
    /// Load the store. A broken file yields an empty store plus the reason (the file is left in place).
    pub fn load(path: &Path) -> (Store, Option<String>) {
        let mut store = Store { path: path.to_path_buf(), file: File::default(), keep_broken: false };
        let bytes = match util::read_retry(path) {
            Ok(b) => b,
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => return (store, None),
            Err(e) => {
                store.keep_broken = true;
                return (store, Some(format!("無法讀取帳號資料：{e}")));
            }
        };
        match decode(&bytes) {
            Ok(file) => {
                store.file = file;
                (store, None)
            }
            Err(e) => {
                store.keep_broken = true;
                (store, Some(format!("帳號資料無法解密或已損毀（{e}），請重新登入")))
            }
        }
    }

    pub fn save(&mut self) -> anyhow::Result<()> {
        if self.keep_broken && self.path.exists() {
            let copy = self.path.with_file_name(format!("accounts.dat.unreadable-{}", util::now_secs()));
            std::fs::copy(&self.path, copy)?;
        }
        let bytes = encode(&self.file)?;
        util::write_atomic(&self.path, &bytes)?;
        self.keep_broken = false;
        Ok(())
    }

    pub fn infos(&self) -> Vec<AccountInfo> {
        self.file
            .accounts
            .iter()
            .map(|a| AccountInfo {
                id: a.id.clone(),
                name: a.name.clone(),
                kind: match a.kind {
                    Kind::Microsoft => AccountKind::Microsoft,
                    Kind::Offline => AccountKind::Offline,
                },
                active: self.file.active.as_deref() == Some(a.id.as_str()),
                needs_login: a.needs_login,
            })
            .collect()
    }

    pub fn active(&self) -> Option<&Stored> {
        let id = self.file.active.as_deref()?;
        self.file.accounts.iter().find(|a| a.id == id)
    }

    pub fn get(&self, id: &str) -> Option<&Stored> {
        self.file.accounts.iter().find(|a| a.id == id)
    }

    pub fn is_empty(&self) -> bool {
        self.file.accounts.is_empty()
    }

    /// Add or update an account (in place, keeping the list order); `activate` makes it the active one.
    pub fn upsert(&mut self, acc: Stored, activate: bool) {
        let id = acc.id.clone();
        match self.file.accounts.iter().position(|a| a.id == acc.id) {
            Some(i) => self.file.accounts[i] = acc,
            None => self.file.accounts.push(acc),
        }
        if activate || self.file.active.is_none() {
            self.file.active = Some(id);
        }
    }

    /// Change one stored account (a refresh result, a needs-login flag).
    pub fn update(&mut self, id: &str, f: impl FnOnce(&mut Stored)) -> bool {
        match self.file.accounts.iter_mut().find(|a| a.id == id) {
            Some(a) => {
                f(a);
                true
            }
            None => false,
        }
    }

    /// Add (or switch to) an offline account.
    pub fn add_offline(&mut self, name: &str) -> Result<String, String> {
        if !valid_offline_name(name) {
            return Err("離線名稱只能使用英文字母、數字和底線，長度 3 到 16 個字".into());
        }
        let id = format!("offline:{name}");
        if self.get(&id).is_none() {
            self.upsert(offline_account(name), true);
        }
        self.file.active = Some(id.clone());
        Ok(id)
    }

    pub fn select(&mut self, id: &str) -> bool {
        if self.get(id).is_some() {
            self.file.active = Some(id.to_string());
            true
        } else {
            false
        }
    }

    /// Remove an account and its tokens; the first remaining one becomes active if it was.
    pub fn remove(&mut self, id: &str) -> bool {
        let before = self.file.accounts.len();
        self.file.accounts.retain(|a| a.id != id);
        if self.file.active.as_deref() == Some(id) {
            self.file.active = self.file.accounts.first().map(|a| a.id.clone());
        }
        self.file.accounts.len() != before
    }

    /// Every token held, for exact-match redaction.
    pub fn secrets(&self) -> Vec<String> {
        self.file.accounts.iter().flat_map(|a| [a.refresh_token.clone(), a.mc_token.clone()]).filter(|s| !s.is_empty()).collect()
    }
}

fn encode(file: &File) -> anyhow::Result<Vec<u8>> {
    let json = serde_json::to_vec(file)?;
    let blob = dpapi::protect(&json, ENTROPY)?;
    let mut out = Vec::with_capacity(blob.len() + 5);
    out.extend_from_slice(MAGIC);
    out.push(FORMAT);
    out.extend_from_slice(&blob);
    Ok(out)
}

fn decode(bytes: &[u8]) -> anyhow::Result<File> {
    if bytes.len() < 5 || &bytes[..4] != MAGIC || bytes[4] != FORMAT {
        anyhow::bail!("不是帳號資料檔");
    }
    let json = dpapi::unprotect(&bytes[5..], ENTROPY)?;
    Ok(serde_json::from_slice(&json)?)
}

pub fn offline_account(name: &str) -> Stored {
    Stored {
        id: format!("offline:{name}"),
        name: name.to_string(),
        kind: Kind::Offline,
        uuid: offline_uuid(name),
        refresh_token: String::new(),
        mc_token: String::new(),
        mc_expires_at: 0,
        client_id: String::new(),
        needs_login: false,
    }
}

/// `[A-Za-z0-9_]{3,16}`, what vanilla servers accept as a player name.
pub fn valid_offline_name(name: &str) -> bool {
    (3..=16).contains(&name.len()) && name.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_')
}

/// The vanilla offline UUID: md5("OfflinePlayer:<name>") with the version-3 and variant bits set (no dashes).
pub fn offline_uuid(name: &str) -> String {
    let mut h = md5(format!("OfflinePlayer:{name}").as_bytes());
    h[6] = (h[6] & 0x0f) | 0x30;
    h[8] = (h[8] & 0x3f) | 0x80;
    util::hex(&h)
}

/// MD5 (RFC 1321), only for the offline UUID.
fn md5(input: &[u8]) -> [u8; 16] {
    const S: [u32; 64] = [
        7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 4, 11, 16, 23, 4, 11, 16, 23, 4,
        11, 16, 23, 4, 11, 16, 23, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21,
    ];
    const K: [u32; 64] = [
        0xd76aa478, 0xe8c7b756, 0x242070db, 0xc1bdceee, 0xf57c0faf, 0x4787c62a, 0xa8304613, 0xfd469501, 0x698098d8, 0x8b44f7af, 0xffff5bb1, 0x895cd7be,
        0x6b901122, 0xfd987193, 0xa679438e, 0x49b40821, 0xf61e2562, 0xc040b340, 0x265e5a51, 0xe9b6c7aa, 0xd62f105d, 0x02441453, 0xd8a1e681, 0xe7d3fbc8,
        0x21e1cde6, 0xc33707d6, 0xf4d50d87, 0x455a14ed, 0xa9e3e905, 0xfcefa3f8, 0x676f02d9, 0x8d2a4c8a, 0xfffa3942, 0x8771f681, 0x6d9d6122, 0xfde5380c,
        0xa4beea44, 0x4bdecfa9, 0xf6bb4b60, 0xbebfbc70, 0x289b7ec6, 0xeaa127fa, 0xd4ef3085, 0x04881d05, 0xd9d4d039, 0xe6db99e5, 0x1fa27cf8, 0xc4ac5665,
        0xf4292244, 0x432aff97, 0xab9423a7, 0xfc93a039, 0x655b59c3, 0x8f0ccc92, 0xffeff47d, 0x85845dd1, 0x6fa87e4f, 0xfe2ce6e0, 0xa3014314, 0x4e0811a1,
        0xf7537e82, 0xbd3af235, 0x2ad7d2bb, 0xeb86d391,
    ];
    let k = K;
    let mut msg = input.to_vec();
    let bitlen = (input.len() as u64).wrapping_mul(8);
    msg.push(0x80);
    while msg.len() % 64 != 56 {
        msg.push(0);
    }
    msg.extend_from_slice(&bitlen.to_le_bytes());
    let (mut a0, mut b0, mut c0, mut d0) = (0x67452301u32, 0xefcdab89u32, 0x98badcfeu32, 0x10325476u32);
    for chunk in msg.chunks(64) {
        let m: Vec<u32> = (0..16).map(|i| u32::from_le_bytes([chunk[i * 4], chunk[i * 4 + 1], chunk[i * 4 + 2], chunk[i * 4 + 3]])).collect();
        let (mut a, mut b, mut c, mut d) = (a0, b0, c0, d0);
        for i in 0..64 {
            let (f, g) = match i {
                0..=15 => ((b & c) | (!b & d), i),
                16..=31 => ((d & b) | (!d & c), (5 * i + 1) % 16),
                32..=47 => (b ^ c ^ d, (3 * i + 5) % 16),
                _ => (c ^ (b | !d), (7 * i) % 16),
            };
            let f = f.wrapping_add(a).wrapping_add(k[i]).wrapping_add(m[g]);
            a = d;
            d = c;
            c = b;
            b = b.wrapping_add(f.rotate_left(S[i]));
        }
        a0 = a0.wrapping_add(a);
        b0 = b0.wrapping_add(b);
        c0 = c0.wrapping_add(c);
        d0 = d0.wrapping_add(d);
    }
    let mut out = [0u8; 16];
    out[0..4].copy_from_slice(&a0.to_le_bytes());
    out[4..8].copy_from_slice(&b0.to_le_bytes());
    out[8..12].copy_from_slice(&c0.to_le_bytes());
    out[12..16].copy_from_slice(&d0.to_le_bytes());
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn md5_vectors() {
        assert_eq!(util::hex(&md5(b"")), "d41d8cd98f00b204e9800998ecf8427e");
        assert_eq!(util::hex(&md5(b"abc")), "900150983cd24fb0d6963f7d28e17f72");
        assert_eq!(util::hex(&md5(b"The quick brown fox jumps over the lazy dog")), "9e107d9d372bb6826bd81d3542a419d6");
        // RFC 1321 test suite: more than one block
        assert_eq!(util::hex(&md5(b"12345678901234567890123456789012345678901234567890123456789012345678901234567890")), "57edf4a22be3c955ac49da2e2107b67a");
    }

    #[test]
    fn offline_uuid_matches_vanilla() {
        // reference values computed with .NET's MD5 and the same bit rules as the game
        assert_eq!(offline_uuid("Notch"), "b50ad385829d3141a2167e7d7539ba7f");
        assert_eq!(offline_uuid("Steve_123"), "77cae0ff71ba39bab80c74428607dfcc");
    }

    #[test]
    fn offline_names() {
        for ok in ["abc", "Steve", "Player_01", "ABCDEFGHIJKLMNOP"] {
            assert!(valid_offline_name(ok), "{ok}");
        }
        for bad in ["ab", "ABCDEFGHIJKLMNOPQ", "小明", "two words", "dash-name", "", "a.b"] {
            assert!(!valid_offline_name(bad), "{bad}");
        }
    }

    #[cfg(windows)]
    #[test]
    fn store_round_trip_is_encrypted() {
        let d = util::tmp_dir("accounts");
        let p = d.join("accounts.dat");
        let (mut s, err) = Store::load(&p);
        assert!(err.is_none() && s.is_empty());
        s.upsert(
            Stored {
                id: "069a79f444e94726a5befca90e38aaf5".into(),
                name: "Notch".into(),
                kind: Kind::Microsoft,
                uuid: "069a79f444e94726a5befca90e38aaf5".into(),
                refresh_token: "M.C5_BAY.refresh-token-secret".into(),
                mc_token: "eyJ-minecraft-token-secret".into(),
                mc_expires_at: 123,
                client_id: String::new(),
                needs_login: false,
            },
            true,
        );
        assert_eq!(s.add_offline("Steve").unwrap(), "offline:Steve");
        assert!(s.add_offline("x").is_err());
        s.save().unwrap();
        let raw = std::fs::read(&p).unwrap();
        for needle in [&b"refresh-token-secret"[..], b"minecraft-token-secret", b"Notch"] {
            assert!(!raw.windows(needle.len()).any(|w| w == needle), "plaintext on disk");
        }
        let (back, err) = Store::load(&p);
        assert!(err.is_none());
        assert_eq!(back.infos(), s.infos());
        assert_eq!(back.active().unwrap().id, "offline:Steve");
        assert_eq!(back.get("069a79f444e94726a5befca90e38aaf5").unwrap().refresh_token, "M.C5_BAY.refresh-token-secret");
        // removing the active account activates the first remaining one
        let mut back = back;
        assert!(back.remove("offline:Steve"));
        assert_eq!(back.active().unwrap().name, "Notch");
        // a damaged file is reported, kept, and copied aside on the next save
        std::fs::write(&p, b"S1MA\x01garbage").unwrap();
        let (mut broken, err) = Store::load(&p);
        assert!(err.is_some() && broken.is_empty());
        assert_eq!(std::fs::read(&p).unwrap(), b"S1MA\x01garbage");
        broken.save().unwrap();
        let copies = std::fs::read_dir(&d).unwrap().flatten().filter(|e| e.file_name().to_string_lossy().contains("unreadable")).count();
        assert_eq!(copies, 1);
        let _ = std::fs::remove_dir_all(&d);
    }
}
