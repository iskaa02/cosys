import Foundation
import Network

/// Byte streams between an app on the phone and one on this Mac (docs/PROTOCOL.md, "Apps"). Cosys copies them
/// without reading them: who may do what is between the two apps. One per session; its streams end with it.
@MainActor
final class AppLinks {
    /// What apps on the phone can reach, by name: a Unix socket of this user's.
    nonisolated static let sockets = [
        "spiker": URL.applicationSupportDirectory.appending(path: "Spiker/remote.sock").path,
        "harv": URL.applicationSupportDirectory.appending(path: "harv/sync.sock").path,
    ]

    @MainActor private final class Link {
        let socket: NWConnection
        /// Sent to the phone and not yet acknowledged.
        var unacked = 0
        var waiter: CheckedContinuation<Void, Never>?
        /// Handed to the app's socket and not yet taken by it.
        var unwritten = 0
        var closed = false
        init(_ socket: NWConnection) { self.socket = socket }
        func wake() { let w = waiter; waiter = nil; w?.resume() }
    }

    private let session: SecureSession
    private let sockets: [String: String]
    private let window: Int
    private var links: [UInt32: Link] = [:]

    init(_ session: SecureSession, sockets: [String: String] = AppLinks.sockets) {
        self.session = session
        self.sockets = sockets
        // Bluetooth carries about 22 KB/s: more in flight would only be lag.
        window = session.transport == "Bluetooth" ? 16 * 1024 : 256 * 1024
    }

    func onMessage(_ m: [String: Any]) {
        guard let ch = (m["ch"] as? NSNumber)?.uint32Value else { return }
        switch m["t"] as? String {
        case "app_open": open(ch, app: m["app"] as? String ?? "")
        case "app_ack":
            guard let link = links[ch], let n = m["n"] as? Int, n > 0 else { return }
            link.unacked = max(0, link.unacked - n)
            link.wake()
        case "app_close": drop(ch)
        default: break
        }
    }

    /// A frame of an app's bytes: 0x02, the stream (uint32 BE), the bytes.
    func onData(_ raw: Data) {
        let raw = Data(raw)
        guard raw.count > 5 else { return }
        let ch = raw[1..<5].reduce(UInt32(0)) { $0 << 8 | UInt32($1) }
        guard let link = links[ch] else { return }
        let bytes = raw.dropFirst(5)
        link.unwritten += bytes.count
        // The phone stops at the window, so more than that isn't a slow app but a broken peer.
        guard link.unwritten <= 2 * window else { return end(ch, why: "too much at once") }
        link.socket.send(content: bytes, completion: .contentProcessed { [weak self] error in
            Task { @MainActor in
                guard let self, self.links[ch] === link else { return }
                link.unwritten -= bytes.count
                if error != nil { self.end(ch, why: "closed") } else { self.tell(["t": "app_ack", "ch": ch, "n": bytes.count]) }
            }
        })
    }

    func close() {
        for ch in Array(links.keys) { drop(ch) }
    }

    private func open(_ ch: UInt32, app: String) {
        guard links[ch] == nil, links.count < 8 else { return tell(["t": "app_close", "ch": ch, "why": "too many"]) }
        guard let path = sockets[app] else { return tell(["t": "app_close", "ch": ch, "why": "unknown"]) }
        guard Self.isOurSocket(path) else { return tell(["t": "app_close", "ch": ch, "why": "off"]) }
        let link = Link(NWConnection(to: .unix(path: path), using: .tcp))
        links[ch] = link
        link.socket.stateUpdateHandler = { [weak self] state in
            MainActor.assumeIsolated {
                guard let self, self.links[ch] === link else { return }
                switch state {
                case .ready:
                    self.tell(["t": "app_opened", "ch": ch])
                    Task { await self.pump(ch, link) }
                case .failed, .waiting: self.end(ch, why: "off")
                default: break
                }
            }
        }
        link.socket.start(queue: .main)
    }

    /// Copies what the app says to the phone, no further ahead than the window.
    private func pump(_ ch: UInt32, _ link: Link) async {
        let most = min(window / 2, 32 * 1024)
        while !link.closed {
            while link.unacked >= window, !link.closed { await withCheckedContinuation { link.waiter = $0 } }
            let room = min(most, window - link.unacked)
            guard !link.closed, let bytes = await Self.read(link.socket, atMost: room), !link.closed else { break }
            link.unacked += bytes.count
            let head = Data([2]) + withUnsafeBytes(of: ch.bigEndian) { Data($0) }
            do { try await session.sendRaw(head + bytes) } catch { break }
        }
        if links[ch] === link { end(ch, why: "closed") }
    }

    /// What has come, or nil at the end of the stream.
    nonisolated static func read(_ socket: NWConnection, atMost n: Int) async -> Data? {
        await withCheckedContinuation { c in
            socket.receive(minimumIncompleteLength: 1, maximumLength: n) { data, _, _, _ in c.resume(returning: data.flatMap { $0.isEmpty ? nil : $0 }) }
        }
    }

    private func end(_ ch: UInt32, why: String) {
        guard links[ch] != nil else { return }
        drop(ch)
        tell(["t": "app_close", "ch": ch, "why": why])
    }

    private func drop(_ ch: UInt32) {
        guard let link = links.removeValue(forKey: ch) else { return }
        link.closed = true
        link.socket.cancel()
        link.wake()
    }

    private func tell(_ m: [String: Any]) {
        let session = session
        Task { try? await session.send(m) }
    }

    /// A socket only this user could have put there.
    nonisolated static func isOurSocket(_ path: String) -> Bool {
        var info = stat()
        return lstat(path, &info) == 0 && info.st_mode & S_IFMT == S_IFSOCK && info.st_uid == getuid()
    }
}
