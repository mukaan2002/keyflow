//! User settings, persisted as JSON in the OS app-config directory.
//!
//! Secrets (API keys) are NOT stored here; see `secrets.rs`.

use serde::{Deserialize, Serialize};
use std::path::{Path, PathBuf};

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub enum Theme {
    System,
    Light,
    Dark,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(default)]
pub struct AiSettings {
    /// Provider id, e.g. "anthropic" or "ollama". See `ai::provider_for`.
    pub provider: String,
    /// Model id for the selected provider.
    pub model: String,
    /// Base URL for a local Ollama server (only used by the "ollama" provider).
    pub ollama_url: String,
    /// Model used by the local Ollama provider.
    pub ollama_model: String,
}

impl Default for AiSettings {
    fn default() -> Self {
        Self {
            provider: "anthropic".into(),
            model: crate::ai::anthropic::DEFAULT_MODEL.into(),
            ollama_url: "http://127.0.0.1:11434".into(),
            ollama_model: "llama3.2".into(),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(default)]
pub struct PrivacySettings {
    /// Refuse to read text when the focused control is a password / secure field.
    pub skip_secure_fields: bool,
    /// Apps where Keyflow never activates. Matched case-insensitively against the
    /// app name, bundle id (macOS) or executable name (Windows).
    pub excluded_apps: Vec<String>,
    /// Keep local, content-free usage counters (number of actions, words).
    pub collect_stats: bool,
    /// Send the app / site name to the AI so it can adapt tone.
    pub share_app_context: bool,
}

impl Default for PrivacySettings {
    fn default() -> Self {
        Self {
            skip_secure_fields: true,
            excluded_apps: vec![
                "1Password".into(),
                "Bitwarden".into(),
                "KeePassXC".into(),
                "Keychain Access".into(),
                "com.apple.keychainaccess".into(),
                "LastPass".into(),
            ],
            collect_stats: true,
            share_app_context: true,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(default)]
pub struct Settings {
    /// Global shortcut that opens the toolbar on the current selection.
    pub shortcut: String,
    /// Default writing style used for "Improve" and as a tone hint:
    /// "auto" (adapt to the app), "professional", "casual", "academic".
    pub default_style: String,
    /// Mode that runs automatically when the toolbar opens ("fix", "improve", or "none").
    pub auto_mode: String,
    /// Target language for Translate (English name, e.g. "English", "Polish").
    pub translate_target: String,
    /// Preferred UI / fallback language when detection is unsure.
    pub preferred_language: String,
    pub theme: Theme,
    pub launch_at_login: bool,
    /// Words the AI must never change (names, product terms, jargon).
    pub dictionary: Vec<String>,
    /// Per-app tone overrides: app match string -> style.
    pub app_styles: Vec<AppStyle>,
    pub ai: AiSettings,
    pub privacy: PrivacySettings,
    /// True once the user finished the first-run screen.
    pub onboarded: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct AppStyle {
    pub app: String,
    pub style: String,
}

/// Ctrl+Shift+Space on every OS (on macOS that is the Control key, not Command).
pub fn default_shortcut() -> String {
    "Ctrl+Shift+Space".into()
}

impl Default for Settings {
    fn default() -> Self {
        Self {
            shortcut: default_shortcut(),
            default_style: "auto".into(),
            auto_mode: "fix".into(),
            translate_target: "English".into(),
            preferred_language: "English".into(),
            theme: Theme::System,
            launch_at_login: false,
            dictionary: vec![],
            app_styles: vec![],
            ai: AiSettings::default(),
            privacy: PrivacySettings::default(),
            onboarded: false,
        }
    }
}

impl Settings {
    pub fn load(path: &Path) -> Settings {
        match std::fs::read_to_string(path) {
            Ok(s) => serde_json::from_str(&s).unwrap_or_else(|e| {
                log::warn!("settings file unreadable ({e}); using defaults");
                Settings::default()
            }),
            Err(_) => Settings::default(),
        }
    }

    pub fn save(&self, path: &Path) -> std::io::Result<()> {
        if let Some(dir) = path.parent() {
            std::fs::create_dir_all(dir)?;
        }
        let tmp = path.with_extension("json.tmp");
        std::fs::write(&tmp, serde_json::to_vec_pretty(self).expect("serializable"))?;
        std::fs::rename(tmp, path)
    }

    /// Style configured for a specific app, if any.
    pub fn style_for_app(&self, app: &crate::platform::AppInfo) -> Option<&str> {
        self.app_styles
            .iter()
            .find(|s| app.matches(&s.app))
            .map(|s| s.style.as_str())
    }

    pub fn is_excluded(&self, app: &crate::platform::AppInfo) -> bool {
        self.privacy.excluded_apps.iter().any(|e| app.matches(e))
    }
}

pub fn settings_path(config_dir: PathBuf) -> PathBuf {
    config_dir.join("settings.json")
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::platform::AppInfo;

    #[test]
    fn roundtrip_and_partial_files() {
        let dir = std::env::temp_dir().join(format!("kf-test-{}", uuid::Uuid::new_v4()));
        let p = settings_path(dir.clone());
        let mut s = Settings::default();
        s.dictionary.push("Keyflow".into());
        s.save(&p).unwrap();
        assert_eq!(Settings::load(&p), s);

        // Older / partial files fill missing fields with defaults.
        std::fs::write(&p, r#"{"shortcut":"Ctrl+Alt+K","privacy":{"excluded_apps":["Foo"]}}"#).unwrap();
        let s2 = Settings::load(&p);
        assert_eq!(s2.shortcut, "Ctrl+Alt+K");
        assert_eq!(s2.privacy.excluded_apps, vec!["Foo".to_string()]);
        assert!(s2.privacy.skip_secure_fields);
        assert_eq!(s2.ai.provider, "anthropic");
        std::fs::remove_dir_all(dir).ok();
    }

    #[test]
    fn exclusions_match_name_bundle_or_exe() {
        let s = Settings::default();
        let app = AppInfo { name: "1Password 8".into(), id: "com.1password.1password".into(), ..Default::default() };
        assert!(s.is_excluded(&app));
        let app = AppInfo { name: "Slack".into(), id: "slack.exe".into(), ..Default::default() };
        assert!(!s.is_excluded(&app));
    }
}
