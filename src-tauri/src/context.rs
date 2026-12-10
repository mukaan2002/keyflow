//! Context awareness: infer where the user is writing from the frontmost app
//! and window title, so the AI can match the expected tone.

use crate::platform::AppInfo;
use serde::Serialize;

#[derive(Debug, Clone, Serialize, PartialEq)]
pub struct WritingContext {
    /// Short label shown in the toolbar ("Gmail", "Slack").
    pub label: String,
    /// Description given to the AI.
    pub description: String,
}

struct Rule {
    /// Matched against the window title (sites inside a browser).
    title: &'static [&'static str],
    /// Matched against app name / bundle id / exe.
    app: &'static [&'static str],
    label: &'static str,
    description: &'static str,
}

const RULES: &[Rule] = &[
    Rule { title: &["gmail", "outlook", "proton mail"], app: &["com.apple.mail", "outlook", "thunderbird", "spark", "airmail"], label: "Email", description: "an email (clear, natural and appropriately professional)" },
    Rule { title: &["linkedin"], app: &[], label: "LinkedIn", description: "LinkedIn (business-oriented, professional networking)" },
    Rule { title: &["whatsapp", "messenger", "telegram"], app: &["whatsapp", "telegram", "signal", "com.apple.mobilesms", "messages", "messenger", "discord"], label: "Chat", description: "a personal chat app (casual and conversational)" },
    Rule { title: &["slack", "microsoft teams"], app: &["slack", "teams", "com.microsoft.teams"], label: "Slack", description: "a workplace chat (concise, friendly, professional)" },
    Rule { title: &["google docs", "notion"], app: &["winword", "microsoft word", "com.microsoft.word", "pages", "notion", "obsidian"], label: "Document", description: "a document (well-structured, professional or academic)" },
    Rule { title: &["x.com", "twitter", "reddit"], app: &[], label: "Social", description: "a social media post (natural, engaging)" },
    Rule { title: &["jira", "github", "gitlab", "linear"], app: &[], label: "Work tracker", description: "an issue tracker or code review (precise, technical, concise)" },
];

pub fn detect(app: &AppInfo) -> Option<WritingContext> {
    let title = app.window_title.to_lowercase();
    let name = app.name.to_lowercase();
    let id = app.id.to_lowercase();
    for r in RULES {
        let hit = r.title.iter().any(|t| title.contains(t))
            || r.app.iter().any(|a| name.contains(a) || id.contains(a));
        if hit {
            let label = if r.label == "Slack" && (title.contains("teams") || name.contains("teams")) {
                "Teams"
            } else {
                r.label
            };
            return Some(WritingContext { label: label.into(), description: r.description.into() });
        }
    }
    if app.name.is_empty() {
        None
    } else {
        Some(WritingContext { label: app.name.clone(), description: format!("the app \"{}\"", app.name) })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn app(name: &str, id: &str, title: &str) -> AppInfo {
        AppInfo { name: name.into(), id: id.into(), window_title: title.into(), handle: 0 }
    }

    #[test]
    fn browser_sites_by_title() {
        assert_eq!(detect(&app("Google Chrome", "com.google.Chrome", "Inbox (3) - me@x.com - Gmail")).unwrap().label, "Email");
        assert_eq!(detect(&app("Arc", "company.thebrowser.Browser", "Feed | LinkedIn")).unwrap().label, "LinkedIn");
        assert_eq!(detect(&app("msedge", "msedge.exe", "WhatsApp - Personal - Microsoft Edge")).unwrap().label, "Chat");
    }

    #[test]
    fn native_apps() {
        assert_eq!(detect(&app("Slack", "com.tinyspeck.slackmacgap", "general")).unwrap().label, "Slack");
        assert_eq!(detect(&app("WINWORD", "winword.exe", "Thesis.docx - Word")).unwrap().label, "Document");
        assert_eq!(detect(&app("TextEdit", "com.apple.TextEdit", "Untitled")).unwrap().label, "TextEdit");
    }
}
