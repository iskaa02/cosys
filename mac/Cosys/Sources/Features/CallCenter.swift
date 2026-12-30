import AppKit
import IOBluetooth
import Observation

/// Calls from the Mac (docs/PROTOCOL.md, "Calls"). The phone places and ends calls; the audio goes to the headset
/// the phone uses, so calling is offered only while that headset is connected to this Mac too.
/// Recents, contacts and photos stay in memory and are fetched again whenever the Phone window opens.
@MainActor @Observable
final class CallCenter {
    struct Headset: Hashable { let addr: String; let name: String }

    struct Recent: Identifiable, Hashable {
        /// From the call itself, not its place in the list, so a selection stays on its call when the list reloads.
        let id: String
        let number: String, name: String, type: String, label: String
        let date: Date
        let duration: Int
        let slot: Int?
        let contact: Int64?
        var title: String { name.isEmpty ? number : name }
    }

    struct Contact: Identifiable, Hashable {
        struct Phone: Hashable { let number: String; let label: String }
        let id: Int64
        let name: String
        let starred: Bool
        let hasPhoto: Bool
        let phones: [Phone]
    }

    struct Call: Equatable {
        var key: String
        var name: String
        var number: String
        var ringing: Bool
        var since: Date?
        var answerAction: Int?
        var declineAction: Int?
    }

    var send: (([String: Any]) -> Void)?
    /// The Phone window's tab and keypad, here so URLs can set them.
    var tab: PhoneTab = .recents
    var keypadNumber = ""
    var selectedRecent: Recent.ID?
    var selectedContact: Contact.ID?
    /// Goes up each time Edit > Find is chosen.
    var findRequest = 0
    private(set) var phoneHeadsets: [Headset] = []
    private(set) var macHeadsets: [Headset] = []
    /// Whether the phone allows calls (nil until it says).
    private(set) var allowed: Bool?
    private(set) var recents: [Recent] = []
    private(set) var contacts: [Contact] = []
    private(set) var loadingRecents = false
    private(set) var loadingContacts = false
    private(set) var call: Call?
    private(set) var photos: [Int64: NSImage] = [:]
    @ObservationIgnored private var photoRequested: Set<Int64> = []
    /// The ringing call the user declined from the Mac, so it isn't counted as missed.
    @ObservationIgnored var declinedKey: String?
    @ObservationIgnored private var byNumber: [String: Contact] = [:]
    /// The SIM to call and text from, by the phone's subscription id (-1: the phone's default). Kept by id rather than
    /// slot so swapping which SIM or eSIM is in a slot doesn't quietly change it; while that SIM is out, the default is
    /// used, and it's picked again when it's back.
    var simSub = UserDefaults.standard.object(forKey: "callSimSub") as? Int ?? -1 { didSet { UserDefaults.standard.set(simSub, forKey: "callSimSub") } }
    /// The phone's active SIMs.
    var sims: () -> [SimInfo] = { [] }
    /// The chosen SIM, if it's in the phone now.
    var simChoice: SimInfo? { simSub < 0 ? nil : sims().first { $0.sub == simSub } }

    /// Earlier versions kept the slot: turns it into that SIM's id once the phone lists its SIMs with ids.
    func migrateSim(_ list: [SimInfo]) {
        guard let old = UserDefaults.standard.object(forKey: "callSim") as? Int, list.contains(where: { $0.sub != nil }) else { return }
        UserDefaults.standard.removeObject(forKey: "callSim")
        if old >= 0, let s = list.first(where: { $0.slot == old })?.sub { simSub = s }
    }
    #if DEBUG
    /// cosys://debug/headset?shared=1 pretends a headset is shared, for the emulator (which has no Bluetooth).
    var debugShared = false
    #endif

    /// The headset both devices are connected to, if any.
    var shared: Headset? {
        #if DEBUG
        if debugShared { return Headset(addr: "00:00:00:00:00:00", name: "Test Headset") }
        #endif
        return phoneHeadsets.first { p in macHeadsets.contains { $0.addr == p.addr } }
    }

    // MARK: Headsets on this Mac

    /// Connected Bluetooth devices, by address. Called when one connects or disconnects (HeadsetWatcher).
    func refreshMacHeadsets() {
        let devices = (IOBluetoothDevice.pairedDevices() as? [IOBluetoothDevice]) ?? []
        let now = devices.filter { $0.isConnected() }.compactMap { d -> Headset? in
            guard let a = d.addressString else { return nil }
            return Headset(addr: Self.normalize(a), name: d.nameOrAddress ?? "Headset")
        }
        if now != macHeadsets { macHeadsets = now }
    }

    static func normalize(_ addr: String) -> String { addr.uppercased().replacingOccurrences(of: "-", with: ":") }

    // MARK: Messages

