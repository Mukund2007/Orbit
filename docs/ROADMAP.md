# Orbit roadmap

The first goal is to pair once and have the phone reconnect when the Mac app opens. Keep the native Kotlin and Swift clients, local network transport, certificate pinning and one-time code pairing. [AirSync](https://sameerasw.com/airsync) and its [reconnection guide](https://sameerasw.com/docs/airsync) are product references.

## 1. Keep the connection reliable

Android can scan for the saved Mac, verify its identity and reconnect. The Mac advertises its service on launch. The phone must be running Orbit with auto-reconnect enabled and able to reach the Mac.

| Check | Passing result |
| --- | --- |
| Quit Orbit on Mac, wait 12 seconds and reopen | Android reconnects without a pairing code or user action. |
| Leave Mac app closed for five minutes, then reopen | Android recovers through periodic discovery or its saved address. |
| Lock the unplugged phone for 30 minutes | The same session keeps receiving heartbeat replies. Record any gap, timeout or new session. |
| Turn the hotspot off and back on, then try Mac sleep and wake separately | Verify a real outage first. The phone finds the Mac even if its IP changes. |
| Revoke the pairing on the Mac | Android requires a fresh pairing. Discovery alone never grants access. |

## 2. Make reconnect controls easy to find

- Show the saved phone and its connection state in the Mac companion window. Distinguish “Waiting for phone” from “Pair a new device”.
- Implemented nearby lists on both platforms with a visibility switch on Android. Verify discovery across additional phone models and networks.
- Add an Android Quick Settings tile for reconnect, separate from the clipboard tile. A tap during an active session should leave transfers and calls uninterrupted.
- Check that each platform's auto-connect setting actually controls its connection behavior. Verify pause, resume and disabled auto-reconnect independently.

## 3. Extend the companion experience

1. Show the active Android media session on Mac with artwork, play, pause and track controls. Clear the panel when playback ends or the phone disconnects.
2. Group mirrored notifications by app and conversation while preserving replies, dismissal and per-app privacy controls.
3. Prototype user-approved screen mirroring with a visible stop control. Evaluate remote input and desktop mode separately after measuring latency and battery use.

Keep existing file sharing, clipboard, call controls and battery status working throughout. Call audio routing remains a separate [research question](CALL_AUDIO_RESEARCH.md).
