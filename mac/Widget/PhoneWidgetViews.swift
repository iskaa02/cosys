import AppIntents
import AppKit
import SwiftUI
import WidgetKit

struct PhoneEntry: TimelineEntry {
    let date: Date
    let snap: PhoneSnapshot?
}

/// A widget button: opens a cosys:// URL in the app without bringing anything to the front.
struct CosysURLIntent: AppIntent {
    static let title: LocalizedStringResource = "Cosys Action"
    static let isDiscoverable = false
    @Parameter(title: "URL") var url: String
    init() {}
    init(_ url: String) { self.url = url }
    func perform() async throws -> some IntentResult {
        if let u = URL(string: url) {
            let c = NSWorkspace.OpenConfiguration()
            c.activates = false
            _ = try? await NSWorkspace.shared.open(u, configuration: c)
        }
        return .result()
    }
}

struct PhoneWidgetView: View {
    var family: WidgetFamily = .systemSmall
    let entry: PhoneEntry

    var body: some View {
        if let s = entry.snap, s.paired {
            switch family {
            case .systemMedium: MediumPhone(s: s)
            default: SmallPhone(s: s)
            }
        } else {
            VStack(spacing: 6) {
                Image(systemName: "smartphone").font(.title2).foregroundStyle(.secondary)
                Text("No phone paired").font(.headline)
                Text("Open Cosys to pair").font(.caption).foregroundStyle(.secondary)
            }
            .widgetURL(URL(string: "cosys://pair"))
        }
    }
}

// MARK: Pieces

private extension PhoneSnapshot {
    var low: Bool { battery >= 0 && battery <= 20 && !charging }
}

/// The battery ring. While charging, a bolt badge sits in a gap at the top, like Apple's battery widget.
private struct BatteryRing: View {
    let s: PhoneSnapshot
    var size: CGFloat
    var line: CGFloat

    private var fraction: Double { s.battery < 0 ? 0 : Double(s.battery) / 100 }
    private var color: Color { !s.connected ? .secondary : s.low ? .red : .green }
    private var badge: CGFloat { (size * 0.24).rounded() }
    private var bolt: Bool { s.connected && s.charging }

    var body: some View {
        ZStack {
            ZStack {
                Circle().stroke(.quaternary, lineWidth: line)
                if fraction > 0 {
                    Circle()
                        .trim(from: 0, to: fraction)
                        .stroke(color.gradient, style: StrokeStyle(lineWidth: line, lineCap: .round))
                        .rotationEffect(.degrees(-90))
                        .widgetAccentable()
                }
                if bolt {
                    // Cuts the ring around the badge with an even margin, whatever the background is.
                    Circle().frame(width: badge + 6, height: badge + 6)
                        .offset(y: -(size - line) / 2)
                        .blendMode(.destinationOut)
                }
            }
            .compositingGroup()
            VStack(spacing: -1) {
                HStack(alignment: .firstTextBaseline, spacing: 1) {
                    Text(s.battery >= 0 ? "\(s.battery)" : "–")
                        .font(.system(size: size * 0.32, weight: .semibold, design: .rounded))
                        .monospacedDigit()
                    if s.battery >= 0 {
                        Text("%").font(.system(size: size * 0.15, weight: .semibold, design: .rounded)).foregroundStyle(.secondary)
                    }
                }
                .foregroundStyle(s.connected && s.low ? AnyShapeStyle(.red) : AnyShapeStyle(.primary))
                if s.connected && s.low && size >= 80 {
                    Text("Low").font(.system(size: 10, weight: .semibold)).foregroundStyle(.red)
                }
            }
            if bolt {
                Image(systemName: "bolt.fill")
                    .font(.system(size: badge * 0.55, weight: .bold))
                    .foregroundStyle(.black.opacity(0.75))
                    .frame(width: badge, height: badge)
                    .background(Circle().fill(.green.gradient))
                    .widgetAccentable()
                    .offset(y: -(size - line) / 2)
            }
        }
        .frame(width: size, height: size)
        .opacity(s.connected ? 1 : 0.5)
    }
}

