import CoreBluetooth
import Foundation
import Network

/// A phone found on the local network over Bonjour.
struct LanPhone: Identifiable, Hashable {
    let name: String
    let fingerprint: String?
    let endpoint: NWEndpoint
    var id: String { name }
}

/// Browses for _cosys._tcp.
@MainActor
final class LanBrowser {
    private var browser: NWBrowser?
    var onChange: (([LanPhone]) -> Void)?

    func start() {
        let b = NWBrowser(for: .bonjourWithTXTRecord(type: "_cosys._tcp", domain: nil), using: .tcp)
        b.browseResultsChangedHandler = { [weak self] results, _ in
            let phones: [LanPhone] = results.compactMap { r in
                guard case let .service(name, _, _, _) = r.endpoint else { return nil }
                var fp: String?
                if case let .bonjour(txt) = r.metadata { fp = txt["fp"] }
                return LanPhone(name: name, fingerprint: fp, endpoint: r.endpoint)
            }
            Task { @MainActor in self?.onChange?(phones) }
        }
        b.stateUpdateHandler = { state in
            if case .failed = state { b.cancel() }
        }
        b.start(queue: .main)
        browser = b
    }

    func restart() { browser?.cancel(); start() }
}

/// A phone advertising the Cosys BLE service.
struct BlePhone: Identifiable, Hashable {
    let id: UUID
    var rssi: Int
    var seen: Date
}

/// Scans for the phone over BLE and opens an L2CAP channel to it.
@MainActor
final class BleLink: NSObject, CBCentralManagerDelegate, CBPeripheralDelegate {
    static let service = CBUUID(string: "C05E0001-7A1B-4C6E-9D2A-5E0C05C0FFEE")
    static let psmChar = CBUUID(string: CBUUIDL2CAPPSMCharacteristicString)
    static let fpChar = CBUUID(string: "C05E0002-7A1B-4C6E-9D2A-5E0C05C0FFEE")

    private var central: CBCentralManager!
    private(set) var phones: [UUID: BlePhone] = [:]
    private var peripherals: [UUID: CBPeripheral] = [:]
    var onChange: (([BlePhone]) -> Void)?
    /// Every signal reading: advertisements while scanning, and readConnectedRSSI() while a channel is open.
    var onRSSI: ((UUID, Int) -> Void)?
    /// Peripherals that proved to be the paired phone (opened with a matching fingerprint).
    private(set) var verified: Set<UUID> = []
    private var connected: CBPeripheral?
    var poweredOn: Bool { central?.state == .poweredOn }

    // One open in flight at a time.
    private var target: CBPeripheral?
    private var psm: CBL2CAPPSM?
    private var fp: String?
    private var step: CheckedContinuation<Void, Error>?
    private var channelWait: CheckedContinuation<CBL2CAPChannel, Error>?

    override init() {
        super.init()
        central = CBCentralManager(delegate: self, queue: .main)
    }

    nonisolated func centralManagerDidUpdateState(_ c: CBCentralManager) {
        MainActor.assumeIsolated { if c.state == .poweredOn { scan() } }
    }

    func scan() {
        guard central.state == .poweredOn, !central.isScanning else { return }
        central.scanForPeripherals(withServices: [Self.service], options: [CBCentralManagerScanOptionAllowDuplicatesKey: true])
    }

    nonisolated func centralManager(_ c: CBCentralManager, didDiscover p: CBPeripheral, advertisementData: [String: Any], rssi: NSNumber) {
        MainActor.assumeIsolated {
            let isNew = phones[p.identifier] == nil
            peripherals[p.identifier] = p
            phones[p.identifier] = BlePhone(id: p.identifier, rssi: rssi.intValue, seen: .now)
            onRSSI?(p.identifier, rssi.intValue)
            // The phone gets a new address whenever its app restarts; drop the old ones so nothing waits on them.
            let before = phones.count
            phones = phones.filter { $0.value.seen > .now - 15 }
            if isNew || phones.count != before { onChange?(Array(phones.values)) }
        }
    }

    /// Connects, reads the PSM and fingerprint, then opens the L2CAP channel. [accept] checks the fingerprint.
    func open(_ id: UUID, accept: (String) -> Bool) async throws -> StreamPipe {
        guard let p = peripherals[id] ?? central.retrievePeripherals(withIdentifiers: [id]).first else { throw LinkError.closed }
        target = p; psm = nil; fp = nil
        p.delegate = self
        do {
            try await withTimeout(8) { @MainActor in try await withCheckedThrowingContinuation { self.step = $0; self.central.connect(p) } }
            try await withTimeout(8) { @MainActor in try await withCheckedThrowingContinuation { self.step = $0; p.discoverServices([Self.service]) } }
            guard let fp, let psm else { throw LinkError.badHello }
            guard accept(fp) else { throw LinkError.wrongPhone }
            let ch = try await withTimeout(8) { @MainActor in try await withCheckedThrowingContinuation { self.channelWait = $0; p.openL2CAPChannel(psm) } }
            verified.insert(p.identifier)
            connected = p
            return StreamPipe(input: ch.inputStream, output: ch.outputStream, keepAlive: ch)
        } catch {
            central.cancelPeripheralConnection(p)
            // Resume whatever is still waiting so its task ends instead of leaking.
            finishStep(LinkError.closed)
            let w = channelWait; channelWait = nil; w?.resume(throwing: LinkError.closed)
            throw error
        }
    }

