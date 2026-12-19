import AppKit
import Foundation

/// What this Mac is playing, for the phone (docs/PROTOCOL.md, "Media"). Reading needs the perl-loaded helper
/// (Helper/NowPlaying.m); commands go straight to MediaRemote, which still accepts them from the app.
@MainActor
final class MacMedia {
    private(set) var current: [String: Any] = ["active": false]
    private var art = ""
    private var process: Process?
    private var buffer = Data()
    var onChange: (([String: Any]) -> Void)?
    private var pausedForCall = false
    private var lastPlayed: String?

    func start() {
        guard process == nil, let lib = Bundle.main.url(forResource: "libCosysNowPlaying", withExtension: "dylib") else { return }
        let p = Process()
        p.executableURL = URL(fileURLWithPath: "/usr/bin/perl")
        p.arguments = ["-e", """
            use DynaLoader; my $l = DynaLoader::dl_load_file($ARGV[0], 0) or die DynaLoader::dl_error();
            my $s = DynaLoader::dl_find_symbol($l, "cosys_np_stream") or die "no symbol";
            DynaLoader::dl_install_xsub("main::stream", $s); stream();
            """, lib.path]
        let out = Pipe()
        p.standardOutput = out
        p.standardInput = Pipe()   // closed when Cosys quits, which ends the helper
        p.standardError = FileHandle.nullDevice
        out.fileHandleForReading.readabilityHandler = { [weak self] h in
            let d = h.availableData
            Task { @MainActor in self?.consume(d) }
        }
        p.terminationHandler = { [weak self] _ in
            // Restart after a crash, but not in a tight loop.
            Task { @MainActor in
                self?.process = nil
                try? await Task.sleep(for: .seconds(10))
                if self?.enabled == true { self?.start() }
            }
        }
        do { try p.run(); process = p } catch { NSLog("Cosys now playing helper: %@", error.localizedDescription) }
    }

    func stop() {
        process?.terminationHandler = nil
        process?.terminate()
        process = nil
        current = ["active": false]
    }

    var enabled = UserDefaults.standard.object(forKey: "shareMacMedia") as? Bool ?? true {
        didSet { UserDefaults.standard.set(enabled, forKey: "shareMacMedia"); enabled ? start() : stop(); onChange?(message(withArt: true)) }
    }

    private func consume(_ d: Data) {
        guard !d.isEmpty else { return }
        buffer.append(d)
        while let nl = buffer.firstIndex(of: 0x0a) {
            let line = buffer[buffer.startIndex..<nl]
            buffer.removeSubrange(buffer.startIndex...nl)
            guard var m = (try? JSONSerialization.jsonObject(with: line)) as? [String: Any], m["error"] == nil else { continue }
            if let a = m["art"] as? String { art = a } else { m["art"] = nil }
            let hadArt = m["art"] != nil
            m["art"] = nil
            // Only what actually played: apps leave stale entries behind (a chat app's notification sound, a closed
            // video). A paused entry stays if it's what played last, so the phone can resume it.
            let key = "\(m["title"] ?? "")|\(m["artist"] ?? "")"
            if m["playing"] as? Bool == true, (m["dur"] as? Int ?? 0) == 0 || (m["dur"] as? Int ?? 0) > 5000 { lastPlayed = key }
            if m["active"] as? Bool == true, key != lastPlayed { m = ["active": false] }
            current = m
            onChange?(message(withArt: hadArt))
        }
    }

    /// The mac_media message; artwork only when it changed (or for a new session).
    func message(withArt: Bool) -> [String: Any] {
        var m = enabled ? current : ["active": false]
        m["t"] = "mac_media"
        if withArt, m["active"] as? Bool == true { m["art"] = art }
        return m
    }

    var isPlaying: Bool { current["playing"] as? Bool == true }

    // MARK: Commands (from the phone, or around calls)

    private typealias Send = @convention(c) (Int32, CFDictionary?) -> Bool
    private typealias SetElapsed = @convention(c) (Double) -> Void
    private static let remote = dlopen("/System/Library/PrivateFrameworks/MediaRemote.framework/MediaRemote", RTLD_NOW)

    func command(_ action: String, pos: Int64? = nil) {
        if action == "seek", let pos, let sym = dlsym(Self.remote, "MRMediaRemoteSetElapsedTime") {
            unsafeBitCast(sym, to: SetElapsed.self)(Double(pos) / 1000)
            return
        }
        let code: Int32? = switch action {
        case "play": 0
        case "pause": 1
        case "toggle": 2
        case "next": 4
        case "prev": 5
        default: nil
        }
        guard let code, let sym = dlsym(Self.remote, "MRMediaRemoteSendCommand") else { return }
        _ = unsafeBitCast(sym, to: Send.self)(code, nil)
    }

    func pauseForCall() {
        guard isPlaying else { return }
        command("pause")
        pausedForCall = true
    }

    func resumeAfterCall() {
        guard pausedForCall else { return }
        pausedForCall = false
        command("play")
    }
}
