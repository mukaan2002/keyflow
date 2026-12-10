import UIKit

/// Monochrome palette with a subtle purple/blue accent, light and dark.
enum Theme {
    static func dyn(_ light: UInt32, _ dark: UInt32) -> UIColor {
        UIColor { $0.userInterfaceStyle == .dark ? UIColor(hex: dark) : UIColor(hex: light) }
    }
    static let background = dyn(0xE9EAEE, 0x1B1B1F)
    static let key = dyn(0xFFFFFF, 0x3A3A40)
    static let keyPressed = dyn(0xD5D7DD, 0x55555C)
    static let modifierKey = dyn(0xB9BCC6, 0x2A2A2F)
    static let keyText = dyn(0x111114, 0xF4F4F6)
    static let secondaryText = dyn(0x6B6D76, 0x9A9BA3)
    static let keyShadow = dyn(0x8E9099, 0x000000)
    static let accent = dyn(0x6D5BF6, 0x8B7CFF)
    static let accentSoft = dyn(0xECE9FF, 0x2D2A45)
    static let pill = dyn(0xFFFFFF, 0x2C2C32)
    static let removed = dyn(0xC4314B, 0xFF6B81)
    static let added = dyn(0x1F7A4D, 0x5FD39A)
}

extension UIColor {
    convenience init(hex: UInt32) {
        self.init(red: CGFloat((hex >> 16) & 0xFF) / 255, green: CGFloat((hex >> 8) & 0xFF) / 255,
                  blue: CGFloat(hex & 0xFF) / 255, alpha: 1)
    }
}
