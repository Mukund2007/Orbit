import SwiftUI
import AppKit
import Observation
import QuartzCore

@Observable
@MainActor
final class FloatingCallBannerModel {
    var call: NotifPostPayload
    var statusMessage: String?
    var showCallerIdentity: Bool
    var fixedNowForTesting: Date?
    var onAction: (String) -> Void

    init(
        call: NotifPostPayload,
        statusMessage: String? = nil,
        showCallerIdentity: Bool = true,
        fixedNowForTesting: Date? = nil,
        onAction: @escaping (String) -> Void
    ) {
        self.call = call
        self.statusMessage = statusMessage
        self.showCallerIdentity = showCallerIdentity
        self.fixedNowForTesting = fixedNowForTesting
        self.onAction = onAction
    }
}

/// Clean, non-activating floating top-right HUD for incoming/active calls and notification popups.
@MainActor
final class FloatingPopupController {
    private(set) var panel: NSPanel?
    private var autoHideTask: Task<Void, Never>?
    private var callBannerModel: FloatingCallBannerModel?

    func showCall(
        _ call: NotifPostPayload,
        statusMessage: String? = nil,
        showCallerIdentity: Bool = true,
        onAction: @escaping (String) -> Void
    ) {
        autoHideTask?.cancel()
        let height: CGFloat = statusMessage == nil ? 114 : 134
        if let model = callBannerModel, let existing = panel,
           existing.contentViewController is NSHostingController<FloatingCallBannerView> {
            model.call = call
            model.statusMessage = statusMessage
            model.showCallerIdentity = showCallerIdentity
            model.onAction = onAction
            let screenFrame = NSScreen.main?.visibleFrame ?? NSRect(x: 0, y: 0, width: 1280, height: 800)
            let rect = NSRect(
                x: screenFrame.maxX - 356 - 16,
                y: screenFrame.maxY - height - 16,
                width: 356,
                height: height
            )
            existing.appearance = NSAppearance(named: .darkAqua)
            existing.setFrame(rect, display: true)
            existing.contentViewController?.view.frame = NSRect(origin: .zero, size: rect.size)
            existing.contentViewController?.view.layoutSubtreeIfNeeded()
            existing.orderFrontRegardless()
            return
        }
        let model = FloatingCallBannerModel(
            call: call,
            statusMessage: statusMessage,
            showCallerIdentity: showCallerIdentity,
            onAction: onAction
        )
        callBannerModel = model
        present(rootView: FloatingCallBannerView(model: model), width: 356, height: height)
    }

