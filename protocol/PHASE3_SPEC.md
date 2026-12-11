# EcoSync Protocol Specification — Phase 3 (Notifications, Quick Replies & Call Controls)

**Protocol Version (`v`):** `1`  
**Transport:** Existing Phase 1/2 pinned-TLS 1.3 WebSocket (`EcoSyncServer` ↔ `EcoSyncService`)

---

## 1. Notification Mirroring & Quick Replies

### 1.1 `notif_post` (Android → Mac)
```json
{
  "notifId": "sha256-of-sbn-key",
  "packageName": "com.whatsapp",
  "appName": "WhatsApp",
  "title": "Alex",
  "text": "Hey, are you free?",
  "timestampMs": 1733550000000,
  "canReply": true,
  "replyLabel": "Reply",
  "isCall": false,
  "callState": "ringing | dialing | active | null",
  "callConnectedAtMs": 1733550005000,
  "callElapsedMs": 1200
}
```
- `title` is capped at 256 characters; `text` is capped at 2,048 characters (keeping total envelope well under 64 KB).
- `isCall`: `true` when `Notification.CATEGORY_CALL` or `Notification.CallStyle` is detected and call actions/type are present.
- `callState`: `"ringing"` (show Answer/Decline), `"dialing"` (outgoing before remote pickup; show End without active timer), or `"active"` (show live ticking call duration + End Call).
- `callConnectedAtMs` & `callElapsedMs`: `callConnectedAtMs` comes from Android's call connect time (`Notification.when` when transitioning to ongoing, even when `EXTRA_SHOW_CHRONOMETER` is unset on OEM dialers); `callElapsedMs` lets Mac anchor its local timer to eliminate cross-device clock skew.
- **Privacy / Logging:** Never log `title`, `text`, or `replyText`; log only `type`, `id`, and `packageName`.

### 1.2 `notif_dismiss` (Android ↔ Mac)
```json
{
  "notifId": "sha256-of-sbn-key"
}
```
- Android → Mac: removes the notification / call popup on Mac.
- Mac → Android: dismisses the notification on Android (`cancelNotification`).

### 1.3 `notif_reply` (Mac → Android)
```json
{
  "notifId": "sha256-of-sbn-key",
  "replyText": "On my way!"
}
```
- Android populates the cached `RemoteInput` `Notification.Action` and fires `actionIntent.send(...)`.

### 1.4 `notif_reply_result` (Android → Mac)
```json
{
  "notifId": "sha256-of-sbn-key",
  "ok": true,
  "error": null
}
```

---

## 2. Incoming & Ongoing Call Controls (`call_action`, `call_action_result`)

### 2.1 `call_action` (Mac → Android)
```json
{
  "notifId": "sha256-of-sbn-key",
  "action": "answer | decline | end"
}
```
- For system dialer notifications (e.g., `com.samsung.android.incallui`, `com.google.android.dialer`) or when a `PendingIntent` is an Activity launcher (`PendingIntent.isActivity`), Android invokes `TelecomManager.acceptRingingCall()` / `TelecomManager.endCall()` (`ANSWER_PHONE_CALLS`) **first**, because OEM `CallStyle` hang-up `PendingIntent`s may only launch an Activity instead of ending the call.
- For VoIP apps that expose non-activity Broadcast/Service `PendingIntent`s (e.g., WhatsApp/Meet), Android triggers the `PendingIntent` first and falls back to `TelecomManager` if needed.
- Mac keeps the call card in `"connecting"` / `"ending"` until Android sends `call_action_result` / `notif_dismiss` rather than dismissing prematurely on click.

### 2.2 `call_action_result` (Android → Mac)
```json
{
  "notifId": "sha256-of-sbn-key",
  "action": "answer | decline | end",
  "ok": true,
  "error": null
}
```
- If `ok` is `false`, Mac reverts `"connecting"` / `"ending"` back to the live call state and surfaces `error` instead of hiding the HUD or recording a false disconnect.
- **Platform Limitation (Audio Routing):** Cellular PSTN call audio (`USAGE_VOICE_COMMUNICATION`) cannot be captured or injected over Wi-Fi by third-party Android apps (`AudioPlaybackCapture` excludes voice calls). Answering from Mac answers the call on the phone itself (or speaker/Bluetooth headset if connected).