    func onMessage(_ m: [String: Any]) {
        switch m["t"] as? String {
        case "headsets":
            phoneHeadsets = (m["devices"] as? [[String: Any]] ?? []).map {
                Headset(addr: Self.normalize($0["addr"] as? String ?? ""), name: $0["name"] as? String ?? "Headset")
            }
            allowed = m["allowed"] as? Bool
        case "calls":
            loadingRecents = false
            allowed = m["allowed"] as? Bool ?? allowed
            recents = (m["items"] as? [[String: Any]] ?? []).map { r in
                Recent(id: "\((r["date"] as? NSNumber)?.int64Value ?? 0)-\(r["number"] as? String ?? "")-\(r["type"] as? String ?? "")", number: r["number"] as? String ?? "", name: r["name"] as? String ?? "", type: r["type"] as? String ?? "in",
                       label: r["label"] as? String ?? "",
                       date: Date(timeIntervalSince1970: ((r["date"] as? NSNumber)?.doubleValue ?? 0) / 1000),
                       duration: (r["dur"] as? NSNumber)?.intValue ?? 0, slot: r["slot"] as? Int,
                       contact: (r["contact"] as? NSNumber)?.int64Value)
            }
        case "contacts":
            loadingContacts = false
            allowed = m["allowed"] as? Bool ?? allowed
            contacts = (m["items"] as? [[String: Any]] ?? []).map { c in
                Contact(id: (c["id"] as? NSNumber)?.int64Value ?? 0, name: c["name"] as? String ?? "",
                        starred: c["star"] as? Bool ?? false, hasPhoto: c["photo"] as? Bool ?? false,
                        phones: (c["phones"] as? [[String: Any]] ?? []).map { Contact.Phone(number: $0["n"] as? String ?? "", label: $0["label"] as? String ?? "") })
            }
            byNumber = [:]
            for c in contacts { for p in c.phones { byNumber[Self.key(p.number)] = c } }
        case "contact_photo":
            let id = (m["id"] as? NSNumber)?.int64Value ?? 0
            if let s = m["jpg"] as? String, let d = Data(base64Encoded: s), let img = NSImage(data: d) { photos[id] = img }
        default: break
        }
    }

    /// From the phone's call notification (the "call" message).
    func callChanged(_ m: [String: Any]) {
        let key = m["key"] as? String ?? ""
        switch m["state"] as? String {
        case "ringing", "active":
            let actions = m["actions"] as? [[String: Any]] ?? []
            func find(_ words: [String]) -> Int? {
                actions.first { a in words.contains { (a["title"] as? String ?? "").lowercased().contains($0) } }?["i"] as? Int
            }
            let since = (m["since"] as? NSNumber).flatMap { $0.int64Value > 0 ? Date(timeIntervalSince1970: $0.doubleValue / 1000) : nil }
            call = Call(key: key, name: m["name"] as? String ?? "", number: m["number"] as? String ?? "",
                        ringing: m["state"] as? String == "ringing", since: since,
                        answerAction: find(["answer", "accept"]), declineAction: find(["decline", "reject", "dismiss", "hang up"]))
        default:
            if call?.key == key || key.isEmpty {
                call = nil
                // The call just landed in the phone's log.
                Task { try? await Task.sleep(for: .seconds(2)); if !recents.isEmpty { loadRecents() } }
            }
        }
    }

    func sessionEnded() {
        phoneHeadsets = []
        call = nil
        loadingRecents = false
        loadingContacts = false
    }

    // MARK: Requests

    /// True once the Phone window has asked for data this run, so a new session fetches it again.
    @ObservationIgnored private(set) var wanted = false
    var isConnected: () -> Bool = { false }

    func loadRecents() { wanted = true; guard isConnected() else { return }; loadingRecents = true; send?(["t": "calls_get"]) }
    func loadContacts() { wanted = true; guard isConnected() else { return }; loadingContacts = true; send?(["t": "contacts_get"]) }

    func photo(_ id: Int64?) -> NSImage? {
        guard let id else { return nil }
        if let p = photos[id] { return p }
        // Called while views draw: ask later, outside the update.
        if !photoRequested.contains(id) {
            photoRequested.insert(id)
            Task { @MainActor in
                if self.contacts.first(where: { $0.id == id })?.hasPhoto ?? true { self.send?(["t": "contact_photo", "id": id]) }
            }
        }
        return nil
    }

    func contact(for number: String) -> Contact? { byNumber[Self.key(number)] }

    /// Numbers compare by their last 9 digits, so "+218 91 234 5678" matches "091-2345678".
    static func key(_ number: String) -> String { String(number.filter(\.isNumber).suffix(9)) }

    /// Who the Call menu would call: whatever is selected or typed in the current tab.
    func target(message: MessageCenter) -> (name: String, number: String)? {
        let number: String? = switch tab {
        case .recents: recents.first { $0.id == selectedRecent }?.number
        case .messages: message.selected.flatMap { id in message.threads.first { $0.id == id }?.address }.flatMap { MessagesPane.canReply($0) ? $0 : nil }
        case .contacts: contacts.first { $0.id == selectedContact }?.phones.first?.number
        case .keypad: keypadNumber
        }
        guard let number, !number.isEmpty else { return nil }
        return (contact(for: number)?.name ?? number, number)
    }

    var canCall: Bool { shared != nil && allowed != false && call == nil }

    func dial(_ number: String) {
        let n = number.filter { $0.isNumber || "+*#,".contains($0) }
        guard !n.isEmpty, canCall else { return }
        send?(["t": "dial", "number": n, "slot": simChoice?.slot ?? -1, "sub": simChoice?.sub ?? -1])
        // Show it right away; the phone's call notification replaces this.
        call = Call(key: "", name: contact(for: n)?.name ?? "", number: n, ringing: false, since: nil)
        Task {
            // Nothing from the phone means the call didn't start.
            try? await Task.sleep(for: .seconds(12))
            if call?.key == "" { call = nil }
        }
    }

    func end() {
        guard let c = call else { return }
        if c.ringing { declinedKey = c.key }
        // Telecom's endCall rejects a ringing call. The dialer's own button is only a fallback when the phone hasn't
        // allowed calls: Samsung's ringing notification only has "Hang up", which doesn't reject the call.
        if c.ringing, allowed == false, let i = c.declineAction { send?(["t": "notif_act", "key": c.key, "i": i]) }
        else { send?(["t": "call_end"]) }
        if c.key.isEmpty { call = nil }
    }

    func answer() {
        guard let c = call, c.ringing else { return }
        if let i = c.answerAction { send?(["t": "notif_act", "key": c.key, "i": i]) } else { send?(["t": "call_answer"]) }
    }
}
