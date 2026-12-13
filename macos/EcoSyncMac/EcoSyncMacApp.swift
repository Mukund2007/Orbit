import SwiftUI
import Network

private struct MenuBarPillImageView: View {
    let isConnected: Bool
    let deviceName: String
    let batteryPercent: Int?
    let isCharging: Bool

    var body: some View {
        Image(nsImage: renderMenuBarImage())
    }

    private func batterySymbolName(percent: Int, charging: Bool) -> String {
        if charging { return "battery.100percent.bolt" }
        switch percent {
        case 88...100: return "battery.100percent"
        case 63..<88: return "battery.75percent"
        case 38..<63: return "battery.50percent"
        case 13..<38: return "battery.25percent"
        default: return "battery.0percent"
        }
    }

    @MainActor
    private func renderMenuBarImage() -> NSImage {
        let content = HStack(spacing: 5) {
            Image(systemName: isConnected ? "iphone" : "iphone.slash")
                .font(.system(size: 12, weight: .medium))
            if isConnected {
                Text(deviceName)
                    .font(.system(size: 12, weight: .medium))
                if let pct = batteryPercent {
                    Text("•")
                        .font(.system(size: 10, weight: .bold))
                        .opacity(0.65)
                    Image(systemName: batterySymbolName(percent: pct, charging: isCharging))
                        .font(.system(size: 13, weight: .medium))
                    Text("\(pct)%")
                        .font(.system(size: 12, weight: .medium))
                        .monospacedDigit()
                }
            } else {
                Text("EcoSync")
                    .font(.system(size: 12, weight: .medium))
            }
        }
        .foregroundStyle(.black)
        .padding(.horizontal, 9)
        .padding(.vertical, 3)
        .overlay(
            Capsule()
                .strokeBorder(Color.black.opacity(0.32), lineWidth: 1)
        )
        .padding(.vertical, 1)

        let renderer = ImageRenderer(content: content)
        renderer.scale = NSScreen.main?.backingScaleFactor ?? 2.0
        if let nsImage = renderer.nsImage {
            nsImage.isTemplate = true
            return nsImage
        }
        return NSImage(systemSymbolName: isConnected ? "iphone" : "iphone.slash", accessibilityDescription: "EcoSync") ?? NSImage()
    }
}

@main
struct EcoSyncMacApp: App {
    @NSApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate
    @Environment(\.openWindow) private var openWindow

