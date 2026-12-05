//! One redaction pass, used for everything the launcher logs, shows or offers to share: game output, its own log,
//! notices, and the copies opened through `Command::Open`.
//!
//! Removed: `--accessToken <value>`, the 1.8.9 session string `token:<...>:<...>`, JWT-shaped strings
//! (`eyJ…` with at least two dots), `Authorization:` / `Bearer` values, JSON values whose key ends in `token`
//! (and the old config's `msa_refresh`), plus any exact secret the caller registers (the tokens it just used).

const MARK: &str = "<redacted>";

#[derive(Clone, Debug, Default)]
pub struct Redactor {
    secrets: Vec<String>,
}

impl Redactor {
    pub fn new() -> Redactor {
        Redactor::default()
    }

    /// Also remove these exact strings (short or empty ones are ignored: they could match ordinary text).
    #[cfg(test)]
    pub fn with_secrets<I: IntoIterator<Item = String>>(secrets: I) -> Redactor {
        let mut r = Redactor::new();
        for s in secrets {
            r.add_secret(&s);
        }
        r
    }

    pub fn add_secret(&mut self, s: &str) {
        let s = s.trim();
        if s.len() >= 8 && !self.secrets.iter().any(|x| x == s) {
            self.secrets.push(s.to_string());
            // longest first, so a secret that contains another is removed whole
            self.secrets.sort_by_key(|x| std::cmp::Reverse(x.len()));
        }
    }

    pub fn redact(&self, text: &str) -> String {
        let mut s = text.to_string();
        for secret in &self.secrets {
            if s.contains(secret.as_str()) {
                s = s.replace(secret.as_str(), MARK);
            }
        }
        redact(&s)
    }

    /// Bytes from a process or a file: invalid UTF-8 becomes U+FFFD (never an error), then redacted.
    #[cfg(test)]
    pub fn redact_bytes(&self, bytes: &[u8]) -> String {
        self.redact(&String::from_utf8_lossy(bytes))
    }

    /// Redact a file's bytes without changing anything else: every pattern is ASCII, so the bytes are read as
    /// Latin-1 (one char per byte) and written back the same way — a log in another code page stays readable.
    pub fn redact_bytes_preserving(&self, bytes: &[u8]) -> Vec<u8> {
        let text: String = bytes.iter().map(|&b| b as char).collect();
        let red = self.redact(&text);
        if red == text {
            return bytes.to_vec();
        }
        red.chars().map(|c| if (c as u32) < 256 { c as u32 as u8 } else { b'?' }).collect()
    }
}

/// The pattern rules alone.
pub fn redact(text: &str) -> String {
    let s = access_token_args(text);
    let s = session_tokens(&s);
    let s = jwts(&s);
    let s = auth_headers(&s);
    json_tokens(&s)
}

fn find_ci(hay: &str, needle: &str, from: usize) -> Option<usize> {
    let h = hay.as_bytes();
    let n = needle.as_bytes();
    if n.is_empty() || h.len() < n.len() {
        return None;
    }
    (from..=h.len() - n.len()).find(|&i| h[i..i + n.len()].eq_ignore_ascii_case(n))
}

fn is_b64url(b: u8) -> bool {
    b.is_ascii_alphanumeric() || b == b'-' || b == b'_'
}

fn is_tok(b: u8) -> bool {
    b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'+' | b'/' | b'=' | b'~')
}

fn run(b: &[u8], from: usize, pred: impl Fn(u8) -> bool) -> usize {
    let mut i = from;
    while i < b.len() && pred(b[i]) {
        i += 1;
    }
    i
}

/// `--accessToken <value>` / `--accessToken=<value>`.
fn access_token_args(s: &str) -> String {
    let b = s.as_bytes();
    let mut out = String::with_capacity(s.len());
    let mut pos = 0;
    let mut search = 0;
    while let Some(at) = find_ci(s, "--accesstoken", search) {
        let mut i = at + "--accesstoken".len();
        i = run(b, i, |c| c == b' ' || c == b'\t' || c == b'=' || c == b'"' || c == b'\'');
        let end = run(b, i, |c| !c.is_ascii_whitespace() && c != b'"' && c != b'\'');
        if end > i && &s[i..end] != MARK {
            out.push_str(&s[pos..i]);
            out.push_str(MARK);
            pos = end;
        }
        search = end.max(at + 1);
    }
    out.push_str(&s[pos..]);
    out
}

