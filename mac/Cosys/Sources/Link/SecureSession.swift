import CryptoKit
import Foundation

enum LinkError: LocalizedError {
    case closed, timeout, badHello, wrongPhone, refused, tooLarge
    var errorDescription: String? {
        switch self {
        case .closed: "The connection closed"
        case .timeout: "The phone didn't answer"
        case .badHello: "That isn't a Cosys phone"
        case .wrongPhone: "That's a different phone"
        case .refused: "The phone doesn't know this Mac"
        case .tooLarge: "Message too large"
        }
    }
}

/// The Mac's long-term X25519 identity.
struct Identity {
    let key: Curve25519.KeyAgreement.PrivateKey
    var publicRaw: Data { key.publicKey.rawRepresentation }
}

/// Length-prefixed frames over a LinkPipe.
struct Framer {
    let pipe: LinkPipe
    static let maxFrame = 16 * 1024 * 1024

    func send(_ d: Data) async throws {
        var len = UInt32(d.count).bigEndian
        try await pipe.write(Data(bytes: &len, count: 4) + d)
    }

    func receive() async throws -> Data {
        let head = try await pipe.read(4)
        let n = Int(head.withUnsafeBytes { $0.loadUnaligned(as: UInt32.self).bigEndian })
        guard n <= Self.maxFrame else { throw LinkError.tooLarge }
        return n == 0 ? Data() : try await pipe.read(n)
    }
}

