//! Directory junctions through the Windows API (FSCTL_SET_REPARSE_POINT / FSCTL_GET_REPARSE_POINT), never
//! `cmd /c mklink`. Every junction is read back after it is made; a broken or wrong one is repaired; a real folder
//! that sits where the junction belongs is merged into the target (nothing is overwritten) before it is replaced.

use anyhow::{anyhow, bail, Context, Result};
use std::path::{Path, PathBuf};

const IO_REPARSE_TAG_MOUNT_POINT: u32 = 0xA000_0003;

#[derive(Debug, PartialEq, Eq)]
pub enum Outcome {
    /// it was already right
    Ok,
    Created,
    /// a broken or wrong junction was replaced
    Repaired,
    /// a real folder's contents were moved into the target first
    Merged(usize),
}

/// Make `link` a junction to `target` (created if missing). Errors are user-facing.
pub fn ensure(link: &Path, target: &Path) -> Result<Outcome> {
    let target_existed = target.is_dir();
    std::fs::create_dir_all(target).with_context(|| format!("無法建立 {}", target.display()))?;
    let target = absolute(target)?;
    match std::fs::symlink_metadata(link) {
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
            create(link, &target)?;
            Ok(Outcome::Created)
        }
        Err(e) => Err(anyhow!("無法讀取 {}：{e}", link.display())),
        Ok(md) => {
            if is_reparse_point(&md) {
                if read(link).is_some_and(|t| super::util::same_path(&t, &target)) {
                    // pointing at the right place; a target that had gone missing was just recreated
                    return Ok(if target_existed { Outcome::Ok } else { Outcome::Repaired });
                }
                std::fs::remove_dir(link).with_context(|| format!("無法移除損壞的連結 {}", link.display()))?;
                create(link, &target)?;
                Ok(Outcome::Repaired)
            } else if md.is_dir() {
                let moved = merge_into(link, &target)?;
                std::fs::remove_dir(link).with_context(|| format!("無法移除 {}", link.display()))?;
                create(link, &target)?;
                Ok(Outcome::Merged(moved))
            } else {
                bail!("{} 是檔案，不是資料夾", link.display())
            }
        }
    }
}

