# Orbit — Android ↔ macOS Local Wi-Fi Companion

## Preview downloads

- [Orbit for Android 10+ · 0.1.4 APK](https://github.com/Mukund2007/Orbit/releases/download/preview-0.1.4/Orbit-Android-0.1.4.apk) — optional notification mirroring is back. Keep Play Protect enabled and allow a scan if prompted. See the [setup guide](https://github.com/Mukund2007/Orbit/releases/tag/preview-0.1.4) for notification access and app filters.
- [Orbit for Mac · 0.1.0 DMG](https://github.com/Mukund2007/Orbit/releases/download/preview-0.1.4/Orbit-macOS.dmg) — this preview is not notarized. Read the [release notice](https://github.com/Mukund2007/Orbit/releases/tag/preview-0.1.4) before installing.


Orbit connects **Android** (Kotlin + Jetpack Compose, `minSdk 29`, `targetSdk 37`) and **macOS** (Swift + SwiftUI, macOS `14.0+`) over a pinned **TLS 1.3 WebSocket** with **Bonjour / mDNS (`_ecosync._tcp`)** discovery. Devices communicate over the local network without a cloud relay.

---

## Repository Structure

```text
ecosync/
├── README.md                  # Project overview, architecture, and build/test guide
├── .gitignore                 # Xcode, Android, Gradle, and local secret exclusions
├── .github/workflows/         # Separate Android and macOS CI builds
├── protocol/
│   ├── PHASE1_SPEC.md         # Pairing, TLS pinning, heartbeat, reconnect, unpair
│   ├── PHASE2_SPEC.md         # Clipboard sync & chunked SHA-256 file transfers
│   ├── PHASE3_SPEC.md         # Notification mirroring, quick replies & call controls
│   └── PHASE4_SPEC.md         # Sound, brightness, battery, wallpaper & app launcher
├── macos/
│   ├── project.yml            # XcodeGen source of truth (generates EcoSyncMac.xcodeproj)
│   ├── Local.xcconfig.example # Copy to Local.xcconfig (gitignored) with your Team ID
│   ├── EcoSyncMac/            # SwiftUI menu bar app + companion window
│   └── EcoSyncMacTests/       # Unit & loopback TLS WebSocket tests (65 tests)
├── android/
│   ├── app/src/main/          # Compose UI, ForegroundService, NotificationListener, NSD
│   └── app/src/test/          # JVM unit tests (47 tests)
└── docs/
    ├── ANDROID_TARGET.md      # Android 17 / targetSdk 37 & permission notes
    ├── INSTALL.md             # Setup & sideload notes
    └── RELEASE_AUDIT.md       # Friend and store release readiness review
```

---

## Implemented Features

### Phase 1 — Discovery, Pinned TLS Pairing & Persistent Connection
- **Nearby pairing & pinning:** Compare the Mac ID and enter a single-use 8-digit code (5-minute lifetime) with rate-limited lockout (3 failures), SHA-256 leaf-certificate fingerprint pinning (`X509TrustManager` on Android, `SecIdentity` in macOS login keychain), and Keystore-backed 32-byte `deviceSecret` for passwordless reconnects.
- **Resilient Transport:** `NsdManager` `_ecosync._tcp` discovery by `deviceId`, Android `connectedDevice` Foreground Service with `WifiLock` & exponential backoff (`1s` → `30s`), 15s ping / 10s pong timeout, 35s server idle timeout, and `unpair` revocation on both sides.

### Phase 2 — Clipboard & File Sharing (Hardened)
- **Clipboard Sync:** Bi-directional `clip_set` with loop prevention (`originDeviceId` + SHA-256), skipping macOS concealed/transient/1Password pasteboard types and Android `ClipDescription.EXTRA_IS_SENSITIVE`.
- **File Transfers:** Chunked binary WebSocket frames (48 KB chunks, 64 KB envelope cap, SHA-256 verification), path/filename sanitization, free-space & in-flight caps, and MediaStore `Downloads/EcoSync` saving on Android / `~/Downloads` on macOS.

### Phase 3 — Notifications, Quick Replies & Call Controls
- **Notification Mirroring:** Android `NotificationListenerService` mirrors notifications to macOS (`UNUserNotificationCenter` + floating top-right HUD) with inline **Quick Reply** (`RemoteInput`), dismissal sync, per-app toggles, and a **Notification & Call History** view (`Replied`, `Missed Call`, `Declined`, `Answered · mm:ss`).
- **Call Controls & Timing:** Answers/declines/ends calls via `TelecomManager` (`ANSWER_PHONE_CALLS`) first for system dialers (and non-activity `PendingIntent`s for VoIP apps), tracks `CALL_STATE_IDLE` via `TelephonyCallback`, and anchors live call duration to Mac's clock using `callElapsedMs` + `Notification.when`.

### Phase 4 — Device Controls, Battery, Wallpaper & Apps Grid
- **Sound & Brightness:** Control Phone media volume, Mute, and Ringer Mode (`Normal` / `Vibrate` / `Silent`) from Mac; control Mac volume (`CoreAudio`), Mute, and display brightness (`DisplayServices` via `com.apple.backlightd` sandbox exception) from Android.
- **Battery & Wallpaper:** Displays Phone battery % + charging bolt in the Mac menu bar pill and companion card; displays Mac battery % + charging status in the Android notification bar. Automatically syncs a wallpaper-color preview, or the static wallpaper with optional All files access.
- **Phone Apps Grid:** Syncs installed launcher apps (`apps_list` in 10-app batches) with search and remote `launch_app`.
- **UI & Persistence:** Material 3 Dynamic Color UI on Android; split companion window, compact frosted-glass menu bar popover, and System Settings-style **Settings** panes on macOS; sync toggles and custom device names persist across disconnects and restarts.

---

## Development

Developers can find local build and test commands in [`docs/DEVELOPMENT.md`](docs/DEVELOPMENT.md).

### GitHub checks

Android and macOS have separate GitHub Actions workflows. Each runs when its app or the shared protocol changes. The workflows validate builds and tests. See [`docs/RELEASING.md`](docs/RELEASING.md) for signing and release steps, and [`docs/RELEASE_AUDIT.md`](docs/RELEASE_AUDIT.md) for the remaining store work.
