import SwiftUI

struct WelcomePanel: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        VStack(spacing: 12) {
            Image(nsImage: NSApp.applicationIconImage)
                .resizable()
                .frame(width: 76, height: 76)
            Text("Welcome to Cosys").font(.title3.weight(.semibold))
            Text("Your phone's hotspot, notifications and clipboard, a click away. Open Cosys on your Android phone, then pair.")
                .font(.callout)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
            Button { model.beginPairing() } label: { Text("Pair Phone").frame(maxWidth: .infinity) }
                .buttonStyle(.glassProminent)
                .controlSize(.large)
                .padding(.top, 4)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 6)
    }
}

struct PairingPanel: View {
    @Environment(AppModel.self) private var model
    @State private var slow = false

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            switch model.pairing {
            case .none: EmptyView()
            case .choosing: choosing
            case .connecting(let name): waiting("Connecting to \(name)…")
            case .confirm(let code, let phone): confirm(code: code, phone: phone)
            case .waitingPhone(let phone): waiting("Confirm on \(phone)")
            case .failed(let msg): failed(msg)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private var choosing: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Pair a Phone").font(.title3.weight(.semibold))
            Text("On your phone, open Cosys and tap Pair a Mac. It shows up here when it's on the same Wi-Fi or nearby.")
                .font(.callout).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            let list = model.pairCandidates
            VStack(spacing: 2) {
                if list.isEmpty {
                    HStack(spacing: 10) {
                        ProgressView().controlSize(.small)
                        Text("Looking for phones…").foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity, minHeight: 56)
                    .task { try? await Task.sleep(for: .seconds(8)); slow = true }
                } else {
                    ForEach(list) { c in CandidateRow(candidate: c) }
                }
            }
            .padding(4)
            .background(.fill.quaternary, in: .rect(cornerRadius: 14, style: .continuous))
            if slow && list.isEmpty {
                Text("Not showing up? On the phone, open Cosys and allow Nearby devices, or put both on the same Wi-Fi.")
                    .font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            }
            HStack {
                Spacer()
                Button("Cancel") { model.cancelPairing() }.buttonStyle(.glass)
            }
        }
    }

    private func confirm(code: String, phone: String) -> some View {
        VStack(spacing: 12) {
            Text("Confirm the Code").font(.title3.weight(.semibold))
            Text("Check that \(phone) shows the same code, then confirm on both.")
                .font(.callout).foregroundStyle(.secondary).multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
            Text(code.prefix(3) + " " + code.suffix(3))
                .font(.system(size: 46, weight: .semibold, design: .rounded))
                .monospacedDigit()
                .tracking(2)
                .foregroundStyle(Color.accentColor)
                .padding(.vertical, 6)
                .textSelection(.enabled)
            HStack(spacing: 10) {
                Button { model.cancelPairing() } label: { Text("Cancel").frame(maxWidth: .infinity) }
                    .buttonStyle(.glass).controlSize(.large)
                Button { Task { await model.confirmPairing() } } label: { Text("Codes Match").frame(maxWidth: .infinity) }
                    .buttonStyle(.glassProminent).controlSize(.large)
            }
        }
        .frame(maxWidth: .infinity)
    }

    private func waiting(_ text: String) -> some View {
        VStack(spacing: 14) {
            ProgressView()
            Text(text).font(.callout).foregroundStyle(.secondary)
            Button("Cancel") { model.cancelPairing() }.buttonStyle(.glass)
        }
        .frame(maxWidth: .infinity, minHeight: 140)
    }

    private func failed(_ msg: String) -> some View {
        VStack(spacing: 12) {
            Image(systemName: "exclamationmark.triangle.fill").font(.system(size: 28)).foregroundStyle(.orange)
            Text(msg).font(.callout).multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
            HStack(spacing: 10) {
                Button("Cancel") { model.cancelPairing() }.buttonStyle(.glass)
                Button("Try Again") { model.beginPairing() }.buttonStyle(.glassProminent)
            }
        }
        .frame(maxWidth: .infinity, minHeight: 140)
    }
}

private struct CandidateRow: View {
    @Environment(AppModel.self) private var model
    let candidate: PairCandidate
    @State private var hover = false

    var body: some View {
        Button { Task { await model.pair(with: candidate) } } label: {
            HStack(spacing: 10) {
                DeviceGlyph(connected: true).scaleEffect(0.8).frame(width: 30, height: 30)
                VStack(alignment: .leading, spacing: 1) {
                    Text(candidate.title).font(.body.weight(.medium))
                    Label(candidate.detail, systemImage: symbol).font(.caption).foregroundStyle(.secondary).labelStyle(.titleAndIcon)
                }
                Spacer()
                Image(systemName: "chevron.right").font(.caption.weight(.semibold)).foregroundStyle(.tertiary)
            }
            .padding(.horizontal, 8).padding(.vertical, 7)
            .contentShape(.rect)
            .background(hover ? AnyShapeStyle(.fill.tertiary) : AnyShapeStyle(.clear), in: .rect(cornerRadius: 10, style: .continuous))
        }
        .buttonStyle(.plain)
        .onHover { hover = $0 }
    }

    private var symbol: String {
        switch candidate { case .lan: "wifi"; case .ble: "dot.radiowaves.left.and.right"; case .manual: "cable.connector" }
    }
}
