//! Minecraft's server list ping: which version a server (or a friend's world shared through e4mc / on the LAN) runs, so
//! joining it can start the same version (26.3 and 26.4 worlds turn each other's players away). Handshake with next
//! state 1, a status request, and the JSON reply's `version.name`. The e4mc relay answers this like any server (it closes
//! the connection on protocol −1, so a real protocol number goes in the handshake).

use std::io::{Read, Write};
use std::net::{TcpStream, ToSocketAddrs};
use std::time::Duration;

/// Any recent protocol number (the reply carries the server's own); 26.3's.
const PROTOCOL: i32 = 777;

/// `(version name, protocol)` of the server at `addr` ("host", "host:port", "[v6]:port"), or None (no answer in time).
pub fn version(addr: &str, timeout: Duration) -> Option<(String, i32)> {
    let (host, port) = split(addr)?;
    let sock = (host.as_str(), port).to_socket_addrs().ok()?.next()?;
    let mut s = TcpStream::connect_timeout(&sock, timeout).ok()?;
    s.set_read_timeout(Some(timeout)).ok()?;
    s.set_write_timeout(Some(timeout)).ok()?;
    let mut hs = Vec::new();
    varint(&mut hs, 0);
    varint(&mut hs, PROTOCOL);
    string(&mut hs, &host);
    hs.extend_from_slice(&port.to_be_bytes());
    varint(&mut hs, 1);
    let mut out = Vec::new();
    varint(&mut out, hs.len() as i32);
    out.extend_from_slice(&hs);
    out.extend_from_slice(&[1, 0]); // status request: length 1, id 0
    s.write_all(&out).ok()?;
    let _len = read_varint(&mut s)?;
    if read_varint(&mut s)? != 0 {
        return None;
    }
    let n = read_varint(&mut s)?;
    if !(0..=1 << 21).contains(&n) {
        return None;
    }
    let mut json = vec![0u8; n as usize];
    s.read_exact(&mut json).ok()?;
    parse(&json)
}

/// The version out of a status reply's JSON.
pub fn parse(json: &[u8]) -> Option<(String, i32)> {
    let v: serde_json::Value = serde_json::from_slice(json).ok()?;
    let ver = v.get("version")?;
    Some((ver.get("name")?.as_str()?.to_owned(), ver.get("protocol")?.as_i64()? as i32))
}

fn split(addr: &str) -> Option<(String, u16)> {
    let a = addr.trim();
    if a.is_empty() {
        return None;
    }
    if let Some(rest) = a.strip_prefix('[') {
        let (h, tail) = rest.split_once(']')?;
        let port = tail.strip_prefix(':').map_or(Some(25565), |p| p.parse().ok())?;
        return Some((h.to_owned(), port));
    }
    match a.rsplit_once(':') {
        Some((h, p)) if !h.contains(':') => Some((h.to_owned(), p.parse().ok()?)),
        _ => Some((a.to_owned(), 25565)),
    }
}

fn varint(out: &mut Vec<u8>, v: i32) {
    let mut u = v as u32;
    loop {
        if u & !0x7F == 0 {
            out.push(u as u8);
            return;
        }
        out.push((u & 0x7F | 0x80) as u8);
        u >>= 7;
    }
}

fn string(out: &mut Vec<u8>, s: &str) {
    varint(out, s.len() as i32);
    out.extend_from_slice(s.as_bytes());
}

fn read_varint(r: &mut impl Read) -> Option<i32> {
    let mut v: u32 = 0;
    for i in 0..5 {
        let mut b = [0u8; 1];
        r.read_exact(&mut b).ok()?;
        v |= ((b[0] & 0x7F) as u32) << (7 * i);
        if b[0] & 0x80 == 0 {
            return Some(v as i32);
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::TcpListener;

    #[test]
    fn addresses() {
        assert_eq!(split("abc.jp.e4mc.link"), Some(("abc.jp.e4mc.link".into(), 25565)));
        assert_eq!(split("192.168.0.5:51234"), Some(("192.168.0.5".into(), 51234)));
        assert_eq!(split("[::1]:25570"), Some(("::1".into(), 25570)));
        assert_eq!(split("x:notaport"), None);
    }

    #[test]
    fn varints() {
        let mut b = Vec::new();
        varint(&mut b, 777);
        assert_eq!(b, vec![0x89, 0x06]);
        assert_eq!(read_varint(&mut b.as_slice()), Some(777));
    }

    #[test]
    fn pings_a_server() {
        let l = TcpListener::bind("127.0.0.1:0").unwrap();
        let port = l.local_addr().unwrap().port();
        let t = std::thread::spawn(move || {
            let (mut c, _) = l.accept().unwrap();
            // handshake + status request
            let n = read_varint(&mut c).unwrap();
            let mut hs = vec![0u8; n as usize];
            c.read_exact(&mut hs).unwrap();
            let mut req = [0u8; 2];
            c.read_exact(&mut req).unwrap();
            let json = br#"{"version":{"name":"26.4","protocol":778},"players":{"max":8,"online":1}}"#;
            let mut body = Vec::new();
            varint(&mut body, 0);
            varint(&mut body, json.len() as i32);
            body.extend_from_slice(json);
            let mut out = Vec::new();
            varint(&mut out, body.len() as i32);
            out.extend_from_slice(&body);
            c.write_all(&out).unwrap();
        });
        assert_eq!(version(&format!("127.0.0.1:{port}"), Duration::from_secs(2)), Some(("26.4".into(), 778)));
        t.join().unwrap();
    }
}
