//! Test switches: `S1MP1E_*` environment variables that put the UI into a state for screenshots, frame recordings or
//! comparisons with iOS, without the core (S1MP1E_FAKE, S1MP1E_SHOT, S1MP1E_OPEN, S1MP1E_SEQ, …; main.rs lists them).
//!
//! Only builds with the `devtools` feature read them (`cargo build --features devtools`). A release build sees none of
//! them, so nothing in a player's environment can change what the launcher does. The one switch every build reads is
//! `S1MP1E_BACKEND` (dx12 | vulkan | warp), for a graphics driver that misbehaves.
//!
//! `S1MP1E_GPU_FAIL` = init | frame | timeout makes the GPU renderer fail the way a player's might (refused at start,
//! a device error after a second, no frame ever ready), to check that Windows' software renderer takes over.
//! `S1MP1E_LIGHTMODE` draws the software renderer's light frame on the GPU, `S1MP1E_FRAMELOG=<file>` sums up the time
//! between frames there at the end.

/// The switch's value in a `devtools` build; always None otherwise.
pub fn var(name: &str) -> Option<String> {
    if cfg!(feature = "devtools") {
        std::env::var(name).ok()
    } else {
        None
    }
}

/// The switch is set (any value) in a `devtools` build.
pub fn on(name: &str) -> bool {
    var(name).is_some()
}
