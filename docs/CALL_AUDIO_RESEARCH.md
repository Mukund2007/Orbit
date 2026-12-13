# Call Audio Routing Research (Android Phone → Mac)

**Scope:** Research and hardware experiment plan only (no production HFP audio code). Evaluates routing live cellular/VoIP call audio from Android to Mac (`speaker + microphone`) using documented Android/macOS APIs and local `MacOSX27.2.sdk` headers.

---

## 10-Line Verdict

1. Over Wi-Fi/WebSocket, call audio capture is **NOT FEASIBLE** for cellular or third-party VoIP calls on non-rooted Android 10+.
2. `VOICE_CALL` / `VOICE_DOWNLINK` require `android.permission.CAPTURE_AUDIO_OUTPUT`, which is `signature|privileged` (*Android `Manifest.permission` & `MediaRecorder.AudioSource`*).
3. `AudioPlaybackCaptureConfiguration` only allows `USAGE_UNKNOWN`, `USAGE_GAME`, and `USAGE_MEDIA`, explicitly banning `USAGE_VOICE_COMMUNICATION` (*Android `AudioPlaybackCaptureConfiguration`*).
4. Android `InCallService` requires `RoleManager.ROLE_DIALER` and only switches hardware routes (`CallAudioState.ROUTE_BLUETOOTH`), never exposing raw PCM (*Android `InCallService`*).
5. Over Classic Bluetooth HFP, call audio routing is **CONDITIONALLY FEASIBLE**: Android acts as HFP Audio Gateway (`BluetoothHeadset`, UUID `0x111F`) (*Android `BluetoothHeadset`*).
6. `CoreBluetooth` on macOS supports BLE/GATT only and **cannot** negotiate Classic HFP or SCO voice links (*Apple `CoreBluetooth` docs*).
7. macOS `IOBluetoothHandsFreeDevice` (`IOBluetooth.framework/Headers/objc/IOBluetoothHandsFreeDevice.h` in `MacOSX27.2.sdk`) implements HFP Hands-Free (`0x111E`, `API_AVAILABLE(macos(10.7))`), with legacy 2010 headers (`// TODO: Incomplete implementation`).
8. **Risk:** Apple provides no public CoreAudio SCO callback on `IOBluetoothHandsFreeDevice`, and Apple Silicon `bluetoothd`/`coreaudiod` frequently reject or drop third-party SCO links (*Apple Developer Forums / `IOBluetoothHandsFree.h`*).
9. **Sandbox:** Free Personal Team signing allows local builds with `com.apple.security.device.bluetooth` + `NSBluetoothAlwaysUsageDescription`, unlike restricted Apple cloud/group entitlements (*Apple App Sandbox Entitlements*).
10. **Status:** Whether `sandboxd`, `bluetoothd`, `coreaudiod`, and Galaxy S23 (One UI) permit bidirectional SCO call audio cleanly is **UNCONFIRMED** and requires a 1-day prototype before committing.

---

## Detailed Bluetooth HFP Evaluation on macOS

