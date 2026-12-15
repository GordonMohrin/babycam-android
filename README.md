# Babyphone

An Android baby monitor that works **only on your local Wi-Fi**: one phone (the *baby unit*)
streams camera and microphone, another phone (the *parent unit*) shows the picture and plays the
sound through the loudspeaker. No account, no cloud, no servers, no ads, no analytics.

Status: **phase 2 (reliability) implemented** (version 0.2.4) – supervision and alarm,
audio emergency channel, baby status, audio-only mode, diagnostics; see [PLAN.md](PLAN.md).
0.2.1 (after real-phone tests): the picture is always landscape, Stop on the baby unit ends the
parent unit without alarm, faster microphone re-probe and battery status.
0.2.2: **look-back** on the parent unit (jump back 10 s at a time, up to 1 minute).
0.2.3: **brightness for dark rooms**, set on the parent unit (baby camera exposure + low-light
mode, then digital brightening of the parent's display).
0.2.4: **switch camera** (e.g. to the wide-angle one) on the baby unit or from the parent unit,
and a **setup preview** on the baby screen for placing the phone.
0.2.6: on the parent unit **zoom** (pinch, double tap), **fullscreen**, the picture over
the **whole width in landscape**, look-back **−10 / −5 / +5 / +10 s** and the app's **own volume**.
0.2.7: **motion alert** on the parent unit (a chime when something moves in the picture or in a
chosen area), with night view; purely parent-side, no protocol change.
This is an **unsecured test build**: there is no pairing yet, so anyone on the same Wi-Fi can
connect to a baby unit.

## How it works

- WebRTC (`io.github.webrtc-sdk:android` 150.7871.09, M150) carries audio and video directly
  between the phones. No STUN/TURN: LAN host candidates only.
- The baby unit runs a small TCP signaling server on port **47900** and advertises itself via
  NSD/mDNS as `_babyphone._tcp`. The parent unit lists discovered units or takes a manual IP.
  Protocol: [docs/PROTOCOL.md](docs/PROTOCOL.md).
- Both units run as foreground services (baby: `camera|microphone`, parent: `mediaPlayback`)
  with a partial wake lock and Wi-Fi locks, so they keep working with the screen off.
- Audio on the baby unit: `VOICE_RECOGNITION` source (falls back to `MIC` if that fails),
  hardware AEC/NS off, software echo cancellation / noise suppression / auto gain off, Opus mono
  with in-band FEC and without DTX. Parent playback uses media usage on the loudspeaker
  (`MODE_NORMAL`), never the earpiece.
- Video: 640×480 @ 15 fps, back camera preferred; H.264 if a hardware encoder exists, else VP8.
  The camera is restarted automatically (backoff 1–10 s) on errors, disconnects, freezes or
  5 s without frames. The camera **only runs while at least one connected parent wants video**
  (not with nobody connected, not when all parents are in audio-only mode). Blocking camera
  calls (`stopCapture`, `dispose`) run on their own thread, never on the WebRTC thread.
- **Picture always landscape.** WebRTC's camera capturer derives the frame rotation from the
  display rotation, and the lock screen forces the display to portrait - so a baby unit lying
  in landscape sent a portrait picture as soon as it was locked. Now the baby unit rewrites the
  rotation of every frame before it enters the `VideoSource` (wrapped `CapturerObserver`, no
  camera restart): only rotations that make the picture landscape are used (camera sensor
  orientation and front/back camera are taken into account), and the gravity sensor
  (`TYPE_GRAVITY`, else a low-passed accelerometer) only picks **which** landscape is upright,
  so the picture is never upside down. A new landscape orientation is taken over after 1 s
  (±30° window); standing in portrait or lying flat keeps the last choice (default: the natural
  landscape, top of the phone to the left). Held upright, the picture is simply rotated by 90°
  (accepted). The sensor runs only while the camera runs; with the screen off/locked it keeps
  reporting because the baby unit is a foreground service with a partial wake lock (checked on
  the emulator: events every ~200 ms while `mWakefulness=Asleep`); if a device paused it anyway,
  the last landscape choice simply stays. Logic: `rtc/LandscapeRotation.kt` (pure, unit-tested).
  The parent shows the picture in exactly its aspect ratio (letter-/pillarboxed, never cropped)
  in both of its own orientations.
- **Audio before video:** audio sender `bitratePriority` 4.0 / network priority HIGH; video
  sender capped at 1 Mbit/s, 15 fps, `bitratePriority` 0.5 / priority LOW, degradation
  preference **BALANCED** (under pressure frame rate and resolution drop in steps; we chose
  BALANCED over MAINTAIN_FRAMERATE because a sharp-but-jerky or smooth-but-blurry picture are
  both fine for a baby monitor, and BALANCED reacts in smaller steps).
- **Audio-only mode** (switch on the parent, remembered): the baby stops sending video to that
  parent (no renegotiation) and the supervision ignores the missing picture. The picture area is
  covered black, so the last frame never stays visible.
- **Supervision on the parent (phase 2).** "OK" is shown only while audio really arrives AND can
  be heard (WebRTC inbound `packetsReceived` increasing while this phone's playout works, polled
  every 0.5 s; emergency frames only once written to the speaker). Levels:

  | level | when | what happens |
  |---|---|---|
  | `STARTING` | no audio yet since start (< 3 s) | "Connecting…"; the plan's 3 / 10 s also apply from start: warning after 3 s, **alarm after 10 s** ("never connected") |
  | `OK` | audio within the last 3 s, heartbeat < 3 s, signaling + ICE up, playout works, media volume > 0, signal not digitally silent | green "Sound arriving" + live level meter |
  | `WARNING` | ≥ 3 s no audio, or (while sound arrives) heartbeat late / ICE disconnected / signaling down / playout error / media volume 0 / signal exactly 0 for 3 s | yellow; "No sound for X s" only when sound is really missing, otherwise the level meter and the cause |
  | `RECOVERING` | ≥ 5 s no audio | the connection is torn down and rebuilt at once |
  | `ALARM` | see below | **loud alarm** (looping tone with alarm usage – audible with media volume 0 and the ringer silent – plus vibration), heads-up notification with "Mute alarm", full-width red banner with the reason |

  Alarm when: ≥ 10 s no audio; the baby reports `mic=failed`; the received signal has been
  exactly 0 for 10 s (baby microphone silenced by a call or another app); this phone's media
  volume has been 0 for 10 s; or the link flaps (the 3rd dropout of ≥ 3 s within 60 s, or any
  dropout within 60 s after an alarm ended). The alarm clears only after audio has arrived
  again without gaps for 2 s (10 s while the link is unstable, so a flapping link keeps it on;
  a TCP reconnect alone never clears it). "Mute alarm" silences the current outage only; the
  next outage alarms again. The alarm itself must be audible: the alarm stream is raised to
  at least 70 % while it sounds (restored afterwards), the tone is recreated every 2 s if it
  does not play, and if it still does not play the alarm notification switches to a channel
  with its own insistent alarm sound. A video-only stall never alarms: the picture shows
  "Picture is X s old" with a red frame (> 2 s) and after 8 s the peer connection is
  restarted (backoff 15 s, 30 s … 5 min; after switching audio-only off the 8 s count from
  the switch, and a new PeerConnection on an existing connection gets its own 8 s). While the
  baby reports `camera=failed` (e.g. another app holds its camera) no restart is asked for - the
  baby restarts its camera itself and a new PeerConnection would only interrupt the sound; the
  8 s count again from the moment the camera works. After a PeerConnection reset the renderer is blanked, so an old frame never
  looks live. Logic: `parent/Supervisor.kt` (pure Kotlin, unit-tested with a fake clock).
- **Parent unit survives a process kill.** The service is `START_STICKY` and saves its target
  (host, port, name) in the preferences; after a kill Android restarts it and it reconnects
  ("Monitoring was interrupted" notification). Behind that, an AlarmManager watchdog checks
  every ~minute (inexact, later in Doze) whether the service still writes its heartbeat; if
  not, it restarts it, and if Android refuses a background start it posts a loud insistent
  "Parent unit is NOT monitoring!" notification. Opening the app also resumes a killed parent
  unit. A fatal media setup error posts the same loud notification before the service stops.
  A main-thread watchdog alarms if the supervision thread stops ticking for 8 s.
- Reconnect: unlimited, backoff 0.5 s → 5 s; network callbacks (network available / addresses
  changed) reset the backoff and retry at once. Addresses that were only added (e.g. IPv6 a
  moment after IPv4) retry a failing connect but never tear down a working connection.
- **Audio emergency channel ("sound always works").** If WebRTC audio stops for 3 s while the
  TCP signaling connection still works, the parent asks the baby for the emergency channel:
  the baby taps its microphone buffers (WebRTC `SamplesReadyCallback`, also the synthetic
  tone), downsamples to 8 kHz mono, encodes G.711 µ-law and sends 100 ms frames over the
  signaling connection (≈ 85 kbit/s). The parent plays them through its own `AudioTrack`
  (media, loudspeaker). While only the emergency channel delivers sound there is **no loud
  alarm**, but the parent shows "Sound via emergency channel – picture unavailable" (yellow,
  red frame around the video) and keeps rebuilding WebRTC (`restart` on the same TCP
  connection, every 5, 10, 20, 30 s). The channel stops 2 s after WebRTC audio flows again.
  Losing both paths alarms as before. Details: [docs/PROTOCOL.md](docs/PROTOCOL.md).
- **Baby status** every 5 s and on change: battery %, charging, battery temperature, mic and
  camera health, number of connected parents. Battery changes come from the
  `ACTION_BATTERY_CHANGED` broadcast and are sent at once (rate-limited to one per second), so
  they reach the parent within about 1 s. The parent shows battery/charging/temperature and
  warns visibly with one short notification sound at battery ≤ 15 % while not charging and at
  ≥ 45 °C. A failed baby microphone (`mic=failed`) makes the parent **alarm at once** with
  "The baby unit's microphone is not working".
- **Microphone robustness (baby):** a microphone error (phone call, another app) no longer
  drops the parents. The connections stay, the status says `mic=failed`, and the mic is probed
  with a short own `AudioRecord` (backoff 2, 4, 5, 5, … s - capped at 5 s so a freed microphone
  is picked up quickly). Only when a probe records again
  is the media stack rebuilt; every parent then gets a new PeerConnection on its existing
  connection. A fatal error with `VOICE_RECOGNITION` switches to `MIC` at once.
- **Baby-side hints:** the baby screen shows "1 parent unit connected" / "Nobody is listening".
  If no parent is connected for a configurable time (1/2/5/10 min, default 2 min) - counted
  from the last one leaving, or from the start if none ever connected - a big red "Nobody is
  listening" card appears and a quiet double beep sounds every 30 s (switchable; never with
  the debug extra `silentAlarm`).
