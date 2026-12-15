# Test report: motion alert (0.2.7) – two emulators

Date: 09.12.2026, 19:35–19:47. Host: Windows 11, emulator 37.2.13. Two instances of one
API 36 x86_64 AVD started with `-read-only -memory 3072 -no-window -no-audio -no-boot-anim
-no-snapshot -gpu swangle` (so **muted**, and nothing was written to the AVD): baby
`emulator-5554` (Wi-Fi 10.0.2.16), parent `emulator-5556` (10.0.2.17). Baby with
`--ez synthetic true --es scene still`, parent with `--ez silentAlarm true --ez motion true`
(one extra run without `silentAlarm` for the chime path). Evaluated: the parent's
`BabyphoneStats` lines (1/s) and its `motion …` event lines.

Unit tests: `./gradlew assembleDebug testDebugUnitTest` – 333 tests, 0 failures (new:
`MotionAppSideTest` – frame gate, area editor drags, debug hooks; `VideoZoomTest` – overlay
mapping through the zoom; `LookbackLogicTest` – seek).

## Results

| # | Scenario | Expected | Result | Measured |
|---|---|---|---|---|
| 1 | Enable (debug hook with `role parent`) | settings loaded once the unit is known, grace -> active | ✅ | `motion settings enabled=1 sens=medium area=full source=load`; `motion=grace` 1 s after the picture, `motion=active` 3 s later. `motionAnalysed` +4–5/s, `motionBusyDrops=0`. Copy on the decoder thread 28–54 ms during the first seconds (cold JIT, emulator), then ~10 ms; analysis 60 ms -> 5 ms. |
| 2 | `move 0.3 0.3 0.3 0.3 3`, whole picture | event within ~3 s, banner | ✅ | `motion detected id=1 … cells=90 need=48 chime=silent` < 1 s after the command, `moving=1`, `motionEvents=1`, banner; `motion end id=… durationMs=2741` 5 s after the last motion. |
| 3 | Area = left half, move in the right half (6 s) | no event | ✅ | `motionArea=0.00,0.00,0.50,1.00`, 15 lines `motionEvents` unchanged. |
| 4 | Same area, move in the left half (10 s) | event, "still moving" | ✅ | `motion detected id=2 … cells=156 need=24`, `moving=1` for 14 s; screenshot `parent-banner-area.png` (dashed outline + "· still moving"). |
| 5 | Preset "Right half" (editor in landscape), move left / right | no event / event | ✅ | left: no event in 8 s; right: `motion detected id=3 … cells=223 need=24`. |
| 6 | `flash 2`, twice | no event | ✅ | `motion global` each time, 1 s grace, `motionEvents` unchanged. |
| 7 | `freeze` | paused noPicture within ~5 s, sound OK | ✅ | frame age 3.3 s -> `motion paused reason=noPicture`; `level=OK alarm=OFF` throughout (80 s), `rtcRestarts=0`. |
| 8 | Freeze > 60 s | notice once | ✅ | `motion pausedNotice reason=noPicture sound=silent` 60.3 s after the pause began; orange notice for 15 s (`paused-notice.png`). |
| 9 | `unfreeze` | active again | ✅ | `motion resumed phase=grace` with the first frame, `motion=active` 3 s later. |
| 10 | Switch off (`--ez motion false`), move | no event | ✅ | `motion settings enabled=0`, the open event ends (`motion end`), `motion=off`, no event for the move. |
| 11 | Look back from the banner | replay from 5 s before the event | ✅ | tapped 2.6 s after the event: `look-back seek -> -7 s (motion banner)`, `lookbackPosMs=7611`. |
| 12 | Night view, then a movement | black, brightness 0.02, ends on the event | ✅ | `dumpsys window`: `sbrt=0.02`; screenshot mean luma 0 (`night-view.png`). After `move`: brightness override gone, normal screen (mean luma 215). |
| 13 | Area editor | corner drag, tap does not change, Done | ✅ | bottom-right corner dragged -> `motion settings … area=0.00,0.00,0.79,0.75 source=user`; a tap inside before Done did not change it. Portrait and landscape layouts (`area-editor-portrait.png`, `area-editor-landscape.png`). |
| 14 | App in the background (HOME), move | logged | ✅ | `motionForeground=0`, frames keep being analysed (VP8 software decoder): `motion detected id=4` in the background; `motion=active` on return. |
| 15 | Without `silentAlarm` | chime path works | ✅ | `motion detected id=1 … chime=1`, no exception in `MotionChime` (emulator without audio output). |
| 16 | `scene stillClock` | area bottom half: no event | ✅ / note | no event with the bottom half. With the whole picture (also at `high`) the ticking clock did **not** trigger either in 8 s (the iOS fake baby's clock does): the synthetic clock changes too few 80×60 grid cells. Scene calibration, not a detector change. |

Not covered here: the "no chime while the connection alarm is on" rule (the alarm needs a lost
connection, which also pauses the alert; covered by code review: `alarmOn` = state `alarm=ON` or
watchdog alarm), German texts (resources exist for every `motion_*` key), real phones.

## Screenshots (`docs/test-motion/`)

- `parent-banner-area.png` – banner "Movement detected … · still moving" with Look back / OK,
  dashed area (left half) over the live picture, the moving square inside it.
- `paused-notice.png` – frozen picture for 68 s: orange "paused for over a minute" notice above
  the banner, stale-picture frame of the existing supervision.
- `area-editor-portrait.png`, `area-editor-landscape.png` – area editor with corner handles and
  presets.
- `night-view.png` – night view.

## Deviations from the iOS design

- Android keeps decoding in the background (software and hardware decoders are not invalidated
  like VideoToolbox sessions), so the alert normally stays active in the background;
  "paused – app in the background" appears only when frames really stop while not in front.
- The motion sink does not `retain()` the frame: like the look-back recorder it copies
  synchronously on the decoder thread and releases every intermediate buffer before returning
  (holding a hardware decoder's texture frame across threads would stall the live picture).
- The chime uses the media stream (follows the media volume, not the app's own volume slider);
  its vibration uses alarm usage like the connection alarm so it is not suppressed in silent mode.
- No VoiceOver-style "adjustable" action on the area rectangle (TalkBack users use the presets).

## Real phones (0.2.7 debug)

Baby unit Pixel 3 (Android 12), parent unit Pixel 7a, same home Wi-Fi, parent started with
`--ez silentAlarm true` and media volume 0 (so the parent showed the "volume off" alarm the whole
time; this also exercised "no chime while the connection alarm is on": every event logged
`chime=0`). Video arrived as H.264 640x480.

| Check | Result |
|---|---|
| Synthetic `still`, whole picture, `move 0.35 0.35 0.3 0.3 4` | `motion detected id=1 cells=100 need=48` |
| Area left half, `move` in the right half | no event |
| Area left half, `move` in the left half | `motion detected id=2 cells=100 need=24` |
| `flash 2` twice | `motion global` twice, no event |
| `freeze` / `unfreeze` | `motion paused reason=noPicture`, then `motion resumed phase=grace` → active |
| Synthetic `normal` pattern (moving content) | detected, `moving=1`, reminders every 20 s |
| Real camera (front), person working at a desk, whole picture, high | detected, stays `moving=1` while the person moves |
| Real camera, area on a plain wall next to the person, high, 90 s | one event of 1.9 s when a hand moved fast right at the area's edge (seen in look-back: motion blur reaching into the area); otherwise quiet |
| Banner "Look back" on the real camera event | replay opened at the event time |
| Cost on the delivering (decoder) thread, Pixel 7a, H.264 | first build: `motionCopyMs` ~18-21 (its own texture readback at 160x120 next to the look-back's at 640x480 – the GPU converter switches sizes). Fixed: the sink now takes the look-back recorder's I420 copy (`LookbackRecorder.i420Tap`), bulk-reads the Y plane and box-samples on the analysis thread: `motionCopyMs` 0.2, `lookbackCopyMs` unchanged at ~8-9, `motionTapCopies` counting, `motionOwnCopies=0`. Detection and `flash` unchanged afterwards. `motionAnalyseMs` ~6 (analysis thread) |

No crashes on either phone. Not tried on real phones: a dark room with infrared/low-light, the
night view, and audible chime (parent was muted on purpose).