/// Name with a link dot, and the phone's notification icons on the right, like its own status bar.
private struct StatusStrip: View {
    let s: PhoneSnapshot
    var maxIcons = 3
    var body: some View {
        HStack(spacing: 5) {
            Circle().fill(s.connected ? Color.green : Color.secondary.opacity(0.5)).frame(width: 6, height: 6)
            Text("\u{2066}" + s.name + "\u{2069}").font(.system(size: 12, weight: .semibold)).lineLimit(1)
            if s.connected, s.transport == "Bluetooth" {
                Image(systemName: "dot.radiowaves.left.and.right").font(.system(size: 8, weight: .semibold)).foregroundStyle(.tertiary)
            }
            Spacer(minLength: 4)
            if s.connected { NotifIcons(s: s, max: maxIcons) }
        }
    }
}

private struct NotifIcons: View {
    let s: PhoneSnapshot
    var max = 3
    var body: some View {
        let pkgs = Array((s.notifIcons ?? []).prefix(max))
        HStack(spacing: 4) {
            ForEach(pkgs, id: \.self) { pkg in
                if let img = NSImage(contentsOf: PhoneSnapshot.statusIconURL(pkg)) {
                    Image(nsImage: img).renderingMode(.template).resizable().interpolation(.high)
                        .frame(width: 12, height: 12)
                }
            }
            if (s.moreNotifs ?? 0) > 0 || (s.notifIcons?.count ?? 0) > max {
                Circle().frame(width: 3.5, height: 3.5)
            }
        }
        .foregroundStyle(.secondary)
    }
}

/// "5G", "LTE"… in a small rounded tag, the way phones show it next to the bars.
private struct NetBadge: View {
    let type: String
    var prominent = true
    var body: some View {
        Text(type)
            .font(.system(size: 9, weight: .heavy, design: .rounded))
            .padding(.horizontal, 4).padding(.vertical, 1.5)
            .background(RoundedRectangle(cornerRadius: 4, style: .continuous).fill((prominent ? Color.accentColor : Color.secondary).opacity(0.2)))
            .foregroundStyle(prominent ? Color.accentColor : Color.secondary)
            .widgetAccentable()
    }
}

/// One network line: Wi-Fi, or a SIM with its generation, name and bars right after the name.
/// The data SIM is the bright one.
private struct NetRow: View {
    enum Kind { case wifi(Int), sim(SimInfo) }
    let kind: Kind
    var body: some View {
        HStack(spacing: 6) {
            switch kind {
            case .wifi(let signal):
                Image(systemName: "wifi", variableValue: signal < 0 ? nil : Double(signal) / 4)
                    .frame(width: 30, alignment: .leading)
                Text("Wi-Fi").lineLimit(1)
            case .sim(let sim):
                Group {
                    if sim.type.isEmpty { Image(systemName: "simcard") } else { NetBadge(type: sim.type, prominent: sim.data) }
                }
                .frame(width: 30, alignment: .leading)
                Text(sim.label).lineLimit(1)
                Image(systemName: "cellularbars", variableValue: sim.bars).font(.system(size: 11))
            }
            Spacer(minLength: 0)
        }
        .foregroundStyle(isDim ? .secondary : .primary)
        .frame(height: 20)
    }
    private var isDim: Bool { if case .sim(let s) = kind { !s.data } else { false } }
}

private extension PhoneSnapshot {
    /// Wi-Fi first when the phone is on it, then each SIM, data SIM first.
    var netRows: [NetRow.Kind] {
        var rows: [NetRow.Kind] = net == "wifi" ? [.wifi(signal)] : []
        rows += simList.sorted { $0.data && !$1.data }.map { .sim($0) }
        return rows
    }

    var seenText: String { "Seen " + updated.formatted(.relative(presentation: .named, unitsStyle: .abbreviated)) }
}

/// A round button in the slot.
private struct SlotButton: View {
    let symbol: String
    var tint: Color? = nil
    let url: String
    var body: some View {
        Button(intent: CosysURLIntent(url)) {
            Image(systemName: symbol)
                .font(.system(size: 10, weight: .bold))
                .foregroundStyle(tint == nil ? AnyShapeStyle(.primary) : AnyShapeStyle(.white))
                .frame(width: 22, height: 22)
                .background(Circle().fill(tint.map { AnyShapeStyle($0.gradient) } ?? AnyShapeStyle(.quaternary)))
        }
        .buttonStyle(.plain)
    }
}

