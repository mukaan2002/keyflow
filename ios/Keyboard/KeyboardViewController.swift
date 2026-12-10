import UIKit
import KeyflowCore

/// Keyflow keyboard: a full QWERTY keyboard with an AI bar above it.
/// Privacy: iOS never shows custom keyboards in secure (password) fields; we also turn AI off for
/// password and one-time-code content types. Keystrokes are never stored or sent; text goes to Claude
/// only when the user taps an AI action.
final class KeyboardViewController: UIInputViewController, KeyboardViewDelegate {
    private let bar = AIBar()
    private let keys = KeyboardView()
    private let result = ResultView()
    private var heightConstraint: NSLayoutConstraint?

    private enum Target { case selection, context(before: String, after: String) }
    private struct Run { let id: Int; let mode: Mode; let original: String; let target: Target; var suggestion = "" }
    private var run: Run?
    private var runCounter = 0
    private var client: ClaudeClient?
    private var segments: [Segment] = []
    private var undo: (inserted: String, original: String)?
    private var undoTimer: Timer?
    private var lastSpace = Date.distantPast
    private var barState: BarState = .main
    private enum BarState { case main, tones, languages }

    // MARK: Lifecycle

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = Theme.background
        keys.delegate = self
        keys.globeButton.addTarget(self, action: #selector(handleInputModeList(from:with:)), for: .allTouchEvents)
        result.isHidden = true
        for v in [bar, keys, result] as [UIView] {
            v.translatesAutoresizingMaskIntoConstraints = false
            view.addSubview(v)
        }
        let h = view.heightAnchor.constraint(equalToConstant: 46 + 216)
        h.priority = UILayoutPriority(999)
        heightConstraint = h
        NSLayoutConstraint.activate([
            h,
            bar.topAnchor.constraint(equalTo: view.topAnchor),
            bar.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            bar.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            bar.heightAnchor.constraint(equalToConstant: 46),
            keys.topAnchor.constraint(equalTo: bar.bottomAnchor),
            keys.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            keys.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            keys.bottomAnchor.constraint(equalTo: view.bottomAnchor),
            result.topAnchor.constraint(equalTo: view.topAnchor),
            result.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            result.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            result.bottomAnchor.constraint(equalTo: view.bottomAnchor),
        ])
        result.onReplace = { [weak self] in self?.replace() }
        result.onAnother = { [weak self] in self?.another() }
        result.onCopy = { [weak self] in self?.copyResult() }
        result.onClose = { [weak self] in self?.closeResult() }
        result.onToggle = { [weak self] id in
            guard let self else { return }
            WordDiff.toggle(&self.segments, id: id)
            self.result.update(segments: self.segments)
        }
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        keys.haptics = SharedStore.haptics && hasFullAccess
        refresh()
    }

    override func viewWillLayoutSubviews() {
        keys.showGlobe = needsInputModeSwitchKey
        super.viewWillLayoutSubviews()
    }

    override func textDidChange(_ textInput: UITextInput?) {
        super.textDidChange(textInput)
        refresh()
    }

    override func selectionDidChange(_ textInput: UITextInput?) {
        super.selectionDidChange(textInput)
        updateAutoCapitalization()
    }

    private func refresh() {
        keys.returnLabel = returnLabel()
        updateAutoCapitalization()
        if run == nil { showBar() }
    }

    // MARK: AI bar

    private var aiBlockedReason: String? {
        let p = textDocumentProxy
        if let t = p.textContentType ?? nil, [.password, .newPassword, .oneTimeCode].contains(t) {
            return "Private field. Keyflow AI is off here."
        }
        if !hasFullAccess { return "Turn on Allow Full Access for Keyflow in Settings to use AI." }
        if (SharedStore.apiKey ?? "").isEmpty { return "Open the Keyflow app and add your Claude API key." }
        return nil
    }

