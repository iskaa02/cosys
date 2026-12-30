import AppKit
import CoreWLAN
import Network
import Observation
import ServiceManagement
import WidgetKit

extension String {
    /// Wrapped in a left-to-right isolate, so a name like "اسماعيل's A56" reads correctly in an English UI
    /// instead of the Arabic part flipping the whole line around.
    var ltrIsolated: String { "\u{2066}" + self + "\u{2069}" }
}

/// Phone status as last reported over the link.
struct PhoneStatus: Equatable {
    var name = "Phone", model = "", battery = -1, charging = false, full = false, net = "none", signal = -1, carrier = ""
    var hotspot = "unknown", hotspotSsid = "", hasHotspotCreds = false
    var sims: [SimInfo] = []

    init() {}
    init(_ m: [String: Any]) {
        name = m["name"] as? String ?? "Phone"; model = m["model"] as? String ?? ""
        battery = m["battery"] as? Int ?? -1; charging = m["charging"] as? Bool ?? false; full = m["full"] as? Bool ?? false
        net = m["net"] as? String ?? "none"; signal = m["signal"] as? Int ?? -1; carrier = m["carrier"] as? String ?? ""
        hotspot = m["hotspot"] as? String ?? "unknown"; hotspotSsid = m["hotspotSsid"] as? String ?? ""
        hasHotspotCreds = m["hasHotspotCreds"] as? Bool ?? false
        sims = (m["sims"] as? [[String: Any]] ?? []).map(SimInfo.init)
    }

    var dataSim: SimInfo? { sims.first(where: \.data) ?? sims.first }
}

/// What the phone is playing, as last reported.
struct PhoneMedia: Equatable {
    var app = ""
    var title = ""
    var artist = ""
    var album = ""
    var playing = false
    var canSeek = false
    var duration: Double = 0
    var position: Double = 0
    var speed: Double = 1
    var at = Date.now
    var art: NSImage?

    /// The position now, extrapolated from the last report.
    func position(at now: Date) -> Double {
        let p = playing ? position + now.timeIntervalSince(at) * speed : position
        return duration > 0 ? min(max(p, 0), duration) : max(p, 0)
    }
}

/// Where the user picks a phone to pair with.
enum PairCandidate: Identifiable, Hashable {
    case lan(LanPhone), ble(BlePhone), manual(String)
    var id: String {
        switch self { case .lan(let p): "lan:\(p.name)"; case .ble(let p): "ble:\(p.id)"; case .manual(let h): "manual:\(h)" }
    }
    var title: String {
        switch self { case .lan(let p): p.name; case .ble: "Android phone"; case .manual(let h): h }
    }
    var detail: String {
        switch self { case .lan: "Wi-Fi"; case .ble: "Bluetooth"; case .manual: "Manual address" }
    }
}

@MainActor @Observable
final class AppModel {
    static let shared = AppModel()

    enum Link: Equatable { case unpaired, searching, connected(String) }
    enum Pairing: Equatable { case none, choosing, connecting(String), confirm(code: String, phone: String), waitingPhone(String), failed(String) }
    enum HotspotFlow: Equatable { case idle, enabling, joining, joined, failed(String) }

    private(set) var link: Link = .unpaired
    var pairing: Pairing = .none
    private(set) var hotspotFlow: HotspotFlow = .idle
    private(set) var phone: PhoneStatus?
    private(set) var recent: [MirroredNote] = []
    private(set) var lanPhones: [LanPhone] = []
    private(set) var blePhones: [BlePhone] = []
    private(set) var ringing = false
    /// The phone's top status bar notification icons (package, image), as on its own status bar.
    private(set) var statusIcons: [(pkg: String, image: NSImage)] = []
    private(set) var moreNotifs = 0
    private(set) var lastSeen: Date?
    /// Why the phone can't be reached, when we know (it refused this Mac, or only a different phone is around).
    private(set) var searchHint: String?
    /// When the current session last received anything; checkAlive() compares against it.
    private var lastRx = Date.distantPast
    private let pathMonitor = NWPathMonitor()
    private var lastPathKey: String?
    private var searchingSince: Date?
    private var otherPhoneSeen = false
    var flash: String?   // a short confirmation shown in the menu

    var mirrorNotifications = UserDefaults.standard.object(forKey: "mirror") as? Bool ?? true {
        didSet { UserDefaults.standard.set(mirrorNotifications, forKey: "mirror") }
    }
    var clipboardNotice = UserDefaults.standard.object(forKey: "clipNotice") as? Bool ?? true {
        didSet { UserDefaults.standard.set(clipboardNotice, forKey: "clipNotice") }
    }
    /// host:port to try first, e.g. 127.0.0.1:47800 with "adb forward" for the emulator or a USB phone.
    var manualHost = UserDefaults.standard.string(forKey: "manualHost") ?? "" {
        didSet { UserDefaults.standard.set(manualHost, forKey: "manualHost") }
    }

    private(set) var vault = Vault.load()
    private var session: SecureSession?
    private var pairingSession: SecureSession?
    private var pairingRemote: Task<Bool, Never>?
    private var credsWaiter: CheckedContinuation<HotspotCreds?, Never>?
    private let lan = LanBrowser()
    private var ble: BleLink?
    let notifier = Notifier()
    let transfers = Transfers()
    let macMedia = MacMedia()
    let macControls = MacControls()
    let macAlerts = MacAlerts()
    let proximity = ProximityLock()
    let calls = CallCenter()
    let messages = MessageCenter()
    @ObservationIgnored private var headsets: HeadsetWatcher?
    /// SwiftUI's openWindow, set by the menu bar label.
    @ObservationIgnored var openWindowAction: ((String) -> Void)?
    private(set) var phoneMedia: PhoneMedia?
    /// Bytes this Mac has used on the phone's hotspot since it joined, nil when it isn't on it.
    private(set) var hotspotBytes: UInt64?
    /// Last counter reading; macOS hands apps these counters cut to 32 bits, so usage adds up wrapping deltas.
    private var hotspotLast: (iface: String, rx: UInt32, tx: UInt32)?
    private var batteryLowAlerted = false
    private var batteryFullAlerted = false
    private var lastHotspotOffer = Date.distantPast
    private var lastHotspotOff = Date.distantPast
    private var offline = false
    private var callKey: String?
    /// Calls that rang and haven't been answered yet (key → name, number); one that ends from here was missed.
    @ObservationIgnored private var ringingCalls: [String: (name: String, number: String)] = [:]
    /// Missed calls since the user last looked, for the widget.
    private(set) var missed: PhoneSnapshot.Missed?
    private var mediaArtTitle: String?

