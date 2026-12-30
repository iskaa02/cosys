import SwiftUI

/// The menu bar panel.
struct MenuView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var dropTargeted = false

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            if model.pairing != .none {
                PairingPanel()
            } else if model.pairedPhone == nil {
                WelcomePanel()
            } else {
                PhoneHeader()
                HotspotCard()
                if model.isConnected, let media = model.phoneMedia { MediaCard(media: media) }
                if model.isConnected { CallsCard() }
                ActionRow()
                if !model.transfers.items.isEmpty { TransferList() }
                if !model.recent.isEmpty { RecentList() }
            }
            FooterBar()
        }
        .padding(16)
        .frame(width: 344)
        .background(WindowReader { AppPresence.menuPanels.add($0) })
        .dropDestination(for: URL.self) { urls, _ in
            guard model.pairedPhone != nil, model.pairing == .none else { return false }
            model.sendFiles(urls.filter(\.isFileURL))
            return true
        } isTargeted: { dropTargeted = $0 }
        .overlay {
            if dropTargeted {
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .strokeBorder(Color.accentColor, style: StrokeStyle(lineWidth: 2, dash: [6, 4]))
                    .overlay(Label("Send to \((model.pairedPhone?.name ?? "phone").ltrIsolated)", systemImage: "arrow.up.doc").font(.headline)
                        .padding(10).glassEffect(.regular, in: .capsule))
                    .padding(6)
                    .allowsHitTesting(false)
            }
        }
        .overlay(alignment: .bottom) {
            if let f = model.flash {
                Text(f)
                    .font(.callout.weight(.medium))
                    .padding(.horizontal, 14).padding(.vertical, 8)
                    .glassEffect(.regular, in: .capsule)
                    .padding(.bottom, 52)
                    .transition(reduceMotion ? .opacity : .move(edge: .bottom).combined(with: .opacity))
            }
        }
        .animation(reduceMotion ? .default : .spring(duration: 0.35), value: model.flash)
        .animation(reduceMotion ? .default : .spring(duration: 0.4), value: model.pairing)
        .task(id: model.flash) {
            guard model.flash != nil else { return }
            try? await Task.sleep(for: .seconds(2))
            model.flash = nil
        }
    }
}

// MARK: Header

