import CryptoKit
import Foundation

struct PairedPhone: Codable, Equatable {
    var key: Data
    var name: String
    var fingerprint: String { SecureSession.fingerprint(key) }
}

struct HotspotCreds: Codable, Equatable {
    var ssid: String
    var pass: String
}

/// Keys and secrets, in a file only this user can read (~/Library/Application Support/Cosys/vault.json, mode 0600).
struct Vault: Codable {
    var identity: Data
    var phone: PairedPhone?
    var hotspot: HotspotCreds?

    private static var url: URL { PhoneSnapshot.directory.appendingPathComponent("vault.json") }

    static func load() -> Vault {
        if let d = try? Data(contentsOf: url), let v = try? JSONDecoder().decode(Vault.self, from: d) { return v }
        let v = Vault(identity: Curve25519.KeyAgreement.PrivateKey().rawRepresentation, phone: nil, hotspot: nil)
        v.save()
        return v
    }

    func save() {
        try? FileManager.default.createDirectory(at: PhoneSnapshot.directory, withIntermediateDirectories: true)
        guard let d = try? JSONEncoder().encode(self) else { return }
        try? d.write(to: Self.url, options: [.atomic])
        try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: Self.url.path)
    }

    var identityKey: Identity { Identity(key: (try? .init(rawRepresentation: identity)) ?? .init()) }
}