    private func showBar() {
        if let reason = aiBlockedReason { bar.showNotice(reason); return }
        var items: [BarItem] = []
        if let u = undo { items.append(BarItem(title: "↶ Undo", accent: true) { [weak self] in self?.undoReplace(u) }) }
        switch barState {
        case .main:
            let spark = SharedStore.sparkMode
            let other: Mode = spark == .fix ? .improve : .fix
            items += [
                BarItem(title: "✦ \(spark.label)", accent: undo == nil) { [weak self] in self?.start(spark) },
                BarItem(title: other.label) { [weak self] in self?.start(other) },
                BarItem(title: "Tone ▾") { [weak self] in self?.barState = .tones; self?.showBar() },
                BarItem(title: "Shorten") { [weak self] in self?.start(.shorten) },
                BarItem(title: "Translate ▾") { [weak self] in self?.barState = .languages; self?.showBar() },
            ]
        case .tones:
            items.append(BarItem(title: "‹") { [weak self] in self?.barState = .main; self?.showBar() })
            items += Mode.tones.map { m in BarItem(title: m.label) { [weak self] in self?.start(m) } }
        case .languages:
            items.append(BarItem(title: "‹") { [weak self] in self?.barState = .main; self?.showBar() })
            let target = SharedStore.translateTarget
            let langs = [target] + SharedStore.languages.filter { $0 != target }
            items += langs.map { l in
                BarItem(title: l) { [weak self] in SharedStore.translateTarget = l; self?.start(.translate) }
            }
        }
        bar.show(items)
    }

    // MARK: Running a rewrite

