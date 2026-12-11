# EcoSync Protocol Specification — Phase 2 (Clipboard Sync & File Sharing)

**Protocol Version (`v`):** `1`  
**Transport:** Existing Phase 1 pinned-TLS 1.3 WebSocket (`EcoSyncServer` ↔ `EcoSyncService`)

---

## 1. Clipboard Sync

### `clip_set` (Mac ↔ Android, JSON Text Frame `<= 64 KB`)
```json
{
  "v": 1,
  "type": "clip_set",
  "id": "uuid-v4",
  "ts": 1733550000000,
  "payload": {
    "mimeType": "text/plain",
    "text": "copied text (<= 48 KB UTF-8)",
    "sha256": "64-char-hex-sha256",
    "originDeviceId": "sender-device-uuid"
  }
}
```
- **Loop Prevention:** Receiver ignores `clip_set` if `originDeviceId == selfDeviceId` or `sha256 == lastSyncedHash`.
- **Size Guard:** Text payloads larger than **48 KB** (49,152 UTF-8 bytes) are skipped by clipboard auto-sync so the JSON envelope always stays under the 64 KB frame limit.
- **Privacy / Logging:** Never log clipboard text contents; log only `type`, `id`, and byte length.

---

## 2. Fast File Sharing

Control messages use JSON text frames (`<= 64 KB`); file bytes stream as **WebSocket binary frames (`opcode: .binary`)** over the same authenticated connection.

### 2.1 Control Messages

1. **`file_offer`** (Sender → Receiver)
   ```json
   {
     "transferId": "uuid-v4",
     "fileName": "photo.jpg",
     "sizeBytes": 1048576,
     "mimeType": "image/jpeg",
     "sha256": "64-char-hex-sha256"
   }
   ```
   - `fileName` is sanitized to a basename (no path separators or `..`).
   - Maximum file size in Phase 2: **500 MB** (`524_288_000` bytes).

2. **`file_accept`** (Receiver → Sender)
   ```json
   {
     "transferId": "uuid-v4"
   }
   ```

3. **`file_reject`** (Receiver → Sender)
   ```json
   {
     "transferId": "uuid-v4",
     "reason": "busy | too_large | user_rejected"
   }
   ```

4. **`file_complete`** (Sender → Receiver, or Receiver → Sender verification)
   ```json
   {
     "transferId": "uuid-v4",
     "sha256": "64-char-hex-sha256",
     "ok": true
   }
   ```

### 2.2 Binary Chunk Frame Format (`opcode: .binary`)
Every binary WebSocket frame is **at most 49,176 bytes** (`< 64 KB`):
- **Bytes `0..<16`:** `transferId` (16-byte raw UUID)
- **Bytes `16..<24`:** `offset` (unsigned 64-bit big-endian integer)
- **Bytes `24..<N`:** Raw file chunk bytes (`1..49,152` bytes, i.e. `<= 48 KB`)

### 2.3 Verification & Destination
- Receiver streams chunks into a temporary file, validates `bytesWritten == sizeBytes` and `SHA-256(file) == sha256`, and atomically moves/commits the file to:
  - **macOS:** `~/Downloads/EcoSync/<sanitized-fileName>` (with collision suffix `(1)`, `(2)`, …)
  - **Android:** `MediaStore.Downloads` (`Download/EcoSync/`) on API 29+, or app-external `Downloads/EcoSync/` on API 26–28.
- On hash mismatch or disconnect mid-transfer, the temporary file is deleted and `file_complete` with `ok: false` is sent (if connected).
