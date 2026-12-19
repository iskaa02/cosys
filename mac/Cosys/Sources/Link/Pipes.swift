import CoreBluetooth
import Foundation
import Network

/// A byte stream to the phone, whatever carries it.
protocol LinkPipe: AnyObject, Sendable {
    var transport: String { get }
    func write(_ data: Data) async throws
    func read(_ n: Int) async throws -> Data
    func close()
}

/// TCP over the local network (or adb-forwarded localhost for the emulator).
final class TCPPipe: LinkPipe, @unchecked Sendable {
    let transport = "Wi-Fi"
    private let conn: NWConnection
    private let queue = DispatchQueue(label: "cosys.tcp")

    init(endpoint: NWEndpoint) {
        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true
        tcp.enableKeepalive = true
        tcp.keepaliveIdle = 15
        conn = NWConnection(to: endpoint, using: NWParameters(tls: nil, tcp: tcp))
    }

    func open(timeout: Duration = .seconds(5)) async throws {
        try await withThrowingTaskGroup(of: Void.self) { group in
            group.addTask { [conn, queue] in
                try await withCheckedThrowingContinuation { (c: CheckedContinuation<Void, Error>) in
                    var resumed = false
                    conn.stateUpdateHandler = { state in
                        guard !resumed else { return }
                        switch state {
                        case .ready: resumed = true; c.resume()
                        case .failed(let e): resumed = true; c.resume(throwing: e)
                        case .cancelled: resumed = true; c.resume(throwing: LinkError.closed)
                        case .waiting(let e): resumed = true; conn.cancel(); c.resume(throwing: e)
                        default: break
                        }
                    }
                    conn.start(queue: queue)
                }
            }
            group.addTask { try await Task.sleep(for: timeout); throw LinkError.timeout }
            defer { group.cancelAll() }
            do { try await group.next() } catch { conn.cancel(); throw error }
        }
    }

    func write(_ data: Data) async throws {
        try await withCheckedThrowingContinuation { (c: CheckedContinuation<Void, Error>) in
            conn.send(content: data, completion: .contentProcessed { e in e.map { c.resume(throwing: $0) } ?? c.resume() })
        }
    }

    func read(_ n: Int) async throws -> Data {
        try await withCheckedThrowingContinuation { c in
            conn.receive(minimumIncompleteLength: n, maximumLength: n) { data, _, _, error in
                if let error { c.resume(throwing: error) }
                else if let data, data.count == n { c.resume(returning: data) }
                else { c.resume(throwing: LinkError.closed) }
            }
        }
    }

    func close() { conn.cancel() }
}

/// Foundation streams (a BLE L2CAP channel), serviced on a dedicated run loop thread.
final class StreamPipe: NSObject, LinkPipe, StreamDelegate, @unchecked Sendable {
    let transport = "Bluetooth"
    private let input: InputStream
    private let output: OutputStream
    private let keepAlive: AnyObject?
    private var thread: Thread?
    private let lock = NSLock()
    private var inBuf = Data()
    private var outBuf = Data()
    private var waiter: (Int, CheckedContinuation<Data, Error>)?
    private var closed = false

    init(input: InputStream, output: OutputStream, keepAlive: AnyObject?) {
        self.input = input
        self.output = output
        self.keepAlive = keepAlive
        super.init()
        let t = Thread { [weak self] in
            guard let self else { return }
            self.input.delegate = self
            self.output.delegate = self
            self.input.schedule(in: .current, forMode: .default)
            self.output.schedule(in: .current, forMode: .default)
            self.input.open()
            self.output.open()
            while !self.isClosed { RunLoop.current.run(mode: .default, before: .now + 0.5) }
        }
        t.name = "cosys-l2cap"
        thread = t
        t.start()
    }

    private var isClosed: Bool { lock.withLock { closed } }

    func stream(_ s: Stream, handle event: Stream.Event) {
        switch event {
        case .hasBytesAvailable:
            var buf = [UInt8](repeating: 0, count: 4096)
            while input.hasBytesAvailable {
                let n = input.read(&buf, maxLength: buf.count)
                if n <= 0 { break }
                lock.withLock { inBuf.append(buf, count: n) }
            }
            fulfil()
        case .hasSpaceAvailable: flush()
        case .errorOccurred, .endEncountered: close()
        default: break
        }
    }

    private func fulfil() {
        let ready: (CheckedContinuation<Data, Error>, Data)? = lock.withLock {
            guard let (n, c) = waiter, inBuf.count >= n else { return nil }
            let d = inBuf.prefix(n); inBuf.removeFirst(n); waiter = nil
            return (c, Data(d))
        }
        if let (c, d) = ready { c.resume(returning: d) }
    }

    @objc private func flush() {
        lock.lock(); defer { lock.unlock() }
        while !outBuf.isEmpty && output.hasSpaceAvailable {
            let n = outBuf.withUnsafeBytes { output.write($0.bindMemory(to: UInt8.self).baseAddress!, maxLength: outBuf.count) }
            if n <= 0 { break }
            outBuf.removeFirst(n)
        }
    }

    func write(_ data: Data) async throws {
        guard !isClosed, let thread else { throw LinkError.closed }
        lock.withLock { outBuf.append(data) }
        perform(#selector(flush), on: thread, with: nil, waitUntilDone: false)
    }

    func read(_ n: Int) async throws -> Data {
        try await withCheckedThrowingContinuation { c in
            let fail = lock.withLock { () -> Bool in
                if closed { return true }
                waiter = (n, c)
                return false
            }
            if fail { c.resume(throwing: LinkError.closed) } else { fulfil() }
        }
    }

    func close() {
        let w: CheckedContinuation<Data, Error>? = lock.withLock {
            if closed { return nil }
            closed = true
            defer { waiter = nil }
            return waiter?.1
        }
        input.close()
        output.close()
        w?.resume(throwing: LinkError.closed)
    }
}