    func showNotification(
        _ notif: NotifPostPayload,
        onReply: @escaping (String) -> Void,
        onDismiss: @escaping () -> Void
    ) {
        autoHideTask?.cancel()
        callBannerModel = nil
        let view = FloatingNotificationBannerView(
            notif: notif,
            onReply: { text in
                onReply(text)
                self.hide()
            },
            onDismiss: {
                onDismiss()
                self.hide()
            }
        )
        present(rootView: view, width: 356, height: notif.canReply ? 136 : 96)
        autoHideTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 7_000_000_000)
            guard !Task.isCancelled else { return }
            self?.hide()
        }
    }

    func showFileTransfer(
        fileName: String,
        isOutbound: Bool,
        onRevealInFinder: (() -> Void)? = nil
    ) {
        autoHideTask?.cancel()
        callBannerModel = nil
        let view = FloatingFileTransferView(
            fileName: fileName,
            isOutbound: isOutbound,
            onRevealInFinder: onRevealInFinder.map { reveal in
                {
                    reveal()
                    self.hide()
                }
            },
            onDismiss: {
                self.hide()
            }
        )
        present(rootView: view, width: 356, height: 84, animatedDropIn: true)
        autoHideTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 5_000_000_000)
            guard !Task.isCancelled else { return }
            self?.hide()
        }
    }

    func hide() {
        autoHideTask?.cancel()
        autoHideTask = nil
        callBannerModel = nil
        panel?.orderOut(nil)
        panel = nil
    }

    private func present<V: View>(
        rootView: V,
        width: CGFloat,
        height: CGFloat,
        animatedDropIn: Bool = false
    ) {
        let hosting = NSHostingController(rootView: rootView)
        hosting.sizingOptions = []
        hosting.view.autoresizingMask = [.width, .height]
        let screenFrame = NSScreen.main?.visibleFrame ?? NSRect(x: 0, y: 0, width: 1280, height: 800)
        let origin = NSPoint(
            x: screenFrame.maxX - width - 16,
            y: screenFrame.maxY - height - 16
        )
        let rect = NSRect(origin: origin, size: NSSize(width: width, height: height))
        hosting.view.frame = NSRect(origin: .zero, size: rect.size)

        if let existing = panel {
            existing.appearance = NSAppearance(named: .darkAqua)
            existing.contentViewController = hosting
            if animatedDropIn {
                existing.alphaValue = 0.0
                existing.setFrame(
                    NSRect(x: rect.origin.x, y: rect.origin.y + 14, width: rect.width, height: rect.height),
                    display: true
                )
            } else {
                existing.alphaValue = 1.0
                existing.setFrame(rect, display: true)
            }
            hosting.view.layoutSubtreeIfNeeded()
            existing.orderFrontRegardless()
            if animatedDropIn {
                NSAnimationContext.runAnimationGroup { ctx in
                    ctx.duration = 0.28
                    ctx.timingFunction = CAMediaTimingFunction(name: .easeOut)
                    existing.animator().alphaValue = 1.0
                    existing.animator().setFrame(rect, display: true)
                }
            }
            return
        }

        let p = NSPanel(
            contentRect: rect,
            styleMask: [.nonactivatingPanel, .borderless],
            backing: .buffered,
            defer: false
        )
        p.level = .floating
        p.appearance = NSAppearance(named: .darkAqua)
        p.isOpaque = false
        p.backgroundColor = .clear
        p.hasShadow = true
        p.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
        p.contentViewController = hosting
        if animatedDropIn {
            p.alphaValue = 0.0
            p.setFrame(
                NSRect(x: rect.origin.x, y: rect.origin.y + 14, width: rect.width, height: rect.height),
                display: true
            )
        } else {
            p.alphaValue = 1.0
            p.setFrame(rect, display: true)
        }
        hosting.view.layoutSubtreeIfNeeded()
        p.orderFrontRegardless()
        if animatedDropIn {
            NSAnimationContext.runAnimationGroup { ctx in
                ctx.duration = 0.28
                ctx.timingFunction = CAMediaTimingFunction(name: .easeOut)
                p.animator().alphaValue = 1.0
                p.animator().setFrame(rect, display: true)
            }
        }
        panel = p
    }
}

enum CallDurationFormatter {
    static func format(since connectedAtMs: Int64, now: Date) -> String {
        let start = Date(timeIntervalSince1970: Double(connectedAtMs) / 1000.0)
        let totalSeconds = max(0, Int(now.timeIntervalSince(start)))
        let hours = totalSeconds / 3600
        let minutes = (totalSeconds % 3600) / 60
        let seconds = totalSeconds % 60
        if hours > 0 {
            return String(format: "%d:%02d:%02d", hours, minutes, seconds)
        }
        return String(format: "%02d:%02d", minutes, seconds)
    }
}

struct FloatingCallBannerView: View {
    let model: FloatingCallBannerModel
    @State private var ringPulse = false

    private var call: NotifPostPayload { model.call }
    private var isRinging: Bool { (call.callState ?? "ringing") == "ringing" }
    private var isActive: Bool { call.callState == "active" }
    private var isDialing: Bool { call.callState == "dialing" }
    private var isConnecting: Bool { call.callState == "connecting" }
    private var isEnding: Bool { call.callState == "ending" }
    private var isUnknown: Bool { call.callState == "unknown" }

    var displayHeader: String { headerLabel }
    var displayCallerName: String {
        NotificationBridge.resolvedCallTitle(for: call, showCallerIdentity: model.showCallerIdentity)
    }
    func displayDurationText(at date: Date) -> String? {
        guard isActive || isEnding else { return nil }
        guard let connectedAt = call.callConnectedAtMs else {
            return isActive ? "Connected" : nil
        }
        return CallDurationFormatter.format(since: connectedAt, now: date)
    }

