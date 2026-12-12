# EcoSync Android Target SDK & Platform Requirements

This document captures Android platform requirements for EcoSync based on Android's official developer documentation (`developer.android.com`).

---

## 1. Newest Stable `targetSdk` & SDK 37 Availability

- **Newest stable Android release:** **Android 17 (API level 37)** (stable release June 16, 2026; SDK platform `android-37` is released and installable via Android SDK Manager / `sdkmanager`).
- **EcoSync Plan:** `compileSdk = 37`, `targetSdk = 37` (Android 17), `minSdk = 29` (Android 10).
- *Unconfirmed locally:* On this build machine, `~/Library/Android/sdk/platforms/` currently contains only `android-36` and `cmdline-tools`/`sdkmanager` is not installed, so `android-37` installability on this specific machine is pending SDK Manager / `cmdline-tools` installation.
- *Source:* Android Developer docs — *Android 17 / API level 37 release & behavior changes* (`developer.android.com`).

---

## 2. Local Network Permission (`ACCESS_LOCAL_NETWORK`) — Enforced at `targetSdk 37`

- **Permission name:** `android.permission.ACCESS_LOCAL_NETWORK` (Nearby Devices permission group).
- **Enforcement:** Starting with **Android 17 (API level 37)**, local network access (raw LAN sockets, mDNS, SSDP, `NsdManager`) is **blocked by default** for apps targeting API 37+. Apps targeting API 36 or lower still receive transitional implicit access via `INTERNET`.
- **EcoSync Plan (API 37):**
  1. Declare `<uses-permission android:name="android.permission.ACCESS_LOCAL_NETWORK" />` in `AndroidManifest.xml`.
  2. Request `ACCESS_LOCAL_NETWORK` at runtime (on API 37+ / `Build.VERSION_CODES` for Android 17) with a plain-language rationale explaining why EcoSync needs local Wi-Fi access to connect directly to the user's paired Mac.
  3. Handle denial and **later revocation** gracefully: expose a distinct **`PERMISSION_MISSING`** connection state in the UI with a direct action to grant/open App Settings.
  4. **Timeout disambiguation:** Because a missing `ACCESS_LOCAL_NETWORK` permission on Android 17 causes local IP socket connections to time out or fail with `EPERM`, always check `ContextCompat.checkSelfPermission(..., ACCESS_LOCAL_NETWORK)` **before** treating a TCP/WebSocket timeout as a network failure; if missing, transition to `PERMISSION_MISSING` instead of retrying with backoff.
- *Source:* Android Developer docs — *Local network protections / `ACCESS_LOCAL_NETWORK` in Android 17* (`developer.android.com`).

---

## 3. Foreground Service Type Prerequisites (Android 14+ / API 34+)

Apps targeting API 34+ must declare `android:foregroundServiceType` on `<service>`, declare the matching `FOREGROUND_SERVICE_*` permission, and satisfy runtime prerequisites before calling `startForeground()`.

### `connectedDevice` (Chosen for EcoSync's Persistent LAN Socket)
- **Manifest attribute:** `android:foregroundServiceType="connectedDevice"`
- **Manifest permission:** `android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE`
- **Prerequisites (at least one required):**
  - Manifest permission: `CHANGE_NETWORK_STATE`, `CHANGE_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE`, `NFC`, or `TRANSMIT_IR`; **or**
  - Granted runtime permission: `BLUETOOTH_CONNECT`, `BLUETOOTH_ADVERTISE`, `BLUETOOTH_SCAN`, `UWB_RANGING`, or Companion Device background permissions.
- EcoSync declares `CHANGE_NETWORK_STATE` and `CHANGE_WIFI_MULTICAST_STATE`, satisfying the `connectedDevice` prerequisite without needing Bluetooth or Location permissions.

### Why NOT `dataSync`
- Starting in **Android 15 (API 35)**, `dataSync` services are capped at **6 hours per 24-hour period** (`Service.onTimeout(int, int)` triggers a fatal `RemoteServiceException` if `stopSelf()` is not called) and cannot be launched from `BOOT_COMPLETED`.
- *Sources:* Android Developer docs — *Foreground service types* & *Behavior changes: Apps targeting Android 15 or higher* (`developer.android.com`).

---

## 4. `NotificationListenerService` Changes (Android 15+ — Applies to `targetSdk 37`)

