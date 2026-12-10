//! Linux (X11) best-effort backend using `xdotool`. Not an MVP target; it
//! exists so the full pipeline can be exercised in CI / headless tests.

use super::{AppInfo, PlatformError};
use std::process::Command;

fn xdotool(args: &[&str]) -> Option<String> {
    let out = Command::new("xdotool").args(args).output().ok()?;
    out.status.success().then(|| String::from_utf8_lossy(&out.stdout).trim().to_string())
}

pub fn accessibility_trusted(_prompt: bool) -> bool {
    true
}

pub fn open_accessibility_settings() {}

/// No portable secure-field signal on X11 without AT-SPI; report false.
pub fn focused_element_is_secure() -> bool {
    false
}

pub fn frontmost_app() -> AppInfo {
    let mut info = AppInfo::default();
    let Some(win) = xdotool(&["getactivewindow"]) else { return info };
    info.handle = win.parse().unwrap_or(0);
    info.window_title = xdotool(&["getwindowname", &win]).unwrap_or_default();
    if let Some(pid) = xdotool(&["getwindowpid", &win]) {
        let comm = std::fs::read_to_string(format!("/proc/{pid}/comm")).unwrap_or_default();
        info.name = comm.trim().to_string();
        info.id = info.name.to_lowercase();
    }
    info
}

pub fn modifiers_down() -> bool {
    false // `--clearmodifiers` below handles held keys.
}

pub fn send_shortcut(key: char) -> Result<(), PlatformError> {
    let combo = format!("ctrl+{key}");
    xdotool(&["key", "--clearmodifiers", &combo])
        .map(|_| ())
        .ok_or_else(|| PlatformError::Input("xdotool not available".into()))
}

pub fn activate(app: &AppInfo) {
    if app.handle != 0 {
        let id = app.handle.to_string();
        let _ = xdotool(&["windowactivate", "--sync", &id]);
    }
}