    private func capture() -> (String, Target)? {
        let p = textDocumentProxy
        if let sel = p.selectedText, !sel.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return (sel, .selection)
        }
        let before = p.documentContextBeforeInput ?? ""
        let after = p.documentContextAfterInput ?? ""
        let whole = before + after
        guard !whole.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        return (whole, .context(before: before, after: after))
    }

    private func start(_ mode: Mode, avoid: String? = nil, reuse: Run? = nil) {
        if let reason = aiBlockedReason { bar.showNotice(reason); return }
        let captured: (String, Target)
        if let r = reuse { captured = (r.original, r.target) }
        else if let c = capture() { captured = c }
        else { bar.showNotice("Type or select some text first."); return }

        client?.cancel()
        let c = SharedStore.client()
        client = c
        runCounter += 1
        let id = runCounter
        run = Run(id: id, mode: mode, original: captured.0, target: captured.1)
        barState = .main
        SharedStore.recordRun(mode)
        showResult(true)
        result.showStreaming(mode: mode, text: "")

        let pref = SharedStore.preferredLanguage
        let req = TransformRequest(
            mode: mode, text: captured.0,
            language: LanguageDetector.detect(captured.0),
            fallbackLanguage: pref.isEmpty ? nil : pref,
            translateTarget: SharedStore.translateTarget,
            context: nil, // iOS does not tell keyboards which app they are in.
            style: SharedStore.defaultStyle,
            dictionary: SharedStore.dictionary,
            avoid: avoid)

        Task { [weak self] in
            do {
                let out = try await c.transform(req) { event in
                    DispatchQueue.main.async {
                        guard let self, self.run?.id == id else { return }
                        switch event {
                        case .delta(let t): self.run?.suggestion += t
                        case .reset: self.run?.suggestion = ""
                        }
                        self.result.showStreaming(mode: mode, text: self.run?.suggestion ?? "")
                    }
                }
                await MainActor.run { self?.finish(id: id, output: out) }
            } catch {
                await MainActor.run {
                    guard let self, self.run?.id == id else { return }
                    if (error as? AIError) == .cancelled { return }
                    self.result.showError(mode: mode, message: error.localizedDescription)
                }
            }
        }
    }

    private func finish(id: Int, output: String) {
        guard var r = run, r.id == id else { return }
        r.suggestion = output
        run = r
        // Word-level changes only make sense for edits of the same text, not translations or big rewrites.
        let segs = WordDiff.segments(r.original, output)
        let diffable = r.mode != .translate && WordDiff.changeRatio(r.original, segs) < 0.6
        segments = diffable ? segs : [.change(id: 0, removed: r.original, added: output, accepted: true)]
        result.showResult(mode: r.mode, segments: segments, diffable: diffable)
    }

    private func another() {
        guard let r = run else { return }
        start(r.mode, avoid: r.suggestion.isEmpty ? nil : WordDiff.resolve(segments), reuse: r)
    }

    private func replace() {
        guard let r = run else { return }
        let new = WordDiff.resolve(segments)
        let p = textDocumentProxy
        switch r.target {
        case .selection:
            p.insertText(new)
        case .context(let before, let after):
            // Move to the end of the text we read, delete it, and insert the result.
            if !after.isEmpty { p.adjustTextPosition(byCharacterOffset: after.utf16.count) }
            for _ in 0..<(before.count + after.count) { p.deleteBackward() }
            p.insertText(new)
        }
        SharedStore.recordReplace(words: new.split { $0.isWhitespace }.count)
        undo = (new, r.original)
        undoTimer?.invalidate()
        undoTimer = Timer.scheduledTimer(withTimeInterval: 8, repeats: false) { [weak self] _ in
            self?.undo = nil
            if self?.run == nil { self?.showBar() }
        }
        closeResult()
    }

    private func undoReplace(_ u: (inserted: String, original: String)) {
        for _ in 0..<u.inserted.count { textDocumentProxy.deleteBackward() }
        textDocumentProxy.insertText(u.original)
        undo = nil
        showBar()
    }

    private func copyResult() {
        UIPasteboard.general.string = WordDiff.resolve(segments)
        result.flash("Copied")
    }

    private func closeResult() {
        client?.cancel()
        run = nil
        segments = []
        showResult(false)
        showBar()
    }

    private func showResult(_ on: Bool) {
        result.isHidden = !on
        bar.isHidden = on
        keys.isHidden = on
    }

    // MARK: Typing

    func keyboardInsert(_ text: String) {
        textDocumentProxy.insertText(text)
        if undo != nil { undo = nil; showBar() }
    }

    func keyboardBackspace() {
        textDocumentProxy.deleteBackward()
        updateAutoCapitalization()
    }

    func keyboardSpace() {
        let p = textDocumentProxy
        let before = p.documentContextBeforeInput ?? ""
        // Double space after a word types ". ".
        if Date().timeIntervalSince(lastSpace) < 0.45, before.hasSuffix(" "),
           let prev = before.dropLast().last, prev.isLetter || prev.isNumber {
            p.deleteBackward()
            p.insertText(". ")
            lastSpace = .distantPast
        } else {
            p.insertText(" ")
            lastSpace = Date()
        }
        if keys.layer_ != .letters { keys.layer_ = .letters }
        updateAutoCapitalization()
    }

    func keyboardReturn() {
        textDocumentProxy.insertText("\n")
        updateAutoCapitalization()
    }

    func keyboardShiftChanged() {}

    private func updateAutoCapitalization() {
        guard keys.shift != .locked else { return }
        let p = textDocumentProxy
        let before = p.documentContextBeforeInput ?? ""
        let cap: Bool
        switch p.autocapitalizationType ?? .sentences {
        case .none: cap = false
        case .allCharacters: cap = true
        case .words: cap = before.isEmpty || before.last?.isWhitespace == true
        default:
            let t = before.trimmingCharacters(in: .whitespaces)
            cap = t.isEmpty || before.hasSuffix("\n") || ((t.hasSuffix(".") || t.hasSuffix("!") || t.hasSuffix("?")) && before.hasSuffix(" "))
        }
        keys.shift = cap ? .on : .off
    }

    private func returnLabel() -> String {
        switch textDocumentProxy.returnKeyType ?? .default {
        case .go: return "go"
        case .search, .google, .yahoo: return "search"
        case .send: return "send"
        case .done: return "done"
        case .next: return "next"
        case .join: return "join"
        case .route: return "route"
        default: return "return"
        }
    }
}
