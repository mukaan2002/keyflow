import Foundation

public enum Mode: String, CaseIterable, Sendable {
    case fix, improve, professional, casual, academic, shorten, expand, translate, native

    public var label: String {
        switch self {
        case .fix: return "Fix"
        case .improve: return "Improve"
        case .professional: return "Professional"
        case .casual: return "Friendly"
        case .academic: return "Academic"
        case .shorten: return "Shorten"
        case .expand: return "Expand"
        case .translate: return "Translate"
        case .native: return "Native speaker"
        }
    }

    /** Shown under "Tone" in the AI bar. */
    public static let tones: [Mode] = [.professional, .casual, .academic, .native, .expand]
}

public struct TransformRequest: Sendable {
    public var mode: Mode
    public var text: String
    /// Detected language name, e.g. "Polish"; nil when unsure.
    public var language: String?
    /// Language to assume when detection is unsure.
    public var fallbackLanguage: String?
    public var translateTarget: String
    /// Where the user is writing, e.g. "an email (...)".
    public var context: String?
    /// "auto", "professional", "casual" or "academic".
    public var style: String?
    public var dictionary: [String]
    /// Previous suggestion the user wants an alternative to.
    public var avoid: String?

    public init(mode: Mode, text: String, language: String? = nil, fallbackLanguage: String? = nil,
                translateTarget: String = "English", context: String? = nil, style: String? = nil,
                dictionary: [String] = [], avoid: String? = nil) {
        self.mode = mode; self.text = text; self.language = language; self.fallbackLanguage = fallbackLanguage
        self.translateTarget = translateTarget; self.context = context; self.style = style
        self.dictionary = dictionary; self.avoid = avoid
    }
}

public enum AIError: LocalizedError, Equatable {
    case missingKey, unauthorized, rateLimited, overloaded, refused, cancelled
    case network(String)
    case api(String)

    public var errorDescription: String? {
        switch self {
        case .missingKey: return "Add your Claude API key in the Keyflow app to start."
        case .unauthorized: return "Your API key was rejected. Check it in the Keyflow app."
        case .rateLimited: return "Too many requests. Try again in a moment."
        case .overloaded: return "Claude is busy right now. Try again in a moment."
        case .refused: return "Claude declined to rewrite this text."
        case .cancelled: return "Cancelled."
        case .network(let d): return "No connection to Claude. \(d)"
        case .api(let d): return d
        }
    }
}
