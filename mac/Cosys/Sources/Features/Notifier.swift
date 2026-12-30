import AppKit
import UserNotifications

/// A phone notification as the Mac shows it.
struct MirroredNote: Identifiable, Equatable {
    struct Action: Equatable { let index: Int; let title: String; let reply: Bool }
    let key: String
    let pkg: String
    let app: String
    let title: String
    let text: String
    let when: Date
    let actions: [Action]
    /// A chat's last unread messages, oldest first and `text` the last, when there is more than one.
    var messages: [String] = []
    var id: String { key }

    /// What the notification says: the unread messages, a line each. A banner cuts off the end, so the older
    /// ones are kept to about a line for the newest to show.
    var body: String {
        guard messages.count > 1 else { return text }
        let older = messages.dropLast().map { m in
            let line = m.split(whereSeparator: \.isNewline).joined(separator: " ")
            return line.count > 45 ? line.prefix(44) + "…" : line
        }
        return (older + [messages.last!]).joined(separator: "\n")
    }

    /// A one-time code in the text, if it looks like one ("Your code is 123456", "G-123456", "رمز التحقق 1234").
    var code: String? {
        let all = title + " " + text
        let hint = try! NSRegularExpression(pattern: "(code|otp|passcode|password|verification|verify|pin|رمز|كود|تحقق)", options: .caseInsensitive)
        guard hint.firstMatch(in: all, range: NSRange(all.startIndex..., in: all)) != nil else { return nil }
        let digits = try! NSRegularExpression(pattern: "(?<![\\d-])(\\d{3}[- ]?\\d{3}|\\d{4,8})(?![\\d-])")
        guard let m = digits.firstMatch(in: all, range: NSRange(all.startIndex..., in: all)), let r = Range(m.range(at: 1), in: all) else { return nil }
        return all[r].filter(\.isNumber)
    }
}

/// Shows mirrored phone notifications and clipboard notices, and turns clicks into phone actions.
@MainActor
final class Notifier: NSObject, UNUserNotificationCenterDelegate {
    private let center = UNUserNotificationCenter.current()
    private var categories: Set<UNNotificationCategory> = []
    private let iconDir = FileManager.default.temporaryDirectory.appendingPathComponent("cosys-icons", isDirectory: true)
    private(set) var icons: [String: NSImage] = [:]
    weak var model: AppModel?

    override init() {
        super.init()
        center.delegate = self
        try? FileManager.default.createDirectory(at: iconDir, withIntermediateDirectories: true)
    }

    func requestAuthorization() {
        center.requestAuthorization(options: [.alert, .sound]) { _, _ in }
    }

    func storeIcon(pkg: String, base64: String) {
        guard let data = Data(base64Encoded: base64), let img = NSImage(data: data) else { return }
        icons[pkg] = img
        try? data.write(to: iconDir.appendingPathComponent("\(pkg).png"))
    }

    func show(_ note: MirroredNote) {
        let content = UNMutableNotificationContent()
        content.title = note.title.isEmpty ? note.app : note.title
        content.subtitle = note.title.isEmpty ? "" : note.app
        content.body = note.body
        content.threadIdentifier = note.pkg
        content.sound = .default
        content.userInfo = ["kind": "mirror", "key": note.key, "code": note.code ?? "", "pkg": note.pkg, "title": note.title]
        content.categoryIdentifier = category(for: note)
        // A copy per notification: the system moves attachment files.
        let src = iconDir.appendingPathComponent("\(note.pkg).png")
        if FileManager.default.fileExists(atPath: src.path) {
            let copy = iconDir.appendingPathComponent(UUID().uuidString + ".png")
            if (try? FileManager.default.copyItem(at: src, to: copy)) != nil,
               let att = try? UNNotificationAttachment(identifier: "icon", url: copy) { content.attachments = [att] }
        }
        center.add(UNNotificationRequest(identifier: note.key, content: content, trigger: nil))
    }

    func remove(key: String) {
        center.removeDeliveredNotifications(withIdentifiers: [key])
    }

    func notice(_ title: String, _ body: String) {
        let content = UNMutableNotificationContent()
        content.title = title
        content.body = body
        content.userInfo = ["kind": "notice"]
        center.add(UNNotificationRequest(identifier: "notice-\(UUID())", content: content, trigger: nil))
    }

