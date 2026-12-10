import UIKit

enum KeyKind: Equatable {
    case char(String)
    case shift, backspace, space, returnKey, globe, spacer
    case layer(Layer)
}

enum Layer { case letters, symbols, symbols2 }

struct Key {
    let kind: KeyKind
    /// Width in units of one letter key.
    var width: CGFloat = 1
    var label: String? = nil

    var isModifier: Bool {
        switch kind { case .char, .space, .spacer: return false; default: return true }
    }
}

enum Layouts {
    private static func chars(_ s: String) -> [Key] { s.map { Key(kind: .char(String($0))) } }

    static func rows(_ layer: Layer, showGlobe: Bool) -> [[Key]] {
        switch layer {
        case .letters:
            return [
                chars("qwertyuiop"),
                [Key(kind: .spacer, width: 0.5)] + chars("asdfghjkl") + [Key(kind: .spacer, width: 0.5)],
                [Key(kind: .shift, width: 1.4), Key(kind: .spacer, width: 0.1)] + chars("zxcvbnm")
                    + [Key(kind: .spacer, width: 0.1), Key(kind: .backspace, width: 1.4)],
                bottom(layerKey: Key(kind: .layer(.symbols), width: 1.3, label: "123"), showGlobe: showGlobe),
            ]
        case .symbols:
            return [
                chars("1234567890"),
                chars("-/:;()$&@\""),
                [Key(kind: .layer(.symbols2), width: 1.4, label: "#+="), Key(kind: .spacer, width: 0.1)] + symbolRow
                    + [Key(kind: .spacer, width: 0.1), Key(kind: .backspace, width: 1.4)],
                bottom(layerKey: Key(kind: .layer(.letters), width: 1.3, label: "ABC"), showGlobe: showGlobe),
            ]
        case .symbols2:
            return [
                chars("[]{}#%^*+="),
                chars("_\\|~<>€£¥•"),
                [Key(kind: .layer(.symbols), width: 1.4, label: "123"), Key(kind: .spacer, width: 0.1)] + symbolRow
                    + [Key(kind: .spacer, width: 0.1), Key(kind: .backspace, width: 1.4)],
                bottom(layerKey: Key(kind: .layer(.letters), width: 1.3, label: "ABC"), showGlobe: showGlobe),
            ]
        }
    }

    private static var symbolRow: [Key] { chars(".,?!'").map { Key(kind: $0.kind, width: 1.42) } }

    private static func bottom(layerKey: Key, showGlobe: Bool) -> [Key] {
        var r = [layerKey]
        if showGlobe { r.append(Key(kind: .globe, width: 1.3)) }
        r.append(Key(kind: .space, width: showGlobe ? 5.1 : 6.4))
        r.append(Key(kind: .returnKey, width: 2.3))
        return r
    }

    /// Long-press alternatives, including Polish and Turkish letters.
    static let accents: [String: [String]] = [
        "a": ["à", "á", "â", "ä", "ą", "å", "ã", "æ"],
        "c": ["ç", "ć", "č"],
        "e": ["è", "é", "ê", "ë", "ę", "ē"],
        "g": ["ğ"],
        "i": ["ı", "ì", "í", "î", "ï", "İ"],
        "l": ["ł"],
        "n": ["ñ", "ń"],
        "o": ["ò", "ó", "ô", "ö", "õ", "ø", "œ"],
        "s": ["ś", "š", "ş", "ß"],
        "u": ["ù", "ú", "û", "ü", "ū"],
        "y": ["ý", "ÿ"],
        "z": ["ż", "ź", "ž"],
        ".": ["…", "·"],
        "-": ["–", "—"],
        "'": ["’", "‘", "`"],
        "\"": ["“", "”", "„", "«", "»"],
        "?": ["¿"],
        "!": ["¡"],
        "$": ["€", "£", "¥", "₺", "zł"],
    ]
}
