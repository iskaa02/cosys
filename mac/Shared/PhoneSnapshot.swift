import Foundation

/// One SIM as the phone reports it. type is "5G", "LTE+", "LTE", "3G", "2G" or "" (unknown); signal is 0-4 or -1.
struct SimInfo: Codable, Equatable, Hashable {
    var slot: Int
    /// The phone's subscription id: stays with the SIM (or eSIM profile) whatever slot it's in. Nil from older phones and snapshots.
    var sub: Int? = nil
    /// The name the user gave the SIM on the phone ("Bank"); empty when unknown.
    var name: String? = nil
    var carrier: String
    var type: String
    var signal: Int
    var data: Bool

    init(slot: Int, carrier: String, type: String, signal: Int, data: Bool) {
        self.slot = slot; self.carrier = carrier; self.type = type; self.signal = signal; self.data = data
    }
    init(_ m: [String: Any]) {
        slot = m["slot"] as? Int ?? 0; sub = m["sub"] as? Int; name = m["name"] as? String; carrier = m["carrier"] as? String ?? ""; type = m["type"] as? String ?? ""
        signal = m["signal"] as? Int ?? -1; data = m["data"] as? Bool ?? false
    }

    var label: String {
        if let name, !name.isEmpty { return name }
        return carrier.isEmpty ? "SIM \(slot + 1)" : carrier
    }
    var bars: Double? { signal < 0 ? nil : Double(signal) / 4 }
}

/// What the widget and the Tinycast extension know about the phone. The app writes it to
/// ~/Library/Application Support/Cosys/status.json whenever something changes.
struct PhoneSnapshot: Codable, Equatable {
    var paired: Bool
    var connected: Bool
    var name: String
    var model: String
    var battery: Int          // 0-100, -1 unknown
    var charging: Bool
    var net: String           // "wifi" | "cellular" | "none"
    var signal: Int           // 0-4, -1 unknown
    var carrier: String
    var hotspot: String       // "off" | "enabling" | "on" | "disabling" | "failed" | "unknown"
    var transport: String?    // "Wi-Fi" | "Bluetooth" while connected
    var macOnHotspot: Bool
    var updated: Date
    /// Optional so snapshots written by older builds still load.
    var sims: [SimInfo]? = nil
    /// Package names of the phone's top status bar icons; each is saved as statusIconURL(pkg).
    var notifIcons: [String]? = nil
    /// How many more apps have notifications beyond those icons.
    var moreNotifs: Int? = nil
    /// What's going on right now, for the widget's bottom slot (all optional: older snapshots load without them).
    var call: Call? = nil
    var transfer: Transfer? = nil
    var media: Media? = nil
    var missed: Missed? = nil
    /// Bytes this Mac has used on the phone's hotspot since joining it.
    var hotspotBytes: Int64? = nil

    struct Call: Codable, Equatable { var name: String; var ringing: Bool; var since: Date? }
    struct Transfer: Codable, Equatable { var title: String; var done: Int64; var total: Int64; var outgoing: Bool }
    /// hasArt: the cover is saved at mediaArtURL.
    struct Media: Codable, Equatable { var title: String; var artist: String; var playing: Bool; var hasArt: Bool }
    struct Missed: Codable, Equatable { var count: Int; var name: String; var number: String; var at: Date }

    static var mediaArtURL: URL { directory.appendingPathComponent("media-art.png") }

    static let sample = PhoneSnapshot(
        paired: true, connected: true, name: "Galaxy A56", model: "SM-A566B", battery: 76, charging: false,
        net: "cellular", signal: 3, carrier: "Libyana", hotspot: "off", transport: "Wi-Fi", macOnHotspot: false, updated: .now,
        sims: [SimInfo(slot: 0, carrier: "Libyana", type: "5G", signal: 3, data: true), SimInfo(slot: 1, carrier: "Almadar", type: "LTE", signal: 2, data: false)]
    )

    static func statusIconURL(_ pkg: String) -> URL {
        let safe = pkg.filter { $0.isLetter || $0.isNumber || $0 == "." || $0 == "_" }
        return directory.appendingPathComponent("sbar-\(safe).png")
    }

    var simList: [SimInfo] { sims ?? (carrier.isEmpty && signal < 0 ? [] : [SimInfo(slot: 0, carrier: carrier, type: "", signal: net == "wifi" ? -1 : signal, data: true)]) }
    var dataSim: SimInfo? { simList.first(where: \.data) ?? simList.first }

    /// The real home directory, also from inside the sandboxed widget (whose NSHomeDirectory is its container).
    static var realHome: URL {
        if let pw = getpwuid(getuid()), let dir = pw.pointee.pw_dir { return URL(fileURLWithPath: String(cString: dir)) }
        return FileManager.default.homeDirectoryForCurrentUser
    }

    static var directory: URL { realHome.appendingPathComponent("Library/Application Support/Cosys", isDirectory: true) }
    static var fileURL: URL { directory.appendingPathComponent("status.json") }

    static func load() -> PhoneSnapshot? {
        guard let data = try? Data(contentsOf: fileURL) else { return nil }
        let d = JSONDecoder()
        d.dateDecodingStrategy = .iso8601
        return try? d.decode(PhoneSnapshot.self, from: data)
    }

    func save() {
        let e = JSONEncoder()
        e.dateEncodingStrategy = .iso8601
        e.outputFormatting = [.prettyPrinted, .sortedKeys]
        guard let data = try? e.encode(self) else { return }
        try? FileManager.default.createDirectory(at: Self.directory, withIntermediateDirectories: true)
        try? data.write(to: Self.fileURL, options: .atomic)
    }

    var batterySymbol: String {
        if charging { return "battery.100percent.bolt" }
        switch battery {
        case ..<0: return "battery.0percent"
        case ..<13: return "battery.0percent"
        case ..<38: return "battery.25percent"
        case ..<63: return "battery.50percent"
        case ..<88: return "battery.75percent"
        default: return "battery.100percent"
        }
    }

    var networkLabel: String {
        switch net {
        case "wifi": return "Wi-Fi"
        case "cellular": return carrier.isEmpty ? "Mobile data" : carrier
        default: return "No network"
        }
    }

    var hotspotLabel: String {
        switch hotspot {
        case "on": return "On"
        case "enabling": return "Turning on…"
        case "disabling": return "Turning off…"
        case "failed": return "Couldn't start"
        default: return "Off"
        }
    }

    var hotspotOn: Bool { hotspot == "on" || hotspot == "enabling" }
}
