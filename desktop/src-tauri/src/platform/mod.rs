//! OS integration layer.
//!
//! Every OS module exposes the same free functions; `Platform` is the single
//! entry point the rest of the app uses. Adding an OS means adding one module
//! that implements these functions.

use serde::Serialize;
use std::time::Duration;

#[cfg(target_os = "linux")]
mod linux;
#[cfg(target_os = "macos")]
mod macos;
#[cfg(target_os = "windows")]
mod windows;

#[cfg(target_os = "linux")]
use linux as os;
#[cfg(target_os = "macos")]
use macos as os;
#[cfg(target_os = "windows")]
use windows as os;

/// The app the user was typing in when they pressed the shortcut.
#[derive(Debug, Clone, Default, Serialize, PartialEq)]
pub struct AppInfo {
    /// Human-readable name ("Slack", "Google Chrome").
    pub name: String,
    /// Bundle id on macOS ("com.tinyspeck.slackmacgap"), exe name on Windows ("slack.exe").
    pub id: String,
    /// Title of the focused window, used to detect sites like Gmail in a browser.
    pub window_title: String,
    /// OS process id (macOS / Linux) or HWND (Windows) used to give focus back.
    #[serde(skip)]
    pub handle: i64,
}

impl AppInfo {
    /// Case-insensitive substring match against the app name or id.
    pub fn matches(&self, pattern: &str) -> bool {
        let p = pattern.trim().to_lowercase();
        if p.is_empty() {
            return false;
        }
        self.name.to_lowercase().contains(&p) || self.id.to_lowercase().contains(&p)
    }
}

#[derive(Debug, thiserror::Error)]
pub enum PlatformError {
    #[error("Keyflow needs Accessibility permission to read and replace selected text")]
    NotTrusted,
    #[error("could not send keystroke: {0}")]
    Input(String),
}

pub struct Platform;

impl Platform {
    pub fn frontmost_app() -> AppInfo {
        os::frontmost_app()
    }

    /// True when the focused control is a password / secure-entry field.
    pub fn focused_element_is_secure() -> bool {
        os::focused_element_is_secure()
    }

    /// Whether the OS lets us read the focused element and synthesize keystrokes.
    pub fn accessibility_trusted(prompt: bool) -> bool {
        os::accessibility_trusted(prompt)
    }

    pub fn open_accessibility_settings() {
        os::open_accessibility_settings()
    }

    /// The shortcut fires while the user still holds Ctrl/Shift; synthesizing
    /// Ctrl+C at that moment would become Ctrl+Shift+C. Wait until released.
    pub fn wait_for_modifiers_released(timeout: Duration) {
        let start = std::time::Instant::now();
        while os::modifiers_down() && start.elapsed() < timeout {
            std::thread::sleep(Duration::from_millis(10));
        }
    }

    pub fn send_copy() -> Result<(), PlatformError> {
        os::send_shortcut('c')
    }

    pub fn send_paste() -> Result<(), PlatformError> {
        os::send_shortcut('v')
    }

    /// Native undo in the target app (Cmd+Z / Ctrl+Z).
    pub fn send_undo() -> Result<(), PlatformError> {
        os::send_shortcut('z')
    }

    /// Bring the original app back to the front before pasting.
    pub fn activate(app: &AppInfo) {
        os::activate(app)
    }
}
