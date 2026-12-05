//! Embeds the S1mp1e icon, version information and application manifest (assets/s1mp1e.manifest: asInvoker,
//! Windows 10/11, per-monitor DPI, long paths, the segment heap) into s1mp1e.exe with the Windows SDK's rc.exe
//! (skipped, with a warning, where no SDK is installed).

use std::path::PathBuf;

fn find_rc() -> Option<PathBuf> {
    let root = PathBuf::from(r"C:\Program Files (x86)\Windows Kits\10\bin");
    let mut versions: Vec<PathBuf> = std::fs::read_dir(&root).ok()?.flatten().map(|e| e.path()).filter(|p| p.join("x64").join("rc.exe").is_file()).collect();
    versions.sort();
    versions.pop().map(|p| p.join("x64").join("rc.exe"))
}

/// An error here (cargo always sets the variables read; the output directory is writable) fails the build with it.
fn main() -> Result<(), Box<dyn std::error::Error>> {
    println!("cargo:rerun-if-changed=assets/icon.ico");
    println!("cargo:rerun-if-changed=assets/s1mp1e.manifest");
    println!("cargo:rerun-if-changed=build.rs");
    // the sign-in app id a release is built with (core/auth.rs)
    println!("cargo:rerun-if-env-changed=S1MP1E_MSA_CLIENT_ID");
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() != Ok("windows") {
        return Ok(());
    }
    let Some(rc) = find_rc() else {
        println!("cargo:warning=rc.exe not found: s1mp1e.exe gets no embedded icon");
        return Ok(());
    };
    let out = PathBuf::from(std::env::var("OUT_DIR")?);
    let assets = PathBuf::from(std::env::var("CARGO_MANIFEST_DIR")?).join("assets");
    let icon = assets.join("icon.ico");
    let manifest = assets.join("s1mp1e.manifest");
    let ver = std::env::var("CARGO_PKG_VERSION")?;
    let nums: Vec<u32> = ver.split('.').map(|s| s.parse().unwrap_or(0)).chain(std::iter::repeat(0)).take(4).collect();
    let commas = format!("{},{},{},{}", nums[0], nums[1], nums[2], nums[3]);
    let rc_src = format!(
        r#"1 ICON "{icon}"
1 24 "{manifest}"
1 VERSIONINFO
FILEVERSION {commas}
PRODUCTVERSION {commas}
FILEOS 0x40004
FILETYPE 0x1
BEGIN
  BLOCK "StringFileInfo"
  BEGIN
    BLOCK "040404b0"
    BEGIN
      VALUE "FileDescription", "S1mp1e"
      VALUE "ProductName", "S1mp1e"
      VALUE "CompanyName", "S1mp1e"
      VALUE "LegalCopyright", "Copyright (c) 2026 tien11668899. MIT License."
      VALUE "FileVersion", "{ver}"
      VALUE "ProductVersion", "{ver}"
      VALUE "OriginalFilename", "s1mp1e.exe"
    END
  END
  BLOCK "VarFileInfo"
  BEGIN
    VALUE "Translation", 0x0404, 1200
  END
END
"#,
        icon = icon.display().to_string().replace('\\', "\\\\"),
        manifest = manifest.display().to_string().replace('\\', "\\\\"),
    );
    let rc_path = out.join("s1mp1e.rc");
    let res_path = out.join("s1mp1e.res");
    std::fs::write(&rc_path, rc_src)?;
    let ok = std::process::Command::new(&rc).arg("/nologo").arg("/fo").arg(&res_path).arg(&rc_path).status().map(|s| s.success()).unwrap_or(false);
    if ok {
        println!("cargo:rustc-link-arg-bin=s1mp1e={}", res_path.display());
        // the manifest is ours (above): the linker must not add its own
        println!("cargo:rustc-link-arg-bin=s1mp1e=/MANIFEST:NO");
    } else {
        println!("cargo:warning=rc.exe failed: s1mp1e.exe gets no embedded icon");
    }
    Ok(())
}
