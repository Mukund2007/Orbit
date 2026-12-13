# EcoSync Known Limitations

This document records verified platform constraints, security tradeoffs, and unverified areas in the current EcoSync implementation (`android/` `minSdk 29` / `targetSdk 37`, `macos/` `macOS 14.0+`).

---

## 1. Live Call Audio Routing Is Not Supported
- **Current behavior:** EcoSync mirrors call state, caller identity, live duration, and remote **Answer / Decline / End** actions (`TelecomManager` + non-activity `PendingIntent`s), while call audio remains on the phone (or a paired Bluetooth headset).
- **Why:** Android 10+ restricts `MediaRecorder.AudioSource.VOICE_CALL` / `CAPTURE_AUDIO_OUTPUT` to `signature|privileged` system apps and excludes `USAGE_VOICE_COMMUNICATION` from `AudioPlaybackCaptureConfiguration`. Classic Bluetooth HFP routing via macOS `IOBluetoothHandsFreeDevice` has not been prototype-verified on modern macOS/S23 hardware (see [`docs/CALL_AUDIO_RESEARCH.md`](CALL_AUDIO_RESEARCH.md)).

## 2. Android 15–17 OTP & Sensitive Notification Redaction
- **Behavior:** On Android 15+, the OS (`SensitiveContentProtectionManager`) redacts OTP/sensitive notification content before third-party `NotificationListenerService` apps receive it unless they hold the `signature|role` permission `RECEIVE_SENSITIVE_NOTIFICATIONS`.
- **EcoSync handling:** EcoSync does not request privileged roles. Instead, it drops `VISIBILITY_SECRET`, `rankingVisibility == VISIBILITY_SECRET`, and localized `redacted_notification_message` placeholders on the phone, and scrubs sensitive/OTP notification titles before sending and again on Mac display (`NotificationSanitizer`, `NotificationBridge`).

## 3. Background Activity Launch (`launch_app`) When Locked or Backgrounded
- **Behavior:** Android 10–17 restricts starting activities from a background or `connectedDevice` foreground service (`docs/ANDROID_TARGET.md` §7). When EcoSync has no visible foreground activity or the S23 screen is locked, `ActivityTaskManager` may block `startActivity()` for a remote `launch_app` request—sometimes silently without throwing an exception in the caller.
- **Current handling:** `EcoSyncService` catches exceptions and reports them in `launch_app_result`, but silent `ActivityTaskManager` background aborts cannot always be detected in-process. `SYSTEM_ALERT_WINDOW` is intentionally omitted.

## 4. Phone → Mac Background Clipboard Restrictions (Android 10+)
- **Behavior:** Android 10+ denies background clipboard reads unless the app is the active input method, holds focus, or is triggered explicitly from UI/system controls.
- **Current handling:** EcoSync intentionally avoids an `AccessibilityService` background hook. **Mac → Phone** clipboard sync runs automatically while connected; **Phone → Mac** sync runs when EcoSync is foregrounded or via the Quick Settings tile (`ClipboardTileService`).

## 5. Sideloaded APK "Restricted Settings" (Android 13+)
- **Behavior:** Sideloaded debug/release APKs block enabling Notification Access until the user explicitly grants **Settings → Apps → EcoSync → ⋮ → Allow restricted settings** after the first blocked toggle attempt (`docs/ANDROID_TARGET.md` §6).

## 6. Battery Optimization, Hotspot Reconnects & Mac Sleep/Wake
- **Samsung One UI / Doze:** Reliable background reconnects require setting EcoSync's battery usage to **Unrestricted** (`isIgnoringBatteryOptimizations = true`); otherwise Android standby buckets and Doze throttle background network sockets.
- **Verification status (unconfirmed on `c0b60e2`+):** Live Mobile Hotspot off/on recovery (**Test 1**), Mac sleep/wake HFP/Wi-Fi/listener recovery (**Test 2**), and 30-minute unplugged screen-off stability (**Test 3**) have not yet completed clean hardware runs with outage verification.

## 7. macOS Code Signing & Sandbox Capabilities
- **Personal Team limitations (`docs/INSTALL.md`):** Debug/local builds signed with a free Apple Personal Team work with App Sandbox hardware permissions (`com.apple.security.app-sandbox`), but cannot be notarized (`Developer ID Application`) for Gatekeeper distribution or use restricted capabilities such as App Groups (needed for future Share Extensions or Desktop Widgets).
