//! The player's servers: every `servers.dat` (the shared one, this launcher's instances, the old launcher's
//! instances) merged by address, and the Server List Ping (1.7+): a TCP handshake to the address — or to the target
//! of its `_minecraft._tcp` SRV record when it names no port — then the status (players, MOTD, version, icon) and the
//! round trip of a ping. Nothing here writes; joining goes through the launch (`launch::join_args`).

use super::nbt::{self, Tag};
use anyhow::{anyhow, bail, Result};
use base64::Engine as _;
use std::path::Path;
use std::time::{Duration, Instant};
use tokio::io::{AsyncReadExt, AsyncWriteExt};

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Server {
    pub name: String,
    /// as the player typed it ("host", "host:port")
    pub addr: String,
    /// the icon servers.dat keeps (PNG)
    pub icon: Option<Vec<u8>>,
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Status {
    pub online: u32,
    pub max: u32,
    /// the MOTD as plain text (formatting codes removed)
    pub motd: String,
    /// the server's version name ("Paper 1.21.1")
    pub version: String,
    pub latency_ms: u32,
    /// the server's own icon (PNG)
    pub favicon: Option<Vec<u8>>,
}

/// Every server in the `servers.dat` files under `game_root`, first seen first, one per address.
pub fn list(game_root: &Path) -> Vec<Server> {
    let mut files = vec![game_root.join("servers.dat")];
    for dir in [game_root.join("s1mp1e").join("instances"), game_root.join("instances")] {
        if let Ok(rd) = std::fs::read_dir(&dir) {
            let mut v: Vec<_> = rd.flatten().map(|e| e.path().join("servers.dat")).filter(|p| p.is_file()).collect();
            v.sort();
            files.extend(v);
        }
    }
    let mut out: Vec<Server> = Vec::new();
    for f in files {
        let Ok(bytes) = std::fs::read(&f) else { continue };
        if bytes.len() > 16 << 20 {
            continue;
        }
        for s in parse(&bytes) {
            let key = s.addr.trim().to_ascii_lowercase();
            if !key.is_empty() && !out.iter().any(|o| o.addr.trim().to_ascii_lowercase() == key) {
                out.push(s);
            }
        }
    }
    out
}

pub fn parse(bytes: &[u8]) -> Vec<Server> {
    let Some(root) = nbt::parse(bytes) else { return Vec::new() };
    let Some(list) = root.get("servers").and_then(Tag::list) else { return Vec::new() };
    list.iter()
        .filter_map(|s| {
            let addr = s.get("ip").and_then(Tag::str)?.trim().to_string();
            if addr.is_empty() {
                return None;
            }
            let name = s.get("name").and_then(Tag::str).map(str::trim).filter(|n| !n.is_empty()).unwrap_or(&addr).to_string();
            let icon = s.get("icon").and_then(Tag::str).and_then(|b| base64::engine::general_purpose::STANDARD.decode(b.trim()).ok());
            Some(Server { name, addr, icon })
        })
        .collect()
}

/// "host", "host:port", "[v6]" or "[v6]:port" → (host, Some(port) when given).
pub fn split_addr(addr: &str) -> Option<(String, Option<u16>)> {
    let a = addr.trim();
    if a.is_empty() || a.len() > 255 {
        return None;
    }
    if let Some(rest) = a.strip_prefix('[') {
        let (h, tail) = rest.split_once(']')?;
        let port = match tail.strip_prefix(':') {
            Some(p) => Some(p.parse().ok()?),
            None if tail.is_empty() => None,
            None => return None,
        };
        return Some((h.to_string(), port));
    }
    match a.matches(':').count() {
        0 => Some((a.to_string(), None)),
        1 => {
            let (h, p) = a.split_once(':')?;
            (!h.is_empty()).then_some(())?;
            Some((h.to_string(), Some(p.parse().ok()?)))
        }
        _ => Some((a.to_string(), None)), // a bare IPv6 address
    }
}

/// `_minecraft._tcp.<host>` → (target, port), through Windows' resolver.
#[cfg(windows)]
fn srv(host: &str) -> Option<(String, u16)> {
    use windows::core::HSTRING;
    use windows::Win32::NetworkManagement::Dns::{DnsFree, DnsFreeRecordList, DnsQuery_W, DNS_QUERY_STANDARD, DNS_RECORDA, DNS_RECORDW, DNS_TYPE_SRV};
    if host.parse::<std::net::IpAddr>().is_ok() {
        return None;
    }
    let name = HSTRING::from(format!("_minecraft._tcp.{host}"));
    let mut rec: *mut DNS_RECORDW = std::ptr::null_mut();
    // SAFETY: DnsQuery_W fills `rec` with a record list that DnsFree releases below.
    let r = unsafe { DnsQuery_W(&name, DNS_TYPE_SRV, DNS_QUERY_STANDARD, None, (&mut rec as *mut *mut DNS_RECORDW).cast::<*mut DNS_RECORDA>(), None) };
    if r.is_err() || rec.is_null() {
        return None;
    }
    let mut found = None;
    let mut cur = rec;
    while !cur.is_null() {
        // SAFETY: cur walks the list the resolver returned; SRV records carry Data.SRV.
        let r = unsafe { &*cur };
        if r.wType == DNS_TYPE_SRV.0 {
            // SAFETY: wType says this record is SRV, so its Data holds the SRV member.
            let srv = unsafe { r.Data.SRV };
            // SAFETY: pNameTarget is a NUL-terminated string the resolver owns until the list is freed below.
            let target = unsafe { srv.pNameTarget.to_string() }.ok();
            if let Some(t) = target.filter(|t| !t.is_empty()) {
                found = Some((t.trim_end_matches('.').to_string(), srv.wPort));
                break;
            }
        }
        cur = r.pNext;
    }
    // SAFETY: rec came from DnsQuery_W.
    unsafe { DnsFree(Some(rec as *const _), DnsFreeRecordList) };
    found
}

#[cfg(not(windows))]
fn srv(_host: &str) -> Option<(String, u16)> {
    None
}

fn varint(v: i32, out: &mut Vec<u8>) {
    let mut u = v as u32;
    loop {
        let byte = (u & 0x7f) as u8;
        u >>= 7;
        if u == 0 {
            out.push(byte);
            break;
        }
        out.push(byte | 0x80);
    }
}

fn packet(id: i32, body: &[u8]) -> Vec<u8> {
    let mut inner = Vec::new();
    varint(id, &mut inner);
    inner.extend_from_slice(body);
    let mut out = Vec::new();
    varint(inner.len() as i32, &mut out);
    out.extend(inner);
    out
}

async fn read_varint(s: &mut tokio::net::TcpStream) -> Result<i32> {
    let mut v: u32 = 0;
    for i in 0..5 {
        let b = s.read_u8().await?;
        v |= ((b & 0x7f) as u32) << (7 * i);
        if b & 0x80 == 0 {
            return Ok(v as i32);
        }
    }
    bail!("VarInt too long")
}

/// A chat component or a plain string → plain text without § codes.
fn plain(v: &serde_json::Value) -> String {
    fn walk(v: &serde_json::Value, out: &mut String) {
        match v {
            serde_json::Value::String(s) => out.push_str(s),
            serde_json::Value::Array(a) => a.iter().for_each(|x| walk(x, out)),
            serde_json::Value::Object(o) => {
                if let Some(t) = o.get("text") {
                    walk(t, out);
                }
                if let Some(e) = o.get("extra") {
                    walk(e, out);
                }
            }
            _ => {}
        }
    }
    let mut s = String::new();
    walk(v, &mut s);
    let mut out = String::with_capacity(s.len());
    let mut skip = false;
    for c in s.chars() {
        if skip {
            skip = false;
        } else if c == '§' {
            skip = true;
        } else {
            out.push(c);
        }
    }
    out.split_whitespace().collect::<Vec<_>>().join(" ")
}

/// Ask a server how it is (Server List Ping, 1.7+), 5 s at most.
pub async fn ping(addr: &str) -> Result<Status> {
    let (host, port) = split_addr(addr).ok_or_else(|| anyhow!("位址格式不對"))?;
    let (connect_host, connect_port) = match port {
        Some(p) => (host.clone(), p),
        None => {
            let h = host.clone();
            tokio::task::spawn_blocking(move || srv(&h)).await.ok().flatten().unwrap_or((host.clone(), 25565))
        }
    };
    let work = async {
        let mut s = tokio::net::TcpStream::connect((connect_host.as_str(), connect_port)).await.map_err(|_| anyhow!("連不上伺服器"))?;
        s.set_nodelay(true).ok();
        let mut hs = Vec::new();
        varint(-1, &mut hs); // protocol: "any", as the status ping allows
        varint(host.len() as i32, &mut hs);
        hs.extend(host.as_bytes());
        hs.extend(connect_port.to_be_bytes());
        varint(1, &mut hs); // next state: status
        let mut out = packet(0, &hs);
        out.extend(packet(0, &[]));
        let t0 = Instant::now();
        s.write_all(&out).await?;
        let len = read_varint(&mut s).await?;
        if !(1..=1 << 21).contains(&len) {
            bail!("伺服器回應不正確");
        }
        let mut body = vec![0u8; len as usize];
        s.read_exact(&mut body).await?;
        let first_ms = t0.elapsed().as_millis() as u32;
        // body: packet id 0, then a VarInt-prefixed JSON string
        let mut at = 1usize;
        let mut slen: u32 = 0;
        for i in 0..5 {
            let b = *body.get(at).ok_or_else(|| anyhow!("伺服器回應不正確"))?;
            at += 1;
            slen |= ((b & 0x7f) as u32) << (7 * i);
            if b & 0x80 == 0 {
                break;
            }
        }
        let json = body.get(at..at + slen as usize).ok_or_else(|| anyhow!("伺服器回應不正確"))?;
        let v: serde_json::Value = serde_json::from_slice(json).map_err(|_| anyhow!("伺服器回應不正確"))?;
        // the round trip of a ping, when the server answers it (some do not)
        let t1 = Instant::now();
        let mut latency = first_ms;
        if s.write_all(&packet(1, &1i64.to_be_bytes())).await.is_ok() {
            if let Ok(Ok(n)) = tokio::time::timeout(Duration::from_millis(1500), read_varint(&mut s)).await {
                if (1..=64).contains(&n) {
                    let mut pong = vec![0u8; n as usize];
                    if s.read_exact(&mut pong).await.is_ok() {
                        latency = t1.elapsed().as_millis() as u32;
                    }
                }
            }
        }
        let favicon = v
            .get("favicon")
            .and_then(|f| f.as_str())
            .and_then(|f| f.strip_prefix("data:image/png;base64,"))
            .and_then(|b| base64::engine::general_purpose::STANDARD.decode(b.replace('\n', "")).ok());
        Ok::<Status, anyhow::Error>(Status {
            online: v.pointer("/players/online").and_then(|x| x.as_u64()).unwrap_or(0) as u32,
            max: v.pointer("/players/max").and_then(|x| x.as_u64()).unwrap_or(0) as u32,
            motd: v.get("description").map(plain).unwrap_or_default().chars().take(200).collect(),
            version: v.pointer("/version/name").and_then(|x| x.as_str()).map(|s| plain(&serde_json::Value::String(s.into()))).unwrap_or_default(),
            latency_ms: latency,
            favicon,
        })
    };
    tokio::time::timeout(Duration::from_secs(5), work).await.map_err(|_| anyhow!("伺服器沒有回應"))?
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::core::nbt::tests::{list_of_compounds, root, s};

    #[test]
    fn parses_and_merges() {
        let d = crate::core::util::tmp_dir("servers");
        let a =
            root(&[("servers", list_of_compounds(&[vec![("name", s("Hypixel")), ("ip", s("mc.hypixel.net"))], vec![("name", s("")), ("ip", s("1.2.3.4"))]]))]);
        let b = root(&[(
            "servers",
            list_of_compounds(&[vec![("name", s("Same")), ("ip", s("MC.Hypixel.net"))], vec![("name", s("Local")), ("ip", s("localhost:25566"))]]),
        )]);
        std::fs::write(d.join("servers.dat"), a).unwrap();
        std::fs::create_dir_all(d.join("s1mp1e").join("instances").join("26.3")).unwrap();
        std::fs::write(d.join("s1mp1e").join("instances").join("26.3").join("servers.dat"), b).unwrap();
        let l = list(&d);
        let got: Vec<(&str, &str)> = l.iter().map(|s| (s.name.as_str(), s.addr.as_str())).collect();
        assert_eq!(got, vec![("Hypixel", "mc.hypixel.net"), ("1.2.3.4", "1.2.3.4"), ("Local", "localhost:25566")]);
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn addresses() {
        assert_eq!(split_addr("mc.x.net"), Some(("mc.x.net".into(), None)));
        assert_eq!(split_addr("mc.x.net:25570"), Some(("mc.x.net".into(), Some(25570))));
        assert_eq!(split_addr("[::1]:25566"), Some(("::1".into(), Some(25566))));
        assert_eq!(split_addr("::1"), Some(("::1".into(), None)));
        assert_eq!(split_addr("x:99999"), None);
        assert_eq!(split_addr(""), None);
    }

    #[test]
    fn motd_is_plain_text() {
        let v: serde_json::Value = serde_json::from_str(r#"{"text":"§aHello ","extra":[{"text":"§lWorld"},"  !"]}"#).unwrap();
        assert_eq!(plain(&v), "Hello World !");
        assert_eq!(plain(&serde_json::Value::String("§6A§r  B".into())), "A B");
        let mut b = Vec::new();
        varint(-1, &mut b);
        assert_eq!(b, vec![0xff, 0xff, 0xff, 0xff, 0x0f]);
        let mut b = Vec::new();
        varint(300, &mut b);
        assert_eq!(b, vec![0xac, 0x02]);
    }

    /// A status answer from a local fake server (no network needed).
    #[test]
    fn pings_a_local_server() {
        let rt = tokio::runtime::Builder::new_current_thread().enable_all().build().unwrap();
        rt.block_on(async {
            let l = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
            let port = l.local_addr().unwrap().port();
            tokio::spawn(async move {
                let (mut c, _) = l.accept().await.unwrap();
                // handshake + status request
                let n = read_varint(&mut c).await.unwrap();
                let mut skip = vec![0u8; n as usize];
                c.read_exact(&mut skip).await.unwrap();
                let n = read_varint(&mut c).await.unwrap();
                let mut skip = vec![0u8; n as usize];
                c.read_exact(&mut skip).await.unwrap();
                let json = r#"{"version":{"name":"Paper 1.21.1","protocol":767},"players":{"max":100,"online":12},"description":{"text":"§bS1mp1e test"}}"#;
                let mut body = Vec::new();
                varint(json.len() as i32, &mut body);
                body.extend(json.as_bytes());
                c.write_all(&packet(0, &body)).await.unwrap();
                // ping → pong
                let n = read_varint(&mut c).await.unwrap();
                let mut p = vec![0u8; n as usize];
                c.read_exact(&mut p).await.unwrap();
                c.write_all(&packet(1, &p[1..])).await.unwrap();
            });
            let st = ping(&format!("127.0.0.1:{port}")).await.unwrap();
            assert_eq!((st.online, st.max, st.motd.as_str(), st.version.as_str()), (12, 100, "S1mp1e test", "Paper 1.21.1"));
        });
    }
}
