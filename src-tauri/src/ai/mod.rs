//! Pluggable AI layer.
//!
//! `AiProvider` is the only interface the rest of the app sees. To add a model
//! vendor, implement it in a new module and register it in `provider_for`.

pub mod anthropic;
pub mod ollama;
pub mod prompts;

use async_trait::async_trait;
use serde::{Deserialize, Serialize};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;

#[derive(Debug, Clone, Copy, Default, Serialize, Deserialize, PartialEq, Eq, Hash)]
#[serde(rename_all = "lowercase")]
pub enum Mode {
    #[default]
    Fix,
    Improve,
    Professional,
    Casual,
    Academic,
    Shorten,
    Expand,
    Translate,
    Native,
}

impl Mode {
    pub fn as_str(&self) -> &'static str {
        match self {
            Mode::Fix => "fix",
            Mode::Improve => "improve",
            Mode::Professional => "professional",
            Mode::Casual => "casual",
            Mode::Academic => "academic",
            Mode::Shorten => "shorten",
            Mode::Expand => "expand",
            Mode::Translate => "translate",
            Mode::Native => "native",
        }
    }
}

/// Everything a provider needs to transform one selection.
#[derive(Debug, Clone, Default)]
pub struct TransformRequest {
    pub mode: Mode,
    pub text: String,
    /// Detected language name, e.g. "Polish" (None when unsure).
    pub language: Option<String>,
    /// Language to assume when detection is unsure (user's preferred language).
    pub fallback_language: Option<String>,
    pub translate_target: String,
    /// Where the user is writing, e.g. "Slack (concise workplace chat)".
    pub context: Option<String>,
    /// Tone to lean towards for Fix/Improve, e.g. "professional".
    pub style: Option<String>,
    /// Words that must be kept verbatim.
    pub dictionary: Vec<String>,
    /// A previous answer the user asked an alternative to.
    pub avoid: Option<String>,
}

/// Cancels an in-flight request when the user starts a newer one.
#[derive(Clone)]
pub struct CancelToken {
    current: Arc<AtomicU64>,
    mine: u64,
}

impl CancelToken {
    pub fn new(current: Arc<AtomicU64>) -> Self {
        let mine = current.fetch_add(1, Ordering::SeqCst) + 1;
        Self { current, mine }
    }
    pub fn is_cancelled(&self) -> bool {
        self.current.load(Ordering::SeqCst) != self.mine
    }
}

/// Streaming callbacks from a provider.
pub enum StreamUpdate<'a> {
    /// Append text.
    Delta(&'a str),
    /// Discard everything streamed so far (e.g. a server-side fallback restarted the answer).
    Reset,
}

#[derive(Debug, thiserror::Error)]
pub enum AiError {
    #[error("Add your API key in Keyflow Settings to start.")]
    MissingKey,
    #[error("The API key was rejected. Check it in Settings.")]
    Unauthorized,
    #[error("Rate limited by the AI provider. Try again in a moment.")]
    RateLimited,
    #[error("The AI service is overloaded. Try again in a moment.")]
    Overloaded,
    #[error("The model declined to rewrite this text.")]
    Refused,
    #[error("Can't reach the AI service: {0}")]
    Network(String),
    #[error("{0}")]
    Api(String),
    #[error("cancelled")]
    Cancelled,
}

#[async_trait]
pub trait AiProvider: Send + Sync {
    /// Stream the transformed text. Returns the full final text.
    async fn transform(
        &self,
        req: &TransformRequest,
        cancel: &CancelToken,
        on_update: &mut (dyn for<'a> FnMut(StreamUpdate<'a>) + Send),
    ) -> Result<String, AiError>;
}

/// Build the provider configured in settings.
pub fn provider_for(
    settings: &crate::settings::AiSettings,
    api_key: Option<String>,
) -> Result<Box<dyn AiProvider>, AiError> {
    match settings.provider.as_str() {
        "ollama" => Ok(Box::new(ollama::Ollama::new(
            settings.ollama_url.clone(),
            settings.ollama_model.clone(),
        ))),
        _ => {
            let key = api_key.filter(|k| !k.trim().is_empty()).ok_or(AiError::MissingKey)?;
            Ok(Box::new(anthropic::Anthropic::new(key, settings.model.clone())))
        }
    }
}

/// Keep the selection's leading/trailing whitespace (e.g. a trailing newline)
/// so pasting doesn't glue paragraphs together.
pub fn reattach_whitespace(original: &str, output: &str) -> String {
    let lead_len = original.len() - original.trim_start().len();
    let trail_len = original.len() - original.trim_end().len();
    let core = output.trim();
    if original.trim().is_empty() {
        return output.to_string();
    }
    format!("{}{}{}", &original[..lead_len], core, &original[original.len() - trail_len..])
}

/// Models sometimes wrap answers in quotes or a code fence despite instructions.
pub fn clean_output(original: &str, output: &str) -> String {
    let mut s = output.trim();
    if s.starts_with("```") && s.ends_with("```") && s.len() >= 6 && !original.trim_start().starts_with("```") {
        s = s.trim_start_matches("```");
        // drop an optional language tag on the first line
        if let Some(nl) = s.find('\n') {
            if !s[..nl].contains(' ') {
                s = &s[nl + 1..];
            }
        }
        s = s.trim_end_matches("```").trim();
    }
    for (open, close) in [("\"", "\""), ("“", "”"), ("<text>", "</text>")] {
        let o = original.trim();
        if s.starts_with(open) && s.ends_with(close) && s.len() > open.len() + close.len()
            && !(o.starts_with(open) && o.ends_with(close))
        {
            s = s[open.len()..s.len() - close.len()].trim();
        }
    }
    reattach_whitespace(original, s)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn whitespace_is_preserved() {
        assert_eq!(reattach_whitespace("  helo world\n", "Hello world."), "  Hello world.\n");
        assert_eq!(reattach_whitespace("x", "  y  "), "y");
    }

    #[test]
    fn strips_wrappers_only_when_not_in_original() {
        assert_eq!(clean_output("hi there", "\"Hi there.\""), "Hi there.");
        assert_eq!(clean_output("\"quoted\"", "\"Quoted.\""), "\"Quoted.\"");
        assert_eq!(clean_output("a b", "```\nA b.\n```"), "A b.");
        assert_eq!(clean_output("a b", "<text>A b.</text>"), "A b.");
    }

    #[test]
    fn cancel_token_supersedes() {
        let c = Arc::new(AtomicU64::new(0));
        let a = CancelToken::new(c.clone());
        assert!(!a.is_cancelled());
        let b = CancelToken::new(c);
        assert!(a.is_cancelled());
        assert!(!b.is_cancelled());
    }
}
