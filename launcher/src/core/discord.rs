//! Discord Rich Presence over Discord's local IPC pipe (`\\.\pipe\discord-ipc-0` … `-9`): a handshake with the S1mp1e
//! application, then SET_ACTIVITY frames carrying the launcher's pid. Shown only while a game runs: "Minecraft 26.3 ·
//! Fabric", where the player is ("啟動中…", "主選單", "單人遊戲", "多人遊戲 · <the name servers.dat gives the server>" —
//! never a raw address) and how long. One thread owns the pipe and does all the talking; nothing is sent when the
//! setting is off or Discord is not running.

use std::io::{Read, Write};
use std::sync::mpsc::{channel, Receiver, Sender};

const APP_ID: &str = "1563386778960920746";
const LOGO: &str = "https://tien11668899.github.io/S1mp1e/assets/icon.png";
const RELEASES: &str = "https://github.com/tien11668899/S1mp1e/releases";

#[derive(Clone, Debug, PartialEq)]
pub enum Show {
    Nothing,
    Playing { details: String, state: String, since: u64 },
}

pub struct Presence {
    tx: Sender<Show>,
}

impl Presence {
    pub fn start() -> Presence {
        let (tx, rx) = channel();
        let _ = std::thread::Builder::new().name("discord".into()).spawn(move || pump(rx));
        Presence { tx }
    }
    pub fn show(&self, s: Show) {
        let _ = self.tx.send(s);
    }
}

fn frame(op: u32, json: &serde_json::Value) -> Vec<u8> {
    let body = json.to_string().into_bytes();
    let mut out = Vec::with_capacity(body.len() + 8);
    out.extend(op.to_le_bytes());
    out.extend((body.len() as u32).to_le_bytes());
    out.extend(body);
    out
}

fn read_frame(pipe: &mut std::fs::File) -> std::io::Result<(u32, Vec<u8>)> {
    let mut head = [0u8; 8];
    pipe.read_exact(&mut head)?;
    let op = u32::from_le_bytes([head[0], head[1], head[2], head[3]]);
    let len = u32::from_le_bytes([head[4], head[5], head[6], head[7]]) as usize;
    if len > 1 << 20 {
        return Err(std::io::Error::other("frame too large"));
    }
    let mut body = vec![0u8; len];
    pipe.read_exact(&mut body)?;
    Ok((op, body))
}

fn connect() -> Option<std::fs::File> {
    for n in 0..10 {
        let Ok(mut pipe) = std::fs::OpenOptions::new().read(true).write(true).open(format!(r"\\.\pipe\discord-ipc-{n}")) else { continue };
        let hello = frame(0, &serde_json::json!({ "v": 1, "client_id": APP_ID }));
        if pipe.write_all(&hello).is_err() {
            continue;
        }
        // READY (op 1); anything else (a close frame) means this pipe will not take us
        match read_frame(&mut pipe) {
            Ok((1, _)) => return Some(pipe),
            _ => continue,
        }
    }
    None
}

/// Keep `s` within Discord's 128-character fields.
fn fit(s: &str) -> String {
    let t: String = s.chars().take(120).collect();
    if t.chars().count() < 2 {
        format!("{t}  ")
    } else {
        t
    }
}

pub fn activity(s: &Show) -> serde_json::Value {
    match s {
        Show::Nothing => serde_json::Value::Null,
        Show::Playing { details, state, since } => serde_json::json!({
            "details": fit(details),
            "state": fit(state),
            "timestamps": { "start": since },
            "assets": { "large_image": LOGO, "large_text": "S1mp1e 啟動器" },
            "buttons": [{ "label": "下載 S1mp1e", "url": RELEASES }],
        }),
    }
}

fn pump(rx: Receiver<Show>) {
    let mut pipe: Option<std::fs::File> = None;
    let mut nonce = 0u64;
    while let Ok(mut want) = rx.recv() {
        // only the newest wish matters
        while let Ok(next) = rx.try_recv() {
            want = next;
        }
        if want == Show::Nothing && pipe.is_none() {
            continue;
        }
        for _attempt in 0..2 {
            if pipe.is_none() {
                pipe = connect();
            }
            let Some(p) = pipe.as_mut() else { break };
            nonce += 1;
            let msg = frame(
                1,
                &serde_json::json!({
                    "cmd": "SET_ACTIVITY",
                    "args": { "pid": std::process::id(), "activity": activity(&want) },
                    "nonce": nonce.to_string(),
                }),
            );
            if p.write_all(&msg).is_ok() && read_frame(p).is_ok() {
                break;
            }
            pipe = None; // Discord went away: try once more with a fresh connection
        }
        if want == Show::Nothing {
            pipe = None;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn frames_and_activity() {
        let f = frame(1, &serde_json::json!({"a": 1}));
        assert_eq!(&f[..4], &1u32.to_le_bytes());
        assert_eq!(u32::from_le_bytes(f[4..8].try_into().unwrap()) as usize, f.len() - 8);
        let a = activity(&Show::Playing { details: "Minecraft 26.3 · Fabric".into(), state: "主選單".into(), since: 7 });
        assert_eq!(a["details"], "Minecraft 26.3 · Fabric");
        assert_eq!(a["timestamps"]["start"], 7);
        assert!(activity(&Show::Nothing).is_null());
        assert_eq!(fit("x"), "x  ");
    }
}