*(For future Phase 3 — not implemented in Phase 1.)*
- **Applies to `targetSdk 37`:** Yes — Android 15 (API 35) behavior changes are cumulative and continue to apply to apps targeting Android 16 (API 36) and Android 17 (API 37).
- **Sensitive Content / OTP Redaction (Android 15+ / API 35+, verified for `targetSdk 37`):** Starting in Android 15 (API 35), Android automatically redacts notifications containing one-time passcodes (OTPs) or sensitive financial/personal content before delivering them to untrusted `NotificationListenerService` implementations, replacing the text with `"Sensitive notification content hidden"` unless the app holds `android.permission.RECEIVE_SENSITIVE_NOTIFICATIONS`. That permission has protection level `signature|role` (reserved for system roles / qualified `COMPANION_DEVICE_WATCH` profiles, not available to general third-party or sideloaded apps; only overridable locally for debugging via `adb shell appops set com.ecosync.app RECEIVE_SENSITIVE_NOTIFICATIONS allow`). Because EcoSync targets API 37 and runs on Android 15–17 without that role, OTPs are redacted by the OS, and `EcoSyncNotificationListener` additionally skips `Notification.VISIBILITY_SECRET`, sensitive content flags, and the `"Sensitive notification content hidden"` placeholder so redacted OTPs and secret notifications are never mirrored to Mac.
- *Source:* Android Developer docs — *NotificationListenerService* & Android 15 behavior changes (`developer.android.com`).
- **Screenshare Protection:** Sensitive notification content is hidden during active screen-sharing sessions.
- *Source:* Android Developer docs — *Behavior changes: Apps targeting Android 15 or higher (Sensitive notifications)* (`developer.android.com`).

---

## 5. `NsdManager` & Multicast Requirements

- **Manifest permissions:**
  - `android.permission.INTERNET`
  - `android.permission.ACCESS_NETWORK_STATE`
  - `android.permission.ACCESS_WIFI_STATE`
  - `android.permission.CHANGE_WIFI_MULTICAST_STATE`
  - `android.permission.ACCESS_LOCAL_NETWORK` (required at runtime on Android 17 / `targetSdk 37`)
- **MulticastLock:** Acquire `WifiManager.MulticastLock` (`setReferenceCounted(true)`, `acquire()`) during active `NsdManager` discovery for `_ecosync._tcp` so the Wi-Fi hardware multicast filter does not drop mDNS packets, and call `release()` when discovery stops.
- *Source:* Android Developer docs — *Use network service discovery (`NsdManager`)* & `WifiManager.MulticastLock` (`developer.android.com`).

---

## 6. "Restricted Settings" for Sideloaded APKs (Android 13+ / API 33+)

- Apps installed via sideloaded APKs (outside session-based app stores) are blocked from enabling `NotificationListenerService` or Accessibility Services, showing *"Restricted setting — For your security, this setting is currently unavailable."*
- **How to enable when needed (Phase 3+):**
  1. Attempt to toggle the restricted permission once so Android registers the blocked attempt.
  2. Open **Settings → Apps → EcoSync → ⋮ (three-dot menu) → Allow restricted settings** and authenticate with PIN/biometric.
  3. Return to the permission screen and enable the toggle.
- *Note:* Phase 1 (pairing, foreground service, `NsdManager`, QR camera) does **not** use `NotificationListenerService` or Accessibility Services, so Phase 1 sideloading is not blocked by Restricted Settings.
- *Source:* Android Developer / Google Help documentation — *Restricted settings on Android 13+* (`developer.android.com` / `support.google.com`).

---

## 7. Background Activity Launches (`launch_app`) from a Foreground Service (Android 10–17)

- **System Behavior:** Under Android's *Restrictions on starting activities from the background* (`developer.android.com/guide/components/activities/background-activity-launch-restrictions`), having a running `Service` / foreground service does **not** grant background activity launch (BAL) privileges. When EcoSync is in the background or the screen is locked and `EcoSyncService` calls `startActivity(intent)` for another app, Android's `ActivityTaskManager` may block the launch silently (without throwing a Java exception to the caller) unless an exemption applies (for example, EcoSync has a visible foreground activity, or holds an active `PendingIntent` BAL opt-in from a user tap).
- **EcoSync's Behavior:** `EcoSyncService` attempts `startActivity(intent)` directly and reports `launch_app_result` (`ok: true` when `startActivity` dispatches without throwing, or `ok: false` with the exception/missing-intent reason). Note that on Android 14–17, `startActivity` may return normally even when `ActivityTaskManager` aborts the background launch in system logs.
- **Compliant Alternatives & Tradeoffs (without `SYSTEM_ALERT_WINDOW`):**
  1. **Tap-to-Open Notification (Recommended):** Post a high-priority notification with a `PendingIntent` to launch the target app when the user taps it on the phone. *Tradeoff:* Requires one tap on the phone, but 100% compliant with Android BAL rules and works reliably when backgrounded or after unlocking.
  2. **Open EcoSync in Foreground:** Keep EcoSync's activity visible while using remote app launching from Mac. *Tradeoff:* Works immediately with zero extra permissions, but not usable while EcoSync is backgrounded.
  3. **`CompanionDeviceManager` (`COMPANION_DEVICE_WATCH` / association):** Companion device associations can grant specific background exemptions for paired hardware. *Tradeoff:* Requires CDM association flow and still does not bypass lock-screen security for arbitrary third-party apps.

---

## Unconfirmed Items
- Exact `android.Manifest.permission.ACCESS_LOCAL_NETWORK` constant availability and `Build.VERSION_CODES` constant name in `android-37` SDK headers cannot be confirmed locally until SDK Platform 37 is installed on this Mac.
- Samsung One UI 9.0-specific permission dialog wording and background battery behavior will be verified directly on the Galaxy S23 during device testing.
