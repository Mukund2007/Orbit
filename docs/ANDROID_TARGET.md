# EcoSync Android Target SDK & Platform Requirements

This document captures Android platform requirements for EcoSync based on Android's official developer documentation (`developer.android.com`).

---

## 1. Newest Stable `targetSdk`

- **Newest stable release:** **Android 16 (API level 36)** (`targetSdk = 36`, `compileSdk = 36`).
- Google Play requires new apps and app updates to target **Android 16 (API 36)** or higher (with **Android 15 / API 35** as the baseline for existing apps).
- **EcoSync Choice:** `minSdk = 26` (Android 8.0) and `targetSdk = 36` (Android 16).
- *Source:* Android Developer docs — *Target API level requirements for Google Play apps* (`developer.android.com`).

---

## 2. Foreground Service Type Prerequisites (Android 14+ / API 34+)

Apps targeting API 34+ must declare `android:foregroundServiceType` on `<service>`, declare the matching `FOREGROUND_SERVICE_*` permission, and satisfy runtime prerequisites before calling `startForeground()`.

### `connectedDevice` (Chosen for EcoSync's Persistent LAN Socket)
- **Manifest attribute:** `android:foregroundServiceType="connectedDevice"`
- **Manifest permission:** `android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE`
- **Prerequisites (at least one required):**
  - Manifest permission: `CHANGE_NETWORK_STATE`, `CHANGE_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE`, `NFC`, or `TRANSMIT_IR`; **or**
  - Granted runtime permission: `BLUETOOTH_CONNECT`, `BLUETOOTH_ADVERTISE`, `BLUETOOTH_SCAN`, `UWB_RANGING`, or Companion Device background permissions.
- EcoSync declares `CHANGE_NETWORK_STATE` and `CHANGE_WIFI_MULTICAST_STATE`, satisfying the `connectedDevice` prerequisite without needing Bluetooth or Location permissions.

### Why NOT `dataSync`
- `FOREGROUND_SERVICE_DATA_SYNC` has no runtime permission prerequisite, **but** starting in **Android 15 (API 35)**, `dataSync` services are capped at **6 hours per 24-hour period** (`Service.onTimeout(int, int)` triggers a fatal `RemoteServiceException` if `stopSelf()` is not called) and cannot be launched from `BOOT_COMPLETED`.
- *Sources:* Android Developer docs — *Foreground service types* & *Behavior changes: Apps targeting Android 15 or higher* (`developer.android.com`).

---

## 3. `NotificationListenerService` Changes (Android 15+ / API 35+)

*(For future Phase 3 — not implemented in Phase 1.)*
- **Sensitive Content / OTP Redaction:** On Android 15+, untrusted `NotificationListenerService` implementations receive `"Sensitive notification content hidden"` instead of OTPs or sensitive notification text unless the app holds `android.permission.RECEIVE_SENSITIVE_NOTIFICATIONS`.
- **`RECEIVE_SENSITIVE_NOTIFICATIONS`:** Has `signature|role` protection level (restricted to system roles / qualified `COMPANION_DEVICE_WATCH` profiles, not available to general third-party apps).
- **Screenshare Protection:** Sensitive notification content is automatically hidden during active screen-sharing sessions.
- *Source:* Android Developer docs — *Behavior changes: Apps targeting Android 15 or higher (Notification / Sensitive content)* (`developer.android.com`).

---

## 4. Local Network Permission (`ACCESS_LOCAL_NETWORK`)

- **Permission name:** `android.permission.ACCESS_LOCAL_NETWORK` (Nearby Devices permission group).
- **Enforcement:** Enforced starting in **Android 17 (API level 37)** for apps targeting SDK 37+ when communicating with local IP addresses (raw sockets, mDNS, SSDP, `NsdManager`). Earlier opt-in `RESTRICT_LOCAL_NETWORK` behavior in Android 16 is deprecated in favor of API 37 enforcement.
- **At our chosen `targetSdk = 36` (Android 16):** `ACCESS_LOCAL_NETWORK` is **not enforced**; standard `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, and `CHANGE_WIFI_MULTICAST_STATE` suffice. (`NEARBY_WIFI_DEVICES` is only needed if using Wi-Fi scanning, Wi-Fi P2P, or `LocalOnlyHotspot`.)
- *Source:* Android Developer docs — *Local network access / Privacy changes in Android 17* & *Wi-Fi permissions* (`developer.android.com`).

---

## 5. `NsdManager` & Multicast Requirements

- **Manifest permissions:**
  - `android.permission.INTERNET`
  - `android.permission.ACCESS_NETWORK_STATE`
  - `android.permission.ACCESS_WIFI_STATE`
  - `android.permission.CHANGE_WIFI_MULTICAST_STATE`
- **MulticastLock:** Android's Wi-Fi stack filters out multicast packets by default to save power. During active `NsdManager` discovery for `_ecosync._tcp`, acquire `WifiManager.MulticastLock` (`setReferenceCounted(true)`, `acquire()`) and call `release()` as soon as discovery stops so the Wi-Fi chip is not kept awake unnecessarily.
- *Source:* Android Developer docs — *Use network service discovery (`NsdManager`)* & `WifiManager.MulticastLock` (`developer.android.com`).

---

## 6. "Restricted Settings" for Sideloaded APKs (Android 13+ / API 33+)

- Apps installed via sideloaded APKs (outside session-based app stores) are blocked from enabling `NotificationListenerService` or Accessibility Services, showing *"Restricted setting — For your security, this setting is currently unavailable."*
- **How to enable when needed (Phase 3+):**
  1. Attempt to toggle the restricted permission once so Android registers the blocked attempt.
  2. Open **Settings → Apps → EcoSync → ⋮ (three-dot menu) → Allow restricted settings** and authenticate with PIN/biometric.
  3. Return to the permission screen and enable the toggle.
- *Note:* Phase 1 (pairing, foreground service, `NsdManager`, QR camera) does **not** use `NotificationListenerService` or Accessibility Services, so Phase 1 sideloading is not blocked by Restricted Settings.
- *Source:* Android Developer / Google Help documentation — *Restricted settings on Android 13+* (`support.google.com` / `developer.android.com`).

---

## Unconfirmed / Device-Specific Items
- Exact URLs in search results were Google grounding redirect links, so page titles are cited rather than raw canonical URLs.
- OEM-specific behavior (such as Samsung One UI background/sleeping-app policies) is not part of AOSP docs and will be verified directly on the target Samsung device during Android testing.
