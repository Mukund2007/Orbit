import SwiftUI

struct PairingWindowView: View {
    @Bindable var appState: AppState
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(spacing: 18) {
            Image(systemName: "iphone.gen3")
                .font(.system(size: 32, weight: .medium))
                .foregroundStyle(.cyan)
                .padding(14)
                .background(.cyan.opacity(0.12), in: Circle())
            Text("Connect your phone").font(.title2.bold())
            if let code = appState.pairingCode, appState.isListenerReady {
                Text("In Orbit on Android, select this Mac under Nearby Macs. Check the Mac ID before entering the code.")
                    .foregroundStyle(.secondary)
                VStack(spacing: 9) {
                    Text("Mac ID  \(appState.pairingIdentity)").font(.system(.caption, design: .monospaced))
                    Text("\(code.prefix(4)) \(code.suffix(4))")
                        .font(.system(size: 36, weight: .semibold, design: .rounded).monospacedDigit())
                        .tracking(3)
                    Text(String(format: "Expires in %d:%02d", appState.pairingSecondsRemaining / 60, appState.pairingSecondsRemaining % 60))
                        .font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                }
                .padding(18).frame(maxWidth: .infinity)
                .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 20))
                Text(appState.pairedDeviceName == nil ? "Next time, just open Orbit on your Mac." : "Pairing a new phone replaces the saved phone.")
                    .font(.caption).foregroundStyle(.secondary)
            } else if !appState.isListenerReady {
                ProgressView("Starting Orbit…")
            } else {
                Button("Get a new code") { appState.beginPairingSession() }
            }
            Button("Close") { dismiss() }.keyboardShortcut(.cancelAction)
        }
        .multilineTextAlignment(.center)
        .fixedSize(horizontal: false, vertical: true)
        .padding(26).frame(width: 360)
        .onAppear { appState.beginPairingSession() }
        .onChange(of: appState.isListenerReady) { _, ready in
            if ready { appState.beginPairingSession() }
        }
        .onChange(of: appState.isPairWindowOpen) { _, open in
            if !open && appState.isConnected { dismiss() }
        }
        .onDisappear { appState.endPairingSession(reason: "window_closed") }
    }
}
