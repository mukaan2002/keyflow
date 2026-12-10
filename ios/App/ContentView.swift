import SwiftUI
import KeyflowCore

/// Companion app: setup, API key, settings, privacy and statistics. The keyboard reads these through the App Group.
struct ContentView: View {
    @Environment(\.scenePhase) private var scenePhase
    @State private var keyField = ""
    @State private var hasKey = !(SharedStore.apiKey ?? "").isEmpty
    @State private var keyStatus = ""
    @State private var testing = false
    @State private var tryText = ""
    @State private var model = SharedStore.model
    @State private var spark = SharedStore.sparkMode
    @State private var style = SharedStore.defaultStyle
    @State private var target = SharedStore.translateTarget
    @State private var preferred = SharedStore.preferredLanguage
    @State private var dictionary = SharedStore.dictionary.joined(separator: ", ")
    @State private var collectStats = SharedStore.collectStats
    @State private var haptics = SharedStore.haptics
    @State private var statsVersion = 0
    @State private var keyboardEnabled = ContentView.isKeyboardEnabled()

    var body: some View {
        NavigationStack {
            Form {
                header
                setupSection
                apiKeySection
                Section("Try it") {
                    TextField("Type something with a few mistaks, then tap ✦", text: $tryText, axis: .vertical)
                        .lineLimit(3...6)
                }
                aiSection
                writingSection
                privacySection
                statsSection
            }
            .navigationTitle("Keyflow")
        }
        .onChange(of: scenePhase) { phase in
            if phase == .active { keyboardEnabled = Self.isKeyboardEnabled(); statsVersion += 1 }
        }
    }

    private var header: some View {
        Section {
            VStack(alignment: .leading, spacing: 6) {
                Text("✦ Intelligent typing").font(.title3.weight(.semibold))
                Text("Fix, improve, change tone, shorten and translate what you write, in any app, right from your keyboard.")
                    .font(.subheadline).foregroundStyle(.secondary)
            }.padding(.vertical, 4)
        }
    }

    private var setupSection: some View {
        Section {
            step(1, "Add the keyboard", done: keyboardEnabled,
                 detail: "Settings › General › Keyboard › Keyboards › Add New Keyboard › Keyflow")
            step(2, "Allow Full Access", done: false,
                 detail: "Tap Keyflow in that list and turn on Allow Full Access. The keyboard needs it to reach Claude.")
            Button("Open Settings") {
                if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
            }
            step(3, "Switch to Keyflow", done: false, detail: "In any text field, touch and hold 🌐 and choose Keyflow.")
        } header: { Text("Set up") }
    }

