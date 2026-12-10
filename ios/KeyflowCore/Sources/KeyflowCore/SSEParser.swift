import Foundation

/// Incremental parser for the Claude Messages API server-sent event stream. Feed it lines.
public final class SSEParser {
    public enum Event: Equatable { case delta(String), reset }

    public private(set) var text = ""
    public private(set) var stopReason: String?
    public private(set) var error: String?
    private var data = ""

    public init() {}

    /// Feed one line (without the newline). Returns events produced when a frame completes.
    public func line(_ raw: String) -> [Event] {
        let l = raw.hasSuffix("\r") ? String(raw.dropLast()) : raw
        if l.isEmpty { return flush() }
        if l.hasPrefix("data:") {
            if !data.isEmpty { data += "\n" }
            var v = l.dropFirst(5)
            while v.first == " " { v = v.dropFirst() }
            data += v
        }
        return []
    }

    public func finish() -> [Event] { flush() }

    private func flush() -> [Event] {
        guard !data.isEmpty else { return [] }
        let raw = data
        data = ""
        guard let obj = (try? JSONSerialization.jsonObject(with: Data(raw.utf8))) as? [String: Any] else { return [] }
        switch obj["type"] as? String {
        case "content_block_start":
            if let block = obj["content_block"] as? [String: Any], block["type"] as? String == "fallback", !text.isEmpty {
                text = ""
                return [.reset]
            }
        case "content_block_delta":
            if let d = obj["delta"] as? [String: Any], d["type"] as? String == "text_delta" {
                let t = d["text"] as? String ?? ""
                text += t
                return [.delta(t)]
            }
        case "message_delta":
            if let d = obj["delta"] as? [String: Any], let r = d["stop_reason"] as? String { stopReason = r }
        case "error":
            error = (obj["error"] as? [String: Any])?["message"] as? String ?? "API error"
        default: break
        }
        return []
    }
}
