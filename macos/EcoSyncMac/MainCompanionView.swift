import SwiftUI
import UniformTypeIdentifiers

enum CompanionTab: String, CaseIterable {
    case notifications
    case controls
    case settings
}

enum SettingsSection: String, CaseIterable, Identifiable {
    case myMac
    case sync
    case notifications
    case files
    case menubar

    var id: String { rawValue }
}

struct MainCompanionView: View {
    @Bindable var appState: AppState
    let openPairWindow: () -> Void
    let openEventsWindow: () -> Void

    @State private var showSidebar: Bool = true
    @State private var selectedTab: CompanionTab = .notifications
    @State private var selectedSettingsSection: SettingsSection = .myMac
    @State private var macNameDraft: String = ""
    @State private var portDraft: String = ""
    @State private var showHistoryInNotifTab: Bool = false
    @State private var showConnectionPopover: Bool = false
    @State private var showSoundPopover: Bool = false
    @State private var isEditingPhoneName: Bool = false
    @State private var phoneNameDraft: String = ""
    @State private var appSearchQuery: String = ""
    @State private var isDropTargeted: Bool = false

    var body: some View {
        HStack(spacing: 0) {
            if showSidebar {
                sidebarView
                    .frame(width: 272)
                    .background(Color(red: 0.145, green: 0.145, blue: 0.16))
                    .transition(.move(edge: .leading).combined(with: .opacity))
            }

            mainWorkspaceView
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(Color(red: 0.114, green: 0.114, blue: 0.125))
        }
        .preferredColorScheme(.dark)
        .frame(minWidth: 760, minHeight: 540)
        .animation(.spring(response: 0.28, dampingFraction: 0.86), value: showSidebar)
    }

    // MARK: - Left Sidebar (Device Card)

    private var sidebarView: some View {
        VStack(spacing: 12) {
            // Top controls row (leaves room for macOS traffic lights)
            HStack {
                Spacer()
                Button {
                    showSidebar.toggle()
                } label: {
                    Image(systemName: "sidebar.left")
                        .font(.system(size: 13, weight: .medium))
                        .frame(width: 28, height: 28)
                        .background(Color.white.opacity(0.08), in: Circle())
                        .overlay(Circle().strokeBorder(Color.white.opacity(0.14), lineWidth: 0.75))
                }
                .buttonStyle(.plain)
                .help("Hide Sidebar")
            }
            .padding(.top, 10)
            .padding(.horizontal, 14)

            if isEditingPhoneName {
                HStack(spacing: 6) {
                    TextField("Phone Name", text: $phoneNameDraft)
                        .textFieldStyle(.roundedBorder)
                        .controlSize(.small)
                        .onSubmit {
                            appState.customPhoneName = phoneNameDraft.trimmingCharacters(in: .whitespacesAndNewlines)
                            isEditingPhoneName = false
                        }
                    Button("Save") {
                        appState.customPhoneName = phoneNameDraft.trimmingCharacters(in: .whitespacesAndNewlines)
                        isEditingPhoneName = false
                    }
                    .buttonStyle(.borderedProminent)
                    .controlSize(.small)
                }
                .padding(.horizontal, 18)
            } else {
                HStack(spacing: 6) {
                    Text(appState.displayPhoneName)
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(.white.opacity(0.92))
                        .lineLimit(1)
                    Button {
                        phoneNameDraft = appState.customPhoneName.isEmpty ? appState.displayPhoneName : appState.customPhoneName
                        isEditingPhoneName = true
                    } label: {
                        Image(systemName: "pencil")
                            .font(.system(size: 11, weight: .medium))
                            .foregroundStyle(.white.opacity(0.5))
                    }
                    .buttonStyle(.plain)
                    .help("Rename Phone")
                }
            }

            phonePreviewCard
                .padding(.horizontal, 18)
                .padding(.bottom, 18)
        }
    }

