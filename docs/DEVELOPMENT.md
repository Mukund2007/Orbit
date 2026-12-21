# Orbit development setup

## macOS

Requirements are macOS 14 or later, Xcode, XcodeGen, and an Apple Developer Team for local signing.

```bash
cd macos
cp Local.xcconfig.example Local.xcconfig
# Set DEVELOPMENT_TEAM in macos/Local.xcconfig.
xcodegen generate
cd ..
xcodebuild test -project macos/EcoSyncMac.xcodeproj -scheme EcoSyncMac -destination 'platform=macOS'
```

## Android

Requirements are Android 10 or later, the Android SDK, and Gradle. Set `sdk.dir` in `android/local.properties`.

```bash
cd android
./gradlew testDebugUnitTest assembleDebug
~/Library/Android/sdk/platform-tools/adb -s <SERIAL> install -r app/build/outputs/apk/debug/app-debug.apk
```

## Local Mac disk image

A local disk image can be built from a compiled app bundle. Public downloads require a Developer ID signed and notarized app.

```bash
scripts/package-macos-dmg.sh \
  ~/Library/Developer/Xcode/DerivedData/EcoSyncMac-*/Build/Products/Release/EcoSyncMac.app \
  dist/Orbit-macOS.dmg
```
