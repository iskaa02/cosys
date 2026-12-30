import AppKit
import SwiftUI

/// The incoming-call alert: a glass panel at the top right, like a system banner, with Decline and
/// Answer always visible. Used instead of a system notification, which can't be styled and hides its buttons.
/// It's a window of our own, so a Focus doesn't hide it (reading the Focus needs an entitlement from Apple).
/// Shown while the phone's call is ringing; hidden when it's answered, declined or missed.
@MainActor
enum CallAlert {
    private static var panel: NSPanel?
    /// Drives the slide: in from the right edge when shown, back out when hidden.
    @Observable final class Slide { var shown = false }
    private static let slide = Slide()

    /// Shows or hides the alert to match the current call.
    static func update(_ model: AppModel) {
        guard model.showCalls, let call = model.calls.call, call.ringing else { hide(); return }
        if panel == nil { show(model) }
    }

    private static func show(_ model: AppModel) {
        // Reaches the screen's right edge (the card keeps a margin inside it), so the slide comes from off-screen.
        let margin: CGFloat = 12
        let size = NSSize(width: 380 + margin * 2, height: 84 + margin * 2)
        let p = NSPanel(contentRect: .init(origin: .zero, size: size), styleMask: [.borderless, .nonactivatingPanel], backing: .buffered, defer: false)
        p.isFloatingPanel = true
        p.level = .statusBar
        p.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary, .stationary, .ignoresCycle]
        p.backgroundColor = .clear
        p.isOpaque = false
        p.hasShadow = false   // the glass brings its own
        p.hidesOnDeactivate = false
        p.isMovableByWindowBackground = true
        let host = NSHostingView(rootView: CallAlertView(slide: slide).environment(model))
        host.frame = .init(origin: .zero, size: size)
        p.contentView = host
        let screen = NSScreen.main ?? NSScreen.screens[0]
        let v = screen.visibleFrame
        // Below the menu bar even when it hides itself (then visibleFrame reaches the top of the screen).
        let menuBar = max(screen.safeAreaInsets.top, NSStatusBar.system.thickness)
        let top = min(v.maxY, screen.frame.maxY - menuBar)
        let end = NSPoint(x: screen.frame.maxX - size.width, y: top - size.height + 2)
        // The panel stays put and its content slides in: animating the window's origin got cut short (the hosting
        // view resizes the panel), leaving it in the wrong place.
        p.setFrameOrigin(end)
        slide.shown = false
        p.orderFrontRegardless()
        DispatchQueue.main.async { withAnimation(.spring(duration: 0.45, bounce: 0.18)) { slide.shown = true } }
        NSSound(named: "Glass")?.play()
        let who = model.calls.call.map { $0.name.isEmpty ? $0.number : $0.name } ?? ""
        NSAccessibility.post(element: NSApp as Any, notification: .announcementRequested,
                             userInfo: [.announcement: "Incoming call from \(who.isEmpty ? "unknown caller" : who)", .priority: NSAccessibilityPriorityLevel.high.rawValue])
        panel = p
    }

    static func hide() {
        guard let p = panel else { return }
        panel = nil
        withAnimation(.easeIn(duration: 0.25)) { slide.shown = false } completion: { p.orderOut(nil) }
    }
}

private struct CallAlertView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let slide: CallAlert.Slide

    var body: some View {
        let calls = model.calls
        if let call = calls.call {
            let contact = calls.contact(for: call.number)
            let name = !call.name.isEmpty ? call.name : contact?.name ?? (call.number.isEmpty ? "Unknown caller" : call.number)
            HStack(spacing: 12) {
                Avatar(name: name, image: calls.photo(contact?.id), size: 48)
                VStack(alignment: .leading, spacing: 2) {
                    Text(name).font(.system(size: 16, weight: .semibold)).lineLimit(1)
                    Text(!call.number.isEmpty && call.number != name ? call.number : "Incoming call")
                        .font(.system(size: 12)).foregroundStyle(.secondary).lineLimit(1)
                }
                Spacer(minLength: 8)
                Button { calls.end() } label: { Image(systemName: "phone.down.fill") }
                    .buttonStyle(CallButtonStyle(color: .red, size: 44))
                    .accessibilityLabel("Decline")
                    .help("Decline")
                Button { calls.answer() } label: { Image(systemName: "phone.fill") }
                    .buttonStyle(CallButtonStyle(color: .green, size: 44))
                    .accessibilityLabel("Answer")
                    .help("Answer")
            }
            .padding(.horizontal, 16)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .glassEffect(.regular, in: .rect(cornerRadius: 24, style: .continuous))
            .padding(12)   // room for the glass's shadow
            .offset(x: slide.shown || reduceMotion ? 0 : 420)
            .opacity(slide.shown ? 1 : 0)
        }
    }
}
