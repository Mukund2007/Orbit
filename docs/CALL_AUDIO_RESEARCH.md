# Call Audio Routing Research (Android Phone → Mac)

**Scope:** Research only (no code changes). Evaluates whether live cellular/VoIP call audio on Android can be routed to a Mac (speaker + microphone) using public Android and macOS APIs.

---

## Verdict

1. **Over Wi-Fi / WebSocket (EcoSync's current transport): NOT FEASIBLE for cellular or third-party VoIP calls on non-rooted Android 10+ devices.**
   - Android blocks third-party apps from capturing cellular/VoIP call downlink/uplink audio (`CAPTURE_AUDIO_OUTPUT` is `signature|privileged`, and `AudioPlaybackCaptureConfiguration` explicitly forbids `USAGE_VOICE_COMMUNICATION`).
2. **Over Bluetooth HFP (Mac acting as a Hands-Free unit): CONDITIONALLY FEASIBLE for cellular + VoIP calls, with major macOS/Bluetooth UX and sandbox caveats.**
   - macOS's `IOBluetooth` framework provides `IOBluetoothHandsFreeDevice` (HF role) and `IOBluetoothHandsFreeAudioGateway` (AG role) for Classic Bluetooth HFP (`com.apple.security.device.bluetooth` + audio input entitlements). When paired over Classic Bluetooth as an HFP device, Android's Telecom framework (`CallAudioState.ROUTE_BLUETOOTH` / `AudioManager.setCommunicationDevice`) natively routes cellular and VoIP call audio over Bluetooth SCO without needing `CAPTURE_AUDIO_OUTPUT`.
   - **However**, macOS does not expose a modern high-level Swift/CoreBluetooth HFP API (`CoreBluetooth` is BLE/GATT only), `IOBluetooth` is legacy Classic Bluetooth, and HFP audio quality is narrowband/wideband mono (8–16 kHz SCO) and requires a separate Classic Bluetooth pairing alongside Wi-Fi.

---

## Evidence by Approach

### 1. Android Telecom & Audio Capture APIs (Wi-Fi Streaming)

| API / Mechanism | What It Allows | Limitation / Blocker | Official Documentation |
| :--- | :--- | :--- | :--- |
| `MediaRecorder.AudioSource.VOICE_CALL` / `VOICE_UPLINK` / `VOICE_DOWNLINK` | Capturing live voice call audio streams. | Requires `android.permission.CAPTURE_AUDIO_OUTPUT`, which is a `signature|privileged` permission reserved for system/pre-installed apps. Third-party apps fail or receive silence on Android 10+. | Android `MediaRecorder.AudioSource` & `Manifest.permission.CAPTURE_AUDIO_OUTPUT` (`developer.android.com`) |
| `AudioPlaybackCaptureConfiguration` (MediaProjection) | Capturing playback audio from other apps. | Only allows `USAGE_UNKNOWN`, `USAGE_GAME`, and `USAGE_MEDIA`. **Explicitly excludes `USAGE_VOICE_COMMUNICATION`**: *"All other usages CAN NOT be captured."* | Android *Capture video and audio playback* / `AudioPlaybackCaptureConfiguration` (`developer.android.com`) |
| `InCallService` (`setAudioRoute` / `requestCallEndpointChange`) | Providing a custom dialer/in-call UI and switching between earpiece, speaker, wired headset, or Bluetooth HFP. | Only routes audio between **system-recognized hardware endpoints** (earpiece, speaker, wired, Bluetooth HFP). It does **not** expose raw PCM call audio buffers to an app, and requires the app to be the user's **default Dialer** (`RoleManager.ROLE_DIALER`) to bind as an `InCallService`. | Android *Build a calling app* / `InCallService` (`developer.android.com`) |
| `ConnectionService` (Self-managed VoIP) | Custom VoIP apps managing their own audio via `AudioTrack` / `AudioRecord`. | Applies only to calls originated/terminated inside EcoSync itself, not cellular GSM calls or WhatsApp/Telegram calls. | Android *Build a calling app* (`developer.android.com`) |

### 2. Bluetooth Hands-Free Profile (HFP) — Android + macOS

- **Android side:** When a Mac pairs with an Android phone over Classic Bluetooth advertising the **Hands-Free Profile (HFP, HF role)**, Android's Telecom subsystem treats the Mac as a Bluetooth headset/carkit (`CallAudioState.ROUTE_BLUETOOTH` / Bluetooth `AudioDeviceInfo`). Cellular and VoIP calls can then route bidirectional audio over the Bluetooth SCO link automatically, with no special Android permissions beyond standard Bluetooth pairing.
- **macOS side:**
  - `CoreBluetooth` supports **BLE (Bluetooth Low Energy) / GATT only** and **cannot** negotiate Classic Bluetooth profiles like HFP or SCO audio.
  - `IOBluetooth` (Classic Bluetooth BR/EDR) includes `IOBluetoothHandsFree`, `IOBluetoothHandsFreeDevice` (Mac acting as the Hands-Free unit for a phone), and `IOBluetoothHandsFreeAudioGateway`, plus audio transfer methods (`transferAudioToComputer()` / `transferAudioToPhone()`).
  - Using `IOBluetooth` inside a sandboxed macOS app requires `com.apple.security.device.bluetooth` (App Sandbox → Hardware → Bluetooth) and microphone/audio input entitlements (`com.apple.security.device.audio-input` under Hardened Runtime / `com.apple.security.device.microphone` in App Sandbox) plus `kAudioUnitSubType_VoiceProcessingIO` (`AudioUnit` / `CoreAudio`) for echo cancellation on the Mac's mic/speaker.
- *Source:* Apple Developer Documentation — `IOBluetoothHandsFree`, `IOBluetoothHandsFreeDevice`, `IOBluetoothHandsFreeAudioGateway`, `CoreBluetooth`, `AudioUnit` (`kAudioUnitSubType_VoiceProcessingIO`), and App Sandbox Entitlements (`developer.apple.com`).

### 3. Other Approaches

- **USB / ADB Audio Forwarding (`sndcpy` / `scrcpy --audio-source`):** Uses `AudioPlaybackCapture` or `scrcpy`'s internal audio capture over ADB; subject to the exact same Android `USAGE_VOICE_COMMUNICATION` / `CAPTURE_AUDIO_OUTPUT` restriction for cellular calls, and requires USB/ADB debugging rather than EcoSync's TLS Wi-Fi channel.
- **Speakerphone + Mac Mic Loopback:** Not real call routing; causes echo and captures room noise.

---

## Unconfirmed Items (Requires Hardware Prototyping)

- **macOS 26/27 & Samsung Galaxy S23 (One UI 9.0 / Android 17) HFP interoperability:** Whether a sandboxed macOS app using `IOBluetoothHandsFreeDevice` can reliably register an HFP HF SDP record on modern Apple Silicon Macs without conflicting with macOS's own `bluetoothd` / Continuity HFP services, and whether Samsung One UI 9.0 accepts a Mac HFP HF connection for both cellular and WhatsApp/VoIP calls, is **unconfirmed** until tested with a prototype.
- **macOS AudioUnit SCO routing:** Whether macOS CoreAudio exposes the HFP SCO input/output device cleanly to a third-party app while `IOBluetoothHandsFreeDevice` is active (or routes it at the system HAL level) is **unconfirmed** without a live macOS prototype.
