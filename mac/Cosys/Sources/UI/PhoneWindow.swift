import AppKit
import SwiftUI

/// The Phone window: recents, contacts and a keypad. Calls go through the phone, with the audio on the Bluetooth
/// headset both devices share.
@MainActor
enum PhoneWindow {
    static func show(tab: PhoneTab? = nil) {
        if let tab { AppModel.shared.calls.tab = tab }
        if (tab ?? AppModel.shared.calls.tab) == .recents { AppModel.shared.clearMissed() }
        AppPresence.prepareForWindow()
        AppModel.shared.openWindowAction?("phone")
        AppModel.shared.calls.loadRecents()
        AppModel.shared.calls.loadContacts()
    }
}

enum PhoneTab: String, CaseIterable, Identifiable {
    case recents = "Recents", messages = "Messages", contacts = "Contacts", keypad = "Keypad"
    var id: String { rawValue }
    var symbol: String { switch self { case .recents: "clock"; case .messages: "message"; case .contacts: "person.crop.circle"; case .keypad: "circle.grid.3x3" } }
}

struct PhoneView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        @Bindable var calls = model.calls
        let tab = calls.tab
        NavigationSplitView {
            List(selection: Binding<PhoneTab?>(get: { calls.tab }, set: { if let t = $0 { calls.tab = t } })) {
                ForEach(PhoneTab.allCases) { t in
                    Label(t.rawValue, systemImage: t.symbol)
                        .badge(t == .messages ? model.messages.unreadTotal : 0)
                        .tag(t)
                }
            }
            .safeAreaInset(edge: .bottom) { HeadsetStatus().padding(10) }
            .navigationSplitViewColumnWidth(min: 180, ideal: 200, max: 280)
        } detail: {
            VStack(spacing: 0) {
                switch tab {
                case .recents: RecentsPane(dialPad: { calls.keypadNumber = $0; calls.tab = .keypad })
                case .messages: MessagesPane()
                case .contacts: ContactsPane()
                case .keypad: KeypadPane(number: $calls.keypadNumber)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .safeAreaInset(edge: .bottom) {
                if let c = calls.call { InCallBar(call: c).padding(12).transition(reduceMotion ? .opacity : .move(edge: .bottom).combined(with: .opacity)) }
            }
            .animation(.smooth, value: calls.call)
            .toolbar {
                if (model.phone?.sims.count ?? 0) > 1 {
                    ToolbarItem {
                        Picker("Call from", selection: Binding(get: { calls.simChoice?.sub ?? -1 }, set: { calls.simSub = $0 })) {
                            Text("Default SIM").tag(-1)
                            ForEach((model.phone?.sims ?? []).filter { $0.sub != nil }, id: \.slot) { s in Text(simTitle(s)).tag(s.sub ?? -1) }
                        }
                        .help("The SIM calls are placed from")
                    }
                }
                ToolbarItem {
                    Button { model.refreshPhoneData() } label: { Label("Refresh", systemImage: "arrow.clockwise") }
                        .disabled(!model.isConnected)
                }
            }
        }
        .frame(minWidth: 720, minHeight: 440)
        .background(WindowReader { AppPresence.track($0) })
    }

    private func simTitle(_ s: SimInfo) -> String {
        let n = (s.name ?? "").isEmpty ? s.carrier : s.name!
        return "SIM \(s.slot + 1)" + (n.isEmpty ? "" : " · \(n)")
    }
}

// MARK: Headset

/// Whether calling is possible, and why not.
private struct HeadsetStatus: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        let calls = model.calls
        let (symbol, title, detail, ok): (String, String, String, Bool) = {
            if !model.isConnected { return ("iphone.slash", "Phone not connected", "Calls need your phone nearby.", false) }
            if calls.allowed == false { return ("lock", "Not allowed yet", "Open Cosys on your phone and allow Calls from your Mac.", false) }
            if let h = calls.shared { return ("headphones", h.name, "Calls use this headset.", true) }
            if let p = calls.phoneHeadsets.first { return ("headphones", "Connect \(p.name)", "It's connected to your phone. Connect it to this Mac too to call.", false) }
            return ("headphones", "No shared headset", "Connect a Bluetooth headset to both your phone and this Mac to call.", false)
        }()
        HStack(alignment: .top, spacing: 8) {
            Image(systemName: symbol).font(.system(size: 15, weight: .semibold)).foregroundStyle(ok ? Color.green : .secondary).frame(width: 20)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.callout.weight(.semibold)).lineLimit(1)
                // Not fixedSize: measured in a very narrow sidebar it would be taller than the window, and the
                // split view takes that as its minimum height.
                Text(detail).font(.caption).foregroundStyle(.secondary).lineLimit(5)
            }
            Spacer(minLength: 0)
        }
        .padding(10)
        .background(.fill.quaternary, in: .rect(cornerRadius: 12, style: .continuous))
        .accessibilityElement(children: .combine)
    }
}

