import SwiftUI

struct PairingWindowView: View {
    @Bindable var appState: AppState
    @Environment(\.dismiss) private var dismiss

    private var formattedCountdown: String {
        let mins = appState.pairingSecondsRemaining / 60
        let secs = appState.pairingSecondsRemaining % 60
        return String(format: "%02d:%02d", mins, secs)
    }

    var body: some View {
        VStack(spacing: 16) {
            Text("Pair Android Device")
                .font(.title2.bold())

            if let qr = appState.qrImage, appState.isListenerReady {
                Image(nsImage: qr)
                    .interpolation(.none)
                    .resizable()
                    .scaledToFit()
                    .frame(width: 220, height: 220)
                    .clipShape(RoundedRectangle(cornerRadius: 8))

                Text("Expires in \(formattedCountdown)")
                    .font(.headline.monospacedDigit())
                    .foregroundStyle(appState.pairingSecondsRemaining <= 30 ? .red : .secondary)

                if let host = appState.pairingHost {
                    Text("\(host):\(String(appState.boundPort))")
                        .font(.caption.monospaced())
                        .foregroundStyle(.secondary)
                }
            } else if !appState.isListenerReady {
                Text("Waiting for listener to bind a port…")
                    .foregroundStyle(.secondary)
            } else {
                Text("Pairing session inactive or expired.")
                    .foregroundStyle(.secondary)
                Button("Generate New QR Code") {
                    appState.beginPairingSession()
                }
            }

            Button("Close") {
                appState.endPairingSession(reason: "user_closed")
                dismiss()
            }
            .keyboardShortcut(.cancelAction)
        }
        .padding(24)
        .frame(width: 320, height: 380)
        .onAppear {
            appState.beginPairingSession()
        }
        .onDisappear {
            appState.endPairingSession(reason: "window_closed")
        }
    }
}
