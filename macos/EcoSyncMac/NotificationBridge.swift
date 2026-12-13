import Foundation
import UserNotifications

struct MirroredHistoryItem: Identifiable, Equatable {
    let id: UUID
    let notifId: String
    let appName: String
    let title: String
    let body: String
    let timestamp: Date
    let isCall: Bool
    var outcomeBadge: String?
}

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
        // For dialing/active/connecting/ending calls, the floating HUD shows state/duration; avoid notification banners
        if notif.isCall && notif.callState != "ringing" {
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

struct NotificationPresentationDecision: Equatable {
    let postSystemBanner: Bool
    let showFloatingHud: Bool
}

enum NotificationPresentationPolicy {
    static func decideNonCall(systemNotifMode: String) -> NotificationPresentationDecision {
        switch systemNotifMode {
        case "system_only":
            return NotificationPresentationDecision(postSystemBanner: true, showFloatingHud: false)
        case "hud_only", "default":
            return NotificationPresentationDecision(postSystemBanner: false, showFloatingHud: true)
        default:
            return NotificationPresentationDecision(postSystemBanner: false, showFloatingHud: true)
        }
    }

    static func decideCall(callAlertMode: String, callState: String?) -> NotificationPresentationDecision {
        switch callAlertMode {
        case "off":
            return NotificationPresentationDecision(postSystemBanner: false, showFloatingHud: false)
        case "banner":
            return NotificationPresentationDecision(
                postSystemBanner: callState == nil || callState == "ringing",
                showFloatingHud: false
            )
        case "popup":
            return NotificationPresentationDecision(postSystemBanner: false, showFloatingHud: true)
        default:
            return NotificationPresentationDecision(postSystemBanner: false, showFloatingHud: true)
        }
    }
}

@MainActor
final class NotificationBridge {
    private let presenter: NotificationPresenting
    private let nowProvider: () -> Date
    var isEnabled: Bool = false
    var syncDismissals: Bool = true
    var hideMessageContent: Bool = true
    var showCallerIdentity: Bool = true
    var postSystemBannerForNonCalls: Bool = true
    var postSystemBannerForCalls: Bool = true
    var mutedPackages: Set<String> = []
    private(set) var activeNotifications: [NotifPostPayload] = []
    private(set) var activeCall: NotifPostPayload?
    private(set) var callStatusMessage: String?
    private(set) var history: [MirroredHistoryItem] = []

    private var declinedCallIds: Set<String> = []
    private var answeredCallIds: Set<String> = []
    private var callAnchorMsByNotifId: [String: Int64] = [:]
    private var preActionCallByNotifId: [String: NotifPostPayload] = [:]

    var onSendReply: ((NotifReplyPayload) -> Void)?
    var onSendDismiss: ((NotifDismissPayload) -> Void)?
    var onSendCallAction: ((CallActionPayload) -> Void)?
    var onUpdate: (() -> Void)?

    init(presenter: NotificationPresenting, nowProvider: @escaping () -> Date = Date.init) {
        self.presenter = presenter
        self.nowProvider = nowProvider
    }

    func requestPermission() {
        presenter.requestAuthorizationIfNeeded()
    }

    static func resolvedCallTitle(for call: NotifPostPayload, showCallerIdentity: Bool) -> String {
        guard showCallerIdentity else { return "Caller hidden" }
        let trimmed = call.title.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? "Unknown Caller" : trimmed
    }

    static func scrubbedNotificationTitle(_ rawTitle: String, hideMessageContent: Bool) -> String {
        let lines = rawTitle
            .components(separatedBy: .newlines)
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
        guard !lines.isEmpty else { return "" }

        let singleLine = lines
            .joined(separator: " ")
            .split(whereSeparator: { $0.isWhitespace })
            .joined(separator: " ")

        if containsSensitiveTitleContent(singleLine) {
            return "Sensitive notification"
        }
        guard hideMessageContent else { return singleLine }

        var candidate = lines[0]
            .split(whereSeparator: { $0.isWhitespace })
            .joined(separator: " ")
        if let colonRange = candidate.range(of: ": ") {
            let prefix = String(candidate[..<colonRange.lowerBound]).trimmingCharacters(in: .whitespacesAndNewlines)
            if (1...40).contains(prefix.count), prefix.unicodeScalars.contains(where: { CharacterSet.letters.contains($0) }) {
                candidate = prefix
            }
        }
        if containsSensitiveTitleContent(candidate) {
            return "Sensitive notification"
        }
        if candidate.count > 64 {
            return String(candidate.prefix(63)) + "…"
        }
        return candidate
    }

    private static func containsSensitiveTitleContent(_ title: String) -> Bool {
        let lower = title.lowercased()
        let sensitiveKeywords = [
            "otp",
            "one-time",
            "one time",
            "verification code",
            "security code",
            "passcode",
            "login code",
            "auth code",
            "code is",
            "your code",
            "2fa",
            "mfa",
            "pin is",
            "your pin",
            "cvv",
            "secret code",
            "reset code",
            "debited",
            "credited",
            "card ending",
            "account balance",
        ]
        if sensitiveKeywords.contains(where: { lower.contains($0) }) {
            return true
        }
        if title.range(of: #"\b[A-Za-z]-\d{4,8}\b"#, options: .regularExpression) != nil {
            return true
        }
        if title.range(
            of: #"\b(?:code|pin|otp|passcode|token)\b[^0-9\n]{0,20}\b\d{4,8}\b|\b\d{4,8}\b[^A-Za-z0-9\n]{0,20}\b(?:code|pin|otp|passcode|token)\b"#,
            options: [.regularExpression, .caseInsensitive]
        ) != nil {
            return true
        }
        return false
    }

    func displayPayload(for payload: NotifPostPayload) -> NotifPostPayload {
        if payload.isCall {
            let title = Self.resolvedCallTitle(for: payload, showCallerIdentity: showCallerIdentity)
            guard !showCallerIdentity else {
                if title == payload.title { return payload }
                return NotifPostPayload(
                    notifId: payload.notifId,
                    packageName: payload.packageName,
                    appName: payload.appName,
                    title: title,
                    text: payload.text,
                    timestampMs: payload.timestampMs,
                    canReply: payload.canReply,
                    replyLabel: payload.replyLabel,
                    isCall: true,
                    callState: payload.callState,
                    callConnectedAtMs: payload.callConnectedAtMs,
                    callElapsedMs: payload.callElapsedMs
                )
            }
            return NotifPostPayload(
                notifId: payload.notifId,
                packageName: payload.packageName,
                appName: payload.appName,
                title: title,
                text: "",
                timestampMs: payload.timestampMs,
                canReply: payload.canReply,
                replyLabel: payload.replyLabel,
                isCall: true,
                callState: payload.callState,
                callConnectedAtMs: payload.callConnectedAtMs,
                callElapsedMs: payload.callElapsedMs
            )
        }
        let safeTitle = Self.scrubbedNotificationTitle(payload.title, hideMessageContent: hideMessageContent)
        let safeText = hideMessageContent ? "" : payload.text
        if safeTitle == payload.title && safeText == payload.text {
            return payload
        }
        return NotifPostPayload(
            notifId: payload.notifId,
            packageName: payload.packageName,
            appName: payload.appName,
            title: safeTitle,
            text: safeText,
            timestampMs: payload.timestampMs,
            canReply: payload.canReply,
            replyLabel: payload.replyLabel,
            isCall: false,
            callState: payload.callState,
            callConnectedAtMs: payload.callConnectedAtMs,
            callElapsedMs: payload.callElapsedMs
        )
    }

    func handleInboundPost(_ payload: NotifPostPayload) {
        guard isEnabled else { return }
        if !payload.isCall && mutedPackages.contains(payload.packageName) {
            return
        }
        EcoSyncLogger.log("Notif", "Mirrored notification pkg=\(payload.packageName) isCall=\(payload.isCall)")

        if payload.isCall {
            callStatusMessage = nil
            preActionCallByNotifId.removeValue(forKey: payload.notifId)
            let nowMs = Int64(nowProvider().timeIntervalSince1970 * 1000)
            let resolvedConnectedAtMs: Int64?
            let badge: String

            switch payload.callState {
            case "ended":
                handleInboundDismiss(NotifDismissPayload(notifId: payload.notifId))
                return
            case "active":
                answeredCallIds.insert(payload.notifId)
                let candidateAnchor: Int64
                if let elapsed = payload.callElapsedMs {
                    candidateAnchor = nowMs - max(0, elapsed)
                } else if let connectedAt = payload.callConnectedAtMs {
                    candidateAnchor = connectedAt
                } else {
                    candidateAnchor = callAnchorMsByNotifId[payload.notifId] ?? nowMs
                }
                if let existing = callAnchorMsByNotifId[payload.notifId], abs(candidateAnchor - existing) <= 1_500 {
                    resolvedConnectedAtMs = existing
                } else {
                    callAnchorMsByNotifId[payload.notifId] = candidateAnchor
                    resolvedConnectedAtMs = candidateAnchor
                }
                badge = "Active"
            case "dialing":
                callAnchorMsByNotifId.removeValue(forKey: payload.notifId)
                resolvedConnectedAtMs = nil
                badge = "Dialing"
            case "ending":
                resolvedConnectedAtMs = callAnchorMsByNotifId[payload.notifId] ?? payload.callConnectedAtMs
                badge = "Ending"
            case "unknown":
                callAnchorMsByNotifId.removeValue(forKey: payload.notifId)
                resolvedConnectedAtMs = nil
                badge = "Call"
            default:
                callAnchorMsByNotifId.removeValue(forKey: payload.notifId)
                resolvedConnectedAtMs = nil
                badge = "Incoming"
            }

            let normalizedCall = NotifPostPayload(
                notifId: payload.notifId,
                packageName: payload.packageName,
                appName: payload.appName,
                title: payload.title,
                text: payload.text,
                timestampMs: payload.timestampMs,
                canReply: payload.canReply,
                replyLabel: payload.replyLabel,
                isCall: true,
                callState: payload.callState,
                callConnectedAtMs: resolvedConnectedAtMs,
                callElapsedMs: payload.callElapsedMs
            )
            activeCall = normalizedCall
            let displayedCall = displayPayload(for: normalizedCall)
            upsertHistory(
                notifId: displayedCall.notifId,
                appName: displayedCall.appName,
                title: Self.resolvedCallTitle(for: displayedCall, showCallerIdentity: showCallerIdentity),
                body: displayedCall.text,
                isCall: true,
                outcomeBadge: badge
            )
            if postSystemBannerForCalls {
                presenter.postNotification(displayedCall)
            }
            onUpdate?()
            return
        } else {
            let displayed = displayPayload(for: payload)
            activeNotifications.removeAll { $0.notifId == displayed.notifId }
            activeNotifications.insert(displayed, at: 0)
            if activeNotifications.count > 20 {
                activeNotifications.removeLast(activeNotifications.count - 20)
            }
            let lower = (payload.title + " " + payload.text).lowercased()
            let badge: String? = lower.contains("missed call") ? "Missed Call" : nil
            upsertHistory(
                notifId: displayed.notifId,
                appName: displayed.appName,
                title: displayed.title,
                body: displayed.text,
                isCall: lower.contains("missed call"),
                outcomeBadge: badge
            )
            if postSystemBannerForNonCalls {
                presenter.postNotification(displayed)
            }
            onUpdate?()
            return
        }
    }

    func handleInboundDismiss(_ payload: NotifDismissPayload) {
        let notifId = payload.notifId
        if let call = activeCall, call.notifId == notifId {
            let preAction = preActionCallByNotifId.removeValue(forKey: notifId)
            let connectedAnchor = callAnchorMsByNotifId.removeValue(forKey: notifId) ?? call.callConnectedAtMs
            let wasActive = call.callState == "active"
                || preAction?.callState == "active"
                || answeredCallIds.contains(notifId)
            let wasDialing = call.callState == "dialing" || preAction?.callState == "dialing"

            let outcome: String
            if wasActive, let connectedAt = connectedAnchor {
                let dur = CallDurationFormatter.format(since: connectedAt, now: nowProvider())
                outcome = "Answered · \(dur)"
            } else if answeredCallIds.contains(notifId) {
                outcome = "Answered"
            } else if declinedCallIds.contains(notifId) {
                outcome = "Declined"
            } else if wasDialing {
                outcome = "Canceled"
            } else {
                outcome = "Missed Call"
            }
            updateHistoryOutcome(notifId: notifId, outcome: outcome)
            activeCall = nil
            callStatusMessage = nil
            declinedCallIds.remove(notifId)
            answeredCallIds.remove(notifId)
        }
        activeNotifications.removeAll { $0.notifId == notifId }
        presenter.removeNotification(notifId: notifId)
        onUpdate?()
    }

    func sendReply(notifId: String, replyText: String) {
        let trimmed = replyText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        EcoSyncLogger.log("Notif", "Sending quick reply notifId=\(notifId.prefix(8))...")
        updateHistoryOutcome(notifId: notifId, outcome: "Replied")
        onSendReply?(NotifReplyPayload(notifId: notifId, replyText: trimmed))
        onUpdate?()
    }

    func dismissFromMac(notifId: String) {
        if activeCall?.notifId == notifId {
            activeCall = nil
        }
        activeNotifications.removeAll { $0.notifId == notifId }
        updateHistoryOutcome(notifId: notifId, outcome: "Dismissed")
        presenter.removeNotification(notifId: notifId)
        if syncDismissals {
            onSendDismiss?(NotifDismissPayload(notifId: notifId))
        }
        onUpdate?()
    }

    func sendCallAction(notifId: String, action: String) {
        EcoSyncLogger.log("Call", "Sending call action=\(action)")
        callStatusMessage = nil
        if action == "decline" || action == "end" {
            if let current = activeCall, current.notifId == notifId {
                if preActionCallByNotifId[notifId] == nil {
                    preActionCallByNotifId[notifId] = current
                }
                let wasActiveOrDialing = current.callState == "active"
                    || current.callState == "dialing"
                    || answeredCallIds.contains(notifId)
                if !wasActiveOrDialing {
                    declinedCallIds.insert(notifId)
                }
                activeCall = NotifPostPayload(
                    notifId: current.notifId,
                    packageName: current.packageName,
                    appName: current.appName,
                    title: current.title,
                    text: wasActiveOrDialing ? "Ending call on phone…" : "Declining on phone…",
                    timestampMs: current.timestampMs,
                    canReply: false,
                    replyLabel: nil,
                    isCall: true,
                    callState: "ending",
                    callConnectedAtMs: current.callConnectedAtMs,
                    callElapsedMs: current.callElapsedMs
                )
                updateHistoryOutcome(notifId: notifId, outcome: wasActiveOrDialing ? "Ending…" : "Declining…")
            }
            presenter.removeNotification(notifId: notifId)
            onUpdate?()
        } else if action == "answer", let current = activeCall, current.notifId == notifId {
            if preActionCallByNotifId[notifId] == nil {
                preActionCallByNotifId[notifId] = current
            }
            answeredCallIds.insert(notifId)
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
                callConnectedAtMs: nil,
                callElapsedMs: nil
            )
            updateHistoryOutcome(notifId: notifId, outcome: "Connecting…")
            presenter.removeNotification(notifId: notifId)
            onUpdate?()
        }
        onSendCallAction?(CallActionPayload(notifId: notifId, action: action))
    }

    func handleCallActionResult(_ result: CallActionResultPayload) {
        EcoSyncLogger.log("Call", "Call action result action=\(result.action) ok=\(result.ok) err=\(result.error ?? "none")")
        if result.ok {
            if activeCall?.notifId == result.notifId {
                callStatusMessage = nil
            }
            onUpdate?()
            return
        }

        callStatusMessage = result.error ?? "Phone could not complete call action"
        if result.action == "answer" {
            answeredCallIds.remove(result.notifId)
        } else if result.action == "decline" || result.action == "end" {
            declinedCallIds.remove(result.notifId)
        }
        if let previous = preActionCallByNotifId.removeValue(forKey: result.notifId) {
            activeCall = previous
            let badge: String = switch previous.callState {
            case "active": "Active"
            case "dialing": "Dialing"
            default: "Incoming"
            }
            updateHistoryOutcome(notifId: result.notifId, outcome: badge)
        }
        onUpdate?()
    }

    func finalizePendingEndIfNeeded(notifId: String) {
        guard let current = activeCall, current.notifId == notifId, current.callState == "ending" else {
            return
        }
        handleInboundDismiss(NotifDismissPayload(notifId: notifId))
    }

    func clearActive() {
        activeCall = nil
        callStatusMessage = nil
        preActionCallByNotifId.removeAll()
        callAnchorMsByNotifId.removeAll()
        declinedCallIds.removeAll()
        answeredCallIds.removeAll()
        activeNotifications.removeAll()
        presenter.removeAllMirrored()
        onUpdate?()
    }

    func clearHistory() {
        history.removeAll()
        onUpdate?()
    }

    func clearAll() {
        clearActive()
        clearHistory()
    }

    // MARK: - History Helpers

    private func upsertHistory(
        notifId: String,
        appName: String,
        title: String,
        body: String,
        isCall: Bool,
        outcomeBadge: String?
    ) {
        if let idx = history.firstIndex(where: { $0.notifId == notifId }) {
            let existing = history[idx]
            history[idx] = MirroredHistoryItem(
                id: existing.id,
                notifId: notifId,
                appName: appName,
                title: title,
                body: body,
                timestamp: existing.timestamp,
                isCall: isCall,
                outcomeBadge: outcomeBadge ?? existing.outcomeBadge
            )
        } else {
            let item = MirroredHistoryItem(
                id: UUID(),
                notifId: notifId,
                appName: appName,
                title: title,
                body: body,
                timestamp: nowProvider(),
                isCall: isCall,
                outcomeBadge: outcomeBadge
            )
            history.insert(item, at: 0)
            if history.count > 50 {
                history.removeLast(history.count - 50)
            }
        }
    }

    private func updateHistoryOutcome(notifId: String, outcome: String) {
        if let idx = history.firstIndex(where: { $0.notifId == notifId }) {
            history[idx].outcomeBadge = outcome
        }
    }
}
