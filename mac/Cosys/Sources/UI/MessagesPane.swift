import AppKit
import SwiftUI

/// The Messages tab of the Phone window: SMS conversations, a conversation, and new messages.
struct MessagesPane: View {
    @Environment(AppModel.self) private var model
    @State private var filter = ""

    var body: some View {
        let msgs = model.messages
        let calls = model.calls
        let q = filter.trimmingCharacters(in: .whitespaces)
        let items = msgs.threads.filter { t in
            q.isEmpty || t.snippet.localizedCaseInsensitiveContains(q) || t.address.contains(q)
                || (calls.contact(for: t.address)?.name.localizedCaseInsensitiveContains(q) ?? false)
        }
        HSplitView {
            Group {
                if msgs.threads.isEmpty {
                    EmptyPane(loading: msgs.loadingThreads, symbol: "message", title: "No Messages", message: emptyMessage)
                } else {
                    List(selection: Binding(get: { msgs.selected }, set: { msgs.select($0) })) {
                        ForEach(items) { ThreadRow(thread: $0).tag($0.id) }
                    }
                }
            }
            .frame(minWidth: 220, idealWidth: 290, maxWidth: 420, maxHeight: .infinity)
            Group {
                if let to = msgs.composingTo {
                    NewMessageView(initial: to)
                } else if let id = msgs.selected, let t = msgs.threads.first(where: { $0.id == id }) {
                    ConversationView(threadID: id, address: t.address).id(id)
                } else {
                    ContentUnavailableView("No Conversation Selected", systemImage: "bubble.left.and.bubble.right",
                                           description: Text("Choose a conversation, or start a new message."))
                }
            }
            .frame(minWidth: 300, maxWidth: .infinity, maxHeight: .infinity)
            .layoutPriority(1)
        }
        // A phone number in a text goes to the keypad, so a click never calls by itself.
        .environment(\.openURL, OpenURLAction { url in
            guard url.scheme == "tel" else { return .systemAction }
            calls.keypadNumber = String(url.absoluteString.dropFirst(4))
            calls.tab = .keypad
            return .handled
        })
        .phoneSearch($filter, prompt: "Search messages")
        .toolbar {
            ToolbarItem {
                Button { msgs.compose() } label: { Label("New Message", systemImage: "square.and.pencil") }
                    .disabled(!model.isConnected)
                    .help("New Message")
            }
        }
        .navigationTitle("Messages")
        .onAppear { msgs.loadThreads() }
    }

    /// A sender name like "NCB" (not a phone number), for avatars.
    static func sender(_ a: String) -> String? { a.contains(where: \.isLetter) ? a : nil }

    /// Named senders (banks, carriers: "NCB", "Libyana") are one-way: nothing can be texted to a name.
    static func canReply(_ a: String) -> Bool { a.contains(where: \.isNumber) && !a.contains(where: \.isLetter) }

    private var emptyMessage: String {
        if !model.isConnected { return "Connect your phone to see its texts." }
        if model.messages.allowed == false { return "Allow Messages on your Mac in Cosys on your phone." }
        return "Your phone's SMS conversations show here."
    }
}


private struct ThreadRow: View {
    @Environment(AppModel.self) private var model
    let thread: MessageCenter.Thread

    var body: some View {
        let contact = model.calls.contact(for: thread.address)
        HStack(alignment: .top, spacing: 10) {
            Avatar(name: contact?.name ?? (MessagesPane.sender(thread.address) ?? ""), image: model.calls.photo(contact?.hasPhoto == true ? contact?.id : nil), size: 36)
            VStack(alignment: .leading, spacing: 2) {
                HStack(alignment: .firstTextBaseline) {
                    Text(contact?.name ?? thread.address).font(.body.weight(thread.unread > 0 ? .bold : .semibold)).lineLimit(1)
                    Spacer(minLength: 4)
                    Text(Self.short(thread.date)).font(.caption).foregroundStyle(.secondary)
                }
                Text((thread.fromMe ? "You: " : "") + thread.snippet)
                    .font(.callout).foregroundStyle(thread.unread > 0 ? .primary : .secondary)
                    .lineLimit(2)
            }
            if thread.unread > 0 { Circle().fill(Color.accentColor).frame(width: 8, height: 8).padding(.top, 6).accessibilityLabel("\(thread.unread) unread") }
        }
        .padding(.vertical, 4)
        .accessibilityElement(children: .combine)
    }

    static func short(_ d: Date) -> String {
        let cal = Calendar.current
        if cal.isDateInToday(d) { return d.formatted(date: .omitted, time: .shortened) }
        if cal.isDateInYesterday(d) { return "Yesterday" }
        if let days = cal.dateComponents([.day], from: d, to: .now).day, days < 7 { return d.formatted(.dateTime.weekday(.wide)) }
        return d.formatted(date: .numeric, time: .omitted)
    }
}

// MARK: Conversation

private struct ConversationView: View {
    @Environment(AppModel.self) private var model
    let threadID: Int64
    let address: String

