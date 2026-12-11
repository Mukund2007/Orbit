import SwiftUI

@main
struct EcoSyncMacApp: App {
    init() {
        if CommandLine.arguments.contains("--lan-test") {
            Task {
                await TLSSpike.runLanTest()
            }
        } else if CommandLine.arguments.contains("--tls-spike") {
            Task {
                await TLSSpike.run()
            }
        }
    }

    var body: some Scene {
        MenuBarExtra("EcoSync", systemImage: "iphone.and.arrow.forward") {
            Text("EcoSync — Phase 1")
                .font(.headline)
            Divider()
            Button("Quit EcoSync") {
                NSApplication.shared.terminate(nil)
            }
            .keyboardShortcut("q")
        }
    }
}
