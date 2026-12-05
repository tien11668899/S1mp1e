//! Microsoft sign-in (device code) → Xbox Live → XSTS → Minecraft token → profile, and the silent refresh before a
//! launch. Failures are classified: connection errors, timeouts, 5xx and 429 are network problems (launch with the
//! cached profile); `invalid_grant`, 401, 403 and XSTS errors mean the player has to sign in again.
//!
//! The Azure app the sign-in runs as: a public release is built with S1mp1e's own app id in `S1MP1E_MSA_CLIENT_ID`
//! (registered in Azure as a public client with device-code flow, and approved by Mojang for the Minecraft services
//! API — scripts/build-release.ps1 refuses to build without it). Other builds fall back to PrismLauncher's public id,
//! as the old launcher did: fine on the developer's own PC, not for distribution.

use super::net::Cancel;
use super::util;
use serde::Deserialize;
use serde_json::json;
use std::time::Duration;

/// PrismLauncher's public Azure client id, as the old launcher used: only for builds without S1mp1e's own.
const DEVELOPMENT_CLIENT_ID: &str = "c36a9fb6-4f2a-41ff-90bd-ae7cc92031eb";

/// The app id sign-ins and refreshes run as (see the module notes).
pub const CLIENT_ID: &str = match option_env!("S1MP1E_MSA_CLIENT_ID") {
    Some(id) => id,
    None => DEVELOPMENT_CLIENT_ID,
};

/// This build signs in as S1mp1e's own registered app (a release build).
pub const OWN_CLIENT_ID: bool = option_env!("S1MP1E_MSA_CLIENT_ID").is_some();
const SCOPE: &str = "XboxLive.signin offline_access";
const DEVICECODE_URL: &str = "https://login.microsoftonline.com/consumers/oauth2/v2.0/devicecode";
const TOKEN_URL: &str = "https://login.microsoftonline.com/consumers/oauth2/v2.0/token";
const XBL_URL: &str = "https://user.auth.xboxlive.com/user/authenticate";
const XSTS_URL: &str = "https://xsts.auth.xboxlive.com/xsts/authorize";
const MC_LOGIN_URL: &str = "https://api.minecraftservices.com/authentication/login_with_xbox";
const MC_PROFILE_URL: &str = "https://api.minecraftservices.com/minecraft/profile";

#[derive(Debug)]
pub enum AuthError {
    /// offline, timeout, 5xx, 429: the session may be fine
    Network(String),
    /// the refresh token was rejected (invalid_grant, 401, 403, XSTS): sign in again
    NeedsLogin(String),
    /// anything else (no Minecraft profile, a declined sign-in, a malformed answer)
    Other(String),
    Cancelled,
}

impl AuthError {
    pub fn message(&self) -> String {
        match self {
            AuthError::Network(m) | AuthError::NeedsLogin(m) | AuthError::Other(m) => m.clone(),
            AuthError::Cancelled => "已取消".into(),
        }
    }
}

/// HTTP status (and OAuth error code) → class.
pub fn classify_status(status: u16, oauth_error: Option<&str>) -> fn(String) -> AuthError {
    if status == 429 || status >= 500 {
        return AuthError::Network;
    }
    if matches!(oauth_error, Some("invalid_grant") | Some("interaction_required") | Some("invalid_client")) || status == 401 || status == 403 {
        return AuthError::NeedsLogin;
    }
    if status == 400 {
        return AuthError::NeedsLogin;
    }
    AuthError::Other
}

fn from_reqwest(e: reqwest::Error) -> AuthError {
    if e.is_connect() || e.is_timeout() || e.is_request() || e.is_body() {
        AuthError::Network(format!("無法連線到 Microsoft（{}）", if e.is_timeout() { "逾時" } else { "連線失敗" }))
    } else {
        AuthError::Other("Microsoft 的回應無法讀取".into())
    }
}

pub struct Session {
    pub refresh_token: String,
    pub mc_token: String,
    pub mc_expires_at: u64,
    /// profile id without dashes
    pub uuid: String,
    pub name: String,
}

#[derive(Deserialize, Clone)]
pub struct DeviceCode {
    pub device_code: String,
    pub user_code: String,
    pub verification_uri: String,
    #[serde(default = "five")]
    pub interval: u64,
    #[serde(default = "fifteen_min")]
    pub expires_in: u64,
}

fn five() -> u64 {
    5
}
fn fifteen_min() -> u64 {
    900
}

#[derive(Deserialize)]
struct MsaToken {
    access_token: String,
    refresh_token: String,
}

async fn send(cancel: &Cancel, rb: reqwest::RequestBuilder) -> Result<reqwest::Response, AuthError> {
    tokio::select! {
        r = rb.send() => r.map_err(from_reqwest),
        _ = cancel.cancelled() => Err(AuthError::Cancelled),
    }
}

async fn json_of(resp: reqwest::Response) -> Result<serde_json::Value, AuthError> {
    let bytes = resp.bytes().await.map_err(from_reqwest)?;
    serde_json::from_slice(&bytes).map_err(|_| AuthError::Other("Microsoft 的回應格式錯誤".into()))
}

