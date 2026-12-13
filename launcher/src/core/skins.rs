//! A Microsoft account's look, through Mojang's own services only: the profile (skin texture + variant, the capes the
//! account owns) from api.minecraftservices.com with the account's Minecraft token; the face for the account list
//! drawn from the skin texture itself (textures.minecraft.net — no third-party avatar service); a new skin (a 64×64 or
//! 64×32 PNG, slim when its arm pixels are clear) uploaded as multipart; the cape shown, or none.

use super::net::{self, Cancel};
use anyhow::{anyhow, bail, Context, Result};

const PROFILE: &str = "https://api.minecraftservices.com/minecraft/profile";

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Cape {
    pub id: String,
    pub alias: String,
    pub active: bool,
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Profile {
    /// the active skin's texture (textures.minecraft.net)
    pub skin_url: Option<String>,
    pub slim: bool,
    pub capes: Vec<Cape>,
}

pub fn parse_profile(bytes: &[u8]) -> Result<Profile> {
    let v: serde_json::Value = serde_json::from_slice(bytes).context("帳號資料格式錯誤")?;
    let skin = v
        .get("skins")
        .and_then(|s| s.as_array())
        .and_then(|a| a.iter().find(|s| s.get("state").and_then(|x| x.as_str()) == Some("ACTIVE")).or(a.first()).cloned());
    let skin_url =
        skin.as_ref().and_then(|s| s.get("url")).and_then(|u| u.as_str()).map(|u| u.replacen("http://", "https://", 1)).filter(|u| texture_url_ok(u));
    let slim = skin.as_ref().and_then(|s| s.get("variant")).and_then(|x| x.as_str()).is_some_and(|x| x.eq_ignore_ascii_case("slim"));
    let capes = v
        .get("capes")
        .and_then(|c| c.as_array())
        .map(|a| {
            a.iter()
                .filter_map(|c| {
                    Some(Cape {
                        id: c.get("id")?.as_str()?.to_string(),
                        alias: c.get("alias").and_then(|x| x.as_str()).unwrap_or("披風").to_string(),
                        active: c.get("state").and_then(|x| x.as_str()) == Some("ACTIVE"),
                    })
                })
                .collect()
        })
        .unwrap_or_default();
    Ok(Profile { skin_url, slim, capes })
}

/// Skin textures come from Mojang's texture host only.
pub fn texture_url_ok(url: &str) -> bool {
    url.strip_prefix("https://textures.minecraft.net/texture/").is_some_and(|h| !h.is_empty() && h.chars().all(|c| c.is_ascii_alphanumeric()))
}

fn bearer(token: &str) -> String {
    format!("Bearer {token}")
}

pub async fn profile(cl: &reqwest::Client, token: &str, cancel: &Cancel) -> Result<Profile> {
    let r = cancel.run(async { cl.get(PROFILE).header("Authorization", bearer(token)).send().await.map_err(anyhow::Error::from) }).await?;
    if !r.status().is_success() {
        bail!("無法讀取帳號外觀（{}）", r.status().as_u16());
    }
    let bytes = r.bytes().await?;
    if bytes.len() > 1 << 20 {
        bail!("帳號資料過大");
    }
    parse_profile(&bytes)
}

pub async fn texture(cl: &reqwest::Client, url: &str, cancel: &Cancel) -> Result<Vec<u8>> {
    if !texture_url_ok(url) {
        bail!("外觀圖片來源不被允許");
    }
    net::get_bytes(cl, url, cancel, 256 << 10).await
}

/// Is `png` a skin the services take? Ok(slim) for 64×64 (slim: the outer arm pixels x 54–55, y 20–31 are clear) and
/// 64×32 (classic only).
pub fn check_skin(png: &[u8]) -> Result<bool> {
    if png.len() > 64 << 10 || !png.starts_with(b"\x89PNG\r\n\x1a\n") {
        bail!("外觀必須是 PNG 圖片（64 KB 以內）");
    }
    let img = image::load_from_memory_with_format(png, image::ImageFormat::Png).map_err(|_| anyhow!("無法讀取這張 PNG"))?.to_rgba8();
    match img.dimensions() {
        (64, 64) => Ok((54..56).all(|x| (20..32).all(|y| img.get_pixel(x, y)[3] == 0))),
        (64, 32) => Ok(false),
        (w, h) => bail!("外觀必須是 64×64 或 64×32（這張是 {w}×{h}）"),
    }
}

/// The face (8×8 at 8,8) with its hat layer (8×8 at 40,8) over it, scaled up without smoothing to `px`, premultiplied
/// — as the game draws the skin (an old 64 × 32 skin's hat layer without a single clear texel is no hat).
pub fn face(skin_png: &[u8], px: u32) -> Option<Vec<u8>> {
    let raw = image::load_from_memory_with_format(skin_png, image::ImageFormat::Png).ok()?.to_rgba8();
    let img = super::skin_edit::normalize(&raw).ok()?;
    let mut out = vec![0u8; (px * px * 4) as usize];
    for y in 0..px {
        for x in 0..px {
            let (sx, sy) = (x * 8 / px, y * 8 / px);
            let base = img.get_pixel(8 + sx, 8 + sy).0;
            let hat = img.get_pixel(40 + sx, 8 + sy).0;
            let a = hat[3] as u32;
            let i = ((y * px + x) * 4) as usize;
            for c in 0..3 {
                // the face is opaque; the hat layer goes over it
                out[i + c] = ((hat[c] as u32 * a + base[c] as u32 * (255 - a)) / 255) as u8;
            }
            out[i + 3] = 255;
        }
    }
    Some(out)
}

/// A multipart/form-data body with a "variant" field and a "file" PNG.
fn multipart(boundary: &str, slim: bool, png: &[u8]) -> Vec<u8> {
    let mut b = Vec::with_capacity(png.len() + 512);
    let variant = if slim { "slim" } else { "classic" };
    b.extend(format!("--{boundary}\r\nContent-Disposition: form-data; name=\"variant\"\r\n\r\n{variant}\r\n").as_bytes());
    b.extend(format!("--{boundary}\r\nContent-Disposition: form-data; name=\"file\"; filename=\"skin.png\"\r\nContent-Type: image/png\r\n\r\n").as_bytes());
    b.extend(png);
    b.extend(format!("\r\n--{boundary}--\r\n").as_bytes());
    b
}

pub async fn upload_skin(cl: &reqwest::Client, token: &str, png: &[u8], slim: bool, cancel: &Cancel) -> Result<()> {
    let boundary = format!("s1mp1e{}", super::util::now_millis());
    let body = multipart(&boundary, slim, png);
    let r = cancel
        .run(async {
            cl.post(format!("{PROFILE}/skins"))
                .header("Authorization", bearer(token))
                .header("Content-Type", format!("multipart/form-data; boundary={boundary}"))
                .body(body)
                .send()
                .await
                .map_err(anyhow::Error::from)
        })
        .await?;
    if !r.status().is_success() {
        bail!("Mojang 沒有接受這個外觀（{}）", r.status().as_u16());
    }
    Ok(())
}

/// Show `cape` (one of the account's), or none.
pub async fn set_cape(cl: &reqwest::Client, token: &str, cape: Option<&str>, cancel: &Cancel) -> Result<()> {
    let url = format!("{PROFILE}/capes/active");
    let r = cancel
        .run(async {
            let req = match cape {
                Some(id) => cl.put(&url).json(&serde_json::json!({ "capeId": id })),
                None => cl.delete(&url),
            };
            req.header("Authorization", bearer(token)).send().await.map_err(anyhow::Error::from)
        })
        .await?;
    if !r.status().is_success() {
        bail!("Mojang 沒有接受這個披風設定（{}）", r.status().as_u16());
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn png(w: u32, h: u32, f: impl Fn(u32, u32) -> [u8; 4]) -> Vec<u8> {
        let img = image::RgbaImage::from_fn(w, h, |x, y| image::Rgba(f(x, y)));
        let mut out = Vec::new();
        img.write_to(&mut std::io::Cursor::new(&mut out), image::ImageFormat::Png).unwrap();
        out
    }

    #[test]
    fn profile_json() {
        let p = parse_profile(br#"{"id":"x","name":"Steve","skins":[{"state":"ACTIVE","url":"http://textures.minecraft.net/texture/abc123","variant":"SLIM"}],"capes":[{"id":"c1","state":"ACTIVE","alias":"Migrator"},{"id":"c2","state":"INACTIVE","alias":"Vanilla"}]}"#).unwrap();
        assert_eq!(p.skin_url.as_deref(), Some("https://textures.minecraft.net/texture/abc123"));
        assert!(p.slim);
        assert_eq!(p.capes.len(), 2);
        assert!(p.capes[0].active && !p.capes[1].active);
        // a texture anywhere else is not used
        let q = parse_profile(br#"{"skins":[{"state":"ACTIVE","url":"https://evil.example/t.png"}]}"#).unwrap();
        assert_eq!(q.skin_url, None);
        assert!(!texture_url_ok("https://textures.minecraft.net/texture/../x"));
    }

    #[test]
    fn skins_are_checked_and_faces_drawn() {
        let classic = png(64, 64, |_, _| [200, 100, 50, 255]);
        assert!(!check_skin(&classic).unwrap());
        let slim = png(64, 64, |x, y| if (54..56).contains(&x) && (20..32).contains(&y) { [0, 0, 0, 0] } else { [1, 2, 3, 255] });
        assert!(check_skin(&slim).unwrap());
        assert!(!check_skin(&png(64, 32, |_, _| [1, 1, 1, 255])).unwrap());
        assert!(check_skin(&png(32, 32, |_, _| [1, 1, 1, 255])).is_err());
        assert!(check_skin(b"not a png").is_err());
        // a red face under a half-clear blue hat
        let s = png(64, 64, |x, y| {
            if (8..16).contains(&x) && (8..16).contains(&y) {
                [255, 0, 0, 255]
            } else if (40..48).contains(&x) && (8..16).contains(&y) {
                [0, 0, 255, 128]
            } else {
                [0, 0, 0, 0]
            }
        });
        let f = face(&s, 16).unwrap();
        assert_eq!(f.len(), 16 * 16 * 4);
        assert!(f[0] > 100 && f[2] > 100 && f[3] == 255);
        let body = multipart("B", true, b"PNG");
        let t = String::from_utf8_lossy(&body);
        assert!(t.contains("name=\"variant\"\r\n\r\nslim\r\n") && t.contains("filename=\"skin.png\"") && t.ends_with("--B--\r\n"));
    }
}