// MARK: Recents

private struct RecentsPane: View {
    @Environment(AppModel.self) private var model
    let dialPad: (String) -> Void
    @State private var filter = ""
    @State private var missedOnly = false

    var body: some View {
        @Bindable var calls = model.calls
        let items = calls.recents.filter { r in
            (!missedOnly || r.type == "missed") &&
            (filter.isEmpty || r.title.localizedCaseInsensitiveContains(filter) || CallCenter.key(r.number).contains(filter.filter(\.isNumber).suffix(9)) && !filter.filter(\.isNumber).isEmpty)
        }
        Group {
            if calls.recents.isEmpty {
                EmptyPane(loading: calls.loadingRecents, symbol: "clock", title: "No Recents", message: emptyMessage)
            } else {
                List(selection: $calls.selectedRecent) {
                    ForEach(groups(items), id: \.0) { day, rows in
                        Section(day) {
                            ForEach(rows) { r in RecentRow(recent: r, dialPad: dialPad).tag(r.id) }
                        }
                    }
                }
                .contextMenu(forSelectionType: CallCenter.Recent.ID.self) { ids in
                    if let r = calls.recents.first(where: { ids.contains($0.id) }) {
                        Button("Call \(r.title)") { calls.dial(r.number) }.disabled(!calls.canCall)
                        Button("Edit Number Before Calling") { dialPad(r.number) }
                        Button("Send Message") { model.messages.open(address: r.number); model.calls.tab = .messages }
                        Button("Copy Number") { NSPasteboard.general.clearContents(); NSPasteboard.general.setString(r.number, forType: .string) }
                    }
                } primaryAction: { ids in
                    if let r = calls.recents.first(where: { ids.contains($0.id) }) { calls.dial(r.number) }
                }
            }
        }
        .phoneSearch($filter, prompt: "Search recents")
        .toolbar {
            ToolbarItem(placement: .navigation) {
                Picker("Show", selection: $missedOnly) { Text("All").tag(false); Text("Missed").tag(true) }
                    .pickerStyle(.segmented).fixedSize()
            }
        }
        .navigationTitle("Recents")
    }

    private var emptyMessage: String {
        if !model.isConnected { return "Connect your phone to see its calls." }
        if model.calls.allowed == false { return "Allow Calls from your Mac in Cosys on your phone." }
        return "Calls you make and get on your phone show here."
    }

    private func groups(_ items: [CallCenter.Recent]) -> [(String, [CallCenter.Recent])] {
        let cal = Calendar.current
        var out: [(String, [CallCenter.Recent])] = []
        for r in items {
            let day = cal.isDateInToday(r.date) ? "Today" : cal.isDateInYesterday(r.date) ? "Yesterday"
                : r.date.formatted(.dateTime.weekday(.wide).day().month(.wide))
            if out.last?.0 == day { out[out.count - 1].1.append(r) } else { out.append((day, [r])) }
        }
        return out
    }
}

private struct RecentRow: View {
    @Environment(AppModel.self) private var model
    let recent: CallCenter.Recent
    let dialPad: (String) -> Void
    @State private var hover = false

