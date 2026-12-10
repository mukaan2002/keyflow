import Foundation
import Security
import KeyflowCore

/// Settings and the API key, shared by the app and the keyboard through an App Group and a shared Keychain group.
enum SharedStore {
    /// From Info.plist (group.$(KEYFLOW_ID)), so changing KEYFLOW_ID in project.yml is enough.
    static let appGroup = Bundle.main.object(forInfoDictionaryKey: "KeyflowAppGroup") as? String ?? "group.com.example.keyflow"
    static let defaults = UserDefaults(suiteName: appGroup) ?? .standard

    // MARK: Settings
    static var model: String {
        get { defaults.string(forKey: "model") ?? ClaudeClient.defaultModel }
        set { defaults.set(newValue, forKey: "model") }
    }
    /// "auto", "professional", "casual" or "academic".
    static var defaultStyle: String {
        get { defaults.string(forKey: "defaultStyle") ?? "auto" }
        set { defaults.set(newValue, forKey: "defaultStyle") }
    }
    /// Mode behind the ✦ button: fix or improve.
    static var sparkMode: Mode {
        get { Mode(rawValue: defaults.string(forKey: "sparkMode") ?? "fix") ?? .fix }
        set { defaults.set(newValue.rawValue, forKey: "sparkMode") }
    }
    static var translateTarget: String {
        get { defaults.string(forKey: "translateTarget") ?? "English" }
        set { defaults.set(newValue, forKey: "translateTarget") }
    }
    /// Language to assume when detection is unsure; "" means none.
    static var preferredLanguage: String {
        get { defaults.string(forKey: "preferredLanguage") ?? "" }
        set { defaults.set(newValue, forKey: "preferredLanguage") }
    }
    static var dictionary: [String] {
        get { defaults.stringArray(forKey: "dictionary") ?? [] }
        set { defaults.set(newValue, forKey: "dictionary") }
    }
    static var collectStats: Bool {
        get { defaults.object(forKey: "collectStats") as? Bool ?? true }
        set { defaults.set(newValue, forKey: "collectStats") }
    }
    static var haptics: Bool {
        get { defaults.object(forKey: "haptics") as? Bool ?? true }
        set { defaults.set(newValue, forKey: "haptics") }
    }
    static var keySound: Bool {
        get { defaults.object(forKey: "keySound") as? Bool ?? true }
        set { defaults.set(newValue, forKey: "keySound") }
    }

    static let languages = ["English", "Polish", "Turkish", "German", "French", "Spanish", "Italian", "Portuguese",
                            "Dutch", "Ukrainian", "Russian", "Arabic", "Chinese", "Japanese", "Korean", "Hindi"]

    // MARK: Statistics (counts only, never text)
    static var replacements: Int { defaults.integer(forKey: "stat.replacements") }
    static var wordsImproved: Int { defaults.integer(forKey: "stat.words") }
    static func runs(_ m: Mode) -> Int { defaults.integer(forKey: "stat.runs.\(m.rawValue)") }

    static func recordRun(_ m: Mode) {
        guard collectStats else { return }
        defaults.set(runs(m) + 1, forKey: "stat.runs.\(m.rawValue)")
    }
    static func recordReplace(words: Int) {
        guard collectStats else { return }
        defaults.set(replacements + 1, forKey: "stat.replacements")
        defaults.set(wordsImproved + words, forKey: "stat.words")
    }
    static func resetStats() {
        for k in defaults.dictionaryRepresentation().keys where k.hasPrefix("stat.") { defaults.removeObject(forKey: k) }
    }

    // MARK: API key in the shared Keychain
    private static let service = "app.keyflow.apikey"
    /// Set from the Info.plist key KeyflowKeychainGroup, which holds $(AppIdentifierPrefix)app.keyflow.shared.
    private static var accessGroup: String? { Bundle.main.object(forInfoDictionaryKey: "KeyflowKeychainGroup") as? String }

    private static func query() -> [String: Any] {
        var q: [String: Any] = [kSecClass as String: kSecClassGenericPassword,
                                kSecAttrService as String: service,
                                kSecAttrAccount as String: "claude"]
        if let g = accessGroup, !g.isEmpty { q[kSecAttrAccessGroup as String] = g }
        return q
    }

    static var apiKey: String? {
        var q = query()
        q[kSecReturnData as String] = true
        q[kSecMatchLimit as String] = kSecMatchLimitOne
        var out: AnyObject?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess, let d = out as? Data else {
            return ProcessInfo.processInfo.environment["ANTHROPIC_API_KEY"]
        }
        return String(data: d, encoding: .utf8)
    }

    @discardableResult
    static func setAPIKey(_ key: String?) -> Bool {
        SecItemDelete(query() as CFDictionary)
        guard let key, !key.isEmpty else { return true }
        var q = query()
        q[kSecValueData as String] = Data(key.utf8)
        // Available after first unlock so the keyboard works while the phone is in use; never synced to iCloud.
        q[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        return SecItemAdd(q as CFDictionary, nil) == errSecSuccess
    }

    static func promptConfig() -> PromptConfig { PromptConfig.load(bundle: .main) }

    static func client() -> ClaudeClient {
        ClaudeClient(apiKey: apiKey ?? "", model: model, prompts: PromptBuilder(promptConfig()))
    }
}
