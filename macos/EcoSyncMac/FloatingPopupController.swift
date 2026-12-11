import SwiftUI
import AppKit

/// Clean, non-activating floating top-right HUD for incoming/active calls and notification popups.
@MainActor
final class FloatingPopupController {
    private var panel: NSPanel?
    private var autoHideTask: Task<Void, Never>?

    func showCall(_ call: NotifPostPayload, onAction: @escaping (String) -> Void) {
        autoHideTask?.cancel()
        let view = FloatingCallBannerView(call: call, onAction: { action in
            onAction(action)
        })
        present(rootView: view, width: 356, height: 112)
    }

    func showNotification(
        _ notif: NotifPostPayload,
        onReply: @escaping (String) -> Void,
        onDismiss: @escaping () -> Void
    ) {
        autoHideTask?.cancel()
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

    func hide() {
        autoHideTask?.cancel()
        autoHideTask = nil
        panel?.orderOut(nil)
        panel = nil
    }

    private func present<V: View>(rootView: V, width: CGFloat, height: CGFloat) {
        let hosting = NSHostingController(rootView: rootView)
        let screenFrame = NSScreen.main?.visibleFrame ?? NSRect(x: 0, y: 0, width: 1280, height: 800)
        let origin = NSPoint(
            x: screenFrame.maxX - width - 16,
            y: screenFrame.maxY - height - 16
        )
        let rect = NSRect(origin: origin, size: NSSize(width: width, height: height))

        if let existing = panel {
            existing.setFrame(rect, display: true)
            existing.contentViewController = hosting
            existing.orderFrontRegardless()
            return
        }

        let p = NSPanel(
            contentRect: rect,
            styleMask: [.nonactivatingPanel, .borderless],
            backing: .buffered,
            defer: false
        )
        p.level = .floating
        p.isOpaque = false
        p.backgroundColor = .clear
        p.hasShadow = true
        p.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
        p.contentViewController = hosting
        p.orderFrontRegardless()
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

private struct FloatingCallBannerView: View {
    let call: NotifPostPayload
    let onAction: (String) -> Void

    private var isActive: Bool { call.callState == "active" }
    private var isConnecting: Bool { call.callState == "connecting" }

    var body: some View {
        HStack(spacing: 12) {
            ZStack {
                Circle()
                    .fill(Color.green.opacity(0.18))
                    .frame(width: 42, height: 42)
                Image(systemName: isActive ? "phone.fill" : "phone.arrow.down.left.fill")
                    .foregroundStyle(.green)
                    .font(.title3)
            }

            VStack(alignment: .leading, spacing: 3) {
                Text(isActive ? "Active Call · \(call.appName)" : (isConnecting ? "Connecting · \(call.appName)" : "Incoming Call · \(call.appName)"))
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.secondary)
                Text(call.title.isEmpty ? "Unknown Caller" : call.title)
                    .font(.headline)
                    .lineLimit(1)

                if isActive, let connectedAt = call.callConnectedAtMs {
                    TimelineView(.periodic(from: .now, by: 1.0)) { context in
                        Text(CallDurationFormatter.format(since: connectedAt, now: context.date))
                            .font(.subheadline.monospacedDigit().weight(.semibold))
                            .foregroundStyle(.green)
                    }
                } else if !call.text.isEmpty {
                    Text(call.text)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
            }

            Spacer(minLength: 4)

            if isActive || isConnecting {
                Button {
                    onAction("decline")
                } label: {
                    Label("End", systemImage: "phone.down.fill")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .tint(.red)
                .controlSize(.small)
                .frame(width: 88)
            } else {
                VStack(spacing: 6) {
                    Button {
                        onAction("answer")
                    } label: {
                        Label("Answer", systemImage: "phone.fill")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(.green)
                    .controlSize(.small)

                    Button {
                        onAction("decline")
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
        .padding(14)
        .background(.ultraThickMaterial, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .strokeBorder(Color.primary.opacity(0.12), lineWidth: 1)
        )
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
        .background(.ultraThickMaterial, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .strokeBorder(Color.primary.opacity(0.12), lineWidth: 1)
        )
    }
}