private struct PhoneHeader: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        HStack(spacing: 12) {
            DeviceGlyph(connected: model.isConnected)
            VStack(alignment: .leading, spacing: 2) {
                Text((model.pairedPhone?.name ?? "Phone").ltrIsolated).font(.headline)
                HStack(spacing: 6) {
                    Circle().fill(model.isConnected ? Color.green : Color.secondary.opacity(0.5)).frame(width: 7, height: 7)
                    Text(statusLine).font(.subheadline).foregroundStyle(.secondary)
                }
                if model.isConnected, !model.statusIcons.isEmpty {
                    HStack(spacing: 4) {
                        ForEach(model.statusIcons, id: \.pkg) { Image(nsImage: $0.image).resizable().frame(width: 12, height: 12) }
                        if model.moreNotifs > 0 { Circle().frame(width: 3.5, height: 3.5) }
                    }
                    .foregroundStyle(.secondary)
                    .padding(.top, 1)
                }
                if !model.isConnected, let hint = model.searchHint {
                    Text(hint).font(.caption).foregroundStyle(.orange).fixedSize(horizontal: false, vertical: true)
                }
            }
            Spacer(minLength: 8)
            if model.isConnected, let p = model.phone {
                HStack(spacing: 12) {
                    if p.net != "wifi", let t = p.dataSim?.type, !t.isEmpty {
                        Text(t).font(.system(size: 10, weight: .heavy, design: .rounded))
                            .padding(.horizontal, 4).padding(.vertical, 1.5)
                            .background(.quaternary, in: .rect(cornerRadius: 4, style: .continuous))
                            .padding(.trailing, -8)
                    }
                    Image(systemName: p.net == "wifi" ? "wifi" : "cellularbars", variableValue: p.signal < 0 ? nil : Double(p.signal) / 4)
                        .accessibilityLabel(p.net == "wifi" ? "Wi-Fi" : "Mobile signal")
                        .accessibilityValue(p.signal < 0 ? "" : "\(p.signal) of 4 bars")
                        .help(p.net == "wifi" ? "Wi-Fi" : (p.carrier.isEmpty ? "Mobile" : p.carrier))
                    HStack(spacing: 4) {
                        Image(systemName: snapshot(p).batterySymbol)
                            .symbolRenderingMode(.hierarchical)
                            .foregroundStyle((0..<20).contains(p.battery) && !p.charging ? Color.red : Color.primary)
                        Text(p.battery >= 0 ? "\(p.battery)%" : "–").monospacedDigit()
                    }
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(p.charging ? "Battery, charging" : "Battery")
                    .accessibilityValue(p.battery >= 0 ? "\(p.battery)%" : "Unknown")
                }
                .font(.callout)
                .foregroundStyle(.secondary)
            }
        }
    }

    private var statusLine: String {
        switch model.link {
        case .connected(let t): return "Connected over \(t)"
        case .searching:
            if let seen = model.lastSeen { return "Last seen \(seen.formatted(.relative(presentation: .named)))" }
            return "Looking for your phone…"
        case .unpaired: return "Not paired"
        }
    }

    private func snapshot(_ p: PhoneStatus) -> PhoneSnapshot {
        PhoneSnapshot(paired: true, connected: true, name: p.name, model: p.model, battery: p.battery, charging: p.charging, net: p.net,
                      signal: p.signal, carrier: p.carrier, hotspot: p.hotspot, transport: nil, macOnHotspot: false, updated: .now)
    }
}

struct DeviceGlyph: View {
    var connected: Bool
    var body: some View {
        ZStack {
            Circle().fill(connected ? AnyShapeStyle(Color.accentColor.gradient) : AnyShapeStyle(Color.secondary.opacity(0.18)))
            Image(systemName: "smartphone")
                .font(.system(size: 17, weight: .semibold))
                .foregroundStyle(connected ? Color.white : Color.secondary)
        }
        .frame(width: 38, height: 38)
        .animation(.smooth, value: connected)
    }
}

// MARK: Hotspot

private struct HotspotCard: View {
    @Environment(AppModel.self) private var model

    private var phoneOn: Bool { model.phone?.hotspot == "on" }
    private var busy: Bool { model.hotspotFlow == .enabling || model.hotspotFlow == .joining }
    private var macJoined: Bool { model.hotspotFlow == .joined && phoneOn }

    var body: some View {
        HStack(spacing: 12) {
            ZStack {
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .fill(phoneOn ? AnyShapeStyle(Color.green.gradient) : AnyShapeStyle(Color.secondary.opacity(0.16)))
                Image(systemName: "personalhotspot")
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(phoneOn ? Color.white : Color.primary)
                    .symbolEffect(.variableColor.iterative, isActive: busy)
            }
            .frame(width: 34, height: 34)
            VStack(alignment: .leading, spacing: 2) {
                Text("Personal Hotspot").font(.body.weight(.medium))
                Text(subtitle)
                    .font(.caption)
                    .foregroundStyle(isFailure ? AnyShapeStyle(Color.red) : AnyShapeStyle(.secondary))
                    .lineLimit(2)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 8)
            control
        }
        .padding(12)
        .background(.fill.quaternary, in: .rect(cornerRadius: 16, style: .continuous))
        .animation(.smooth, value: model.hotspotFlow)
        .animation(.smooth, value: phoneOn)
    }

    private var isFailure: Bool { if case .failed = model.hotspotFlow { true } else { false } }