- **Microphone watchdog (baby):** besides WebRTC's error callbacks, the baby checks the recorded
  buffers itself: no buffers for 3 s while recording, or only exact zeros for 5 s (Android
  silences an app's recording this way during a call; on Android 10+ also
  `AudioRecordingConfiguration.isClientSilenced`), count as a microphone failure (`mic=failed`,
  parents alarm, probing). The probe only succeeds on non-zero samples.
- **Stop on the baby unit ends the parent unit too - without alarm.** Stop on the baby unit is
  never a single tap: the button and the notification's Stop action (which opens the app) both
  show a confirmation dialog ("Stop the baby unit? The parent units stop monitoring too…").
  Only after "Stop monitoring" the baby sends `bye` `stopped_by_user` to every parent (flushed,
  then a graceful TCP close). The parent then stops its service, plays a notice tone (a falling
  two-tone, 3 times, on the **alarm** stream - so a media volume of 0 does not swallow it; not
  with `silentAlarm`), posts a heads-up notification "Baby unit was stopped" (warning channel,
  with its sound), shows it on its start screen and does **not** reconnect. Strict: only a
  correctly decoded bye with exactly that reason, on a connection whose baby hello (with cap
  `stop_notice`) was read, counts (the hello is recorded on the reader thread, so a Stop right
  after connecting is not mistaken for an outage).
  Everything else - crash, empty battery, Wi-Fi loss, system kill, force-stop, a socket that
  simply closes, `bye stopped` or any other reason - alarms exactly as before
  (`parent/StopNotice.kt`, unit-tested).