pub async fn start_device_code(cl: &reqwest::Client, cancel: &Cancel) -> Result<DeviceCode, AuthError> {
    let resp = send(cancel, cl.post(DEVICECODE_URL).form(&[("client_id", CLIENT_ID), ("scope", SCOPE)])).await?;
    let status = resp.status().as_u16();
    let v = json_of(resp).await?;
    if !(200..300).contains(&status) {
        return Err(classify_status(status, v["error"].as_str())(format!("無法取得登入代碼（HTTP {status}）")));
    }
    serde_json::from_value(v).map_err(|_| AuthError::Other("登入代碼格式錯誤".into()))
}

/// Poll until the player finishes on Microsoft's page.
async fn poll_token(cl: &reqwest::Client, dc: &DeviceCode, cancel: &Cancel) -> Result<MsaToken, AuthError> {
    let deadline = util::now_secs() + dc.expires_in.min(3600);
    let mut interval = dc.interval.clamp(1, 30);
    loop {
        if util::now_secs() >= deadline {
            return Err(AuthError::Other("登入代碼已過期，請重試".into()));
        }
        tokio::select! {
            _ = tokio::time::sleep(Duration::from_secs(interval)) => {}
            _ = cancel.cancelled() => return Err(AuthError::Cancelled),
        }
        let resp = send(
            cancel,
            cl.post(TOKEN_URL).form(&[
                ("grant_type", "urn:ietf:params:oauth:grant-type:device_code"),
                ("client_id", CLIENT_ID),
                ("device_code", dc.device_code.as_str()),
            ]),
        )
        .await;
        let resp = match resp {
            Ok(r) => r,
            Err(AuthError::Network(_)) => continue, // keep polling through a short network hiccup
            Err(e) => return Err(e),
        };
        let status = resp.status().as_u16();
        let v = json_of(resp).await?;
        if (200..300).contains(&status) {
            return serde_json::from_value(v).map_err(|_| AuthError::Other("登入結果格式錯誤".into()));
        }
        match v["error"].as_str() {
            Some("authorization_pending") => {}
            Some("slow_down") => interval += 5,
            Some("authorization_declined") => return Err(AuthError::Other("已拒絕授權".into())),
            Some("expired_token") => return Err(AuthError::Other("登入代碼已過期，請重試".into())),
            other => return Err(classify_status(status, other)(format!("登入失敗（{}）", other.unwrap_or("unknown")))),
        }
    }
}

/// MSA access token → Minecraft token (expires_at) → profile.
async fn minecraft_session(cl: &reqwest::Client, msa: MsaToken, cancel: &Cancel) -> Result<Session, AuthError> {
    // Xbox Live
    let resp = send(
        cancel,
        cl.post(XBL_URL).json(&json!({
            "Properties": { "AuthMethod": "RPS", "SiteName": "user.auth.xboxlive.com", "RpsTicket": format!("d={}", msa.access_token) },
            "RelyingParty": "http://auth.xboxlive.com",
            "TokenType": "JWT"
        })),
    )
    .await?;
    let status = resp.status().as_u16();
    if !(200..300).contains(&status) {
        return Err(classify_status(status, None)(format!("Xbox Live 驗證失敗（HTTP {status}）")));
    }
    let xbl = json_of(resp).await?;
    let xbl_token = xbl["Token"].as_str().ok_or_else(|| AuthError::Other("Xbox Live 沒有回傳憑證".into()))?.to_string();
    let uhs = xbl["DisplayClaims"]["xui"][0]["uhs"].as_str().ok_or_else(|| AuthError::Other("Xbox Live 沒有回傳使用者資訊".into()))?.to_string();

    // XSTS
    let resp = send(
        cancel,
        cl.post(XSTS_URL).json(&json!({
            "Properties": { "SandboxId": "RETAIL", "UserTokens": [xbl_token] },
            "RelyingParty": "rp://api.minecraftservices.com/",
            "TokenType": "JWT"
        })),
    )
    .await?;
    let status = resp.status().as_u16();
    if status == 401 {
        let body = json_of(resp).await.unwrap_or(json!({}));
        let msg = match body["XErr"].as_u64().unwrap_or(0) {
            2148916233 => "這個 Microsoft 帳號沒有 Xbox 個人檔案，請先到 xbox.com 建立",
            2148916235 => "Xbox Live 在你所在的地區無法使用",
            2148916236 | 2148916237 => "這個帳號需要在 xbox.com 完成成人驗證",
            2148916238 => "未成年帳號需要家長把它加入 Microsoft 家庭群組",
            _ => "XSTS 授權失敗",
        };
        return Err(AuthError::NeedsLogin(msg.into()));
    }
    if !(200..300).contains(&status) {
        return Err(classify_status(status, None)(format!("XSTS 授權失敗（HTTP {status}）")));
    }
    let xsts = json_of(resp).await?;
    let xsts_token = xsts["Token"].as_str().ok_or_else(|| AuthError::Other("XSTS 沒有回傳憑證".into()))?.to_string();

    // Minecraft
    let resp = send(cancel, cl.post(MC_LOGIN_URL).json(&json!({ "identityToken": format!("XBL3.0 x={uhs};{xsts_token}") }))).await?;
    let status = resp.status().as_u16();
    if !(200..300).contains(&status) {
        return Err(classify_status(status, None)(format!("Minecraft 登入失敗（HTTP {status}）")));
    }
    let mc = json_of(resp).await?;
    let mc_token = mc["access_token"].as_str().ok_or_else(|| AuthError::Other("Minecraft 沒有回傳憑證".into()))?.to_string();
    let expires_in = mc["expires_in"].as_u64().unwrap_or(86400).clamp(600, 7 * 86400);

    // profile
    let resp = send(cancel, cl.get(MC_PROFILE_URL).bearer_auth(&mc_token)).await?;
    let status = resp.status().as_u16();
    if status == 404 {
        return Err(AuthError::Other("這個帳號沒有購買 Minecraft: Java Edition".into()));
    }
    if !(200..300).contains(&status) {
        return Err(classify_status(status, None)(format!("無法讀取 Minecraft 個人檔案（HTTP {status}）")));
    }
    let p = json_of(resp).await?;
    let uuid: String = p["id"].as_str().unwrap_or_default().chars().filter(|c| *c != '-').collect::<String>().to_ascii_lowercase();
    let name = p["name"].as_str().unwrap_or_default().to_string();
    if uuid.len() != 32 || !uuid.bytes().all(|b| b.is_ascii_hexdigit()) || name.is_empty() {
        return Err(AuthError::Other("Minecraft 個人檔案格式錯誤".into()));
    }
    Ok(Session { refresh_token: msa.refresh_token, mc_token, mc_expires_at: util::now_secs() + expires_in - 300, uuid, name })
}