    private var subtitle: String {
        switch model.hotspotFlow {
        case .enabling: return "Turning on your phone's hotspot…"
        case .joining: return "Joining \(model.hotspotCreds?.ssid ?? "the hotspot")…"
        case .failed(let m): return m
        case .joined where phoneOn:
            if let b = model.hotspotBytes { return "Online through your phone · \(Transfers.size(Int64(b))) used" }
            return "This Mac is online through your phone"
        default:
            if !model.isConnected { return "Available when your phone is connected" }
            if let b = model.hotspotBytes { return "Online through your phone · \(Transfers.size(Int64(b))) used" }
            return phoneOn ? "On. Click Connect to join it." : "Turn it on and join in one click"
        }
    }

    @ViewBuilder private var control: some View {
        if busy {
            ProgressView().controlSize(.small).frame(width: 60)
        } else if macJoined || (phoneOn && model.hotspotFlow != .idle && !isFailure) {
            Button("Turn Off") { model.turnOffHotspot() }
                .buttonStyle(.glass)
        } else {
            Button("Connect") { Task { model.resetHotspotFlow(); await model.connectViaPhone() } }
                .buttonStyle(.glassProminent)
                .disabled(!model.isConnected)
        }
    }
}

// MARK: Media

private struct MediaCard: View {
    @Environment(AppModel.self) private var model
    let media: PhoneMedia

    var body: some View {
        HStack(spacing: 12) {
            Group {
                if let art = media.art { Image(nsImage: art).resizable().scaledToFill() }
                else { Image(systemName: "music.note").font(.system(size: 16, weight: .semibold)).foregroundStyle(.secondary) }
            }
            .frame(width: 40, height: 40)
            .background(.fill.tertiary)
            .clipShape(.rect(cornerRadius: 8, style: .continuous))
            VStack(alignment: .leading, spacing: 2) {
                Text(media.title).font(.callout.weight(.semibold)).lineLimit(1)
                Text([media.artist, media.app].filter { !$0.isEmpty }.joined(separator: " · ")).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                if media.duration > 0 {
                    TimelineView(.periodic(from: .now, by: 1)) { ctx in
                        ProgressView(value: media.position(at: ctx.date), total: media.duration).controlSize(.mini).padding(.top, 3)
                    }
                }
            }
            Spacer(minLength: 4)
            HStack(spacing: 2) {
                Button { model.phoneMediaCommand("prev") } label: { Image(systemName: "backward.fill") }.accessibilityLabel("Previous").help("Previous")
                Button { model.phoneMediaCommand("toggle") } label: {
                    Image(systemName: media.playing ? "pause.fill" : "play.fill").font(.system(size: 17)).frame(width: 22)
                        .contentTransition(.symbolEffect(.replace))
                }
                .accessibilityLabel(media.playing ? "Pause" : "Play").help(media.playing ? "Pause" : "Play")
                Button { model.phoneMediaCommand("next") } label: { Image(systemName: "forward.fill") }.accessibilityLabel("Next").help("Next")
            }
            .buttonStyle(.borderless)
            .font(.system(size: 13))
        }
        .padding(10)
        .background(.fill.quaternary, in: .rect(cornerRadius: 16, style: .continuous))
        .help("Playing on your phone")
    }
}

// MARK: Calls

private struct CallsCard: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        let calls = model.calls
        if let c = calls.call {
            InCallBar(call: c, compact: true)
        } else {
            Button { PhoneWindow.show() } label: {
                HStack(spacing: 12) {
                    Image(systemName: calls.shared != nil ? "phone.fill" : "phone")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(calls.shared != nil ? Color.green : .secondary)
                        .frame(width: 40, height: 40)
                        .background(.fill.tertiary, in: .rect(cornerRadius: 12, style: .continuous))
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Phone").font(.callout.weight(.semibold))
                        Text(subtitle).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                    }
                    Spacer()
                    Image(systemName: "chevron.right").font(.caption.weight(.semibold)).foregroundStyle(.tertiary)
                }
                .padding(10)
                .contentShape(.rect)
            }
            .buttonStyle(.plain)
            .background(.fill.quaternary, in: .rect(cornerRadius: 16, style: .continuous))
        }
    }

    private var subtitle: String {
        let calls = model.calls
        if calls.allowed == false { return "Allow calls in Cosys on your phone" }
        if let h = calls.shared { return "Recents, contacts, keypad · \(h.name)" }
        if let p = calls.phoneHeadsets.first { return "Connect \(p.name) to this Mac to call" }
        return "Recents and contacts · calling needs a shared headset"
    }
}

