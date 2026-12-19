import CoreLocation
import CoreWLAN
import Foundation
import SystemConfiguration

/// Joins the phone's hotspot. CoreWLAN first; it needs Location access to see network names, so
/// networksetup is the fallback.
enum WiFiJoiner {
    static var currentSSID: String? { CWWiFiClient.shared().interface()?.ssid() }

    /// The default IPv4 router. On the phone's hotspot, that's the phone.
    static var router: String? {
        guard let store = SCDynamicStoreCreate(nil, "cosys" as CFString, nil, nil),
              let d = SCDynamicStoreCopyValue(store, "State:/Network/Global/IPv4" as CFString) as? [String: Any] else { return nil }
        return d["Router"] as? String
    }

    static func join(ssid: String, password: String) async throws {
        try await Task.detached(priority: .userInitiated) {
            guard let iface = CWWiFiClient.shared().interface() else { throw JoinError("This Mac has no Wi-Fi") }
            if !iface.powerOn() {
                try? iface.setPower(true)
                for _ in 0..<10 where !iface.powerOn() { try await Task.sleep(for: .milliseconds(300)) }
                guard iface.powerOn() else { throw JoinError("Wi-Fi is off on this Mac. Turn it on, then try again.") }
                try await Task.sleep(for: .seconds(1))
            }
            if iface.ssid() == ssid { return }
            // The hotspot can take a few seconds to show up in scans after it reports "on".
            for attempt in 0..<5 {
                if let net = try? iface.scanForNetworks(withName: ssid).first(where: { $0.ssid == ssid }) {
                    do { try iface.associate(to: net, password: password); return } catch {
                        if attempt == 4 { throw JoinError("Couldn't join \(ssid): \(error.localizedDescription)") }
                    }
                }
                try await Task.sleep(for: .seconds(2))
            }
            try networksetup(iface.interfaceName ?? "en0", ssid, password)
        }.value
    }

    private static func networksetup(_ iface: String, _ ssid: String, _ password: String) throws {
        let p = Process()
        p.executableURL = URL(fileURLWithPath: "/usr/sbin/networksetup")
        p.arguments = ["-setairportnetwork", iface, ssid, password]
        let out = Pipe()
        p.standardOutput = out
        p.standardError = out
        try p.run()
        p.waitUntilExit()
        let text = String(data: out.fileHandleForReading.readDataToEndOfFile(), encoding: .utf8) ?? ""
        if p.terminationStatus != 0 || text.localizedCaseInsensitiveContains("error") || text.localizedCaseInsensitiveContains("could not") {
            throw JoinError("Couldn't join \(ssid). Check the hotspot password on your phone.")
        }
    }

    struct JoinError: LocalizedError {
        let message: String
        init(_ m: String) { message = m }
        var errorDescription: String? { message }
    }
}

/// Asks for Location once, because macOS hides Wi-Fi names from apps without it.
@MainActor
final class LocationGate: NSObject, CLLocationManagerDelegate {
    static let shared = LocationGate()
    private let manager = CLLocationManager()
    var status: CLAuthorizationStatus { manager.authorizationStatus }
    var granted: Bool { status == .authorizedAlways || status == .authorized }

    func request() {
        manager.delegate = self
        if manager.authorizationStatus == .notDetermined { manager.requestWhenInUseAuthorization() }
    }
}
