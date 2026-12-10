import UIKit

protocol KeyboardViewDelegate: AnyObject {
    func keyboardInsert(_ text: String)
    func keyboardBackspace()
    func keyboardSpace()
    func keyboardReturn()
    func keyboardShiftChanged()
}

enum ShiftState { case off, on, locked }

/// The letter keyboard. Touches are handled here (not with buttons) so fast two-thumb typing works.
final class KeyboardView: UIView, UIInputViewAudioFeedback {
    weak var delegate: KeyboardViewDelegate?
    /// The controller wires this button to `handleInputModeList(from:with:)`.
    let globeButton = UIButton(type: .system)

    var layer_: Layer = .letters { didSet { rebuild() } }
    var shift: ShiftState = .off { didSet { if oldValue != shift { refreshLabels() } } }
    var showGlobe = true { didSet { if oldValue != showGlobe { rebuild() } } }
    var returnLabel = "return" { didSet { refreshLabels() } }
    var haptics = true

    var enableInputClicksWhenVisible: Bool { true }

    private struct KeyCell { let key: Key; let view: UIView; let label: UILabel; var frame: CGRect }
    private var cells: [KeyCell] = []
    private var active: [ObjectIdentifier: Int] = [:]
    private var longPressTimer: Timer?
    private var repeatTimer: Timer?
    private var popup: AccentPopup?
    private var lastShiftTap = Date.distantPast
    private let feedback = UIImpactFeedbackGenerator(style: .light)

    override init(frame: CGRect) {
        super.init(frame: frame)
        isMultipleTouchEnabled = true
        backgroundColor = .clear
        globeButton.setImage(UIImage(systemName: "globe"), for: .normal)
        globeButton.tintColor = Theme.keyText
        globeButton.backgroundColor = Theme.modifierKey
        globeButton.layer.cornerRadius = 6
        globeButton.accessibilityLabel = "Next keyboard"
        rebuild()
    }
    required init?(coder: NSCoder) { fatalError() }

    private func rebuild() {
        cells.forEach { $0.view.removeFromSuperview() }
        cells = []
        globeButton.removeFromSuperview()
        for row in Layouts.rows(layer_, showGlobe: showGlobe) {
            for key in row {
                if key.kind == .globe {
                    addSubview(globeButton)
                    cells.append(KeyCell(key: key, view: globeButton, label: UILabel(), frame: .zero))
                    continue
                }
                let v = UIView()
                let l = UILabel()
                l.textAlignment = .center
                l.textColor = Theme.keyText
                l.adjustsFontSizeToFitWidth = true
                l.minimumScaleFactor = 0.6
                v.addSubview(l)
                if key.kind != .spacer {
                    v.backgroundColor = key.isModifier ? Theme.modifierKey : Theme.key
                    v.layer.cornerRadius = 6
                    v.layer.shadowColor = Theme.keyShadow.cgColor
                    v.layer.shadowOffset = CGSize(width: 0, height: 1)
                    v.layer.shadowOpacity = 0.35
                    v.layer.shadowRadius = 0
                    v.isAccessibilityElement = true
                    v.accessibilityTraits = .keyboardKey
                }
                v.isUserInteractionEnabled = false
                addSubview(v)
                cells.append(KeyCell(key: key, view: v, label: l, frame: .zero))
            }
        }
        refreshLabels()
        setNeedsLayout()
    }

    private func refreshLabels() {
        for c in cells {
            let (text, font) = label(for: c.key)
            c.label.text = text
            c.label.font = font
            c.view.accessibilityLabel = accessibilityName(c.key)
            if c.key.kind == .shift {
                c.view.backgroundColor = shift == .off ? Theme.modifierKey : Theme.key
                c.label.textColor = shift == .locked ? Theme.accent : Theme.keyText
            }
        }
    }

    private func label(for key: Key) -> (String, UIFont) {
        let big = UIFont.systemFont(ofSize: 23)
        let small = UIFont.systemFont(ofSize: 16)
        switch key.kind {
        case .char(let s): return (shift == .off ? s : s.uppercased(), big)
        case .shift: return (shift == .locked ? "⇪" : "⇧", big)
        case .backspace: return ("⌫", UIFont.systemFont(ofSize: 20))
        case .space: return ("space", small)
        case .returnKey: return (returnLabel, small)
        case .layer: return (key.label ?? "", small)
        case .globe, .spacer: return ("", small)
        }
    }

    private func accessibilityName(_ key: Key) -> String {
        switch key.kind {
        case .char(let s): return shift == .off ? s : s.uppercased()
        case .shift: return "Shift"
        case .backspace: return "Delete"
        case .space: return "Space"
        case .returnKey: return returnLabel
        case .layer: return key.label ?? ""
        case .globe: return "Next keyboard"
        case .spacer: return ""
        }
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        let rows = Layouts.rows(layer_, showGlobe: showGlobe)
        let hPad: CGFloat = 3, vPad: CGFloat = 5.5, side: CGFloat = 3, top: CGFloat = 6
        let rowH = (bounds.height - top - 4) / CGFloat(rows.count)
        let unit = (bounds.width - side * 2) / 10
        var i = 0
        for (r, row) in rows.enumerated() {
            let total = row.reduce(0) { $0 + $1.width }
            var x = side + (10 - total) * unit / 2
            let y = top + CGFloat(r) * rowH
            for key in row {
                let w = key.width * unit
                let hit = CGRect(x: x, y: y, width: w, height: rowH)
                cells[i].frame = hit
                cells[i].view.frame = hit.insetBy(dx: hPad, dy: vPad)
                cells[i].label.frame = cells[i].view.bounds
                i += 1
                x += w
            }
        }
    }