    var body: some View {
        let calls = model.calls
        let contact = calls.contact(for: recent.number)
        HStack(spacing: 10) {
            Avatar(name: contact?.name ?? recent.name, image: calls.photo(contact?.id ?? recent.contact), size: 32)
            VStack(alignment: .leading, spacing: 1) {
                Text(contact?.name ?? recent.title)
                    .font(.body.weight(.medium)).lineLimit(1)
                    .foregroundStyle(recent.type == "missed" || recent.type == "rejected" ? Color.red : .primary)
                HStack(spacing: 4) {
                    Image(systemName: typeSymbol).font(.caption2.weight(.bold)).accessibilityLabel(typeName)
                    Text(subtitle(contact)).lineLimit(1)
                }
                .font(.caption).foregroundStyle(.secondary)
            }
            Spacer(minLength: 8)
            VStack(alignment: .trailing, spacing: 1) {
                Text(recent.date.formatted(date: .omitted, time: .shortened)).font(.caption).foregroundStyle(.secondary)
                if recent.duration > 0 { Text(Duration.seconds(recent.duration).formatted(.time(pattern: recent.duration >= 3600 ? .hourMinuteSecond : .minuteSecond))).font(.caption2).foregroundStyle(.tertiary).monospacedDigit() }
            }
            Button { calls.dial(recent.number) } label: { Image(systemName: "phone.fill") }
                .buttonStyle(.borderless)
                .foregroundStyle(calls.canCall ? Color.green : .secondary)
                .disabled(!calls.canCall)
                .opacity(hover || calls.canCall ? 1 : 0.4)
                .accessibilityLabel("Call \(contact?.name ?? recent.title)")
                .help(calls.canCall ? "Call \(recent.title)" : "Calling needs a headset connected to both devices")
        }
        .padding(.vertical, 3)
        .onHover { hover = $0 }
    }

    private var typeName: String {
        switch recent.type {
        case "out": "Outgoing call"
        case "missed": "Missed call"
        case "rejected": "Declined call"
        case "blocked": "Blocked call"
        case "voicemail": "Voicemail"
        default: "Incoming call"
        }
    }

    private var typeSymbol: String {
        switch recent.type {
        case "out": "phone.arrow.up.right"
        case "missed": "phone.arrow.down.left"
        case "rejected", "blocked": "phone.down"
        case "voicemail": "recordingtape"
        default: "phone.arrow.down.left"
        }
    }

    private func subtitle(_ c: CallCenter.Contact?) -> String {
        var parts: [String] = []
        let label = c?.phones.first(where: { CallCenter.key($0.number) == CallCenter.key(recent.number) })?.label ?? recent.label
        if c != nil || !recent.name.isEmpty { parts.append(label.isEmpty ? recent.number : label) }
        else { parts.append(recent.type == "missed" ? "Missed" : recent.type == "out" ? "Outgoing" : "Incoming") }
        if let s = recent.slot, (model.phone?.sims.count ?? 0) > 1 { parts.append("SIM \(s + 1)") }
        return parts.joined(separator: " · ")
    }
}

// MARK: Contacts

private struct ContactsPane: View {
    @Environment(AppModel.self) private var model
    @State private var filter = ""

    var body: some View {
        @Bindable var calls = model.calls
        let q = filter.trimmingCharacters(in: .whitespaces)
        let digits = q.filter(\.isNumber)
        let items = calls.contacts.filter { c in
            q.isEmpty || c.name.localizedCaseInsensitiveContains(q) || (!digits.isEmpty && c.phones.contains { $0.number.filter(\.isNumber).contains(digits) })
        }
        HSplitView {
            Group {
                if calls.contacts.isEmpty {
                    EmptyPane(loading: calls.loadingContacts, symbol: "person.crop.circle", title: "No Contacts",
                              message: calls.allowed == false ? "Allow Calls from your Mac in Cosys on your phone." : "Your phone's contacts show here.")
                } else {
                    List(selection: $calls.selectedContact) {
                        let starred = items.filter(\.starred)
                        if !starred.isEmpty, q.isEmpty {
                            Section("Favorites") { ForEach(starred) { ContactRow(contact: $0).tag($0.id) } }
                        }
                        ForEach(sections(items), id: \.0) { letter, rows in
                            Section(letter) { ForEach(rows) { ContactRow(contact: $0).tag($0.id) } }
                        }
                    }
                }
            }
            .frame(minWidth: 200, idealWidth: 260, maxWidth: 400, maxHeight: .infinity)
            if let c = calls.contacts.first(where: { $0.id == calls.selectedContact }) {
                ContactDetail(contact: c).frame(minWidth: 280, maxWidth: .infinity, maxHeight: .infinity).layoutPriority(1)
            } else {
                Text(calls.contacts.isEmpty ? "" : "\(calls.contacts.count) contacts").foregroundStyle(.secondary)
                    .frame(minWidth: 280, maxWidth: .infinity, maxHeight: .infinity).layoutPriority(1)
            }
        }
        .phoneSearch($filter, prompt: "Search contacts")
        .navigationTitle("Contacts")
    }