    private var phonePreviewCard: some View {
        ZStack {
            if let wallpaper = appState.phoneWallpaperImage {
                Image(nsImage: wallpaper)
                    .resizable()
                    .scaledToFill()
                    .frame(minWidth: 0, maxWidth: .infinity, minHeight: 0, maxHeight: .infinity)
                    .overlay(
                        LinearGradient(
                            colors: [Color.black.opacity(0.28), Color.clear, Color.black.opacity(0.34)],
                            startPoint: .top,
                            endPoint: .bottom
                        )
                    )
            } else {
                // Scenic alpine-inspired fallback wallpaper until phone syncs its real wallpaper
                LinearGradient(
                    colors: [
                        Color(red: 0.23, green: 0.30, blue: 0.36),
                        Color(red: 0.18, green: 0.27, blue: 0.25),
                        Color(red: 0.28, green: 0.38, blue: 0.16),
                        Color(red: 0.10, green: 0.19, blue: 0.09),
                    ],
                    startPoint: .topLeading,
                    endPoint: .bottomTrailing
                )

                GeometryReader { geo in
                    Path { p in
                        let w = geo.size.width
                        let h = geo.size.height
                        p.move(to: CGPoint(x: 0, y: h * 0.44))
                        p.addLine(to: CGPoint(x: w * 0.28, y: h * 0.24))
                        p.addLine(to: CGPoint(x: w * 0.56, y: h * 0.38))
                        p.addLine(to: CGPoint(x: w * 0.84, y: h * 0.18))
                        p.addLine(to: CGPoint(x: w, y: h * 0.30))
                        p.addLine(to: CGPoint(x: w, y: h))
                        p.addLine(to: CGPoint(x: 0, y: h))
                        p.closeSubpath()
                    }
                    .fill(Color.black.opacity(0.24))
                }
            }

            VStack(spacing: 0) {
                // Top Glass Status Pill (clickable -> Connection Info Popover)
                Button {
                    showConnectionPopover.toggle()
                } label: {
                    let transferIcon: String = {
                        if let progress = appState.transferProgress {
                            return progress.isOutbound ? "arrow.up.doc.fill" : "arrow.down.doc.fill"
                        }
                        if appState.recentTransferBanner != nil {
                            return "checkmark.circle.fill"
                        }
                        return "tray.and.arrow.down"
                    }()
                    let transferTint: Color = {
                        if let progress = appState.transferProgress {
                            return progress.isOutbound ? .blue : .green
                        }
                        if appState.recentTransferBanner != nil {
                            return .green
                        }
                        return .white.opacity(0.9)
                    }()
                    HStack(spacing: 10) {
                        Image(systemName: appState.isConnected ? "wifi" : "wifi.slash")
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundStyle(appState.isConnected ? .white : .white.opacity(0.5))
                        Image(systemName: transferIcon)
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundStyle(transferTint)
                    }
                    .padding(.horizontal, 14)
                    .padding(.vertical, 7)
                    .background(.ultraThinMaterial, in: Capsule())
                    .overlay(Capsule().strokeBorder(Color.white.opacity(0.22), lineWidth: 0.75))
                }
                .buttonStyle(.plain)
                .padding(.top, 14)
                .popover(isPresented: $showConnectionPopover, arrowEdge: .bottom) {
                    connectionPopoverView
                }

                Spacer()

                // Live Stacked Lockscreen Clock, Transfer Toast, or Active Call Mini-Overlay
                Group {
                    if let call = appState.activeCall {
                        VStack(spacing: 6) {
                            Image(systemName: "phone.fill")
                                .font(.title2)
                                .foregroundStyle(.green)
                            Text(NotificationBridge.resolvedCallTitle(for: call, showCallerIdentity: appState.showCallerIdentity))
                                .font(.headline)
                                .foregroundStyle(.white)
                                .lineLimit(1)
                            if let connectedAt = call.callConnectedAtMs, call.callState == "active" {
                                TimelineView(.periodic(from: .now, by: 1.0)) { context in
                                    Text(CallDurationFormatter.format(since: connectedAt, now: context.date))
                                        .font(.subheadline.monospacedDigit().weight(.semibold))
                                        .foregroundStyle(.green)
                                }
                            } else {
                                let label = call.callState == "unknown" ? "Call" : (call.callState?.capitalized ?? "Ringing")
                                Text(label)
                                    .font(.caption)
                                    .foregroundStyle(.white.opacity(0.8))
                            }
                        }
                        .padding(14)
                        .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                    } else if let progress = appState.transferProgress {
                        let frac = progress.totalBytes > 0
                            ? min(max(Double(progress.bytesTransferred) / Double(progress.totalBytes), 0), 1)
                            : 0
                        VStack(spacing: 8) {
                            HStack(spacing: 8) {
                                Image(systemName: progress.isOutbound ? "arrow.up.circle.fill" : "arrow.down.circle.fill")
                                    .font(.title3)
                                    .foregroundStyle(progress.isOutbound ? .blue : .green)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(progress.isOutbound ? "Sending File" : "Receiving File")
                                        .font(.caption2.weight(.semibold))
                                        .foregroundStyle(.white.opacity(0.75))
                                    Text(progress.fileName)
                                        .font(.caption.weight(.semibold))
                                        .foregroundStyle(.white)
                                        .lineLimit(1)
                                }
                                Spacer(minLength: 0)
                                Text("\(Int(frac * 100))%")
                                    .font(.caption2.monospacedDigit().weight(.semibold))
                                    .foregroundStyle(.white.opacity(0.9))
                            }
                            ProgressView(value: frac)
                                .tint(progress.isOutbound ? .blue : .green)
                        }
                        .padding(12)
                        .frame(maxWidth: 204)
                        .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                        .overlay(RoundedRectangle(cornerRadius: 16, style: .continuous).strokeBorder(Color.white.opacity(0.22), lineWidth: 0.75))
                        .transition(.scale(scale: 0.9).combined(with: .opacity))
                    } else if let banner = appState.recentTransferBanner {
                        VStack(spacing: 8) {
                            HStack(spacing: 10) {
                                AirSyncTransferCheckBadge(isOutbound: banner.isOutbound, size: 32)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(banner.isOutbound ? "Sent File" : "Received File")
                                        .font(.caption2.weight(.semibold))
                                        .foregroundStyle(.white.opacity(0.75))
                                    Text(banner.fileName)
                                        .font(.caption.weight(.semibold))
                                        .foregroundStyle(.white)
                                        .lineLimit(1)
                                }
                                Spacer(minLength: 0)
                                Button {
                                    appState.dismissRecentTransferBanner()
                                } label: {
                                    Image(systemName: "xmark.circle.fill")
                                        .font(.caption)
                                        .foregroundStyle(.white.opacity(0.65))
                                }
                                .buttonStyle(.plain)
                            }
                            if banner.fileURL != nil {
                                Button("Reveal in Finder") {
                                    appState.revealRecentTransferFile()
                                }
                                .font(.caption2.weight(.semibold))
                                .buttonStyle(.borderedProminent)
                                .controlSize(.mini)
                            }
                        }
                        .padding(12)
                        .frame(maxWidth: 204)
                        .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                        .overlay(RoundedRectangle(cornerRadius: 16, style: .continuous).strokeBorder(Color.green.opacity(0.45), lineWidth: 1))
                        .transition(.asymmetric(insertion: .scale(scale: 0.85).combined(with: .opacity), removal: .opacity))
                    } else {
                        TimelineView(.periodic(from: .now, by: 15.0)) { context in
                            let comps = Calendar.current.dateComponents([.hour, .minute], from: context.date)
                            let hh = String(format: "%02d", comps.hour ?? 0)
                            let mm = String(format: "%02d", comps.minute ?? 0)
                            VStack(spacing: -14) {
                                Text(hh)
                                Text(mm)
                            }
                            .font(.system(size: 62, weight: .bold, design: .rounded))
                            .foregroundStyle(.white.opacity(0.32))
                            .shadow(color: .black.opacity(0.25), radius: 8, y: 3)
                        }
                    }
                }
                .animation(.spring(response: 0.36, dampingFraction: 0.72), value: appState.transferProgress?.transferId)
                .animation(.spring(response: 0.36, dampingFraction: 0.72), value: appState.recentTransferBanner?.id)

                Spacer()

                // 4 Quick Action Glass Circles
                HStack(spacing: 10) {
                    glassIconButton(
                        icon: "square.and.arrow.up",
                        isActive: false,
                        help: "Send File to Phone",
                        disabled: !appState.isConnected
                    ) {
                        appState.pickAndSendFile()
                    }

                    glassIconButton(
                        icon: "folder",
                        isActive: false,
                        help: "Open Downloads Folder",
                        disabled: false
                    ) {
                        if let url = FileManager.default.urls(for: .downloadsDirectory, in: .userDomainMask).first {
                            NSWorkspace.shared.open(url)
                        }
                    }

                    glassIconButton(
                        icon: appState.mirrorNotifications ? "bell.fill" : "bell",
                        isActive: appState.mirrorNotifications,
                        help: "Toggle Notification Mirroring",
                        disabled: false
                    ) {
                        appState.mirrorNotifications.toggle()
                    }

                    glassIconButton(
                        icon: appState.autoSyncClipboard ? "doc.on.clipboard.fill" : "doc.on.clipboard",
                        isActive: appState.autoSyncClipboard,
                        help: "Toggle Clipboard Auto-Sync",
                        disabled: false
                    ) {
                        appState.autoSyncClipboard.toggle()
                    }
                }
                .padding(.bottom, 10)

                // Bottom Battery & Sound Pill
                HStack(spacing: 10) {
                    HStack(spacing: 5) {
                        Image(systemName: appState.phoneIsCharging ? "battery.100percent.bolt" : "battery.75percent")
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundStyle(appState.phoneIsCharging ? .green : .white)
                        Text(appState.phoneBatteryPercent.map { "\($0)%" } ?? "--%")
                            .font(.system(size: 12, weight: .semibold, design: .rounded))
                            .monospacedDigit()
                            .foregroundStyle(.white)
                    }
                    .padding(.horizontal, 10)
                    .padding(.vertical, 6)
                    .background(Color.white.opacity(0.10), in: Capsule())

                    Button {
                        showSoundPopover.toggle()
                    } label: {
                        Image(systemName: appState.phoneMuted ? "speaker.slash.fill" : "speaker.wave.2.fill")
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundStyle(appState.phoneMuted ? .red : .white)
                            .frame(width: 36, height: 28)
                            .background(Color.white.opacity(0.10), in: Capsule())
                    }
                    .buttonStyle(.plain)
                    .help("Phone Sound Controls")
                    .popover(isPresented: $showSoundPopover, arrowEdge: .bottom) {
                        soundPopoverView
                    }
                }
                .padding(5)
                .background(.ultraThinMaterial, in: Capsule())
                .overlay(Capsule().strokeBorder(Color.white.opacity(0.20), lineWidth: 0.75))
                .padding(.bottom, 12)
            }
        }
        .clipShape(RoundedRectangle(cornerRadius: 28, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 28, style: .continuous)
                .strokeBorder(Color.white.opacity(0.16), lineWidth: 1)
        )
        .shadow(color: .black.opacity(0.35), radius: 14, y: 6)
    }

    private var soundPopoverView: some View {
        VStack(spacing: 10) {
            HStack(spacing: 10) {
                Button {
                    appState.setPhoneMuted(!appState.phoneMuted)
                } label: {
                    Image(systemName: appState.phoneMuted ? "speaker.slash.fill" : "speaker.fill")
                        .font(.system(size: 14))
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
                .frame(width: 170)
                .disabled(!appState.isConnected)

                Image(systemName: "speaker.wave.2.fill")
                    .font(.system(size: 14))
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
        .padding(14)
        .frame(width: 260)
    }

    private var connectionPopoverView: some View {
        let hostIP = appState.pairingHost ?? QRCodeGenerator.primaryWiFiIPv4() ?? "127.0.0.1"
        return VStack(alignment: .leading, spacing: 12) {
            HStack {
                Label("Device", systemImage: "iphone")
                    .font(.subheadline)
                Spacer()
                Text(appState.displayPhoneName)
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(.secondary)
            }

            HStack {
                Label("IP Address", systemImage: "wifi")
                    .font(.subheadline)
                Spacer()
                Text("\(hostIP):\(String(appState.boundPort))")
                    .font(.caption.monospacedDigit().weight(.semibold))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 4)
                    .background(Color.accentColor, in: Capsule())
            }

            HStack {
                Label("Clipboard Sync", systemImage: "doc.on.clipboard")
                    .font(.subheadline)
                Spacer()
                Toggle("", isOn: $appState.autoSyncClipboard)
                    .toggleStyle(.switch)
                    .labelsHidden()
            }

            HStack {
                Label("Notifications", systemImage: "bell")
                    .font(.subheadline)
                Spacer()
                Toggle("", isOn: $appState.mirrorNotifications)
                    .toggleStyle(.switch)
                    .labelsHidden()
            }

            Divider()

            HStack(spacing: 10) {
                Button {
                    showConnectionPopover = false
                    openPairWindow()
                } label: {
                    Label("Pair Device", systemImage: "qrcode")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.bordered)
                .disabled(!appState.isListenerReady)

                if appState.pairedDeviceName != nil || appState.isConnected {
                    Button {
                        showConnectionPopover = false
                        appState.unpair()
                    } label: {
                        Label("Unpair", systemImage: "iphone.slash")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(.blue)
                }
            }
        }
        .padding(14)
        .frame(width: 290)
    }

    private func glassIconButton(
        icon: String,
        isActive: Bool,
        help: String,
        disabled: Bool,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            Image(systemName: icon)
                .font(.system(size: 14, weight: .medium))
                .foregroundStyle(isActive ? Color.accentColor : Color.white.opacity(disabled ? 0.45 : 0.95))
                .frame(width: 36, height: 36)
                .background(.ultraThinMaterial, in: Circle())
                .overlay(
                    Circle().strokeBorder(
                        isActive ? Color.accentColor.opacity(0.75) : Color.white.opacity(0.22),
                        lineWidth: isActive ? 1.25 : 0.75
                    )
                )
        }
        .buttonStyle(.plain)
        .disabled(disabled)
        .help(help)
    }

    // MARK: - Right Main Workspace

    private var mainWorkspaceView: some View {
        VStack(spacing: 0) {
            // Top Floating Glass Tab Pill
            ZStack {
                if !showSidebar {
                    HStack {
                        Button {
                            showSidebar = true
                        } label: {
                            Image(systemName: "sidebar.left")
                                .font(.system(size: 13, weight: .medium))
                                .frame(width: 28, height: 28)
                                .background(Color.white.opacity(0.08), in: Circle())
                        }
                        .buttonStyle(.plain)
                        .padding(.leading, 76)
                        Spacer()
                    }
                }

                HStack(spacing: 4) {
                    topTabButton(.notifications, icon: "bell.fill", badge: !appState.mirroredNotifications.isEmpty)
                    topTabButton(.controls, icon: "square.grid.2x2", badge: false)
                    topTabButton(.settings, icon: "gearshape", badge: false)
                }
                .padding(4)
                .background(Color.white.opacity(0.07), in: Capsule())
                .overlay(Capsule().strokeBorder(Color.white.opacity(0.14), lineWidth: 0.75))
            }
            .padding(.top, 10)
            .padding(.bottom, 12)

            // Tab Content
            Group {
                switch selectedTab {
                case .notifications:
                    notificationsTabView
                case .controls:
                    controlsTabView
                case .settings:
                    settingsTabView
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }

    private func topTabButton(_ tab: CompanionTab, icon: String, badge: Bool) -> some View {
        let isSelected = selectedTab == tab
        return Button {
            selectedTab = tab
        } label: {
            ZStack(alignment: .topTrailing) {
                Image(systemName: icon)
                    .font(.system(size: 14, weight: .medium))
                    .foregroundStyle(isSelected ? .white : .white.opacity(0.55))
                    .frame(width: 34, height: 28)
                    .background(isSelected ? Color.white.opacity(0.14) : Color.clear, in: Capsule())
                if badge {
                    Circle()
                        .fill(Color.accentColor)
                        .frame(width: 6, height: 6)
                        .offset(x: -5, y: 4)
                }
            }
        }
        .buttonStyle(.plain)
    }

    // MARK: - Notifications Tab

    private var notificationsTabView: some View {
        Group {
            if appState.activeCall == nil && appState.mirroredNotifications.isEmpty && appState.notificationHistory.isEmpty {
                VStack(spacing: 12) {
                    Spacer()
                    Image(systemName: "bell.fill")
                        .font(.system(size: 56))
                        .foregroundStyle(Color.white.opacity(0.18))
                    Text("You're all caught up!")
                        .font(.system(size: 14, weight: .medium))
                        .foregroundStyle(.white.opacity(0.82))
                    Spacer()
                }
            } else {
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        if let call = appState.activeCall {
                            callCard(call)
                        }

                        HStack {
                            Picker("", selection: $showHistoryInNotifTab) {
                                Text("Active (\(appState.mirroredNotifications.count))").tag(false)
                                Text("History (\(appState.notificationHistory.count))").tag(true)
                            }
                            .pickerStyle(.segmented)
                            .labelsHidden()
                            .frame(maxWidth: 240)

                            Spacer()

                            if showHistoryInNotifTab && !appState.notificationHistory.isEmpty {
                                Button("Clear History") {
                                    appState.clearHistory()
                                }
                                .buttonStyle(.borderless)
                                .font(.caption)
                                .foregroundStyle(.secondary)
                            }
                        }

                        if showHistoryInNotifTab {
                            if appState.notificationHistory.isEmpty {
                                Text("No history yet.")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                                    .padding(.top, 8)
                            } else {
                                ForEach(appState.notificationHistory) { item in
                                    CompanionHistoryRow(item: item)
                                }
                            }
                        } else {
                            if appState.mirroredNotifications.isEmpty {
                                VStack(spacing: 8) {
                                    Image(systemName: "bell.fill")
                                        .font(.system(size: 32))
                                        .foregroundStyle(.white.opacity(0.2))
                                    Text("No active notifications")
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                }
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 36)
                            } else {
                                ForEach(appState.mirroredNotifications) { notif in
                                    CompanionNotificationRow(
                                        notif: notif,
                                        onReply: { text in appState.sendQuickReply(notifId: notif.notifId, text: text) },
                                        onDismiss: { appState.dismissNotification(notifId: notif.notifId) }
                                    )
                                }
                            }
                        }
                    }
                    .padding(24)
                }
            }
        }
    }

    private func callCard(_ call: NotifPostPayload) -> some View {
        let isEnding = call.callState == "ending"
        let isActive = call.callState == "active"
        let isDialing = call.callState == "dialing"
        let isConnecting = call.callState == "connecting"
        let isUnknown = call.callState == "unknown"
        return VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 12) {
                Image(systemName: isActive ? "phone.fill" : "phone.arrow.down.left.fill")
                    .font(.title3)
                    .foregroundStyle(isEnding ? .red : .green)
                VStack(alignment: .leading, spacing: 2) {
                    Text(NotificationBridge.resolvedCallTitle(for: call, showCallerIdentity: appState.showCallerIdentity))
                        .font(.headline)
                    if let connectedAt = call.callConnectedAtMs, (isActive || isEnding) {
                        TimelineView(.periodic(from: .now, by: 1.0)) { context in
                            Text("\(call.appName) · \(CallDurationFormatter.format(since: connectedAt, now: context.date))")
                                .font(.caption.monospacedDigit())
                                .foregroundStyle(isEnding ? .red : .green)
                        }
                    } else {
                        Text(isEnding ? "Ending…" : (isConnecting ? "Connecting…" : (isDialing ? "Dialing…" : (isUnknown ? "Call · \(call.appName)" : call.appName))))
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
                    .disabled(isEnding)
                } else if !isUnknown {
                    Button("Answer") {
                        appState.sendCallAction(notifId: call.notifId, action: "answer")
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(.green)
                    Button("Decline") {
                        appState.sendCallAction(notifId: call.notifId, action: "decline")
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(.red)
                }
            }
            if let status = appState.callStatusMessage, !status.isEmpty {
                Text(status)
                    .font(.caption)
                    .foregroundStyle(.red)
            }
        }
        .padding(14)
        .background((isEnding ? Color.red : Color.green).opacity(0.14), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
    }

    // MARK: - Apps Grid Tab (Middle Tab)

    private var filteredPhoneApps: [PhoneAppItem] {
        let q = appSearchQuery.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return appState.phoneApps }
        return appState.phoneApps.filter {
            $0.appName.localizedCaseInsensitiveContains(q) ||
                $0.packageName.localizedCaseInsensitiveContains(q)
        }
    }

    private var controlsTabView: some View {
        ZStack(alignment: .bottom) {
            if appState.phoneApps.isEmpty {
                VStack(spacing: 12) {
                    Spacer()
                    Image(systemName: "square.grid.2x2")
                        .font(.system(size: 48))
                        .foregroundStyle(Color.white.opacity(0.18))
                    Text(appState.isConnected ? "Loading phone apps…" : "Connect your phone to view apps")
                        .font(.system(size: 14, weight: .medium))
                        .foregroundStyle(.white.opacity(0.75))
                    Spacer()
                }
            } else {
                ScrollView {
                    LazyVGrid(
                        columns: [GridItem(.adaptive(minimum: 84, maximum: 96), spacing: 12)],
                        spacing: 12
                    ) {
                        ForEach(filteredPhoneApps) { app in
                            Button {
                                appState.launchPhoneApp(app.packageName)
                            } label: {
                                VStack(spacing: 7) {
                                    Group {
                                        if let icon = app.icon {
                                            Image(nsImage: icon)
                                                .resizable()
                                                .scaledToFit()
                                                .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                                        } else {
                                            RoundedRectangle(cornerRadius: 12, style: .continuous)
                                                .fill(Color.white.opacity(0.12))
                                                .overlay(
                                                    Image(systemName: "app.fill")
                                                        .font(.title2)
                                                        .foregroundStyle(.secondary)
                                                )
                                        }
                                    }
                                    .frame(width: 46, height: 46)

                                    Text(app.appName)
                                        .font(.system(size: 11, weight: .medium))
                                        .foregroundStyle(.white.opacity(0.9))
                                        .lineLimit(1)
                                        .truncationMode(.tail)
                                }
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 10)
                                .padding(.horizontal, 6)
                                .background(Color.white.opacity(0.06), in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                                .overlay(
                                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                                        .strokeBorder(Color.white.opacity(0.08), lineWidth: 0.75)
                                )
                            }
                            .buttonStyle(.plain)
                            .help("Open \(app.appName) on phone")
                        }
                    }
                    .padding(.horizontal, 20)
                    .padding(.top, 8)
                    .padding(.bottom, 72)
                }
            }

            // Floating Search Apps Bar + Launch Error Banner
            VStack(spacing: 8) {
                if let err = appState.launchAppError, !err.isEmpty {
                    HStack(spacing: 8) {
                        Image(systemName: "exclamationmark.triangle.fill")
                            .foregroundStyle(.orange)
                            .font(.caption)
                        Text(err)
                            .font(.caption)
                            .foregroundStyle(.white)
                            .lineLimit(2)
                        Button {
                            appState.launchAppError = nil
                        } label: {
                            Image(systemName: "xmark.circle.fill")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        .buttonStyle(.plain)
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 8)
                    .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).strokeBorder(Color.orange.opacity(0.35), lineWidth: 0.75))
                }

                HStack(spacing: 8) {
                    Image(systemName: "magnifyingglass")
                        .font(.system(size: 12, weight: .medium))
                        .foregroundStyle(.secondary)
                    TextField("Search Apps", text: $appSearchQuery)
                        .textFieldStyle(.plain)
                        .font(.system(size: 13))
                    if !appSearchQuery.isEmpty {
                        Button {
                            appSearchQuery = ""
                        } label: {
                            Image(systemName: "xmark.circle.fill")
                                .font(.system(size: 12))
                                .foregroundStyle(.secondary)
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .frame(width: 240)
                .background(.ultraThinMaterial, in: Capsule())
                .overlay(Capsule().strokeBorder(Color.white.opacity(0.16), lineWidth: 0.75))
                .shadow(color: .black.opacity(0.3), radius: 10, y: 4)
            }
            .padding(.bottom, 16)
        }
    }

    // MARK: - Settings Tab

    private var settingsTabView: some View {
        HStack(spacing: 0) {
            // Left Settings Sidebar
            VStack(alignment: .leading, spacing: 6) {
                Text("Settings")
                    .font(.system(size: 20, weight: .bold))
                    .padding(.horizontal, 10)
                    .padding(.bottom, 8)

                settingsNavRow(
                    section: .myMac,
                    icon: "laptopcomputer",
                    title: "My Mac",
                    subtitle: appState.displayMacName
                )
                settingsNavRow(
                    section: .sync,
                    icon: "arrow.triangle.2.circlepath",
                    title: "Sync",
                    subtitle: nil
                )
                settingsNavRow(
                    section: .notifications,
                    icon: "bell.fill",
                    title: "Notifications & Alerts",
                    subtitle: nil
                )
                settingsNavRow(
                    section: .files,
                    icon: "tray.and.arrow.down.fill",
                    title: "Quick Share & Files",
                    subtitle: nil
                )
                settingsNavRow(
                    section: .menubar,
                    icon: "menubar.rectangle",
                    title: "Menubar & Events",
                    subtitle: nil
                )

                Spacer()

                Divider()
                    .padding(.vertical, 4)
                VStack(alignment: .leading, spacing: 2) {
                    Text("About EcoSync")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.secondary)
                    Text("v\(BuildInfo.version) (\(BuildInfo.gitSha))")
                        .font(.caption2.monospaced())
                        .foregroundStyle(.tertiary)
                }
                .padding(.horizontal, 10)
            }
            .padding(14)
            .frame(width: 220)
            .background(Color.white.opacity(0.03))

            Divider()

            // Right Settings Detail Pane
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    switch selectedSettingsSection {
                    case .myMac:
                        myMacSettingsPane
                    case .sync:
                        syncSettingsPane
                    case .notifications:
                        notificationsSettingsPane
                    case .files:
                        filesSettingsPane
                    case .menubar:
                        menubarSettingsPane
                    }
                }
                .padding(24)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .onAppear {
            macNameDraft = appState.customMacName.isEmpty ? appState.displayMacName : appState.customMacName
            portDraft = String(appState.preferredServerPort)
        }
    }

    private func settingsNavRow(
        section: SettingsSection,
        icon: String,
        title: String,
        subtitle: String?
    ) -> some View {
        let isSelected = selectedSettingsSection == section
        return Button {
            selectedSettingsSection = section
        } label: {
            HStack(spacing: 10) {
                RoundedRectangle(cornerRadius: 6, style: .continuous)
                    .fill(Color.accentColor)
                    .frame(width: 24, height: 24)
                    .overlay(
                        Image(systemName: icon)
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundStyle(.white)
                    )
                VStack(alignment: .leading, spacing: 1) {
                    Text(title)
                        .font(.system(size: 13, weight: isSelected ? .semibold : .medium))
                        .foregroundStyle(.white)
                    if let subtitle {
                        Text(subtitle)
                            .font(.caption2)
                            .foregroundStyle(.white.opacity(0.65))
                            .lineLimit(1)
                    }
                }
                Spacer()
            }
            .padding(.horizontal, 10)
            .padding(.vertical, 8)
            .background(
                isSelected ? Color.accentColor.opacity(0.32) : Color.clear,
                in: RoundedRectangle(cornerRadius: 10, style: .continuous)
            )
        }
        .buttonStyle(.plain)
    }

    private var myMacSettingsPane: some View {
        let hostIP = appState.pairingHost ?? QRCodeGenerator.primaryWiFiIPv4() ?? "127.0.0.1"
        return VStack(alignment: .leading, spacing: 18) {
            Label("Device Name", systemImage: "iphone")
                .font(.caption.weight(.semibold))
                .foregroundStyle(.secondary)

            HStack(spacing: 16) {
                Image(systemName: "laptopcomputer")
                    .font(.system(size: 36))
                    .foregroundStyle(.white.opacity(0.9))
                VStack(alignment: .leading, spacing: 8) {
                    Label("Rename your Mac", systemImage: "pencil")
                        .font(.subheadline.weight(.medium))
                    TextField("Mac Name", text: $macNameDraft)
                        .textFieldStyle(.roundedBorder)
                }
            }
            .padding(16)
            .background(Color.white.opacity(0.05), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).strokeBorder(Color.white.opacity(0.1), lineWidth: 1))

            Label("Connection Mode", systemImage: "antenna.radiowaves.left.and.right")
                .font(.caption.weight(.semibold))
                .foregroundStyle(.secondary)

            VStack(alignment: .leading, spacing: 8) {
                Picker("", selection: $appState.connectionMode) {
                    Text("Network").tag("network")
                    Text("Dynamic").tag("dynamic")
                    Text("Nearby").tag("nearby")
                }
                .pickerStyle(.segmented)
                .labelsHidden()
                .frame(maxWidth: 260)

                Text(connectionModeDescription)
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(16)
            .background(Color.white.opacity(0.05), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).strokeBorder(Color.white.opacity(0.1), lineWidth: 1))

            Label("Server Configuration", systemImage: "server.rack")
                .font(.caption.weight(.semibold))
                .foregroundStyle(.secondary)

            VStack(spacing: 12) {
                HStack {
                    Label("Network adapter", systemImage: "desktopcomputer")
                    Spacer()
                    Picker("", selection: $appState.networkAdapter) {
                        Text("Auto").tag("auto")
                        Text("Wi-Fi (en0)").tag("en0")
                    }
                    .labelsHidden()
                    .frame(width: 125)
                }
                Divider()
                HStack {
                    Label("IP address", systemImage: "wifi")
                    Spacer()
                    Text(hostIP)
                        .font(.subheadline.monospacedDigit())
                        .foregroundStyle(.secondary)
                }
                Divider()
                HStack {
                    Label("Server port", systemImage: "network")
                    Spacer()
                    TextField("8765", text: $portDraft)
                        .textFieldStyle(.roundedBorder)
                        .frame(width: 90)
                        .multilineTextAlignment(.trailing)
                }
            }
            .padding(16)
            .background(Color.white.opacity(0.05), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).strokeBorder(Color.white.opacity(0.1), lineWidth: 1))

            HStack {
                Spacer()
                Button {
                    appState.saveAndRestartServer(macName: macNameDraft, portText: portDraft)
                } label: {
                    Label("Save and Restart the Server", systemImage: "arrow.clockwise.circle")
                }
                .buttonStyle(.bordered)
                .controlSize(.regular)
            }

            Label("Nearby", systemImage: "dot.radiowaves.left.and.right")
                .font(.caption.weight(.semibold))
                .foregroundStyle(.secondary)

            VStack(spacing: 12) {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Auto-connect Wi-Fi")
                            .font(.subheadline.weight(.medium))
                        Text("Automatically accept known paired devices over local Wi-Fi")
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                    }
                    Spacer()
                    Toggle("", isOn: $appState.autoConnectWifi)
                        .toggleStyle(.switch)
                        .labelsHidden()
                }
                Divider()
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Auto-advertise Bonjour")
                            .font(.subheadline.weight(.medium))
                        Text("Publish _ecosync._tcp when network changes or Mac wakes")
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                    }
                    Spacer()
                    Toggle("", isOn: $appState.autoSwitchNearby)
                        .toggleStyle(.switch)
                        .labelsHidden()
                }
            }
            .padding(16)
            .background(Color.white.opacity(0.05), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).strokeBorder(Color.white.opacity(0.1), lineWidth: 1))
        }
    }

    private var connectionModeDescription: String {
        switch appState.connectionMode {
        case "dynamic":
            return "Automatically restarts listener and updates Bonjour when Wi-Fi IP changes."
        case "nearby":
            return "Prioritizes Bonjour _ecosync._tcp proximity discovery on the local network."
        default:
            return "Uses local area network only (TLS 1.3 WebSocket + Bonjour)."
        }
    }

    private var syncSettingsPane: some View {
        VStack(alignment: .leading, spacing: 18) {
            HStack {
                Label("Connection & Discovery", systemImage: "antenna.radiowaves.left.and.right")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.secondary)
                Spacer()
                Button {
                    openPairWindow()
                } label: {
                    Label("New device?", systemImage: "qrcode")
                }
                .buttonStyle(.bordered)
                .controlSize(.small)
                .disabled(!appState.isListenerReady)
            }

            VStack(spacing: 12) {
                HStack {
                    Label("Phone name", systemImage: "iphone")
                    Spacer()
                    TextField("Custom Phone Name", text: $appState.customPhoneName)
                        .textFieldStyle(.roundedBorder)
                        .frame(width: 190)
                    if !appState.customPhoneName.isEmpty {
                        Button("Reset") { appState.customPhoneName = "" }
                            .buttonStyle(.bordered)
                            .controlSize(.small)
                    }
                }
                Divider()
                HStack {
                    Label("Fallback to mDNS (_ecosync._tcp)", systemImage: "bonjour")
                    Spacer()
                    Toggle("", isOn: $appState.fallbackMdns)
                        .toggleStyle(.switch)
                        .labelsHidden()
                }
                Divider()
                HStack {
                    Label("Auto-reconnect on Wi-Fi", systemImage: "wifi")
                    Spacer()
                    Toggle("", isOn: $appState.autoConnectWifi)
                        .toggleStyle(.switch)
                        .labelsHidden()
                }
                Divider()
                HStack {
                    Label("Suppress failed messages", systemImage: "bell.slash")
                    Spacer()
                    Toggle("", isOn: $appState.suppressFailedMessages)
                        .toggleStyle(.switch)
                        .labelsHidden()
                }
                if appState.pairedDeviceName != nil || appState.isConnected {
                    Divider()
                    HStack {
                        Label("Paired device", systemImage: "link")
                        Spacer()
                        Button("Unpair Device", role: .destructive) {
                            appState.unpair()
                        }
                        .buttonStyle(.bordered)
                        .tint(.red)
                        .controlSize(.small)
                    }
                }
            }
            .padding(16)
            .background(Color.white.opacity(0.05), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).strokeBorder(Color.white.opacity(0.1), lineWidth: 1))

            Label("Clipboard Sync", systemImage: "doc.on.clipboard")
                .font(.caption.weight(.semibold))
                .foregroundStyle(.secondary)

            VStack(spacing: 12) {
                HStack {
                    Label("Sync clipboard", systemImage: "doc.on.clipboard")
                    Spacer()
                    Toggle("", isOn: $appState.autoSyncClipboard)
                        .toggleStyle(.switch)
                        .labelsHidden()
                }
                Divider()
                HStack {
                    Label("Auto-open shared links", systemImage: "link")
                    Spacer()
                    Toggle("", isOn: $appState.autoOpenSharedLinks)
                        .toggleStyle(.switch)
                        .labelsHidden()
                }
            }
            .padding(16)
            .background(Color.white.opacity(0.05), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).strokeBorder(Color.white.opacity(0.1), lineWidth: 1))

            Label("Device & Wallpaper", systemImage: "battery.100percent")
                .font(.caption.weight(.semibold))
                .foregroundStyle(.secondary)

            VStack(spacing: 12) {
                HStack {
                    Label("Sync battery & sound state", systemImage: "speaker.wave.2")
                    Spacer()
                    Toggle("", isOn: $appState.syncBatteryAndSound)
                        .toggleStyle(.switch)
                        .labelsHidden()
                }
                Divider()
                HStack {
                    Label("Show phone wallpaper", systemImage: "photo")
                    Spacer()
                    Toggle("", isOn: $appState.syncPhoneWallpaper)
                        .toggleStyle(.switch)
                        .labelsHidden()
                }
            }
            .padding(16)
            .background(Color.white.opacity(0.05), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).strokeBorder(Color.white.opacity(0.1), lineWidth: 1))

            Label("Remote Controls", systemImage: "slider.horizontal.3")
                .font(.caption.weight(.semibold))
                .foregroundStyle(.secondary)

            HStack {
                Label("Accessibility permission", systemImage: "hand.raised")
                Spacer()
                Button {
                    if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility") {
                        NSWorkspace.shared.open(url)
                    }
                } label: {
                    Label("Configure", systemImage: "gearshape")
                }
                .buttonStyle(.bordered)
                .controlSize(.small)
            }
            .padding(16)
            .background(Color.white.opacity(0.05), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).strokeBorder(Color.white.opacity(0.1), lineWidth: 1))
        }
    }

    private var notificationsSettingsPane: some View {
        VStack(alignment: .leading, spacing: 18) {
            Label("Notifications Sync", systemImage: "bell.badge")
                .font(.caption.weight(.semibold))
                .foregroundStyle(.secondary)

            VStack(spacing: 12) {
                HStack {
                    Label("Mirror notifications & calls", systemImage: "bell")
                    Spacer()
                    Toggle("", isOn: $appState.mirrorNotifications)
                        .toggleStyle(.switch)
                        .labelsHidden()
                }
                Divider()
                HStack {
                    Label("Sync notification dismissals", systemImage: "bell.slash")
                    Spacer()
                    Toggle("", isOn: $appState.syncNotifDismissals)
                        .toggleStyle(.switch)
                        .labelsHidden()
                }
                Divider()
                HStack {
                    Label("Hide message content", systemImage: "eye.slash")
                    Spacer()
                    Toggle("", isOn: $appState.hideMessageContent)
                        .toggleStyle(.switch)
                        .labelsHidden()
                }
                Divider()
                HStack {
                    HStack(spacing: 6) {
                        Label("Open app on notification click", systemImage: "arrow.up.forward.app")
                        Text("BETA")
                            .font(.system(size: 9, weight: .bold))
                            .foregroundStyle(.orange)
                            .padding(.horizontal, 5)
                            .padding(.vertical, 2)
                            .background(Color.orange.opacity(0.18), in: RoundedRectangle(cornerRadius: 4))
                    }
                    Spacer()
                    Toggle("", isOn: $appState.openAppOnNotifClick)
                        .toggleStyle(.switch)
                        .labelsHidden()
                }
                Divider()
                HStack {
                    Label("Notification display", systemImage: "bell")
                    Spacer()
                    Picker("", selection: $appState.systemNotifMode) {
                        Text("Default").tag("default")
                        Text("HUD Only").tag("hud_only")
                        Text("System Only").tag("system_only")
                    }
                    .labelsHidden()
                    .frame(width: 145)
                }
                Divider()
                HStack(spacing: 8) {
                    Label("Notification sound", systemImage: "speaker.wave.1")
                    Spacer()
                    Picker("", selection: $appState.notificationSound) {
                        Text("Default").tag(SoundCatalog.defaultSelectionId)
                        if !appState.availableSystemSounds.isEmpty {
                            Divider()
                            ForEach(appState.availableSystemSounds) { option in
                                Text(option.title).tag(option.path)
                            }
                        }
                    }
                    .labelsHidden()
                    .frame(width: 145)
                    soundPreviewButton(
                        isPlaying: false,
                        helpText: "Test Notification Sound"
                    ) {
                        appState.testNotificationSound()
                    }
                    Toggle("", isOn: $appState.playNotificationSound)
                        .toggleStyle(.switch)
                        .labelsHidden()
                }
            }
            .padding(16)
            .background(Color.white.opacity(0.05), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).strokeBorder(Color.white.opacity(0.1), lineWidth: 1))

            if let audioWarning = appState.macAudioWarning {
                HStack(spacing: 10) {
                    Image(systemName: "speaker.slash.fill")
                        .foregroundStyle(.orange)
                    Text(audioWarning)
                        .font(.caption)
                        .foregroundStyle(.orange)
                        .fixedSize(horizontal: false, vertical: true)
                    Spacer()
                }
                .padding(12)
                .background(Color.orange.opacity(0.12), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).strokeBorder(Color.orange.opacity(0.35), lineWidth: 1))
            }

            Label("Call Alerts", systemImage: "phone")
                .font(.caption.weight(.semibold))
                .foregroundStyle(.secondary)

            VStack(spacing: 12) {
                HStack {
                    Label("Call alert", systemImage: "phone.arrow.down.left")
                    Spacer()
                    Picker("", selection: $appState.callAlertMode) {
                        Text("Pop-up").tag("popup")
                        Text("Banner Only").tag("banner")
                        Text("Off").tag("off")
                    }
                    .labelsHidden()
                    .frame(width: 145)
                }
                Divider()
                HStack {
                    Label("Ring for calls", systemImage: "speaker.wave.2")
                    Spacer()
                    Toggle("", isOn: $appState.ringForCalls)
                        .toggleStyle(.switch)
                        .labelsHidden()
                }
                Divider()
                HStack(spacing: 8) {
                    Label("Ringtone", systemImage: "music.note")
                    Spacer()
                    Picker("", selection: $appState.callRingtone) {
                        Text("Default").tag(SoundCatalog.defaultSelectionId)
                        if !appState.availableRingtones.isEmpty {
                            Divider()
                            ForEach(appState.availableRingtones) { option in
                                Text(option.title).tag(option.path)
                            }
                        }
                        if !appState.availableSystemSounds.isEmpty {
                            Divider()
                            ForEach(appState.availableSystemSounds) { option in
                                Text(option.title).tag(option.path)
                            }
                        }
                    }
                    .labelsHidden()
                    .frame(width: 165)
                    soundPreviewButton(
                        isPlaying: appState.isTestRinging,
                        helpText: appState.isTestRinging ? "Stop Ring" : "Test Ring"
                    ) {
                        appState.testCallRing()
                    }
                }
                Divider()
                HStack {
                    Label("Show caller name and number", systemImage: "person.text.rectangle")
                    Spacer()
                    Toggle("", isOn: $appState.showCallerIdentity)
                        .toggleStyle(.switch)
                        .labelsHidden()
                }
            }
            .padding(16)
            .background(Color.white.opacity(0.05), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).strokeBorder(Color.white.opacity(0.1), lineWidth: 1))
            .onAppear {
                appState.refreshMacAudioWarning()
            }

            HStack {
                Label("App notifications", systemImage: "app.badge")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.secondary)
                Spacer()
                if !appState.mutedNotifPackages.isEmpty {
                    Button("Enable All") {
                        appState.mutedNotifPackages.removeAll()
                    }
                    .buttonStyle(.borderless)
                    .font(.caption)
                }
            }

            VStack(spacing: 0) {
                if appState.phoneApps.isEmpty {
                    Text(appState.isConnected ? "Loading phone apps…" : "Connect your phone to configure per-app notifications.")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(16)
                } else {
                    ForEach(Array(appState.phoneApps.enumerated()), id: \.element.id) { index, app in
                        HStack(spacing: 12) {
                            Group {
                                if let icon = app.icon {
                                    Image(nsImage: icon)
                                        .resizable()
                                        .scaledToFit()
                                        .clipShape(RoundedRectangle(cornerRadius: 6, style: .continuous))
                                } else {
                                    RoundedRectangle(cornerRadius: 6, style: .continuous)
                                        .fill(Color.white.opacity(0.12))
                                        .overlay(Image(systemName: "app.fill").font(.caption).foregroundStyle(.secondary))
                                }
                            }
                            .frame(width: 24, height: 24)

                            Text(app.appName)
                                .font(.subheadline)
                                .lineLimit(1)

                            Spacer()

                            Toggle(
                                "",
                                isOn: Binding(
                                    get: { appState.isAppNotificationEnabled(app.packageName) },
                                    set: { appState.setAppNotificationEnabled(app.packageName, enabled: $0) }
                                )
                            )
                            .toggleStyle(.switch)
                            .labelsHidden()
                        }
                        .padding(.horizontal, 16)
                        .padding(.vertical, 10)

                        if index < appState.phoneApps.count - 1 {
                            Divider()
                                .padding(.leading, 52)
                        }
                    }
                }
            }
            .background(Color.white.opacity(0.05), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).strokeBorder(Color.white.opacity(0.1), lineWidth: 1))
        }
    }

    private func soundPreviewButton(
        isPlaying: Bool,
        helpText: String,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            Image(systemName: isPlaying ? "stop.circle.fill" : "play.circle")
                .font(.system(size: 16))
                .foregroundStyle(isPlaying ? Color.accentColor : Color.secondary)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(helpText)
        .help(helpText)
    }

    private var filesSettingsPane: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text("Quick Share & Files")
                .font(.headline)

            VStack(alignment: .leading, spacing: 12) {
                HStack {
                    Button("Send File to Phone…") {
                        appState.pickAndSendFile()
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(!appState.isConnected)

                    Button("Open Downloads Folder") {
                        if let url = FileManager.default.urls(for: .downloadsDirectory, in: .userDomainMask).first {
                            NSWorkspace.shared.open(url)
                        }
                    }
                    .buttonStyle(.bordered)
                }
                if let last = appState.lastReceivedFileName {
                    Text("Last received: \(last)")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
            .padding(16)
            .background(Color.white.opacity(0.05), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).strokeBorder(Color.white.opacity(0.1), lineWidth: 1))
        }
    }

    private var menubarSettingsPane: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text("Menubar & Events")
                .font(.headline)

            VStack(alignment: .leading, spacing: 12) {
                Text("Menu bar displays \(appState.displayPhoneName) and live phone battery percentage while connected.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                Button("Open Event Log Window") {
                    openEventsWindow()
                }
                .buttonStyle(.bordered)
            }
            .padding(16)
            .background(Color.white.opacity(0.05), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).strokeBorder(Color.white.opacity(0.1), lineWidth: 1))
        }
    }
}

