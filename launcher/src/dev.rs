//! Test switches: `S1MP1E_*` environment variables that put the UI into a state for screenshots, frame recordings or
//! comparisons with iOS, without the core (S1MP1E_FAKE, S1MP1E_SHOT, S1MP1E_OPEN, S1MP1E_SEQ, …; main.rs lists them).
//!
//! Only builds with the `devtools` feature read them (`cargo build --features devtools`). A release build sees none of
//! them, so nothing in a player's environment can change what the launcher does. The one switch every build reads is
//! `S1MP1E_BACKEND` (dx12 | vulkan), for a graphics driver that misbehaves.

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
