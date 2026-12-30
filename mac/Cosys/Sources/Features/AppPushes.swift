import Foundation
import Network

/// What apps on this Mac tell theirs on the phone when that isn't connected to them (docs/PROTOCOL.md, "Apps"):
/// each line an app writes to its push socket, a JSON object, goes to the phone as `app_push`, which hands it on.
/// Cosys reads a line only to check that it is one object. Followed for as long as the session lasts.
@MainActor
final class AppPushes {
    /// By app: a Unix socket of this user's, there while the app has something to say.
    nonisolated static let sockets = [
        "spiker": URL.applicationSupportDirectory.appending(path: "Spiker/push.sock").path,
        "harv": URL.applicationSupportDirectory.appending(path: "harv/push.sock").path,
    ]

    /// A line longer than this isn't a notification.
    private static let longest = 16 * 1024

    private let session: SecureSession
    private var followers: [Task<Void, Never>] = []
    private var connections: [String: NWConnection] = [:]

    init(_ session: SecureSession, sockets: [String: String] = AppPushes.sockets) {
        self.session = session
        followers = sockets.map { app, path in Task { await self.follow(app, path) } }
    }

    func close() {
        for task in followers { task.cancel() }
        for connection in connections.values { connection.cancel() }
        connections = [:]
    }

    /// Listens whenever the app's socket is there, and looks again every few seconds when it isn't.
    private func follow(_ app: String, _ path: String) async {
        while !Task.isCancelled {
            if AppLinks.isOurSocket(path), let connection = await Self.connect(path) {
                connections[app] = connection
                await relay(app, connection)
                connection.cancel()
                connections[app] = nil
            }
            try? await Task.sleep(for: .seconds(5))
        }
    }

    private func relay(_ app: String, _ connection: NWConnection) async {
        var pending = Data()
        while !Task.isCancelled, let bytes = await AppLinks.read(connection, atMost: 16 * 1024) {
            pending.append(bytes)
            while let end = pending.firstIndex(of: 0x0A) {
                let line = pending[pending.startIndex..<end]
                pending = Data(pending[pending.index(after: end)...])
                guard let object = try? JSONSerialization.jsonObject(with: line) as? [String: Any] else { continue }
                try? await session.send(["t": "app_push", "app": app, "data": object])
            }
            // No end of line in sight: not something to pass on.
            if pending.count > Self.longest { return }
        }
    }

    /// A connection to the socket once it's ready, or nil if it can't be had.
    private static func connect(_ path: String) async -> NWConnection? {
        let connection = NWConnection(to: .unix(path: path), using: .tcp)
        let ready = await withCheckedContinuation { (done: CheckedContinuation<Bool, Never>) in
            let once = Once(done)
            connection.stateUpdateHandler = { state in
                switch state {
                case .ready: once.resume(true)
                case .failed, .waiting, .cancelled: once.resume(false)
                default: break
                }
            }
            connection.start(queue: .main)
        }
        connection.stateUpdateHandler = nil
        if !ready { connection.cancel() }
        return ready ? connection : nil
    }

    /// Resumes a continuation the first time only: a connection goes through more states than one.
    private final class Once: @unchecked Sendable {
        private var continuation: CheckedContinuation<Bool, Never>?
        init(_ continuation: CheckedContinuation<Bool, Never>) { self.continuation = continuation }
        /// Called on the main queue only.
        func resume(_ value: Bool) {
            let c = continuation
            continuation = nil
            c?.resume(returning: value)
        }
    }
}
