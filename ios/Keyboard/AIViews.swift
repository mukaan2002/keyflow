import UIKit
import KeyflowCore

struct BarItem {
    let title: String
    var accent = false
    let action: () -> Void
}

/// Strip above the keys: AI actions as pills, or a short notice.
final class AIBar: UIView {
    private let scroll = UIScrollView()
    private let stack = UIStackView()
    private let notice = UILabel()
    private var actions: [() -> Void] = []

    override init(frame: CGRect) {
        super.init(frame: frame)
        scroll.showsHorizontalScrollIndicator = false
        scroll.alwaysBounceHorizontal = true
        stack.axis = .horizontal
        stack.spacing = 6
        stack.alignment = .center
        notice.font = .systemFont(ofSize: 13)
        notice.textColor = Theme.secondaryText
        notice.numberOfLines = 2
        addSubview(scroll)
        scroll.addSubview(stack)
        addSubview(notice)
        [scroll, stack, notice].forEach { $0.translatesAutoresizingMaskIntoConstraints = false }
        NSLayoutConstraint.activate([
            scroll.leadingAnchor.constraint(equalTo: leadingAnchor),
            scroll.trailingAnchor.constraint(equalTo: trailingAnchor),
            scroll.topAnchor.constraint(equalTo: topAnchor),
            scroll.bottomAnchor.constraint(equalTo: bottomAnchor),
            stack.leadingAnchor.constraint(equalTo: scroll.contentLayoutGuide.leadingAnchor, constant: 8),
            stack.trailingAnchor.constraint(equalTo: scroll.contentLayoutGuide.trailingAnchor, constant: -8),
            stack.topAnchor.constraint(equalTo: scroll.contentLayoutGuide.topAnchor),
            stack.bottomAnchor.constraint(equalTo: scroll.contentLayoutGuide.bottomAnchor),
            stack.heightAnchor.constraint(equalTo: scroll.frameLayoutGuide.heightAnchor),
            notice.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 14),
            notice.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -14),
            notice.centerYAnchor.constraint(equalTo: centerYAnchor),
        ])
    }
    required init?(coder: NSCoder) { fatalError() }

    func show(_ items: [BarItem]) {
        notice.isHidden = true
        scroll.isHidden = false
        stack.arrangedSubviews.forEach { $0.removeFromSuperview() }
        actions = items.map(\.action)
        for (i, item) in items.enumerated() {
            let b = pill(item.title, accent: item.accent)
            b.tag = i
            b.addTarget(self, action: #selector(tap(_:)), for: .touchUpInside)
            stack.addArrangedSubview(b)
        }
        scroll.setContentOffset(.zero, animated: false)
    }

    func showNotice(_ text: String) {
        scroll.isHidden = true
        notice.isHidden = false
        notice.text = text
    }

    @objc private func tap(_ b: UIButton) {
        if actions.indices.contains(b.tag) { actions[b.tag]() }
    }
}

func pill(_ title: String, accent: Bool = false) -> UIButton {
    var c = UIButton.Configuration.filled()
    c.title = title
    c.baseBackgroundColor = accent ? Theme.accent : Theme.pill
    c.baseForegroundColor = accent ? .white : Theme.keyText
    c.cornerStyle = .capsule
    c.contentInsets = NSDirectionalEdgeInsets(top: 6, leading: 13, bottom: 6, trailing: 13)
    c.titleTextAttributesTransformer = UIConfigurationTextAttributesTransformer { a in
        var a = a; a.font = UIFont.systemFont(ofSize: 15, weight: .medium); return a
    }
    let b = UIButton(configuration: c)
    b.setContentHuggingPriority(.required, for: .horizontal)
    return b
}

extension NSAttributedString.Key {
    static let keyflowChange = NSAttributedString.Key("keyflowChange")
}

/// Takes the place of the keys while a suggestion streams in and is reviewed.
final class ResultView: UIView {
    var onReplace: (() -> Void)?
    var onAnother: (() -> Void)?
    var onCopy: (() -> Void)?
    var onClose: (() -> Void)?
    var onToggle: ((Int) -> Void)?

    private let title = UILabel()
    private let status = UILabel()
    private let closeButton = UIButton(type: .system)
    let textView = UITextView()
    private let buttons = UIStackView()
    private let replaceButton = pill("Replace", accent: true)
    private let anotherButton = pill("↻  Another")
    private let copyButton = pill("Copy")
    private let viewButton = pill("Clean")
    private(set) var showChanges = true
    private var segments: [Segment] = []

