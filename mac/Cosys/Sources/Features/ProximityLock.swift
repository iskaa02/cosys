import AppKit
import CoreGraphics
import Foundation
import os

/// Locks the Mac when the phone moves away, judged by its Bluetooth signal strength. Off by default.
/// It arms only once the phone has been near, and locks at most once per time away, so unlocking while the phone
/// is still away doesn't lock again right away. Keyboard or mouse use holds the lock off: someone is at the Mac,
/// so a weak signal then means a pocket or a body in the way.
@MainActor @Observable
final class ProximityLock {
    enum Distance: Int, CaseIterable, Identifiable {
        case near, medium, far
        var id: Int { rawValue }
        var title: String { switch self { case .near: "A few steps"; case .medium: "Another room"; case .far: "Out of range" } }
        /// Below this smoothed RSSI (dBm) the phone counts as away.
        var threshold: Double { switch self { case .near: -65; case .medium: -78; case .far: -92 } }
    }

    var enabled = UserDefaults.standard.bool(forKey: "lockWhenAway") { didSet { UserDefaults.standard.set(enabled, forKey: "lockWhenAway"); armed = false } }
    var distance = Distance(rawValue: UserDefaults.standard.object(forKey: "lockDistance") as? Int ?? 1) ?? .medium {
        didSet { UserDefaults.standard.set(distance.rawValue, forKey: "lockDistance") }
    }
    /// Seconds the phone must stay away before locking.
    var delay = UserDefaults.standard.object(forKey: "lockDelay") as? Int ?? 20 { didSet { UserDefaults.standard.set(delay, forKey: "lockDelay") } }

    /// How much stronger than the away threshold (dB) the signal must get to arm, so one hovering around the
    /// threshold doesn't lock again and again.
    static let armMargin = 6.0
    private static let log = Logger(subsystem: "app.cosys.mac", category: "lock")

    /// Replaceable so the logic can be tested without locking the Mac.
    @ObservationIgnored var lock: @MainActor (String) -> Void = { ProximityLock.lockScreen(reason: $0) }

    /// Smoothed signal, nil when the phone hasn't been heard for a while.
    private(set) var rssi: Double?
    private(set) var armed = false
    private var lastNear: Date?
    private var lastHeard = Date.distantPast

    /// Feed with every advertisement or RSSI reading from the paired phone.
    func heard(_ value: Int, now: Date = .now) {
        guard value < 0, value > -127 else { return }
        lastHeard = now
        rssi = rssi.map { $0 * 0.8 + Double(value) * 0.2 } ?? Double(value)
    }

    var isNear: Bool { (rssi ?? -200) >= distance.threshold }

    /// Called once a second.
    func tick(now: Date = .now, idle: TimeInterval = ProximityLock.idleTime, screenLocked: Bool = ProximityLock.screenLocked) {
        if now.timeIntervalSince(lastHeard) > 8 { rssi = nil }
        guard enabled else { return }
        if isNear {
            lastNear = now
            if let rssi, rssi >= distance.threshold + Self.armMargin { armed = true }
            return
        }
        guard armed, let lastNear, now.timeIntervalSince(lastNear) >= Double(delay) else { return }
        if screenLocked { armed = false; return }
        // Stays armed, so it still locks once the Mac has been left alone.
        guard idle >= Double(delay) else { return }
        armed = false
        let signal = rssi.map { "\(Int($0)) dBm" } ?? "not heard"
        lock("away: signal \(signal), threshold \(Int(distance.threshold)) dBm, away \(Int(now.timeIntervalSince(lastNear))) s, idle \(Int(idle)) s")
    }

    /// Seconds since the last keyboard, mouse or trackpad input.
    nonisolated static var idleTime: TimeInterval {
        CGEventSource.secondsSinceLastEventType(.hidSystemState, eventType: CGEventType(rawValue: ~0)!)
    }

    nonisolated static var screenLocked: Bool {
        (CGSessionCopyCurrentDictionary() as? [String: Any])?["CGSSessionScreenIsLocked"] as? Bool == true
    }

    /// The same call as the Lock Screen menu item (private, in login.framework); display sleep as a fallback,
    /// which locks when "Require password immediately" is on.
    /// Each lock is logged: `/usr/bin/log show --last 2d --predicate 'subsystem == "app.cosys.mac" AND category == "lock"'`.
    static func lockScreen(reason: String) {
        log.notice("Locking, \(reason, privacy: .public)")
        typealias Lock = @convention(c) () -> Int32
        if let h = dlopen("/System/Library/PrivateFrameworks/login.framework/Versions/Current/login", RTLD_NOW),
           let sym = dlsym(h, "SACLockScreenImmediate") {
            _ = unsafeBitCast(sym, to: Lock.self)()
            return
        }
        let p = Process()
        p.executableURL = URL(fileURLWithPath: "/usr/bin/pmset")
        p.arguments = ["displaysleepnow"]
        try? p.run()
    }
}
