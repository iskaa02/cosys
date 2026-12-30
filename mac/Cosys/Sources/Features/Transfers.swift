import AppKit
import CryptoKit
import Foundation
import Observation

/// File sending in both directions (docs/PROTOCOL.md, "Files"). On Wi-Fi it sends right away; over Bluetooth only
/// while what's left is small (`smallBytes`), otherwise the transfer waits until the session moves to Wi-Fi
/// (same network, or this Mac joins the phone's hotspot). A transfer resumes where it stopped when the session
/// changes, and every file is checked with SHA-256.
@MainActor @Observable
final class Transfers {
    /// Only transfers under this go over Bluetooth (measured about 22 KB/s on a Galaxy A56, so about 1.5 s); bigger ones ask for Wi-Fi.
    static let smallBytes: Int64 = 30 * 1024

    enum Phase: Equatable { case preparing, waitingPhone, waitingWiFi, offered, active, paused }

    struct Item: Identifiable, Equatable {
        let id: String
        let outgoing: Bool
        let title: String
        let total: Int64
        var done: Int64
        var phase: Phase
    }

    private(set) var items: [Item] = []
    weak var model: AppModel?

    private final class OutFile { let url: URL; let name: String; let size: Int64; var sha = ""
        init(url: URL, name: String, size: Int64) { self.url = url; self.name = name; self.size = size } }
    private final class Outgoing {
        let id: String; let files: [OutFile]
        var have: [Int64]; var acked: Int64 = 0
        var phase: Phase = .preparing
        var session: SecureSession?
        var waiter: CheckedContinuation<Void, Never>?
        var cancelled = false
        var total: Int64 { files.reduce(0) { $0 + $1.size } }
        init(id: String, files: [OutFile]) { self.id = id; self.files = files; have = Array(repeating: 0, count: files.count) }
        func wake() { let w = waiter; waiter = nil; w?.resume() }
    }
    private final class InFile {
        let name: String; let size: Int64; let sha: String; let part: URL
        var have: Int64 = 0; var hasher = SHA256(); var handle: FileHandle?
        init(name: String, size: Int64, sha: String, part: URL) { self.name = name; self.size = size; self.sha = sha; self.part = part }
    }
    private final class Incoming {
        let id: String; let files: [InFile]; let dir: URL
        var finishing = false
        var total: Int64 { files.reduce(0) { $0 + $1.size } }
        var got: Int64 { files.reduce(0) { $0 + $1.have } }
        init(id: String, files: [InFile], dir: URL) { self.id = id; self.files = files; self.dir = dir }
    }

    private var session: SecureSession?
    private var queue: [Outgoing] = []
    private var incoming: [String: Incoming] = [:]
    private var completed: [String] = []
    private let inDir = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
        .appendingPathComponent("app.cosys.mac/in", isDirectory: true)

    init() { try? FileManager.default.removeItem(at: inDir) }

    private var phoneName: String { model?.pairedPhone?.name ?? "your phone" }

    // MARK: Session hooks

    func attach(_ s: SecureSession) {
        session = s
        if let o = queue.first, o.session !== s { o.session = nil; if o.phase != .preparing { o.phase = .waitingPhone }; o.wake() }
        pump()
    }

    func detach(_ s: SecureSession) {
        guard session === s else { return }
        session = nil
        if let o = queue.first, o.session === s { o.session = nil; if o.phase != .preparing { o.phase = .waitingPhone }; o.wake() }
        for inc in incoming.values { update(inc.id) { $0.phase = .paused } }
        refresh()
    }

    func onMessage(_ m: [String: Any], from s: SecureSession) {
        let id = m["id"] as? String ?? ""
        switch m["t"] as? String {
        case "file_offer": onOffer(m, from: s)
        case "file_accept":
            guard let o = queue.first, o.id == id, o.phase == .offered, o.session === s else { return }
            let have = m["have"] as? [Any] ?? []
            for i in o.files.indices { o.have[i] = min(max(Self.int64(have.indices.contains(i) ? have[i] : 0), 0), o.files[i].size) }
            o.acked = o.have.reduce(0, +)
            o.phase = .active
            refresh()
            Task { await sendLoop(o, s) }
        case "file_ack":
            guard let o = queue.first(where: { $0.id == id }) else { return }
            o.acked = max(o.acked, Self.int64(m["got"] ?? 0))
            o.wake()
            update(id) { $0.done = o.acked }
        case "file_ok": finishOut(id, error: nil)
        case "file_fail": finishOut(id, error: m["why"] as? String ?? "The phone couldn't save it")
        case "file_cancel":
            finishOut(id, error: "Cancelled on the phone")
            dropIncoming(id, why: "Cancelled on the phone")
        default: break
        }
    }

