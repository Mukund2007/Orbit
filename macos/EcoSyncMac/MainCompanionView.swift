import SwiftUI
import UniformTypeIdentifiers

enum CompanionTab: String, CaseIterable {
    case home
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
    @State private var previewWallpaper = false
    @State private var selectedTab: CompanionTab = .home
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
                    .background(SyncPalette.panel)
                    .transition(.move(edge: .leading).combined(with: .opacity))
            }

            mainWorkspaceView
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(SyncPalette.ink)
        }
        .preferredColorScheme(.dark)
        .frame(minWidth: 840, minHeight: 580)
        .animation(.spring(response: 0.28, dampingFraction: 0.86), value: showSidebar)
    }

    // MARK: - Left Sidebar (Device Card)

    private var sidebarView: some View {
        VStack(spacing: 12) {
            HStack(spacing: 6) {
                Spacer()
                Image(systemName: "waveform.path").foregroundStyle(SyncPalette.mint)
                Text("Orbit").font(.system(size: 15, weight: .bold, design: .rounded))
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
            .padding(.top, 24)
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
            } else if selectedTab != .home {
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
            if appState.syncPhoneWallpaper, let wallpaper = appState.phoneWallpaperImage {
                GeometryReader { bounds in
                    Image(nsImage: wallpaper)
                        .resizable().scaledToFill()
                        .frame(width: bounds.size.width, height: bounds.size.height)
                        .clipped()
                        .overlay(LinearGradient(colors: [.black.opacity(0.30), .clear, .clear, .black.opacity(0.40)],
                                                startPoint: .top, endPoint: .bottom))
                }
            } else {
                LinearGradient(colors: [Color(red: 0.06, green: 0.11, blue: 0.21),
                                        Color(red: 0.08, green: 0.30, blue: 0.39), .indigo.opacity(0.6)],
                               startPoint: .topLeading, endPoint: .bottomTrailing)
            }

            VStack(spacing: 0) {
                // Top Glass Status Pill (clickable -> Connection Info Popover)
                Button {
                    showConnectionPopover.toggle()
                } label: {
                    HStack(spacing: 7) {
                        Circle().fill(appState.isConnected ? Color.mint : Color.orange).frame(width: 7, height: 7)
                        Text(appState.isConnected ? "Connected" : "Offline")
                            .font(.system(size: 12, weight: .semibold))
                        Image(systemName: "chevron.down").font(.caption2)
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
                    } else if !appState.isConnected && selectedTab == .home {
                        Image(systemName: "iphone.radiowaves.left.and.right")
                            .font(.system(size: 44, weight: .thin))
                            .foregroundStyle(SyncPalette.mint)
                    } else if !appState.isConnected {
                        VStack(spacing: 12) {
                            Image(systemName: "dot.radiowaves.left.and.right")
                                .font(.system(size: 30, weight: .medium))
                                .foregroundStyle(.cyan)
                                .padding(12).background(.white.opacity(0.1), in: Circle())
                            if let phone = appState.pairedDeviceName {
                                Text(phone).font(.headline).lineLimit(1)
                                Text("Waiting for your phone").font(.caption).foregroundStyle(.white.opacity(0.8))
                                Button("Nearby phones") { showConnectionPopover = true }.buttonStyle(.bordered)
                            } else {
                                Text("Connect your phone").font(.headline)
                                Button("Show code", action: openPairWindow)
                                    .buttonStyle(.borderedProminent)
                                    .disabled(!appState.isListenerReady)
                            }
                        }
                        .foregroundStyle(.white)
                        .padding(12)
                    } else {
                        if appState.syncPhoneWallpaper && appState.wallpaperSource == "system" {
                            Button { previewWallpaper = true } label: {
                                Color.clear.frame(maxWidth: .infinity, minHeight: 120).contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .help("View full wallpaper")
                            .accessibilityLabel("View full wallpaper")
                        } else {
                            Text(Date.now, style: .time)
                                .font(.system(size: 33, weight: .medium, design: .rounded))
                                .foregroundStyle(.white)
                                .shadow(radius: 4)
                        }
                    }
                }
                .animation(.spring(response: 0.36, dampingFraction: 0.72), value: appState.transferProgress?.transferId)
                .animation(.spring(response: 0.36, dampingFraction: 0.72), value: appState.recentTransferBanner?.id)

                Spacer()

                if selectedTab != .home {
                    sidebarActions
                }

                // Bottom Battery & Sound Pill
                if appState.isConnected {
                    phoneStatus
                }
            }
        }
        .clipShape(RoundedRectangle(cornerRadius: 28, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 28, style: .continuous)
                .strokeBorder(Color.white.opacity(0.16), lineWidth: 1)
        )
        .shadow(color: .black.opacity(0.24), radius: 12, y: 5)
        .sheet(isPresented: $previewWallpaper) {
            if let image = appState.phoneWallpaperImage {
                VStack(spacing: 12) {
                    Image(nsImage: image).resizable().scaledToFit()
                        .frame(maxWidth: 360, maxHeight: 580)
                        .clipShape(RoundedRectangle(cornerRadius: 16))
                    Button("Done") { previewWallpaper = false }.keyboardShortcut(.cancelAction)
                }
                .padding(16)
            }
        }
    }
    private var sidebarActions: some View {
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

    }

    private var phoneStatus: some View {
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

    private var nearbyPhoneList: some View {
        VStack(alignment: .leading, spacing: 9) {
            HStack {
                Label("Nearby phones", systemImage: "dot.radiowaves.left.and.right")
                    .font(.subheadline.weight(.semibold))
                Spacer()
                Button("Rescan") { appState.scanNearbyPhones() }
                    .controlSize(.small)
            }
            if let message = appState.nearbyError ?? appState.nearbyMessage {
                Text(message).font(.caption).foregroundStyle(.secondary)
            } else if appState.nearbyPhones.isEmpty {
                Text("Open Orbit on Android and turn on “Visible to nearby Macs”.")
                    .font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            }
            if !appState.nearbyPhones.isEmpty {
                ScrollView {
                    VStack(spacing: 6) {
                        ForEach(appState.nearbyPhones.keys.sorted(), id: \.self) { name in
                            HStack {
                                Image(systemName: "iphone")
                                Text(name).lineLimit(1).truncationMode(.middle)
                                Spacer()
                                if appState.isConnected && appState.connectedNearbyName == name {
                                    Text("Connected").foregroundStyle(.green)
                                } else {
                                    if !appState.isConnected && appState.pairedDeviceName != nil {
                                        Button("Reconnect") { appState.requestReconnect(name) }
                                            .help("Ask this phone to retry its saved Mac")
                                    }
                                    Button("Show code") {
                                        showConnectionPopover = false
                                        openPairWindow()
                                    }
                                    .disabled(!appState.isListenerReady)
                                }
                            }
                            .font(.caption)
                            .controlSize(.small)
                            .frame(height: 26)
                        }
                    }
                }
                .frame(height: CGFloat(min(4, appState.nearbyPhones.count)) * 32)
            }
        }
    }

    private var connectionPopoverView: some View {
        VStack(alignment: .leading, spacing: 14) {
            Label(appState.displayPhoneName, systemImage: "iphone").font(.headline)
            nearbyPhoneList
            if appState.pairedDeviceName == nil && appState.nearbyPhones.isEmpty {
                Button("Show pairing code") {
                    showConnectionPopover = false
                    openPairWindow()
                }.disabled(!appState.isListenerReady)
            }
        }
        .padding(14)
        .frame(width: 340)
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
                    topTabButton(.home, icon: "house.fill", badge: false)
                    topTabButton(.notifications, icon: "bell.fill", badge: !appState.mirroredNotifications.isEmpty)
                    topTabButton(.controls, icon: "square.grid.2x2", badge: false)
                    topTabButton(.settings, icon: "gearshape", badge: false)
                }
                .padding(4)
                .background(Color.white.opacity(0.04), in: Capsule())
                .overlay(Capsule().strokeBorder(Color.white.opacity(0.14), lineWidth: 0.75))
            }
            .padding(.top, 20)
            .padding(.bottom, 12)

            // Tab Content
            Group {
                switch selectedTab {
                case .home: overview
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
        let title = tab == .controls ? "Apps" : tab.rawValue.capitalized
        return Button {
            withAnimation(.easeInOut(duration: 0.18)) { selectedTab = tab }
        } label: {
            HStack(spacing: 6) {
                Image(systemName: icon)
                Text(title)
                if badge { Circle().fill(SyncPalette.mint).frame(width: 5, height: 5) }
            }
            .font(.system(size: 12, weight: .semibold))
            .foregroundStyle(isSelected ? SyncPalette.mint : .white.opacity(0.68))
            .padding(.horizontal, 12).frame(height: 32)
            .background(isSelected ? SyncPalette.mint.opacity(0.11) : Color.clear, in: Capsule())
            .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }

    private var overview: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                ZStack(alignment: .leading) {
                    SyncWave()
                    VStack(alignment: .leading, spacing: 12) {
                        Label(appState.isConnected ? "LOCAL CONNECTION" : "DEVICE SETUP",
                              systemImage: appState.isConnected ? "wifi" : "link")
                            .font(.system(size: 10, weight: .bold)).tracking(1.5).foregroundStyle(SyncPalette.mint)
                        Text(appState.isConnected ? appState.displayPhoneName :
                            (appState.pairedDeviceName == nil ? "Connect your phone" : "Waiting for your phone"))
                            .font(.system(size: 26, weight: .semibold, design: .rounded))
                            .lineLimit(1).minimumScaleFactor(0.7)
                        if appState.isConnected {
                            HStack(spacing: 10) {
                                Button { appState.pickAndSendFile() } label: {
                                Label("Send file", systemImage: "arrow.up.right")
                                    .font(.system(size: 13, weight: .semibold))
                                    .padding(.horizontal, 16).padding(.vertical, 9)
                                    .foregroundStyle(SyncPalette.ink)
                                    .background(SyncPalette.mint, in: Capsule())
                            }
                                .buttonStyle(.plain)
                                Button {
                                    if let url = FileManager.default.urls(for: .downloadsDirectory, in: .userDomainMask).first {
                                        NSWorkspace.shared.open(url)
                                    }
                                } label: {
                                    Label("Downloads", systemImage: "folder")
                                        .font(.system(size: 13, weight: .medium))
                                        .padding(.horizontal, 15).padding(.vertical, 9)
                                        .background(.white.opacity(0.09), in: Capsule())
                                }.buttonStyle(.plain)
                            }
                        } else if appState.pairedDeviceName == nil {
                            Button("Show pairing code", action: openPairWindow)
                                .buttonStyle(.borderedProminent).disabled(!appState.isListenerReady)
                        } else {
                            Text("Keep both devices on the same Wi-Fi or hotspot.")
                                .font(.callout).foregroundStyle(.secondary)
                        }
                    }
                    .padding(22)
                }
                .frame(maxWidth: .infinity, minHeight: 166, alignment: .leading)
                .clipShape(RoundedRectangle(cornerRadius: 22, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 22).strokeBorder(.white.opacity(0.10)))

                if let call = appState.activeCall { callCard(call) }
                if appState.isConnected && !appState.phoneApps.isEmpty {
                    HStack(spacing: 12) {
                        ForEach(appState.phoneApps.prefix(5)) { app in
                            Button { appState.launchPhoneApp(app.packageName) } label: {
                                if let icon = app.icon {
                                    Image(nsImage: icon).resizable().scaledToFit().frame(width: 32, height: 32)
                                } else {
                                    Image(systemName: "app").frame(width: 32, height: 32)
                                }
                            }
                            .buttonStyle(.plain).help("Open \(app.appName) on phone")
                            .accessibilityLabel(app.appName)
                        }
                        Spacer()
                        Button { selectedTab = .controls } label: {
                            Label("All apps", systemImage: "square.grid.2x2").font(.callout.weight(.medium))
                        }.buttonStyle(.plain).foregroundStyle(SyncPalette.mint)
                    }
                    .padding(.horizontal, 6)
                }
                if appState.isConnected {
                    HStack(alignment: .top, spacing: 12) {
                        VStack(alignment: .leading, spacing: 14) {
                            HStack {
                                Text("Phone sound").font(.headline)
                                Spacer()
                                Text(appState.phoneMuted ? "Muted" : "\(Int((appState.phoneVolume * 100).rounded()))%")
                                    .monospacedDigit().foregroundStyle(.secondary)
                            }
                            HStack {
                                Button { appState.setPhoneMuted(!appState.phoneMuted) } label: {
                                    Image(systemName: appState.phoneMuted ? "speaker.slash.fill" : "speaker.wave.2.fill")
                                        .frame(width: 22)
                                }.buttonStyle(.plain).help(appState.phoneMuted ? "Unmute phone" : "Mute phone")
                                Slider(value: Binding(get: { appState.phoneVolume }, set: appState.setPhoneVolume))
                                    .accessibilityLabel("Phone volume").tint(SyncPalette.mint)
                            }
                            Picker("Ringer", selection: Binding(get: { appState.phoneRingerMode }, set: appState.setPhoneRingerMode)) {
                                Text("Ring").tag("normal")
                                Text("Vibrate").tag("vibrate")
                                Text("Silent").tag("silent")
                            }.pickerStyle(.segmented).labelsHidden().controlSize(.small)
                        }
                        .dashboardPanel()
                        VStack(alignment: .leading, spacing: 12) {
                            Text("Sync").font(.headline)
                            HStack {
                                Label("Clipboard", systemImage: "doc.on.clipboard")
                                Spacer()
                                Toggle("Clipboard", isOn: $appState.autoSyncClipboard).labelsHidden()
                            }
                            HStack {
                                Label("Notifications", systemImage: "bell")
                                Spacer()
                                Toggle("Notifications", isOn: $appState.mirrorNotifications).labelsHidden()
                            }
                        }
                        .toggleStyle(.switch).controlSize(.small).tint(SyncPalette.mint)
                        .dashboardPanel()
                    }
                    if let error = appState.phoneControlError {
                        Text(error).font(.caption).foregroundStyle(.orange)
                    }
                } else {
                    nearbyPhoneList.dashboardPanel()
                }
                VStack(alignment: .leading, spacing: 12) {
                    HStack {
                        Text("Notifications").font(.headline)
                        Spacer()
                        Button("View all") { selectedTab = .notifications }
                            .buttonStyle(.plain).foregroundStyle(SyncPalette.mint)
                    }
                    if appState.mirroredNotifications.isEmpty {
                        HStack(spacing: 12) {
                            Image(systemName: appState.mirrorNotifications ? "bell.badge" : "bell.slash")
                                .font(.title3).foregroundStyle(.secondary)
                            Text(appState.mirrorNotifications ? "No new notifications" : "Notification sync is off")
                                .foregroundStyle(.secondary)
                            Spacer()
                        }
                        .padding(16).background(.white.opacity(0.04), in: RoundedRectangle(cornerRadius: 16))
                    } else {
                        ForEach(appState.mirroredNotifications.prefix(3)) { notif in
                            CompanionNotificationRow(notif: notif,
                                onReply: { appState.sendQuickReply(notifId: notif.notifId, text: $0) },
                                onDismiss: { appState.dismissNotification(notifId: notif.notifId) })
                        }
                    }
                }
            }
            .padding(.horizontal, 24).padding(.top, 8).padding(.bottom, 24)
        }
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
                    Text(appState.mirrorNotifications ? "No new notifications" : "Notification sync is off")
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
                    if filteredPhoneApps.isEmpty {
                        Text("No matching apps").foregroundStyle(.secondary).padding(.top, 32)
                    }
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
                            .disabled(!appState.isConnected)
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
                    TextField("Search phone apps", text: $appSearchQuery)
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
                .frame(width: 270)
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
                    Text("About Orbit")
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

            nearbyPhoneList.padding(12)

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
                    Label("Show pairing code", systemImage: "number.square")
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
                        Button("Forget phone…", role: .destructive) {
                            appState.confirmForgetPhone()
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
                    VStack(alignment: .leading, spacing: 3) {
                        Label("Phone wallpaper", systemImage: "photo")
                        if appState.syncPhoneWallpaper {
                            Text(appState.wallpaperSource == "system" ? "Home screen image synced" :
                                appState.wallpaperSource == "colors" ? "Using colors. Check wallpaper access on Android." : "Waiting for phone")
                                .font(.caption).foregroundStyle(.secondary)
                        }
                    }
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

enum SyncPalette {
    static let ink = Color(red: 0.041, green: 0.062, blue: 0.092)
    static let panel = Color(red: 0.076, green: 0.101, blue: 0.143)
    static let mint = Color(red: 0.43, green: 0.94, blue: 0.84)
}

private extension View {
    func dashboardPanel() -> some View {
        self.frame(maxWidth: .infinity, minHeight: 98, alignment: .topLeading)
            .padding(16)
            .background(SyncPalette.panel, in: RoundedRectangle(cornerRadius: 18))
            .overlay(RoundedRectangle(cornerRadius: 18).strokeBorder(.white.opacity(0.07)))
    }
}

struct SyncWave: View {
    var body: some View {
        Canvas { context, size in
            let w = size.width, h = size.height
            let tint = Gradient(colors: [.clear, .cyan.opacity(0.35), SyncPalette.mint, .indigo])
            for i in 0..<33 {
                let t = CGFloat(i) / 32
                var wave = Path()
                wave.move(to: .init(x: w * 0.2, y: h * (0.52 + t * 0.8)))
                wave.addCurve(to: .init(x: w * 1.08, y: h * (0.9 - 1.25 * t)),
                    control1: .init(x: w * 0.61, y: h * (1.85 - 1.42 * t)),
                    control2: .init(x: w * 0.67, y: h * (-0.86 + 2.1 * t)))
                context.stroke(wave, with: .linearGradient(tint, startPoint: .init(x: w * 0.33, y: 0),
                    endPoint: .init(x: w, y: 0)), lineWidth: 0.85)
            }
        }
        .background(LinearGradient(colors: [Color(red: 0.068, green: 0.16, blue: 0.2),
                                           Color(red: 0.055, green: 0.11, blue: 0.2),
                                           Color(red: 0.12, green: 0.14, blue: 0.31)],
                                   startPoint: .leading, endPoint: .trailing))
        .accessibilityHidden(true)
    }
}
