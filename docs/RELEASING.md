# Orbit releases

The macOS DMG release workflow runs when a `v*` tag is pushed. It signs the app with Developer ID, notarizes and staples the DMG, then attaches `Orbit-macOS.dmg` to a GitHub release.

## Mac signing setup

Create a **Developer ID Application** certificate in the Apple Developer account, export it as a password-protected `.p12`, and create an App Store Connect API key for notarization. The current Mac has an Apple Development certificate only. That certificate can sign local development builds and cannot be used for public distribution.

Add these repository Actions secrets in GitHub under **Settings → Secrets and variables → Actions**:

- `MACOS_CERTIFICATE_BASE64` with the base64 encoded `.p12` file
- `MACOS_CERTIFICATE_PASSWORD` with the `.p12` export password
- `MACOS_SIGNING_IDENTITY` with the full `Developer ID Application: ...` identity name
- `APPLE_TEAM_ID` with the Apple Developer Team ID
- `APPLE_API_KEY_ID` with the App Store Connect API key ID
- `APPLE_API_ISSUER_ID` with the API issuer ID
- `APPLE_API_KEY_BASE64` with the base64 encoded `.p8` API key

After the secrets are configured, push a version tag such as `v0.1.0`. The workflow creates a release with a drag-to-Applications DMG.

## Android

The Android CI workflow validates debug and release builds. A Play-ready AAB and a direct-install APK still need a protected release keystore and a separate Android release workflow. Google Play eligibility for the full-wallpaper storage permission also needs review. See [`RELEASE_AUDIT.md`](RELEASE_AUDIT.md).