    /// Letter sections in the phone's order, with names that start with a digit or symbol last, under "#".
    private func sections(_ items: [CallCenter.Contact]) -> [(String, [CallCenter.Contact])] {
        var out: [(String, [CallCenter.Contact])] = []
        var other: [CallCenter.Contact] = []
        for c in items {
            guard let f = c.name.first, f.isLetter else { other.append(c); continue }
            let first = String(f).uppercased()
            if out.last?.0 == first { out[out.count - 1].1.append(c) } else { out.append((first, [c])) }
        }
        if !other.isEmpty { out.append(("#", other)) }
        return out
    }
}

private struct ContactRow: View {
    @Environment(AppModel.self) private var model
    let contact: CallCenter.Contact

    var body: some View {
        HStack(spacing: 8) {
            Avatar(name: contact.name, image: model.calls.photo(contact.hasPhoto ? contact.id : nil), size: 26)
            Text(contact.name).lineLimit(1)
        }
    }
}

private struct ContactDetail: View {
    @Environment(AppModel.self) private var model
    let contact: CallCenter.Contact

    var body: some View {
        let calls = model.calls
        VStack(spacing: 14) {
            Avatar(name: contact.name, image: calls.photo(contact.hasPhoto ? contact.id : nil), size: 84)
            Text(contact.name).font(.title2.weight(.semibold)).multilineTextAlignment(.center)
            VStack(spacing: 0) {
                ForEach(Array(contact.phones.enumerated()), id: \.offset) { i, p in
                    if i > 0 { Divider().padding(.leading, 12) }
                    HStack {
                        VStack(alignment: .leading, spacing: 1) {
                            Text(p.label).font(.caption).foregroundStyle(.secondary)
                            Text(p.number).font(.body.monospacedDigit()).textSelection(.enabled)
                        }
                        Spacer()
                        Button { model.messages.open(address: p.number); calls.tab = .messages } label: { Image(systemName: "message.fill") }
                            .buttonStyle(.bordered)
                            .accessibilityLabel("Message \(p.label)")
                            .help("Message")
                        Button { calls.dial(p.number) } label: { Label("Call", systemImage: "phone.fill") }
                            .buttonStyle(.borderedProminent).tint(.green)
                            .disabled(!calls.canCall)
                    }
                    .padding(.horizontal, 12).padding(.vertical, 8)
                }
            }
            .background(.fill.quaternary, in: .rect(cornerRadius: 12, style: .continuous))
            .frame(maxWidth: 360)
            Spacer()
        }
        .padding(.top, 36).padding(.horizontal, 24)
    }
}

// MARK: Keypad

private struct KeypadPane: View {
    @Environment(AppModel.self) private var model
    @Binding var number: String
    @FocusState private var focused: Bool

    private let keys: [(String, String)] = [
        ("1", ""), ("2", "ABC"), ("3", "DEF"), ("4", "GHI"), ("5", "JKL"), ("6", "MNO"),
        ("7", "PQRS"), ("8", "TUV"), ("9", "WXYZ"), ("*", ""), ("0", "+"), ("#", ""),
    ]