// MARK: Actions

private struct ActionRow: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        GlassEffectContainer(spacing: 8) {
            HStack(spacing: 8) {
                ActionButton(symbol: "doc.on.clipboard", title: "Clipboard") { model.sendClipboard() }
                ActionButton(symbol: "arrow.up.doc", title: "Send File") { model.chooseFilesToSend() }
                ActionButton(symbol: model.ringing ? "speaker.wave.3.fill" : "speaker.wave.2", title: model.ringing ? "Stop Ringing" : "Find Phone", active: model.ringing) {
                    model.toggleRing()
                }
                ActionButton(symbol: model.mirrorNotifications ? "bell.badge" : "bell.slash", title: model.mirrorNotifications ? "Mirroring" : "Muted", active: !model.mirrorNotifications) {
                    model.mirrorNotifications.toggle()
                }
            }
        }
        .disabled(!model.isConnected)
    }
}

private struct ActionButton: View {
    let symbol: String
    let title: String
    var active = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(spacing: 6) {
                Image(systemName: symbol)
                    .font(.system(size: 17, weight: .medium))
                    .frame(height: 22)
                    .contentTransition(.symbolEffect(.replace))
                Text(title).font(.caption).lineLimit(1)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 8)
        }
        .buttonStyle(.glass)
        .buttonBorderShape(.roundedRectangle(radius: 14))
        .tint(active ? Color.orange : nil)
    }
}

// MARK: Files

private struct TransferList: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("Files").font(.subheadline.weight(.semibold)).foregroundStyle(.secondary).padding(.horizontal, 4)
            ForEach(model.transfers.items) { TransferRow(item: $0) }
        }
        .animation(.smooth, value: model.transfers.items)
    }
}

private struct TransferRow: View {
    @Environment(AppModel.self) private var model
    let item: Transfers.Item

    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: item.outgoing ? "arrow.up.circle.fill" : "arrow.down.circle.fill")
                .font(.system(size: 20)).foregroundStyle(Color.accentColor)
                .accessibilityLabel(item.outgoing ? "Sending" : "Receiving")
            VStack(alignment: .leading, spacing: 3) {
                Text(item.title).font(.callout.weight(.medium)).lineLimit(1).truncationMode(.middle)
                if showsBar { ProgressView(value: Double(item.done), total: Double(max(item.total, 1))).controlSize(.small) }
                Text(status).font(.caption).foregroundStyle(.secondary).lineLimit(2).fixedSize(horizontal: false, vertical: true)
                if item.phase == .waitingWiFi, model.hotspotFlow != .enabling, model.hotspotFlow != .joining {
                    Button("Use Hotspot") { Task { model.resetHotspotFlow(); await model.connectViaPhone() } }
                        .buttonStyle(.glass).controlSize(.small).padding(.top, 2)
                }
            }
            Spacer(minLength: 4)
            Button { model.transfers.cancel(item.id) } label: { Image(systemName: "xmark.circle.fill") }
                .buttonStyle(.borderless).foregroundStyle(.secondary).accessibilityLabel("Cancel \(item.title)").help("Cancel")
        }
        .padding(10)
        .background(.fill.quaternary, in: .rect(cornerRadius: 14, style: .continuous))
    }

    private var showsBar: Bool { item.phase == .active || item.phase == .paused || item.done > 0 }

    private var status: String {
        let progress = "\(Transfers.size(item.done)) of \(Transfers.size(item.total))"
        switch item.phase {
        case .preparing: return "Preparing…"
        case .waitingPhone: return "Waiting for your phone to connect"
        case .waitingWiFi: return "Too big for Bluetooth (\(Transfers.size(item.total))). Sends when your Mac and phone are on the same Wi-Fi or hotspot."
        case .offered: return "Starting…"
        case .active: return progress + (model.transport.map { " · \($0)" } ?? "")
        case .paused: return progress + " · Paused"
        }
    }
}

