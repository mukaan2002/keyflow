//! Local, offline language detection (no text leaves the machine for this).

use serde::Serialize;

#[derive(Debug, Clone, Serialize, PartialEq)]
pub struct Detected {
    /// English name, e.g. "Polish".
    pub name: String,
    /// ISO 639-3 code, e.g. "pol".
    pub code: String,
    pub confident: bool,
}

pub fn detect(text: &str) -> Option<Detected> {
    let info = whatlang::detect(text)?;
    let words = text.split_whitespace().count();
    Some(Detected {
        name: info.lang().eng_name().to_string(),
        code: info.lang().code().to_string(),
        // whatlang is unreliable on a handful of words; let the model decide then.
        confident: info.is_reliable() && words >= 3,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn detects_common_languages() {
        let pl = detect("Dzień dobry, chciałbym umówić spotkanie na przyszły tydzień w sprawie projektu.").unwrap();
        assert_eq!(pl.name, "Polish");
        assert!(pl.confident);
        let tr = detect("Merhaba, yarınki toplantı için hazırladığım sunumu ekte gönderiyorum.").unwrap();
        assert_eq!(tr.name, "Turkish");
        let en = detect("Hey can you send me the report by tomorrow morning please").unwrap();
        assert_eq!(en.name, "English");
    }

    #[test]
    fn short_text_is_not_confident() {
        if let Some(d) = detect("ok") {
            assert!(!d.confident);
        }
    }
}