/// The medium widget's bottom line: the most important thing happening now. A call, then a file transfer,
/// what the phone is playing, missed calls, and otherwise the hotspot switch.
private struct ContextSlot: View {
    let s: PhoneSnapshot
    /// The small widget: only a call shows, in a shorter form.
    var callOnly = false

    var body: some View {
        if let c = s.call { call(c) }
        else if callOnly { EmptyView() }
        else if let t = s.transfer { transfer(t) }
        else if let m = s.media { media(m) }
        else if let m = s.missed { missed(m) }
        else { hotspot }
    }

    private func slot<C: View>(_ tint: Color? = nil, @ViewBuilder _ content: () -> C) -> some View {
        HStack(spacing: 7) { content() }
            .font(.system(size: 12))
            .lineLimit(1)
            .padding(.leading, 7).padding(.trailing, 3)
            .frame(height: 28)
            .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(tint.map { AnyShapeStyle($0.opacity(0.16)) } ?? AnyShapeStyle(.quinary)))
    }

    private func call(_ c: PhoneSnapshot.Call) -> some View {
        slot(.green) {
            Image(systemName: "phone.fill").font(.system(size: 11)).foregroundStyle(.green).frame(width: 16)
            if c.ringing || !callOnly || c.since == nil {
                Text("\u{2066}" + c.name + "\u{2069}").fontWeight(.semibold)
            }
            if !callOnly || (!c.ringing && c.since != nil) {
                Group {
                    if c.ringing { Text("calling") }
                    else if let since = c.since { Text(since, style: .timer).monospacedDigit() }
                    else { Text("calling…") }
                }
                .foregroundStyle(.secondary)
                .fixedSize()
            }
            Spacer(minLength: 0)
            if c.ringing {
                SlotButton(symbol: "phone.down.fill", tint: .red, url: "cosys://call-end")
                SlotButton(symbol: "phone.fill", tint: .green, url: "cosys://call-answer")
            } else {
                SlotButton(symbol: "phone.down.fill", tint: .red, url: "cosys://call-end")
            }
        }
    }

    private func transfer(_ t: PhoneSnapshot.Transfer) -> some View {
        slot {
            Image(systemName: t.outgoing ? "arrow.up" : "arrow.down").font(.system(size: 11, weight: .bold)).foregroundStyle(.blue).frame(width: 16)
            VStack(alignment: .leading, spacing: 3) {
                HStack(spacing: 4) {
                    Text(t.title).truncationMode(.middle)
                    Text("· " + Self.mb(t.done) + " of " + Self.mb(t.total)).foregroundStyle(.secondary).fixedSize()
                }
                .font(.system(size: 11))
                // Drawn by hand: ProgressView doesn't render in every widget context.
                GeometryReader { g in
                    Capsule().fill(.quaternary)
                        .overlay(alignment: .leading) {
                            Capsule().fill(.blue).frame(width: g.size.width * (t.total > 0 ? min(1, Double(t.done) / Double(t.total)) : 0))
                        }
                }
                .frame(height: 3)
            }
            .padding(.trailing, 5)
        }
    }

    private func media(_ m: PhoneSnapshot.Media) -> some View {
        slot {
            Group {
                if m.hasArt, let img = NSImage(contentsOf: PhoneSnapshot.mediaArtURL) {
                    Image(nsImage: img).resizable().scaledToFill()
                } else {
                    Image(systemName: "music.note").font(.system(size: 10, weight: .semibold)).foregroundStyle(.white)
                        .frame(maxWidth: .infinity, maxHeight: .infinity).background(.pink.gradient)
                }
            }
            .frame(width: 20, height: 20).clipShape(.rect(cornerRadius: 5))
            (Text(m.title) + Text(m.artist.isEmpty ? "" : " · " + m.artist).foregroundStyle(.secondary))
                .truncationMode(.tail)
            Spacer(minLength: 0)
            Button(intent: CosysURLIntent("cosys://media?action=next")) {
                Image(systemName: "forward.fill").font(.system(size: 10)).foregroundStyle(.secondary).frame(width: 18, height: 22)
            }
            .buttonStyle(.plain)
            SlotButton(symbol: m.playing ? "pause.fill" : "play.fill", url: "cosys://media?action=toggle")
        }
    }

    private func missed(_ m: PhoneSnapshot.Missed) -> some View {
        let who = m.name.isEmpty ? m.number : m.name
        return slot(.red) {
            Image(systemName: "phone.arrow.down.left").font(.system(size: 11, weight: .semibold)).foregroundStyle(.red).frame(width: 16)
            Text(m.count > 1 ? "\(m.count) missed" : "Missed").fixedSize()
            Text("\u{2066}" + who + "\u{2069}").foregroundStyle(.secondary)
            Spacer(minLength: 0)
            if !m.number.isEmpty {
                SlotButton(symbol: "phone.fill", tint: .green, url: "cosys://call?number=" + (m.number.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? ""))
            }
        }
    }

    private var hotspot: some View {
        let on = s.macOnHotspot || s.hotspot == "enabling"
        let detail: String = {
            if s.macOnHotspot { return s.hotspotBytes.map { Self.mb($0) + " used" } ?? "On" }
            switch s.hotspot {
            case "enabling": return "Turning on…"
            case "on": return "On"
            case "failed": return "Couldn't start"
            default: return "Off"
            }
        }()
        return Button(intent: CosysURLIntent(s.macOnHotspot ? "cosys://hotspot-off" : "cosys://hotspot")) {
            slot(on ? .green : nil) {
                Image(systemName: "personalhotspot").font(.system(size: 12)).foregroundStyle(on ? AnyShapeStyle(.green) : AnyShapeStyle(.secondary)).frame(width: 16)
                Text("Hotspot") + Text(" · " + detail).foregroundStyle(.secondary)
                Spacer(minLength: 0)
                Capsule().fill(on ? AnyShapeStyle(.green) : AnyShapeStyle(.tertiary))
                    .frame(width: 30, height: 18)
                    .overlay(alignment: on ? .trailing : .leading) {
                        Circle().fill(.white).shadow(color: .black.opacity(0.25), radius: 1, y: 0.5).padding(2)
                    }
                    .widgetAccentable()
                    .padding(.trailing, 2)
            }
        }
        .buttonStyle(.plain)
    }

    static func mb(_ b: Int64) -> String { ByteCountFormatter.string(fromByteCount: b, countStyle: .file) }
}