/// The initiator side of the Cosys handshake (docs/PROTOCOL.md), then encrypted JSON messages.
actor SecureSession {
    private let framer: Framer
    private let sendKey: SymmetricKey
    private let recvKey: SymmetricKey
    private var sendCounter: UInt64 = 0
    private var recvCounter: UInt64 = 0
    /// The write before the next one: frames must go out in the order they were numbered.
    private var lastWrite: Task<Void, Error>?
    nonisolated let peerStatic: Data
    nonisolated let peerName: String
    nonisolated let sas: String
    nonisolated let transport: String
    nonisolated let pipe: LinkPipe

    private init(pipe: LinkPipe, sendKey: SymmetricKey, recvKey: SymmetricKey, peerStatic: Data, peerName: String, sas: String) {
        self.pipe = pipe
        self.framer = Framer(pipe: pipe)
        self.sendKey = sendKey
        self.recvKey = recvKey
        self.peerStatic = peerStatic
        self.peerName = peerName
        self.sas = sas
        self.transport = pipe.transport
    }

    static func initiate(pipe: LinkPipe, identity: Identity, myName: String, mode: String, expectedPeer: Data?) async throws -> SecureSession {
        let framer = Framer(pipe: pipe)
        let eph = Curve25519.KeyAgreement.PrivateKey()
        let ephRaw = eph.publicKey.rawRepresentation
        // Pairing sends only a hash of the ephemeral key, and the key itself once the phone has answered, so nobody in
        // the middle can pick keys that make both screens show the same code.
        let pairing = mode == "pair"
        let version = pairing ? 2 : 1
        var hello: [String: Any] = [
            "t": "hello", "v": version, "mode": mode, "name": myName, "device": "mac", "s": identity.publicRaw.base64EncodedString(),
        ]
        if pairing { hello["c"] = commitment(ephRaw).base64EncodedString() } else { hello["e"] = ephRaw.base64EncodedString() }
        let helloI = try JSONSerialization.data(withJSONObject: hello)
        try await framer.send(helloI)
        let helloR = try await framer.receive()
        if let r = try? JSONSerialization.jsonObject(with: helloR) as? [String: Any], r["t"] as? String == "refused" { throw LinkError.refused }
        guard let r = try JSONSerialization.jsonObject(with: helloR) as? [String: Any], r["t"] as? String == "hello", r["v"] as? Int == version,
              let sB = (r["s"] as? String).flatMap({ Data(base64Encoded: $0) }),
              let eB = (r["e"] as? String).flatMap({ Data(base64Encoded: $0) })
        else { throw LinkError.badHello }
        if let expectedPeer, expectedPeer != sB { throw LinkError.wrongPhone }

        let sR = try Curve25519.KeyAgreement.PublicKey(rawRepresentation: sB)
        let eR = try Curve25519.KeyAgreement.PublicKey(rawRepresentation: eB)
        if pairing {
            try await framer.send(try JSONSerialization.data(withJSONObject: ["t": "reveal", "e": ephRaw.base64EncodedString()]))
        }
        let th = Data(SHA256.hash(data: helloI + helloR))
        var ikm = Data()
        ikm += try dh(eph, eR)
        ikm += try dh(identity.key, eR)
        ikm += try dh(eph, sR)
        let okm = HKDF<SHA256>.deriveKey(inputKeyMaterial: SymmetricKey(data: ikm), salt: th, info: Data("cosys/v1/keys".utf8), outputByteCount: 64)
            .withUnsafeBytes { Data($0) }
        let sasBytes = HKDF<SHA256>.deriveKey(inputKeyMaterial: SymmetricKey(data: ikm), salt: th, info: Data("cosys/v1/sas".utf8), outputByteCount: 4)
            .withUnsafeBytes { Data($0) }
        let sasValue = sasBytes.reduce(UInt64(0)) { $0 << 8 | UInt64($1) } % 1_000_000
        return SecureSession(
            pipe: pipe,
            sendKey: SymmetricKey(data: okm.prefix(32)), recvKey: SymmetricKey(data: okm.suffix(32)),
            peerStatic: sB, peerName: (r["name"] as? String) ?? "Phone", sas: String(format: "%06llu", sasValue)
        )
    }

    private static func commitment(_ ephRaw: Data) -> Data { Data(SHA256.hash(data: Data("cosys/v2/commit".utf8) + ephRaw)) }

    /// Refuses an all-zero result: a small-order public key would make the secret, and so the pairing code, known to anyone.
    private static func dh(_ key: Curve25519.KeyAgreement.PrivateKey, _ pub: Curve25519.KeyAgreement.PublicKey) throws -> Data {
        let secret = try key.sharedSecretFromKeyAgreement(with: pub).raw
        guard secret.contains(where: { $0 != 0 }) else { throw LinkError.badHello }
        return secret
    }

    private static func nonce(_ c: UInt64) throws -> AES.GCM.Nonce {
        var be = c.bigEndian
        return try AES.GCM.Nonce(data: Data(count: 4) + Data(bytes: &be, count: 8))
    }

    func send(_ msg: [String: Any]) async throws {
        try await sendRaw(try JSONSerialization.data(withJSONObject: msg))
    }

    /// Any plaintext: JSON messages start with "{", file chunks with 0x01, an app's bytes with 0x02.
    func sendRaw(_ plain: Data) async throws {
        let box = try AES.GCM.seal(plain, using: sendKey, nonce: Self.nonce(sendCounter))
        sendCounter += 1
        let (before, framer) = (lastWrite, framer)
        let write = Task {
            _ = await before?.result
            try await framer.send(box.ciphertext + box.tag)
        }
        lastWrite = write
        try await write.value
    }

    func receive() async throws -> [String: Any] {
        (try JSONSerialization.jsonObject(with: try await receiveRaw()) as? [String: Any]) ?? [:]
    }

    func receiveRaw() async throws -> Data {
        let sealed = try await framer.receive()
        guard sealed.count >= 16 else { throw LinkError.closed }
        let box = try AES.GCM.SealedBox(nonce: Self.nonce(recvCounter), ciphertext: sealed.dropLast(16), tag: sealed.suffix(16))
        recvCounter += 1
        return try AES.GCM.open(box, using: recvKey)
    }

    nonisolated func close() { pipe.close() }

    static func fingerprint(_ raw: Data) -> String {
        SHA256.hash(data: raw).prefix(8).map { String(format: "%02x", $0) }.joined()
    }
}

private extension SharedSecret {
    var raw: Data { withUnsafeBytes { Data($0) } }
}
