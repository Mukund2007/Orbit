# EcoSync Protocol Specification — Phase 1 (Pairing & Persistent Connection)

**Protocol Version (`v`):** `1`  
**Service Type (mDNS / Bonjour):** `_ecosync._tcp`  
**Transport:** TLS 1.3 WebSocket (RFC 6455) over local Wi-Fi / Phone Hotspot

---

## 1. JSON Envelope

Every WebSocket text frame is a UTF-8 JSON object matching this envelope:

```json
{
  "v": 1,
  "type": "hello | pair_ok | ping | pong | error | unpair",
  "id": "550e8400-e29b-41d4-a716-446655440000",
  "ts": 1733550000000,
  "payload": {}
}
```

| Field | Type | Description |
| :--- | :--- | :--- |
| `v` | `Int` | Protocol version. Must be `1` for Phase 1. |
| `type` | `String` | Message type: `hello`, `pair_ok`, `ping`, `pong`, `error`, `unpair`. |
| `id` | `String` | Unique UUIDv4 string per message. |
| `ts` | `Int64` | Sender Unix timestamp in milliseconds. |
| `payload` | `Object` | Message-specific JSON object. |

---

## 2. Nearby pairing

The Mac advertises the certificate fingerprint in the Bonjour TXT field `fp`. Android uses the resolved endpoint and the fingerprint to establish pinned TLS. Discovery is unauthenticated. The user must compare the displayed Mac ID (the first 12 hex characters of the fingerprint) on both screens before entering the code.

### Pairing Token & Rate-Limiting Rules
- **`pairToken`** in the nearby flow is an eight-digit, single-use random code generated only when the user opens the pairing window. It expires after five minutes. Never advertise it or include it in logs.
- Closing the Pair window immediately invalidates any active `pairToken`.
- Failed `hello` pairing attempts are **rate-limited**, and the Pair window **automatically closes after 3 failed attempts** (invalidating the token).

---

## 3. Phase 1 Messages

### 3.1 `hello` (Android → Mac)
Sent by Android immediately after the TLS WebSocket connection opens.

- **Initial pairing** (using `pairToken` from the Mac window):
  ```json
  {
    "deviceId": "android-uuid-v4",
    "deviceName": "Galaxy S24",
    "platform": "android",
    "appVersion": "0.1.0",
    "pairToken": "64-char-hex-random-token"
  }
  ```
- **Subsequent reconnects** (using `deviceSecret` issued in `pair_ok`):
  ```json
  {
    "deviceId": "android-uuid-v4",
    "deviceName": "Galaxy S24",
    "platform": "android",
    "appVersion": "0.1.0",
    "deviceSecret": "64-char-hex-32-byte-secret"
  }
  ```
  *Note: Exactly one of `pairToken` or `deviceSecret` must be present.*

### 3.2 `pair_ok` (Mac → Android)
Sent by Mac when `hello` is accepted.

- On **initial pairing**, Mac generates a random 32-byte `deviceSecret` (64 hex chars), sends it in `pair_ok`, and stores **only a cryptographic hash** (SHA-256) of `deviceSecret` alongside `deviceId` and `deviceName`.
- On **reconnect**, `deviceSecret` may be omitted (or `null`) since Android already holds it.

```json
{
  "deviceId": "mac-uuid-v4",
  "deviceName": "My MacBook Pro",
  "sessionId": "session-uuid-v4",
  "heartbeatIntervalMs": 15000,
  "deviceSecret": "64-char-hex-32-byte-secret-on-initial-pair-only"
}
```

### 3.3 `ping` (Android → Mac)
Sent by Android every **15,000 ms** (`15s`).

```json
{
  "seq": 42
}
```

### 3.4 `pong` (Mac → Android)
Sent by Mac immediately in response to `ping`, echoing `seq`.

```json
{
  "seq": 42
}
```

### 3.5 `error` (Mac ↔ Android)
Sent when a message or handshake fails before closing (if `fatal: true`).

```json
{
  "code": "INVALID_TOKEN | TOKEN_EXPIRED | RATE_LIMITED | UNAUTHORIZED | UNSUPPORTED_VERSION | BAD_ENVELOPE | INTERNAL_ERROR",
  "message": "Human-readable description",
  "fatal": true
}
```

### 3.6 `unpair` (Mac ↔ Android)
Sent when the user triggers **Unpair** on either device.
- Payload:
  ```json
  {
    "reason": "user_requested"
  }
  ```
- **Behavior**:
  1. Initiating side sends `unpair` (if currently connected), closes the WebSocket, and deletes all stored pairing credentials (`deviceId`, `deviceSecret`/hash, `certFingerprint`, `host`).
  2. Receiving side deletes all stored pairing credentials for that peer and closes the connection.
  3. If the peer is offline when Unpair is triggered, the initiating side still deletes local credentials immediately; if the peer later attempts to reconnect, the Mac rejects `hello` with `UNAUTHORIZED` (`fatal: true`), prompting Android to clear its local pairing state.

