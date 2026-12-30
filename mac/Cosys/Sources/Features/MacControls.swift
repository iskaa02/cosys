import AppKit
import Foundation
import Network

/// This Mac's load and controls, for the phone (docs/PROTOCOL.md, "Mac"). They come from Vorssaint, a separate app,
/// over the socket its local build opens. Connected as long as the phone is, for the events; anything that costs
/// is only asked for while the phone shows it.
@MainActor
final class MacControls {
    nonisolated static let socket = URL.applicationSupportDirectory.appending(path: "com.vorssaint.utils/cosys.sock").path
    /// The phone repeats that it's watching every 30 s; one that went away without a word stops costing anything.
    private static let lease: TimeInterval = 75
    /// macOS itself, which holds the Mac awake for moments at a time: not something the user could act on.
    private static let system: Set = ["runningboardd", "bluetoothd", "coreaudiod", "powerd", "mobileassetd", "sharingd", "apsd", "nsurlsessiond"]
    /// What the phone may ask Vorssaint for, and what it's told as it is.
    private static let commands: Set = ["sound", "app_volume", "brightness", "busy", "quit", "clips", "clip", "screenshot"]
    private static let answers: Set = ["sound", "displays", "busy", "clips", "downloads", "agents", "quitting", "failed"]

    var send: (([String: Any]) -> Void)?
    var sendFiles: (([URL]) -> Void)?
    /// A finished download or agent task, worth a notification on the phone.
    var onEvent: (([String: Any]) -> Void)?
    var overBluetooth: (() -> Bool)?
    private var watchedUntil = Date.distantPast
    private var follower: Task<Void, Never>?
    private var connection: NWConnection?
    private var lastAwake: NSDictionary?
    private var watching: Bool { Date.now < watchedUntil }

    func start() {
        guard follower == nil else { return }
        follower = Task { await follow() }
    }

    func stop() {
        follower?.cancel()
        follower = nil
        connection?.cancel()
        connection = nil
        lastAwake = nil
        watchedUntil = .distantPast
    }

    func onMessage(_ m: [String: Any]) {
        switch m["t"] as? String {
        case "mac_watch":
            let on = m["on"] as? Bool == true, was = watching
            watchedUntil = on ? .now.addingTimeInterval(Self.lease) : .distantPast
            // Said again each time: a feature turned on in Vorssaint meanwhile then shows up.
            if on {
                if !was { lastAwake = nil }
                // Without a connection, follow() says so once it has tried.
                if connection != nil { watch() }
            } else if was { tell(["cmd": "stats", "on": false]) }
        case "mac_awake_set":
            guard let on = m["on"] as? Bool else { return }
            tell(["cmd": "awake", "on": on, "minutes": (m["minutes"] as? NSNumber)?.intValue ?? 0])
        case "mac_do":
            guard let cmd = m["cmd"] as? String, Self.commands.contains(cmd) else { return }
            guard connection != nil else { return failed("Vorssaint isn't running on your Mac") }
            var m = m
            m["t"] = nil
            // Bluetooth carries about 22 KB/s: a full Retina screen would take minutes.
            if cmd == "screenshot" { m["max"] = overBluetooth?() == true ? 1440 : 0 }
            tell(m)
        default: break
        }
    }

    private func watch() {
        tell(["cmd": "awake_get"])
        tell(["cmd": "stats", "on": true])
    }

    private func follow() async {
        while !Task.isCancelled {
            if AppLinks.isOurSocket(Self.socket) {
                let c = NWConnection(to: .unix(path: Self.socket), using: .tcp)
                // Vorssaint leaves its socket's file behind when it quits: nobody answers there, and Network would wait.
                c.stateUpdateHandler = { state in
                    switch state { case .waiting, .failed: c.cancel(); default: break }
                }
                c.start(queue: .main)
                let ticker = Task { [weak self] in
                    var n = 0, was = false
                    while !Task.isCancelled {
                        try? await Task.sleep(for: .seconds(10))
                        guard let self, !Task.isCancelled else { return }
                        n += 1
                        // Who else keeps the Mac awake changes without Vorssaint saying so.
                        if self.watching { self.tell(["cmd": "awake_get"]) } else if was { self.tell(["cmd": "stats", "on": false]) }
                        was = self.watching
                        if n % 6 == 0 { self.tell(["cmd": "events", "on": true]) }
                    }
                }
                await relay(c)
                ticker.cancel()
                c.cancel()
                if Task.isCancelled { return }
                connection = nil
                lastAwake = nil
            }
            if watching { send?(["t": "mac_stats", "ok": false]) }
            try? await Task.sleep(for: .seconds(5))
        }
    }

    private func relay(_ c: NWConnection) async {
        var pending = Data()
        while !Task.isCancelled, let bytes = await AppLinks.read(c, atMost: 256 * 1024) {
            // Only the new bytes can hold the end of the line: a long clipboard text comes in many pieces.
            var from = pending.count
            pending.append(bytes)
            while let end = pending[from...].firstIndex(of: 0x0A) {
                let line = pending[..<end]
                if !Task.isCancelled, let m = try? JSONSerialization.jsonObject(with: line) as? [String: Any] { fromBridge(m, c) }
                pending = Data(pending[(end + 1)...])
                from = 0
            }
            if pending.count > 16 * 1024 * 1024 { return }
        }
    }

    private func fromBridge(_ m: [String: Any], _ c: NWConnection) {
        var m = m
        let t = m["t"] as? String ?? ""
        switch t {
        case "hello":
            connection = c
            tell(["cmd": "events", "on": true])
            if watching { watch() }
        case "stats":
            guard m.count > 1 else { return }   // nothing measured yet
            m["t"] = "mac_stats"; m["ok"] = true
            send?(m)
        case "awake":
            guard watching else { return }
            m["t"] = "mac_awake"
            m["others"] = (m["others"] as? [String] ?? []).filter { !Self.system.contains($0) }
            guard lastAwake != m as NSDictionary else { return }
            lastAwake = m as NSDictionary
            send?(m)
        case "event": onEvent?(m)
        case "clip":
            if let text = m["text"] as? String {
                guard text.utf8.count <= 1_000_000 else { return failed("Too big to send (over 1 MB)") }
                send?(["t": "clip", "text": text])
                say("copied")
            } else { files(m["paths"] as? [String] ?? []) }
        case "screenshot": files([m["path"] as? String].compactMap { $0 })
        case _ where Self.answers.contains(t):
            m["t"] = "mac_info"; m["info"] = t
            send?(m)
        default: break
        }
    }

    private func files(_ paths: [String]) {
        let urls = paths.map { URL(fileURLWithPath: $0) }.filter { (try? $0.resourceValues(forKeys: [.isRegularFileKey]))?.isRegularFile == true }
        guard !urls.isEmpty else { return failed("That file isn't there anymore") }
        sendFiles?(urls)
        say("sending")
    }

    private func say(_ info: String) { send?(["t": "mac_info", "info": info]) }
    private func failed(_ why: String) { send?(["t": "mac_info", "info": "failed", "why": why]) }

    private func tell(_ m: [String: Any]) {
        guard let c = connection, var line = try? JSONSerialization.data(withJSONObject: m) else { return }
        line.append(0x0A)
        c.send(content: line, completion: .contentProcessed { _ in })
    }
}
