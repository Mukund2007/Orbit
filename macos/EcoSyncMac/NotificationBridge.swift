import Foundation
import UserNotifications

@MainActor
protocol NotificationPresenting: AnyObject {
    func requestAuthorizationIfNeeded()
    func postNotification(_ notif: NotifPostPayload)
    func removeNotification(notifId: String)
    func removeAllMirrored()
}

@MainActor
final class SystemNotificationCenter: NSObject, NotificationPresenting, UNUserNotificationCenterDelegate {
    private static let replyCategory = "ECOSYNC_REPLY"
    private static let defaultCategory = "ECOSYNC_DEFAULT"
    private static let callCategory = "ECOSYNC_CALL"

    private static let replyActionId = "REPLY_ACTION"
    private static let answerCallActionId = "ANSWER_CALL"
    private static let declineCallActionId = "DECLINE_CALL"

    var onReply: ((String, String) -> Void)?
    var onDismiss: ((String) -> Void)?
    var onCallAction: ((String, String) -> Void)?

    private var hasConfigured = false

    func configure() {
        guard !hasConfigured else { return }
        hasConfigured = true
        let center = UNUserNotificationCenter.current()
        center.delegate = self

        let replyAction = UNTextInputNotificationAction(
            identifier: Self.replyActionId,
            title: "Reply",
            options: [],
            textInputButtonTitle: "Send",
            textInputPlaceholder: "Reply…"
        )
        let replyCat = UNNotificationCategory(
            identifier: Self.replyCategory,
            actions: [replyAction],
            intentIdentifiers: [],
            options: [.customDismissAction]
        )
        let defaultCat = UNNotificationCategory(
            identifier: Self.defaultCategory,
            actions: [],
            intentIdentifiers: [],
            options: [.customDismissAction]
        )
        let answerAction = UNNotificationAction(
            identifier: Self.answerCallActionId,
            title: "Answer",
            options: [.foreground]
        )
        let declineAction = UNNotificationAction(
            identifier: Self.declineCallActionId,
            title: "Decline",
            options: [.destructive]
        )
        let callCat = UNNotificationCategory(
            identifier: Self.callCategory,
            actions: [answerAction, declineAction],
            intentIdentifiers: [],
            options: [.customDismissAction]
        )
        center.setNotificationCategories([replyCat, defaultCat, callCat])
    }

    func requestAuthorizationIfNeeded() {
        configure()
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge]) { granted, err in
            if let err {
                EcoSyncLogger.log("Notif", "Authorization error: \(err.localizedDescription)")
            } else {
                EcoSyncLogger.log("Notif", "Authorization granted=\(granted)")
            }
        }
    }

    func postNotification(_ notif: NotifPostPayload) {
        configure()
        // For active ongoing calls, the floating HUD shows live ticking duration; avoid spamming banners every update
        if notif.isCall && notif.callState == "active" {
            UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: [notif.notifId])
            return
        }
        let content = UNMutableNotificationContent()
        content.title = notif.isCall ? "Incoming Call · \(notif.appName)" : notif.appName
        content.subtitle = notif.title
        content.body = notif.text
        content.threadIdentifier = notif.packageName
        content.sound = .default
        content.categoryIdentifier = if notif.isCall {
            Self.callCategory
        } else if notif.canReply {
            Self.replyCategory
        } else {
            Self.defaultCategory
        }

        let request = UNNotificationRequest(
            identifier: notif.notifId,
            content: content,
            trigger: nil
        )
        UNUserNotificationCenter.current().add(request) { err in
            if let err {
                EcoSyncLogger.log("Notif", "Failed to schedule notification: \(err.localizedDescription)")
            }
        }
    }

    func removeNotification(notifId: String) {
        UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: [notifId])
        UNUserNotificationCenter.current().removePendingNotificationRequests(withIdentifiers: [notifId])
    }

    func removeAllMirrored() {
        UNUserNotificationCenter.current().removeAllDeliveredNotifications()
        UNUserNotificationCenter.current().removeAllPendingNotificationRequests()
    }

    // MARK: - UNUserNotificationCenterDelegate

    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification
    ) async -> UNNotificationPresentationOptions {
        [.banner, .sound, .list]
    }

    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse
    ) async {
        let notifId = response.notification.request.identifier
        let actionId = response.actionIdentifier

        await MainActor.run {
            switch actionId {
            case Self.replyActionId:
                if let textResp = response as? UNTextInputNotificationResponse {
                    let reply = textResp.userText.trimmingCharacters(in: .whitespacesAndNewlines)
                    if !reply.isEmpty {
                        self.onReply?(notifId, reply)
                    }
                }
            case Self.answerCallActionId:
                self.onCallAction?(notifId, "answer")
            case Self.declineCallActionId:
                self.onCallAction?(notifId, "decline")
            case UNNotificationDismissActionIdentifier:
                self.onDismiss?(notifId)
            default:
                break
            }
        }
    }
}