    var body: some View {
        let calls = model.calls
        let match = suggestions
        VStack(spacing: 16) {
            Spacer(minLength: 8)
            // Not a text field: typing anywhere in the pane adds digits (onKeyPress below), like a phone's keypad.
            Text(number.isEmpty ? "Type or click a number" : number)
                .font(.system(size: number.isEmpty ? 20 : 30, weight: .regular).monospacedDigit())
                .foregroundStyle(number.isEmpty ? .tertiary : .primary)
                .lineLimit(1).minimumScaleFactor(0.5)
                .textSelection(.enabled)
                .frame(maxWidth: 360, minHeight: 40)
            Group {
                if let c = match.first {
                    Button { number = c.1 } label: {
                        HStack(spacing: 6) {
                            Avatar(name: c.0.name, image: calls.photo(c.0.hasPhoto ? c.0.id : nil), size: 20)
                            Text(c.0.name).fontWeight(.medium)
                            Text(c.1).foregroundStyle(.secondary).monospacedDigit()
                            if match.count > 1 { Text("+\(match.count - 1)").foregroundStyle(.tertiary) }
                        }
                    }
                    .buttonStyle(.borderless)
                } else {
                    Text(" ")
                }
            }
            .font(.callout).frame(height: 22)
            Grid(horizontalSpacing: 18, verticalSpacing: 14) {
                ForEach(0..<4) { row in
                    GridRow {
                        ForEach(0..<3) { col in
                            let k = keys[row * 3 + col]
                            KeyButton(digit: k.0, letters: k.1) { number.append(k.0) } longPress: { if k.0 == "0" { number.append("+") } }
                        }
                    }
                }
            }
            HStack(spacing: 18) {
                Color.clear.frame(width: 64, height: 64)
                Button { calls.dial(number) } label: {
                    Image(systemName: "phone.fill").font(.system(size: 24, weight: .semibold)).foregroundStyle(.white)
                        .frame(width: 64, height: 64)
                        .background(calls.canCall && !number.isEmpty ? Color.green : Color.secondary.opacity(0.35), in: .circle)
                }
                .buttonStyle(.plain)
                .disabled(!calls.canCall || number.isEmpty)
                .accessibilityLabel("Call")
                .keyboardShortcut(.return, modifiers: [])
                .help(calls.canCall ? "Call" : "Calling needs a headset connected to both devices")
                Button { if !number.isEmpty { number.removeLast() } } label: {
                    Image(systemName: "delete.left").font(.system(size: 20)).frame(width: 64, height: 64)
                }
                .buttonStyle(.plain)
                .foregroundStyle(.secondary)
                .opacity(number.isEmpty ? 0 : 1)
                .accessibilityLabel("Delete")
                .accessibilityHidden(number.isEmpty)
                .keyboardShortcut(.delete, modifiers: [])
            }
            Spacer(minLength: 8)
        }
        .frame(maxWidth: .infinity)
        .contentShape(.rect)
        .focusable()
        .focusEffectDisabled()
        .focused($focused)
        .onKeyPress(phases: .down) { press in
            let typed = press.characters.filter { $0.isNumber || "+*#".contains($0) }
            guard !typed.isEmpty, press.modifiers.isDisjoint(with: [.command, .control, .option]) else { return .ignored }
            number.append(typed)
            return .handled
        }
        .onPasteCommand(of: [.plainText]) { _ in
            let text = NSPasteboard.general.string(forType: .string) ?? ""
            number.append(text.filter { $0.isNumber || "+*#".contains($0) })
        }
        .onTapGesture { focused = true }
        .navigationTitle("Keypad")
        .onAppear { focused = true }
    }

    /// Contacts whose number contains what's typed, or whose name matches it on the keypad's letters.
    private var suggestions: [(CallCenter.Contact, String)] {
        let digits = number.filter(\.isNumber)
        guard digits.count >= 2 else { return [] }
        var out: [(CallCenter.Contact, String)] = []
        for c in model.calls.contacts {
            if let p = c.phones.first(where: { $0.number.filter(\.isNumber).contains(digits) }) { out.append((c, p.number)); continue }
            if Self.t9(c.name).contains(digits), let p = c.phones.first { out.append((c, p.number)) }
            if out.count > 20 { break }
        }
        return out
    }

    private static func t9(_ s: String) -> String {
        let map: [Character: Character] = ["a": "2", "b": "2", "c": "2", "d": "3", "e": "3", "f": "3", "g": "4", "h": "4", "i": "4",
            "j": "5", "k": "5", "l": "5", "m": "6", "n": "6", "o": "6", "p": "7", "q": "7", "r": "7", "s": "7",
            "t": "8", "u": "8", "v": "8", "w": "9", "x": "9", "y": "9", "z": "9"]
        return String(s.lowercased().compactMap { map[$0] })
    }
}

