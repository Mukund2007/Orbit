import SwiftUI
import Network

@main
struct EcoSyncMacApp: App {
    @NSApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate
    @Environment(\.openWindow) private var openWindow

    var body: some Scene {
        MenuBarExtra {
            MenuBarContentView(appState: appDelegate.appState, openPairWindow: {
                NSApplication.shared.activate(ignoringOtherApps: true)
                openWindow(id: "pair")
            }, openEventsWindow: {
                NSApplication.shared.activate(ignoringOtherApps: true)
                openWindow(id: "events")
            })
        } label: {
            Label(
                "EcoSync",
                systemImage: appDelegate.appState.isConnected ? "iphone.and.arrow.forward" : "iphone.slash"
            )
        }

        Window("Pair Android Device", id: "pair") {
            PairingWindowView(appState: appDelegate.appState)
        }
        .windowResizability(.contentSize)

        Window("EcoSync Events (Last 50)", id: "events") {
            EventsWindowView(appState: appDelegate.appState)
        }
        .defaultSize(width: 560, height: 360)
    }
}

@MainActor
final class AppDelegate: NSObject, NSApplicationDelegate {
    let appState = AppState()

    func applicationDidFinishLaunching(_ notification: Notification) {
        if CommandLine.arguments.contains("--lan-test") {
            Task {
                await Self.runLanTest()
            }
        } else {
            appState.startServerIfNeeded()
        }
    }

    private static func runLanTest() async {
        EcoSyncLogger.log("LAN", "Starting EcoSync LAN Reachability Test (--lan-test)")
        do {
            let reset = CommandLine.arguments.contains("--reset")
            let bundle = try CertManager.loadOrCreateIdentity(reset: reset)
            EcoSyncLogger.log("LAN", "Identity: \(bundle.loadedExisting ? "LOADED_EXISTING" : "CREATED_NEW")")
            #if DEBUG
            EcoSyncLogger.log("LAN", "SHA-256 fingerprint: \(bundle.fingerprint)")
            #else
            EcoSyncLogger.log("LAN", "SHA-256 fingerprint prefix: \(bundle.fingerprint.prefix(11))...")
            #endif

            let store = PairingStore()
            var config = EcoSyncServer.Configuration()
            config.logInboundDetails = true
            let server = EcoSyncServer(
                identity: bundle.identity,
                fingerprint: bundle.fingerprint,
                pairingStore: store,
                config: config
            )
            try server.start()

            EcoSyncLogger.log("LAN", "NWListener bound to all interfaces (*:\(server.boundPort))")
            EcoSyncLogger.log("LAN", "Bonjour service: \(EcoSyncProtocol.bonjourServiceType) name=\(store.macDeviceName) txt={deviceId=\(store.macDeviceId), v=\(EcoSyncProtocol.version)}")
            if let ip = QRCodeGenerator.primaryWiFiIPv4() {
                EcoSyncLogger.log("LAN", "Primary IPv4=\(ip) Port=\(server.boundPort) URL=https://\(ip):\(server.boundPort)")
            }
            EcoSyncLogger.log("LAN", "Waiting for inbound connections...")
            _ = server
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 60_000_000_000)
            }
        } catch {
            EcoSyncLogger.log("LAN", "LAN test failed: \(error)")
            exit(1)
        }
    }
}

private struct MenuBarContentView: View {
    @Bindable var appState: AppState
    let openPairWindow: () -> Void
    let openEventsWindow: () -> Void

    var body: some View {
        if let err = appState.startupError {
            Text("Error: \(err)")
        } else {
            Text(appState.isConnected ? "Status: Connected" : "Status: Disconnected")
            if let name = appState.connectedDeviceName ?? appState.pairedDeviceName {
                Text("Device: \(name)")
            } else {
                Text("Device: None paired")
            }
            if appState.boundPort > 0 {
                Text("Port: \(String(appState.boundPort))")
            }
            if let tx = appState.transferProgress, tx.totalBytes > 0 {
                let pct = Int((Double(tx.bytesTransferred) / Double(tx.totalBytes)) * 100.0)
                Text("\(tx.isOutbound ? "Sending" : "Receiving") \(tx.fileName) (\(pct)%)")
            } else if let lastFile = appState.lastReceivedFileName {
                Text("Last file: \(lastFile)")
            }
        }

        Divider()

        Button("Send File…") {
            appState.pickAndSendFile()
        }
        .disabled(!appState.isConnected)

        Toggle("Auto-Sync Clipboard", isOn: $appState.autoSyncClipboard)

        Divider()

        Button("Pair Device…") {
            openPairWindow()
        }
        .disabled(!appState.isListenerReady)

        Button("Unpair") {
            appState.unpair()
        }
        .disabled(appState.pairedDeviceName == nil && !appState.isConnected)

        Divider()

        Button("Recent Events (\(appState.recentEvents.count))…") {
            openEventsWindow()
        }

        Divider()

        Button("Quit EcoSync") {
            NSApplication.shared.terminate(nil)
        }
        .keyboardShortcut("q")
    }
}

private struct EventsWindowView: View {
    @Bindable var appState: AppState

    var body: some View {
        List(appState.recentEvents.reversed()) { entry in
            Text(entry.formatted)
                .font(.caption.monospaced())
                .textSelection(.enabled)
        }
        .frame(minWidth: 520, minHeight: 320)
    }
}