    // MARK: Sending

    /// Sends files (folders are skipped). Over Bluetooth, a big transfer first asks: use the hotspot, or wait for Wi-Fi.
    /// `choice` answers the Bluetooth question without asking (debug test hook): "hotspot" or "wait".
    func send(_ urls: [URL], choice: String? = nil) {
        var files: [OutFile] = []
        var skipped = 0
        for u in urls {
            let v = try? u.resourceValues(forKeys: [.isDirectoryKey, .fileSizeKey, .isRegularFileKey])
            guard v?.isRegularFile == true, let size = v?.fileSize else { skipped += 1; continue }
            files.append(OutFile(url: u, name: u.lastPathComponent, size: Int64(size)))
        }
        guard !files.isEmpty else { model?.say(skipped > 0 ? "Folders can't be sent yet" : "Nothing to send"); return }
        guard let s = session else { model?.say("Phone isn't connected"); return }
        let total = files.reduce(0) { $0 + $1.size }
        let title = files.count == 1 ? files[0].name : "\(files.count) files"
        if s.transport == "Bluetooth", total >= Self.smallBytes {
            let answer: NSApplication.ModalResponse = switch choice {
            case "hotspot": .alertFirstButtonReturn
            case "wait": .alertSecondButtonReturn
            default: askBigOverBluetooth(title: title, total: total)
            }
            switch answer {
            case .alertFirstButtonReturn: Task { await model?.connectViaPhone() }
            case .alertSecondButtonReturn: break
            default: return
            }
        }
        let o = Outgoing(id: Self.newId(), files: files)
        queue.append(o)
        items.append(Item(id: o.id, outgoing: true, title: title, total: total, done: 0, phase: .preparing))
        if skipped > 0 { model?.say("Folders were skipped") }
        Task {
            for f in files {
                guard let sha = await Self.hash(f.url) else { finishOut(o.id, error: "Couldn't read \(f.name)"); return }
                f.sha = sha
            }
            o.phase = .waitingPhone
            pump()
        }
    }

    private func askBigOverBluetooth(title: String, total: Int64) -> NSApplication.ModalResponse {
        NSApp.activate()
        let a = NSAlert()
        a.messageText = "Too big for Bluetooth"
        a.informativeText = "\(title) is \(Self.size(total)): \(Self.bluetoothEta(total)) over Bluetooth.\n\nConnect to your phone's hotspot to send it now, or Cosys sends it when your Mac and phone are on the same Wi-Fi."
        a.addButton(withTitle: "Use Hotspot")
        a.addButton(withTitle: "Wait for Same Network")
        a.addButton(withTitle: "Cancel")
        return a.runModal()
    }

    private func pump() {
        guard let o = queue.first, o.phase == .waitingPhone || o.phase == .waitingWiFi else { refresh(); return }
        guard let s = session else { o.phase = .waitingPhone; refresh(); return }
        if s.transport == "Bluetooth", o.total - o.acked >= Self.smallBytes { o.phase = .waitingWiFi; refresh(); return }
        o.phase = .offered
        o.session = s
        let files = o.files.map { ["name": $0.name, "size": $0.size, "sha256": $0.sha] as [String: Any] }
        Task { try? await s.send(["t": "file_offer", "id": o.id, "files": files]) }
        refresh()
    }

    private func sendLoop(_ o: Outgoing, _ s: SecureSession) async {
        let bt = s.transport == "Bluetooth"
        // Bluetooth is link-bound: a bigger window or chunk doesn't make it faster (tested 96-512 KB, 16-64 KB).
        let chunk = bt ? 16 * 1024 : 256 * 1024
        let window: Int64 = bt ? 96 * 1024 : 4 << 20
        let started = Date.now, startAcked = o.acked
        defer { NSLog("Cosys file %@: sent %lld B over %@ in %.2f s (chunk %d, window %lld)", o.id, o.acked - startAcked, s.transport, Date.now.timeIntervalSince(started), chunk, window) }
        var sent = o.acked
        do {
            for (i, f) in o.files.enumerated() {
                var off = o.have[i]
                guard off < f.size else { continue }
                let h = try FileHandle(forReadingFrom: f.url)
                defer { try? h.close() }
                try h.seek(toOffset: UInt64(off))
                while off < f.size {
                    while sent - o.acked >= window, !o.cancelled, o.session === s, session === s {
                        await withCheckedContinuation { o.waiter = $0 }
                    }
                    guard !o.cancelled, o.session === s, session === s else { return }
                    guard let data = try h.read(upToCount: Int(min(Int64(chunk), f.size - off))), !data.isEmpty else { throw CocoaError(.fileReadUnknown) }
                    try await s.sendRaw(Self.chunkFrame(id: o.id, index: i, offset: off, data: data))
                    off += Int64(data.count); sent += Int64(data.count)
                }
            }
        } catch {
            if o.session === s, session === s { finishOut(o.id, error: "Couldn't send: \(error.localizedDescription)") }
        }
    }

