import AppKit
import SwiftUI

/// Where Cosys shows itself. It lives in the menu bar, and joins the Dock, Cmd-Tab and the menu bar's menus only
/// while one of its windows (Phone, Settings) is open.
@MainActor
enum AppPresence {
    /// Windows showing the menu bar panel, added by its content.
    static let menuPanels = NSHashTable<NSWindow>.weakObjects()
    static var menuPanelVisible: Bool { menuPanels.allObjects.contains(where: \.isVisible) }

    private static let tracked = NSHashTable<NSWindow>.weakObjects()

    /// Counts [window] as one that puts Cosys in the Dock while it's open.
    static func track(_ window: NSWindow) {
        guard !tracked.contains(window) else { return }
        tracked.add(window)
        let center = NotificationCenter.default
        center.addObserver(forName: NSWindow.didBecomeKeyNotification, object: window, queue: .main) { _ in
            MainActor.assumeIsolated { update() }
        }
        center.addObserver(forName: NSWindow.willCloseNotification, object: window, queue: .main) { _ in
            // The window still counts as visible while it's closing.
            DispatchQueue.main.async { update() }
        }
    }

    /// Call before opening a window: the menus only appear if the app is a regular one when it activates.
    static func prepareForWindow() {
        if NSApp.activationPolicy() != .regular { NSApp.setActivationPolicy(.regular) }
        NSApp.activate()
    }

    static var hasWindow: Bool { tracked.allObjects.contains { $0.isVisible || $0.isMiniaturized } }

    private static func update() {
        let policy: NSApplication.ActivationPolicy = hasWindow ? .regular : .accessory
        if NSApp.activationPolicy() != policy { NSApp.setActivationPolicy(policy) }
    }

    // MARK: The panel, opened from code

    private static var panel: NSPanel?

    /// Shows the menu bar panel's content under the menu bar icon until the user clicks elsewhere. SwiftUI can't open
    /// a MenuBarExtra from code, and on macOS 27 clicking its button from code does nothing, so this is a panel of our own.
    static func openMenuPanel() {
        guard !menuPanelVisible else { return }
        let host = NSHostingController(rootView: MenuView().environment(AppModel.shared))
        host.sizingOptions = [.preferredContentSize]
        let p = KeyPanel(contentRect: .zero, styleMask: [.borderless, .nonactivatingPanel], backing: .buffered, defer: false)
        let glass = NSGlassEffectView()
        glass.cornerRadius = 18
        glass.contentView = host.view
        let holder = NSViewController()
        holder.view = glass
        holder.addChild(host)
        p.contentViewController = holder
        p.backgroundColor = .clear
        p.isOpaque = false
        p.hasShadow = false   // the glass brings its own; the window's would be square
        p.level = .popUpMenu
        p.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
        p.isReleasedWhenClosed = false
        let icon = NSApp.windows.first { hasStatusButton($0.contentView) }?.frame
        let screen = (icon.flatMap { f in NSScreen.screens.first { $0.frame.intersects(f) } } ?? NSScreen.main ?? NSScreen.screens[0]).visibleFrame
        p.layoutIfNeeded()
        let size = glass.fittingSize
        p.setContentSize(size)
        let x = min(max(icon?.minX ?? screen.maxX, screen.minX + 8), screen.maxX - size.width - 8)
        p.setFrameTopLeftPoint(NSPoint(x: x, y: screen.maxY - 6))
        NotificationCenter.default.addObserver(forName: NSWindow.didResignKeyNotification, object: p, queue: .main) { _ in
            MainActor.assumeIsolated { closePanel() }
        }
        panel = p
        NSApp.activate()
        p.makeKeyAndOrderFront(nil)
    }

    fileprivate static func closePanel() { panel?.orderOut(nil); panel = nil }

    private static func hasStatusButton(_ view: NSView?) -> Bool {
        guard let view else { return false }
        return view is NSStatusBarButton || view.subviews.contains { hasStatusButton($0) }
    }

    /// A borderless window can't be key by default, and only a key one notices clicks elsewhere. Esc closes it.
    private final class KeyPanel: NSPanel {
        override var canBecomeKey: Bool { true }
        override func cancelOperation(_ sender: Any?) { AppPresence.closePanel() }
    }
}

/// Hands over the window a view is in.
struct WindowReader: NSViewRepresentable {
    let found: @MainActor (NSWindow) -> Void

    final class Probe: NSView {
        var found: (@MainActor (NSWindow) -> Void)?
        override func viewDidMoveToWindow() {
            super.viewDidMoveToWindow()
            if let window { found?(window) }
        }
    }

    func makeNSView(context: Context) -> Probe { let v = Probe(); v.found = found; return v }
    func updateNSView(_ v: Probe, context: Context) {}
}