| Question | Assessment | Evidence & Citations | Status |
| :--- | :--- | :--- | :--- |
| **Does `IOBluetoothHandsFreeDevice` exist & compile on current macOS?** | **Yes** in ObjC/Swift bridging headers; **fragile** at runtime for SCO audio. | Present in local `MacOSX27.2.sdk` (`IOBluetooth.h` lines 52–54, `objc/IOBluetoothHandsFreeDevice.h`, `API_AVAILABLE(macos(10.7))`). Classes are not marked deprecated, though `*DriverID` accessors are deprecated since `10.8` and headers carry 2010 `// TODO` notes. CoreAudio SCO device attachment is private inside `bluetoothd`/`coreaudiod`. | SDK presence **CONFIRMED**; live SCO audio routing on current macOS **UNCONFIRMED** |
| **Can it connect to an Android phone (`S23`) as a Hands-Free unit?** | Role pair matches (`Mac HF 0x111E` ↔ `Android AG 0x111F`), but runtime interoperability is unverified. | Android acts as HFP AG (`BluetoothHeadset` / Telecom `CallAudioState.ROUTE_BLUETOOTH`). `IOBluetoothHandsFreeDevice` provides `init(device:delegate:)`, `connect()`, `connectSCO()`, `transferAudioToComputer()`, and `handsFree:incomingCallFrom:`. Whether modern `bluetoothd` lets a third-party app publish HF SDP and hold SCO with S23 without fighting macOS system HFP is unknown. | **UNCONFIRMED** until tested on Mac + S23 |
| **What does a free Personal Team + App Sandbox allow (`com.apple.security.device.bluetooth`)?** | Signing works locally; full Classic HFP/SCO daemon access inside sandbox is unproven. | App Sandbox hardware entitlement `com.apple.security.device.bluetooth` + `NSBluetoothAlwaysUsageDescription` (plus `com.apple.security.device.audio-input` / `NSMicrophoneUsageDescription` for Mac mic) is a non-restricted capability supported under Xcode Personal Team automatic signing. However, `IOBluetooth` SDP record registration and `bluetoothd` XPC/Mach channels can trigger `sandboxd` `deny` faults on modern macOS. | Local Personal Team signing **CONFIRMED**; runtime `sandboxd` pass for HFP/SCO **UNCONFIRMED** |

---

## Smallest One-Day Experiment (Go / No-Go Spike)

**Goal:** Prove in ≤ 1 day, **outside** EcoSync's main codebase, whether a Personal-Team sandboxed macOS app can establish Classic HFP + two-way SCO audio with the S23.

1. **Minimal harness setup (1–2h):**
   - Create a throwaway 1-window Xcode macOS app signed with the same **Personal Team** and **App Sandbox**, enabling `com.apple.security.device.bluetooth` (`Hardware → Bluetooth`), `com.apple.security.device.audio-input`, `NSBluetoothAlwaysUsageDescription`, and `NSMicrophoneUsageDescription`. Link `IOBluetooth.framework`.
2. **Bluetooth pairing & SLC check (2h):**
   - Pair the S23 and Mac in **macOS System Settings → Bluetooth** (`Calls` / Classic profile).
   - Enumerate `IOBluetoothDevice.pairedDevices()`, check `device.isHandsFreeAudioGateway`, initialize `IOBluetoothHandsFreeDevice(device: phone, delegate: self)`, and call `connect()`. Log `handsFree:connected:`, `handsFree:isCallActive:`, and `handsFree:callSetupMode:`.
3. **SCO bidirectional audio test (2–3h):**
   - Place a live cellular call and a WhatsApp call on the S23. Call `connectSCO()` and `transferAudioToComputer()`, logging `handsFree:scoConnectionOpened:` / `scoConnectionClosed:` and watching `/usr/bin/log stream --predicate 'process == "sandboxd" || process == "bluetoothd" || process == "coreaudiod"'` for denials or HCI errors (`0x0D` etc.).
   - Verify on the S23 dialer whether the Bluetooth audio route targets the Mac, and test two-way speech (Mac mic ↔ caller) for echo, latency, and dropouts.
4. **Go / No-Go Decision Gate (end of Day 1):**
   - **GO:** Both `handsFree:connected:` and `handsFree:scoConnectionOpened:` succeed inside App Sandbox on Personal Team, and two-way voice audio works cleanly on cellular calls → plan opt-in HFP call-audio integration triggered from EcoSync's call HUD.
   - **NO-GO:** `sandboxd` denies `IOBluetoothHandsFreeDevice` SDP/RFCOMM, `connectSCO()` fails/drops immediately, or `coreaudiod` routes silence → drop Bluetooth HFP call audio and keep `docs/KNOWN_LIMITATIONS.md` as call-control only.
