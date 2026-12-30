import SwiftUI

/// The menus shown while the Phone window is open. SwiftUI refreshes an item's enabled state only when macOS uses it
/// (a menu opens or a shortcut is pressed), so NSMenuItem.isEnabled read at any other time can be out of date.
struct PhoneCommands: Commands {
    let model: AppModel

    var body: some Commands {
        SidebarCommands()
        CommandGroup(replacing: .newItem) { FileItems(model: model) }
        CommandGroup(after: .textEditing) { FindItem(model: model) }
        CommandGroup(before: .sidebar) { ViewItems(model: model) }
        CommandMenu("Call") { CallItems(model: model) }
        // There is no help book, and the default item only says so.
        CommandGroup(replacing: .help) {}
    }
}

private struct FileItems: View {
    let model: AppModel

    var body: some View {
        Button("New Message") { PhoneWindow.show(tab: .messages); model.messages.compose() }
            .keyboardShortcut("n").disabled(!model.isConnected)
        Divider()
        Button("Send File…") { model.chooseFilesToSend() }
            .keyboardShortcut("o").disabled(!model.isConnected)
        Button("Send Clipboard to Phone") { model.sendClipboard() }
            .keyboardShortcut("v", modifiers: [.command, .shift]).disabled(!model.isConnected)
    }
}

private struct FindItem: View {
    let model: AppModel

    var body: some View {
        Button("Find") { model.calls.findRequest += 1 }
            .keyboardShortcut("f").disabled(model.calls.tab == .keypad)
    }
}

private struct ViewItems: View {
    let model: AppModel

    var body: some View {
        ForEach(Array(PhoneTab.allCases.enumerated()), id: \.element) { i, t in
            Button(t.rawValue) { PhoneWindow.show(tab: t) }
                .keyboardShortcut(KeyEquivalent(Character("\(i + 1)")))
        }
        Divider()
        Button("Refresh") { model.refreshPhoneData() }
            .keyboardShortcut("r").disabled(!model.isConnected)
        Divider()
    }
}

private struct CallItems: View {
    let model: AppModel

    var body: some View {
        let calls = model.calls
        let target = calls.target(message: model.messages)
        Button(target.map { "Call \($0.name)" } ?? "Call") { if let target { calls.dial(target.number) } }
            .keyboardShortcut("c", modifiers: [.command, .shift]).disabled(target == nil || !calls.canCall)
        Divider()
        Button("Answer") { calls.answer() }
            .keyboardShortcut("a", modifiers: [.command, .shift]).disabled(calls.call?.ringing != true)
        Button(calls.call?.ringing == true ? "Decline" : "End Call") { calls.end() }
            .keyboardShortcut("e", modifiers: [.command, .shift]).disabled(calls.call == nil)
    }
}

/// A toolbar search field that Edit > Find moves to.
private struct PhoneSearch: ViewModifier {
    @Environment(AppModel.self) private var model
    @Binding var text: String
    let prompt: String
    @FocusState private var focused: Bool

    func body(content: Content) -> some View {
        content
            .searchable(text: $text, placement: .toolbar, prompt: prompt)
            .searchFocused($focused)
            .onChange(of: model.calls.findRequest) { focused = true }
    }
}

extension View {
    func phoneSearch(_ text: Binding<String>, prompt: String) -> some View { modifier(PhoneSearch(text: text, prompt: prompt)) }
}
