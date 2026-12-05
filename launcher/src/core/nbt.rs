//! A small reader for Minecraft's NBT: `servers.dat` (plain) and `level.dat` (gzip). Enough for names, numbers,
//! lists and compounds; arrays are skipped. Every read is bounds-checked and the depth is capped, so a malformed or
//! hostile file gives None, never a panic or a huge allocation.

use std::io::Read;

#[derive(Clone, Debug, PartialEq)]
pub enum Tag {
    Int(i64),
    Float(f64),
    Str(String),
    List(Vec<Tag>),
    Compound(Vec<(String, Tag)>),
    /// a byte / int / long array (not kept)
    Array,
}

impl Tag {
    pub fn get(&self, key: &str) -> Option<&Tag> {
        match self {
            Tag::Compound(v) => v.iter().find(|(k, _)| k == key).map(|(_, t)| t),
            _ => None,
        }
    }
    pub fn str(&self) -> Option<&str> {
        match self {
            Tag::Str(s) => Some(s),
            _ => None,
        }
    }
    pub fn int(&self) -> Option<i64> {
        match self {
            Tag::Int(i) => Some(*i),
            _ => None,
        }
    }
    pub fn list(&self) -> Option<&[Tag]> {
        match self {
            Tag::List(v) => Some(v),
            _ => None,
        }
    }
}

const MAX_DEPTH: u32 = 64;

struct Reader<'a> {
    b: &'a [u8],
    at: usize,
}

impl Reader<'_> {
    fn take(&mut self, n: usize) -> Option<&[u8]> {
        let end = self.at.checked_add(n)?;
        let s = self.b.get(self.at..end)?;
        self.at = end;
        Some(s)
    }
    fn u8(&mut self) -> Option<u8> {
        Some(self.take(1)?[0])
    }
    fn i16(&mut self) -> Option<i16> {
        Some(i16::from_be_bytes(self.take(2)?.try_into().ok()?))
    }
    fn i32(&mut self) -> Option<i32> {
        Some(i32::from_be_bytes(self.take(4)?.try_into().ok()?))
    }
    fn i64(&mut self) -> Option<i64> {
        Some(i64::from_be_bytes(self.take(8)?.try_into().ok()?))
    }
    fn string(&mut self) -> Option<String> {
        let n = self.i16()? as u16 as usize;
        // Java's modified UTF-8: plain text reads the same; the rare surrogate pairs come out as replacement characters
        Some(String::from_utf8_lossy(self.take(n)?).into_owned())
    }
    /// A count that the rest of the input could hold (each element at least `min` bytes).
    fn count(&mut self, min: usize) -> Option<usize> {
        let n = self.i32()?;
        let n = usize::try_from(n).ok()?;
        (n.saturating_mul(min.max(1)) <= self.b.len() - self.at).then_some(n)
    }
    fn payload(&mut self, kind: u8, depth: u32) -> Option<Tag> {
        if depth > MAX_DEPTH {
            return None;
        }
        Some(match kind {
            1 => Tag::Int(self.u8()? as i8 as i64),
            2 => Tag::Int(self.i16()? as i64),
            3 => Tag::Int(self.i32()? as i64),
            4 => Tag::Int(self.i64()?),
            5 => Tag::Float(f32::from_bits(self.i32()? as u32) as f64),
            6 => Tag::Float(f64::from_bits(self.i64()? as u64)),
            7 => {
                let n = self.count(1)?;
                self.take(n)?;
                Tag::Array
            }
            8 => Tag::Str(self.string()?),
            9 => {
                let inner = self.u8()?;
                let n = self.count(if inner == 0 { 0 } else { 1 })?;
                let mut v = Vec::with_capacity(n.min(4096));
                for _ in 0..n {
                    v.push(self.payload(inner, depth + 1)?);
                }
                Tag::List(v)
            }
            10 => {
                let mut v = Vec::new();
                loop {
                    let k = self.u8()?;
                    if k == 0 {
                        break;
                    }
                    let name = self.string()?;
                    v.push((name, self.payload(k, depth + 1)?));
                }
                Tag::Compound(v)
            }
            11 => {
                let n = self.count(4)?;
                self.take(n * 4)?;
                Tag::Array
            }
            12 => {
                let n = self.count(8)?;
                self.take(n * 8)?;
                Tag::Array
            }
            _ => return None,
        })
    }
}

