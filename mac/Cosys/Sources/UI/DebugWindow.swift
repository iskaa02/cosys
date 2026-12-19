#if DEBUG
import AppKit
import SwiftUI
import WidgetKit

/// Shows the menu panel in a normal window, so it can be screenshotted in tests.
@MainActor
enum DebugWindow {
    private static var window: NSWindow?
    private static var settings: NSWindow?

    static func show() {
        if window == nil {
            let host = NSHostingView(rootView: MenuView().environment(AppModel.shared))
            let w = NSWindow(contentRect: .init(x: 200, y: 200, width: 344, height: 400), styleMask: [.titled, .closable, .fullSizeContentView], backing: .buffered, defer: false)
            w.titlebarAppearsTransparent = true
            w.title = "Cosys Preview"
            w.isReleasedWhenClosed = false
            let glass = NSGlassEffectView()
            glass.contentView = host
            w.contentView = glass
            window = w
        }
        NSApp.activate()
        window?.makeKeyAndOrderFront(nil)
    }

    /// Renders the widget views to /tmp-like scratch files for review.
    static func renderWidgets() {
        let base = PhoneSnapshot.load()
        let dir = FileManager.default.temporaryDirectory
        // Each state of the bottom slot, faked on top of the real snapshot.
        var states: [(String, PhoneSnapshot?)] = [("", base)]
        if let b = base {
            func with(_ f: (inout PhoneSnapshot) -> Void) -> PhoneSnapshot {
                var s = b; s.connected = true
                if s.battery < 0 { s.battery = 90; s.charging = true }
                if s.sims == nil { s.net = "wifi"; s.signal = 3; s.sims = PhoneSnapshot.sample.sims }
                s.call = nil; s.media = nil; s.missed = nil; s.transfer = nil
                f(&s)
                return s
            }
            states += [
                ("-hotspot", with { _ in }),
                ("-onhotspot", with { $0.macOnHotspot = true; $0.hotspot = "on"; $0.hotspotBytes = 1_234_000_000 }),
                ("-ringing", with { $0.call = .init(name: "Test Caller", ringing: true, since: nil) }),
                ("-call", with { $0.call = .init(name: "Test Caller", ringing: false, since: .now - 192) }),
                ("-media", with { $0.media = .init(title: "Blinding Lights", artist: "The Weeknd", playing: true, hasArt: false) }),
                ("-missed", with { $0.missed = .init(count: 2, name: "Test Caller", number: "0912345678", at: .now - 600) }),
                ("-transfer", with { $0.transfer = .init(title: "IMG_2041.jpg", done: 2_100_000, total: 4_800_000, outgoing: true) }),
                ("-low", with { $0.battery = 14; $0.charging = false }),
                ("-offline", with { $0.connected = false; $0.updated = .now - 720 }),
            ]
        }
        for (state, snap) in states {
        for (name, family, size) in [("small", WidgetFamily.systemSmall, CGSize(width: 170, height: 170)), ("medium", .systemMedium, CGSize(width: 364, height: 170))] {
            for dark in [false, true] {
                let view = PhoneWidgetView(family: family, entry: PhoneEntry(date: .now, snap: snap))
                    .padding(16)
                    .frame(width: size.width, height: size.height)
                    .background(dark ? Color(white: 0.17) : Color(white: 0.94), in: .rect(cornerRadius: 22))
                    .environment(\.colorScheme, dark ? .dark : .light)
                let r = ImageRenderer(content: view)
                r.scale = 2
                if let img = r.nsImage, let tiff = img.tiffRepresentation, let rep = NSBitmapImageRep(data: tiff),
                   let png = rep.representation(using: .png, properties: [:]) {
                    try? png.write(to: dir.appendingPathComponent("cosys-widget-\(name)\(state)-\(dark ? "dark" : "light").png"))
                }
            }
        }
        }
        print("widgets rendered to", dir.path)
    }

    static func showSettings(tab: String = "General") {
        settings?.close()
        settings = nil
        if settings == nil {
            let w = NSWindow(contentViewController: NSHostingController(rootView: SettingsView(tab: tab).environment(AppModel.shared)))
            w.title = "Cosys Settings Preview"
            w.isReleasedWhenClosed = false
            settings = w
        }
        NSApp.activate()
        settings?.makeKeyAndOrderFront(nil)
    }
}
#endif