fn absolute(p: &Path) -> Result<PathBuf> {
    let abs = std::path::absolute(p).with_context(|| format!("無效的路徑 {}", p.display()))?;
    let s = abs.to_string_lossy();
    Ok(PathBuf::from(s.strip_prefix(r"\\?\").unwrap_or(&s).to_string()))
}

#[cfg(windows)]
fn is_reparse_point(md: &std::fs::Metadata) -> bool {
    use std::os::windows::fs::MetadataExt;
    md.file_attributes() & 0x400 != 0 // FILE_ATTRIBUTE_REPARSE_POINT
}

#[cfg(not(windows))]
fn is_reparse_point(md: &std::fs::Metadata) -> bool {
    md.file_type().is_symlink()
}

/// Move every entry of the real folder `from` into `to`; a name that exists in both stops the merge (nothing is
/// overwritten) with an error naming it.
fn merge_into(from: &Path, to: &Path) -> Result<usize> {
    let mut moved = 0;
    let mut conflicts = Vec::new();
    for e in std::fs::read_dir(from).with_context(|| format!("無法讀取 {}", from.display()))?.flatten() {
        let dest = to.join(e.file_name());
        if dest.exists() {
            conflicts.push(e.file_name().to_string_lossy().into_owned());
            continue;
        }
        std::fs::rename(e.path(), &dest).with_context(|| format!("無法把 {} 移到 {}", e.path().display(), to.display()))?;
        moved += 1;
    }
    if !conflicts.is_empty() {
        bail!("{} 是一般資料夾，裡面的 {} 和 {} 裡的同名，無法合併；請手動整理後再啟動", from.display(), conflicts.join("、"), to.display());
    }
    Ok(moved)
}

#[cfg(windows)]
fn open(path: &Path, write: bool) -> Result<windows::Win32::Foundation::HANDLE> {
    use windows::core::HSTRING;
    use windows::Win32::Foundation::{GENERIC_READ, GENERIC_WRITE};
    use windows::Win32::Storage::FileSystem::{
        CreateFileW, FILE_FLAG_BACKUP_SEMANTICS, FILE_FLAG_OPEN_REPARSE_POINT, FILE_SHARE_DELETE, FILE_SHARE_READ, FILE_SHARE_WRITE, OPEN_EXISTING,
    };
    let access = if write { GENERIC_READ.0 | GENERIC_WRITE.0 } else { GENERIC_READ.0 };
    // SAFETY: plain CreateFileW on a NUL-terminated path; the handle is closed by the caller.
    unsafe {
        CreateFileW(
            &HSTRING::from(path),
            access,
            FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
            None,
            OPEN_EXISTING,
            FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT,
            None,
        )
    }
    .map_err(|e| anyhow!("{e}"))
}

/// Create the junction (an empty folder turned into a mount-point reparse point), then read it back.
#[cfg(windows)]
pub fn create(link: &Path, target: &Path) -> Result<()> {
    use windows::Win32::Foundation::CloseHandle;
    use windows::Win32::System::Ioctl::FSCTL_SET_REPARSE_POINT;
    use windows::Win32::System::IO::DeviceIoControl;
    let target = absolute(target)?;
    std::fs::create_dir(link).with_context(|| format!("無法建立 {}", link.display()))?;
    let result = (|| -> Result<()> {
        let subst: Vec<u16> = format!(r"\??\{}", target.display()).encode_utf16().collect();
        let print: Vec<u16> = target.to_string_lossy().encode_utf16().collect();
        let path_bytes = (subst.len() + 1 + print.len() + 1) * 2;
        let data_len = 8 + path_bytes; // the four u16 offsets/lengths + PathBuffer
        let mut buf: Vec<u8> = Vec::with_capacity(8 + data_len);
        buf.extend_from_slice(&IO_REPARSE_TAG_MOUNT_POINT.to_le_bytes());
        buf.extend_from_slice(&(data_len as u16).to_le_bytes());
        buf.extend_from_slice(&0u16.to_le_bytes());
        buf.extend_from_slice(&0u16.to_le_bytes()); // SubstituteNameOffset
        buf.extend_from_slice(&((subst.len() * 2) as u16).to_le_bytes());
        buf.extend_from_slice(&(((subst.len() + 1) * 2) as u16).to_le_bytes()); // PrintNameOffset
        buf.extend_from_slice(&((print.len() * 2) as u16).to_le_bytes());
        for c in subst.iter().chain([0u16].iter()).chain(print.iter()).chain([0u16].iter()) {
            buf.extend_from_slice(&c.to_le_bytes());
        }
        if buf.len() > 16 * 1024 {
            bail!("路徑太長：{}", target.display());
        }
        let h = open(link, true)?;
        let mut returned = 0u32;
        // SAFETY: `buf` is a complete REPARSE_DATA_BUFFER for a mount point; the handle is closed right after.
        let r =
            unsafe { DeviceIoControl(h, FSCTL_SET_REPARSE_POINT, Some(buf.as_ptr().cast()), buf.len() as u32, None, 0, Some(&mut returned as *mut u32), None) };
        // SAFETY: closing the handle opened above.
        unsafe {
            let _ = CloseHandle(h);
        }
        r.map_err(|e| anyhow!("{e}"))?;
        match read(link) {
            Some(t) if super::util::same_path(&t, &target) => Ok(()),
            other => bail!("建立的連結指向 {:?}，不是 {}", other, target.display()),
        }
    })();
    if let Err(e) = result {
        let _ = std::fs::remove_dir(link);
        return Err(e.context(format!("無法建立 {} → {} 的連結", link.display(), target.display())));
    }
    Ok(())
}

/// Where a junction points (None if `link` is not a junction).
#[cfg(windows)]
pub fn read(link: &Path) -> Option<PathBuf> {
    use windows::Win32::Foundation::CloseHandle;
    use windows::Win32::System::Ioctl::FSCTL_GET_REPARSE_POINT;
    use windows::Win32::System::IO::DeviceIoControl;
    let h = open(link, false).ok()?;
    let mut buf = vec![0u8; 16 * 1024];
    let mut got = 0u32;
    // SAFETY: the output buffer is 16 KB (MAXIMUM_REPARSE_DATA_BUFFER_SIZE); the handle is closed right after.
    let r = unsafe { DeviceIoControl(h, FSCTL_GET_REPARSE_POINT, None, 0, Some(buf.as_mut_ptr().cast()), buf.len() as u32, Some(&mut got as *mut u32), None) };
    // SAFETY: closing the handle opened above.
    unsafe {
        let _ = CloseHandle(h);
    }
    r.ok()?;
    let buf = &buf[..got as usize];
    if buf.len() < 16 || u32::from_le_bytes(buf[0..4].try_into().ok()?) != IO_REPARSE_TAG_MOUNT_POINT {
        return None;
    }
    let u16_at = |i: usize| u16::from_le_bytes([buf[i], buf[i + 1]]) as usize;
    let (off, len) = (u16_at(8), u16_at(10));
    let start = 16 + off;
    let name: Vec<u16> = buf.get(start..start + len)?.as_chunks::<2>().0.iter().map(|c| u16::from_le_bytes(*c)).collect();
    let s = String::from_utf16(&name).ok()?;
    Some(PathBuf::from(s.strip_prefix(r"\??\").unwrap_or(&s)))
}

#[cfg(not(windows))]
pub fn create(_link: &Path, _target: &Path) -> Result<()> {
    bail!("junctions need Windows")
}

#[cfg(not(windows))]
pub fn read(_link: &Path) -> Option<PathBuf> {
    None
}

#[cfg(all(test, windows))]
mod tests {
    use super::*;

    #[test]
    fn create_verify_repair_and_merge() {
        let d = super::super::util::tmp_dir("junction");
        let target = d.join("shared saves");
        let link = d.join("inst").join("saves");
        std::fs::create_dir_all(d.join("inst")).unwrap();
        std::fs::create_dir_all(&target).unwrap();
        std::fs::write(target.join("world.txt"), b"w").unwrap();

        assert_eq!(ensure(&link, &target).unwrap(), Outcome::Created);
        assert!(super::super::util::same_path(&read(&link).unwrap(), &target));
        assert_eq!(std::fs::read(link.join("world.txt")).unwrap(), b"w", "the target is visible through the link");
        assert_eq!(ensure(&link, &target).unwrap(), Outcome::Ok);

        // broken: the target disappears → recreated and re-linked
        std::fs::remove_dir_all(&target).unwrap();
        assert_eq!(ensure(&link, &target).unwrap(), Outcome::Repaired);
        assert!(target.is_dir());

        // wrong target → repaired
        let other = d.join("other");
        std::fs::create_dir_all(&other).unwrap();
        std::fs::remove_dir(&link).unwrap();
        create(&link, &other).unwrap();
        assert_eq!(ensure(&link, &target).unwrap(), Outcome::Repaired);
        assert!(super::super::util::same_path(&read(&link).unwrap(), &target));
        assert!(other.is_dir(), "removing a junction never touches its old target");

        // a real folder with a world in it: merged into the target, then linked
        std::fs::remove_dir(&link).unwrap();
        std::fs::create_dir_all(link.join("New World")).unwrap();
        std::fs::write(link.join("New World").join("level.dat"), b"x").unwrap();
        assert_eq!(ensure(&link, &target).unwrap(), Outcome::Merged(1));
        assert!(target.join("New World").join("level.dat").exists());
        assert!(read(&link).is_some());

        // a conflicting name stops the merge without overwriting anything
        std::fs::remove_dir(&link).unwrap();
        std::fs::create_dir_all(link.join("New World")).unwrap();
        assert!(ensure(&link, &target).is_err());
        assert!(target.join("New World").join("level.dat").exists());
        assert!(read(&d.join("inst")).is_none(), "a plain folder is not a junction");
        let _ = std::fs::remove_dir_all(&link);
        let _ = std::fs::remove_dir_all(&d);
    }
}