    private func finishOut(_ id: String, error: String?, cancelled: Bool = false) {
        guard let i = queue.firstIndex(where: { $0.id == id }) else { return }
        let o = queue.remove(at: i)
        o.cancelled = true; o.wake()
        items.removeAll { $0.id == id }
        let title = o.files.count == 1 ? o.files[0].name : "\(o.files.count) files"
        if let error { model?.notifier.notice("\(title) wasn't sent", error) }
        else if !cancelled { model?.say("Sent to \(phoneName.ltrIsolated)", detail: title) }
        pump()
    }

    func cancel(_ id: String) {
        if queue.contains(where: { $0.id == id }) {
            if let s = session { Task { try? await s.send(["t": "file_cancel", "id": id]) } }
            finishOut(id, error: nil, cancelled: true)
            model?.flash = "Cancelled"
        } else if incoming[id] != nil {
            if let s = session { Task { try? await s.send(["t": "file_cancel", "id": id]) } }
            dropIncoming(id, why: nil)
        }
    }

    // MARK: Receiving

    private func onOffer(_ m: [String: Any], from s: SecureSession) {
        guard let id = m["id"] as? String, id.count == 32 else { return }
        if completed.contains(id) { Task { try? await s.send(["t": "file_ok", "id": id]) }; return }
        let inc: Incoming
        if let existing = incoming[id] { inc = existing } else {
            let dir = inDir.appendingPathComponent(id, isDirectory: true)
            try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            let files = (m["files"] as? [[String: Any]] ?? []).enumerated().map { i, f in
                InFile(name: Self.safeName(f["name"] as? String ?? "file"), size: Self.int64(f["size"] ?? 0), sha: f["sha256"] as? String ?? "",
                       part: dir.appendingPathComponent("\(i)"))
            }
            for f in files { FileManager.default.createFile(atPath: f.part.path, contents: nil) }
            inc = Incoming(id: id, files: files, dir: dir)
            incoming[id] = inc
            items.append(Item(id: id, outgoing: false, title: files.count == 1 ? files[0].name : "\(files.count) files", total: inc.total, done: 0, phase: .active))
        }
        update(id) { $0.phase = .active }
        Task { try? await s.send(["t": "file_accept", "id": id, "have": inc.files.map(\.have)]) }
        if inc.got == inc.total { finishIn(inc, s) }
    }

    func onChunk(_ b: Data, from s: SecureSession) {
        guard b.count >= 27 else { return }
        let bytes = [UInt8](b.prefix(27))
        let id = bytes[1..<17].map { String(format: "%02x", $0) }.joined()
        let idx = Int(bytes[17]) << 8 | Int(bytes[18])
        let off = bytes[19..<27].reduce(Int64(0)) { $0 << 8 | Int64($1) }
        guard let inc = incoming[id], inc.files.indices.contains(idx) else { return }
        let f = inc.files[idx]
        guard off == f.have, !inc.finishing else {
            Task { try? await s.send(["t": "file_ack", "id": id, "got": inc.got]) }
            return
        }
        let data = b.dropFirst(27)
        do {
            if f.handle == nil { f.handle = try FileHandle(forWritingTo: f.part); try f.handle?.seekToEnd() }
            try f.handle?.write(contentsOf: data)
        } catch {
            Task { try? await s.send(["t": "file_fail", "id": id, "why": "The Mac couldn't save it"]) }
            dropIncoming(id, why: "Couldn't save: \(error.localizedDescription)")
            return
        }
        f.hasher.update(data: data)
        f.have += Int64(data.count)
        if f.have >= f.size { try? f.handle?.close(); f.handle = nil }
        Task { try? await s.send(["t": "file_ack", "id": id, "got": inc.got]) }
        update(id) { $0.done = inc.got }
        if inc.got == inc.total { finishIn(inc, s) }
    }

