import Foundation
import Observation

/// SMS on the Mac (docs/PROTOCOL.md, "Messages"). Conversations stay in memory and are fetched from the phone
/// when the Messages tab opens and whenever the phone says its SMS store changed.
@MainActor @Observable
final class MessageCenter {
    struct Thread: Identifiable, Hashable {
        let id: Int64
        let address: String
        let snippet: String
        let date: Date
        let unread: Int
        let fromMe: Bool
    }

    struct Message: Identifiable, Hashable {
        let id: String
        let body: String
        let date: Date
        /// received, sent, pending, failed, or sending (ours, not confirmed yet).
        var status: String
        let slot: Int?
        var why = ""
        var outgoing: Bool { status != "received" }
    }

    var send: (([String: Any]) -> Void)?
    var isConnected: () -> Bool = { false }
    private(set) var allowed: Bool?
    private(set) var threads: [Thread] = []
    private(set) var loadingThreads = false
    private(set) var messages: [Int64: [Message]] = [:]
    private(set) var hasOlder: [Int64: Bool] = [:]
    /// Texts sent from this Mac that the phone hasn't saved yet, by thread (0: not known yet).
    private(set) var outbox: [Int64: [Message]] = [:]
    var selected: Int64? { didSet { if let selected, oldValue != selected { loadThread(selected) } } }
    /// New message: who it goes to.
    var composingTo: String?
    var drafts: [String: String] = [:]
    @ObservationIgnored private(set) var wanted = false
    @ObservationIgnored private var refCount = 0

    /// A contact's name for an address, to match a notification's sender to a conversation.
    @ObservationIgnored var contactName: (String) -> String? = { _ in nil }
    /// The sender to open once their conversation is known.
    @ObservationIgnored private var pendingSender: String?

    // MARK: Requests

    func compose() { pendingSender = nil; selected = nil; composingTo = "" }

    /// The user picked a conversation from the list.
    func select(_ id: Int64?) { pendingSender = nil; composingTo = nil; selected = id }

    /// Opens the conversation a notification came from. Its title is a contact's name or a number, and the
    /// conversations and contacts may still be loading, so it's tried again as they arrive.
    func open(sender: String) {
        composingTo = nil
        let who = sender.filter { !$0.unicodeScalars.contains { $0.properties.isBidiControl } }.trimmingCharacters(in: .whitespaces)
        pendingSender = who
        resolveSender()
        loadThreads()
        // Not much later: by then the user is reading something else.
        Task { try? await Task.sleep(for: .seconds(15)); if pendingSender == who { pendingSender = nil } }
    }

    func resolveSender() {
        guard let who = pendingSender, !who.isEmpty else { return }
        let key = who.contains(where: \.isLetter) ? "" : CallCenter.key(who)
        guard let t = threads.first(where: { $0.address == who || (!key.isEmpty && CallCenter.key($0.address) == key) || contactName($0.address) == who }) else { return }
        pendingSender = nil
        composingTo = nil
        selected = t.id
    }

    func loadThreads() {
        wanted = true
        guard isConnected() else { return }
        loadingThreads = threads.isEmpty
        send?(["t": "sms_threads_get"])
    }

    func loadThread(_ id: Int64, older: Bool = false) {
        guard isConnected() else { return }
        var m: [String: Any] = ["t": "sms_thread_get", "thread": id]
        if older, let first = messages[id]?.first { m["before"] = Int64(first.date.timeIntervalSince1970 * 1000) }
        send?(m)
    }

    /// Sends [body] to [to] from [sim] (nil: the phone's default).
    func sendText(_ body: String, to: String, thread: Int64?, sim: SimInfo?) {
        let text = body.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, !to.isEmpty else { return }
        refCount += 1
        let ref = "m\(refCount)-\(Int(Date.now.timeIntervalSince1970))"
        outbox[thread ?? 0, default: []].append(Message(id: ref, body: text, date: .now, status: "sending", slot: sim?.slot))
        send?(["t": "sms_send", "to": to, "body": text, "slot": sim?.slot ?? -1, "sub": sim?.sub ?? -1, "ref": ref])
    }

