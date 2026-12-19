import CoreLocation
import SwiftUI

struct SettingsView: View {
    @State var tab = "General"

    var body: some View {
        TabView(selection: $tab) {
            Tab("General", systemImage: "gearshape", value: "General") { GeneralPane() }
            Tab("Phone", systemImage: "smartphone", value: "Phone") { PhonePane() }
            Tab("Notifications", systemImage: "bell.badge", value: "Notifications") { NotificationsPane() }
            Tab("Alerts", systemImage: "exclamationmark.bubble", value: "Alerts") { AlertsPane() }
            Tab("Hotspot", systemImage: "personalhotspot", value: "Hotspot") { HotspotPane() }
            Tab("Lock", systemImage: "lock", value: "Lock") { LockPane() }
        }
        .frame(width: 500)
        .scenePadding(.bottom)
    }
}

private struct GeneralPane: View {
    @Environment(AppModel.self) private var model
    @State private var atLogin = AppModel.shared.launchAtLogin

    var body: some View {
        @Bindable var model = model
        Form {
            Section {
                Toggle("Open Cosys at login", isOn: $atLogin)
                    .onChange(of: atLogin) { _, v in model.launchAtLogin = v }
                Toggle("Show a notice when your phone sends its clipboard", isOn: $model.clipboardNotice)
            }
            Section {
                Toggle("Show what this Mac plays on your phone", isOn: Binding(get: { model.macMedia.enabled }, set: { model.macMedia.enabled = $0 }))
            } header: {
                Text("Media")
            } footer: {
                Text("Your phone gets media controls for this Mac's music and videos. What the phone plays always shows in the Cosys menu.")
                    .font(.caption).foregroundStyle(.secondary)
            }
            Section("Clipboard") {
                Text("The clipboard is never synced on its own. Send it from the menu, from Tinycast, or on the phone with the Quick Settings tile, the share sheet or Send to Mac.")
                    .font(.callout).foregroundStyle(.secondary)
            }
            Section("Tinycast") {
                Text("The Cosys extension adds Phone Status, Connect via Phone Hotspot, Turn Off Phone Hotspot, Send Clipboard to Phone and Ring Phone. Give them hotkeys in Tinycast.")
                    .font(.callout).foregroundStyle(.secondary)
            }
        }
        .formStyle(.grouped)
        .frame(minHeight: 320)
    }
}

private struct PhonePane: View {
    @Environment(AppModel.self) private var model
    @State private var confirmForget = false

    var body: some View {
        @Bindable var model = model
        Form {
            if let phone = model.pairedPhone {
                Section {
                    LabeledContent("Name", value: phone.name)
                    LabeledContent("Status", value: status)
                    LabeledContent("Model", value: model.phone?.model ?? "–")
                    LabeledContent("Key fingerprint") {
                        Text(phone.fingerprint.chunked(4).joined(separator: " ")).font(.body.monospaced()).textSelection(.enabled)
                    }
                }
                Section {
                    Button("Forget This Phone…", role: .destructive) { confirmForget = true }
                }
            } else {
                Section {
                    LabeledContent("No phone paired") {
                        Button("Pair Phone") { model.beginPairing() }
                    }
                }
            }
            Section {
                TextField("Address", text: $model.manualHost, prompt: Text("127.0.0.1:47800"))
            } header: {
                Text("USB and emulator")
            } footer: {
                Text("Cosys finds your phone over Wi-Fi and Bluetooth by itself. For a phone on USB or the Android emulator, run adb forward tcp:47800 tcp:47800 and enter 127.0.0.1:47800.")
                    .font(.caption).foregroundStyle(.secondary)
            }
        }
        .formStyle(.grouped)
        .frame(minHeight: 320)
        .confirmationDialog("Forget \(model.pairedPhone?.name ?? "this phone")?", isPresented: $confirmForget) {
            Button("Forget", role: .destructive) { model.forgetPhone() }
        } message: {
            Text("You'll need to pair again. Also remove this Mac in Cosys on the phone.")
        }
    }

    private var status: String {
        switch model.link {
        case .connected(let t): "Connected over \(t)"
        case .searching: "Not connected"
        case .unpaired: "Not paired"
        }
    }
}

private struct NotificationsPane: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        @Bindable var model = model
        Form {
            Section {
                Toggle("Show notifications from your phone", isOn: $model.mirrorNotifications)
            } footer: {
                Text("Choose which apps are mirrored in Cosys on your phone. Silent, ongoing and repeated notifications are never sent, and nothing is sent while you're using the phone.")
                    .font(.caption).foregroundStyle(.secondary)
            }
            Section {
                LabeledContent("Banners, sounds and Focus") {
                    Button("Open System Settings") {
                        NSWorkspace.shared.open(URL(string: "x-apple.systempreferences:com.apple.Notifications-Settings.extension")!)
                    }
                }
            }
        }
        .formStyle(.grouped)
        .frame(minHeight: 320)
    }
}