    /// A short confirmation of something the user just did, which leaves Notification Center by itself.
    func confirm(_ title: String, _ body: String) {
        let content = UNMutableNotificationContent()
        content.title = title
        content.body = body
        content.userInfo = ["kind": "notice"]
        let id = "confirm-\(UUID())"
        center.add(UNNotificationRequest(identifier: id, content: content, trigger: nil))
        Task { try? await Task.sleep(for: .seconds(8)); remove(key: id) }
    }

    /// "No internet. Connect through your phone?" Clicking it or Connect starts the hotspot flow.
    func offerHotspot(phone: String) {
        let content = UNMutableNotificationContent()
        content.title = "No internet"
        content.body = "Connect through \(phone)'s hotspot?"
        content.userInfo = ["kind": "offer-hotspot"]
        let id = "offer-hotspot"
        if !categories.contains(where: { $0.identifier == id }) {
            categories.insert(UNNotificationCategory(identifier: id, actions: [UNNotificationAction(identifier: "connect", title: "Connect")], intentIdentifiers: [], options: []))
            center.setNotificationCategories(categories)
        }
        content.categoryIdentifier = id
        center.add(UNNotificationRequest(identifier: "offer-hotspot", content: content, trigger: nil))
    }

    /// "Received photo.jpg": clicking it shows the files in Finder.
    func fileNotice(_ title: String, _ body: String, files: [URL]) {
        let content = UNMutableNotificationContent()
        content.title = title
        content.body = body
        content.sound = .default
        content.userInfo = ["kind": "file", "paths": files.map(\.path)]
        center.add(UNNotificationRequest(identifier: "file-\(UUID())", content: content, trigger: nil))
    }

    private func category(for note: MirroredNote) -> String {
        var actions: [UNNotificationAction] = []
        if let code = note.code { actions.append(UNNotificationAction(identifier: "copy-code", title: "Copy \(code)")) }
        for a in note.actions {
            if a.reply {
                actions.append(UNTextInputNotificationAction(identifier: "a\(a.index)", title: a.title.isEmpty ? "Reply" : a.title, textInputButtonTitle: "Send", textInputPlaceholder: "Message"))
            } else {
                actions.append(UNNotificationAction(identifier: "a\(a.index)", title: a.title))
            }
        }
        let id = "m:" + actions.map { "\($0.identifier)=\($0.title)" }.joined(separator: "|")
        if !categories.contains(where: { $0.identifier == id }) {
            categories.insert(UNNotificationCategory(identifier: id, actions: actions, intentIdentifiers: [], options: [.customDismissAction]))
            center.setNotificationCategories(categories)
        }
        return id
    }

    nonisolated func userNotificationCenter(_ c: UNUserNotificationCenter, willPresent n: UNNotification) async -> UNNotificationPresentationOptions {
        [.banner, .list, .sound]
    }

    nonisolated func userNotificationCenter(_ c: UNUserNotificationCenter, didReceive r: UNNotificationResponse) async {
        let info = r.notification.request.content.userInfo
        if info["kind"] as? String == "offer-hotspot", r.actionIdentifier != UNNotificationDismissActionIdentifier {
            await MainActor.run { Task { model?.resetHotspotFlow(); await model?.connectViaPhone() } }
            return
        }
        if info["kind"] as? String == "file", r.actionIdentifier == UNNotificationDefaultActionIdentifier {
            let urls = (info["paths"] as? [String] ?? []).map { URL(fileURLWithPath: $0) }.filter { FileManager.default.fileExists(atPath: $0.path) }
            await MainActor.run { NSWorkspace.shared.activateFileViewerSelecting(urls) }
            return
        }
        guard info["kind"] as? String == "mirror", let key = info["key"] as? String else { return }
        let id = r.actionIdentifier
        let reply = (r as? UNTextInputNotificationResponse)?.userText
        let code = info["code"] as? String
        let pkg = info["pkg"] as? String ?? "", title = info["title"] as? String ?? ""
        await MainActor.run {
            switch id {
            case UNNotificationDefaultActionIdentifier: model?.openNotification(pkg: pkg, title: title)
            case UNNotificationDismissActionIdentifier: model?.dismissOnPhone(key)
            case "copy-code":
                if let code { NSPasteboard.general.clearContents(); NSPasteboard.general.setString(code, forType: .string) }
            case let a where a.hasPrefix("a"): if let i = Int(a.dropFirst()) { model?.runAction(key: key, index: i, reply: reply) }
            default: break
            }
        }
    }
}
