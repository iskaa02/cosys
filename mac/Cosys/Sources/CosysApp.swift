import AppKit
import SwiftUI

@main
struct CosysApp: App {
    @NSApplicationDelegateAdaptor(AppDelegate.self) private var delegate
    @State private var model = AppModel.shared

    var body: some Scene {
        MenuBarExtra {
            MenuView().environment(model)
        } label: {
            MenuBarLabel(model: model)
        }
        .menuBarExtraStyle(.window)

        Window("Phone", id: "phone") {
            PhoneView().environment(model)
        }
        .defaultSize(width: 780, height: 560)
        .windowToolbarStyle(.unified)
        // Opens only when asked for, never by itself at login.
        .defaultLaunchBehavior(.suppressed)
        .restorationBehavior(.disabled)
        // cosys:// links go to the app delegate; by default SwiftUI also opens this window for every one of them.
        .handlesExternalEvents(matching: [])
        .commands { PhoneCommands(model: model) }

        Settings {
            SettingsView().environment(model)
        }
    }
}

/// The menu bar icon. Also hands the model SwiftUI's openWindow, which only views can get, so URLs and
/// notifications can open the Phone window.
private struct MenuBarLabel: View {
    let model: AppModel
    @Environment(\.openWindow) private var openWindow

    var body: some View {
        Image(nsImage: MenuBarGlyph.image(connected: model.isConnected))
            .accessibilityLabel(model.isConnected ? "Cosys, phone connected" : "Cosys, phone not connected")
            .task { model.openWindowAction = { openWindow(id: $0) } }
    }
}

/// A phone outline for the menu bar: solid when the phone is connected, faded when it isn't.
enum MenuBarGlyph {
    @MainActor static func image(connected: Bool) -> NSImage {
        let config = NSImage.SymbolConfiguration(pointSize: 14, weight: connected ? .semibold : .regular)
        guard let symbol = NSImage(systemSymbolName: "smartphone", accessibilityDescription: "Cosys")?.withSymbolConfiguration(config) else { return NSImage() }
        let img = NSImage(size: symbol.size, flipped: false) { rect in
            symbol.draw(in: rect, from: .zero, operation: .sourceOver, fraction: connected ? 1 : 0.45)
            return true
        }
        img.isTemplate = true
        return img
    }
}

final class AppDelegate: NSObject, NSApplicationDelegate {
    func application(_ app: NSApplication, open urls: [URL]) {
        MainActor.assumeIsolated { urls.forEach { AppModel.shared.open(url: $0) } }
    }

    /// Opening Cosys again (from Finder, Spotlight or the Dock) shows something, though it has no window of its own.
    func applicationShouldHandleReopen(_ app: NSApplication, hasVisibleWindows: Bool) -> Bool {
        MainActor.assumeIsolated {
            if AppPresence.hasWindow { return true }
            AppPresence.openMenuPanel()
            return false
        }
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ app: NSApplication) -> Bool { false }
}
