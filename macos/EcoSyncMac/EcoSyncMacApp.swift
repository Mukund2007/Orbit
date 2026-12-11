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
    @State private var showHistoryTab = false

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            // Header Card
            HStack(spacing: 10) {
                ZStack(alignment: .bottomTrailing) {
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .fill(appState.isConnected ? Color.green.opacity(0.14) : Color.primary.opacity(0.06))
                        .frame(width: 36, height: 36)
                    Image(systemName: "iphone")
                        .font(.system(size: 17, weight: .medium))
                        .foregroundStyle(appState.isConnected ? .green : .secondary)
                        .frame(width: 36, height: 36)
                    Circle()
                        .fill(appState.isConnected ? Color.green : Color.secondary.opacity(0.5))
                        .frame(width: 9, height: 9)
                        .overlay(Circle().stroke(Color(nsColor: .windowBackgroundColor), lineWidth: 1.5))
                }

                VStack(alignment: .leading, spacing: 2) {
                    Text(appState.displayPhoneName)
                        .font(.subheadline.weight(.semibold))
                        .lineLimit(1)
                    Text(
                        appState.startupError ?? (appState.isConnected
                            ? "Connected · Port \(String(appState.boundPort))"
                            : (appState.boundPort > 0 ? "Ready · Port \(String(appState.boundPort))" : "Starting…"))
                    )
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                }

                Spacer(minLength: 4)

                if appState.isConnected, let pct = appState.phoneBatteryPercent {
                    HStack(spacing: 3) {
                        Image(systemName: appState.phoneIsCharging ? "battery.100percent.bolt" : "battery.75percent")
                            .font(.caption2)
                            .foregroundStyle(appState.phoneIsCharging ? .green : (pct <= 20 ? .red : .secondary))
                        Text("\(pct)%")
                            .font(.caption2.monospacedDigit().weight(.semibold))
                            .foregroundStyle(.secondary)
                    }
                    .padding(.horizontal, 7)
                    .padding(.vertical, 4)
                    .background(Color.primary.opacity(0.06), in: Capsule())
                }

                if appState.isConnected {
                    Button {
                        openPairWindow()
                    } label: {
                        Image(systemName: "qrcode")
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)
                    .help("Pair another device")
                    .disabled(!appState.isListenerReady)
                } else {
                    Button {
                        openPairWindow()
                    } label: {
                        Label("Pair", systemImage: "qrcode")
                    }
                    .buttonStyle(.borderedProminent)
                    .controlSize(.small)
                    .disabled(!appState.isListenerReady)
                }
            }
            .padding(11)
            .background(Color.primary.opacity(0.04), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .strokeBorder(Color.primary.opacity(0.08), lineWidth: 1)
            )

            // Active Incoming / Ongoing Call Card
            if let call = appState.activeCall {
                let isEnding = call.callState == "ending"
                let isActive = call.callState == "active"
                let isDialing = call.callState == "dialing"
                let isConnecting = call.callState == "connecting"
                VStack(alignment: .leading, spacing: 6) {
                    HStack(spacing: 10) {
                        Image(systemName: isActive ? "phone.fill" : (isDialing ? "phone.arrow.up.right.fill" : "phone.arrow.down.left.fill"))
                            .foregroundStyle(isEnding ? .red : .green)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(call.title.isEmpty ? "Incoming Call" : call.title)
                                .font(.subheadline.weight(.semibold))
                            if let connectedAt = call.callConnectedAtMs, (isActive || isEnding) {
                                TimelineView(.periodic(from: .now, by: 1.0)) { context in
                                    Text("\(call.appName) · \(CallDurationFormatter.format(since: connectedAt, now: context.date))")
                                        .font(.caption.monospacedDigit())
                                        .foregroundStyle(isEnding ? .red : .green)
                                }
                            } else {
                                let subtitle = if isEnding {
                                    "Ending…"
                                } else if isConnecting {
                                    "Connecting…"
                                } else if isDialing {
                                    "Dialing · \(call.appName)"
                                } else {
                                    call.appName
                                }
                                Text(subtitle)
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                        }
                        Spacer()
                        if isActive || isDialing || isConnecting || isEnding {
                            Button(isEnding ? "Ending" : "End") {
                                appState.sendCallAction(notifId: call.notifId, action: "end")
                            }
                            .buttonStyle(.borderedProminent)
                            .tint(.red)
                            .controlSize(.small)
                            .disabled(isEnding)
                        } else {
                            Button("Answer") {
                                appState.sendCallAction(notifId: call.notifId, action: "answer")
                            }
                            .buttonStyle(.borderedProminent)
                            .tint(.green)
                            .controlSize(.small)
                            Button("Decline") {
                                appState.sendCallAction(notifId: call.notifId, action: "decline")
                            }
                            .buttonStyle(.borderedProminent)
                            .tint(.red)
                            .controlSize(.small)
                        }
                    }

                    if let status = appState.callStatusMessage, !status.isEmpty {
                        Text(status)
                            .font(.caption2)
                            .foregroundStyle(.red)
                    }
                }
                .padding(10)
                .background((isEnding ? Color.red : Color.green).opacity(0.12), in: RoundedRectangle(cornerRadius: 10))
            }

            // Active File Transfer Progress
            if let tx = appState.transferProgress, tx.totalBytes > 0 {
                let pct = Double(tx.bytesTransferred) / Double(tx.totalBytes)
                VStack(alignment: .leading, spacing: 4) {
                    Text("\(tx.isOutbound ? "Sending" : "Receiving") \(tx.fileName) (\(Int(pct * 100))%)")
                        .font(.caption.weight(.medium))
                    ProgressView(value: pct)
                }
                .padding(8)
                .background(Color.primary.opacity(0.05), in: RoundedRectangle(cornerRadius: 8))
            } else if let lastFile = appState.lastReceivedFileName {
                Text("Last received: \(lastFile)")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

            // Phone Sound Controls (when connected)
            if appState.isConnected {
                VStack(alignment: .leading, spacing: 8) {
                    HStack {
                        Label("Phone Sound", systemImage: appState.phoneMuted ? "speaker.slash.fill" : "speaker.wave.2.fill")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(.secondary)
                        Spacer()
                        Text("\(Int((appState.phoneVolume * 100).rounded()))%")
                            .font(.caption.monospacedDigit())
                            .foregroundStyle(.secondary)
                        Button {
                            appState.setPhoneMuted(!appState.phoneMuted)
                        } label: {
                            Image(systemName: appState.phoneMuted ? "speaker.slash.fill" : "speaker.wave.2.fill")
                                .foregroundStyle(appState.phoneMuted ? .red : .primary)
                        }
                        .buttonStyle(.borderless)
                        .help(appState.phoneMuted ? "Unmute phone media" : "Mute phone media")
                    }

                    Slider(
                        value: Binding(
                            get: { appState.phoneVolume },
                            set: { appState.setPhoneVolume($0) }
                        ),
                        in: 0.0...1.0
                    )
                    .controlSize(.small)

                    Picker(
                        "Ringer",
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

                    if let err = appState.phoneControlError {
                        Text(err)
                            .font(.caption2)
                            .foregroundStyle(.red)
                    }
                }
                .padding(11)
                .background(Color.primary.opacity(0.04), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .strokeBorder(Color.primary.opacity(0.08), lineWidth: 1)
                )
            }

            // Sync & Share Card
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    VStack(alignment: .leading, spacing: 1) {
                        Text("Sync & Share")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(.secondary)
                        if let lastFile = appState.lastReceivedFileName {
                            Text("Last file: \(lastFile)")
                                .font(.caption2)
                                .foregroundStyle(.tertiary)
                                .lineLimit(1)
                        }
                    }
                    Spacer()
                    Button {
                        appState.pickAndSendFile()
                    } label: {
                        Label("Send File…", systemImage: "doc.badge.arrow.up")
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)
                    .disabled(!appState.isConnected)
                }

                Divider()

                Toggle("Auto-Sync Clipboard", isOn: $appState.autoSyncClipboard)
                    .toggleStyle(.switch)
                    .controlSize(.small)
                    .font(.caption)

                Toggle("Mirror Notifications & Calls", isOn: $appState.mirrorNotifications)
                    .toggleStyle(.switch)
                    .controlSize(.small)
                    .font(.caption)
            }
            .padding(11)
            .background(Color.primary.opacity(0.04), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .strokeBorder(Color.primary.opacity(0.08), lineWidth: 1)
            )

            // Notifications & History Section
            if !appState.mirroredNotifications.isEmpty || !appState.notificationHistory.isEmpty {
                Divider()
                HStack {
                    Picker("", selection: $showHistoryTab) {
                        Text("Active (\(appState.mirroredNotifications.count))").tag(false)
                        Text("History (\(appState.notificationHistory.count))").tag(true)
                    }
                    .pickerStyle(.segmented)
                    .labelsHidden()

                    if showHistoryTab && !appState.notificationHistory.isEmpty {
                        Button("Popout") {
                            openHistoryWindow()
                        }
                        .buttonStyle(.borderless)
                        .font(.caption)
                    }
                }

                ScrollView {
                    VStack(spacing: 6) {
                        if showHistoryTab {
                            ForEach(appState.notificationHistory.prefix(15)) { item in
                                HistoryRowView(item: item)
                            }
                        } else {
                            ForEach(appState.mirroredNotifications.prefix(5)) { notif in
                                NotificationRowView(
                                    notif: notif,
                                    onReply: { text in appState.sendQuickReply(notifId: notif.notifId, text: text) },
                                    onDismiss: { appState.dismissNotification(notifId: notif.notifId) }
                                )
                            }
                        }
                    }
                }
                .frame(maxHeight: 190)
            }

            Divider()

            // Footer
            HStack(spacing: 12) {
                Button {
                    openMainWindow()
                } label: {
                    Label("Open App", systemImage: "macwindow")
                }
                .buttonStyle(.borderless)
                .font(.caption2)

                Button {
                    openHistoryWindow()
                } label: {
                    Label("History (\(appState.notificationHistory.count))", systemImage: "clock.arrow.circlepath")
                }
                .buttonStyle(.borderless)
                .font(.caption2)

                Button {
                    openEventsWindow()
                } label: {
                    Label("Events", systemImage: "list.bullet.rectangle")
                }
                .buttonStyle(.borderless)
                .font(.caption2)

                Spacer()

                if appState.pairedDeviceName != nil || appState.isConnected {
                    Button("Unpair") {
                        appState.unpair()
                    }
                    .buttonStyle(.borderless)
                    .font(.caption2)
                    .foregroundStyle(.red)
                }

                Button("Quit") {
                    NSApplication.shared.terminate(nil)
                }
                .buttonStyle(.borderless)
                .font(.caption2)
                .keyboardShortcut("q")
            }
        }
        .padding(14)
        .frame(width: 348)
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