/// `token:<session>:<uuid>` (1.8.9 prints "Session ID is token:…" into latest.log and the console).
fn session_tokens(s: &str) -> String {
    let b = s.as_bytes();
    let mut out = String::with_capacity(s.len());
    let mut pos = 0;
    let mut search = 0;
    while let Some(rel) = s[search..].find("token:") {
        let at = search + rel;
        let before_ok = at == 0 || !(b[at - 1].is_ascii_alphanumeric() || b[at - 1] == b'_');
        let a_start = at + "token:".len();
        let a_end = run(b, a_start, |c| is_tok(c) && c != b':');
        let mut end = a_end;
        let mut matched = false;
        if before_ok && a_end - a_start >= 8 {
            if a_end < b.len() && b[a_end] == b':' {
                let b_end = run(b, a_end + 1, |c| c.is_ascii_alphanumeric() || c == b'-');
                if b_end > a_end + 1 {
                    end = b_end;
                    matched = true;
                }
            }
            if !matched && a_end - a_start >= 20 {
                matched = true;
            }
        }
        if matched && &s[a_start..a_end] != MARK {
            out.push_str(&s[pos..at]);
            out.push_str("token:");
            out.push_str(MARK);
            pos = end;
        }
        search = end.max(at + 1);
    }
    out.push_str(&s[pos..]);
    out
}

/// JWT / JWE-shaped strings: `eyJ<b64url>.<b64url>.<b64url>[.…]`.
fn jwts(s: &str) -> String {
    let b = s.as_bytes();
    let mut out = String::with_capacity(s.len());
    let mut pos = 0;
    let mut search = 0;
    while let Some(rel) = s[search..].find("eyJ") {
        let at = search + rel;
        let before_ok = at == 0 || !is_b64url(b[at - 1]);
        let seg1 = run(b, at, is_b64url);
        let mut end = seg1;
        let mut dots = 0;
        if before_ok && seg1 - at >= 10 {
            loop {
                if end < b.len() && b[end] == b'.' {
                    let next = run(b, end + 1, is_b64url);
                    if next == end + 1 && dots >= 2 {
                        break;
                    }
                    end = next;
                    dots += 1;
                } else {
                    break;
                }
            }
        }
        if dots >= 2 {
            out.push_str(&s[pos..at]);
            out.push_str("<redacted-jwt>");
            pos = end;
            search = end;
        } else {
            search = at + 3;
        }
    }
    out.push_str(&s[pos..]);
    out
}

/// `Authorization: <anything up to the end of the line>` and `Bearer <token>`.
fn auth_headers(s: &str) -> String {
    let b = s.as_bytes();
    let mut out = String::with_capacity(s.len());
    let mut pos = 0;
    let mut search = 0;
    while let Some(at) = find_ci(s, "authorization", search) {
        let mut i = at + "authorization".len();
        i = run(b, i, |c| c == b'"' || c == b'\'' || c == b' ' || c == b'\t');
        let mut next = at + 1;
        if i < b.len() && (b[i] == b':' || b[i] == b'=') {
            let v = run(b, i + 1, |c| c == b' ' || c == b'\t' || c == b'"' || c == b'\'');
            let end = run(b, v, |c| c != b'\n' && c != b'\r' && c != b'"' && c != b'\'' && c != b',');
            if end > v && &s[v..end] != MARK {
                out.push_str(&s[pos..v]);
                out.push_str(MARK);
                pos = end;
            }
            next = end.max(at + 1);
        }
        search = next;
    }
    out.push_str(&s[pos..]);
    let s = out;
    let b = s.as_bytes();
    let mut out = String::with_capacity(s.len());
    let mut pos = 0;
    let mut search = 0;
    while let Some(at) = find_ci(&s, "bearer ", search) {
        let before_ok = at == 0 || !b[at - 1].is_ascii_alphanumeric();
        let v = run(b, at + "bearer ".len(), |c| c == b' ');
        let end = run(b, v, is_tok);
        if before_ok && end - v >= 8 && &s[v..end] != MARK {
            out.push_str(&s[pos..v]);
            out.push_str(MARK);
            pos = end;
        }
        search = end.max(at + 1);
    }
    out.push_str(&s[pos..]);
    out
}

