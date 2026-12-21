# Orbit — Build & Install Guide

## Prerequisites
- **macOS:** macOS 14.0+, Xcode, `xcodegen` (`brew install xcodegen`), and an Apple Developer Team ID.
- **Android:** Android 10+ (API 29+) device, Android SDK / Gradle, and `adb` for sideloading.

## 1. macOS App (`EcoSyncMac`)
1. Install XcodeGen:
   ```bash
   brew install xcodegen
   ```
2. Copy `macos/Local.xcconfig.example` to `macos/Local.xcconfig` and set your own Apple Developer Team ID:
   ```bash
   cp macos/Local.xcconfig.example macos/Local.xcconfig
   # Edit macos/Local.xcconfig: DEVELOPMENT_TEAM = YOUR_TEAM_ID
   ```
3. Generate the Xcode project and build:
   ```bash
   cd macos
   xcodegen generate
   xcodebuild -project EcoSyncMac.xcodeproj -scheme EcoSyncMac -configuration Debug build
   ```

### macOS Developer ID Distribution & Notarization (Reference Only)
To distribute `EcoSyncMac.app` outside Xcode/TestFlight:
1. Ensure a **Developer ID Application** certificate for your Team ID is installed in your login keychain and `CODE_SIGN_STYLE = Manual` / `CODE_SIGN_IDENTITY = "Developer ID Application"` (with Hardened Runtime enabled) is set in your archive/export configuration.
2. Archive the app:
   ```bash
   xcodebuild -project macos/EcoSyncMac.xcodeproj -scheme EcoSyncMac -configuration Release -archivePath build/EcoSyncMac.xcarchive archive
   ```
3. Export the signed `.app` using an `ExportOptions.plist` (`method = developer-id`):
   ```bash
   xcodebuild -exportArchive -archivePath build/EcoSyncMac.xcarchive -exportPath build/export -exportOptionsPlist ExportOptions.plist
   ```
4. Zip and submit for Apple notarization (requires an App Store Connect API key or app-specific password stored in keychain profile `AC_PASSWORD`):
   ```bash
   ditto -c -k --keepParent build/export/EcoSyncMac.app build/EcoSyncMac.zip
   xcrun notarytool submit build/EcoSyncMac.zip --keychain-profile "AC_PASSWORD" --wait
   ```
5. Staple the notarization ticket and verify Gatekeeper acceptance:
   ```bash
   xcrun stapler staple build/export/EcoSyncMac.app
   spctl --assess --type exec --verbose build/export/EcoSyncMac.app
   ```

## 2. Android App (`EcoSyncAndroid`)
1. Copy `android/local.properties.example` (or create `android/local.properties`, gitignored) with `sdk.dir=/Users/<you>/Library/Android/sdk`.
2. **Debug build & sideload:**
   ```bash
   cd android
   ./gradlew assembleDebug
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```
3. **Release build & signing (with R8 minify & resource shrinking):**
   - Generate a release keystore (keep it outside git; `*.jks` and `*.keystore` are gitignored):
     ```bash
     keytool -genkeypair -v -keystore android/release.keystore -alias ecosync -keyalg RSA -keysize 2048 -validity 10000
     ```
   - Copy `android/keystore.properties.example` to `android/keystore.properties` (gitignored) and fill in `storeFile`, `storePassword`, `keyAlias`, and `keyPassword`.
   - Build the minified, shrunk release APK:
     ```bash
     cd android
     ./gradlew assembleRelease
     ```
   - Output APK: `android/app/build/outputs/apk/release/app-release.apk` (or `app-release-unsigned.apk` if `android/keystore.properties` is not present).
4. **Sideloading permissions:**
   - Enable **Notification Access** for Orbit in Android Settings. If **Restricted setting** appears on Android 13+, open **Settings → Apps → Orbit → ⋮ → Allow restricted settings** and retry.
   - Disable battery optimization for Orbit (**Unrestricted**) on Samsung One UI / Android so the foreground service stays connected when the screen is off.

## Reconnecting a paired Mac

On Android, open **Nearby Macs** on the home screen. **Rescan** refreshes the list, **Reconnect** retries the saved Mac, and **Connect** starts first-time pairing.

On macOS, open the connection popover or the network settings pane and look for **Nearby phones**. Allow Orbit under **System Settings → Privacy & Security → Local Network**. If discovery was blocked, return to Orbit and select **Rescan**.

**Visible to nearby Macs** defaults to on while the Android service runs. Other devices on the local network can see the phone model with a temporary suffix. Turn the switch off to stop advertising and receiving reconnect requests. Existing sync and phone-initiated discovery still work.

On the Mac, choose **Show code**. On Android select the Mac, verify that the 12-character Mac ID matches the one in the Mac window, then enter the eight digits on the phone. Never enter the code when the IDs differ. The code expires after five minutes and works once.

Leave auto-reconnect enabled on Android and keep the Orbit service running. When you reopen Orbit on the Mac, Android looks for the saved Mac on the local network and retries its last address. After a long outage, retries can be up to 30 seconds apart.

If the Mac stays offline, check that both devices are on the same Wi-Fi or hotspot. Tap **Scan for paired Mac** on Android to start discovery again. **Resume & Connect** resumes a paused connection. Discovery matches the saved device ID and verifies the pinned certificate. Use a new pairing code when adding a different Mac or replacing a lost or revoked pairing.

Closing the Android screen leaves the foreground service running. **Pause** suspends automatic connections until you resume. **Forget Mac** deletes the pairing after confirmation. After a force-stop, open Orbit on Android again. On supported devices Orbit also restarts after boot or an app update if paired, permitted, unpaused and auto-reconnect is enabled.

## Automatic preview

The preview in the Mac companion window uses a gradient made from Android's home wallpaper colors by default. For a static image on Android 11+, **Settings → Wallpaper colors** opens Android’s optional All files access setting. This grants broad access to shared storage. Leave it off to use colors. Live wallpapers or unreadable files fall back to colors. Click the wallpaper in the Mac sidebar to see the full image without controls or cropping. The preview is a resized JPEG and never changes the Mac desktop.
