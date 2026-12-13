//! LAN worlds for the 連機 page. A world opened to LAN (the game's 世界選項 → 區域網路, or 邀請朋友) announces itself
//! every 1.5 s on the multicast group 224.0.2.60:4445 as `[MOTD]<world>[/MOTD][AD]<port>[/AD]` (vanilla
//! LanServerPinger). This listens on its own thread and keeps what was heard in the last 6 s, handing the list
//! (name, "ip:port") on whenever it changes. One listener for the launcher's lifetime, started the first time the
//! page shows; the socket shares the port with a running game (SO_REUSEADDR), which listens on it too.

use std::collections::BTreeMap;
use std::net::{Ipv4Addr, SocketAddrV4, UdpSocket};
use std::time::{Duration, Instant};

const GROUP: Ipv4Addr = Ipv4Addr::new(224, 0, 2, 60);
const PORT: u16 = 4445;
const KEEP: Duration = Duration::from_secs(6);

/// One announcement: (world name, port). `None` for anything else.
pub fn parse(msg: &str) -> Option<(String, u16)> {
    let motd = between(msg, "[MOTD]", "[/MOTD]").unwrap_or("").trim().to_owned();
    let port: u16 = between(msg, "[AD]", "[/AD]")?.trim().parse().ok()?;
    (port > 0).then_some((motd, port))
}

fn between<'a>(s: &'a str, a: &str, b: &str) -> Option<&'a str> {
    let i = s.find(a)? + a.len();
    let j = s[i..].find(b)? + i;
    Some(&s[i..j])
}

/// Start listening; `send` gets the current list (sorted by address) each time it changes.
pub fn spawn(send: impl Fn(Vec<(String, String)>) + Send + 'static) -> std::io::Result<()> {
    use socket2::{Domain, Protocol, Socket, Type};
    let sock = Socket::new(Domain::IPV4, Type::DGRAM, Some(Protocol::UDP))?;
    sock.set_reuse_address(true)?;
    sock.bind(&SocketAddrV4::new(Ipv4Addr::UNSPECIFIED, PORT).into())?;
    sock.join_multicast_v4(&GROUP, &Ipv4Addr::UNSPECIFIED)?;
    sock.set_read_timeout(Some(Duration::from_millis(1000)))?;
    let udp: UdpSocket = sock.into();
    std::thread::Builder::new().name("lan worlds".into()).spawn(move || {
        let mut seen: BTreeMap<String, (String, Instant)> = BTreeMap::new();
        let mut last: Vec<(String, String)> = Vec::new();
        let mut buf = [0u8; 1024];
        loop {
            if let Ok((n, from)) = udp.recv_from(&mut buf) {
                if let Some((motd, port)) = parse(&String::from_utf8_lossy(&buf[..n])) {
                    seen.insert(format!("{}:{port}", from.ip()), (motd, Instant::now()));
                }
            }
            seen.retain(|_, (_, at)| at.elapsed() < KEEP);
            let now: Vec<(String, String)> =
                seen.iter().map(|(addr, (motd, _))| (if motd.is_empty() { addr.clone() } else { motd.clone() }, addr.clone())).collect();
            if now != last {
                last.clone_from(&now);
                send(now);
            }
        }
    })?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_vanilla_announcements() {
        assert_eq!(parse("[MOTD]Player - My World[/MOTD][AD]51234[/AD]"), Some(("Player - My World".into(), 51234)));
        assert_eq!(parse("[MOTD][/MOTD][AD]0[/AD]"), None);
        assert_eq!(parse("[AD]25565[/AD]"), Some((String::new(), 25565)));
        assert_eq!(parse("garbage"), None);
    }
}