    // MARK: Touches

    private func index(at p: CGPoint) -> Int? {
        if let i = cells.firstIndex(where: { $0.key.kind != .spacer && $0.frame.contains(p) }) { return i }
        // Spacers and gaps go to the nearest key in the row.
        return cells.enumerated().filter { $0.element.key.kind != .spacer && p.y >= $0.element.frame.minY && p.y < $0.element.frame.maxY }
            .min { abs($0.element.frame.midX - p.x) < abs($1.element.frame.midX - p.x) }?.offset
    }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        for t in touches {
            guard let i = index(at: t.location(in: self)), cells[i].key.kind != .globe else { continue }
            // A new key press commits any key still held by another finger (rollover).
            for (id, j) in active where popup == nil { active[id] = nil; release(j, commit: true) }
            active[ObjectIdentifier(t)] = i
            press(i)
        }
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        for t in touches {
            if let p = popup { p.select(at: t.location(in: p)) }
        }
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        for t in touches {
            guard let i = active.removeValue(forKey: ObjectIdentifier(t)) else { continue }
            release(i, commit: true)
        }
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
        for t in touches {
            guard let i = active.removeValue(forKey: ObjectIdentifier(t)) else { continue }
            release(i, commit: false)
        }
    }

    private func press(_ i: Int) {
        let c = cells[i]
        c.view.backgroundColor = Theme.keyPressed
        if haptics { feedback.impactOccurred(intensity: 0.5) }
        UIDevice.current.playInputClick()
        switch c.key.kind {
        case .backspace:
            delegate?.keyboardBackspace()
            repeatTimer = Timer.scheduledTimer(withTimeInterval: 0.4, repeats: false) { [weak self] _ in
                self?.repeatTimer = Timer.scheduledTimer(withTimeInterval: 0.07, repeats: true) { _ in self?.delegate?.keyboardBackspace() }
            }
        case .char(let s):
            if let alts = Layouts.accents[s] {
                longPressTimer = Timer.scheduledTimer(withTimeInterval: 0.35, repeats: false) { [weak self] _ in
                    self?.showPopup(for: i, options: alts)
                }
            }
        default: break
        }
    }

    private func release(_ i: Int, commit: Bool) {
        longPressTimer?.invalidate(); longPressTimer = nil
        repeatTimer?.invalidate(); repeatTimer = nil
        let c = cells[i]
        c.view.backgroundColor = c.key.kind == .shift ? (shift == .off ? Theme.modifierKey : Theme.key)
            : (c.key.isModifier ? Theme.modifierKey : Theme.key)
        if let p = popup {
            let choice = p.selected
            p.removeFromSuperview(); popup = nil
            if commit, let choice { type(shift == .off ? choice : choice.uppercased()) }
            return
        }
        guard commit else { return }
        switch c.key.kind {
        case .char(let s): type(shift == .off ? s : s.uppercased())
        case .space: delegate?.keyboardSpace()
        case .returnKey: delegate?.keyboardReturn()
        case .layer(let l): layer_ = l
        case .shift:
            let now = Date()
            if now.timeIntervalSince(lastShiftTap) < 0.3 { shift = .locked }
            else { shift = shift == .off ? .on : .off }
            lastShiftTap = now
            delegate?.keyboardShiftChanged()
        default: break
        }
    }

    private func type(_ s: String) {
        delegate?.keyboardInsert(s)
        if shift == .on { shift = .off }
    }

    private func showPopup(for i: Int, options: [String]) {
        let c = cells[i]
        let opts = shift == .off ? options : options.map { $0.uppercased() }
        let w = CGFloat(opts.count) * 36 + 8
        var x = c.view.frame.midX - w / 2
        x = min(max(4, x), bounds.width - w - 4)
        let y = max(0, c.view.frame.minY - c.view.frame.height - 6)
        let p = AccentPopup(options: opts, base: options)
        p.frame = CGRect(x: x, y: y, width: w, height: c.view.frame.height + 4)
        addSubview(p)
        popup = p
        if haptics { feedback.impactOccurred() }
    }
}

/// Row of accented letters shown on long-press; slide to choose, lift to type.
final class AccentPopup: UIView {
    private let labels: [UILabel]
    private let base: [String]
    private(set) var selectedIndex = 0 { didSet { refresh() } }
    var selected: String? { base.indices.contains(selectedIndex) ? base[selectedIndex] : nil }

    init(options: [String], base: [String]) {
        self.base = base
        labels = options.map { o in
            let l = UILabel(); l.text = o; l.textAlignment = .center; l.font = .systemFont(ofSize: 22); return l
        }
        super.init(frame: .zero)
        backgroundColor = Theme.key
        layer.cornerRadius = 8
        layer.shadowColor = UIColor.black.cgColor
        layer.shadowOpacity = 0.25
        layer.shadowRadius = 6
        labels.forEach { addSubview($0); $0.clipsToBounds = true; $0.layer.cornerRadius = 6 }
        isUserInteractionEnabled = false
        refresh()
    }
    required init?(coder: NSCoder) { fatalError() }

    override func layoutSubviews() {
        super.layoutSubviews()
        for (i, l) in labels.enumerated() { l.frame = CGRect(x: 4 + CGFloat(i) * 36, y: 4, width: 36, height: bounds.height - 8) }
    }

    func select(at p: CGPoint) {
        selectedIndex = min(max(0, Int((p.x - 4) / 36)), labels.count - 1)
    }

    private func refresh() {
        for (i, l) in labels.enumerated() {
            l.backgroundColor = i == selectedIndex ? Theme.accent : .clear
            l.textColor = i == selectedIndex ? .white : Theme.keyText
        }
    }
}
