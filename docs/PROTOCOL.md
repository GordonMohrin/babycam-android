# Babyphone signaling protocol (version 2)

Source of truth in code: `app/src/main/java/de/mohrin/babyphone/protocol/Protocol.kt`
(message types, codec, constants) and `signaling/SignalingConnection.kt` (transport behaviour).

> **Version 2 (0.3.0)** adds pairing with a 4-letter code, authentication of every connection,
> MACs on every line and standby. See [Version 2](#version-2-pairing-authentication-standby-030).
> Everything else in this document is unchanged from version 1, except where noted. Version-1
> builds had no authentication at all.

## Transport

| Item | Value |
|---|---|
| Server | the **baby unit** |
| Client | the **parent unit** (one TCP connection per parent unit, up to 4 at a time) |
| Port | TCP `47900` (default) |
| Discovery | DNS-SD / mDNS service type `_babyphone._tcp`, TXT attributes `proto=2` and `id` (the baby's device id, so a parent can show which units it is paired with); manual IP entry as fallback |
| Framing | one UTF-8 JSON object per line, terminated by `\n` (a trailing `\r` is tolerated) |
| Max line length | 256 KiB (longer = protocol error, connection closed) |
| Free text from the peer | `name` is cut to 64, `bye`/`restart` `reason` to 200 characters, at most 32 `caps` of 32 characters; control characters become spaces (the receiver does this on decode, senders should not exceed it) |
| Heartbeat | both sides send `ping` every 1 s (phase-1 builds: every 2 s), the peer answers with `pong`. Receivers must not assume a fixed interval. |
| Dead-peer detection | socket read timeout 6 s: no data at all for 6 s closes the connection |
| Orderly close | the sender of a `bye` flushes it, then half-closes its side (TCP FIN after the data) and keeps reading (discarding) until the peer closes; the socket is force-closed after 1 s at the latest. A plain close with unread incoming data would make TCP send a reset, which can drop the `bye`. |

## Messages

Every message has a `type`. Unknown fields are ignored. Unknown `type`s are ignored (logged)
by both sides (`SignalingConnection` drops them before they reach the baby or parent logic),
so newer peers can add messages without breaking older ones. Phase 2 adds the optional messages
`status`, `video`, `fallback`, `audio` and `restart`, 0.2.3 adds `camera`, 0.2.4 adds `camera_select` (still protocol version 1, see
[Phase 2 additions](#phase-2-additions-still-version-1)). A malformed message (invalid JSON,
missing or wrongly typed required field) is a protocol error and closes the connection.

| type | direction | fields | meaning |
|---|---|---|---|
| `hello` | both | `proto` (int, = 2), version 2: `id`, `nonce`, `pair`, `pub` (see [Handshake](#handshake)),, `role` (`"baby"` or `"parent"`), `name` (string, display name); optional `caps` (array of strings), parent only: optional `video` (bool, default `true`) | First message of each side. The parent sends it right after connecting; the baby answers with its own `hello`. `caps` lists the optional features the sender understands (phase 2); `video: false` = the parent starts in audio-only mode. |
| `offer` | baby → parent | `sdp` (string) | WebRTC SDP offer. The baby always creates the offer (it is the sender). |
| `answer` | parent → baby | `sdp` (string) | WebRTC SDP answer. |
| `ice` | both | `mid` (string or null), `index` (int, m-line index), `candidate` (string) | Trickled ICE candidate. Candidates that arrive before the remote description are queued. |
| `ping` | both | `seq` (int), `ts` (int) | Heartbeat. `ts` is the sender's own monotonic clock in ms, opaque to the receiver. |
| `pong` | both | `seq`, `ts` | Echo of a received ping's `seq` and `ts`; the pinger computes RTT = now − `ts`. |
| `bye` | both | `reason` (string) | Orderly close; the sender closes the socket right after (see "Orderly close"). Known reasons: `stopped`, `stopped_by_user` (baby only, see [Stop notice](#stop-notice-bye-stopped_by_user)), `unsupported_protocol`, `too_many_parents`, `not_ready`, `not_paired`, `wrong_code`, `pairing_blocked`, `pairing_needed`, `auth_failed`, `handshake_timeout` (version 2, see [Handshake](#handshake)), `audio_failed` (phase-1 babies only: the microphone failed; phase-2 babies keep the connection and report `mic: "failed"` in `status` instead), plus free text for errors. |
| `status` | baby → parent | see below | Baby unit status (phase 2), every ~5 s and at once on a relevant change. |
| `video` | parent → baby | `enabled` (bool) | Audio-only mode off/on for this parent (phase 2). |
| `fallback` | parent → baby | `enabled` (bool) | Start/stop the audio emergency channel on this connection (phase 2). |
| `audio` | baby → parent | `seq` (int), `codec` (`"pcmu"`), `rate` (int, Hz), `data` (base64) | One emergency audio frame (phase 2). |
| `restart` | parent → baby | `reason` (string) | Replace the PeerConnection and send a new `offer` on this connection (phase 2). |
| `camera` | parent → baby | `brightness` (int 0–6) | Camera brightness level, shared by all parents, last change wins (0.2.3, cap `camera_control`). |
| `auth`, `auth_ok`, `pair`, `paired` | see [Handshake](#handshake) | `mac` (base64) | Version 2 handshake. |
| `monitor` | parent → baby | `on` (bool) | Start / stop monitoring (standby), see [Standby](#standby-monitor-statusmonitoring). |
| `camera_select` | parent → baby | `id` (string) | Film with this camera (an id from `status.cameras.list`), shared by all parents, last change wins (0.2.4, cap `camera_switch`). |

Example session (version 1 shown: in version 2 the handshake below comes first and every later line carries a `mac`):

```
P→B {"type":"hello","proto":1,"role":"parent","name":"Pixel 3"}
B→P {"type":"hello","proto":1,"role":"baby","name":"sdk_gphone64_x86_64"}
B→P {"type":"offer","sdp":"v=0\r\no=- 46117... "}
B→P {"type":"ice","mid":"0","index":0,"candidate":"candidate:1 1 udp 2122260223 10.0.2.17 41234 typ host ..."}
P→B {"type":"answer","sdp":"v=0\r\n..."}
P→B {"type":"ice","mid":"0","index":0,"candidate":"candidate:..."}
B→P {"type":"ping","seq":1,"ts":5231877}
P→B {"type":"pong","seq":1,"ts":5231877}
...                                         (WebRTC audio stalls, TCP still fine)
P→B {"type":"fallback","enabled":true}
B→P {"type":"audio","seq":1,"codec":"pcmu","rate":8000,"data":"//79/Pv6..."}
P→B {"type":"restart","reason":"no WebRTC audio for 5 s"}
B→P {"type":"offer","sdp":"v=0

..."}   (new PeerConnection on the same connection)
...                                         (WebRTC audio flows again for 2 s)
P→B {"type":"fallback","enabled":false}
P→B {"type":"bye","reason":"stopped"}
```

## Rules

1. The baby accepts the TCP connection and waits up to 5 s for the parent's `hello`; otherwise
   it closes the connection. In version 2 the whole handshake (hellos plus `auth`/`pair`) must
   finish within 10 s; "after the hello exchange" below means "after the handshake".
2. If `proto` differs from the receiver's version (or the role is wrong), the receiver sends
   `bye` with reason `unsupported_protocol` and closes. A future version bump must keep `hello`
   and `bye` compatible so that this check keeps working.
3. After the hello exchange (unless on standby) the baby creates one PeerConnection for this parent
   (audio + video, both `sendonly`), sends `offer`, and trickles `ice`. The parent answers
   `recvonly`. No ICE servers are used: LAN host candidates only.
4. Opus is negotiated mono with in-band FEC and without DTX (`stereo=0; sprop-stereo=0;
   useinbandfec=1; usedtx=0`, applied to both offer and answer by SDP munging).
5. Video codec preference: H.264 (only offered if a hardware encoder exists) before VP8.
6. Any failure (socket error, read timeout, protocol error, ICE `failed`, ICE `disconnected` for
   10 s on the baby side, no ICE connection within 20 s after the hello) closes the TCP
   connection, and both sides dispose that PeerConnection. There is no renegotiation of an
   existing PeerConnection; recovery is "new PeerConnection + new offer/answer", either on a new
   TCP connection or (phase 2, `restart` capability) on the same one. Exception (phase 2): while
   the parent uses the emergency channel and both sides have the `restart` capability, a media
   failure on the baby side only drops the PeerConnection; the TCP connection carrying the
   sound stays, the baby sends a new `offer` by itself after 2 s, and the parent may also ask
   for one with `restart`.
   Only the first `answer` after the baby's `offer` is used; an early or duplicate `answer` is
   ignored. A parent whose media stack is not ready when the `offer` arrives closes with `bye`
   `not_ready`. Bye reasons describe the sender: a receiver interprets `not_ready`,
   `too_many_parents`, `stopped` and `stopped_by_user` only when the peer sent them.
7. The parent reconnects forever with backoff 0.5, 1, 2, 4, 5, 5, … s. The backoff resets after a
   connection on which the baby's `hello` was received, and whenever the parent's network
   becomes available or changes its addresses (then it also retries at once). The baby keeps
   listening.
8. Parent media supervision (phase 2): when no WebRTC audio packets arrived for 5 s on a
   connection that is at least 5 s old, or the picture has been stalled for 8 s while audio is
   fine (then again after 15 s, 30 s, … up to 5 min), the parent rebuilds WebRTC: with a
   `restart`-capable baby and a fresh heartbeat (< 3 s) it sends `restart` (picture stall, or
   the emergency channel is in use); otherwise it closes the connection with `bye` (free-text
   reason starting with `reconnect:`) and reconnects at once. It also reconnects at once when
   its network came back while sound was missing. The baby treats a close like any other.
9. The baby may send a new `offer` on an existing connection at any time (on `restart`, or
   after it rebuilt its media stack because the microphone works again). The parent replaces
   its PeerConnection; the baby only uses the first `answer` after its latest `offer`. All ICE
   candidates of a PeerConnection are sent after its `offer`.

## Phase 2 additions (still version 1)

All are optional. A peer only uses a feature if the other side listed it in `hello.caps`;
an old peer ignores the unknown messages and the parent then falls back to phase-1 behaviour.

| cap | meaning |
|---|---|
| `status` | baby sends `status` messages |
| `audio_fallback` | baby serves the emergency audio channel (`fallback` / `audio`) |
| `restart` | baby understands `restart` and keeps a TCP connection without PeerConnection |
| `video_control` | baby understands `video` and the parent's `hello.video` |
| `stop_notice` | baby: sends `bye` `stopped_by_user` when the user stops it; parent: understands it (added after phase 2, still version 1) |
| `camera_control` | baby: understands `camera` and reports `light` in `status`; parent: sends `camera` (0.2.3, still version 1) |
| `camera_switch` | baby: reports `cameras` in `status` and understands `camera_select`; parent: sends `camera_select` (0.2.4, still version 1) |

### `status` (baby → parent)

```
{"type":"status","battery":57,"charging":true,"tempC":31.5,"mic":"ok","camera":"ok","parents":1,"video":true}
```

| field | type | meaning |
|---|---|---|
| `battery` | int | battery percent 0–100, `-1` unknown |
| `charging` | bool | plugged in (also when full) |
| `tempC` | number, optional | battery temperature in °C; missing = unknown |
| `mic` | `"ok"`, `"failed"`, `"unknown"` | `failed` = the microphone records nothing (error, phone call, another app); the baby keeps the connection and retries the mic itself; **the parent alarms at once** |
| `camera` | `"ok"`, `"failed"`, `"off"`, `"unknown"` | `off` = no parent wants video; `failed` = restarting / no frames for > 5 s |
| `parents` | int | parent units connected to the baby (hello done) |
| `video` | bool | the baby sends video to this parent |
| `light` | object, optional | camera brightness in effect (babies with `camera_control`), see [Camera brightness](#camera-brightness-camera-statuslight) |
| `cameras` | object, optional | the baby's cameras and the one in use (babies with `camera_switch`), see [Camera switch](#camera-switch-camera_select-statuscameras) |

Sent right after the baby's `hello`, every 5 s, and immediately when battery percent, charging,
mic, camera, parents or video change or the temperature changes by ≥ 1 °C. Battery values come
from Android's `ACTION_BATTERY_CHANGED` broadcast: a relevant change is sent at once (at most one
battery-triggered status per second; a change inside that second goes out with the next
once-per-second check), so it reaches the parent within about 1 s. Unknown values are
ignored by the parent. The parent shows battery/charging/temperature and warns (visible card +
one short notification sound) at battery ≤ 15 % while not charging (clears at ≥ 20 % or when
charging) and at ≥ 45 °C (clears at ≤ 42 °C).

### Audio emergency channel (`fallback`, `audio`)

For the case "WebRTC media is stalled but TCP still works". The parent sends
`{"type":"fallback","enabled":true}` when its supervision sees 3 s without WebRTC audio (while
signaling is up) and `{"type":"fallback","enabled":false}` once WebRTC audio has been flowing
again for 2 s. While enabled, the baby sends its microphone signal on this connection:

```
{"type":"audio","seq":12,"codec":"pcmu","rate":8000,"data":"<base64>"}
```

- `codec` `pcmu` = ITU-T G.711 µ-law, mono; `rate` = 8000 Hz (or the microphone rate if that is
  lower). One message = 100 ms = 800 bytes (≈ 1.1 KB as base64 in JSON, ≈ 85 kbit/s).
- `seq` increases by 1 per frame (per baby service; may restart at 1 on a new connection).
  Receivers detect losses from gaps and ignore duplicates.
- The baby taps the same microphone buffers WebRTC records (`SamplesReadyCallback`; while WebRTC
  records nothing because no PeerConnection sends, an own `AudioRecord` on Android 10+), downsamples
  by box averaging and encodes µ-law. At most 10 frames (1 s) are queued per connection; when
  the TCP send buffer is full, frames are dropped instead of delaying pings.
- A decoded `data` longer than 8000 bytes, or invalid base64, is a protocol error.
- The parent plays the frames through an `AudioTrack` (media usage, loudspeaker) with 200 ms of
  initial buffering, only while WebRTC audio is not flowing. Emergency audio counts as "sound
  arriving" for the alarm only once a frame was written to the speaker (an `AudioTrack` that
  cannot be created or written does not keep the alarm off), but the parent never shows OK on it: the state is a warning
  ("Emergency sound channel – picture unavailable") and WebRTC is rebuilt with `restart`
  every 5, 10, 20, 30, 30 … s until WebRTC audio is back.

### Audio-only mode (`video`)

If the parent's wish changed while its `hello` was on the way, it sends `video` right after the
baby's `hello` arrives.
`{"type":"video","enabled":false}` (or `video: false` in the parent's hello) makes the baby stop
sending video to this parent (sender encoding `active=false`, no renegotiation). The baby's
camera runs only while at least one connected parent wants video. The parent's supervision then
ignores the missing picture.

### `restart`

`{"type":"restart","reason":"..."}`: the baby disposes this parent's PeerConnection and sends a
new `offer` on the same connection; the TCP connection (heartbeat, status, emergency audio)
stays up. Old babies ignore it, so the parent only sends it to babies with the `restart` cap.

### Stop notice (`bye` `stopped_by_user`)

When the user presses Stop on the baby unit (button or notification) and confirms it in the
dialog that follows (a stray tap never stops the baby unit), the baby sends
`{"type":"bye","reason":"stopped_by_user"}` to every connected parent (flushed, then the orderly
close above). Every other end of the baby unit - a crash, an empty battery, Wi-Fi loss, the
system killing it, force-stop, a fatal media error - sends nothing or `bye` `stopped`.

The parent is strict. It ends monitoring **without alarm** only if all of these hold:

- a correctly decoded `bye` message ended the connection;
- its `reason` is the JSON string `stopped_by_user`, exactly (not trimmed, not case-folded);
- the baby's `hello` on that connection was read (accepted: version 1, role baby) and listed the
  `stop_notice` cap. The parent records it when the hello is read, so a bye that follows it is
  judged correctly even if the hello's processing is still queued.

Then the parent stops its service, plays a notice tone (3 times, alarm stream, independent of the
media volume; not with the debug extra `silentAlarm`), posts a heads-up (non-alarm) notification
"Baby unit was stopped",
shows it on its start screen, and does **not** reconnect. In every other case - including a
socket that simply closes, `bye` `stopped` or any other reason, or a bye before the hello - the
parent alarms exactly as before.

### Camera brightness (`camera`, `status.light`)

Added in 0.2.3 (still version 1). For dark rooms the parent unit has ONE brightness slider
(0 = Auto … 10). Its lower part moves the baby's camera, its upper part brightens only the
parent's own display. Only the camera part goes over the wire:

```
P→B {"type":"camera","brightness":5}
B→P {"type":"status", ..., "light":{"level":5,"control":true,"ev":2.0,"evMax":2.0,"lowLight":true,"minFps":5,"maxFps":30,"night":false,"applied":true,"seq":3}}
```

- `brightness` = camera level 0–6 = `min(slider, 6)`. Numbers outside are clamped by the receiver
  (also huge ones, they are not wrapped); a `camera` message with a missing, `null` or
  non-numeric `brightness` is ignored like an unknown message (no protocol error).
- The level is **shared**: the baby keeps one value for all parents; every `camera` message
  replaces it (last change wins) and the baby sends a `status` to every parent at once.
- The parent sends its level whenever the slider's camera level changes. After a `hello` it
  sends nothing until the baby's first `status.light`, and then decides
  (`Brightness.syncAfterHello`): same level - nothing; the baby got no `camera` request since it
  started (`seq` 0, it restarted) or the user changed the level on this parent while it was
  away (persisted "unsynced" flag) - it sends its own level; otherwise another parent changed
  it meanwhile - it takes the baby's level over. So a parent that rejoins (fresh install,
  Wi-Fi blip) never overwrites another parent's newer change with its stored one. Babies
  without `seq` (-1) get the parent's level, as before.
- Later, a parent that sees a different `light.level` in a status - more than 3 s after its own
  last request, so an older status overtaken by its request does not count - takes it over
  (another parent changed it).
- Only sent to babies with `camera_control`; old babies never get it (the parent then brightens
  digitally over the whole slider, see below).

Mapping on the baby (`light/Brightness.kt`, pure and unit-tested):

| camera level | exposure compensation (`CONTROL_AE_EXPOSURE_COMPENSATION`) | AE target fps range | scene |
|---|---|---|---|
| 0 | 0 | WebRTC's normal choice for 15 fps (`CameraEnumerationAndroid` penalty) | auto |
| 1–4 | 1/4 … 4/4 of the camera's positive range, at most +3 EV, rounded to its steps | normal | auto |
| 5 | as 4 | **low-light**: the range with the smallest minimum ≥ 5 fps that is below the normal minimum (else the largest minimum below 5) | auto |
| 6 | as 4 | the range with the lowest minimum below the normal one | night (`CONTROL_SCENE_MODE_NIGHT`) if available |

Auto exposure stays on (`CONTROL_AE_MODE_ON`, never with flash; the torch is never used). A
range with a lower minimum lets the camera expose longer in the dark, so it delivers **fewer
pictures per second**; the parent says so. If the camera has no lower range (and no night mode),
`lowLight` stays false ("camera at its limit").

`status.light` fields:

| field | type | meaning |
|---|---|---|
| `level` | int | the shared camera level 0–6 |
| `control` | bool | the camera can follow the level: positive compensation, a lower-minimum fps range or night mode exists (false: none of these, or the baby uses WebRTC's fallback capturer or Camera1 - the parents then brighten digitally over the whole slider) |
| `ev` | number | exposure compensation in effect, EV |
| `evMax` | number | largest positive compensation offered (capped at 3 EV) |
| `lowLight` | bool | long exposures allowed (lower minimum frame rate) or night mode on |
| `minFps`, `maxFps` | int | AE target fps range in effect, -1 unknown |
| `night` | bool | night scene mode in effect |
| `applied` | bool | the camera runs and `ev`…`night` are those of `level`; false while the camera is off (nobody watches video) or new settings are on their way to it - the baby then sends another status as soon as the camera has applied them. Missing = true |
| `seq` | int | `camera` requests the baby received since it started (0 = none: it restarted); missing = -1 |

`ev`, `lowLight`, `minFps`/`maxFps` and `night` always describe what the running camera really
does (nothing while it is off). If the camera refuses the tuned settings it runs with normal
exposure and reports the asked `level` with `applied: true`, `ev` 0, `lowLight` false: the parent
shows "camera at its limit" (also for levels 1–4 when the camera applies no compensation).

Wrongly typed fields inside `light` fall back to "unknown"/defaults instead of failing.

The parent's supervision derives its stale-picture threshold from it: normally 2 s; with
`lowLight` `max(2 s, 6000/minFps + 1 s)` (4 s if `minFps` is unknown), and the picture restart
waits 3 × that threshold (at least 8 s). This only concerns the picture; the audio supervision
and the alarm are unchanged.

Display part (parent only, no message): slider 7–10 = digital gain ×1.5, ×2, ×2.5, ×3 on this
parent's display (live renderer shader and look-back replay, curve `1 - (1 - x)^gain` per
channel). With an old baby or `control: false` the whole slider is digital: ×(1 + 0.2 · slider).

### Camera switch (`camera_select`, `status.cameras`)

Added in 0.2.4 (still version 1). One phone camera may be wide-angle, so the camera can be
chosen on the baby unit (chips on its screen, persisted there and used at the next start) and on
the parent unit ("Switch camera" = the next camera of the list). Babies with `camera_switch`
add to every `status`:

```
"cameras":{"current":"1","switching":false,"switches":2,
           "list":[{"id":"0","facing":"back","wide":false,"n":0},{"id":"1","facing":"front","wide":true,"n":0}],
           "failed":"2","failReason":"open_failed"}
```

| field | type | meaning |
|---|---|---|
| `current` | string | the selected camera (Camera2 id) |
| `switching` | bool | a camera is on its way and has not delivered a picture yet: a switch to `current`, a start with a camera that never delivered one, or going back after a failed switch. Parents then accept a picture gap of up to 12 s (no red "stale" frame, no video restart) |
| `switches` | int | successful switches since the baby unit started |
| `list` | array | usable cameras in the baby's order; the baby sends at most 8 (parents read no more) and always includes `current` |
| `list[].id` | string | camera id, ≤ 64 characters (Camera2 ids are short; Camera1 devices use names like `Camera 0, Facing back, Orientation 90`) |
| `list[].facing` | `"back"`, `"front"`, `"external"` | unknown values read as `external` |
| `list[].wide` | bool | diagonal field of view ≥ 1.15 × that of the narrower main camera (first back / first front camera; from focal length + sensor size) |
| `list[].n` | int | 1, 2, … when two cameras would otherwise get the same label, else 0 |
| `failed`, `failReason` | string, optional | the camera of the last failure: `open_failed` = the chosen camera could not be opened (the previous one is used again), `missing` = the stored camera no longer exists (the default back camera is used). Cleared by the next switch |

Labels are not on the wire: each side builds them in its own language from `facing`, `wide` and
`n` ("Back", "Front (wide)", "Back 2"), so both show the same name.

`{"type":"camera_select","id":"1"}`: the baby switches to that camera (last change wins, every
parent sees the result in the next status, sent at once). `"id":"next"` asks for the camera after
the one the baby really uses right now (the parent's "Switch camera" button sends this, so quick
taps cycle through all cameras even before the next status arrives). A missing, empty or non-string `id`
makes the message ignored (not a protocol error); an id the baby does not know is ignored by the
baby (it answers with a status). A malformed `status.cameras` is dropped (null); the rest of the
status stays valid. Old babies ignore `camera_select` (unknown type); a parent shows the switch
only for babies with `camera_switch` and more than one camera.

On the baby a switch only swaps the camera capturer: the PeerConnections, tracks and the audio
are untouched; the parents just receive frames of another camera (no renegotiation; picture size
and landscape rotation are per frame, front cameras un-mirrored). The brightness capabilities
of the new camera are announced in `status.light` and the shared level is applied again. Until the
new camera has delivered a picture the previous one is kept: if the new one fails (open error,
session error, no frames for 5 s counted from the moment the new camera is really started) the
baby goes straight back to it and reports `failed`/`open_failed`; `camera` stays `ok` during that
short pause. If only the app's own Camera2 capturer cannot drive the new camera (session or request
refused), WebRTC's capturer is tried once for it before going back (brightness then only digital).
The baby stores both the chosen camera and the last camera that delivered a picture: a choice
that fails at the next start (restart, media rebuild, chosen while the camera was off) also falls
back to the last good camera (or the default one).

Physical cameras behind a logical multi-camera are not listed separately (opening them needs a
physical-stream configuration); devices that expose them as separate camera ids get them listed.

The baby screen's setup preview (0.2.4) is local only: while it is visible the baby's camera
runs even without any parent (`camera` is then `ok` instead of `off`); nothing is signalled.

### Picture orientation


The baby unit always sends a landscape picture (rotated width > height), independent of the
display rotation, the lock screen and the activity orientation: it sets the frame rotation
itself (CVO / `VideoFrame` rotation, chosen from the camera's sensor orientation and the
device's gravity sensor, which only picks which landscape is upright). Nothing changes on the
wire; a receiver must simply honour the frame rotation, as WebRTC renderers do.

### Look-back (parent unit, local only)

The parent unit's look-back (last 60 s of the received picture, "−10 s" / "Live") is purely
local: no new message, field or cap, nothing is requested from the baby unit, and the baby unit
cannot tell whether a parent is looking back. The parent keeps receiving and playing the live
sound and keeps sending heartbeats/`fallback`/`video` exactly as before. The look-back buffer
stops when the parent is in audio-only mode (`video` `enabled=false`), simply because no
picture arrives; it is not signalled.

### Sender priorities ("audio before video")

Audio sender: `bitratePriority` 4.0, network priority HIGH (DSCP). Video sender: bitrate cap
1 Mbit/s, max 15 fps, `bitratePriority` 0.5, network priority LOW, degradation preference
BALANCED (under pressure frame rate and resolution are reduced in steps; audio is not reduced
for video). Opus stays at its default bitrate with in-band FEC.

## Version 2: pairing, authentication, standby (0.3.0)

Version 2 replaces the open hello exchange of version 1. A parent unit must be **paired** once
with a baby unit by typing a 4-letter code shown on the baby unit; after that the two phones
trust each other and authenticate every connection with a shared 32-byte key. Every line after
the handshake carries a MAC, so nobody on the Wi-Fi can connect, watch, inject or replay
commands. Version 2 also adds **standby**: a parent unit can switch the baby unit's monitoring
(camera + microphone) off and on.

The signaling lines are authenticated, not encrypted (they only carry SDP, ICE, status and
commands). The media is encrypted by WebRTC (DTLS-SRTP); its DTLS fingerprints travel in the
authenticated SDP, so the media peer is verified too.

### Identities

Each installation creates a random **device id** once: 16 random bytes as 32 lowercase hex
characters (`[0-9a-f]{32}`), stored with the app's data. The baby and parent roles keep separate
stores (one phone can be both). Display names are not trusted for anything.

### Pairing code

- 4 letters from `ABCDEFGHJKLMNPQRSTUVWXYZ` (24 letters, no `I` and `O`): 331,776 codes.
- Shown on the baby unit. A new code at every start of the baby unit and after every successful
  pairing; the user can tap "New code" at any time.
- Input on the parent: case-insensitive; spaces and dashes are ignored (`" kx-mb "` = `KXMB`).
- After 3 wrong codes the baby unit makes a new code. After 10 wrong codes in a row pairing is
  **blocked** (no code is shown, every `pair` gets `bye` `pairing_blocked`) until the user taps
  "New code" on the baby unit. A successful pairing resets the counters.
- A paired parent unit never needs the code again. The baby unit can remove all paired parent
  units ("Remove all"); they then get `bye` `not_paired` and ask for a new code.

### Crypto primitives

| Name | Definition |
|---|---|
| ECDH | P-256 (secp256r1). Public keys on the wire: uncompressed X9.63 point, 65 bytes (`04 ‖ X ‖ Y`), base64. The receiver must reject points not on the curve. Each pairing uses fresh random key pairs on both sides. |
| `Z` | ECDH shared secret: the 32-byte X coordinate (what `ECDH` / `SecKeyCopyKeyExchangeResult` with `.ecdhKeyExchangeStandard` / CryptoKit `sharedSecretFromKeyAgreement` raw bytes return). |
| `SHA256(…)`, `HMAC(key, …)` | SHA-256 and HMAC-SHA-256 over the concatenation `‖` of the listed byte strings. |
| strings | UTF-8 bytes, no terminator, except where `0x00` is written explicitly. |
| `pid`, `bid` | the parent's / baby's device id as ASCII (32 bytes of hex text, not decoded). |
| `nP`, `nB` | the parent's / baby's hello nonce: 16 random bytes (decoded from base64), fresh for every connection. |
| base64 | standard alphabet with padding (RFC 4648 §4), no line breaks. |

Derived values:

```
codeKey = SHA256("babyphone-pair-code-v1|" ‖ CODE)          CODE = the 4 normalized letters
T       = SHA256("babyphone-pair-v1" ‖ pid ‖ 0x00 ‖ bid ‖ 0x00 ‖ nP ‖ nB ‖ pubP ‖ pubB ‖ Z)
K       = HMAC(Z, "babyphone-pair-key-v1" ‖ T)              the long-term pairing key (32 bytes)
A       = SHA256("babyphone-auth-v1" ‖ pid ‖ 0x00 ‖ bid ‖ 0x00 ‖ nP ‖ nB)
Ks      = HMAC(K, "session" ‖ A)                            per connection
keyP2B  = HMAC(Ks, "p2b")                                   line MAC key parent -> baby
keyB2P  = HMAC(Ks, "b2p")                                   line MAC key baby -> parent

pair.mac    = HMAC(codeKey, "parent" ‖ T)
paired.mac  = HMAC(codeKey, "baby"   ‖ T)
auth.mac    = HMAC(K, "parent" ‖ A)
auth_ok.mac = HMAC(K, "baby"   ‖ A)
```

All `mac` fields are 32 bytes, base64 (44 characters). Compare MACs in constant time.

### Handshake

The parent connects and sends its `hello` at once; the baby answers with its own `hello`. Both
hellos are unsigned. Then exactly one of two exchanges follows:

**Authentication** (the parent has a key `K` for this baby id):

```
P→B {"type":"hello","proto":2,"role":"parent","name":"Pixel 7a","caps":[…],"video":true,
     "id":"<pid>","nonce":"<nP b64>","pair":false}
B→P {"type":"hello","proto":2,"role":"baby","name":"Pixel 3","caps":[…],
     "id":"<bid>","nonce":"<nB b64>"}
P→B {"type":"auth","mac":"<auth.mac>"}             (unsigned; the parent signs every later line)
B→P {"type":"auth_ok","mac":"<auth_ok.mac>"}      (unsigned; the baby signs every later line)
B→P {"type":"offer",…,"mac":"…"}                  (normal version-1 traffic, all signed)
```

**Pairing** (the user typed the code):

```
P→B {"type":"hello",…,"id":"<pid>","nonce":"<nP>","pair":true,"pub":"<pubP b64>"}
B→P {"type":"hello",…,"id":"<bid>","nonce":"<nB>","pub":"<pubB b64>"}
P→B {"type":"pair","mac":"<pair.mac>"}            (unsigned; the parent signs every later line)
B→P {"type":"paired","mac":"<paired.mac>"}        (unsigned; the baby signs every later line)
```

After `paired` both sides store `K` under the peer's device id (the baby also stores the parent's
name for its list). The keys for the line MACs of this connection come from `K` and `A` exactly
as in an authentication, so the connection simply continues.

Order and checks:

1. The **parent proves first**: the baby checks `auth.mac` (or `pair.mac`) before it sends
   anything derived from its key or code. A wrong proof gets `bye` `not_paired` (auth) or
   `wrong_code` / `pairing_blocked` (pair) and the connection closes.
2. The baby arms the check of incoming MACs (key `keyP2B`, sequence 0) right after a valid
   `auth`/`pair`, then sends `auth_ok`/`paired`, and signs every later line (key `keyB2P`,
   sequence 0).
3. The parent signs every line after its `auth`/`pair` (key `keyP2B`, starting at sequence 0).
   On `auth_ok`/`paired` it checks the proof; a wrong one is answered with `bye` `auth_failed`
   (the parent then shows "the baby unit could not prove that it is the paired one" and asks for
   the code). Only then does it check incoming MACs (key `keyB2P`, sequence 0) and treat the
   baby's hello as received.
4. A parent without a key for the baby id closes with `bye` `pairing_needed` and asks the user
   for the code; it reconnects with `pair: true` once the user typed it. A baby without a key for
   the parent id answers `auth` with `bye` `not_paired`; the parent then deletes its key for that
   baby and asks for the code.
5. Until the handshake is done, only `hello`, `auth`, `auth_ok`, `pair`, `paired`, `ping`,
   `pong` and `bye` may be sent; everything else is dropped by the sender and ignored by the
   receiver. The handshake must finish within 10 s of the TCP connect (`bye`
   `handshake_timeout`).
6. A peer with `proto` ≠ 2 gets `bye` `unsupported_protocol` (version-1 phones must be updated).
   A hello without a valid `id` / `nonce` (or `pub` when pairing) is answered the same way.
7. While the parent waits for the user to type a code it does not reconnect and raises **no
   alarm** (nothing is monitored yet). The parent never shows a "connection lost" alarm for a
   failed handshake.

### Line MACs

After the handshake, every line in both directions (including `ping`, `pong` and `bye`) carries
a `mac` field as its **last** field:

```
line  = JSON[0 .. len-1] ‖ ",\"mac\":\"" ‖ base64(mac) ‖ "\"}"
mac   = HMAC(lineKey, seq ‖ JSON)
```

- `JSON` is the exact UTF-8 text of the message without `mac` (ending with `}`); the sender
  replaces that final `}` with `,"mac":"…"}`. The receiver takes the last 54 characters of the
  line (`,"mac":"` + 44 + `"}`), recomputes the MAC over the rest plus `}`, and only then parses
  the JSON. No JSON canonicalization is needed.
- `seq` is a per-direction line counter as 8-byte big-endian integer, starting at 0 with the
  first signed line and +1 for every line. It is not sent; a dropped, repeated or reordered line
  makes the MAC fail.
- A line without a valid MAC is a protocol error: the connection closes (no `bye`) and the
  parent reconnects normally.

### Standby (`monitor`, `status.monitoring`)

For a phone that stays plugged in at its place. On standby the baby unit keeps the app, the
TCP connections, the heartbeat and `status` running, but disposes every PeerConnection and does
not use the camera or the microphone at all. Shared by all parents, the last change wins.

| Message | Fields | Meaning |
|---|---|---|
| `monitor` (parent → baby) | `on` (bool) | Start (`true`) or stop (`false`) monitoring on the baby unit. Requires cap `standby`. |
| `status.monitoring` | bool, default `true` | The baby unit is monitoring (`false` = standby). |
| `status.monitoringBy` | string, optional | Display name of the parent unit that changed it last (absent = changed on the baby unit itself). |

Baby unit:

- `monitor` `false`: dispose all PeerConnections and the emergency audio channel, release camera
  and microphone, send `status` to every parent at once. Later `restart` / `fallback` are ignored
  while on standby.
- `monitor` `true`: open camera and microphone, create a new PeerConnection and `offer` on every
  connection, send `status`.
- A parent connecting during standby gets the handshake and `status` (`monitoring: false`), no
  `offer`.
- The baby unit can be started on standby ("Start on standby"). The user can also switch
  standby on the baby unit itself.

Parent unit:

- `status.monitoring == false`: drop the PeerConnection, show "Baby unit is on standby"
  with a big "Start monitoring" button, and **suspend all supervision** (no alarm for missing
  sound, picture or connection; the motion alert pauses with reason "standby"). Supervision
  starts fresh (all timers reset) when `monitoring` turns `true` again.
- After sending `monitor`, show the change as pending until a `status` with the new value
  arrives (max. 5 s, then show the state the baby reports again).
- If the connection drops during standby, the parent keeps showing standby and reconnects
  quietly (no alarm) until it learns the new state.

Note: Android does not allow a camera/microphone app to start itself after a reboot, so after a
reboot of the baby phone the app must be opened there once (start on standby is fine).

### Known limitations

- A **passive** listener on the Wi-Fi learns nothing that helps to guess the code (the ECDH
  secret `Z` is in `T`). An **active** man in the middle *during the pairing moment* could
  try all 331,776 codes offline against one recorded `pair` message and then impersonate the
  baby to that parent. Pairing is meant for a home network; the 4-letter code is a usability
  choice. Authentications after pairing do not depend on the code.
- The display names in hellos are not authenticated before the handshake completes.

### Test vectors

Fixed inputs (only for these vectors; real phones use random keys and nonces):

| Input | Value |
|---|---|
| `pid` | `00112233445566778899aabbccddeeff` |
| `bid` | `ffeeddccbbaa99887766554433221100` |
| `nP` | bytes `00 01 … 0f` (base64 `AAECAwQFBgcICQoLDA0ODw==`) |
| `nB` | bytes `10 11 … 1f` (base64 `EBESExQVFhcYGRobHB0eHw==`) |
| parent private key | `1111…11` (32 bytes of 0x11) |
| baby private key | `2222…22` (32 bytes of 0x22) |
| CODE | `KXMB` |

Results (hex unless noted):

```
pubP        = 040217e617f0b6443928278f96999e69a23a4f2c152bdf6d6cdf66e5b80282d4ed194a7debcb97712d2dda3ca85aa8765a56f45fc758599652f2897c65306e5794
pubP b64    = BAIX5hfwtkQ5KCePlpmeaaI6TywVK99tbN9m5bgCgtTtGUp968uXcS0t2jyoWqh2Wlb0X8dYWZZS8ol8ZTBuV5Q=
pubB        = 04d65a93977caa3d1b081852ff57a79e465f1660577304baead505dd3a48589cf350185e895372df6221ea3a137557e473fddb6755f05bd507c3c533fce9c91285
Z           = ccfc261f58193c98ca4ad4a53bbac6f0ee29bc4d48438090446908622ca79af6
codeKey     = 09dedd52c036c753d020231f5b4ef8c3ee5ee8113b22949823205cac089e7219
T           = e672a7f43c77a4d6831f650095c48dafd1889426cb9d1f84d1a493c72e43b90c
pair.mac    = WKRi1NuAqqIR7qKP5kMd/jQrk4KV7OwaAj/dPQ/+fe8=      (base64)
paired.mac  = cWwAPb17chsEJqhn5PmCxYvJdNK4u76ljJ7RXal69lM=      (base64)
K           = e18448d5da9cff0181641d9e51a1e54eb2a562843694dc2d1b86ada4388b6b7a
A           = 146ed288bc301e65f3e4240fc34475945579247252b3bb7bddc0f24a7d980d99
auth.mac    = +z8NAFc/Ddu79TshUtVixMj6IThSws9i2dXqxchxGlI=      (base64)
auth_ok.mac = 7Wq+nYuWzf4vavaw6TNpPtPeFRXtoxz7lIVhPvF3OJA=      (base64)
Ks          = 289fc9046cb97a03c7014464e91a29e3b6f5b2ddd8742e060daa0ca1e704b5f0
keyP2B      = 486660094d4acc8390450d355e838f3dc841ecdaa7b3f34d45f1bf9f09dc7287
keyB2P      = b8f494811ebc92ce68b84bf98a17b9b02fbbfb584ff1a04945d316af5b1e3657
```

Signed lines: the first parent line (seq 0) `{"type":"monitor","on":true}` becomes

```
{"type":"monitor","on":true,"mac":"Uz8fYUhHACQQCIUp3NGXyBZMoB+8NydBMtJSlZGst00="}
```

and the second baby line (seq 1) `{"type":"status","monitoring":false}` becomes

```
{"type":"status","monitoring":false,"mac":"viOpzY3XdNQ7qjPsOh90Jtkv5oCf2GZtW3CZ4r/WdIE="}
```

These values are checked by `PairingVectorsTest` and were cross-checked with an independent
Python implementation (`cryptography` package).

## Versioning

`proto` is a single integer. Version 1 = phase 1/2 builds up to 0.2.7 (no authentication).
Version 2 = this document (0.3.0): pairing, authentication, line MACs, standby. Versions 1 and 2
cannot talk to each other (`bye` `unsupported_protocol`).
