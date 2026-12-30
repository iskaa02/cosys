import Foundation

/// Finds the links and phone numbers in a text, so they can be clicked.
@MainActor
enum LinkedText {
    private static let detector = try? NSDataDetector(types: NSTextCheckingResult.CheckingType.link.rawValue | NSTextCheckingResult.CheckingType.phoneNumber.rawValue)
    private static let cache = NSCache<NSString, Box>()
    private final class Box { let value: AttributedString; init(_ v: AttributedString) { value = v } }

    static func make(_ text: String) -> AttributedString {
        if let hit = cache.object(forKey: text as NSString) { return hit.value }
        var out = AttributedString(text)
        for m in detector?.matches(in: text, range: NSRange(text.startIndex..., in: text)) ?? [] {
            guard let url = url(m), let r = Range(m.range, in: text),
                  let lo = AttributedString.Index(r.lowerBound, within: out), let hi = AttributedString.Index(r.upperBound, within: out) else { continue }
            out[lo..<hi].link = url
            // The bubble's own color: accent-colored links can't be read on an accent-colored bubble.
            out[lo..<hi].underlineStyle = .single
        }
        cache.setObject(Box(out), forKey: text as NSString)
        return out
    }

    private static func url(_ m: NSTextCheckingResult) -> URL? {
        if let u = m.url { return ["http", "https", "mailto"].contains(u.scheme?.lowercased() ?? "") ? u : nil }
        // Shorter ones are more often codes and amounts than numbers to call.
        guard let n = m.phoneNumber?.filter({ $0.isNumber || $0 == "+" }), n.filter(\.isNumber).count >= 7 else { return nil }
        return URL(string: "tel:" + n)
    }
}