    var body: some View {
        let msgs = model.messages
        let items = msgs.conversation(threadID)
        VStack(spacing: 0) {
            ConversationHeader(address: address)
            Divider()
            // Made only once there are messages: a lazy stack anchored to the bottom that starts empty stays blank
            // when they all arrive at once.
            if items.isEmpty {
                Group {
                    if model.isConnected { ProgressView() } else { Text("Connect your phone to see this conversation.").foregroundStyle(.secondary) }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                ScrollView {
                    LazyVStack(spacing: 3) {
                        if msgs.hasOlder[threadID] == true {
                            Button("Load Earlier Messages") { msgs.loadThread(threadID, older: true) }
                                .buttonStyle(.link).padding(.vertical, 8)
                        }
                        ForEach(Array(items.enumerated()), id: \.element.id) { i, m in
                            if i == 0 || m.date.timeIntervalSince(items[i - 1].date) > 30 * 60 {
                                Text(Self.stamp(m.date)).font(.caption2.weight(.medium)).foregroundStyle(.secondary).padding(.top, 10).padding(.bottom, 2)
                            }
                            Bubble(message: m, showStatus: m.outgoing && (i == items.count - 1 || m.status == "failed" || m.status == "sending"))
                        }
                    }
                    .padding(.horizontal, 14).padding(.vertical, 10)
                }
                .defaultScrollAnchor(.bottom)
            }
            if MessagesPane.canReply(address) {
                Composer(address: address, thread: threadID)
            } else {
                Label("\(address) doesn't accept replies", systemImage: "arrowshape.turn.up.left.slash")
                    .font(.callout).foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 14)
                    .background(.fill.quinary)
            }
        }
    }

    static func stamp(_ d: Date) -> String {
        let cal = Calendar.current
        let time = d.formatted(date: .omitted, time: .shortened)
        if cal.isDateInToday(d) { return "Today " + time }
        if cal.isDateInYesterday(d) { return "Yesterday " + time }
        return d.formatted(.dateTime.weekday(.abbreviated).day().month(.abbreviated)) + ", " + time
    }
}

private struct ConversationHeader: View {
    @Environment(AppModel.self) private var model
    let address: String

    var body: some View {
        let calls = model.calls
        let contact = calls.contact(for: address)
        HStack(spacing: 10) {
            Avatar(name: contact?.name ?? (MessagesPane.sender(address) ?? ""), image: calls.photo(contact?.hasPhoto == true ? contact?.id : nil), size: 30)
            VStack(alignment: .leading, spacing: 0) {
                Text(contact?.name ?? address).font(.headline).lineLimit(1)
                if contact != nil { Text(address).font(.caption).foregroundStyle(.secondary) }
            }
            Spacer()
            if MessagesPane.canReply(address) {
                Button { calls.dial(address) } label: { Image(systemName: "phone.fill") }
                    .buttonStyle(.borderless)
                    .disabled(!calls.canCall)
                    .accessibilityLabel("Call \(contact?.name ?? address)")
                    .help(calls.canCall ? "Call" : "Calling needs a headset connected to both devices")
            }
        }
        .padding(.horizontal, 14).padding(.vertical, 10)
    }
}

private struct Bubble: View {
    @Environment(AppModel.self) private var model
    let message: MessageCenter.Message
    let showStatus: Bool

    var body: some View {
        let out = message.outgoing
        VStack(alignment: out ? .trailing : .leading, spacing: 2) {
            HStack {
                if out { Spacer(minLength: 80) }
                Text(LinkedText.make(message.body))
                    .textSelection(.enabled)
                    .tint(out ? .white : .accentColor)
                    .padding(.horizontal, 12).padding(.vertical, 7)
                    .foregroundStyle(out ? Color.white : .primary)
                    .background(out ? (message.status == "failed" ? Color.red.opacity(0.75) : Color.accentColor) : Color(nsColor: .quaternaryLabelColor),
                                in: .rect(cornerRadius: 17, style: .continuous))
                    .opacity(message.status == "sending" ? 0.6 : 1)
                    .help(message.date.formatted(date: .abbreviated, time: .shortened) + (message.slot.map { " · SIM \($0 + 1)" } ?? ""))
                    .contextMenu {
                        Button("Copy") { NSPasteboard.general.clearContents(); NSPasteboard.general.setString(message.body, forType: .string) }
                    }
                if !out { Spacer(minLength: 80) }
            }
            if showStatus {
                HStack(spacing: 6) {
                    switch message.status {
                    case "sending", "pending": Text("Sending…")
                    case "failed":
                        Text(message.why.isEmpty ? "Not Sent" : "Not Sent · \(message.why)").foregroundStyle(.red)
                        if message.id.hasPrefix("m") {
                            Button("Remove") { model.messages.discard(message.id) }.buttonStyle(.link)
                        }
                    default: Text("Sent")
                    }
                }
                .font(.caption2).foregroundStyle(.secondary).padding(.trailing, 4)
            }
        }
    }
}