/// JSON string values whose key ends in `token` (access_token, refreshToken, mc_token, …) or is `msa_refresh`.
fn json_tokens(s: &str) -> String {
    let b = s.as_bytes();
    let mut out = String::with_capacity(s.len());
    let mut pos = 0;
    let mut search = 0;
    loop {
        let t = find_ci(s, "token\"", search);
        let m = find_ci(s, "msa_refresh\"", search);
        let (at, len) = match (t, m) {
            (Some(a), Some(c)) if c < a => (c, "msa_refresh\"".len()),
            (Some(a), _) => (a, "token\"".len()),
            (None, Some(c)) => (c, "msa_refresh\"".len()),
            (None, None) => break,
        };
        let mut i = run(b, at + len, |c| c == b' ' || c == b'\t');
        let mut next = at + 1;
        if i < b.len() && b[i] == b':' {
            i = run(b, i + 1, |c| c == b' ' || c == b'\t');
            if i < b.len() && b[i] == b'"' {
                let v = i + 1;
                let mut end = v;
                while end < b.len() && b[end] != b'"' {
                    end += if b[end] == b'\\' { 2 } else { 1 };
                }
                let mut end = end.min(b.len());
                while !s.is_char_boundary(end) {
                    end += 1;
                }
                if end > v && &s[v..end] != MARK {
                    out.push_str(&s[pos..v]);
                    out.push_str(MARK);
                    pos = end;
                }
                next = end.max(at + 1);
            }
        }
        search = next;
    }
    out.push_str(&s[pos..]);
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    const JWT: &str = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.dozjgNryP4J3jVmNHl0w5N_XgL0n3I9PlFUP0THsR8U";

    #[test]
    fn access_token_argument() {
        let line = format!("java_command: net.minecraft.client.main.Main --username Steve --accessToken {JWT} --version 1.8.9");
        let r = redact(&line);
        assert!(!r.contains("eyJ"), "{r}");
        assert!(r.contains("--accessToken <redacted> --version 1.8.9"), "{r}");
        assert_eq!(redact("--accessToken=abc123secret --x"), "--accessToken=<redacted> --x");
        assert_eq!(redact("--accessToken 0"), "--accessToken <redacted>");
    }

    #[test]
    fn session_id_line() {
        let line = format!("[12:00:00] [Client thread/INFO]: (Session ID is token:{JWT}:069a79f444e94726a5befca90e38aaf5)");
        let r = redact(&line);
        assert_eq!(r, "[12:00:00] [Client thread/INFO]: (Session ID is token:<redacted>)");
        let plain = "token:abcdefgh12345:069a79f444e94726a5befca90e38aaf5";
        assert_eq!(redact(plain), "token:<redacted>");
    }

    #[test]
    fn jwt_shapes() {
        assert_eq!(redact(&format!("x {JWT} y")), "x <redacted-jwt> y");
        let jwe = format!("{JWT}.abcdef.ghijk");
        assert_eq!(redact(&jwe), "<redacted-jwt>");
        assert_eq!(redact("eyJhbGciOiJIUzI1NiJ9 only one part"), "eyJhbGciOiJIUzI1NiJ9 only one part");
    }

    #[test]
    fn headers_and_json() {
        assert_eq!(redact("Authorization: Bearer abc.def.ghi-123\nnext"), "Authorization: <redacted>\nnext");
        assert_eq!(redact("authorization=XBL3.0 x=123;abc"), "authorization=<redacted>");
        assert_eq!(redact("sent Bearer abcdefgh12345678 ok"), "sent Bearer <redacted> ok");
        let json = r#"{"access_token":"EwA4A1234567","refresh_token": "M.C5_BAY.0.U.-xyz","name":"Steve","msa_refresh":"M.C1"}"#;
        let r = redact(json);
        assert_eq!(r, r#"{"access_token":"<redacted>","refresh_token": "<redacted>","name":"Steve","msa_refresh":"<redacted>"}"#);
    }

    #[test]
    fn ordinary_text_is_untouched() {
        for t in [
            "Unexpected token: '}' at line 3",
            "The authorization server is down",
            "Loaded 12 mods: fabric-api 0.168.0+26.3, sodium 0.9.3",
            "token: ",
            "eyJ",
            "授權成功，玩家 Steve 已登入",
        ] {
            assert_eq!(redact(t), t);
        }
    }

    #[test]
    fn exact_secrets_and_bytes() {
        let r = Redactor::with_secrets(["M.C5_BAY.0.U.-secret-refresh".to_string(), "short".to_string()]);
        assert_eq!(r.redact("x M.C5_BAY.0.U.-secret-refresh y short"), "x <redacted> y short");
        let bytes = b"caf\xe9 --accessToken abcdefghij \xff end";
        let out = r.redact_bytes(bytes);
        assert!(out.contains("--accessToken <redacted>") && out.contains('\u{FFFD}'), "{out}");
        // a log in another code page (MS950) keeps every other byte exactly
        let ms950 = b"[\xa4\xa4\xa4\xe5] (Session ID is token:abcdefghijklmnop:069a79f4) \xa6\xb3\n".to_vec();
        let kept = r.redact_bytes_preserving(&ms950);
        assert_eq!(kept, b"[\xa4\xa4\xa4\xe5] (Session ID is token:<redacted>) \xa6\xb3\n".to_vec());
        assert_eq!(r.redact_bytes_preserving(b"plain \xff"), b"plain \xff".to_vec());
    }
}
