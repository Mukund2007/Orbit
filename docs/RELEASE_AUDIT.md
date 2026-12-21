# Orbit release readiness audit

This audit covers the current Android app, macOS app, visible interactive controls, and the local release configuration. The Android app was inspected on a Samsung Galaxy S23. This is a source and device review, not a security penetration test or a compatibility test across other Android vendors and macOS versions.

## Fixed during review

- Replaced the disabled Android Settings `Connected` button with a non-interactive connected status.
- Renamed the paired-device action from `Scan nearby` to `Reconnect`. It retries the saved, certificate-pinned connection. Nearby discovery and its `Rescan` action remain in the Nearby devices section.
- Updated the app name in the Android foreground-service notification, call-permission message, version mismatch message, and Mac forget-pairing confirmation.
- Added a matching Orbit launcher icon for Android and AppIcon asset for macOS.
- Updated remaining visible Android and Mac window labels from EcoSync to Orbit. Internal package names, service identifiers, storage keys, and Bonjour service name remain unchanged to preserve existing installs and pairings.

## Release blockers and decisions

1. **Android Play eligibility for exact wallpaper access.** Android requests `MANAGE_EXTERNAL_STORAGE` and reads the system wallpaper file only with that access. Google Play restricts this sensitive permission to approved use cases, so the current build needs a Play policy decision before submission. Options are to request review with a valid eligible use case or redesign this feature to use a user-selected image or another permitted source.
2. **Wallpaper quality.** The phone sends a JPEG scaled to at most 480 × 960 and 45 KB. This reliably sends the actual wallpaper scene, but it is visibly lower resolution and lossy on a large Mac display. High-resolution transfer needs a chunked image protocol or another bounded transfer path.
3. **Android release signing.** `assembleRelease` succeeds, but the produced `app-release-unsigned.apk` is unsigned. A release keystore and protected signing configuration are needed for Play App Signing upload and stable update identity. The example keystore properties file is only a template.
4. **Mac distribution signing.** This Mac has an Apple Development certificate, with no Developer ID Application certificate. Public direct downloads need Developer ID signing and notarization. The separate DMG release workflow is ready, but it needs Apple signing and notarization secrets. Mac App Store distribution requires App Store signing and review.
5. **GitHub releases.** The public [Orbit repository](https://github.com/Mukund2007/Orbit) contains both apps and separate Android and macOS CI workflows. The Mac release workflow publishes `Orbit-macOS.dmg` once signing secrets are configured. Android release downloads still need a protected release key and a release workflow.
6. **Versioning and licensing.** Android is at version code 1 and version name 0.1.0. Increase the version code for each Play update. Decide a matching release scheme for Mac. No open-source license is included. Add a license if you want other people to reuse or modify the source.

## Control review

The visible Mac buttons and Android actions were traced to handlers for pairing and reconnecting, local-network and notification permissions, call actions, device controls, file transfer, clipboard sync, notification filters, diagnostics, and app navigation. Actions are intentionally disabled when the phone or Mac is disconnected or when a required permission is missing. The Android disabled `Connected` action was the misleading status control found and changed above. I did not find a visible placeholder button with an empty action handler in the reviewed screens. The device test covers Home and Settings navigation. Destructive and permission-dependent flows were inspected in code but not manually triggered on the phone.

## Verification run

- Android debug, Android instrumentation-test APK, release APK, and unit-test tasks build locally. The unit suite has 47 tests.
- Android release output is currently unsigned.
- Android on-device dashboard and Settings navigation passed on the Samsung after the connected-status and reconnect-label changes.
- The Mac debug app builds locally, includes its Orbit app icon, and launches under the Orbit display name.
- The Mac full test suite passed on the local Mac with 65 tests and no test failures. The sound-alert initializer and test connection callback were updated to address Swift 6 concurrency warnings.
- A local 8.8 MB DMG was created and checksum-verified with an Orbit app and Applications shortcut. It is signed with Apple Development and is for local testing. It is not notarized for public installation.
- After the Mac restart, the Samsung reconnected over Wi-Fi. Logs show wallpaper sync and heartbeat replies on the live connection.
- GitHub Android CI passed. The first macOS CI run exposed the missing local Xcode config, which is now created by the workflow. The corrected macOS CI run passed without signing secrets.

## Before a friend-facing release

- Resolve the wallpaper Play policy approach and transfer quality target.
- Set up Android release signing and protect credentials in GitHub Actions secrets.
- Set up Mac Developer ID signing and notarization credentials, or choose Mac App Store distribution.
- Add the Android release workflow and signed APK/AAB assets. The Mac workflow already builds, notarizes, and publishes the DMG after its secrets are configured.
- Test installation, upgrade, pairing, reconnection, wallpaper, notifications, and device-control permissions on more than one Android model and macOS release.