private struct Composer: View {
    @Environment(AppModel.self) private var model
    let address: String
    let thread: Int64?
    @FocusState private var focused: Bool

    var body: some View {
        let msgs = model.messages
        let draft = Binding(get: { msgs.drafts[address] ?? "" }, set: { msgs.drafts[address] = $0 })
        let empty = draft.wrappedValue.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        HStack(alignment: .bottom, spacing: 8) {
            TextField(placeholder, text: draft, axis: .vertical)
                .textFieldStyle(.plain)
                .lineLimit(1...6)
                .focused($focused)
                .onSubmit { send() }
                .padding(.horizontal, 12).padding(.vertical, 8)
                .background(.fill.tertiary, in: .rect(cornerRadius: 18, style: .continuous))
            Button(action: send) {
                Image(systemName: "arrow.up.circle.fill").font(.system(size: 26)).symbolRenderingMode(.hierarchical)
            }
            .buttonStyle(.plain)
            .foregroundStyle(empty || !model.isConnected ? Color.secondary : Color.accentColor)
            .disabled(empty || !model.isConnected)
            .accessibilityLabel("Send")
            .help("Send")
        }
        .padding(10)
        .onAppear { focused = true }
    }

    private var placeholder: String {
        let calls = model.calls
        guard (model.phone?.sims.count ?? 0) > 1, let s = calls.simChoice else { return "Text Message" }
        return "Text Message · SIM \(s.slot + 1)"
    }

    private func send() {
        let msgs = model.messages
        let text = msgs.drafts[address] ?? ""
        guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, model.isConnected else { return }
        msgs.sendText(text, to: address, thread: thread, sim: model.calls.simChoice)
        msgs.drafts[address] = ""
    }
}

// MARK: New message

private struct NewMessageView: View {
    @Environment(AppModel.self) private var model
    let initial: String
    @State private var query = ""
    @FocusState private var focused: Bool

    var body: some View {
        let msgs = model.messages
        let to = msgs.composingTo ?? ""
        VStack(spacing: 0) {
            HStack(spacing: 8) {
                Text("To:").foregroundStyle(.secondary)
                if !to.isEmpty {
                    let name = model.calls.contact(for: to)?.name
                    HStack(spacing: 4) {
                        Text(name ?? to)
                        Button { msgs.composingTo = "" } label: { Image(systemName: "xmark.circle.fill") }.buttonStyle(.plain).foregroundStyle(.secondary).accessibilityLabel("Remove \(name ?? to)")
                    }
                    .padding(.horizontal, 8).padding(.vertical, 3)
                    .background(Color.accentColor.opacity(0.2), in: .capsule)
                    Spacer()
                } else {
                    TextField("Name or number", text: $query)
                        .textFieldStyle(.plain)
                        .focused($focused)
                        .onSubmit { if let first = suggestions.first { pick(first.1) } else if query.contains(where: \.isNumber) { pick(query) } }
                }
            }
            .padding(.horizontal, 14).padding(.vertical, 12)
            Divider()
            if to.isEmpty {
                List(suggestions, id: \.1) { c, number in
                    Button { pick(number) } label: {
                        HStack(spacing: 10) {
                            Avatar(name: c.name, image: model.calls.photo(c.hasPhoto ? c.id : nil), size: 28)
                            VStack(alignment: .leading, spacing: 0) {
                                Text(c.name)
                                Text(number).font(.caption).foregroundStyle(.secondary)
                            }
                            Spacer()
                        }
                        .contentShape(.rect)
                    }
                    .buttonStyle(.plain)
                }
                .overlay {
                    if suggestions.isEmpty {
                        Text(query.contains(where: \.isNumber) ? "Press Return to text \(query)" : "Type a name or number")
                            .foregroundStyle(.secondary)
                    }
                }
            } else {
                ScrollView {
                    LazyVStack(spacing: 3) {
                        ForEach(msgs.conversation(0)) { Bubble(message: $0, showStatus: true) }
                    }
                    .padding(14)
                }
                .defaultScrollAnchor(.bottom)
                if MessagesPane.canReply(to) {
                    Composer(address: to, thread: nil)
                } else {
                    Text("\(to) isn't a phone number, so it can't be texted.").foregroundStyle(.secondary).padding(14)
                }
            }
        }
        .onAppear { query = initial; focused = true; if !initial.isEmpty { pick(initial) } }
    }

    private var suggestions: [(CallCenter.Contact, String)] {
        let q = query.trimmingCharacters(in: .whitespaces)
        guard !q.isEmpty else { return [] }
        let digits = q.filter(\.isNumber)
        var out: [(CallCenter.Contact, String)] = []
        for c in model.calls.contacts {
            if c.name.localizedCaseInsensitiveContains(q) { c.phones.forEach { out.append((c, $0.number)) } }
            else if !digits.isEmpty, let p = c.phones.first(where: { $0.number.filter(\.isNumber).contains(digits) }) { out.append((c, p.number)) }
            if out.count >= 30 { break }
        }
        return out
    }

    private func pick(_ number: String) {
        model.messages.open(address: number)
    }
}