private struct AlertsPane: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        @Bindable var model = model
        Form {
            Section("Battery") {
                Toggle("Alert when the phone's battery is low", isOn: $model.batteryAlerts)
                Picker("Low at", selection: $model.batteryLowLevel) {
                    ForEach([10, 15, 20, 30], id: \.self) { Text("\($0)%").tag($0) }
                }
                .disabled(!model.batteryAlerts)
                Toggle("Alert when it's fully charged", isOn: $model.batteryFullAlert)
                    .disabled(!model.batteryAlerts)
            }
            Section {
                Toggle("Show incoming calls", isOn: $model.showCalls)
                Toggle("Pause this Mac's audio while the phone rings", isOn: $model.pauseForCalls)
            } header: {
                Text("Calls")
            } footer: {
                Text("Answer or decline from the notification. Calls show even if your dialer isn't in the mirrored apps.")
                    .font(.caption).foregroundStyle(.secondary)
            }
            Section {
                Toggle("Offer the phone's hotspot when this Mac loses its internet", isOn: $model.offerHotspot)
            } header: {
                Text("Hotspot")
            } footer: {
                Text("Asks at most every 10 minutes, and not right after you turn the hotspot off.")
                    .font(.caption).foregroundStyle(.secondary)
            }
        }
        .formStyle(.grouped)
        .frame(minHeight: 320)
    }
}

private struct LockPane: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        @Bindable var lock = model.proximity
        Form {
            Section {
                Toggle("Lock this Mac when your phone moves away", isOn: $lock.enabled)
                Picker("Away means", selection: $lock.distance) {
                    ForEach(ProximityLock.Distance.allCases) { Text($0.title).tag($0) }
                }
                .disabled(!lock.enabled)
                Picker("After", selection: $lock.delay) {
                    ForEach([10, 20, 30, 60], id: \.self) { Text("\($0) seconds").tag($0) }
                }
                .disabled(!lock.enabled)
            } footer: {
                Text("Judged by your phone's Bluetooth signal, which walls and pockets weaken too, so try a setting for a day. It locks once each time you walk away, only after the phone has been near, and never while you're using the keyboard or mouse.")
                    .font(.caption).foregroundStyle(.secondary)
            }
            Section {
                TimelineView(.periodic(from: .now, by: 1)) { _ in
                    LabeledContent("Phone signal") {
                        if let r = lock.rssi {
                            Text("\(Int(r)) dBm · \(lock.isNear ? "near" : "away")").monospacedDigit()
                                .foregroundStyle(lock.isNear ? Color.green : Color.orange)
                        } else {
                            Text("Not heard").foregroundStyle(.secondary)
                        }
                    }
                }
                LabeledContent("Try it") {
                    Button("Lock Now") { ProximityLock.lockScreen(reason: "Lock Now button") }
                }
            }
        }
        .formStyle(.grouped)
        .frame(minHeight: 320)
    }
}

private struct HotspotPane: View {
    @Environment(AppModel.self) private var model
    @State private var location = LocationGate.shared.status

    var body: some View {
        Form {
            Section {
                LabeledContent("Network", value: model.hotspotCreds?.ssid ?? "Not received yet")
                LabeledContent("Password", value: model.hotspotCreds == nil ? "–" : "Saved")
            } footer: {
                Text("Set the hotspot name and password in Cosys on your phone. The Mac fetches them over the encrypted link the first time you connect.")
                    .font(.caption).foregroundStyle(.secondary)
            }
            Section {
                LabeledContent("Location access") {
                    if location == .authorizedAlways || location == .authorized {
                        Label("Allowed", systemImage: "checkmark.circle.fill").foregroundStyle(.green)
                    } else {
                        Button("Allow…") {
                            LocationGate.shared.request()
                            NSWorkspace.shared.open(URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_LocationServices")!)
                        }
                    }
                }
            } footer: {
                Text("macOS only lets apps join a Wi-Fi network by name with Location access. Without it, Cosys falls back to networksetup, which is slower.")
                    .font(.caption).foregroundStyle(.secondary)
            }
        }
        .formStyle(.grouped)
        .frame(minHeight: 320)
        .onAppear { location = LocationGate.shared.status }
    }
}

extension String {
    func chunked(_ n: Int) -> [String] {
        stride(from: 0, to: count, by: n).map { i in
            let s = index(startIndex, offsetBy: i)
            return String(self[s..<(index(s, offsetBy: n, limitedBy: endIndex) ?? endIndex)])
        }
    }
}
