import Foundation

/// A run of unchanged text, or one edit the user can keep or revert.
public enum Segment: Equatable {
    case same(String)
    case change(id: Int, removed: String, added: String, accepted: Bool)
}

public enum WordDiff {
    private static let token = try! NSRegularExpression(pattern: #"\s+|[\p{L}\p{N}'’_-]+|[^\s\p{L}\p{N}]"#)

    public static func tokenize(_ s: String) -> [String] {
        let ns = s as NSString
        return token.matches(in: s, range: NSRange(location: 0, length: ns.length)).map { ns.substring(with: $0.range) }
    }

    /// Word-level diff grouped into toggleable changes. Falls back to one big change for very long texts.
    public static func segments(_ original: String, _ suggestion: String) -> [Segment] {
        let a = tokenize(original), b = tokenize(suggestion)
        let n = a.count, m = b.count
        if n * m > 4_000_000 {
            return original == suggestion ? [.same(original)] : [.change(id: 0, removed: original, added: suggestion, accepted: true)]
        }
        var dp = [[Int]](repeating: [Int](repeating: 0, count: m + 1), count: n + 1)
        if n > 0 && m > 0 {
            for i in stride(from: n - 1, through: 0, by: -1) {
                for j in stride(from: m - 1, through: 0, by: -1) {
                    dp[i][j] = a[i] == b[j] ? dp[i + 1][j + 1] + 1 : max(dp[i + 1][j], dp[i][j + 1])
                }
            }
        }
        var out: [Segment] = []
        var id = 0, rem = "", add = ""
        func flush() {
            if !rem.isEmpty || !add.isEmpty { out.append(.change(id: id, removed: rem, added: add, accepted: true)); id += 1 }
            rem = ""; add = ""
        }
        func same(_ t: String) {
            // A short space between two edits joins them into one change.
            if (!rem.isEmpty || !add.isEmpty) && t.allSatisfy(\.isWhitespace) && t.count <= 2 {
                rem += t; add += t; return
            }
            flush()
            if case .same(let prev)? = out.last { out[out.count - 1] = .same(prev + t) } else { out.append(.same(t)) }
        }
        var i = 0, j = 0
        while i < n && j < m {
            if a[i] == b[j] { same(a[i]); i += 1; j += 1 }
            else if dp[i + 1][j] >= dp[i][j + 1] { rem += a[i]; i += 1 }
            else { add += b[j]; j += 1 }
        }
        while i < n { rem += a[i]; i += 1 }
        while j < m { add += b[j]; j += 1 }
        flush()
        return out
    }

    public static func resolve(_ segs: [Segment]) -> String {
        segs.map { s in
            switch s {
            case .same(let t): return t
            case .change(_, let r, let a, let ok): return ok ? a : r
            }
        }.joined()
    }

    public static func changeCount(_ segs: [Segment]) -> Int {
        segs.filter { if case .change = $0 { return true } else { return false } }.count
    }

    /// Flip one change between accepted and rejected.
    public static func toggle(_ segs: inout [Segment], id: Int) {
        for k in segs.indices {
            if case .change(let cid, let r, let a, let ok) = segs[k], cid == id { segs[k] = .change(id: cid, removed: r, added: a, accepted: !ok) }
        }
    }

    public static func changeRatio(_ original: String, _ segs: [Segment]) -> Double {
        let removed = segs.reduce(0) { acc, s in if case .change(_, let r, _, _) = s { return acc + r.count } else { return acc } }
        return original.isEmpty ? 1 : Double(removed) / Double(original.count)
    }
}