private struct SmallPhone: View {
    let s: PhoneSnapshot
    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            StatusStrip(s: s, maxIcons: 2)
            Spacer(minLength: 2)
            HStack { Spacer(); BatteryRing(s: s, size: 72, line: 9); Spacer() }
            Spacer(minLength: 2)
            Group {
                if !s.connected {
                    Text(s.seenText).font(.system(size: 11.5)).foregroundStyle(.secondary).frame(maxWidth: .infinity).lineLimit(1)
                } else if s.call != nil {
                    ContextSlot(s: s, callOnly: true)
                } else {
                    VStack(alignment: .leading, spacing: 1) {
                        ForEach(Array(s.netRows.prefix(2).enumerated()), id: \.offset) { _, k in NetRow(kind: k) }
                    }
                    .font(.system(size: 12))
                }
            }
        }
    }
}

private struct MediumPhone: View {
    let s: PhoneSnapshot
    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            StatusStrip(s: s)
            HStack(alignment: .center, spacing: 16) {
                BatteryRing(s: s, size: 92, line: 10).padding(.leading, 2)
                VStack(alignment: .leading, spacing: 1) {
                    if s.connected {
                        ForEach(Array(s.netRows.prefix(3).enumerated()), id: \.offset) { _, k in NetRow(kind: k) }
                            .font(.system(size: 12))
                        Spacer(minLength: 5)
                        ContextSlot(s: s)
                    } else {
                        Spacer()
                        Label(s.seenText, systemImage: "clock").font(.system(size: 12)).foregroundStyle(.secondary).lineLimit(1)
                        Spacer()
                    }
                }
                .frame(maxHeight: .infinity)
            }
        }
    }
}