/// The whole interactive sign-in; `on_code` gets the code to show as soon as it exists.
pub async fn sign_in(cl: &reqwest::Client, cancel: &Cancel, on_code: impl Fn(&DeviceCode)) -> Result<Session, AuthError> {
    let dc = start_device_code(cl, cancel).await?;
    on_code(&dc);
    let msa = poll_token(cl, &dc, cancel).await?;
    minecraft_session(cl, msa, cancel).await
}

/// Silent refresh with a stored refresh token (and the client that issued it).
pub async fn refresh(cl: &reqwest::Client, client_id: &str, refresh_token: &str, cancel: &Cancel) -> Result<Session, AuthError> {
    let client_id = if client_id.trim().is_empty() { CLIENT_ID } else { client_id.trim() };
    let resp =
        send(cancel, cl.post(TOKEN_URL).form(&[("grant_type", "refresh_token"), ("client_id", client_id), ("refresh_token", refresh_token), ("scope", SCOPE)]))
            .await?;
    let status = resp.status().as_u16();
    if !(200..300).contains(&status) {
        let body = json_of(resp).await.unwrap_or(json!({}));
        let code = body["error"].as_str().map(str::to_owned);
        return Err(classify_status(status, code.as_deref())(match code.as_deref() {
            Some("invalid_grant") => "Microsoft 登入已失效，請重新登入".to_string(),
            _ => format!("Microsoft 登入更新失敗（HTTP {status}）"),
        }));
    }
    let msa: MsaToken = serde_json::from_value(json_of(resp).await?).map_err(|_| AuthError::Other("登入結果格式錯誤".into()))?;
    minecraft_session(cl, msa, cancel).await
}

/// Refresh when less than this is left.
pub const REFRESH_MARGIN_SECS: u64 = 6 * 3600;

pub fn needs_refresh(expires_at: u64, now: u64) -> bool {
    expires_at < now + REFRESH_MARGIN_SECS
}

#[cfg(test)]
mod tests {
    use super::*;

    fn class(status: u16, err: Option<&str>) -> &'static str {
        match classify_status(status, err)(String::new()) {
            AuthError::Network(_) => "network",
            AuthError::NeedsLogin(_) => "login",
            AuthError::Other(_) => "other",
            AuthError::Cancelled => "cancelled",
        }
    }

    #[test]
    fn failure_classes() {
        assert_eq!(class(503, None), "network");
        assert_eq!(class(500, None), "network");
        assert_eq!(class(429, None), "network");
        assert_eq!(class(400, Some("invalid_grant")), "login");
        assert_eq!(class(401, None), "login");
        assert_eq!(class(403, None), "login");
        assert_eq!(class(404, None), "other");
        assert!(needs_refresh(util::now_secs() + 3600, util::now_secs()), "1 h left: refresh");
        assert!(!needs_refresh(util::now_secs() + 7 * 3600, util::now_secs()));
    }

    #[tokio::test]
    async fn unreachable_host_is_a_network_error() {
        // connect to a closed local port: a connection error, which must count as "offline", not "sign in again"
        let cl = reqwest::Client::builder().connect_timeout(Duration::from_secs(2)).build().unwrap();
        let e = cl.get("http://127.0.0.1:9/").send().await.unwrap_err();
        assert!(matches!(from_reqwest(e), AuthError::Network(_)));
    }
}
