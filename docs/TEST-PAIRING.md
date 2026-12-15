# Test report: pairing and standby (0.3.0) – two emulators

Date: 10.12.2026. Two instances of one API 36 x86_64 AVD (`-read-only -no-window -no-audio`,
so muted): baby `emulator-5554` (`--ez synthetic true --es scene still`), parent
`emulator-5556` (`--ez silentAlarm true`). Evaluated: `BabyphoneStats` lines (1/s), the
`PAIR` / `CONN` / `APP` diagnostics lines and screenshots.

Unit tests: `./gradlew assembleDebug testDebugUnitTest bundleRelease` – 348 tests, 0 failures
(new: `PairingTest` – line MACs, code rules, every handshake path over an in-memory link;
`PairingVectorsTest` – the test vectors of PROTOCOL.md, cross-checked with Python
`cryptography`; `SignalingAuthTest` – handshake and signed lines over a real loopback socket).

| # | Step | Expected | Result | Evidence |
|---|---|---|---|---|
| 1 | Parent connects without a pairing | code entry, no alarm | ✅ | `PAIR waiting for the user: CODE_NEEDED`; parent `alarm=OFF level=STARTING` |
| 2 | Wrong code `ABCD` | "That code was wrong", counted on the baby | ✅ | parent `bye=wrong_code`; baby `pairWrong=1`, "Wrong codes tried: 1" |
| 3 | Right code typed in lowercase in the field, keyboard Done | pairs, streams, new code | ✅ | both `paired with …`; `ICE CONNECTED` after 2 s; baby code `WLCG` → `DRFP`, `pairWrong=0` |
| 4 | Parent: standby (`--ez monitor false`) | baby releases mic + camera, parent shows standby, no alarm | ✅ (after fix) | baby `state=STANDBY recording=false`; 25 s with `alarm=OFF` |
| 5 | Baby restarted (reinstall) with "Start on standby" | parent reconnects with the stored key, no code | ✅ | `connected and authenticated … (standby)`; `framesCaptured=0 cameraWanted=false` |
| 6 | Parent: tap "Start monitoring" | picture + sound again | ✅ | `monitoring switched ON by …`; `ICE CONNECTED` 1.5 s later, `level=OK` |
| 7 | Baby: "Remove all" (`--es pairing removeAll`) | parent disconnected at once, asks for the code, no alarm | ✅ (after fix) | baby `was removed: disconnecting`; parent `CODE_NEEDED (bye=not_paired)`, `alarm=OFF` |

Found and fixed during the test:

- Step 4: on standby the camera kept running for the setup preview on the baby screen
  (`framesCaptured` rising, `cameraWanted=true`). Now the camera is off on standby in every case,
  and the baby screen hides the preview and camera cards while on standby.
- Step 7: "Remove all" only deleted the keys; a connected parent stayed connected until its
  next reconnect. Now the baby ends the connections of removed parents with `bye` `not_paired`.

Notes:

- `adb shell input text` with 4 letters at once lost letters in the code field (the keyboard's
  composing); typed one by one with a short pause it works. A person types slower than adb.
- Between the lost connection and the `not_paired` answer (step 7) the parent shows its usual
  short "reconnecting" warning (yellow) for under a second; no alarm.

## Real phone as baby unit (10.12.2026)

Pixel 7a (Android 17, on USB power, media volume 0) as the baby unit with its real camera and
microphone; one emulator as the parent unit, connected over the home Wi-Fi.

| # | Step | Result | Evidence |
|---|---|---|---|
| R1 | Parent without pairing, then code (lowercase) | ✅ | `CODE_NEEDED`, then `said hello`; ICE connected 1.2 s after the code; code renewed |
| R2 | Standby from the parent (debug hook) | ✅ | baby `STANDBY camera=OFF recording=false`; Android camera service `DISCONNECT device 0 client for package de.mohrin.babyphone`; app ops CAMERA and RECORD_AUDIO no longer `running`; 25 s parent `alarm=OFF` |
| R3 | "Start monitoring" tapped on the parent | ✅ | ICE connected 0.4 s after the tap; app ops CAMERA and RECORD_AUDIO `running` again |
| R4 | "Put baby unit on standby" tapped on the parent, dialog "Standby" | ✅ | dialog shown ("Keep monitoring" / "Standby"); baby `STANDBY camera=OFF recording=false` |

Not tested yet: two real phones at once, a plugged-in phone on standby over hours, the iOS
parent app (needs protocol 2 first).
