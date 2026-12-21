# EcoSync Protocol Specification — Phase 4 (Sound & Brightness Controls)

**Protocol Version (`v`):** `1`  
**Transport:** Existing Phase 1/2/3 pinned-TLS 1.3 WebSocket (`EcoSyncServer` ↔ `EcoSyncService`)

---

## 1. `device_state` (Android ↔ Mac)
Sent upon authenticated connection and whenever local sound/brightness/ringer state changes (or after applying `device_control`).
```json
{
  "volume": 0.65,
  "muted": false,
  "brightness": 0.44,
  "ringerMode": "normal",
  "batteryPercent": 82,
  "isCharging": true
}
```
- `volume`: normalized `0.0...1.0` (Mac default output volume; Android `STREAM_MUSIC` media volume).
- `muted`: `true` if output/media stream is muted.
- `brightness`: optional normalized `0.0...1.0` (Mac main display brightness; `null` from Android).
- `ringerMode`: optional `"normal" | "vibrate" | "silent"` (from Android; `null` from Mac).
- `batteryPercent`: optional integer `0...100` representing the sender's current battery level.
- `isCharging`: optional boolean (`true` when charging or plugged in).

## 2. `device_control` (Android ↔ Mac)
```json
{
  "target": "volume | mute | brightness | ringer_mode",
  "value": 0.5,
  "boolValue": true,
  "stringValue": "vibrate"
}
```
- `target = "volume"`: sets output/media volume using `value` (`0.0...1.0`).
- `target = "mute"`: sets mute state using `boolValue`.
- `target = "brightness"`: (Android → Mac) sets Mac main display brightness using `value` (`0.0...1.0`).
- `target = "ringer_mode"`: (Mac → Android) sets Android ringer mode using `stringValue` (`"normal" | "vibrate" | "silent"`).

## 3. `device_control_result` (Android ↔ Mac)
Sent when a `device_control` command fails or requires an OS permission (such as Do Not Disturb policy access for `"silent"` ringer mode on Android).
```json
{
  "target": "ringer_mode",
  "ok": false,
  "error": "Allow Do Not Disturb access on phone for Silent mode"
}
```

## 4. `wallpaper_sync` (Android → Mac)
Sent automatically on connection, wallpaper color changes and Android app resume. The preview uses a gradient derived from system colors unless the user has granted optional all files access and Android returns a readable wallpaper image.
```json
{
  "source": "system",
  "imageBase64": "<jpeg-base64>",
  "sha256": "<hex>"
}
```
- The source is `system` for the Android home image and `colors` for the fallback. Older clients may omit the field.
- The sender scales the preview to fit 480 × 960 pixels, then reduces JPEG quality and dimensions as needed to stay within 45,000 bytes before Base64 encoding. The Mac checks SHA-256 against the decoded JPEG before displaying it.

## 5. `apps_list` & `launch_app` (Launcher Grid)
- **`apps_list` (Android → Mac, batched):**
  ```json
  {
    "replace": true,
    "apps": [
      { "packageName": "com.whatsapp", "appName": "WhatsApp", "iconBase64": "<png-base64>" }
    ]
  }
  ```
  Sent in small batches (e.g. 10 apps per frame, `<= 45 KB` per envelope) on connect. `replace: true` clears any prior list before appending.
- **`launch_app` (Mac → Android):**
  ```json
  { "packageName": "com.whatsapp" }
  ```
- **`launch_app_result` (Android → Mac):**
  ```json
  { "packageName": "com.whatsapp", "ok": false, "error": "No launch intent for com.whatsapp" }
  ```