    func discard(_ ref: String) {
        for k in outbox.keys { outbox[k]?.removeAll { $0.id == ref } }
    }

    // MARK: Messages from the phone

    func onMessage(_ m: [String: Any]) {
        switch m["t"] as? String {
        case "sms_threads":
            loadingThreads = false
            allowed = m["allowed"] as? Bool ?? allowed
            threads = (m["items"] as? [[String: Any]] ?? []).map {
                Thread(id: ($0["thread"] as? NSNumber)?.int64Value ?? 0, address: $0["address"] as? String ?? "",
                       snippet: $0["snippet"] as? String ?? "", date: Self.date($0["date"]),
                       unread: $0["unread"] as? Int ?? 0, fromMe: $0["out"] as? Bool ?? false)
            }
            resolveSender()
        case "sms_thread":
            allowed = m["allowed"] as? Bool ?? allowed
            let id = (m["thread"] as? NSNumber)?.int64Value ?? 0
            let items = (m["items"] as? [[String: Any]] ?? []).map {
                Message(id: "\(($0["id"] as? NSNumber)?.int64Value ?? 0)", body: $0["body"] as? String ?? "", date: Self.date($0["date"]),
                        status: $0["status"] as? String ?? "received", slot: $0["slot"] as? Int)
            }
            if m["paged"] as? Bool == true { messages[id] = items + (messages[id] ?? []) } else { messages[id] = items }
            hasOlder[id] = m["more"] as? Bool ?? false
            // A text the phone has saved no longer needs its placeholder.
            outbox[id]?.removeAll { o in o.status != "failed" && items.contains { $0.outgoing && $0.body == o.body && $0.date >= o.date.addingTimeInterval(-60) } }
        case "sms_sent":
            let ref = m["ref"] as? String ?? ""
            let thread = (m["thread"] as? NSNumber)?.int64Value ?? 0
            // Texts to someone new were filed under 0 until the phone named the thread.
            if thread != 0, let i = outbox[0]?.firstIndex(where: { $0.id == ref }), let msg = outbox[0]?.remove(at: i) {
                outbox[thread, default: []].append(msg)
                if composingTo != nil { composingTo = nil; selected = thread }
            }
            for k in outbox.keys {
                guard let i = outbox[k]?.firstIndex(where: { $0.id == ref }) else { continue }
                if m["ok"] as? Bool == true { outbox[k]?[i].status = "sent" } else { outbox[k]?[i].status = "failed"; outbox[k]?[i].why = m["why"] as? String ?? "" }
            }
            loadThreads()
            if thread != 0 { loadThread(thread) }
        case "sms_changed":
            loadThreads()
            if let selected { loadThread(selected) }
        default: break
        }
    }

    /// Opens the conversation with [address], or a new message to it when there's none.
    func open(address: String) {
        let key = CallCenter.key(address)
        if let t = threads.first(where: { !key.isEmpty && CallCenter.key($0.address) == key || $0.address == address }) {
            composingTo = nil
            selected = t.id
        } else {
            selected = nil
            composingTo = address
        }
    }

    func sessionStarted() {
        guard wanted else { return }
        loadThreads()
        if let selected { loadThread(selected) }
    }

    func sessionEnded() { loadingThreads = false }

    /// Everything to show in a conversation: the phone's messages, then ours still on the way.
    func conversation(_ id: Int64) -> [Message] { (messages[id] ?? []) + (outbox[id] ?? []) }

    var unreadTotal: Int { threads.reduce(0) { $0 + $1.unread } }

    private static func date(_ v: Any?) -> Date { Date(timeIntervalSince1970: ((v as? NSNumber)?.doubleValue ?? 0) / 1000) }
}