private struct CompanionNotificationRow: View {
    let notif: NotifPostPayload
    let onReply: (String) -> Void
    let onDismiss: () -> Void
    @State private var replyText = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(notif.appName)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.secondary)
                Spacer()
                Button(action: onDismiss) {
                    Image(systemName: "xmark")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                .buttonStyle(.plain)
            }
            if !notif.title.isEmpty {
                Text(notif.title)
                    .font(.subheadline.weight(.semibold))
            }
            if !notif.text.isEmpty {
                Text(notif.text)
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            if notif.canReply {
                HStack(spacing: 8) {
                    TextField(notif.replyLabel ?? "Reply…", text: $replyText)
                        .textFieldStyle(.roundedBorder)
                        .onSubmit {
                            let t = replyText.trimmingCharacters(in: .whitespacesAndNewlines)
                            guard !t.isEmpty else { return }
                            onReply(t)
                            replyText = ""
                        }
                    Button("Send") {
                        let t = replyText.trimmingCharacters(in: .whitespacesAndNewlines)
                        guard !t.isEmpty else { return }
                        onReply(t)
                        replyText = ""
                    }
                    .buttonStyle(.borderedProminent)
                    .controlSize(.small)
                    .disabled(replyText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
        }
        .padding(12)
        .background(Color.white.opacity(0.05), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).strokeBorder(Color.white.opacity(0.08), lineWidth: 1))
    }
}

private struct CompanionHistoryRow: View {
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
                    .font(.caption)
                    .foregroundStyle(badgeColor)
                Text(item.appName)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.secondary)
                Spacer()
                if let badge = item.outcomeBadge {
                    Text(badge)
                        .font(.caption2.weight(.semibold))
                        .padding(.horizontal, 7)
                        .padding(.vertical, 2)
                        .background(badgeColor.opacity(0.18), in: Capsule())
                        .foregroundStyle(badgeColor)
                }
                Text(Self.timeFmt.string(from: item.timestamp))
                    .font(.caption2)
                    .foregroundStyle(.tertiary)
            }
            if !item.title.isEmpty {
                Text(item.title)
                    .font(.subheadline.weight(.semibold))
            }
            if !item.body.isEmpty {
                Text(item.body)
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
        .padding(12)
        .background(Color.white.opacity(0.05), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).strokeBorder(Color.white.opacity(0.08), lineWidth: 1))
    }
}