    var showCalls = UserDefaults.standard.object(forKey: "showCalls") as? Bool ?? true {
        didSet { UserDefaults.standard.set(showCalls, forKey: "showCalls") }
    }
    var pauseForCalls = UserDefaults.standard.object(forKey: "pauseForCalls") as? Bool ?? true {
        didSet { UserDefaults.standard.set(pauseForCalls, forKey: "pauseForCalls") }
    }
    var batteryAlerts = UserDefaults.standard.object(forKey: "batteryAlerts") as? Bool ?? true {
        didSet { UserDefaults.standard.set(batteryAlerts, forKey: "batteryAlerts") }
    }
    var batteryLowLevel = UserDefaults.standard.object(forKey: "batteryLow") as? Int ?? 20 {
        didSet { UserDefaults.standard.set(batteryLowLevel, forKey: "batteryLow"); batteryLowAlerted = false }
    }
    var batteryFullAlert = UserDefaults.standard.object(forKey: "batteryFull") as? Bool ?? true {
        didSet { UserDefaults.standard.set(batteryFullAlert, forKey: "batteryFull") }
    }
    var offerHotspot = UserDefaults.standard.object(forKey: "offerHotspot") as? Bool ?? true {
        didSet { UserDefaults.standard.set(offerHotspot, forKey: "offerHotspot") }
    }
    private var lastWidgetReload = Date.distantPast
    private var lastSnapshot: PhoneSnapshot?

    var pairedPhone: PairedPhone? { vault.phone }
    var hotspotCreds: HotspotCreds? { vault.hotspot }
    var isConnected: Bool { if case .connected = link { true } else { false } }
    var transport: String? { if case .connected(let t) = link { t } else { nil } }
    var macName: String { Host.current().localizedName ?? "Mac" }