    private var secondaryDetailText: String? {
        if isConnecting || isEnding {
            return call.text.isEmpty ? nil : call.text
        }
        if model.showCallerIdentity && !call.text.isEmpty {
            return call.text
        }
        return nil
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 12) {
                ZStack {
                    if isRinging {
                        Circle()
                            .stroke(Color.green.opacity(ringPulse ? 0.0 : 0.55), lineWidth: 2)
                            .frame(width: 42, height: 42)
                            .scaleEffect(ringPulse ? 1.42 : 1.0)
                            .onAppear {
                                ringPulse = false
                                withAnimation(.easeOut(duration: 1.35).repeatForever(autoreverses: false)) {
                                    ringPulse = true
                                }
                            }
                    }
                    Circle()
                        .fill((isEnding ? Color.red : Color.green).opacity(0.18))
                        .frame(width: 42, height: 42)
                    Image(systemName: isActive ? "phone.fill" : (isDialing ? "phone.arrow.up.right.fill" : "phone.arrow.down.left.fill"))
                        .foregroundStyle(isEnding ? Color.red : Color.green)
                        .font(.title3)
                }

                VStack(alignment: .leading, spacing: 3) {
                    Text(displayHeader)
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(Color.secondary)
                        .lineLimit(1)
                    Text(displayCallerName)
                        .font(.headline)
                        .foregroundStyle(Color.primary)
                        .lineLimit(1)

                    if isActive || isEnding {
                        if let connectedAt = call.callConnectedAtMs {
                            if let fixedNow = model.fixedNowForTesting {
                                Text(CallDurationFormatter.format(since: connectedAt, now: fixedNow))
                                    .font(.subheadline.monospacedDigit().weight(.semibold))
                                    .foregroundStyle(isEnding ? Color.red : Color.green)
                                    .lineLimit(1)
                            } else {
                                TimelineView(.periodic(from: .now, by: 1.0)) { context in
                                    Text(CallDurationFormatter.format(since: connectedAt, now: context.date))
                                        .font(.subheadline.monospacedDigit().weight(.semibold))
                                        .foregroundStyle(isEnding ? Color.red : Color.green)
                                        .lineLimit(1)
                                }
                            }
                        } else if let detail = secondaryDetailText ?? (isActive ? "Connected" : nil) {
                            Text(detail)
                                .font(.caption)
                                .foregroundStyle(Color.secondary)
                                .lineLimit(1)
                        }
                    } else if let detail = secondaryDetailText {
                        Text(detail)
                            .font(.caption)
                            .foregroundStyle(Color.secondary)
                            .lineLimit(1)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .layoutPriority(1)

                if isActive || isDialing || isConnecting || isEnding {
                    Button {
                        model.onAction("end")
                    } label: {
                        Label(isEnding ? "Ending" : "End", systemImage: "phone.down.fill")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(.red)
                    .controlSize(.small)
                    .frame(width: 88)
                    .disabled(isEnding)
                } else if isUnknown {
                    Button {
                        model.onAction("dismiss_hud")
                    } label: {
                        Image(systemName: "xmark.circle.fill")
                            .foregroundStyle(Color.secondary)
                            .font(.title3)
                    }
                    .buttonStyle(.plain)
                    .help("Hide Call Banner")
                } else {
                    VStack(spacing: 6) {
                        Button {
                            model.onAction("answer")
                        } label: {
                            Label("Answer", systemImage: "phone.fill")
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.borderedProminent)
                        .tint(.green)
                        .controlSize(.small)

                        Button {
                            model.onAction("decline")
                        } label: {
                            Label("Decline", systemImage: "phone.down.fill")
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.borderedProminent)
                        .tint(.red)
                        .controlSize(.small)
                    }
                    .frame(width: 92)
                }
            }

            if let status = model.statusMessage, !status.isEmpty {
                Text(status)
                    .font(.caption2)
                    .foregroundStyle(.red)
                    .lineLimit(1)
            }
        }
        .padding(14)
        .frame(width: 356)
        .background(.ultraThickMaterial, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .strokeBorder(Color.primary.opacity(0.12), lineWidth: 1)
        )
    }

    private var headerLabel: String {
        if isEnding { return "Ending · \(call.appName)" }
        if isActive { return "Active Call · \(call.appName)" }
        if isDialing { return "Dialing · \(call.appName)" }
        if isConnecting { return "Connecting · \(call.appName)" }
        if isUnknown { return "Call · \(call.appName)" }
        return "Incoming Call · \(call.appName)"
    }
}

private struct FloatingNotificationBannerView: View {
    let notif: NotifPostPayload
    let onReply: (String) -> Void
    let onDismiss: () -> Void
    @State private var replyDraft = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Image(systemName: "bell.badge.fill")
                    .foregroundStyle(.blue)
                Text(notif.appName)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.secondary)
                Spacer()
                Button {
                    onDismiss()
                } label: {
                    Image(systemName: "xmark.circle.fill")
                        .foregroundStyle(.secondary)
                }
                .buttonStyle(.plain)
            }

            if !notif.title.isEmpty {
                Text(notif.title)
                    .font(.subheadline.weight(.semibold))
                    .lineLimit(1)
            }
            if !notif.text.isEmpty {
                Text(notif.text)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(2)
            }

            if notif.canReply {
                HStack(spacing: 6) {
                    TextField(notif.replyLabel ?? "Reply…", text: $replyDraft)
                        .textFieldStyle(.roundedBorder)
                        .controlSize(.small)
                        .onSubmit {
                            onReply(replyDraft)
                        }
                    Button("Send") {
                        onReply(replyDraft)
                    }
                    .buttonStyle(.borderedProminent)
                    .controlSize(.small)
                    .disabled(replyDraft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
        }
        .padding(14)
        .frame(width: 356)
        .background(.ultraThickMaterial, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .strokeBorder(Color.primary.opacity(0.12), lineWidth: 1)
        )
    }
}

