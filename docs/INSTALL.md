# EcoSync — Build & Install Guide

## Prerequisites
- **macOS:** macOS 14.0+, Xcode, `xcodegen` (`brew install xcodegen`), and an Apple Developer Team ID.
- **Android:** Android 8.0+ (API 26+) device, Android SDK / Gradle, and `adb` for sideloading.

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

## 2. Android App (`EcoSyncAndroid`)
*(APK build steps, `adb install` sideloading instructions, and Samsung/Android battery optimization settings will go here once Android Phase 1 is built.)*