    var body: some Scene {
        MenuBarExtra {
            MenuBarPopoverView(
                appState: appDelegate.appState,
                openMainWindow: {
                    NSApplication.shared.activate(ignoringOtherApps: true)
                    openWindow(id: "main")
                },
                openPairWindow: {
                    NSApplication.shared.activate(ignoringOtherApps: true)
                    openWindow(id: "pair")
                },
                openHistoryWindow: {
                    NSApplication.shared.activate(ignoringOtherApps: true)
                    openWindow(id: "history")
                },
                openEventsWindow: {
                    NSApplication.shared.activate(ignoringOtherApps: true)
                    openWindow(id: "events")
                }
            )
        } label: {
            MenuBarPillImageView(
                isConnected: appDelegate.appState.isConnected,
                deviceName: appDelegate.appState.displayPhoneName,
                batteryPercent: appDelegate.appState.phoneBatteryPercent,
                isCharging: appDelegate.appState.phoneIsCharging
            )
        }
        .menuBarExtraStyle(.window)

        Window("EcoSync", id: "main") {
            MainCompanionView(
                appState: appDelegate.appState,
                openPairWindow: {
                    NSApplication.shared.activate(ignoringOtherApps: true)
                    openWindow(id: "pair")
                },
                openEventsWindow: {
                    NSApplication.shared.activate(ignoringOtherApps: true)
                    openWindow(id: "events")
                }
            )
        }
        .windowStyle(.hiddenTitleBar)
        .defaultSize(width: 900, height: 580)

        Window("Pair Android Device", id: "pair") {
            PairingWindowView(appState: appDelegate.appState)
        }
        .windowResizability(.contentSize)

        Window("Notification & Call History", id: "history") {
            HistoryWindowView(appState: appDelegate.appState)
        }
        .defaultSize(width: 440, height: 480)

        Window("EcoSync Events (Last 50)", id: "events") {
            EventsWindowView(appState: appDelegate.appState)
        }
        .defaultSize(width: 580, height: 380)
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

private struct MenuBarPopoverView: View {
    @Bindable var appState: AppState
    let openMainWindow: () -> Void
    let openPairWindow: () -> Void
    let openHistoryWindow: () -> Void
    let openEventsWindow: () -> Void
    @State private var showConnectionPopover = false
    @State private var showSoundPopover = false

    private func batterySymbolName(percent: Int, charging: Bool) -> String {
        if charging { return "battery.100percent.bolt" }
        switch percent {
        case 88...100: return "battery.100percent"
        case 63..<88: return "battery.75percent"
        case 38..<63: return "battery.50percent"
        case 13..<38: return "battery.25percent"
        default: return "battery.0percent"
        }
    }

    var body: some View {
        VStack(spacing: 10) {
            // Main Compact Frosted Glass Card
            VStack(spacing: 14) {
                // Top Row: EcoSync Menu + Connection Pill + Open Window Button
                HStack(spacing: 8) {
                    Menu {
                        Button("Open EcoSync Window", action: openMainWindow)
                        Button("Pair Device…", action: openPairWindow)
                            .disabled(!appState.isListenerReady)
                        Divider()
                        Button("History (\(appState.notificationHistory.count))", action: openHistoryWindow)
                        Button("Events", action: openEventsWindow)
                        if appState.pairedDeviceName != nil || appState.isConnected {
                            Divider()
                            Button("Unpair Device", role: .destructive) {
                                appState.unpair()
                            }
                        }
                        Divider()
                        Button("Quit EcoSync") {
                            NSApplication.shared.terminate(nil)
                        }
                        .keyboardShortcut("q")
                    } label: {
                        HStack(spacing: 8) {
                            ZStack {
                                RoundedRectangle(cornerRadius: 7, style: .continuous)
                                    .fill(
                                        LinearGradient(
                                            colors: [Color.cyan, Color.blue],
                                            startPoint: .topLeading,
                                            endPoint: .bottomTrailing
                                        )
                                    )
                                    .frame(width: 26, height: 26)
                                Image(systemName: "arrow.triangle.2.circlepath")
                                    .font(.system(size: 13, weight: .bold))
                                    .foregroundStyle(.white)
                            }

                            HStack(spacing: 3) {
                                Text("EcoSync")
                                    .font(.system(size: 14, weight: .semibold))
                                Image(systemName: "chevron.down")
                                    .font(.system(size: 10, weight: .semibold))
                                    .foregroundStyle(.secondary)
                            }
                        }
                    }
                    .menuStyle(.borderlessButton)
                    .fixedSize()

                    Spacer(minLength: 4)

                    // Connection Status Pill
                    Button {
                        showConnectionPopover.toggle()
                    } label: {
                        HStack(spacing: 8) {
                            Image(systemName: appState.isConnected ? "wifi" : "wifi.slash")
                                .font(.system(size: 12, weight: .semibold))
                                .foregroundStyle(appState.isConnected ? .primary : .secondary)
                            Image(systemName: appState.transferProgress != nil ? "arrow.down.doc.fill" : "tray.and.arrow.down")
                                .font(.system(size: 12, weight: .semibold))
                                .foregroundStyle(appState.transferProgress != nil ? .green : .primary)
                        }
                        .padding(.horizontal, 11)
                        .padding(.vertical, 6)
                        .background(Color.primary.opacity(0.08), in: Capsule())
                        .overlay(Capsule().strokeBorder(Color.primary.opacity(0.14), lineWidth: 0.75))
                    }
                    .buttonStyle(.plain)
                    .help("Connection & Pairing Info")
                    .popover(isPresented: $showConnectionPopover, arrowEdge: .bottom) {
                        let hostIP = appState.pairingHost ?? QRCodeGenerator.primaryWiFiIPv4() ?? "127.0.0.1"
                        VStack(alignment: .leading, spacing: 10) {
                            HStack {
                                Text("Device")
                                    .foregroundStyle(.secondary)
                                Spacer()
                                Text(appState.displayPhoneName)
                                    .fontWeight(.medium)
                            }
                            HStack {
                                Text("IP Address")
                                    .foregroundStyle(.secondary)
                                Spacer()
                                Text("\(hostIP):\(String(appState.boundPort))")
                                    .font(.caption.monospacedDigit().weight(.semibold))
                                    .foregroundStyle(.white)
                                    .padding(.horizontal, 8)
                                    .padding(.vertical, 3)
                                    .background(Color.accentColor, in: Capsule())
                            }
                            Divider()
                            HStack(spacing: 8) {
                                Button("Pair Device") {
                                    showConnectionPopover = false
                                    openPairWindow()
                                }
                                .buttonStyle(.bordered)
                                .disabled(!appState.isListenerReady)
                                if appState.pairedDeviceName != nil || appState.isConnected {
                                    Button("Unpair") {
                                        showConnectionPopover = false
                                        appState.unpair()
                                    }
                                    .buttonStyle(.borderedProminent)
                                    .tint(.red)
                                }
                            }
                        }
                        .font(.caption)
                        .padding(12)
                        .frame(width: 245)
                    }

                    // Expand to Full Companion Window
                    Button {
                        openMainWindow()
                    } label: {
                        Image(systemName: "arrow.up.forward.square")
                            .font(.system(size: 13, weight: .medium))
                            .frame(width: 28, height: 28)
                            .background(Color.primary.opacity(0.08), in: Circle())
                            .overlay(Circle().strokeBorder(Color.primary.opacity(0.14), lineWidth: 0.75))
                    }
                    .buttonStyle(.plain)
                    .help("Open EcoSync Window")
                }

                // Middle Row: 3 Circular Glass Quick Actions (Clipboard, Send File, Notifications)
                HStack(spacing: 10) {
                    popoverCircleButton(
                        icon: appState.autoSyncClipboard ? "doc.on.clipboard.fill" : "doc.on.clipboard",
                        isActive: appState.autoSyncClipboard,
                        hasBadge: false,
                        disabled: false,
                        help: "Toggle Auto-Sync Clipboard"
                    ) {
                        appState.autoSyncClipboard.toggle()
                    }

                    popoverCircleButton(
                        icon: "square.and.arrow.up",
                        isActive: false,
                        hasBadge: false,
                        disabled: !appState.isConnected,
                        help: "Send File to Phone…"
                    ) {
                        appState.pickAndSendFile()
                    }

                    popoverCircleButton(
                        icon: appState.mirrorNotifications ? "bell.fill" : "bell",
                        isActive: appState.mirrorNotifications,
                        hasBadge: !appState.mirroredNotifications.isEmpty,
                        disabled: false,
                        help: "Toggle Mirror Notifications & Calls"
                    ) {
                        appState.mirrorNotifications.toggle()
                    }
                }
                .padding(.bottom, 2)

                // Active Call Strip (only shown during live call)
                if let call = appState.activeCall {
                    HStack(spacing: 8) {
                        Image(systemName: "phone.fill")
                            .foregroundStyle(.green)
                        Text(NotificationBridge.resolvedCallTitle(for: call, showCallerIdentity: appState.showCallerIdentity))
                            .font(.caption.weight(.semibold))
                            .lineLimit(1)
                        Spacer()
                        if call.callState == "active" || call.callState == "dialing" || call.callState == "connecting" || call.callState == "ending" {
                            Button(call.callState == "ending" ? "Ending" : "End") {
                                appState.sendCallAction(notifId: call.notifId, action: "end")
                            }
                            .buttonStyle(.borderedProminent)
                            .tint(.red)
                            .controlSize(.mini)
                            .disabled(call.callState == "ending")
                        } else if call.callState == "unknown" {
                            Text("Call")
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                        } else {
                            Button("Answer") {
                                appState.sendCallAction(notifId: call.notifId, action: "answer")
                            }
                            .buttonStyle(.borderedProminent)
                            .tint(.green)
                            .controlSize(.mini)
                            Button("Decline") {
                                appState.sendCallAction(notifId: call.notifId, action: "decline")
                            }
                            .buttonStyle(.borderedProminent)
                            .tint(.red)
                            .controlSize(.mini)
                        }
                    }
                    .padding(8)
                    .background(Color.green.opacity(0.14), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                }
            }
            .padding(14)
            .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 20, style: .continuous)
                    .strokeBorder(Color.primary.opacity(0.12), lineWidth: 1)
            )

            // Bottom Floating Battery & Sound Pill
            HStack(spacing: 8) {
                HStack(spacing: 5) {
                    let pct = appState.phoneBatteryPercent
                    Image(systemName: pct.map { batterySymbolName(percent: $0, charging: appState.phoneIsCharging) } ?? "battery.0percent")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundStyle(appState.phoneIsCharging ? .green : .primary)
                    Text(pct.map { "\($0)%" } ?? "--%")
                        .font(.system(size: 12, weight: .semibold, design: .rounded))
                        .monospacedDigit()
                }
                .padding(.horizontal, 10)
                .padding(.vertical, 5)

                Button {
                    showSoundPopover.toggle()
                } label: {
                    Image(systemName: appState.phoneMuted ? "speaker.slash.fill" : "speaker.wave.2.fill")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundStyle(appState.phoneMuted ? .red : .primary)
                        .frame(width: 34, height: 26)
                        .background(Color.primary.opacity(0.10), in: Capsule())
                }
                .buttonStyle(.plain)
                .help("Phone Sound Controls")
                .popover(isPresented: $showSoundPopover, arrowEdge: .bottom) {
                    VStack(spacing: 10) {
                        HStack(spacing: 8) {
                            Button {
                                appState.setPhoneMuted(!appState.phoneMuted)
                            } label: {
                                Image(systemName: appState.phoneMuted ? "speaker.slash.fill" : "speaker.fill")
                                    .foregroundStyle(appState.phoneMuted ? .red : .primary)
                            }
                            .buttonStyle(.plain)
                            Slider(
                                value: Binding(
                                    get: { appState.phoneVolume },
                                    set: { appState.setPhoneVolume($0) }
                                ),
                                in: 0.0...1.0
                            )
                            .frame(width: 150)
                            .disabled(!appState.isConnected)
                            Image(systemName: "speaker.wave.2.fill")
                                .foregroundStyle(.secondary)
                        }
                        Picker(
                            "",
                            selection: Binding(
                                get: { appState.phoneRingerMode },
                                set: { appState.setPhoneRingerMode($0) }
                            )
                        ) {
                            Text("Normal").tag("normal")
                            Text("Vibrate").tag("vibrate")
                            Text("Silent").tag("silent")
                        }
                        .pickerStyle(.segmented)
                        .labelsHidden()
                        .controlSize(.small)
                        .disabled(!appState.isConnected)
                    }
                    .padding(12)
                    .frame(width: 235)
                }
            }
            .padding(4)
            .background(.ultraThinMaterial, in: Capsule())
            .overlay(Capsule().strokeBorder(Color.primary.opacity(0.14), lineWidth: 0.75))
        }
        .padding(10)
        .frame(width: 296)
    }

    private func popoverCircleButton(
        icon: String,
        isActive: Bool,
        hasBadge: Bool,
        disabled: Bool,
        help: String,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            ZStack(alignment: .topTrailing) {
                Image(systemName: icon)
                    .font(.system(size: 14, weight: .medium))
                    .foregroundStyle(isActive ? Color.accentColor : Color.primary.opacity(disabled ? 0.35 : 0.9))
                    .frame(width: 34, height: 34)
                    .background(Color.primary.opacity(isActive ? 0.14 : 0.08), in: Circle())
                    .overlay(
                        Circle().strokeBorder(
                            isActive ? Color.accentColor.opacity(0.6) : Color.primary.opacity(0.14),
                            lineWidth: isActive ? 1.25 : 0.75
                        )
                    )
                if hasBadge {
                    Circle()
                        .fill(Color.white)
                        .frame(width: 6, height: 6)
                        .offset(x: -5, y: 5)
                }
            }
        }
        .buttonStyle(.plain)
        .disabled(disabled)
        .help(help)
    }
}