/// The root compound of an uncompressed NBT file.
pub fn parse(bytes: &[u8]) -> Option<Tag> {
    let mut r = Reader { b: bytes, at: 0 };
    if r.u8()? != 10 {
        return None;
    }
    r.string()?;
    r.payload(10, 0)
}

/// The root compound of a gzip-compressed NBT file (level.dat); at most `limit` bytes once unpacked.
pub fn parse_gzip(bytes: &[u8], limit: u64) -> Option<Tag> {
    let mut out = Vec::new();
    flate2::read::GzDecoder::new(bytes).take(limit).read_to_end(&mut out).ok()?;
    parse(&out)
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;

    /// A tiny NBT writer for tests.
    /// A compound's payload: each entry's kind (the first byte of `payload`), name, then the rest of the payload.
    pub fn compound(entries: &[(&str, Vec<u8>)]) -> Vec<u8> {
        let mut out = Vec::new();
        for (name, payload) in entries {
            out.push(payload[0]);
            out.extend((name.len() as u16).to_be_bytes());
            out.extend(name.bytes());
            out.extend(&payload[1..]);
        }
        out.push(0);
        out
    }
    pub fn s(v: &str) -> Vec<u8> {
        let mut o = vec![8];
        o.extend((v.len() as u16).to_be_bytes());
        o.extend(v.bytes());
        o
    }
    pub fn i(v: i32) -> Vec<u8> {
        let mut o = vec![3];
        o.extend(v.to_be_bytes());
        o
    }
    pub fn l(v: i64) -> Vec<u8> {
        let mut o = vec![4];
        o.extend(v.to_be_bytes());
        o
    }
    pub fn b(v: i8) -> Vec<u8> {
        vec![1, v as u8]
    }
    pub fn c(entries: &[(&str, Vec<u8>)]) -> Vec<u8> {
        let mut o = vec![10];
        o.extend(compound(entries));
        o
    }
    pub fn list_of_compounds(items: &[Vec<(&str, Vec<u8>)>]) -> Vec<u8> {
        let mut o = vec![9, 10];
        o.extend((items.len() as i32).to_be_bytes());
        for it in items {
            o.extend(compound(it));
        }
        o
    }
    pub fn root(entries: &[(&str, Vec<u8>)]) -> Vec<u8> {
        let mut o = vec![10, 0, 0];
        o.extend(compound(entries));
        o
    }

    #[test]
    fn reads_servers_dat_shape() {
        let bytes = root(&[(
            "servers",
            list_of_compounds(&[vec![("name", s("Hypixel")), ("ip", s("mc.hypixel.net"))], vec![("ip", s("1.2.3.4:25570")), ("name", s("家"))]]),
        )]);
        let t = parse(&bytes).unwrap();
        let list = t.get("servers").and_then(Tag::list).unwrap();
        assert_eq!(list.len(), 2);
        assert_eq!(list[0].get("name").and_then(Tag::str), Some("Hypixel"));
        assert_eq!(list[1].get("ip").and_then(Tag::str), Some("1.2.3.4:25570"));
        assert_eq!(list[1].get("name").and_then(Tag::str), Some("家"));
    }

    #[test]
    fn malformed_input_is_refused() {
        assert!(parse(&[]).is_none());
        assert!(parse(&[10, 0]).is_none());
        // a list claiming two billion entries
        let mut bad = vec![10, 0, 0, 9, 0, 1, b'x', 10];
        bad.extend(i32::MAX.to_be_bytes());
        assert!(parse(&bad).is_none());
        // deep nesting stops at the cap
        let mut deep = vec![10, 0, 0];
        for _ in 0..200 {
            deep.extend([10, 0, 1, b'a']);
        }
        assert!(parse(&deep).is_none());
        let full = root(&[("n", i(5)), ("t", l(7)), ("h", b(1)), ("d", c(&[("Name", s("1.21.1"))]))]);
        for cut in 0..full.len() - 1 {
            assert!(parse(&full[..cut]).is_none(), "cut at {cut}");
        }
        let t = parse(&full).unwrap();
        assert_eq!(t.get("d").and_then(|d| d.get("Name")).and_then(Tag::str), Some("1.21.1"));
    }
}
