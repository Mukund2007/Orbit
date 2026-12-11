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
  "callState": "ringing | active | null",
  "callConnectedAtMs": 1733550005000
}
```
- `title` is capped at 256 characters; `text` is capped at 2,048 characters (keeping total envelope well under 64 KB).
- `isCall`: `true` when `Notification.CATEGORY_CALL` is detected and Answer/Decline/Hang-up actions are available.
- `callState`: `"ringing"` (show Answer/Decline) or `"active"` (show live ticking call duration from `callConnectedAtMs` + End Call).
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

## 2. Incoming Call Controls (`call_action`)

### `call_action` (Mac → Android)
```json
{
  "notifId": "sha256-of-sbn-key",
  "action": "answer | decline"
}
```
- Android triggers the matching `Notification.Action` (`PendingIntent`) on the active `CATEGORY_CALL` notification (works for both the Phone dialer and VoIP calls such as WhatsApp/Meet), and optionally falls back to `TelecomManager` (`ANSWER_PHONE_CALLS`) when available.
- **Platform Limitation (Audio Routing):** Cellular PSTN call audio (`USAGE_VOICE_COMMUNICATION`) cannot be captured or injected over Wi-Fi by third-party Android apps (`AudioPlaybackCapture` excludes voice calls). Answering from Mac answers the call on the phone itself (or speaker/Bluetooth headset if connected).