    private func finishIn(_ inc: Incoming, _ s: SecureSession) {
        guard !inc.finishing else { return }
        inc.finishing = true
        let reply = { (m: [String: Any]) in Task { try? await (self.session ?? s).send(m) } }
        if let bad = inc.files.first(where: { !$0.sha.isEmpty && Self.hex(Data($0.hasher.finalize())) != $0.sha }) {
            reply(["t": "file_fail", "id": inc.id, "why": "\(bad.name) arrived damaged. Try again."])
            dropIncoming(inc.id, why: "\(bad.name) arrived damaged")
            return
        }
        let downloads = FileManager.default.urls(for: .downloadsDirectory, in: .userDomainMask)[0]
        var saved: [URL] = []
        do {
            for f in inc.files {
                let dest = Self.unique(downloads.appendingPathComponent(f.name))
                try FileManager.default.moveItem(at: f.part, to: dest)
                saved.append(dest)
            }
        } catch {
            reply(["t": "file_fail", "id": inc.id, "why": "The Mac couldn't save it"])
            dropIncoming(inc.id, why: "Couldn't save to Downloads")
            return
        }
        incoming[inc.id] = nil
        completed.append(inc.id); if completed.count > 50 { completed.removeFirst() }
        try? FileManager.default.removeItem(at: inc.dir)
        items.removeAll { $0.id == inc.id }
        reply(["t": "file_ok", "id": inc.id])
        let title = saved.count == 1 ? saved[0].lastPathComponent : "\(saved.count) files"
        model?.notifier.fileNotice("Received \(title)", "From \(phoneName) · Downloads", files: saved)
    }

    private func dropIncoming(_ id: String, why: String?) {
        guard let inc = incoming.removeValue(forKey: id) else { return }
        for f in inc.files { try? f.handle?.close() }
        try? FileManager.default.removeItem(at: inc.dir)
        items.removeAll { $0.id == id }
        if let why { model?.notifier.notice("\(inc.files.count == 1 ? inc.files[0].name : "\(inc.files.count) files") wasn't received", why) }
    }

    // MARK: Helpers

    private func refresh() {
        for o in queue { update(o.id) { $0.phase = o.phase; $0.done = o.acked } }
    }

    private func update(_ id: String, _ f: (inout Item) -> Void) {
        guard let i = items.firstIndex(where: { $0.id == id }) else { return }
        var it = items[i]; f(&it)
        if it != items[i] { items[i] = it }
    }

    private static func chunkFrame(id: String, index: Int, offset: Int64, data: Data) -> Data {
        var d = Data(capacity: 27 + data.count)
        d.append(1)
        d.append(contentsOf: stride(from: 0, to: 32, by: 2).map { i -> UInt8 in
            let s = id.index(id.startIndex, offsetBy: i)
            return UInt8(id[s..<id.index(s, offsetBy: 2)], radix: 16) ?? 0
        })
        d.append(UInt8(index >> 8 & 0xff)); d.append(UInt8(index & 0xff))
        for shift in stride(from: 56, through: 0, by: -8) { d.append(UInt8(truncatingIfNeeded: offset >> Int64(shift))) }
        d.append(data)
        return d
    }

    private static func hash(_ url: URL) async -> String? {
        await Task.detached(priority: .userInitiated) {
            guard let h = try? FileHandle(forReadingFrom: url) else { return nil }
            defer { try? h.close() }
            var hasher = SHA256()
            while let d = try? h.read(upToCount: 1 << 20), !d.isEmpty { hasher.update(data: d) }
            return hex(Data(hasher.finalize()))
        }.value
    }

    nonisolated static func hex(_ d: Data) -> String { d.map { String(format: "%02x", $0) }.joined() }
    private static func newId() -> String { hex(Data((0..<16).map { _ in UInt8.random(in: 0...255) })) }
    private static func int64(_ v: Any) -> Int64 { (v as? NSNumber)?.int64Value ?? 0 }

    private static func safeName(_ n: String) -> String {
        var s = (n as NSString).lastPathComponent.replacingOccurrences(of: ":", with: "-").trimmingCharacters(in: .whitespaces)
        while s.hasPrefix(".") { s.removeFirst() }
        return s.isEmpty ? "file" : String(s.prefix(200))
    }

    /// "photo.jpg", then "photo 2.jpg", "photo 3.jpg"… like Finder.
    private static func unique(_ url: URL) -> URL {
        let fm = FileManager.default
        guard fm.fileExists(atPath: url.path) else { return url }
        let base = url.deletingPathExtension().lastPathComponent, ext = url.pathExtension, dir = url.deletingLastPathComponent()
        for n in 2... {
            let u = dir.appendingPathComponent(ext.isEmpty ? "\(base) \(n)" : "\(base) \(n).\(ext)")
            if !fm.fileExists(atPath: u.path) { return u }
        }
        return url
    }

    static func size(_ b: Int64) -> String { ByteCountFormatter.string(fromByteCount: b, countStyle: .file) }

    /// "about 3 minutes" at the measured 20 KB/s over Bluetooth.
    static func bluetoothEta(_ b: Int64) -> String {
        let sec = b / (20 * 1024)
        return sec < 90 ? "about \(sec) seconds" : "about \((sec + 30) / 60) minutes"
    }
}
