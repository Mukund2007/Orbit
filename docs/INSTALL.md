# EcoSync — Build & Install Guide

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
   - Enable **Notification Access** for EcoSync in Android Settings. If **Restricted setting** appears on Android 13+, open **Settings → Apps → EcoSync → ⋮ → Allow restricted settings** and retry.
   - Disable battery optimization for EcoSync (**Unrestricted**) on Samsung One UI / Android so the foreground service stays connected when the screen is off.