- **Look-back on the parent unit (0.2.2).** The parent always keeps the last **60 s of the
  received picture** - in memory only, never on disk, no recording feature; cleared when the
  parent unit stops or switches to another baby unit. Under the video: **"−10 s"** (each tap goes
  10 s further back from the current position, at most 60 s behind live or as far as the buffer
  reaches; disabled while nothing is buffered) and **"Live"**. While looking back the video area
  shows the buffered picture playing forward at normal speed, framed in purple (never the live
  look) with a big "−20 s · not live" banner, the wall-clock time of the shown moment
  (HH:MM:SS), "Back to live in N s · the sound is live" (while the live sound is not OK - warning,
alarm, emergency channel - "· live sound: see the warning above" instead, so a replay never says
"the sound is live" while nothing can be heard) and a progress bar of the buffer. The replay plays until it
  reaches the moment of the last "−10 s" tap, then switches back to live by itself; it also
  ends when the screen goes off or the app is left, so waking the phone always shows live.
  Gaps (reconnects, audio-only, picture stalls > 2 s) stay in the timeline and show "No picture
  in this stretch". **Safety:** only the picture is buffered - the **sound stays live** and is
  never replayed; supervision and alarm keep running unchanged; the red alarm banner stays above
  the replay, and if the live level is not OK a "LIVE: …" strip (yellow/red) is shown on top of
  the replayed picture as well - also for a stale live picture ("LIVE: the live picture is N s
  old", red), which keeps the level at OK while the sound flows, and for a failed baby camera. Technique: a second `VideoSink` on the remote track; at most
  10 fps are taken; if the encoder thread (background priority) is still busy, the frame is
  dropped. The decoder's frame is never retained: it is copied synchronously (scaled `toI420()`
  -> NV21, ~1-3 ms, `lookbackCopyMs`) and let go before `onFrame` returns, and only the JPEG
  compression of that copy runs on the background thread - so a starved background thread can
  never hold a hardware decoder's texture and stall the live picture. Each frame: `toI420()` (scaled down
  only if larger than 640×480) → NV21 → `YuvImage` JPEG quality 70. Ring buffer bounded by time
  (60 s) **and** bytes (48 MB, at most a quarter of the app's heap limit). Buffering continues
  with the screen off; it stops in audio-only mode and on `onTrimMemory` (RUNNING_LOW/CRITICAL,
  MODERATE and above, `onLowMemory`; not UI_HIDDEN/BACKGROUND, which come at every screen-off):
  the buffer is dropped, the UI says so and recording pauses for 2 minutes. Measured on the
  emulator (synthetic 640×480 VP8 picture, 15 fps): ~11 KB per frame, 601 frames ≈ 6.8 MB for
  the full minute (Java heap 28 MB with a full buffer, 17 MB after dropping it), 4-5 ms per frame
  on the encoder thread, about 4.5 % of one CPU core in total (encoder thread 1.3 %, texture
  read-back 1.6 %), audio unaffected (`level=OK` throughout). A real camera picture compresses
  worse (expect 25-50 KB per frame, 15-30 MB per minute). Logic: `lookback/LookbackLogic.kt`
  (pure, unit-tested: buffer, seek, auto-return, gaps, rate gate, memory policy, I420→NV21);
  Android part: `lookback/LookbackRecorder.kt`, UI `ui/LookbackUi.kt`.
- **Brightness for dark rooms (0.2.3).** One slider on the parent unit (0 = **Auto** … 10, plus
  an "Auto" button), remembered on the parent. After a reconnect the parent sends its level
  again only if the baby unit restarted (it reports how many requests it got since its start) or
  the slider was moved on this phone meanwhile; otherwise it takes over the baby's current level,
  so a rejoining parent never overwrites another parent's newer change. Two stages: **(A) the baby's camera** - levels 1–4 raise the exposure compensation
  (up to the camera's maximum, at most +3 EV), level 5 switches on a **low-light mode** (an AE
  frame-rate range with a lower minimum, e.g. 5–30 fps, so the camera may expose longer), level 6
  the lowest minimum frame rate plus the night scene mode if the camera has one; **(B) this
  display** - levels 7–10 brighten the picture digitally (×1.5 … ×3, curve `1-(1-x)^gain`, so dark
  parts get brighter without clipping highlights), identically in the live picture (own GL drawer
  `org.webrtc.BoostGlDrawer` in the `SurfaceViewRenderer`) and in the look-back replay (lookup
  table). A short line under the slider says what is active, e.g. "camera +2 EV · low-light
  mode: fewer pictures per second (from 5 fps) · display ×1.5" (or "camera at its limit", "the
  baby unit's camera cannot be adjusted – this display only"). The camera level is **shared** by
  all parents of a baby unit (last change wins; the others' sliders follow), the display gain is
  local. The baby screen shows the current brightness and which parent set it. The torch/flash
  is never used. With an old baby unit (no cap `camera_control`) or a camera that cannot be
  adjusted (no positive compensation, no lower-minimum fps range, no night mode) the whole
  slider is digital. While the baby's camera is off (nobody watches video) the line says so
  ("camera is off – applies as soon as the picture is on"); a level the camera is still
  applying shows "camera: being set…" until the baby's next status (sent as soon as the camera
  has applied it). In low-light mode the parent accepts older pictures
  before calling them stale (derived from the announced minimum frame rate; audio supervision
  untouched). **How:** WebRTC's `Camera2Capturer` builds its `CaptureRequest` internally, so the
  baby unit now opens real cameras with its own small Camera2 capturer
  (`rtc/LightCamera2Capturer.kt`: camera → `SurfaceTextureHelper` texture frames exactly like
  WebRTC's `Camera2Session`, plus a repeating request we control). A brightness change only
  replaces the repeating request: no camera restart, no new PeerConnection, audio untouched. If
  the own capturer fails twice in a row in a way that speaks against it (capture session or
  request refused, or no frame for 5 s although the session runs - a camera in use by another
  app, a disconnect or a device error do not count), the baby falls back to WebRTC's capturer
  (`capturer=webrtc-camera2`, `light.control=false`) and tries its own again when the camera is
  wanted again or a parent raises the brightness (at most once a minute). AE target fps ranges
  are requested exactly as the camera lists them (also on devices that report ×1000 values);
  Camera1-only devices use WebRTC's Camera1 capturer (also digital only). We chose this over
  Camera1 parameters (deprecated API, worse on modern phones) and reflection into
  `Camera2Session` (private fields, breaks with any WebRTC update). Logic: `light/Brightness.kt`
  (slider → camera level / exposure steps / fps range / display gain / stale threshold, pure and
  unit-tested), protocol: [docs/PROTOCOL.md](docs/PROTOCOL.md#camera-brightness-camera-statuslight).
- **Switch camera (0.2.4).** The baby unit lists all usable cameras (Camera2 ids with a normal
  picture; depth-only cameras skipped) and names them by facing, plus "(wide)" when the diagonal
  field of view (focal length + sensor size) is at least 1.15 × that of the narrower main camera
  (first back / first front), plus a number if two would get the same name ("Back", "Front
  (wide)", "Back 2"). The baby screen shows the camera in use and one chip per camera; the choice
  is stored on the baby unit and used at the next start (if that camera no longer exists, the
  default back camera is used and the screen says so). Parent units with a baby that announces
  `camera_switch` show "Baby unit camera: …" and a **Switch camera** button (the next camera of
  the list); the choice is shared by all parents, last change wins, everyone sees the camera in
  use. A switch only swaps the capturer on the baby (no new PeerConnection, the sound is never
  interrupted; the picture pauses for well under a second): own Camera2 capturer with brightness,
  watchdog, audio-only rule and fallback to WebRTC's capturer as before; sensor orientation and
  facing are per capturer, so the landscape rotation is right for front cameras (un-mirrored, as
  the parents always got it); the new camera's brightness capabilities are announced and the
  shared level is applied again. If the chosen camera fails before its first picture (open error,
  session error, no frames for 5 s after the new camera really started) the baby goes back to the
  previous camera at once and both screens say "X could not be opened – Y is used again"; if only
  our own capturer cannot drive that camera, WebRTC's capturer is tried once first. The baby keeps
  the last camera that delivered a picture as well, so a choice that fails at the next start
  (restart, media rebuild, chosen while the camera was off) falls back too. While the baby
  switches, the parent allows a picture gap of up to 12 s (no red "stale" frame, no video
  restart). "Switch camera" on the parent sends `next`, resolved on the baby (quick taps cycle). Physical cameras behind a logical
  multi-camera are not offered separately (would need a physical-stream setup; devices that list
  them as their own camera ids get them). Logic: `rtc/CameraCatalog.kt` (labels, choice,
  fall-back; pure and unit-tested), protocol: [docs/PROTOCOL.md](docs/PROTOCOL.md#camera-switch-camera_select-statuscameras).
- **Setup preview on the baby screen (0.2.4).** While the baby screen is visible it shows exactly
  the picture that is sent (same frames after the landscape rotation, not mirrored), collapsible
  ("Hide preview"; shown by default). It works before any parent is connected: while the preview
  is on screen the camera runs even with no parent or only audio-only parents. Locking the screen
  or leaving the app stops the activity, which releases the renderer, and the camera goes back to
  "on only while a parent wants video". Cheap: a sink on the existing video track, no second
  camera session; if the camera already runs for a parent, the preview appearing or disappearing
  changes nothing (no capturer restart).
- **Zoom on the parent unit (0.2.6).** Pinch the live picture to zoom in (up to 4×), drag
  with one finger to move the zoomed picture, double tap to zoom 2× at that point or back to the
  whole picture; a badge "2.0× ✕" shows the zoom and resets it. Digital only (nothing is sent to
  the baby unit): the `BoostGlDrawer` maps the view onto the visible part of the frame by
  multiplying the frame's texture matrix with a crop matrix, so it works for every frame type and
  costs nothing extra. The zoom stays for the running session (rotation, leaving and reopening
  the app, reconnects) and is reset when a session starts or stops or switches to another baby
  unit. While not zoomed, a one-finger drag on the picture still scrolls the page. The look-back
  replay always shows the whole picture. Logic: `parent/VideoZoom.kt` (pure and unit-tested),
  gestures: `ZoomLayer` in `ui/ParentScreen.kt`. Zoom gestures act only while the live picture is
  visible (not under the audio-only cover or a replay); a one-finger drag pans only past the touch
  slop, so a tap (double tap, the badge) is never eaten by finger jitter. A zoom change shows with
  the next frame (the renderer cannot redraw the last one: holding a decoded texture frame would
  stall the hardware decoder).
- **Fullscreen and landscape on the parent unit (0.2.6).** "⛶ Fullscreen" (top left on the
  picture) shows only the whole picture (fitted), hides the system bars and keeps the alarm banner;
  Back or "✕ Exit fullscreen" ends it, so does the end of the session. In landscape (not
  fullscreen) the picture takes the whole width, which makes it taller than the screen; scrolling
  shows the rest of the picture and the controls below it (a one-finger drag on the unzoomed
  picture scrolls the page; a zoomed picture hands the drag to the page at its edge). In both, a
  status strip above the picture stays in view while something is not fine: the status title and
  the reason in one line (e.g. media volume off). It is hidden while the alarm banner shows.
- **Look-back forward (0.2.6).** Buttons −10 s, −5 s, +5 s, +10 s and Live. Forward works only
  while looking back; landing less than 1 s before live (or past it) goes live. Logic:
  `LookbackTimeline.jump()` (unit-tested).
- **Own volume on the parent unit (0.2.6).** A slider "Volume in this app" (10 … 200 %, stored)
  scales only the baby's sound, on top of the phone's media volume, so the monitor can be quieter
  or louder than other things on the phone: WebRTC's remote `AudioTrack.setVolume(gain)` (set on
  every new remote track) and the same gain on the emergency channel's samples (clipped above
  100 %). Never 0, a warning at 30 % and below; the alarm is not affected. `appVolume` in the
  stats line. Logic: `parent/AppVolume.kt` (unit-tested).
- **Motion alert on the parent unit (0.2.7).** Off by default; switched on per baby unit
  (stored by the unit's name). The parent analyses the **decoded live picture** it already
  receives - nothing is sent to the baby unit, the protocol is unchanged, every baby unit
  version works. Design and algorithm: the same as the iOS version (`motion/`, pure and
  unit-tested: `MotionDetector`, `MotionMonitor`, `MotionArea`, `MotionTone`, `MotionTexts`).
  - Frames: a third sink on the remote video track (`parent/MotionSink.kt`, next to the renderer
    proxy and the look-back recorder). On the decoder thread it only returns at once while the
    alert is off, takes at most one frame per 200 ms with at most one analysis in flight
    (`MotionFrameGate`), copies the luma plane at 160 px long side (`cropAndScale` + `toI420`,
    every intermediate buffer released, the frame itself never retained) and hands it to its own
    background-priority thread. Detection: 80×60 grid, robust noise threshold, global light
    changes (flash, IR switch) ignored, persistence 2–3 frames, chime cooldown 20 s.
  - Never touches the sound supervision: `parent/ParentMotion.kt` ticks the monitor on the main
    thread (1 s timer and state changes); the supervisor, the rtc tick, the watchdog and the
    alarm player are not called; the stats line reads volatile snapshots only.
  - Chime (`MotionTone`: rising bell, 2×) on the **media** stream plus two vibrations 600 ms
    apart, for a new event and as a reminder every 20 s of continuing motion - **not while the
    connection alarm sounds** (banner and log still appear). `silentAlarm` silences chime and
    vibration; logic and logs unchanged.
  - Grace of about 3 s after enabling, a setting change, a new PeerConnection, a camera switch,
    a brightness or light change. "Paused – no picture" after 3 s without analysed frames
    (frozen picture, decoder stalled), "paused – picture switched off" in audio-only mode. A
    pause the parent did not choose that lasts **over a minute** plays the notice tone once and
    shows an orange notice for 15 s. On Android the decoder keeps running in the background, so
    the alert normally keeps watching with the app in the background or the screen off.
  - UI: block below the brightness control (switch, state line, Low / Medium / High, Whole
    picture / Choose area…, hint card with **Night view**, last 20 movements). Area editor
    (full screen, live picture unzoomed): drag a corner to resize, drag inside to move, drag
    outside to draw a new rectangle (8 dp before anything changes, so a tap never replaces it),
    presets Whole / Left / Right / Top / Bottom / Centre, works in portrait and landscape. The
    chosen area is drawn dashed over the live picture through the zoom and over the look-back
    replay. Banner below the alarm banner: "Movement detected 21:43:07 · still moving" with
    **Look back** (replay from 5 s before the event while it is in the buffer) and OK. Night
    view: black screen, one dim status line, window brightness 0.02; a tap, any alarm or warning,
    a new movement, leaving the app or switching the alert off ends it.
- **Concrete error texts** on the parent: port refused ("no baby unit running there"), timeout
  ("wrong address or baby unit off?"), address outside this phone's network ("same Wi-Fi?"),
  no route to host, no Wi-Fi, invalid address, protocol version mismatch ("update both"),
  too many parents, baby starting / stopped, connection lost.
- **Diagnostic log** (both roles, "Diagnostics" button): connection events, supervision level
  changes, alarms, reconnects/restarts, camera and microphone events, baby warnings and a
  status snapshot every minute, with timestamps. Never audio or video content. Stored only in
  the app's private files (`files/diag/diag.log`, rotated at 512 KB); "Share log" sends one
  text file via the system share sheet (FileProvider). Also mirrored to logcat tag
  `BabyphoneDiag`.
- **Restart after a process kill (baby):** `START_STICKY` only below Android 11. From Android 11
  on, a service the system restarts in the background may not use camera and microphone
  ("while-in-use" rule); a sticky restart would stream silence that looks like a working unit,
  so we return `START_NOT_STICKY` there and the parents alarm instead. The user must open the
  app again.
- Parent playback: loudspeaker, media stream. The parent warns when the media volume is off or
  very low (< 20 %) and when the alarm volume is off; the "Raise volume" button changes it
  visibly (system volume UI). Media volume 0 counts as "you cannot hear the baby" (warning at
  once, alarm after 10 s). The app never changes the media volume itself; the only automatic
  volume change is the alarm stream while the loud alarm sounds (see above). Note: if headphones or a
  Bluetooth speaker are connected, Android routes media audio there.

## Build

Requirements: JDK 17, Android SDK with platform 36 and build-tools 36.0.0.
`local.properties` must contain `sdk.dir=...` (not checked in).

```bash
export JAVA_HOME="$USERPROFILE/.jdks/jdk-17.0.20.1+1"   # any JDK 17
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest      # protocol codec, SDP munging, backoff, supervision, helpers
```

minSdk 24 (Android 7), target/compile SDK 36. The 64-bit native WebRTC libraries are
16 KB page aligned (checked with `zipalign -c -P 16 4`); the 32-bit ones are not (irrelevant for
the 16 KB requirement, which only concerns 64-bit devices).

## Test hooks (debug builds only)

The activity accepts intent extras so tests need no taps. **Release builds ignore them.**

| extra | values | meaning |
|---|---|---|
| `--es role` | `baby` / `parent` | start this role (runs the normal permission flow) |
| `--es host` | IP address | parent: connect to this baby unit right away |
| `--ei port` | int, default 47900 | parent: signaling port |
| `--ez synthetic` | `true` | baby: moving test pattern instead of the camera and a **440 Hz tone instead of the microphone** |
| `--ez silentAlarm` | `true` | parent: the alarm state machine, notification and logs run, but **no alarm sound and no vibration**, warning notifications without sound; baby: the "nobody is listening" hint without beeps |
| `--ez blockRtcAudio` | `true` | parent: WebRTC audio is ignored (remote audio track disabled, packets not counted), so the **emergency channel** takes over; the WebRTC rebuild attempts continue |
| `--ez audioOnly` | `true`/`false` | parent: start in audio-only mode (stored like the switch) |
| `--ei simulateMicFail` | seconds | baby: N s after start (once a parent streams) simulate a microphone failure for 30 s (mic muted, `mic=failed` reported, probing, then media rebuild) |
| `--es lookback` | `back` / `back5` / `fwd5` / `fwd` / `live` / `trim` | parent (running): "−10 s", "−5 s", "+5 s", "+10 s", "Live", or behave as if `onTrimMemory(RUNNING_CRITICAL)` came (buffer dropped, recording paused 2 min). No `role` needed; use it while the activity is in front (screen on) - when the activity stops, a replay ends. |
| `--ei brightness` | 0..10 | parent (running): move the brightness slider (as if dragged; persisted). No `role` needed. |
| `--ez darkRoom` | `true` | baby (synthetic only): the test pattern as a dark room (luma ×0.15), so the brightness levels are visible |
| `--es camera` | camera id / `next` | running baby: switch to that camera (as if its chip was tapped); running parent: ask the baby for it (`next` = the camera after the current one). No `role` needed. |
| `--ez brokenCamera` | `true` | baby (synthetic only): offer a third camera ("External", `synthetic-broken`) that never starts, to test the fall-back to the previous camera |
| `--es gravity` | `"x,y,z"` (m/s², device axes) | baby: fixed gravity vector instead of the sensor, e.g. `"9.8,0,0"` = lying in the natural landscape, `"-9.8,0,0"` = the other landscape, `"0,9.8,0"` = upright portrait (keeps the last landscape). The synthetic picture behaves like a back camera with sensor orientation 90. On the emulator `adb emu sensor set acceleration x:y:z` drives the real (fused) sensor as well. |
| `--es scene` | `normal` / `still` / `stillClock` | baby (synthetic only): picture scene for the parent's motion alert, see below. No `role` needed (with `--es role baby` the scene is reset first, then set) |
| `--es motionCmd` | `"move X Y W H [S]"` / `"flash [S]"` / `"freeze"` / `"unfreeze"` / `"scene …"` / `"reset"` / `"status"` | baby (synthetic only): timed scene action, see below. No `role` needed |
| `--ez motion` | `true` / `false` | parent: switch the motion alert on/off for the connected baby unit (stored like the switch). Also with `--es role parent` in the same intent (applied once the baby unit's name is known) |
| `--es motionSens` | `low` / `medium` / `high` | parent: motion alert sensitivity |
| `--es motionArea` | `"x,y,w,h"` (normalized, top-left origin, as displayed) / `full` | parent: motion area, e.g. `"0,0,0.5,1"` = left half |

The synthetic tone works without any microphone (also on emulators started with `-no-audio`):
the WebRTC audio module is told not to open an `AudioRecord` (`setAudioRecordEnabled(false)`,
available in this webrtc-sdk build) and an `AudioBufferCallback` fills and paces the 10 ms
buffers. The test pattern encodes the frame counter as 16 black/white blocks in the top row of
the buffer. In the middle it draws an **up marker** (black arrow on a white square) that points
where "up in the world" would appear in a real back camera's buffer (sensor orientation 90) for
the device's current physical orientation (gravity sensor or the `gravity` hook). Since 0.2.4 the
synthetic unit has two cameras, `synthetic-back` ("Back", sensor 90) and `synthetic-front`
("Front (wide)", sensor 270, front formula), so a switch exercises the front-camera rotation;
the synthetic choice is stored separately from the real one. So the parent
screen shows the arrow pointing **up** in both landscapes if the baby unit picks the frame
rotation correctly (held upright in portrait it points sideways: the accepted 90° case). This
proves the rotation choice and the whole frame path to the parent's screen; it cannot prove that a
real camera's buffer really lies as its reported sensor orientation says (that needs a real phone).

**Motion alert scenes** (synthetic only; `rtc/SyntheticScene.kt`, same commands as the iOS fake
baby, MOTION.md §5). The scene is process-wide, so it survives camera switches and capture
restarts; `reset` or a new `--es role baby` start returns to `normal`.

- `scene normal` - the test pattern above (scrolling gradient, bouncing square, up marker, frame counter).
- `scene still` - only a static dim gradient (luma 30..110), constant tint; no scrolling, no
  bouncing square, no up marker, no frame counter (all of them would be motion).
- `scene stillClock` - still plus a ticking clock `HH:MM:SS.D` on a black box in the **top-left
  corner of the picture as the parent displays it** (at 640×480: about x 0..0.38, y 0..0.09), so
  a test can check that an area excluding it stays quiet while the whole picture alerts.
- `move X Y W H [S]` - a bright square (luma 235) of side 0.5 × min(W·width, H·height) pixels
  bounces back and forth inside the normalized rect (top-left origin) for S seconds (default 4,
  1..30), then disappears. A new `move` replaces a running one. Works in every scene, but use
  `still`/`stillClock` for clean tests.
- `flash [S]` - every luma value of the final picture ×1.8 (clamped) for S seconds (default 2,
  0.2..30): two global light jumps, nothing moves.
- `freeze` / `unfreeze` - stop / resume delivering frames; the video track stays and the tone
  continues (the parent's stale-picture handling reacts as with a stuck camera).
- `reset` - `normal`, no move, no flash, not frozen; `status` - only logs the state.

Coordinates: X Y W H refer to the picture **as the parent displays it**, i.e. after the frame
rotation the baby unit sets (`frameRotation` in the baby stats). The synthetic buffer is 640×480
landscape and the baby unit only chooses 0 or 180: on an upright emulator `frameRotation=0`
(buffer = display), with `--es gravity "-9.8,0,0"` `frameRotation=180` and the capturer draws
the square at buffer (1−X−W, 1−Y−H) so the parent still sees it at (X, Y). The capturer reads the
last frame rotation for every frame (90/270 would be mapped too). The clock follows the same
mapping and is drawn readable for the parent.

Each command logs one line with the result on tag `BabyphoneStats` and in the diagnostics log
(category `SCENE`), e.g. `synthScene cmd="move 0.4 0.4 0.2 0.2 4" result="ok move x=0.4 y=0.4 w=0.2 h=0.2 for 4.0 s" babyRunning=true scene=still moving=1 flash=0 frozen=0`;
invalid input gives `result="error: ..."`. The baby stats line carries `scene=… moving=0|1
flash=0|1 frozen=0|1` while synthetic.

```bash
PKG=de.mohrin.babyphone; B="-s emulator-5554"
"$ADB" $B shell am start -n $PKG/.MainActivity --es role baby --ez synthetic true --es scene still
"$ADB" $B shell am start -n $PKG/.MainActivity --es scene stillClock
"$ADB" $B shell am start -n $PKG/.MainActivity --es motionCmd "'move 0.4 0.4 0.2 0.2 4'"
"$ADB" $B shell am start -n $PKG/.MainActivity --es motionCmd "'move 0.6 0.1 0.35 0.3 10'"   # right half, top
"$ADB" $B shell am start -n $PKG/.MainActivity --es motionCmd "'flash 2'"
"$ADB" $B shell am start -n $PKG/.MainActivity --es motionCmd freeze
"$ADB" $B shell am start -n $PKG/.MainActivity --es motionCmd unfreeze
"$ADB" $B shell am start -n $PKG/.MainActivity --es motionCmd reset
```

Commands with spaces need the inner single quotes (`adb shell` passes the line through the
device shell). The extras are re-delivered to the running activity (`singleTop`, `onNewIntent`)
and brought to the front; they do nothing in release builds.

### Stats log

Once per second each side logs one line with tag `BabyphoneStats` (all builds), e.g.

```
role=parent state=CONNECTED level=OK alarm=OFF cause=NONE silenceMs=412 audioAgeMs=412 ice=CONNECTED signaling=true pingAgeMs=412 rttMs=3 audioPacketsRecv=1234 audioLevel=0.21 framesDecoded=456 frameAgeMs=66 videoStale=false fps=15.0 frameSize=640x480 bitrateKbps=310 videoCodec=VP8 audioCodec=opus candidate=host host=10.0.2.17:47900 attempts=0 net=wifi mediaVol=10/15 alarmVol=6/7 silentAlarm=false renderer=true rtcSilenceMs=412 fallback=OFF fallbackRequested=false fallbackPkts=0 fallbackLost=0 fallbackPlaying=false rtcRestarts=0 audioOnly=false blockRtcAudio=false errorKind=- babyCaps=audio_fallback,restart,status,video_control babyBattery=100 babyCharging=true babyTempC=25.0 babyMic=OK babyCamera=OK babyParents=1 babyWarnings=-
role=baby state=STREAMING parents=1 streaming=1 framesCaptured=900 captureAgeMs=60 framesEncoded=880 framesSent=880 audioPacketsSent=3000 audioLevel=0.21 bitrateKbps=330 videoCodec=VP8 audioCodec=opus maxPingAgeMs=800 source=synthetic audioSource=tone440 audioFailed=false mic=OK mediaRebuilds=0 camera=OK cameraRestarts=0 videoParents=1 fallbackParents=0 fallbackFramesSent=0 pcRestarts=0 battery=100 charging=true tempC=25.0 nobodyForMs=-1 nobodyAlert=false beep=true nsd=registered
```

`-1` means "unknown / not yet available". Parent: `state` is derived from `level`
(`OK`→`CONNECTED`, `STARTING`→`CONNECTING`, otherwise `RECONNECTING`); `level` is
`STARTING|OK|WARNING|RECOVERING|ALARM`, `alarm` is `OFF|ON|MUTED`, `cause` is
`NONE|NO_NETWORK|BABY_UNREACHABLE|NEVER_CONNECTED|HEARTBEAT_LATE|MEDIA_PATH|NO_AUDIO|EMERGENCY_AUDIO|MIC_FAILED|PLAYBACK_FAILED|VOLUME_OFF|SILENT_SIGNAL|UNSTABLE`.
`silenceMs` = time since audio last arrived (since start if never), `audioAgeMs` = the same but
`-1` if never, `signaling` = TCP up and baby hello received, `attempts` = failed connection
attempts since the last successful hello (0 while connected), `net` = transport of the default
network (`wifi`, `ethernet`, `cellular`, `none`, …), `mediaVol`/`alarmVol` = index/max.
Level and alarm transitions are additionally logged once each with tag `BabyphoneAlarm`
(`level OK -> WARNING cause=NO_AUDIO silenceMs=3000`, `alarm OFF -> ON …`, forced reconnects).
Phase 2 parent fields: `rtcSilenceMs` = time since WebRTC audio (alone) last arrived;
`fallback=ON` while sound arrives only over the emergency channel (cause `EMERGENCY_AUDIO`,
level `WARNING`), `fallbackRequested` = the parent asked the baby for it, `fallbackPkts` /
`fallbackLost` = emergency frames received / missing by sequence number, `fallbackPlaying` =
the emergency `AudioTrack` runs, `rtcRestarts` = `restart` requests sent; `errorKind` =
classified last connection problem (`REFUSED`, `TIMEOUT`, `OTHER_NETWORK`, `HOST_UNREACHABLE`,
`NO_NETWORK`, `INVALID_ADDRESS`, `PROTOCOL_MISMATCH`, `TOO_MANY_PARENTS`, `BABY_NOT_READY`,
`BABY_STOPPED`, `CONNECTION_LOST`, `OTHER`, `-`); `baby*` = the latest baby status (`-`/`-1`
before the first one), `babyWarnings` = `LOW_BATTERY`, `HOT`, `CAMERA_FAILED`. Cause
`MIC_FAILED` = the baby reported `mic=failed` (alarm at once). Review-fix parent fields:
`playoutFailed` (this phone's WebRTC playout reported an error; packets then do not count),
`mediaMuted` (media volume 0 / muted), `zeroSignalMs` (received level exactly 0 this long),
`recentOutages` (dropouts within 60 s), `alarmSound` (alarm tone really plays, `-` while no
alarm), `fallbackPlayedAgeMs` / `fallbackArrivedAgeMs` (emergency frame last written to the
speaker / last received), `fallbackPlayFailures`, `restored` (started after a process kill).
Phase 2 baby fields: `mic=OK|FAILED`, `mediaRebuilds` = media stack rebuilds (mic recovery),
`camera=OK|FAILED|OFF|UNKNOWN` (OFF = no parent wants video), `videoParents`, `fallbackParents`
(connections subscribed to the emergency audio), `fallbackFramesSent`, `pcRestarts` (new
PeerConnections on existing connections), `battery`/`charging`/`tempC`, `nobodyForMs` /
`nobodyAlert` ("nobody is listening"), `beep` (hint beep enabled and not silenced).
Review-fix baby fields: `recording` (WebRTC records), `samplesAgeMs` / `nonZeroAgeMs` (last
recorded buffer / last buffer with a non-zero sample), `micWatch=NONE|STALLED|SILENT`,
`micSilenced` (Android 10+ reports our recording silenced), `ownRecorder` (own AudioRecord
feeds the emergency channel because WebRTC does not record), `ownFallbackFrames`.
0.2.1 baby fields: `frameRotation` (rotation we give the frames: 0/180 for a landscape camera
buffer), `cameraRotation` (what WebRTC's capturer had set from the display), `sentSize` /
`sentLandscape` (rotated size of the frames handed to WebRTC; must always be landscape),
`deviceRotation` (chosen landscape, 90 or 270 on phones), `cameraSensor` / `cameraFacing`,
`gravity` (x,y,z), `gravitySensor=gravity|accel|override|none`, `gravityAgeMs` (-1 = no reading since
the camera started; the last vector is dropped when the camera stops), `orientationFresh` (false = no
landscape reading since this capture start yet: the kept choice is used and the first reading is
taken at once, without the 1 s hold), `synthUp` (synthetic source only: direction of the up
marker in the buffer, clockwise 0/90/180/270; -1 = camera), `encodedSize`
(outbound frame size from getStats), `micProbeMaxMs` (5000), `batteryStatusSends` (statuses
triggered by battery broadcasts). 0.2.1 parent field: `stoppedByBaby` (false while running); when
the baby is stopped by the user the parent logs one final line
`role=parent state=DISCONNECTED level=STOPPED alarm=OFF cause=NONE stoppedByBaby=true reason=stopped_by_user …`
and a `BabyphoneAlarm` / `BabyphoneDiag` line, then stops (no further lines, no reconnect).
0.2.2 parent fields (look-back): `lookback=ON|AUDIO_ONLY|LOW_MEMORY|OFF`, `lookbackBufferedMs`
(how far back the buffer reaches, max 60000), `lookbackFrames`, `lookbackBytes`, `lookbackPosMs`
(how far behind live the shown picture is; **0 = live**), `lookbackGap` (replay position has no
picture), `lookbackFrameId` (id of the buffered frame a replay shows now, growing ~10/s while it
plays forward; -1 live or in a gap), `lookbackEncoded` / `lookbackDropped` (frames stored / skipped because the encoder was
busy), `lookbackFailures`, `lookbackEncodeMs` (smoothed JPEG time per frame on the encoder thread),
`lookbackCopyMs` (smoothed time of the synchronous frame copy on the decoder/render thread; the
decoder's frame is never retained beyond that copy),
`lookbackCapBytes`, `lookbackAutoLive` (replays that returned to live by themselves). Look-back
actions are logged with `BabyphoneDiag` category `LOOKBK`.
0.2.3 brightness fields. Parent: `brightness` (slider 0–10), `displayGain` (digital gain of this
display), `cameraLevel` (= min(slider, 6), sent to the baby), `cameraControl` (the baby's camera
follows the slider), `babyBrightness` / `babyExposureComp` / `babyLowLight` / `babyFpsRange` /
`babyNight` / `babyCameraControl` / `babyLightApplied` / `babyLightSeq` (what the baby's
`status.light` says is in effect; `-` / -1 before the first one), `videoStaleMs` (current
stale-picture threshold), `brightnessAdopted` (changes of another parent unit taken over),
`brightnessUnsynced` (own change not yet confirmed by a baby), `lightSync` (decision after the
last hello: `IN_SYNC` / `SEND_OWN` / `ADOPT`, `-` none), `rxLuma` (mean luma 0–255 of the received picture before the
display gain, from the look-back copy; -1 none / audio-only). Baby: `capturer=synthetic|camera2-own|webrtc-camera2|webrtc-camera1|none`,
`brightness` (shared camera level), `exposureComp` (EV in effect) / `compSteps`, `fpsRange`
(AE target range in effect), `lowLight`, `night`, `evMax`, `cameraControl`, `captureSize` (own
capturer), `synthLuma` (synthetic: mean luma of the produced picture), `lightApplied` (the
camera runs with the shared level), `ownFallback` / `ownFailures` / `ownRetries` (fallback to
WebRTC's capturer, counted failures, retries of the own capturer), `lightChanges`,
`lightRequests` (`camera` requests since the start = `light.seq`), `darkRoom`.
Brightness changes are logged with `BabyphoneDiag` category `LIGHT` (parent) / `CAMERA` (baby).
0.2.4 camera fields. Baby: `cameraId`, `cameraLabel` (English, spaces as `_`), `cameras`
(`id:label|…`), `cameraFov` (`id:degrees|…`, diagonal), `cameraSwitches` (successful),
`cameraSwitchFailures` (fell back), `cameraSwitching`, `cameraFailed` / `cameraFailReason`
(`open_failed` / `missing`), `cameraRequests` (UI, parents, debug), `preview=on|off`,
`previewFrames` (frames that reached the preview sink), `cameraWanted` (camera supposed to run:
a parent wants video or the preview is visible). Parent: `cameraSwitchCap`, `babyCameraId`,
`babyCameraLabel`, `babyCameras`, `babyCameraSwitches`, `babyCameraSwitching`,
`babyCameraFailed`, `cameraRequestsSent`. Switches, fall-backs and preview on/off are logged
with `BabyphoneDiag` category `CAMERA` on both sides.
0.2.7 motion alert (parent): `motion=off|grace|active|paused`, `motionReason=-|noPicture|audioOnly|background|notConnected`,
`moving=0|1`, `motionEvents` (listed events, max 20), `motionArea=full|x,y,w,h`,
`motionSens=low|medium|high`, `motionAnalysed` (frames analysed since the start, ~5/s while
on), `motionBusyDrops` (frames dropped because an analysis was still running),
`motionFailures`, `motionCopyMs` / `motionAnalyseMs` (smoothed time of the copy on the decoder
thread / of the analysis), `motionForeground` (the activity is started). Events are logged on
the same tag as separate lines, and with `BabyphoneDiag` category `MOTION`:
`motion settings enabled=1 sens=medium area=full source=load|user|debug`,
`motion detected id=3 time=21:43:07 cells=37 need=8 chime=1|0|silent area=… sens=…`
(`chime=0`: within the cooldown or the connection alarm is on), `motion repeat id=3 chime=…`,
`motion end id=3 durationMs=6400 peakCells=…`, `motion paused reason=noPicture`,
`motion resumed phase=grace`, `motion global` (light change ignored, at most every 5 s),
`motion pausedNotice reason=noPicture|background|notConnected sound=1|0|silent`
(0 = connection alarm on), `motion backgroundNotice pausedMs=…`.
Diagnostic events go to logcat tag `BabyphoneDiag` (`adb logcat -s BabyphoneDiag:I`).
`pingAgeMs` = time since the last heartbeat answer (or since the connection started, if none yet). `frameAgeMs` = time since the last decoded
video frame reached the parent. `bitrateKbps` = all RTP bytes (audio + video) per second, computed
from the timestamps of two consecutive getStats reports of the same PeerConnection (baby: summed
over parents). Baby `state` is `STARTING`, `LISTENING`, `STREAMING` or `MEDIA_FAILED` (WebRTC/media
setup failed and is being retried; after 3 failures the service stops and shows the error).
`audioFailed=true` (= `mic=FAILED`) means the microphone reported an error; since phase 2 the
sessions stay up and the mic is probed until it works again (see above).

## Two-emulator test

Two emulator instances share one virtual Wi-Fi (emulator ≥ 36.5) and reach each other directly.
They can be two AVDs, or **two instances of the same AVD started with `-read-only`** (nothing
is written to the AVD; apps installed for the test are gone when the instances end - use this
for an AVD whose installed apps must be kept). `-memory 3072` keeps two instances small.
**Always pass `-s emulator-55xx`** — a real phone may be attached, too.

```bash
SDK="$LOCALAPPDATA/Android/Sdk"; ADB="$SDK/platform-tools/adb.exe"; EMU="$SDK/emulator/emulator.exe"
PKG=de.mohrin.babyphone

# 1. Start both emulators muted and headless
AVD_BABY=bm_a; AVD_PARENT=bm_b        # or the same AVD twice with -read-only (see above)
"$EMU" -avd $AVD_BABY -port 5554 -no-window -no-audio -no-boot-anim -no-snapshot -gpu swangle &
"$EMU" -avd $AVD_PARENT -port 5556 -no-window -no-audio -no-boot-anim -no-snapshot -gpu swangle &
# same AVD twice: add -read-only -memory 3072 to both lines
for S in emulator-5554 emulator-5556; do
  "$ADB" -s $S wait-for-device
  until [ "$("$ADB" -s $S shell getprop sys.boot_completed | tr -d '\r')" = 1 ]; do sleep 3; done
done

# 2. Install and grant permissions (avoids the permission dialogs)
for S in emulator-5554 emulator-5556; do
  "$ADB" -s $S install -r app/build/outputs/apk/debug/app-debug.apk
  "$ADB" -s $S shell pm grant $PKG android.permission.POST_NOTIFICATIONS
done
"$ADB" -s emulator-5554 shell pm grant $PKG android.permission.CAMERA
"$ADB" -s emulator-5554 shell pm grant $PKG android.permission.RECORD_AUDIO

# 3. Baby unit with synthetic picture + tone; wait until wlan0 has an address (~20-30 s after boot)
"$ADB" -s emulator-5554 shell am start -n $PKG/.MainActivity --es role baby --ez synthetic true
BABY_IP=$("$ADB" -s emulator-5554 shell ip -4 addr show wlan0 | grep -o 'inet [0-9.]*' | cut -d' ' -f2)
echo "baby unit: $BABY_IP"

# 4. Parent unit connects to it
"$ADB" -s emulator-5556 shell am start -n $PKG/.MainActivity --es role parent --es host "$BABY_IP"

# 5. Watch both sides
"$ADB" -s emulator-5556 logcat -s BabyphoneStats:I
"$ADB" -s emulator-5554 logcat -s BabyphoneStats:I

# Stop: notification action, the Stop button, or
"$ADB" -s emulator-5554 shell am force-stop $PKG
"$ADB" -s emulator-5554 emu kill; "$ADB" -s emulator-5556 emu kill
```

Add `--ez silentAlarm true` to the parent start command when the alarm must not make noise.

Phase 2 fault tests (expected values):

```bash
# Emergency channel: parent ignores WebRTC audio
"$ADB" -s emulator-5556 shell am start -n $PKG/.MainActivity --es role parent --es host "$BABY_IP" --ez silentAlarm true --ez blockRtcAudio true
#   parent: after ~3 s fallbackRequested=true, fallback=ON fallbackPkts +10/s level=WARNING cause=EMERGENCY_AUDIO alarm=OFF,
#           rtcRestarts grows (5, 10, 20, 30 s apart); baby: fallbackParents=1 fallbackFramesSent +10/s pcRestarts grows
# Microphone failure on the baby (synthetic): 20 s after start, for 30 s
"$ADB" -s emulator-5554 shell am start -n $PKG/.MainActivity --es role baby --ez synthetic true --ez silentAlarm true --ei simulateMicFail 20
#   baby: mic=FAILED, sessions stay (parents=1), then mediaRebuilds=1 mic=OK; parent: babyMic=FAILED level=ALARM cause=MIC_FAILED,
#         afterwards babyMic=OK and alarm=OFF 2 s after audio flows
# Audio only
"$ADB" -s emulator-5556 shell am start -n $PKG/.MainActivity --es role parent --es host "$BABY_IP" --ez audioOnly true
#   baby: videoParents=0 camera=OFF framesCaptured stops; parent: framesDecoded stops, level stays OK, no video restarts
# Wrong address / no baby unit
"$ADB" -s emulator-5556 shell am start -n $PKG/.MainActivity --es role parent --es host 10.0.2.99 --ez silentAlarm true   # errorKind=TIMEOUT or HOST_UNREACHABLE
"$ADB" -s emulator-5556 shell am start -n $PKG/.MainActivity --es role parent --es host 192.168.77.5 --ez silentAlarm true # errorKind=OTHER_NETWORK
# Battery warning on the baby emulator
"$ADB" -s emulator-5554 shell dumpsys battery unplug; "$ADB" -s emulator-5554 shell dumpsys battery set level 12
#   parent: babyBattery=12 babyCharging=false babyWarnings=LOW_BATTERY (+ one warning notification); `dumpsys battery reset` afterwards
# Nobody listening: stop the parent; baby shows nobodyAlert=true after the configured time (default 2 min)
# 0.2.1: picture orientation (baby stats)
"$ADB" -s emulator-5554 shell am start -n $PKG/.MainActivity --es role baby --ez synthetic true --es gravity "-9.8,0,0"
#   baby: frameRotation=180 deviceRotation=270 sentSize=640x480 sentLandscape=true; without the hook (emulator upright):
#   frameRotation=0 deviceRotation=90; `adb emu sensor set acceleration 9.8:0:0` / `-9.8:0:0` switches after ~1 s (also screen off)
# 0.2.1: Stop on the baby unit (tap Stop on the baby screen or in its notification, then confirm "Stop monitoring";
#         "Keep monitoring" / back = nothing happens, the parent stays CONNECTED)
#   parent: BabyphoneAlarm "baby unit stopped by the user ...", last stats line stoppedByBaby=true alarm=OFF,
#           service gone, notification id 6 (channel warning, heads-up), "Baby unit was stopped" card, no reconnect
#   `am force-stop` on the baby instead: parent alarms as before (level=ALARM cause=BABY_UNREACHABLE, stoppedByBaby=false)
# 0.2.1: battery change reaches the parent within ~1 s (babyBattery=42; baby diag "battery changed")
"$ADB" -s emulator-5554 shell dumpsys battery set level 42
# 0.2.2: look-back on the parent (after >= 60 s of picture: lookbackBufferedMs=60000 lookbackFrames~600)
"$ADB" -s emulator-5556 shell am start -n $PKG/.MainActivity --es lookback back   # lookbackPosMs=10000
"$ADB" -s emulator-5556 shell am start -n $PKG/.MainActivity --es lookback back   # lookbackPosMs=20000, purple "−20 s · not live"
#   after 20 s by itself: lookbackPosMs=0, lookbackAutoLive+1 (diag "replay reached the live edge"); or `--es lookback live`
#   `svc wifi disable` on the baby while buffering, then look back into it: lookbackGap=true, "No picture in this stretch",
#   alarm banner + "LIVE: ALARM ..." strip above the replay; `input keyevent KEYCODE_SLEEP`: lookbackEncoded keeps growing
#   ~10/s and a running replay ends (lookbackPosMs=0); audio-only switch: lookback=AUDIO_ONLY, nothing new is stored
# 0.2.3: brightness (baby synthetic as a dark room)
"$ADB" -s emulator-5554 shell am start -n $PKG/.MainActivity --es role baby --ez synthetic true --ez darkRoom true
"$ADB" -s emulator-5556 shell am start -n $PKG/.MainActivity --ei brightness 5
#   measured: level 0: synthLuma~20 rxLuma~45 fps~14; 2: exposureComp=1.00 synthLuma~40; 4: exposureComp=2.00 synthLuma~79 rxLuma~89;
#   5: fpsRange=5-30 lowLight=true synthLuma~174 parent fps~5 babyLowLight=true videoStaleMs=2200; 6: fpsRange=3-30 night=true
#   videoStaleMs=3000 fps~3; 8/10: babyBrightness stays 6, displayGain=2.00/3.00; level=OK, no stale picture, pcRestarts and
#   cameraRestarts unchanged throughout. After a reconnect: lightSync=IN_SYNC (same level), after a baby restart SEND_OWN
#   (lightRequests 0), after another parent's change while away ADOPT.
"$ADB" -s emulator-5556 shell am start -n $PKG/.MainActivity --es lookback trim   # lookback=LOW_MEMORY lookbackFrames=0 for 2 min
# 0.2.4: setup preview + camera switch (wake the baby first: input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard)
"$ADB" -s emulator-5554 shell am start -n $PKG/.MainActivity --es role baby --ez synthetic true --ez silentAlarm true --ez brokenCamera true
#   no parent yet: preview=on cameraWanted=true camera=OK framesCaptured/previewFrames growing
"$ADB" -s emulator-5556 shell am start -n $PKG/.MainActivity --es camera next     # parent asks for the next camera
#   baby: cameraId=synthetic-front cameraLabel=Front_(wide) cameraSensor=270 cameraFacing=front frameRotation=0
#   cameraSwitches=1; pcRestarts, mediaRebuilds, cameraRestarts unchanged, audioPacketsSent keeps growing;
#   parent: babyCameraLabel=Front_(wide) level=OK rtcRestarts=0; brightness re-applied (lightApplied=true)
"$ADB" -s emulator-5554 shell am start -n $PKG/.MainActivity --es camera synthetic-broken
#   baby: cameraSwitchFailures=1 cameraFailed=synthetic-broken cameraFailReason=open_failed, back on synthetic-front,
#   camera=OK; parent: babyWarnings=- and "External could not be opened – Front (wide) is used again"
#   input keyevent KEYCODE_SLEEP on the baby: preview=off, camera stays on for the parent (no restart);
#   parent force-stopped: camera=OFF cameraWanted=false; wake the baby: preview=on camera=OK again.
#   Restart the baby: the stored camera is used; a stored id that no longer exists: cameraFailReason=missing.
#   Without `synthetic` the emulator's own cameras are used (measured: 1:Front 78 deg, 10:Back_(wide) 116 deg,
#   capturer=camera2-own, evMax 3.00 -> 4.00 after the switch).
# 0.2.7: motion alert (report: docs/TEST-MOTION.md)
"$ADB" -s emulator-5554 shell am start -n $PKG/.MainActivity --es role baby --ez synthetic true --es scene still
"$ADB" -s emulator-5556 shell am start -n $PKG/.MainActivity --es role parent --es host "$BABY_IP" --ez silentAlarm true   --ez motion true --es motionSens medium --es motionArea full
#   parent: "motion settings enabled=1 ... source=load", motion=grace, ~3 s later motion=active, motionAnalysed +5/s
"$ADB" -s emulator-5554 shell am start -n $PKG/.MainActivity --es motionCmd "'move 0.3 0.3 0.3 0.3 3'"
#   parent within 1 s: "motion detected id=1 ... chime=silent", moving=1, motionEvents=1, banner; "motion end" 5 s after
"$ADB" -s emulator-5556 shell am start -n $PKG/.MainActivity --es motionArea "0,0,0.5,1"     # left half
"$ADB" -s emulator-5554 shell am start -n $PKG/.MainActivity --es motionCmd "'move 0.6 0.2 0.35 0.6 6'"
#   right half: no event; flash 2: "motion global", short grace, no event
#   freeze: "motion paused reason=noPicture" after 3 s, level=OK alarm=OFF; after 60 s
#   "motion pausedNotice reason=noPicture sound=silent"; unfreeze: "motion resumed phase=grace", then active
```
What to expect on the parent: `state=CONNECTED level=OK alarm=OFF`, `audioPacketsRecv` growing by ~50/s,
`audioLevel` clearly above 0 (tone), `framesDecoded` growing ~15/s, `frameAgeMs` < 200.
Useful fault tests: `svc wifi disable` / `enable` on either emulator (parent: `level=WARNING`
after 3 s, `RECOVERING` after 5 s, `ALARM alarm=ON` after 10 s; after Wi-Fi returns back to
`level=OK alarm=OFF` 2 s after audio flows again), `am force-stop` on the baby (same sequence,
parent keeps retrying with 0.5–5 s backoff). `logcat -s BabyphoneAlarm:*` shows the transitions.

NSD discovery can also be tested between the emulators: start the parent without `host` and
check the list on screen (`uiautomator dump`).

## Source layout

```
app/src/main/java/de/mohrin/babyphone/
  MainActivity.kt          role choice, permission flow, debug intent extras
  protocol/Protocol.kt     signaling messages + codec + line framing (the protocol in one file)
  signaling/               TCP connection (heartbeat, timeouts) and the baby's server
  baby/                    BabyService (FGS), BabyMedia (factory/tracks), ParentSession (one PC per parent)
  parent/ParentService.kt  FGS: reconnect loop, PeerConnection, audio output, stats, supervision glue
  parent/Supervisor.kt     pure supervision state machine (levels, alarm latch, actions)
  parent/AlarmPlayer.kt    looping USAGE_ALARM tone (AlarmTone.kt, synthesised) + vibration
  parent/BabyHealth.kt     baby status -> warnings (low battery, hot, camera) with hysteresis
  parent/FallbackPlayer.kt emergency-channel playback (AudioTrack, media usage)
  parent/StopNotice.kt     strict "baby stopped by the user" decision + notice tone (pure parts unit-tested)
  rtc/LandscapeRotation.kt always-landscape frame rotation + hysteresis (pure); rtc/GravityTracker.kt sensor
  rtc/CameraCatalog.kt     camera list, labels ("Front (wide)"), choice + fall-back (pure); Camera2 enumeration
  ui/CameraUi.kt           camera chips / switch button, setup preview renderer
  lookback/LookbackLogic.kt look-back ring buffer, replay cursor/seek, gaps, memory policy, I420->NV21 (pure)
  lookback/LookbackRecorder.kt look-back VideoSink + JPEG encoder thread; ui/LookbackUi.kt its controls/overlay
  motion/                  motion alert core (pure): detector, monitor, area + editor drags, frame gate, tone, texts, settings
  parent/MotionSink.kt     motion VideoSink (throttle, luma copy, analysis thread); parent/ParentMotion.kt glue; MotionChime.kt
  ui/MotionUi.kt           motion block, area editor, area outline, motion banner, night view
  baby/FallbackAudioTap.kt emergency-channel sender (WebRTC SamplesReadyCallback -> mu-law frames)
  baby/BabyLogic.kt        status send policy, battery change gate, "nobody listening" watch, mic health (pure)
  baby/BabyDevice.kt       battery reader, mic probe, hint beep
  fallback/FallbackCodec.kt mu-law, downsampler, frame encoder, sequence (pure)
  net/ConnectError.kt      concrete connection error classification (pure)
  diag/DiagLog.kt          diagnostic ring buffer + file + share intent
  rtc/                     WebRTC thread, SDP munging, capture controller + watchdog, synthetic sources, stats
  net/                     NSD advertise/browse, IP addresses, wake/Wi-Fi locks
  ui/                      Compose screens
```

Threading: every WebRTC object of a service is created, used and disposed on that service's
single `RtcExecutor` thread; WebRTC callbacks are re-posted to it. Socket I/O has its own reader,
writer and connect threads. The main thread only handles lifecycle and UI (the
`SurfaceViewRenderer` is a view and lives there; frames reach it through a thread-safe proxy sink).

## Known limitations

- No pairing / authentication (phase 3). The baby screen says so.
- After a process kill or reboot the baby unit does not restart by itself on Android 11+
  (camera/microphone "while-in-use" rule, see above); the user must open the app again. The
  parents alarm meanwhile.
- WebRTC records only while a PeerConnection sends audio. When none does, the baby records the
  emergency audio with its own `AudioRecord` (gap ≈ 0.5–1.5 s) - but only on Android 10+ (or
  with the synthetic tone): older Android versions do not allow two recordings at once, so an
  own recorder could make WebRTC's next start fail. There, the emergency channel can stop
  while no PeerConnection sends; the baby then offers a new PeerConnection itself 2 s after a
  media failure, and the parent alarms after 10 s as usual. If the microphone itself fails,
  neither path has sound (the parent alarms with "microphone not working").
- Digital-silence detection assumes a real microphone never delivers exact zeros for seconds
  (true for the devices tested so far; needs checking on more phones). Not active with the
  synthetic tone.
- The parent's watchdog alarm (AlarmManager) is inexact; in Doze it may fire only every
  ~10 minutes, and from Android 12 on it may only notify, not restart (background start
  limits). `START_STICKY` restarts usually come within seconds.
- The emergency channel is 8 kHz µ-law: telephone quality, enough to hear crying.
- On Android 14+ the Wi-Fi low-latency lock only works with the screen on; with the screen off
  the continuous stream keeps the radio busy, but real-device night tests are still needed.
- If `VOICE_RECOGNITION` fails on a device, the baby rebuilds its media stack with `MIC`; parents
  connected at that moment are dropped once and reconnect automatically.
- Picture orientation (0.2.1) was verified on the emulator (synthetic picture, emulated gravity,
  screen off) but not yet on real phones: the camera's sensor orientation, front cameras and the
  sensor behaviour of a locked Pixel 3 still need a real-device check. A phone standing upright
  sends a landscape picture rotated by 90 degrees (by design).
- A parent unit with an older app version (without `stop_notice`) alarms when the baby unit is
  stopped, as before.
- Motion alert (0.2.7) was checked on two emulators with the synthetic picture only (software
  VP8 decoding, frames keep arriving in the background there). On real phones the hardware
  decoder, the chime's loudness on the media stream and the behaviour with the screen off still
  need checking; the iOS parent pauses in the background with H.264, Android is expected to keep
  watching. A small object (the synthetic `move` with a 0.2 × 0.2 rect, ~6 × 6 grid cells) is
  right at the threshold of the whole picture at medium (1 % = 48 of 80 × 60 cells).
- Camera switch and setup preview (0.2.4) were checked on the emulator only (synthetic cameras
  and the emulator's two Camera2 cameras). On the Pixel 3 it still needs checking which camera
  ids Android exposes (the front camera may be one logical camera with two lenses, of which
  only its default lens is used) and whether the labels match the real lenses; the front-camera
  rotation in both landscapes needs a real-device look as well.
- Look-back (0.2.2) was checked on the emulator only (its VP8 decoder delivers texture frames,

  so the `toI420()` read-back path was exercised). On real phones with an H.264 hardware decoder
  the read-back also runs on the decoder's texture thread (a few ms per stored frame at 10 fps);
  CPU, memory per frame (real camera pictures) and audio behaviour still need a real-device
  check. The replay shows the picture only; the sound of that time is not replayed (by design).

## License

Babycam Local is free software, licensed under the [GNU General Public License v3.0](LICENSE) (GPL-3.0-only).
