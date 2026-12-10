import Foundation

public struct AppRule: Codable, Sendable {
    public let match: [String]
    public let label: String
    public let description: String
}

/// Mirror of shared/prompts.json, the single source of truth for both apps.
public struct PromptConfig: Codable, Sendable {
    public let version: Int
    public let base: String
    public let modes: [String: String]
    public let toneModes: [String]
    public let context: String
    public let contextToneHint: String
    public let style: String
    public let language: String
    public let fallbackLanguage: String
    public let dictionary: String
    public let alternative: String
    public let apps: [AppRule]

    public static func parse(_ data: Data) throws -> PromptConfig {
        try JSONDecoder().decode(PromptConfig.self, from: data)
    }

    /// Loads prompts.json bundled into the app / keyboard extension.
    public static func load(bundle: Bundle = .main) -> PromptConfig {
        guard let url = bundle.url(forResource: "prompts", withExtension: "json"),
              let data = try? Data(contentsOf: url), let cfg = try? parse(data) else {
            fatalError("prompts.json missing from bundle")
        }
        return cfg
    }
}

public struct PromptBuilder: Sendable {
    let cfg: PromptConfig
    public init(_ cfg: PromptConfig) { self.cfg = cfg }

    public func system(_ r: TransformRequest) -> String {
        var s = cfg.base + "\n\n"
        s += (cfg.modes[r.mode.rawValue] ?? "").replacingOccurrences(of: "{target}", with: r.translateTarget)
        let toneMode = cfg.toneModes.contains(r.mode.rawValue)
        if let c = r.context {
            s += cfg.context.replacingOccurrences(of: "{context}", with: c)
            if toneMode { s += cfg.contextToneHint }
        }
        if toneMode, let st = r.style, st != "auto", !st.isEmpty {
            s += cfg.style.replacingOccurrences(of: "{style}", with: st)
        }
        if r.mode != .translate {
            if let l = r.language {
                s += cfg.language.replacingOccurrences(of: "{language}", with: l)
            } else if let f = r.fallbackLanguage {
                s += cfg.fallbackLanguage.replacingOccurrences(of: "{language}", with: f)
            }
        }
        if !r.dictionary.isEmpty {
            s += cfg.dictionary.replacingOccurrences(of: "{words}", with: r.dictionary.joined(separator: ", "))
        }
        if r.avoid != nil { s += cfg.alternative }
        return s
    }

    public func user(_ r: TransformRequest) -> String {
        var m = ""
        if let prev = r.avoid { m += "Previous suggestion (don't repeat it):\n<previous>\n\(prev)\n</previous>\n\n" }
        return m + "<text>\n\(r.text)\n</text>"
    }

    public func context(forAppId id: String?) -> AppRule? {
        guard let id = id?.lowercased(), !id.isEmpty else { return nil }
        return cfg.apps.first { rule in rule.match.contains { id.hasPrefix($0.lowercased()) } }
    }
}

public enum OutputCleaner {
    /// Strip wrappers the model sometimes adds and keep the original's surrounding whitespace.
    public static func clean(original: String, output: String) -> String {
        var s = output.trimmingCharacters(in: .whitespacesAndNewlines)
        let o = original.trimmingCharacters(in: .whitespacesAndNewlines)
        if s.hasPrefix("```") && s.hasSuffix("```") && s.count >= 6 && !o.hasPrefix("```") {
            s = String(s.dropFirst(3))
            if let nl = s.firstIndex(of: "\n"), !s[..<nl].contains(" ") { s = String(s[s.index(after: nl)...]) }
            s = String(s.dropLast(3)).trimmingCharacters(in: .whitespacesAndNewlines)
        }
        for (open, close) in [("\"", "\""), ("“", "”"), ("<text>", "</text>")] {
            if s.count > open.count + close.count && s.hasPrefix(open) && s.hasSuffix(close) && !(o.hasPrefix(open) && o.hasSuffix(close)) {
                s = String(s.dropFirst(open.count).dropLast(close.count)).trimmingCharacters(in: .whitespacesAndNewlines)
            }
        }
        if o.isEmpty { return output }
        let lead = original.prefix { $0.isWhitespace }
        let trail = String(original.reversed().prefix { $0.isWhitespace }.reversed())
        return String(lead) + s + trail
    }
}