// MARK: Notifications

private struct RecentList: View {
    @Environment(AppModel.self) private var model
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Text("Notifications").font(.subheadline.weight(.semibold)).foregroundStyle(.secondary)
                Spacer()
                Button("Clear All") { withAnimation { model.clearRecent() } }
                    .buttonStyle(.borderless)
                    .font(.caption)
            }
            .padding(.horizontal, 4)
            ForEach(model.recent.prefix(4)) { note in
                NoteRow(note: note).transition(reduceMotion ? .opacity : .opacity.combined(with: .move(edge: .top)))
            }
        }
        .animation(.smooth, value: model.recent)
    }
}

private struct NoteRow: View {
    @Environment(AppModel.self) private var model
    let note: MirroredNote
    @State private var hover = false

    var body: some View {
        HStack(alignment: .top, spacing: 10) {
            Group {
                if let img = model.notifier.icons[note.pkg] {
                    Image(nsImage: img).resizable()
                } else {
                    Image(systemName: "app.badge").resizable().scaledToFit().padding(3).foregroundStyle(.secondary)
                }
            }
            .frame(width: 24, height: 24)
            .clipShape(.rect(cornerRadius: 6, style: .continuous))
            VStack(alignment: .leading, spacing: 1) {
                HStack(alignment: .firstTextBaseline) {
                    Text(note.title.isEmpty ? note.app : note.title).font(.callout.weight(.semibold)).lineLimit(1)
                    Spacer(minLength: 4)
                    if hover {
                        Button { model.dismissOnPhone(note.key) } label: { Image(systemName: "xmark.circle.fill") }
                            .buttonStyle(.borderless).foregroundStyle(.secondary).help("Dismiss on phone too")
                    } else {
                        Text(note.when, format: .dateTime.hour().minute()).font(.caption).foregroundStyle(.tertiary)
                    }
                }
                Text(note.text).font(.callout).foregroundStyle(.secondary).lineLimit(2)
                if let code = note.code {
                    Button {
                        NSPasteboard.general.clearContents()
                        NSPasteboard.general.setString(code, forType: .string)
                        model.flash = "Copied \(code)"
                    } label: { Label("Copy \(code)", systemImage: "doc.on.doc").font(.caption.weight(.medium)) }
                    .buttonStyle(.glass).controlSize(.small).padding(.top, 4)
                }
            }
        }
        .padding(8)
        .background(hover ? AnyShapeStyle(.fill.quaternary) : AnyShapeStyle(.clear), in: .rect(cornerRadius: 12, style: .continuous))
        .onHover { hover = $0 }
        .accessibilityElement(children: .contain)
        // The dismiss button only shows under the pointer.
        .accessibilityAction(named: "Dismiss") { model.dismissOnPhone(note.key) }
        .contextMenu { Button("Dismiss") { model.dismissOnPhone(note.key) } }
    }
}

// MARK: Footer

private struct FooterBar: View {
    @Environment(\.openSettings) private var openSettings

    var body: some View {
        VStack(spacing: 10) {
            Divider()
            HStack {
                Button("Settings…") {
                    AppPresence.prepareForWindow()
                    openSettings()
                }
                Spacer()
                Button("Quit Cosys") { NSApp.terminate(nil) }
            }
            .buttonStyle(.borderless)
            .font(.callout)
            .foregroundStyle(.secondary)
        }
    }
}