---

## 4. Heartbeat, Dead-Connection & Reconnect Rules

- **Heartbeat Direction**:
  - Android sends `ping` every **15s**.
  - Mac replies with `pong`.
- **Dead-Connection Detection**:
  - **Android**: If no `pong` arrives within **10s** of sending `ping`, Android closes the WebSocket and initiates reconnect.
  - **Mac**: If no inbound frame (`ping` or any valid frame) is received for **35s**, Mac closes the connection and marks the device Disconnected.
- **Android Reconnect & Discovery**:
  - Send only `hello` until the Mac returns `pair_ok`. A pre-authentication ordering error (`Authenticate with hello first` or `Not authenticated`) retains the saved pairing. An explicit rejection of the stored secret or device identity still clears it.
  - Probe the saved address while discovering the paired device. If its Bonjour announcement arrives during backoff, retry immediately even if the address is unchanged. Ignore results from cancelled scans.
  - Exponential backoff: `1s → 2s → 4s → 8s → 16s → 30s` (cap).
  - Reset backoff immediately on `ConnectivityManager.NetworkCallback` Wi-Fi availability/change events.
  - Use `NsdManager` (`_ecosync._tcp`) to resolve the Mac's current LAN IP and port (falling back to the last known host/port when mDNS is unavailable, e.g. phone hotspot).

---

### Nearby lists and reconnect hints

Both roles advertise `_ecosync._tcp`. Macs publish their device ID, fingerprint and protocol version. Android advertises `role=phone`, a model name with a temporary suffix and an ephemeral TCP port while visible. It omits the device ID. Android excludes phone records from Mac discovery. The Mac lists only phone records. An optional `nearbyName` in the authenticated Android device state correlates a visible row with an active connection. Names are never credentials.

The phone port accepts a single plaintext hint, `EcoSync/1 reconnect <macDeviceId>` followed by LF. The identifier is already public in Bonjour. The phone sends no reply, limits input to 128 bytes and rate-limits requests. Only a matching saved Mac with auto-reconnect enabled and no active or paused session can trigger a retry. The phone ignores the sender’s address and uses the existing discovery, certificate pinning and authentication flow. First-time connections still require one-time code approval.

## 5. Security & Credential Storage Requirements

1. **TLS Certificate Pinning (Android)**:
   - Pin the Mac's self-signed X.509 certificate **SHA-256 fingerprint** (`certFingerprint`) from discovery after the user verifies the Mac ID.
   - **Never** use a trust-all `X509TrustManager`.
   - `HostnameVerifier` may skip hostname matching **only** because the connection is authenticated via the pinned certificate fingerprint.
2. **Credential Storage**:
   - **macOS**: Store the TLS identity (`SecIdentity`) and paired device secret hash in macOS **Keychain**.
   - **Android**: Store `deviceSecret`, `certFingerprint`, and peer metadata in **Android Keystore-backed** encrypted storage (not plain `SharedPreferences`; avoid deprecated `EncryptedSharedPreferences` in favor of a currently supported Android Keystore AES-GCM wrapper or DataStore + Keystore AEAD).
3. **Logging Discipline**:
   - **Never** log `pairToken`, `deviceSecret`, or full certificate fingerprints outside `DEBUG` builds.

---

## 6. Platform Targets & Compatibility Notes

### macOS Deployment Target: `14.0` (Sonoma)
Lowering `MACOSX_DEPLOYMENT_TARGET` below `14.0` would break or require backporting:
- **`Observation` (`@Observable`)** and modern SwiftUI state observation (introduced in macOS 14.0; <14.0 requires `ObservableObject` / `@Published`).
- **`SettingsLink` / SwiftUI `MenuBarExtra` refinements** (`MenuBarExtra` was introduced in macOS 13.0; `SettingsLink` and macOS 14 window/menu-bar activation behaviors require macOS 14.0+).
- **`swift-certificates` (`X509`) & Swift Concurrency** baseline features aligned with macOS 14 SDK.

### Android `minSdk`: `29` (Android 10)
**Justification:**
- **API 29+** provides `MediaStore.Downloads` scoped storage (zero storage permissions needed for saving received files to `Downloads/EcoSync/`), `WifiManager.WIFI_MODE_FULL_LOW_LATENCY`, `startForegroundService()` / `NotificationChannel` (API 26+), `ConnectivityManager.registerDefaultNetworkCallback` (API 24+), and hardware-backed Android Keystore `AES/GCM/NoPadding` (`KeyGenParameterSpec`, API 23+).
- CameraX / Google Code Scanner, OkHttp TLS pinning, Google Tink, and `NsdManager` all work cleanly on API 29+ without legacy external-storage permission workarounds (`WRITE_EXTERNAL_STORAGE`).
- Covers >96% of active Android devices while eliminating legacy `< API 29` storage compatibility branches.

