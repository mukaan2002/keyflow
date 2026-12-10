import Foundation
import NaturalLanguage

/// On-device language detection. Returns an English language name, or nil when unsure.
enum LanguageDetector {
    static func detect(_ text: String) -> String? {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard t.count >= 12 else { return nil }
        let r = NLLanguageRecognizer()
        r.processString(t)
        guard let (lang, p) = r.languageHypotheses(withMaximum: 1).first, p >= 0.6 else { return nil }
        return Locale(identifier: "en").localizedString(forLanguageCode: lang.rawValue)
    }
}
