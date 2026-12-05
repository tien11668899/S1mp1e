//! Windows DPAPI (CryptProtectData / CryptUnprotectData, user scope, never shows UI). The only place secrets are
//! stored: the account store and the developer's signing key.

use anyhow::{anyhow, Result};

#[cfg(windows)]
pub fn protect(data: &[u8], entropy: &[u8]) -> Result<Vec<u8>> {
    use windows::Win32::Foundation::{LocalFree, HLOCAL};
    use windows::Win32::Security::Cryptography::{CryptProtectData, CRYPTPROTECT_UI_FORBIDDEN, CRYPT_INTEGER_BLOB};
    let input = CRYPT_INTEGER_BLOB { cbData: data.len() as u32, pbData: data.as_ptr() as *mut u8 };
    let ent = CRYPT_INTEGER_BLOB { cbData: entropy.len() as u32, pbData: entropy.as_ptr() as *mut u8 };
    let mut out = CRYPT_INTEGER_BLOB::default();
    // SAFETY: the input blobs point at live slices for the duration of the call; the output is LocalAlloc'd by the
    // API and freed below after copying.
    unsafe {
        CryptProtectData(&input, windows::core::w!("S1mp1e"), Some(&ent as *const CRYPT_INTEGER_BLOB), None, None, CRYPTPROTECT_UI_FORBIDDEN, &mut out)
            .map_err(|e| anyhow!("CryptProtectData: {e}"))?;
        let bytes = std::slice::from_raw_parts(out.pbData, out.cbData as usize).to_vec();
        let _ = LocalFree(HLOCAL(out.pbData as *mut std::ffi::c_void));
        Ok(bytes)
    }
}

#[cfg(windows)]
pub fn unprotect(blob: &[u8], entropy: &[u8]) -> Result<Vec<u8>> {
    use windows::Win32::Foundation::{LocalFree, HLOCAL};
    use windows::Win32::Security::Cryptography::{CryptUnprotectData, CRYPTPROTECT_UI_FORBIDDEN, CRYPT_INTEGER_BLOB};
    let input = CRYPT_INTEGER_BLOB { cbData: blob.len() as u32, pbData: blob.as_ptr() as *mut u8 };
    let ent = CRYPT_INTEGER_BLOB { cbData: entropy.len() as u32, pbData: entropy.as_ptr() as *mut u8 };
    let mut out = CRYPT_INTEGER_BLOB::default();
    // SAFETY: as in `protect`; the plaintext buffer is zeroed before it is freed.
    unsafe {
        CryptUnprotectData(&input, None, Some(&ent as *const CRYPT_INTEGER_BLOB), None, None, CRYPTPROTECT_UI_FORBIDDEN, &mut out)
            .map_err(|e| anyhow!("CryptUnprotectData: {e}"))?;
        let bytes = std::slice::from_raw_parts(out.pbData, out.cbData as usize).to_vec();
        std::ptr::write_bytes(out.pbData, 0, out.cbData as usize);
        let _ = LocalFree(HLOCAL(out.pbData as *mut std::ffi::c_void));
        Ok(bytes)
    }
}

#[cfg(not(windows))]
pub fn protect(_data: &[u8], _entropy: &[u8]) -> Result<Vec<u8>> {
    Err(anyhow!("DPAPI is only available on Windows"))
}

#[cfg(not(windows))]
pub fn unprotect(_blob: &[u8], _entropy: &[u8]) -> Result<Vec<u8>> {
    Err(anyhow!("DPAPI is only available on Windows"))
}

#[cfg(all(test, windows))]
mod tests {
    use super::*;

    #[test]
    fn round_trip_and_tamper() {
        let secret = b"refresh-token-\x00\xff-value";
        let blob = protect(secret, b"entropy-a").unwrap();
        assert!(!blob.windows(secret.len()).any(|w| w == secret), "ciphertext must not contain the plaintext");
        assert_eq!(unprotect(&blob, b"entropy-a").unwrap(), secret);
        assert!(unprotect(&blob, b"entropy-b").is_err(), "other entropy must fail");
        let mut bad = blob.clone();
        let n = bad.len();
        bad[n - 5] ^= 0x55;
        assert!(unprotect(&bad, b"entropy-a").is_err(), "a tampered blob must fail");
        assert_eq!(unprotect(&protect(b"", b"e").unwrap(), b"e").unwrap(), b"");
    }
}