    override init(frame: CGRect) {
        super.init(frame: frame)
        title.font = .systemFont(ofSize: 15, weight: .semibold)
        title.textColor = Theme.keyText
        status.font = .systemFont(ofSize: 13)
        status.textColor = Theme.secondaryText
        status.textAlignment = .right
        closeButton.setImage(UIImage(systemName: "xmark.circle.fill"), for: .normal)
        closeButton.tintColor = Theme.secondaryText
        closeButton.accessibilityLabel = "Close"
        closeButton.addAction(UIAction { [weak self] _ in self?.onClose?() }, for: .touchUpInside)

        textView.isEditable = false
        textView.isSelectable = false
        textView.backgroundColor = Theme.pill
        textView.layer.cornerRadius = 10
        textView.textContainerInset = UIEdgeInsets(top: 10, left: 8, bottom: 10, right: 8)
        textView.font = .systemFont(ofSize: 16)
        textView.addGestureRecognizer(UITapGestureRecognizer(target: self, action: #selector(tapText(_:))))

        replaceButton.addAction(UIAction { [weak self] _ in self?.onReplace?() }, for: .touchUpInside)
        anotherButton.addAction(UIAction { [weak self] _ in self?.onAnother?() }, for: .touchUpInside)
        copyButton.addAction(UIAction { [weak self] _ in self?.onCopy?() }, for: .touchUpInside)
        viewButton.addAction(UIAction { [weak self] _ in self?.toggleView() }, for: .touchUpInside)
        buttons.axis = .horizontal
        buttons.spacing = 8
        buttons.distribution = .fillProportionally
        [replaceButton, anotherButton, copyButton, viewButton].forEach { buttons.addArrangedSubview($0) }

        for v in [title, status, closeButton, textView, buttons] as [UIView] {
            v.translatesAutoresizingMaskIntoConstraints = false
            addSubview(v)
        }
        NSLayoutConstraint.activate([
            title.topAnchor.constraint(equalTo: topAnchor, constant: 8),
            title.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 12),
            closeButton.centerYAnchor.constraint(equalTo: title.centerYAnchor),
            closeButton.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -10),
            closeButton.widthAnchor.constraint(equalToConstant: 30),
            status.centerYAnchor.constraint(equalTo: title.centerYAnchor),
            status.trailingAnchor.constraint(equalTo: closeButton.leadingAnchor, constant: -6),
            status.leadingAnchor.constraint(greaterThanOrEqualTo: title.trailingAnchor, constant: 8),
            textView.topAnchor.constraint(equalTo: title.bottomAnchor, constant: 8),
            textView.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 10),
            textView.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -10),
            buttons.topAnchor.constraint(equalTo: textView.bottomAnchor, constant: 8),
            buttons.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 10),
            buttons.trailingAnchor.constraint(lessThanOrEqualTo: trailingAnchor, constant: -10),
            buttons.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -8),
            buttons.heightAnchor.constraint(equalToConstant: 36),
        ])
    }
    required init?(coder: NSCoder) { fatalError() }

    func showStreaming(mode: Mode, text: String) {
        title.text = mode.label
        status.text = "Writing…"
        segments = []
        textView.attributedText = NSAttributedString(string: text.isEmpty ? " " : text, attributes: base())
        setButtons(enabled: false)
        viewButton.isHidden = true
    }

    func showError(mode: Mode, message: String) {
        title.text = mode.label
        status.text = ""
        segments = []
        textView.attributedText = NSAttributedString(string: message, attributes: base(color: Theme.removed))
        setButtons(enabled: false)
        anotherButton.isEnabled = true
        anotherButton.configuration?.title = "↻  Retry"
        viewButton.isHidden = true
    }

    func showResult(mode: Mode, segments: [Segment], diffable: Bool) {
        title.text = mode.label
        self.segments = segments
        setButtons(enabled: true)
        anotherButton.configuration?.title = "↻  Another"
        viewButton.isHidden = !diffable
        if !diffable { showChanges = false }
        render()
    }

    func update(segments: [Segment]) { self.segments = segments; render() }

    func flash(_ message: String) {
        status.text = message
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) { [weak self] in
            guard let self, !self.segments.isEmpty else { return }
            self.render()
        }
    }

    private func render() {
        let n = WordDiff.changeCount(segments)
        let kept = segments.filter { if case .change(_, _, _, true) = $0 { return true } else { return false } }.count
        status.text = n == 0 ? "No changes needed" : (kept == n ? "\(n) change\(n == 1 ? "" : "s")" : "\(kept) of \(n) changes")
        viewButton.configuration?.title = showChanges ? "Clean" : "Changes"
        guard showChanges else {
            textView.attributedText = NSAttributedString(string: WordDiff.resolve(segments), attributes: base())
            return
        }
        let s = NSMutableAttributedString()
        for seg in segments {
            switch seg {
            case .same(let t): s.append(NSAttributedString(string: t, attributes: base()))
            case .change(let id, let removed, let added, let accepted):
                if !removed.isEmpty {
                    var a = base(color: accepted ? Theme.removed : Theme.keyText)
                    if accepted { a[.strikethroughStyle] = NSUnderlineStyle.single.rawValue }
                    a[.keyflowChange] = id
                    s.append(NSAttributedString(string: removed, attributes: a))
                }
                if !added.isEmpty {
                    var a = base(color: accepted ? Theme.added : Theme.secondaryText)
                    a[accepted ? .underlineStyle : .strikethroughStyle] = NSUnderlineStyle.single.rawValue
                    a[.backgroundColor] = Theme.accentSoft
                    a[.keyflowChange] = id
                    s.append(NSAttributedString(string: added, attributes: a))
                }
            }
        }
        textView.attributedText = s
    }

    private func toggleView() { showChanges.toggle(); render() }

    @objc private func tapText(_ g: UITapGestureRecognizer) {
        guard showChanges else { return }
        var p = g.location(in: textView)
        p.x -= textView.textContainerInset.left
        p.y -= textView.textContainerInset.top
        let lm = textView.layoutManager
        let i = lm.characterIndex(for: p, in: textView.textContainer, fractionOfDistanceBetweenInsertionPoints: nil)
        guard i < textView.attributedText.length,
              let id = textView.attributedText.attribute(.keyflowChange, at: i, effectiveRange: nil) as? Int else { return }
        onToggle?(id)
    }

    private func setButtons(enabled: Bool) {
        [replaceButton, anotherButton, copyButton, viewButton].forEach { $0.isEnabled = enabled }
    }

    private func base(color: UIColor = Theme.keyText) -> [NSAttributedString.Key: Any] {
        [.font: UIFont.systemFont(ofSize: 16), .foregroundColor: color]
    }
}
