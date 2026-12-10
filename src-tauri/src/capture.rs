//! Selection capture and in-place replacement through the system clipboard.
//!
//! Capture: snapshot clipboard -> clear -> synthesize Copy -> wait for text -> restore.
//! Replace: snapshot clipboard -> put new text -> refocus app -> synthesize Paste -> restore.
//!
//! The user's clipboard is restored afterwards (plain text and images; other
//! rich formats such as copied files cannot be restored by `arboard`).

use crate::platform::{AppInfo, Platform, PlatformError};
use std::sync::Mutex;
use std::time::{Duration, Instant};

/// One long-lived clipboard handle. On X11 the clipboard owner must stay alive
/// for pasted data to remain available, so we never drop it.
static CLIPBOARD: Mutex<Option<arboard::Clipboard>> = Mutex::new(None);

#[derive(Debug, thiserror::Error)]
pub enum CaptureError {
    #[error("clipboard unavailable: {0}")]
    Clipboard(String),
    #[error(transparent)]
    Platform(#[from] PlatformError),
}

enum Snapshot {
    Text(String),
    Image(arboard::ImageData<'static>),
    Empty,
}

fn with_clipboard<T>(f: impl FnOnce(&mut arboard::Clipboard) -> T) -> Result<T, CaptureError> {
    let mut guard = CLIPBOARD.lock().unwrap_or_else(|e| e.into_inner());
    if guard.is_none() {
        *guard = Some(arboard::Clipboard::new().map_err(|e| CaptureError::Clipboard(e.to_string()))?);
    }
    Ok(f(guard.as_mut().unwrap()))
}

fn snapshot() -> Result<Snapshot, CaptureError> {
    with_clipboard(|cb| {
        if let Ok(t) = cb.get_text() {
            Snapshot::Text(t)
        } else if let Ok(img) = cb.get_image() {
            Snapshot::Image(img.to_owned_img())
        } else {
            Snapshot::Empty
        }
    })
}

fn restore(s: Snapshot) {
    let _ = with_clipboard(|cb| match s {
        Snapshot::Text(t) => {
            let _ = cb.set_text(t);
        }
        Snapshot::Image(i) => {
            let _ = cb.set_image(i);
        }
        Snapshot::Empty => {
            let _ = cb.clear();
        }
    });
}

/// Copy the current selection in the frontmost app and return it.
/// Returns an empty string when nothing is selected.
pub fn capture_selection() -> Result<String, CaptureError> {
    let saved = snapshot()?;
    with_clipboard(|cb| cb.clear().ok())?;

    Platform::wait_for_modifiers_released(Duration::from_millis(800));
    if let Err(e) = Platform::send_copy() {
        restore(saved);
        return Err(e.into());
    }

    // Apps answer Copy asynchronously; poll briefly for the new contents.
    let start = Instant::now();
    let mut text = String::new();
    while start.elapsed() < Duration::from_millis(450) {
        std::thread::sleep(Duration::from_millis(15));
        if let Ok(Ok(t)) = with_clipboard(|cb| cb.get_text()) {
            if !t.is_empty() {
                text = t;
                break;
            }
        }
    }
    restore(saved);
    Ok(text)
}

/// Replace the selection in `app` with `text`.
pub fn replace_selection(app: &AppInfo, text: &str) -> Result<(), CaptureError> {
    let saved = snapshot()?;
    with_clipboard(|cb| cb.set_text(text.to_string()))?
        .map_err(|e| CaptureError::Clipboard(e.to_string()))?;

    Platform::activate(app);
    std::thread::sleep(Duration::from_millis(140));
    Platform::wait_for_modifiers_released(Duration::from_millis(600));
    let result = Platform::send_paste();

    // Give the target app time to read the clipboard before restoring it.
    std::thread::sleep(Duration::from_millis(350));
    restore(saved);
    result.map_err(Into::into)
}

/// Put text on the clipboard and leave it there (the "Copy" action).
pub fn copy_to_clipboard(text: &str) -> Result<(), CaptureError> {
    with_clipboard(|cb| cb.set_text(text.to_string()))?
        .map_err(|e| CaptureError::Clipboard(e.to_string()))
}