    /// Asks the connected phone for its signal strength (the answer goes to onRSSI).
    func readConnectedRSSI() {
        guard let p = connected, p.state == .connected else { return }
        p.readRSSI()
    }

    nonisolated func peripheral(_ p: CBPeripheral, didReadRSSI rssi: NSNumber, error: Error?) {
        MainActor.assumeIsolated { if error == nil { onRSSI?(p.identifier, rssi.intValue) } }
    }

    func disconnectAll() {
        for p in peripherals.values where p.state != .disconnected { central.cancelPeripheralConnection(p) }
    }

    private func finishStep(_ e: Error?) {
        let s = step; step = nil
        if let e { s?.resume(throwing: e) } else { s?.resume() }
    }

    nonisolated func centralManager(_ c: CBCentralManager, didConnect p: CBPeripheral) {
        MainActor.assumeIsolated { finishStep(nil) }
    }

    nonisolated func centralManager(_ c: CBCentralManager, didFailToConnect p: CBPeripheral, error: Error?) {
        MainActor.assumeIsolated { finishStep(error ?? LinkError.closed) }
    }

    nonisolated func centralManager(_ c: CBCentralManager, didDisconnectPeripheral p: CBPeripheral, error: Error?) {
        MainActor.assumeIsolated {
            if step != nil { finishStep(LinkError.closed) }
            let w = channelWait; channelWait = nil; w?.resume(throwing: LinkError.closed)
        }
    }

    nonisolated func peripheral(_ p: CBPeripheral, didDiscoverServices error: Error?) {
        MainActor.assumeIsolated {
            guard let s = p.services?.first(where: { $0.uuid == Self.service }) else { return finishStep(error ?? LinkError.badHello) }
            p.discoverCharacteristics([Self.psmChar, Self.fpChar], for: s)
        }
    }

    nonisolated func peripheral(_ p: CBPeripheral, didDiscoverCharacteristicsFor s: CBService, error: Error?) {
        MainActor.assumeIsolated {
            let chars = s.characteristics ?? []
            guard chars.count >= 2 else { return finishStep(error ?? LinkError.badHello) }
            chars.forEach { p.readValue(for: $0) }
        }
    }

    nonisolated func peripheral(_ p: CBPeripheral, didUpdateValueFor ch: CBCharacteristic, error: Error?) {
        MainActor.assumeIsolated {
            guard let v = ch.value else { return finishStep(error ?? LinkError.badHello) }
            if ch.uuid == Self.psmChar, v.count >= 2 { psm = CBL2CAPPSM(UInt16(v[0]) | UInt16(v[1]) << 8) }
            if ch.uuid == Self.fpChar { fp = v.map { String(format: "%02x", $0) }.joined() }
            if psm != nil && fp != nil { finishStep(nil) }
        }
    }

    nonisolated func peripheral(_ p: CBPeripheral, didOpen channel: CBL2CAPChannel?, error: Error?) {
        MainActor.assumeIsolated {
            let w = channelWait; channelWait = nil
            if let channel { w?.resume(returning: channel) } else { w?.resume(throwing: error ?? LinkError.closed) }
        }
    }
}

/// Runs op, giving up after the timeout. It doesn't wait for op to finish: a task group would, and an op
/// stuck in a continuation nothing resumes (CoreBluetooth never fails a connect to a phone that's gone)
/// would then hang the caller forever. op is cancelled on timeout.
func withTimeout<T: Sendable>(_ seconds: Double, _ op: @escaping @Sendable () async throws -> T) async throws -> T {
    let gate = ResumeOnce<T>()
    return try await withCheckedThrowingContinuation { (c: CheckedContinuation<T, Error>) in
        gate.set(c)
        let work = Task {
            do { gate.resume(.success(try await op())) } catch { gate.resume(.failure(error)) }
        }
        Task {
            try? await Task.sleep(for: .seconds(seconds))
            if gate.resume(.failure(LinkError.timeout)) { work.cancel() }
        }
    }
}

private final class ResumeOnce<T: Sendable>: @unchecked Sendable {
    private let lock = NSLock()
    private var c: CheckedContinuation<T, Error>?
    func set(_ c: CheckedContinuation<T, Error>) { lock.withLock { self.c = c } }
    @discardableResult func resume(_ r: Result<T, Error>) -> Bool {
        let c = lock.withLock { () -> CheckedContinuation<T, Error>? in let c = self.c; self.c = nil; return c }
        c?.resume(with: r)
        return c != nil
    }
}