    private init() {
        notifier.model = self
        transfers.model = self
        link = vault.phone == nil ? .unpaired : .searching
        lan.onChange = { [weak self] in self?.lanPhones = $0 }
        lan.start()
        if UserDefaults.standard.bool(forKey: "bleAsked") || vault.phone != nil { startBle() }
        writeSnapshot()
        // After sleep or a network change the old connection usually dies without an error. Check it right away
        // instead of waiting for the 60 s keepalive, and look for the phone on the new network.
        NSWorkspace.shared.notificationCenter.addObserver(forName: NSWorkspace.didWakeNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self else { return }
                self.lan.restart(); self.checkAlive()
                if self.headsets != nil { self.calls.refreshMacHeadsets() }
            }
        }
        pathMonitor.pathUpdateHandler = { [weak self] path in
            let key = "\(path.status)|" + path.availableInterfaces.map(\.name).joined(separator: ",")
            let online = path.status == .satisfied
            Task { @MainActor in self?.networkChanged(key); self?.onlineChanged(online) }
        }
        macMedia.onChange = { [weak self] m in self?.send(m) }
        macControls.send = { [weak self] m in self?.send(m) }
        macControls.sendFiles = { [weak self] urls in self?.transfers.send(urls, choice: "wait") }
        macControls.overBluetooth = { [weak self] in self?.transport == "Bluetooth" }
        macControls.onEvent = { [weak self] m in self?.macAlerts.event(m) }
        macAlerts.send = { [weak self] m in
            guard let self, self.session != nil else { return false }
            self.send(m)
            return true
        }
        macAlerts.start()
        calls.send = { [weak self] m in self?.send(m) }
        calls.isConnected = { [weak self] in self?.session != nil }
        calls.sims = { [weak self] in self?.phone?.sims ?? [] }
        messages.send = { [weak self] m in self?.send(m) }
        messages.contactName = { [weak self] in self?.calls.contact(for: $0)?.name }
        messages.isConnected = { [weak self] in self?.session != nil }
        if macMedia.enabled { macMedia.start() }
        refreshLoginItem()
        Task { [weak self] in
            var n = 0
            while let self {
                try? await Task.sleep(for: .seconds(1))
                n += 1
                self.proximity.tick()
                if n % 2 == 0, self.transport == "Bluetooth" { self.ble?.readConnectedRSSI() }
                if n % 5 == 0 { self.updateHotspotUsage() }
                if n % 60 == 0 { self.headsets?.register() }
                // Calls, transfers and media change without a status message; writeSnapshot only reloads widgets when it matters.
                if n % 2 == 0 { self.writeSnapshot() }
            }
        }
        pathMonitor.start(queue: .main)
        Task { await linkLoop() }
    }

    private func networkChanged(_ key: String) {
        defer { lastPathKey = key }
        guard let old = lastPathKey, old != key else { return }
        lan.restart()
        if transport == "Wi-Fi" { checkAlive(within: 3) }
    }

    /// Pings the phone and drops the session if nothing comes back in time, so a dead link is noticed in seconds.
    func checkAlive(within seconds: Double = 4) {
        guard let s = session else { return }
        let sent = Date.now
        Task {
            try? await s.send(["t": "ping"])
            try? await Task.sleep(for: .seconds(seconds))
            if session === s, lastRx < sent { s.close() }
        }
    }

    /// Bluetooth asks for permission on first use, so it's started only once the user pairs or has paired.
    func startBle() {
        guard ble == nil else { return }
        UserDefaults.standard.set(true, forKey: "bleAsked")
        let b = BleLink()
        b.onChange = { [weak self] in self?.blePhones = $0 }
        b.onRSSI = { [weak self] id, rssi in
            guard let self else { return }
            // Only the paired phone counts: one it has opened a session with, or the only Cosys phone around.
            if b.verified.contains(id) || (b.phones.count == 1 && !self.otherPhoneSeen) { self.proximity.heard(rssi) }
        }
        ble = b
        headsets = HeadsetWatcher { [weak self] in self?.calls.refreshMacHeadsets() }
        calls.refreshMacHeadsets()
    }

    // MARK: Connection loop

    private func linkLoop() async {
        while true {
            if let phone = vault.phone, session == nil, pairing == .none {
                if link != .searching { link = .searching; searchingSince = .now; writeSnapshot() }
                if let s = await connect(to: phone) {
                    searchHint = nil; otherPhoneSeen = false
                    await serve(s)
                    continue
                }
                if searchHint == nil, otherPhoneSeen, Date.now.timeIntervalSince(searchingSince ?? .now) > 20 {
                    searchHint = "A different Cosys phone is nearby, but not \(phone.name.ltrIsolated). If you reinstalled Cosys or cleared its data, forget this phone in Settings and pair again."
                }
                try? await Task.sleep(for: .seconds(3))
            } else {
                try? await Task.sleep(for: .seconds(1))
            }
        }
    }

    private func connect(to phone: PairedPhone) async -> SecureSession? {
        let id = vault.identityKey
        for pipe in await candidatePipes(for: phone) {
            do {
                return try await withTimeout(8, {
                    try await SecureSession.initiate(pipe: pipe, identity: id, myName: Host.current().localizedName ?? "Mac", mode: "conn", expectedPeer: phone.key)
                })
            } catch LinkError.refused {
                searchHint = "\(phone.name.ltrIsolated) doesn't know this Mac anymore. Forget it in Settings and pair again."
            } catch LinkError.wrongPhone {
                otherPhoneSeen = true
            } catch {}
            pipe.close()
        }
        return nil
    }

    /// Ways to reach the paired phone, best first: manual address, Bonjour, then Bluetooth.
    private func candidatePipes(for phone: PairedPhone, lanOnly: Bool = false) async -> [LinkPipe] {
        var pipes: [LinkPipe] = []
        if let ep = manualEndpoint, let p = try? await openTCP(ep) { pipes.append(p) }
        if lanPhones.contains(where: { $0.fingerprint != nil && $0.fingerprint != phone.fingerprint }) { otherPhoneSeen = true }
        for lp in lanPhones where lp.fingerprint == nil || lp.fingerprint == phone.fingerprint {
            if let p = try? await openTCP(lp.endpoint) { pipes.append(p); break }
        }
        // On the phone's hotspot the phone is the router, and Android doesn't advertise over Bonjour there.
        if pipes.isEmpty, maybeOnPhoneHotspot, let router = WiFiJoiner.router,
           let p = try? await openTCP(.hostPort(host: NWEndpoint.Host(router), port: 47800)) {
            pipes.append(p)
        }
        if !lanOnly, pipes.isEmpty, let ble {
            for bp in blePhones.sorted(by: { $0.rssi > $1.rssi }) {
                do { pipes.append(try await ble.open(bp.id, accept: { $0 == phone.fingerprint })); break }
                catch LinkError.wrongPhone { otherPhoneSeen = true } catch {}
            }
        }
        return pipes
    }

    /// Whether the Mac may be on the phone's hotspot. macOS hides the Wi-Fi name from apps without Location access,
    /// so when it can't be read, go by the phone's own hotspot state. The handshake checks the phone's key either way.
    private var maybeOnPhoneHotspot: Bool {
        guard let ssid = vault.hotspot?.ssid, !ssid.isEmpty else { return phone?.hotspot == "on" }
        if let current = WiFiJoiner.currentSSID { return current == ssid }
        return phone?.hotspot == "on" || hotspotFlow == .joined
    }

    private var manualEndpoint: NWEndpoint? {
        let parts = manualHost.trimmingCharacters(in: .whitespaces).split(separator: ":")
        guard parts.count == 2, let port = NWEndpoint.Port(String(parts[1])) else { return nil }
        return .hostPort(host: NWEndpoint.Host(String(parts[0])), port: port)
    }

    private func openTCP(_ ep: NWEndpoint) async throws -> TCPPipe {
        let p = TCPPipe(endpoint: ep)
        try await p.open()
        return p
    }

    private func serve(_ s: SecureSession) async {
        session = s
        link = .connected(s.transport)
        lastSeen = .now
        writeSnapshot()
        lastRx = .now
        transfers.attach(s)
        let apps = AppLinks(s)
        let pushes = AppPushes(s)
        Task { try? await s.send(macMedia.message(withArt: true)) }
        if calls.wanted { calls.loadRecents(); calls.loadContacts() }
        messages.sessionStarted()
        macControls.stop()
        macControls.start()
        let keepalive = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(20))
                guard let self, !Task.isCancelled else { return }
                if Date.now.timeIntervalSince(self.lastRx) > 60 { s.close(); return }
                try? await s.send(["t": "ping"])
                if await self.upgrade(s) { return }
            }
        }
        do {
            while true {
                let raw = try await s.receiveRaw()
                lastRx = .now
                lastSeen = .now
                if raw.first == 1 { transfers.onChunk(raw, from: s); continue }
                if raw.first == 2 { apps.onData(raw); continue }
                guard let m = try? JSONSerialization.jsonObject(with: raw) as? [String: Any] else { continue }
                if (m["t"] as? String)?.hasPrefix("app_") == true { apps.onMessage(m) } else { handle(m, from: s) }
            }
        } catch {}
        keepalive.cancel()
        s.close()
        apps.close()
        pushes.close()
        transfers.detach(s)
        if session === s {
            session = nil
            if vault.phone != nil { link = .searching }
            ringing = false
            statusIcons = []; moreNotifs = 0
            phoneMedia = nil
            macControls.stop()
            calls.sessionEnded()
            messages.sessionEnded()
            writeSnapshot()
        }
    }

    private func send(_ m: [String: Any]) {
        guard let s = session else { return }
        Task { try? await s.send(m) }
    }

    private func handle(_ m: [String: Any], from s: SecureSession) {
        switch m["t"] as? String {
        case "ping": Task { try? await s.send(["t": "pong"]) }
        case "status":
            phone = PhoneStatus(m)
            calls.migrateSim(phone?.sims ?? [])
            checkBattery()
            if vault.phone?.name != phone?.name, let n = phone?.name { vault.phone?.name = n; vault.save() }
            writeSnapshot()
        case "hotspot_creds":
            let c = HotspotCreds(ssid: m["ssid"] as? String ?? "", pass: m["pass"] as? String ?? "")
            vault.hotspot = c; vault.save()
            credsWaiter?.resume(returning: c); credsWaiter = nil
        case "toast":
            let text = m["text"] as? String ?? ""
            // A toast while waiting for the hotspot credentials means the phone has none.
            credsWaiter?.resume(returning: HotspotCreds(ssid: "", pass: "")); credsWaiter = nil
            say(text, title: vault.phone?.name ?? "Phone")
        case "clip":
            let text = m["text"] as? String ?? ""
            NSPasteboard.general.clearContents()
            NSPasteboard.general.setString(text, forType: .string)
            if clipboardNotice { notifier.notice("Copied from \(vault.phone?.name ?? "your phone")", String(text.prefix(120))) }
        case "notif":
            guard let key = m["key"] as? String else { return }
            let pkg = m["pkg"] as? String ?? ""
            if let icon = m["icon"] as? String { notifier.storeIcon(pkg: pkg, base64: icon) }
            let actions = (m["actions"] as? [[String: Any]] ?? []).map {
                MirroredNote.Action(index: $0["i"] as? Int ?? 0, title: $0["title"] as? String ?? "", reply: $0["reply"] as? Bool ?? false)
            }
            let note = MirroredNote(
                key: key, pkg: pkg, app: m["app"] as? String ?? pkg, title: m["title"] as? String ?? "", text: m["text"] as? String ?? "",
                when: Date(timeIntervalSince1970: (m["when"] as? Double ?? Date.now.timeIntervalSince1970 * 1000) / 1000), actions: actions,
                messages: m["messages"] as? [String] ?? []
            )
            recent.removeAll { $0.key == key }
            recent.insert(note, at: 0)
            if recent.count > 20 { recent.removeLast() }
            if mirrorNotifications { notifier.show(note) }
        case "sbar":
            let list = (m["icons"] as? [[String: Any]] ?? []).compactMap { d -> (String, Data)? in
                guard let pkg = d["pkg"] as? String, let png = (d["png"] as? String).flatMap({ Data(base64Encoded: $0) }) else { return nil }
                return (pkg, png)
            }
            try? FileManager.default.createDirectory(at: PhoneSnapshot.directory, withIntermediateDirectories: true)
            statusIcons = list.compactMap { pkg, png in
                try? png.write(to: PhoneSnapshot.statusIconURL(pkg), options: .atomic)
                guard let img = NSImage(data: png) else { return nil }
                img.isTemplate = true
                return (pkg, img)
            }
            moreNotifs = m["more"] as? Int ?? 0
            writeSnapshot()
        case "file_offer", "file_accept", "file_ack", "file_ok", "file_fail", "file_cancel":
            transfers.onMessage(m, from: s)
        case "media": phoneMediaChanged(m)
        case "mac_media_cmd": macMedia.command(m["action"] as? String ?? "", pos: (m["pos"] as? NSNumber)?.int64Value)
        case "mac_watch", "mac_awake_set", "mac_do": macControls.onMessage(m)
        case "call": calls.callChanged(m); callChanged(m)
        case "headsets", "calls", "contacts", "contact_photo": calls.onMessage(m); messages.resolveSender()
        case "sms_threads", "sms_thread", "sms_sent", "sms_changed": messages.onMessage(m)
        case "join_hotspot":
            // The phone wants to send something too big for Bluetooth: join its hotspot so the session moves to Wi-Fi.
            Task { resetHotspotFlow(); await connectViaPhone() }
        case "notif_rm":
            guard let key = m["key"] as? String else { return }
            recent.removeAll { $0.key == key }
            notifier.remove(key: key)
        default: break
        }
    }

    /// Replaces a Bluetooth session with a Wi-Fi one when the phone is reachable over the network. True if it did.
    private func upgrade(_ s: SecureSession) async -> Bool {
        guard s.transport == "Bluetooth", session === s, let phone = vault.phone,
              let pipe = await candidatePipes(for: phone, lanOnly: true).first else { return false }
        guard let better = try? await SecureSession.initiate(pipe: pipe, identity: vault.identityKey, myName: macName, mode: "conn", expectedPeer: phone.key),
              session === s else { pipe.close(); return false }
        s.close()
        Task { await serve(better) }
        return true
    }

    // MARK: Media, calls, battery, hotspot offer, data used

    private func phoneMediaChanged(_ m: [String: Any]) {
        guard m["active"] as? Bool == true else { phoneMedia = nil; return }
        var p = phoneMedia ?? PhoneMedia()
        p.app = m["app"] as? String ?? ""; p.title = m["title"] as? String ?? ""; p.artist = m["artist"] as? String ?? ""
        p.album = m["album"] as? String ?? ""; p.playing = m["playing"] as? Bool ?? false; p.canSeek = m["canSeek"] as? Bool ?? false
        p.duration = Double((m["dur"] as? NSNumber)?.int64Value ?? 0) / 1000
        p.position = Double((m["pos"] as? NSNumber)?.int64Value ?? 0) / 1000
        p.speed = (m["speed"] as? NSNumber)?.doubleValue ?? 1
        p.at = (m["at"] as? NSNumber).map { Date(timeIntervalSince1970: $0.doubleValue / 1000) } ?? .now
        if let a = m["art"] as? String { p.art = Data(base64Encoded: a).flatMap(NSImage.init(data:)) }
        phoneMedia = p
    }

    func phoneMediaCommand(_ action: String, pos: Double? = nil) {
        var m: [String: Any] = ["t": "media_cmd", "action": action]
        if let pos { m["pos"] = Int64(pos * 1000) }
        send(m)
        // Show the change right away; the phone's report follows.
        if action == "toggle" || action == "play" || action == "pause", var p = phoneMedia {
            p.position = p.position(at: .now); p.at = .now
            p.playing = action == "toggle" ? !p.playing : action == "play"
            phoneMedia = p
        }
    }

    private func callChanged(_ m: [String: Any]) {
        let key = m["key"] as? String ?? ""
        switch m["state"] as? String {
        case "ringing":
            callKey = key
            ringingCalls[key] = (m["name"] as? String ?? "", m["number"] as? String ?? "")
            writeSnapshot()
            if pauseForCalls { macMedia.pauseForCall() }
            CallAlert.update(self)
        case "active":
            ringingCalls[key] = nil
            CallAlert.update(self)
            writeSnapshot()
        default:
            CallAlert.update(self)
            if callKey == key { callKey = nil; macMedia.resumeAfterCall() }
            if let r = ringingCalls.removeValue(forKey: key), calls.declinedKey != key {
                missed = PhoneSnapshot.Missed(count: (missed?.count ?? 0) + 1, name: r.name, number: r.number, at: .now)
            }
            Task { try? await Task.sleep(for: .milliseconds(100)); writeSnapshot() }
        }
    }

    private func checkBattery() {
        guard let p = phone, p.battery >= 0 else { return }
        let name = vault.phone?.name ?? "Your phone"
        if p.charging || p.battery > batteryLowLevel + 5 { batteryLowAlerted = false }
        if !p.charging { batteryFullAlerted = false }
        guard batteryAlerts else { return }
        if !p.charging, p.battery <= batteryLowLevel, !batteryLowAlerted {
            batteryLowAlerted = true
            notifier.notice("\(name) battery is low", "\(p.battery)% left. Plug it in soon.")
        }
        if batteryFullAlert, p.charging, p.full || p.battery >= 100, !batteryFullAlerted {
            batteryFullAlerted = true
            notifier.notice(p.battery >= 100 ? "\(name) is fully charged" : "\(name) is charged to \(p.battery)%", "You can unplug it.")
        }
    }

    /// When the Mac loses its internet for a few seconds, offer to connect through the phone's hotspot.
    private func onlineChanged(_ online: Bool) {
        let was = offline
        offline = !online
        if online { notifier.remove(key: "offer-hotspot"); return }
        guard !was else { return }
        Task {
            // Give Wi-Fi a moment to come back, and the phone a moment to reconnect over Bluetooth.
            for _ in 0..<20 {
                try? await Task.sleep(for: .seconds(1))
                if !offline { return }
                if session != nil, Date.now.timeIntervalSince(lastHotspotOffer) > 600 { break }
            }
            guard offline, offerHotspot, session != nil, phone?.hasHotspotCreds == true || vault.hotspot != nil,
                  hotspotFlow != .enabling, hotspotFlow != .joining,
                  Date.now.timeIntervalSince(lastHotspotOffer) > 600, Date.now.timeIntervalSince(lastHotspotOff) > 120 else { return }
            lastHotspotOffer = .now
            notifier.offerHotspot(phone: vault.phone?.name ?? "your phone")
        }
    }

    private func updateHotspotUsage() {
        let iface = CWWiFiClient.shared().interface()
        guard let ssid = vault.hotspot?.ssid, !ssid.isEmpty, let name = iface?.interfaceName,
              iface?.ssid() == ssid || (hotspotFlow == .joined && phone?.hotspot == "on"),
              let c = InterfaceCounters.bytes(name) else {
            hotspotLast = nil; hotspotBytes = nil
            return
        }
        let rx = UInt32(truncatingIfNeeded: c.rx), tx = UInt32(truncatingIfNeeded: c.tx)
        if let last = hotspotLast, last.iface == name {
            hotspotBytes = (hotspotBytes ?? 0) + UInt64(rx &- last.rx) + UInt64(tx &- last.tx)
        } else {
            hotspotBytes = 0
        }
        hotspotLast = (name, rx, tx)
    }

    // MARK: Actions

    /// Confirms something in the menu panel, or in a notification when the panel isn't open to show it.
    func say(_ text: String, title: String = "Cosys", detail: String? = nil) {
        if AppPresence.menuPanelVisible { flash = text }
        else if let detail { notifier.confirm(text, detail) }
        else { notifier.confirm(title, text) }
    }

    private static let smsApps: Set<String> = ["com.samsung.android.messaging", "com.google.android.apps.messaging", "com.android.mms", "com.android.messaging"]

    /// A mirrored notification was clicked: a text opens its conversation, anything else the menu panel, which lists it.
    func openNotification(pkg: String, title: String) {
        guard Self.smsApps.contains(pkg) else { AppPresence.openMenuPanel(); return }
        messages.open(sender: title)
        PhoneWindow.show(tab: .messages)
    }

    /// Fetches everything the Phone window shows again.
    func refreshPhoneData() {
        calls.loadRecents(); calls.loadContacts(); messages.loadThreads()
        if let id = messages.selected { messages.loadThread(id) }
    }

    /// Sends files to the phone (Send File… button, drag and drop, cosys://send-file?path=…).
    func sendFiles(_ urls: [URL]) { transfers.send(urls) }

    func chooseFilesToSend() {
        NSApp.activate()
        let panel = NSOpenPanel()
        panel.allowsMultipleSelection = true
        panel.canChooseDirectories = false
        panel.prompt = "Send"
        panel.message = "Send to \((vault.phone?.name ?? "your phone").ltrIsolated)"
        if panel.runModal() == .OK { sendFiles(panel.urls) }
    }

    /// [quiet]: whoever asked confirms it itself, so only problems are shown.
    func sendClipboard(quiet: Bool = false) {
        guard let text = NSPasteboard.general.string(forType: .string), !text.isEmpty else { say("Clipboard is empty"); return }
        // Frames are capped at 16 MiB, and 1 MB already takes about 10 s over Bluetooth.
        guard text.utf8.count <= 1_000_000 else { say("Clipboard is too big to send (over 1 MB)"); return }
        guard session != nil else { say("Phone isn't connected"); return }
        send(["t": "clip", "text": text])
        if !quiet { say("Clipboard sent to \((vault.phone?.name ?? "phone").ltrIsolated)") }
    }

    func toggleRing() {
        ringing.toggle()
        send(["t": "ring", "on": ringing])
    }

    func dismissOnPhone(_ key: String) {
        recent.removeAll { $0.key == key }
        send(["t": "notif_rm", "key": key])
    }

    func runAction(key: String, index: Int, reply: String?) {
        var m: [String: Any] = ["t": "notif_act", "key": key, "i": index]
        if let reply { m["reply"] = reply }
        send(m)
    }

    func clearRecent() {
        for n in recent { notifier.remove(key: n.key) }
        recent.removeAll()
    }

    /// One click: turn the phone's hotspot on and join it.
    func connectViaPhone() async {
        guard hotspotFlow != .enabling, hotspotFlow != .joining else { return }
        await runHotspotFlow()
        // The panel shows how it went; started from anywhere else, a notification has to.
        guard !AppPresence.menuPanelVisible else { return }
        let name = (vault.phone?.name ?? "your phone").ltrIsolated
        switch hotspotFlow {
        case .failed(let why): notifier.notice("Couldn't connect through \(name)", why)
        case .joined: notifier.confirm("Connected", "This Mac is online through \(name).")
        default: break
        }
    }

    private func runHotspotFlow() async {
        guard let s = session else { hotspotFlow = .failed("Your phone isn't connected"); return }
        hotspotFlow = .enabling
        LocationGate.shared.request()
        // Always ask: the password may have changed on the phone. The saved copy is only a fallback for no answer.
        let fetched: HotspotCreds? = await withCheckedContinuation { c in
            credsWaiter = c
            Task { try? await s.send(["t": "get_hotspot_creds"]) }
            Task { try? await Task.sleep(for: .seconds(5)); if let w = credsWaiter { credsWaiter = nil; w.resume(returning: nil) } }
        }
        guard let creds = fetched ?? vault.hotspot, !creds.ssid.isEmpty else {
            hotspotFlow = .failed("Set the hotspot password in Cosys on your phone")
            return
        }
        if phone?.hotspot != "on" {
            var sentOn = session
            try? await sentOn?.send(["t": "hotspot", "on": true])
            let deadline = Date.now + 25
            var lastProbe = Date.now
            while phone?.hotspot != "on" && phone?.hotspot != "failed" && Date.now < deadline {
                try? await Task.sleep(for: .milliseconds(250))
                // The phone's Wi-Fi goes off when its hotspot starts, which silently kills a Wi-Fi session. Probe it so
                // the Mac reconnects over Bluetooth in seconds and sees the hotspot come on.
                if Date.now.timeIntervalSince(lastProbe) > 4 { lastProbe = .now; checkAlive(within: 3) }
                // If the command went out on a session that died, send it again on the new one.
                if let cur = session, cur !== sentOn, phone?.hotspot == "off" || phone?.hotspot == "unknown" {
                    sentOn = cur
                    try? await cur.send(["t": "hotspot", "on": true])
                }
            }
            if phone?.hotspot == "failed" {
                hotspotFlow = .failed("Your phone couldn't start its hotspot. Try again, or turn it on from the phone.")
                return
            }
        }
        // Join even if the phone never reported "on": its state can be stale (the hotspot was already on, so
        // the routine changed nothing), and a scan is the real test.
        let reportedOn = phone?.hotspot == "on"
        hotspotFlow = .joining
        do {
            try await WiFiJoiner.join(ssid: creds.ssid, password: creds.pass)
            hotspotFlow = .joined
            // Move the session to Wi-Fi now rather than at the next keepalive, so waiting file transfers start.
            for _ in 0..<8 {
                guard let s = session, s.transport == "Bluetooth" else { break }
                if await upgrade(s) { break }
                try? await Task.sleep(for: .seconds(1.5))
            }
        } catch {
            hotspotFlow = .failed(reportedOn ? error.localizedDescription : "Hotspot didn't turn on. Check the routine on your phone.")
        }
        writeSnapshot()
    }

    func turnOffHotspot() {
        lastHotspotOff = .now
        send(["t": "hotspot", "on": false])
        hotspotFlow = .idle
    }

    func resetHotspotFlow() { if case .failed = hotspotFlow { hotspotFlow = .idle } }

    // MARK: Pairing

    var pairCandidates: [PairCandidate] {
        var list: [PairCandidate] = lanPhones.map { .lan($0) }
        if lanPhones.isEmpty { list += blePhones.sorted { $0.rssi > $1.rssi }.prefix(3).map { .ble($0) } }
        if manualEndpoint != nil { list.append(.manual(manualHost)) }
        return list
    }

    func beginPairing() {
        startBle()
        lan.restart()
        pairing = .choosing
    }

    func cancelPairing() {
        if let s = pairingSession { Task { try? await s.send(["t": "pair_no"]); s.close() } }
        pairingSession = nil
        pairingRemote?.cancel()
        pairingRemote = nil
        pairing = .none
    }

    func pair(with c: PairCandidate) async {
        pairing = .connecting(c.title)
        session?.close()
        do {
            let pipe: LinkPipe
            switch c {
            case .lan(let p): pipe = try await openTCP(p.endpoint)
            case .manual: guard let ep = manualEndpoint else { throw LinkError.closed }; pipe = try await openTCP(ep)
            case .ble(let p): guard let ble else { throw LinkError.closed }; pipe = try await ble.open(p.id, accept: { _ in true })
            }
            let id = vault.identityKey
            let s = try await withTimeout(10) {
                try await SecureSession.initiate(pipe: pipe, identity: id, myName: Host.current().localizedName ?? "Mac", mode: "pair", expectedPeer: nil)
            }
            pairingSession = s
            let remote = Task { () -> Bool in
                guard let m = try? await s.receive() else { return false }
                return m["t"] as? String == "pair_ok"
            }
            pairingRemote = remote
            pairing = .confirm(code: s.sas, phone: s.peerName)
            Task {
                if await !remote.value, pairingSession === s, case .confirm = pairing {
                    pairing = .failed("Pairing was cancelled on the phone")
                    s.close(); pairingSession = nil
                }
            }
        } catch LinkError.refused {
            pairing = .failed("Your phone isn't accepting pairing. Open Cosys on it, go to Pair a Mac, keep that screen open and try again.")
        } catch {
            pairing = .failed(error.localizedDescription)
        }
    }

    func confirmPairing() async {
        guard let s = pairingSession, let remote = pairingRemote, case .confirm(_, let name) = pairing else { return }
        pairing = .waitingPhone(name)
        do { try await s.send(["t": "pair_ok"]) } catch { pairing = .failed(error.localizedDescription); return }
        let ok = await remote.value
        pairingSession = nil
        pairingRemote = nil
        guard ok else { pairing = .failed("Pairing was cancelled on the phone"); s.close(); return }
        vault.phone = PairedPhone(key: s.peerStatic, name: s.peerName)
        vault.hotspot = nil
        vault.save()
        pairing = .none
        notifier.requestAuthorization()
        Task { await serve(s) }
    }

    func forgetPhone() {
        session?.close()
        vault.phone = nil
        vault.hotspot = nil
        vault.save()
        phone = nil
        link = .unpaired
        recent.removeAll()
        writeSnapshot()
    }

    // MARK: Widget, Tinycast and login item

    private func writeSnapshot() {
        let p = phone ?? PhoneStatus()
        var snap = PhoneSnapshot(
            paired: vault.phone != nil, connected: isConnected, name: vault.phone?.name ?? p.name, model: p.model,
            battery: p.battery, charging: p.charging, net: p.net, signal: p.signal, carrier: p.carrier,
            hotspot: isConnected ? p.hotspot : "unknown", transport: transport,
            macOnHotspot: hotspotFlow == .joined || (vault.hotspot != nil && WiFiJoiner.currentSSID == vault.hotspot?.ssid),
            updated: lastSeen ?? .now,
            sims: isConnected ? p.sims : lastSnapshot?.sims, notifIcons: isConnected ? statusIcons.map(\.pkg) : [],
            moreNotifs: isConnected ? moreNotifs : 0
        )
        if isConnected {
            if let c = calls.call { snap.call = .init(name: c.name.isEmpty ? c.number : c.name, ringing: c.ringing, since: c.since) }
            let items = transfers.items
            if let t = items.first(where: { $0.phase == .active }) ?? items.first {
                snap.transfer = .init(title: t.title, done: t.done, total: t.total, outgoing: t.outgoing)
            }
            if let p = phoneMedia, !p.title.isEmpty {
                if mediaArtTitle != p.title {
                    mediaArtTitle = p.title
                    if let tiff = p.art?.tiffRepresentation, let png = NSBitmapImageRep(data: tiff)?.representation(using: .png, properties: [:]) {
                        try? png.write(to: PhoneSnapshot.mediaArtURL, options: .atomic)
                    } else {
                        try? FileManager.default.removeItem(at: PhoneSnapshot.mediaArtURL)
                    }
                }
                snap.media = .init(title: p.title, artist: p.artist, playing: p.playing, hasArt: p.art != nil)
            }
            snap.hotspotBytes = hotspotBytes.map { Int64($0) }
        }
        snap.missed = missed
        let old = lastSnapshot
        // Called every 2 s: write and reload only when something changed.
        var same = old; same?.updated = snap.updated
        if same == snap { return }
        lastSnapshot = snap
        snap.save()
        // Widgets have a reload budget: reload for meaningful changes, or at most every 5 minutes.
        let meaningful = old == nil || old?.connected != snap.connected || old?.hotspot != snap.hotspot || old?.charging != snap.charging
            || abs((old?.battery ?? 0) - snap.battery) >= 5 || old?.paired != snap.paired
            || old?.notifIcons != snap.notifIcons || old?.moreNotifs != snap.moreNotifs
            || old?.sims?.map({ "\($0.label)\($0.type)\($0.data)" }) != snap.sims?.map({ "\($0.label)\($0.type)\($0.data)" })
            || old?.call != snap.call || old?.media != snap.media || old?.missed != snap.missed
            || old?.transfer?.title != snap.transfer?.title || old?.transfer.map(Self.quarter) != snap.transfer.map(Self.quarter)
            || (old?.hotspotBytes ?? -1) / 50_000_000 != (snap.hotspotBytes ?? -1) / 50_000_000
        if meaningful || Date.now.timeIntervalSince(lastWidgetReload) > 300 {
            lastWidgetReload = .now
            WidgetCenter.shared.reloadAllTimelines()
        }
    }

    /// Transfer progress in quarters, so a transfer reloads the widget a few times rather than every chunk.
    private static func quarter(_ t: PhoneSnapshot.Transfer) -> Int64 { t.total > 0 ? t.done * 4 / t.total : 0 }

    /// The user saw the missed calls (opened Recents or called back).
    func clearMissed() { guard missed != nil else { return }; missed = nil; writeSnapshot() }

    /// macOS remembers the login item by where the app was, so an app that moved to Applications registers again.
    func refreshLoginItem() {
        let path = Bundle.main.bundlePath
        guard path.hasPrefix("/Applications/"), UserDefaults.standard.string(forKey: "loginItemPath") != path else { return }
        if launchAtLogin { launchAtLogin = false; launchAtLogin = true }
        UserDefaults.standard.set(path, forKey: "loginItemPath")
    }

    var launchAtLogin: Bool {
        get { SMAppService.mainApp.status == .enabled }
        set { try? newValue ? SMAppService.mainApp.register() : SMAppService.mainApp.unregister() }
    }

    /// cosys://hotspot, cosys://hotspot-off, cosys://send-clipboard[?quiet=1], cosys://send-file[?path=…&path=…], cosys://ring, cosys://pair,
    /// and for the widget's buttons cosys://call-end, cosys://call-answer, cosys://media?action=…
    func open(url: URL) {
        switch url.host() {
        case "hotspot": Task { await connectViaPhone() }
        case "hotspot-off": turnOffHotspot()
        case "send-clipboard": sendClipboard(quiet: url.query()?.contains("quiet=1") == true)
        case "send-file":
            let paths = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.filter { $0.name == "path" }.compactMap(\.value) ?? []
            if paths.isEmpty { chooseFilesToSend() } else { sendFiles(paths.map { URL(fileURLWithPath: $0) }) }
        case "ring": toggleRing()
        case "pair": beginPairing()
        case "phone":
            let t = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "tab" }?.value
            if t == nil || t == "recents" { clearMissed() }
            PhoneWindow.show(tab: PhoneTab.allCases.first { $0.rawValue.lowercased() == t?.lowercased() })
        case "messages":
            // cosys://messages[?to=…]: the Messages tab, with a conversation or new message to [to].
            if let to = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first(where: { $0.name == "to" })?.value { messages.open(address: to) }
            PhoneWindow.show(tab: .messages)
        case "call":
            // cosys://call?number=…: dials when a headset is shared, otherwise opens the keypad.
            let n = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "number" }?.value ?? ""
            clearMissed()
            if calls.canCall, !n.isEmpty { calls.dial(n) } else { calls.keypadNumber = n; PhoneWindow.show(tab: .keypad) }
        case "call-end": calls.end()
        case "call-answer": calls.answer()
        case "media":
            // cosys://media?action=toggle|next|previous: the phone's player (widget buttons).
            phoneMediaCommand(URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "action" }?.value ?? "toggle")
            writeSnapshot()
        #if DEBUG
        case "debug": debug(url)
        #endif
        default: break
        }
    }

    #if DEBUG
    /// Test hooks, debug builds only: cosys://debug/pair?host=127.0.0.1:47800, cosys://debug/confirm, cosys://debug/window
    private func debug(_ url: URL) {
        let q = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        switch url.path() {
        case "/pair":
            if let h = q.first(where: { $0.name == "host" })?.value { manualHost = h }
            beginPairing()
            Task { await pair(with: .manual(manualHost)) }
        case "/confirm": Task { await confirmPairing() }
        case "/window": DebugWindow.show()
        case "/headset": calls.debugShared = q.first { $0.name == "shared" }?.value == "1"
        case "/fake-call":
            // cosys://debug/fake-call?state=ringing|active|ended: shows the in-call UI without a call.
            let state = q.first { $0.name == "state" }?.value ?? "ringing"
            calls.callChanged(["t": "call", "state": state, "key": "debug", "name": "Test Caller", "number": "0912345678",
                               "since": state == "active" ? Int64(Date.now.timeIntervalSince1970 * 1000) - 42_000 : 0,
                               "actions": [["i": 0, "title": "Decline"], ["i": 1, "title": "Answer"]]])
            CallAlert.update(self)
        case "/chat":
            // cosys://debug/chat: a conversation's notification growing with each message, 2 s apart.
            let said = ["hey are you home?", "I'm outside", "it's cold, hurry up", "your code is 482913"]
            Task {
                for i in said.indices {
                    notifier.show(MirroredNote(key: "debug-chat", pkg: "debug", app: "Test Chat", title: "Sara", text: said[i], when: .now,
                                               actions: [], messages: Array(said[...i].suffix(3))))
                    try? await Task.sleep(for: .seconds(2))
                }
            }
        case "/open-note":
            // cosys://debug/open-note?pkg=…&title=…: what clicking that notification does.
            openNotification(pkg: q.first { $0.name == "pkg" }?.value ?? "", title: q.first { $0.name == "title" }?.value ?? "")
        case "/mac-alert": macAlerts.test(q.first { $0.name == "kind" }?.value ?? "heat")
        case "/say": say(q.first { $0.name == "text" }?.value ?? "Test")
        case "/settings": DebugWindow.showSettings(tab: q.first { $0.name == "tab" }?.value ?? "General")
        case "/widget": DebugWindow.renderWidgets()
        case "/send-file":
            // cosys://debug/send-file?path=…&choice=wait|hotspot: answers the Bluetooth question without the alert.
            transfers.send(q.filter { $0.name == "path" }.compactMap(\.value).map { URL(fileURLWithPath: $0) }, choice: q.first { $0.name == "choice" }?.value)
        default: break
        }
    }
    #endif
}