private struct NotificationRowView: View {
    let notif: NotifPostPayload
    let onReply: (String) -> Void
    let onDismiss: () -> Void
    @State private var replyText = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Text(notif.appName)
                    .font(.caption2.weight(.semibold))
                    .foregroundStyle(.secondary)
                Spacer()
                Button {
                    onDismiss()
                } label: {
                    Image(systemName: "xmark")
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                }
                .buttonStyle(.plain)
            }
            if !notif.title.isEmpty {
                Text(notif.title)
                    .font(.caption.weight(.semibold))
                    .lineLimit(1)
            }
            if !notif.text.isEmpty {
                Text(notif.text)
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                    .lineLimit(2)
            }
            if notif.canReply {
                HStack(spacing: 4) {
                    TextField(notif.replyLabel ?? "Reply…", text: $replyText)
                        .textFieldStyle(.roundedBorder)
                        .controlSize(.mini)
                        .onSubmit {
                            let trimmed = replyText.trimmingCharacters(in: .whitespacesAndNewlines)
                            guard !trimmed.isEmpty else { return }
                            onReply(trimmed)
                            replyText = ""
                        }
                    Button("Send") {
                        let trimmed = replyText.trimmingCharacters(in: .whitespacesAndNewlines)
                        guard !trimmed.isEmpty else { return }
                        onReply(trimmed)
                        replyText = ""
                    }
                    .controlSize(.mini)
                    .disabled(replyText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
        }
        .padding(8)
        .background(Color.primary.opacity(0.04), in: RoundedRectangle(cornerRadius: 8))
    }
}

