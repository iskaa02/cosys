import AppKit
import Foundation
import IOKit.ps
import Observation

/// Tells the phone when this Mac needs attention (docs/PROTOCOL.md, "Mac"). macOS says itself when it's too hot or short of
/// memory, so watching costs nothing; storage and battery are looked at once a minute.
@MainActor @Observable
final class MacAlerts {
    /// False when no phone took it: then it's tried again.
    var send: (([String: Any]) -> Bool)?
    private var lastSent: [String: Date] = [:]
    private var memory: DispatchSourceMemoryPressure?
    private var lowBattery = false
    private var lowStorage = false

    var enabled = UserDefaults.standard.object(forKey: "macAlerts") as? Bool ?? true {
        didSet { UserDefaults.standard.set(enabled, forKey: "macAlerts") }
    }

    func start() {
        NotificationCenter.default.addObserver(forName: ProcessInfo.thermalStateDidChangeNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.checkHeat() }
        }
        let m = DispatchSource.makeMemoryPressureSource(eventMask: .critical, queue: .main)
        m.setEventHandler { [weak self] in
            MainActor.assumeIsolated { _ = self?.alert("memory", "Your Mac is out of memory", "Quit an app or two to keep it from stalling.") }
        }
        m.resume()
        memory = m
        Task { [weak self] in
            while let self {
                self.checkHeat(); self.checkStorage(); self.checkBattery()
                try? await Task.sleep(for: .seconds(60))
            }
        }
    }

    private func checkHeat() {
        switch ProcessInfo.processInfo.thermalState {
        case .serious: alert("heat", "Your Mac is running hot", "It's slowing itself down to cool off.")
        case .critical: alert("heat", "Your Mac is too hot", "It's slowed down a lot. Check that its vents aren't covered.")
        default: break
        }
    }

    private func checkStorage() {
        guard let v = try? URL(fileURLWithPath: "/").resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey, .volumeTotalCapacityKey]),
              let free = v.volumeAvailableCapacityForImportantUsage, let total = v.volumeTotalCapacity, total > 0 else { return }
        let share = Double(free) / Double(total)
        // Once each time it fills up, not every half hour until it's cleaned.
        if share > 0.07 { lowStorage = false }
        if share < 0.05, !lowStorage {
            lowStorage = alert("storage", "Your Mac is almost full", "\(ByteCountFormatter.string(fromByteCount: free, countStyle: .file)) left.")
        }
    }

    private func checkBattery() {
        guard let info = IOPSCopyPowerSourcesInfo()?.takeRetainedValue(),
              let list = IOPSCopyPowerSourcesList(info)?.takeRetainedValue() as? [CFTypeRef] else { return }
        for source in list {
            guard let d = IOPSGetPowerSourceDescription(info, source)?.takeUnretainedValue() as? [String: Any],
                  d[kIOPSTypeKey] as? String == kIOPSInternalBatteryType, let level = d[kIOPSCurrentCapacityKey] as? Int else { continue }
            let onBattery = d[kIOPSPowerSourceStateKey] as? String == kIOPSBatteryPowerValue
            if !onBattery || level > 20 { lowBattery = false }
            if onBattery, level <= 15, !lowBattery { lowBattery = alert("battery", "Your Mac's battery is low", "\(level)% left and not charging.") }
        }
    }

    /// Vorssaint's news. Someone at the Mac sees those there, so the phone only hears them when nobody is.
    func event(_ m: [String: Any]) {
        let idle = CGEventSource.secondsSinceLastEventType(.combinedSessionState, eventType: CGEventType(rawValue: ~0)!)
        guard idle > 120 || CGDisplayIsAsleep(CGMainDisplayID()) != 0 else { return }
        let agent = m["agent"] as? String ?? "An agent", project = m["project"] as? String ?? ""
        switch m["kind"] as? String {
        case "download": alert("download", "Download finished", m["name"] as? String ?? "", again: 0)
        case "agent": alert("agent", "\(agent) finished", project.isEmpty ? "The task on your Mac is done." : project, again: 0)
        case "agent_reset": alert("agent_reset", "\(agent)'s limit has reset", "You can carry on.", again: 0)
        default: break
        }
    }

    @discardableResult
    private func alert(_ kind: String, _ title: String, _ text: String, again: TimeInterval = 30 * 60) -> Bool {
        guard enabled, Date.now.timeIntervalSince(lastSent[kind] ?? .distantPast) >= again,
              send?(["t": "mac_alert", "kind": kind, "title": title, "text": text]) == true else { return false }
        lastSent[kind] = .now
        return true
    }

    #if DEBUG
    func test(_ kind: String) { alert(kind, "Test: \(kind)", "This is what an alert looks like.", again: 0) }
    #endif
}