    private func step(_ n: Int, _ title: String, done: Bool, detail: String) -> some View {
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: done ? "checkmark.circle.fill" : "\(n).circle")
                .foregroundStyle(done ? Color.green : Color.accentColor).font(.title3)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.body.weight(.medium))
                Text(detail).font(.footnote).foregroundStyle(.secondary)
            }
        }
    }

    private var apiKeySection: some View {
        Section {
            if hasKey {
                Label("API key saved on this device", systemImage: "key.fill")
            }
            SecureField(hasKey ? "Replace key (sk-ant-…)" : "Paste your Claude API key (sk-ant-…)", text: $keyField)
                .textInputAutocapitalization(.never).autocorrectionDisabled()
            HStack {
                Button("Save") { saveKey() }.disabled(keyField.trimmingCharacters(in: .whitespaces).isEmpty)
                Spacer()
                Button(testing ? "Testing…" : "Test") { testKey() }.disabled(!hasKey || testing)
                Spacer()
                Button("Remove", role: .destructive) {
                    SharedStore.setAPIKey(nil); hasKey = false; keyStatus = "Key removed."
                }.disabled(!hasKey)
            }.buttonStyle(.borderless)
            if !keyStatus.isEmpty { Text(keyStatus).font(.footnote).foregroundStyle(.secondary) }
        } header: { Text("Claude API key") } footer: {
            Text("Get a key at console.anthropic.com. It is stored in the iOS Keychain on this device only and is sent only to Anthropic.")
        }
    }

    private var aiSection: some View {
        Section("AI") {
            Picker("Model", selection: $model) {
                ForEach(ClaudeClient.models, id: \.id) { Text($0.label).tag($0.id) }
            }.onChange(of: model) { SharedStore.model = $0 }
            Picker("✦ button", selection: $spark) {
                Text("Fix grammar").tag(Mode.fix)
                Text("Improve").tag(Mode.improve)
            }.onChange(of: spark) { SharedStore.sparkMode = $0 }
        }
    }

    private var writingSection: some View {
        Section {
            Picker("Default style", selection: $style) {
                Text("Automatic").tag("auto")
                Text("Professional").tag("professional")
                Text("Casual").tag("casual")
                Text("Academic").tag("academic")
            }.onChange(of: style) { SharedStore.defaultStyle = $0 }
            Picker("Translate to", selection: $target) {
                ForEach(SharedStore.languages, id: \.self) { Text($0).tag($0) }
            }.onChange(of: target) { SharedStore.translateTarget = $0 }
            Picker("When unsure, assume", selection: $preferred) {
                Text("Detect only").tag("")
                ForEach(SharedStore.languages, id: \.self) { Text($0).tag($0) }
            }.onChange(of: preferred) { SharedStore.preferredLanguage = $0 }
            TextField("Words to keep as written (comma separated)", text: $dictionary, axis: .vertical)
                .textInputAutocapitalization(.never).autocorrectionDisabled()
                .onChange(of: dictionary) { v in
                    SharedStore.dictionary = v.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
                }
        } header: { Text("Writing") } footer: {
            Text("Language is detected on your device. Names, brands and jargon in your dictionary are never changed.")
        }
    }

    private var privacySection: some View {
        Section {
            Toggle("Keep usage statistics", isOn: $collectStats).onChange(of: collectStats) { SharedStore.collectStats = $0 }
            Toggle("Haptic feedback", isOn: $haptics).onChange(of: haptics) { SharedStore.haptics = $0 }
            VStack(alignment: .leading, spacing: 6) {
                privacyLine("Keystrokes are never stored or sent anywhere.")
                privacyLine("Text goes to Claude only when you tap an AI action, and only that text.")
                privacyLine("iOS switches to the system keyboard in password fields, and Keyflow AI is off in one-time-code fields.")
                privacyLine("Statistics are counts only, kept on this device.")
            }.font(.footnote).foregroundStyle(.secondary).padding(.vertical, 4)
        } header: { Text("Privacy") }
    }

    private func privacyLine(_ s: String) -> some View {
        HStack(alignment: .top, spacing: 6) { Image(systemName: "lock.fill").font(.caption2); Text(s) }
    }

    private var statsSection: some View {
        Section("Statistics") {
            let _ = statsVersion
            LabeledContent("Replacements", value: "\(SharedStore.replacements)")
            LabeledContent("Words improved", value: "\(SharedStore.wordsImproved)")
            ForEach(Mode.allCases.filter { SharedStore.runs($0) > 0 }, id: \.self) { m in
                LabeledContent(m.label, value: "\(SharedStore.runs(m))")
            }
            Button("Reset statistics", role: .destructive) { SharedStore.resetStats(); statsVersion += 1 }
        }
    }

    private func saveKey() {
        let k = keyField.trimmingCharacters(in: .whitespacesAndNewlines)
        if SharedStore.setAPIKey(k) { hasKey = true; keyField = ""; keyStatus = "Saved. Tap Test to check it." }
        else { keyStatus = "Couldn't save the key to the Keychain." }
    }

    private func testKey() {
        testing = true
        keyStatus = ""
        Task {
            do {
                let out = try await SharedStore.client().transform(TransformRequest(mode: .fix, text: "Thsi is a tset."))
                keyStatus = "Working. Claude replied: \(out)"
            } catch {
                keyStatus = error.localizedDescription
            }
            testing = false
        }
    }

    /// True when Keyflow is in the user's keyboard list (best effort; iOS has no public API for this).
    static func isKeyboardEnabled() -> Bool {
        let ids = UserDefaults.standard.object(forKey: "AppleKeyboards") as? [String] ?? []
        let me = Bundle.main.bundleIdentifier ?? "keyflow"
        return ids.contains { $0.hasPrefix(me) }
    }
}