private struct HistoryRowView: View {
    let item: MirroredHistoryItem

    private static let timeFmt: DateFormatter = {
        let f = DateFormatter()
        f.timeStyle = .short
        return f
    }()

    private var badgeColor: Color {
        guard let badge = item.outcomeBadge else { return .secondary }
        if badge.contains("Missed") { return .red }
        if badge.contains("Declined") { return .orange }
        if badge.contains("Answered") || badge == "Active" { return .green }
        if badge == "Replied" { return .blue }
        return .secondary
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 6) {
                Image(systemName: item.isCall ? "phone.fill" : "bell.fill")
                    .font(.caption2)
                    .foregroundStyle(badgeColor)
                Text(item.appName)
                    .font(.caption2.weight(.semibold))
                    .foregroundStyle(.secondary)
                Spacer()
                if let badge = item.outcomeBadge {
                    Text(badge)
                        .font(.caption2.weight(.semibold))
                        .padding(.horizontal, 6)
                        .padding(.vertical, 2)
                        .background(badgeColor.opacity(0.16), in: Capsule())
                        .foregroundStyle(badgeColor)
                }
                Text(Self.timeFmt.string(from: item.timestamp))
                    .font(.caption2)
                    .foregroundStyle(.tertiary)
            }
            if !item.title.isEmpty {
                Text(item.title)
                    .font(.caption.weight(.semibold))
                    .lineLimit(1)
            }
            if !item.body.isEmpty {
                Text(item.body)
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                    .lineLimit(2)
            }
        }
        .padding(8)
        .background(Color.primary.opacity(0.04), in: RoundedRectangle(cornerRadius: 8))
    }
}

private struct HistoryWindowView: View {
    @Bindable var appState: AppState

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Text("Notification & Call History")
                    .font(.headline)
                Spacer()
                Button("Clear") {
                    appState.clearHistory()
                }
                .disabled(appState.notificationHistory.isEmpty)
            }
            .padding()

            Divider()

            if appState.notificationHistory.isEmpty {
                ContentUnavailableView(
                    "No History Yet",
                    systemImage: "bell.slash",
                    description: Text("Mirrored notifications and calls will appear here.")
                )
            } else {
                List(appState.notificationHistory) { item in
                    HistoryRowView(item: item)
                        .listRowSeparator(.hidden)
                }
            }
        }
        .frame(minWidth: 420, minHeight: 420)
    }
}

private struct EventsWindowView: View {
    @Bindable var appState: AppState

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Text("Recent Server & Connection Events")
                    .font(.headline)
                Spacer()
                Text("\(appState.recentEvents.count) events")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            .padding()

            Divider()

            List(appState.recentEvents.reversed()) { entry in
                Text(entry.formatted)
                    .font(.caption.monospaced())
                    .textSelection(.enabled)
                    .listRowSeparator(.hidden)
            }
        }
        .frame(minWidth: 580, minHeight: 380)
    }
}