private struct KeyButton: View {
    let digit: String
    let letters: String
    let action: () -> Void
    let longPress: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(spacing: 0) {
                Text(digit).font(.system(size: 26, weight: .regular))
                Text(letters.isEmpty ? " " : letters).font(.system(size: 9, weight: .semibold)).tracking(1.5).foregroundStyle(.secondary)
            }
            .frame(width: 64, height: 64)
            .contentShape(.circle)
        }
        .buttonStyle(.glass)
        .buttonBorderShape(.circle)
        .accessibilityLabel(digit == "*" ? "Star" : digit == "#" ? "Pound" : digit)
        .simultaneousGesture(LongPressGesture(minimumDuration: 0.5).onEnded { _ in longPress() })
    }
}

// MARK: In call

struct InCallBar: View {
    @Environment(AppModel.self) private var model
    let call: CallCenter.Call
    var compact = false

    var body: some View {
        let calls = model.calls
        let contact = calls.contact(for: call.number)
        let name = !call.name.isEmpty ? call.name : contact?.name ?? call.number
        HStack(spacing: 12) {
            Avatar(name: name, image: calls.photo(contact?.id), size: compact ? 32 : 40)
            VStack(alignment: .leading, spacing: 2) {
                Text(name).font(compact ? .callout.weight(.semibold) : .headline).lineLimit(1)
                Group {
                    if let since = call.since {
                        Text(since, style: .timer).monospacedDigit()
                    } else {
                        Text(call.ringing ? "Incoming call" : "Calling…")
                    }
                }
                .font(.caption).foregroundStyle(.secondary)
            }
            Spacer(minLength: 8)
            if call.ringing {
                Button { calls.answer() } label: { Image(systemName: "phone.fill") }
                    .buttonStyle(CallButtonStyle(color: .green, size: compact ? 30 : 38))
                    .accessibilityLabel("Answer")
                    .help("Answer")
            }
            Button { calls.end() } label: { Image(systemName: "phone.down.fill") }
                .buttonStyle(CallButtonStyle(color: .red, size: compact ? 30 : 38))
                .accessibilityLabel(call.ringing ? "Decline" : "End Call")
                .help(call.ringing ? "Decline" : "End Call")
        }
        .padding(compact ? 10 : 12)
        .glassEffect(.regular, in: .rect(cornerRadius: compact ? 16 : 20, style: .continuous))
    }
}

struct CallButtonStyle: ButtonStyle {
    let color: Color
    let size: CGFloat
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: size * 0.42, weight: .semibold))
            .foregroundStyle(.white)
            .frame(width: size, height: size)
            .background(color.opacity(configuration.isPressed ? 0.7 : 1), in: .circle)
    }
}

// MARK: Shared bits

struct Avatar: View {
    let name: String
    let image: NSImage?
    let size: CGFloat

    var body: some View {
        Group {
            if let image {
                Image(nsImage: image).resizable().scaledToFill()
            } else {
                Text(initials).font(.system(size: size * 0.38, weight: .semibold)).foregroundStyle(.white)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .background(LinearGradient(colors: [tint.opacity(0.75), tint], startPoint: .top, endPoint: .bottom))
            }
        }
        .frame(width: size, height: size)
        .clipShape(.circle)
        // The name is always next to it.
        .accessibilityHidden(true)
    }

    private var initials: String {
        let words = name.split(separator: " ").filter { $0.first?.isLetter == true }
        let s = words.prefix(2).compactMap { $0.first.map(String.init) }.joined()
        return s.isEmpty ? "" : s.uppercased()
    }

    private var tint: Color {
        let palette: [Color] = [.blue, .purple, .pink, .orange, .teal, .indigo, .green, .brown]
        guard !initials.isEmpty else { return .gray }
        return palette[abs(name.unicodeScalars.reduce(0) { $0 &+ Int($1.value) }) % palette.count]
    }
}

struct EmptyPane: View {
    let loading: Bool
    let symbol: String
    let title: String
    let message: String

    var body: some View {
        if loading {
            ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
        } else {
            ContentUnavailableView(title, systemImage: symbol, description: Text(message))
        }
    }
}
