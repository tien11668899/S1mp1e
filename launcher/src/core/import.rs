//! First run: take over what is safe from the old launcher's `%APPDATA%\S1mp1e\config.json` (read only): memory,
//! Java path, game folder, graphics API, the offline name, and the Microsoft accounts' refresh tokens — which go into
//! the DPAPI store only, never into settings.json.

use super::accounts::{self, Kind, Stored};
use super::{GraphicsApi, JavaChoice, Settings};
use std::path::{Path, PathBuf};

pub struct Imported {
    pub settings: Settings,
    pub accounts: Vec<Stored>,
    pub active: Option<String>,
}

fn undashed(uuid: &str) -> String {
    uuid.chars().filter(|c| *c != '-').collect::<String>().to_ascii_lowercase()
}

pub fn read_old_config(path: &Path, max_memory: u32) -> Option<Imported> {
    let bytes = std::fs::read(path).ok()?;
    let v: serde_json::Value = serde_json::from_slice(&bytes).ok()?;
    let s = &v["settings"];
    let mut settings = Settings::default();
    if let Some(ram) = s["ram_mb"].as_u64() {
        settings.memory_mb = super::util::clamp_memory(ram.min(u32::MAX as u64) as u32, max_memory);
    }
    if let Some(j) = s["java_path"].as_str().map(str::trim).filter(|j| !j.is_empty()) {
        settings.java = JavaChoice::Custom(PathBuf::from(j));
    }
    if let Some(d) = s["mc_path"].as_str().map(str::trim).filter(|d| !d.is_empty()) {
        let p = PathBuf::from(d);
        if p.is_absolute() {
            settings.game_dir = Some(p);
        }
    }
    settings.graphics = match s["graphics_backend"].as_str().map(|g| g.to_ascii_lowercase()) {
        Some(g) if g == "vulkan" => GraphicsApi::Vulkan,
        Some(g) if g == "opengl" => GraphicsApi::OpenGl,
        _ => GraphicsApi::Default,
    };

    let client_id = v["client_id"].as_str().unwrap_or("").trim().to_string();
    let mut list: Vec<Stored> = Vec::new();
    let candidates = v["accounts"].as_array().cloned().unwrap_or_default().into_iter().chain(v.get("account").cloned());
    for a in candidates {
        let (Some(uuid), Some(name), Some(refresh)) = (a["uuid"].as_str(), a["name"].as_str(), a["msa_refresh"].as_str()) else { continue };
        let id = undashed(uuid);
        if id.len() != 32 || refresh.trim().is_empty() || name.is_empty() || list.iter().any(|x| x.id == id) {
            continue;
        }
        list.push(Stored {
            id: id.clone(),
            name: name.to_string(),
            kind: Kind::Microsoft,
            uuid: id,
            refresh_token: refresh.trim().to_string(),
            mc_token: String::new(),
            mc_expires_at: 0,
            client_id: client_id.clone(),
            needs_login: false,
        });
    }
    let mut active = v["account"]["uuid"].as_str().map(undashed).filter(|id| list.iter().any(|a| &a.id == id));
    if let Some(name) = s["offline_name"].as_str().filter(|n| accounts::valid_offline_name(n)) {
        let acc = accounts::offline_account(name);
        if active.is_none() && list.is_empty() {
            active = Some(acc.id.clone());
        }
        list.push(acc);
    }
    if active.is_none() {
        active = list.first().map(|a| a.id.clone());
    }
    Some(Imported { settings, accounts: list, active })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn takes_only_what_is_safe() {
        let d = super::super::util::tmp_dir("import");
        let p = d.join("config.json");
        std::fs::write(
            &p,
            r#"{"client_id":"","account":{"uuid":"069a79f4-44e9-4726-a5be-fca90e38aaf5","name":"Notch","mc_token":"eyJmc-token","mc_expires_at":5,"msa_refresh":"M.C5_refresh-secret"},
                "accounts":[{"uuid":"069a79f4-44e9-4726-a5be-fca90e38aaf5","name":"Notch","mc_token":"eyJmc-token","mc_expires_at":5,"msa_refresh":"M.C5_refresh-secret"},
                            {"uuid":"11111111-2222-3333-4444-555555555555","name":"Alt","mc_token":"x","mc_expires_at":5,"msa_refresh":"M.C5_other"}],
                "settings":{"ram_mb":10240,"mc_path":"","java_path":"C:\\Java\\bin\\javaw.exe","graphics_backend":"vulkan","offline_name":"Player","version":"26.3"},
                "downloaded_mods":{}}"#,
        )
        .unwrap();
        let before = std::fs::read(&p).unwrap();
        let imp = read_old_config(&p, 15360).unwrap();
        assert_eq!(std::fs::read(&p).unwrap(), before, "read only");
        assert_eq!(imp.settings.memory_mb, 10240);
        assert_eq!(imp.settings.java, JavaChoice::Custom(PathBuf::from(r"C:\Java\bin\javaw.exe")));
        assert_eq!(imp.settings.graphics, GraphicsApi::Vulkan);
        assert_eq!(imp.settings.game_dir, None);
        let json = serde_json::to_string(&imp.settings).unwrap();
        assert!(!json.contains("M.C5") && !json.contains("eyJ"), "no token in settings: {json}");
        assert_eq!(imp.accounts.len(), 3);
        assert_eq!(imp.active.as_deref(), Some("069a79f444e94726a5befca90e38aaf5"));
        let notch = &imp.accounts[0];
        assert_eq!(notch.refresh_token, "M.C5_refresh-secret");
        assert!(notch.mc_token.is_empty(), "only the refresh token is taken");
        assert!(imp.accounts.iter().any(|a| a.kind == Kind::Offline && a.name == "Player"));
        assert!(read_old_config(&d.join("missing.json"), 15360).is_none());
        let _ = std::fs::remove_dir_all(&d);
    }
}