@MainActor
final class NotificationBridge {
    private let presenter: NotificationPresenting
    var isEnabled: Bool = false
    private(set) var activeNotifications: [NotifPostPayload] = []
    private(set) var activeCall: NotifPostPayload?

    var onSendReply: ((NotifReplyPayload) -> Void)?
    var onSendDismiss: ((NotifDismissPayload) -> Void)?
    var onSendCallAction: ((CallActionPayload) -> Void)?
    var onUpdate: (() -> Void)?

    init(presenter: NotificationPresenting) {
        self.presenter = presenter
    }

    func requestPermission() {
        presenter.requestAuthorizationIfNeeded()
    }

    func handleInboundPost(_ payload: NotifPostPayload) {
        guard isEnabled else { return }
        EcoSyncLogger.log("Notif", "Mirrored notification pkg=\(payload.packageName) isCall=\(payload.isCall)")

        if payload.isCall {
            activeCall = payload
        } else {
            activeNotifications.removeAll { $0.notifId == payload.notifId }
            activeNotifications.insert(payload, at: 0)
            if activeNotifications.count > 20 {
                activeNotifications.removeLast(activeNotifications.count - 20)
            }
        }
        presenter.postNotification(payload)
        onUpdate?()
    }

    func handleInboundDismiss(_ payload: NotifDismissPayload) {
        if activeCall?.notifId == payload.notifId {
            activeCall = nil
        }
        activeNotifications.removeAll { $0.notifId == payload.notifId }
        presenter.removeNotification(notifId: payload.notifId)
        onUpdate?()
    }

    func sendReply(notifId: String, replyText: String) {
        let trimmed = replyText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        EcoSyncLogger.log("Notif", "Sending quick reply notifId=\(notifId.prefix(8))...")
        onSendReply?(NotifReplyPayload(notifId: notifId, replyText: trimmed))
    }

    func dismissFromMac(notifId: String) {
        if activeCall?.notifId == notifId {
            activeCall = nil
        }
        activeNotifications.removeAll { $0.notifId == notifId }
        presenter.removeNotification(notifId: notifId)
        onSendDismiss?(NotifDismissPayload(notifId: notifId))
        onUpdate?()
    }

    func sendCallAction(notifId: String, action: String) {
        EcoSyncLogger.log("Call", "Sending call action=\(action)")
        if action == "decline" || action == "end" {
            activeCall = nil
            presenter.removeNotification(notifId: notifId)
            onUpdate?()
        } else if action == "answer", let current = activeCall, current.notifId == notifId {
            // Keep call visible in "connecting" state until Android sends callState="active" with callConnectedAtMs
            activeCall = NotifPostPayload(
                notifId: current.notifId,
                packageName: current.packageName,
                appName: current.appName,
                title: current.title,
                text: "Answering on phone…",
                timestampMs: current.timestampMs,
                canReply: false,
                replyLabel: nil,
                isCall: true,
                callState: "connecting",
                callConnectedAtMs: nil
            )
            presenter.removeNotification(notifId: notifId)
            onUpdate?()
        }
        onSendCallAction?(CallActionPayload(notifId: notifId, action: action))
    }

    func clearAll() {
        activeCall = nil
        activeNotifications.removeAll()
        presenter.removeAllMirrored()
        onUpdate?()
    }
}