struct AirSyncTransferCheckBadge: View {
    let isOutbound: Bool
    var size: CGFloat = 38
    @State private var badgePopped = false
    @State private var waveExpanded = false

    private var accent: Color {
        .green
    }

    private var directionColor: Color {
        isOutbound ? .blue : .green
    }

    var body: some View {
        ZStack {
            Circle()
                .stroke(accent.opacity(waveExpanded ? 0.0 : 0.72), lineWidth: 2)
                .frame(width: size, height: size)
                .scaleEffect(waveExpanded ? 1.68 : 0.72)

            Circle()
                .stroke(directionColor.opacity(waveExpanded ? 0.0 : 0.45), lineWidth: 1.5)
                .frame(width: size, height: size)
                .scaleEffect(waveExpanded ? 1.42 : 0.65)

            Circle()
                .fill(accent.opacity(0.22))
                .frame(width: size, height: size)

            Image(systemName: "checkmark.circle.fill")
                .font(size >= 36 ? .title3 : .body)
                .foregroundStyle(accent)
                .scaleEffect(badgePopped ? 1.0 : 0.62)
                .opacity(badgePopped ? 1.0 : 0.85)
        }
        .overlay(alignment: .bottomTrailing) {
            Image(systemName: isOutbound ? "arrow.up.circle.fill" : "arrow.down.circle.fill")
                .font(.system(size: size >= 36 ? 14 : 11, weight: .bold))
                .foregroundStyle(directionColor)
                .background(Circle().fill(.black.opacity(0.75)))
                .offset(x: 2, y: 2)
                .scaleEffect(badgePopped ? 1.0 : 0.5)
        }
        .onAppear {
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.05) {
                withAnimation(.spring(response: 0.36, dampingFraction: 0.54)) {
                    badgePopped = true
                }
                withAnimation(.easeOut(duration: 0.75)) {
                    waveExpanded = true
                }
            }
        }
    }
}

struct FloatingFileTransferView: View {
    let fileName: String
    let isOutbound: Bool
    let onRevealInFinder: (() -> Void)?
    let onDismiss: () -> Void

    var body: some View {
        HStack(spacing: 12) {
            AirSyncTransferCheckBadge(isOutbound: isOutbound, size: 38)

            VStack(alignment: .leading, spacing: 2) {
                Text(isOutbound ? "File Sent" : "File Received")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.secondary)
                Text(fileName)
                    .font(.subheadline.weight(.semibold))
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)

            if let onRevealInFinder {
                Button("Show", action: onRevealInFinder)
                    .buttonStyle(.borderedProminent)
                    .controlSize(.small)
            }

            Button(action: onDismiss) {
                Image(systemName: "xmark.circle.fill")
                    .foregroundStyle(.secondary)
            }
            .buttonStyle(.plain)
        }
        .padding(14)
        .frame(width: 356)
        .background(.ultraThickMaterial, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .strokeBorder(Color.primary.opacity(0.12), lineWidth: 1)
        )
    }
}
