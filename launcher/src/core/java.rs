//! Which Java runs a version. Auto = the managed runtime Mojang names (always right). A custom Java is used only when
//! its major version and architecture fit: LaunchWrapper (Forge 1.12.2) needs exactly Java 8; everything else needs
//! at least the version's Java and at most the newest tested one (25), on x64. Unknown = not used.

use std::path::{Path, PathBuf};

pub const MAX_TESTED: u32 = 25;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct JavaInfo {
    pub major: u32,
    pub x64: bool,
}

/// `1.8.0_51` → 8, `21.0.7` → 21, `25` → 25, `17-ea` → 17.
pub fn parse_major(v: &str) -> Option<u32> {
    let v = v.trim().trim_matches('"');
    let mut parts = v.split(['.', '_', '-', '+']);
    let first: u32 = parts.next()?.parse().ok()?;
    if first == 1 {
        parts.next()?.parse().ok()
    } else {
        Some(first)
    }
}

fn arch_is_x64(a: &str) -> bool {
    matches!(a.trim().trim_matches('"').to_ascii_lowercase().as_str(), "amd64" | "x86_64" | "x64")
}

/// From the `release` file of the Java home (`<home>\bin\javaw.exe` → `<home>\release`).
pub fn read_release(java_exe: &Path) -> Option<JavaInfo> {
    let home = java_exe.parent()?.parent()?;
    let text = std::fs::read_to_string(home.join("release")).ok()?;
    let mut major = None;
    let mut x64 = None;
    for line in text.lines() {
        if let Some(v) = line.strip_prefix("JAVA_VERSION=") {
            major = parse_major(v);
        } else if let Some(a) = line.strip_prefix("OS_ARCH=") {
            x64 = Some(arch_is_x64(a));
        }
    }
    Some(JavaInfo { major: major?, x64: x64? })
}

/// Ask the Java itself (`java -XshowSettings:properties -version`), at most 10 seconds.
pub fn probe(java_exe: &Path) -> Option<JavaInfo> {
    let console = java_exe.with_file_name("java.exe");
    let exe = if console.exists() { console } else { java_exe.to_path_buf() };
    let mut cmd = std::process::Command::new(exe);
    cmd.args(["-XshowSettings:properties", "-version"])
        .stdin(std::process::Stdio::null())
        .stdout(std::process::Stdio::piped())
        .stderr(std::process::Stdio::piped());
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        cmd.creation_flags(0x0800_0000); // CREATE_NO_WINDOW
    }
    let child = cmd.spawn().ok()?;
    let (tx, rx) = std::sync::mpsc::channel();
    let pid = child.id();
    std::thread::spawn(move || {
        let _ = tx.send(child.wait_with_output());
    });
    let out = match rx.recv_timeout(std::time::Duration::from_secs(10)) {
        Ok(Ok(o)) => o,
        _ => {
            super::game::kill_pid(pid);
            return None;
        }
    };
    let text = format!("{}{}", String::from_utf8_lossy(&out.stderr), String::from_utf8_lossy(&out.stdout));
    parse_properties(&text)
}

pub fn parse_properties(text: &str) -> Option<JavaInfo> {
    let mut major = None;
    let mut x64 = None;
    for line in text.lines() {
        let Some((k, v)) = line.split_once('=') else { continue };
        match k.trim() {
            "java.specification.version" => major = parse_major(v),
            "os.arch" => x64 = Some(arch_is_x64(v)),
            _ => {}
        }
    }
    Some(JavaInfo { major: major?, x64: x64? })
}

pub fn detect(java_exe: &Path) -> Option<JavaInfo> {
    read_release(java_exe).or_else(|| probe(java_exe))
}

/// Can this Java run a version that needs Java `required` (and LaunchWrapper or not)? The reason is user-facing.
pub fn fits(info: &JavaInfo, required: u32, launchwrapper: bool) -> Result<(), String> {
    if !info.x64 {
        return Err("這不是 64 位元的 Java".into());
    }
    if launchwrapper {
        if info.major != 8 {
            return Err(format!("Forge 1.12.2（LaunchWrapper）只能用 Java 8，選的是 Java {}", info.major));
        }
        return Ok(());
    }
    if info.major < required {
        return Err(format!("這個版本需要 Java {required} 以上，選的是 Java {}", info.major));
    }
    if info.major > MAX_TESTED {
        return Err(format!("Java {} 比測試過的最新版本（Java {MAX_TESTED}）還新", info.major));
    }
    Ok(())
}

/// The windowless launcher next to a picked `java.exe`.
pub fn windowless(exe: &Path) -> PathBuf {
    if exe.file_name().is_some_and(|n| n.eq_ignore_ascii_case("java.exe")) {
        let w = exe.with_file_name("javaw.exe");
        if w.exists() {
            return w;
        }
    }
    exe.to_path_buf()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn majors() {
        assert_eq!(parse_major("1.8.0_51"), Some(8));
        assert_eq!(parse_major("\"21.0.7\""), Some(21));
        assert_eq!(parse_major("25"), Some(25));
        assert_eq!(parse_major("17-ea"), Some(17));
        assert_eq!(parse_major("x"), None);
    }

    #[test]
    fn release_file_and_properties() {
        let d = super::super::util::tmp_dir("java");
        std::fs::create_dir_all(d.join("bin")).unwrap();
        std::fs::write(d.join("release"), "IMPLEMENTOR=\"Microsoft\"\nJAVA_VERSION=\"21.0.7\"\nOS_ARCH=\"amd64\"\n").unwrap();
        assert_eq!(read_release(&d.join("bin").join("javaw.exe")), Some(JavaInfo { major: 21, x64: true }));
        std::fs::write(d.join("release"), "JAVA_VERSION=\"1.8.0_51\"\nOS_ARCH=\"x86\"\n").unwrap();
        assert_eq!(read_release(&d.join("bin").join("javaw.exe")), Some(JavaInfo { major: 8, x64: false }));
        let _ = std::fs::remove_dir_all(&d);
        let props = "Property settings:\n    java.specification.version = 17\n    os.arch = amd64\nopenjdk version \"17.0.9\"";
        assert_eq!(parse_properties(props), Some(JavaInfo { major: 17, x64: true }));
    }

    #[test]
    fn fit_rules() {
        let j = |major, x64| JavaInfo { major, x64 };
        // LaunchWrapper (Forge 1.12.2): exactly 8
        assert!(fits(&j(8, true), 8, true).is_ok());
        assert!(fits(&j(25, true), 8, true).is_err());
        assert!(fits(&j(17, true), 8, true).is_err());
        // others: >= required and <= 25
        assert!(fits(&j(25, true), 25, false).is_ok());
        assert!(fits(&j(21, true), 25, false).is_err());
        assert!(fits(&j(21, true), 17, false).is_ok());
        assert!(fits(&j(26, true), 21, false).is_err());
        // only x64
        assert!(fits(&j(21, false), 21, false).is_err());
    }
}
