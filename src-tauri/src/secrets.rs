//! API keys live in the OS credential store (macOS Keychain, Windows
//! Credential Manager). On other platforms they fall back to a 0600 file.
//! `ANTHROPIC_API_KEY` in the environment is honoured for development.

const SERVICE: &str = "app.keyflow.desktop";
const ACCOUNT: &str = "anthropic-api-key";

#[cfg(any(target_os = "macos", target_os = "windows"))]
mod store {
    use super::*;
    fn entry() -> Option<keyring::Entry> {
        keyring::Entry::new(SERVICE, ACCOUNT).ok()
    }
    pub fn get(_dir: &std::path::Path) -> Option<String> {
        entry()?.get_password().ok()
    }
    pub fn set(_dir: &std::path::Path, key: Option<&str>) -> Result<(), String> {
        let e = entry().ok_or("credential store unavailable")?;
        match key {
            Some(k) => e.set_password(k).map_err(|e| e.to_string()),
            None => match e.delete_credential() {
                Ok(()) | Err(keyring::Error::NoEntry) => Ok(()),
                Err(e) => Err(e.to_string()),
            },
        }
    }
}

#[cfg(not(any(target_os = "macos", target_os = "windows")))]
mod store {
    use super::*;
    fn path(dir: &std::path::Path) -> std::path::PathBuf {
        dir.join(format!("{SERVICE}.{ACCOUNT}"))
    }
    pub fn get(dir: &std::path::Path) -> Option<String> {
        std::fs::read_to_string(path(dir)).ok().map(|s| s.trim().to_string())
    }
    pub fn set(dir: &std::path::Path, key: Option<&str>) -> Result<(), String> {
        let p = path(dir);
        match key {
            Some(k) => {
                std::fs::create_dir_all(dir).map_err(|e| e.to_string())?;
                std::fs::write(&p, k).map_err(|e| e.to_string())?;
                #[cfg(unix)]
                {
                    use std::os::unix::fs::PermissionsExt;
                    let _ = std::fs::set_permissions(&p, std::fs::Permissions::from_mode(0o600));
                }
                Ok(())
            }
            None => {
                let _ = std::fs::remove_file(p);
                Ok(())
            }
        }
    }
}

#[derive(serde::Serialize)]
pub struct KeyStatus {
    pub present: bool,
    /// "keychain", "environment" or "none".
    pub source: &'static str,
    /// Last 4 characters, for recognition only.
    pub hint: Option<String>,
}

pub fn get_api_key(dir: &std::path::Path) -> Option<String> {
    store::get(dir)
        .filter(|k| !k.is_empty())
        .or_else(|| std::env::var("ANTHROPIC_API_KEY").ok().filter(|k| !k.is_empty()))
}

pub fn set_api_key(dir: &std::path::Path, key: Option<&str>) -> Result<(), String> {
    store::set(dir, key.map(str::trim).filter(|k| !k.is_empty()))
}

pub fn status(dir: &std::path::Path) -> KeyStatus {
    let hint = |k: &str| k.chars().rev().take(4).collect::<Vec<_>>().into_iter().rev().collect::<String>();
    if let Some(k) = store::get(dir).filter(|k| !k.is_empty()) {
        KeyStatus { present: true, source: "keychain", hint: Some(hint(&k)) }
    } else if let Ok(k) = std::env::var("ANTHROPIC_API_KEY") {
        KeyStatus { present: !k.is_empty(), source: "environment", hint: Some(hint(&k)) }
    } else {
        KeyStatus { present: false, source: "none", hint: None }
    }
}
