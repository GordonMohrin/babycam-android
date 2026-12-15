# Testbericht Phase 1 – zwei Emulatoren

Datum: 27.11.2026, 10:15–10:56. Host: Windows 11, Emulator 37.2.13, AVDs `bm_a` (Baby, `emulator-5554`, WLAN-IP 10.0.2.17) und `bm_b` (Eltern, `emulator-5556`, 10.0.2.16), beide `-no-window -no-audio -no-boot-anim -no-snapshot -gpu swangle`. Baby mit `--ez synthetic true` (Testbild + 440-Hz-Ton). Alle adb-Befehle mit `-s emulator-55xx`; die angeschlossenen echten Handys wurden nicht angefasst.

## Ergebnis auf einen Blick

| Prüfung | Ergebnis |
|---|---|
| `gradlew assembleDebug` / `testDebugUnitTest` | ✅ (20 Tests, 0 Fehler) |
| NSD: Baby registriert `_babyphone._tcp`, Eltern findet es | ✅ erst nach Fix 1 |
| Video kommt an, Bild bewegt sich (Screencap) | ✅ |
| Ton kommt an, Pegel > 0 (synthetischer 440-Hz-Ton) | ✅ erst nach Fix 2 |
| 10 Minuten stabil (zweimal gemessen, auch mit Endstand) | ✅ kein einziger Stillstand |
| Eltern-Bildschirm aus + Doze (`force-idle`) 2 Minuten | ✅ Ton und Video laufen weiter |
| WLAN Eltern 20 s aus → automatisch wieder verbunden | ✅ 5 s nach WLAN-Rückkehr |
| WLAN Baby 20 s aus (Eltern-Bildschirm aus) → wieder verbunden | ✅ 5 s nach WLAN-Rückkehr |
| Eltern-App force-stop + Neustart | ✅ |
| Baby-App force-stop + Neustart → Eltern verbindet sich selbst | ✅ (nach 4–10 s, Backoff) |
| Stop-Knopf gibt alles frei (keine Lecks) | ✅ erst nach Fix 3 |
| Neustart im selben Prozess nach Stop | ✅ |
| Emulatoren am Ende beendet, kein emulator/qemu-Prozess übrig | ✅ |

## Gefundene und behobene Fehler

### Fix 1 – NSD-Registrierung schlug immer fehl
`app/src/main/java/de/mohrin/babyphone/net/Nsd.kt`. Im Block `NsdServiceInfo().apply { setPort(port) }` zeigte `port` auf `NsdServiceInfo.getPort()` (also 0) statt auf das Feld des Advertisers. Log vorher:
```
W/NsdAdvertiser: registerService threw
W/NsdAdvertiser: java.lang.IllegalArgumentException: The port is missing
... role=baby state=LISTENING ... nsd=none
```
Fix: Name und Port vorher in lokale `val`s kopieren. Nachher:
```
I/BabyphoneStats: role=baby state=LISTENING ... nsd=registered
I/NsdBrowser: found Babyphone sdk_gphone64_x86_64
```
Die Eltern-Liste zeigte (uiautomator dump) „Babyphone sdk_gphone64_x86_64 / 10.0.2.17:47900“; ein Tipp auf den Eintrag hat verbunden. Nach WLAN-Aus/An am Baby meldete sich der Dienst selbst neu an (`NsdAdvertiser: registered as …`).

### Fix 2 – synthetischer Ton war stumm und lief in einer Dauerschleife
`app/src/main/java/de/mohrin/babyphone/rtc/Synthetic.kt`. Per `javap` im AAR (`io.github.webrtc-sdk:android:150.7871.09`, `WebRtcAudioRecord$AudioRecordThread.run`) nachgesehen: Ohne AudioRecord ruft WebRTC `onBuffer(..., bytesRead = 0, ...)` auf und schickt danach den *ganzen* Puffer (`capacity()`) an den Encoder. `SyntheticToneSource` rechnete `frames = bytesRead / 2 = 0`, schrieb also nichts (Stille) und schlief nie (Busy-Loop, ca. 7-fache Echtzeit, CPU-Last). Folgen im Log vorher:
```
role=parent ... audioPacketsRecv=3295 audioLevel=0.00 framesDecoded=32 frameAgeMs=17 frameSize=320x240 bitrateKbps=25
role=baby ... framesEncoded=65 framesSent=65 audioPacketsSent=3302 audioLevel=0.00 bitrateKbps=-1
```
(Zähler sprangen nur alle ~5 s, Video fiel auf 320x240 und wenige Bilder/s, ICE ging einmal kurz auf DISCONNECTED.)
Fix: bei `bytesRead <= 0` die Puffergröße verwenden. Nachher:
```
I/BabyphoneStats: role=parent state=CONNECTED ice=CONNECTED pingAgeMs=283 rttMs=2 audioPacketsRecv=900 audioLevel=0.30 framesDecoded=253 frameAgeMs=35 frameSize=640x480 bitrateKbps=488 videoCodec=VP8 audioCodec=opus candidate=host host=10.0.2.17:47900 attempts=1 renderer=true
I/BabyphoneStats: role=baby state=STREAMING parents=1 streaming=1 framesCaptured=393 captureAgeMs=49 framesEncoded=278 framesSent=278 audioPacketsSent=956 audioLevel=0.30 bitrateKbps=483 videoCodec=VP8 audioCodec=opus maxPingAgeMs=1420 source=synthetic audioSource=tone440 audioFailed=false cameraRestarts=0 nsd=registered
```
Neuer Unit-Test `app/src/test/java/de/mohrin/babyphone/rtc/SyntheticToneSourceTest.kt` (Puffer gefüllt + Echtzeit-Takt bei `bytesRead = 0`).

### Fix 3 – „Stop“ gab nichts frei (Leck von Factory, EglBase, Capturer, Kamera)
`app/src/main/java/de/mohrin/babyphone/rtc/RtcExecutor.kt`. `onDestroy()` legt die Freigabe als Aufgabe auf den RTC-Thread und ruft direkt danach `rtc.shutdown()`. `ScheduledThreadPoolExecutor.execute()` reiht aber eine *geplante* Aufgabe mit Verzögerung 0 ein, und mit `executeExistingDelayedTasksAfterShutdownPolicy = false` verwirft `shutdown()` auf Android 16 auch diese, solange sie noch nicht läuft. Beweis vorher (nach Stop auf beiden Geräten): kein „media released“ im Log, keine Exception, aber die WebRTC-Threads `network_thread`, `worker_thread`, `signaling_thread`, `AudioDeviceBuff` und beim Baby `synthetic-video` liefen weiter (`ps -T`). Mit echter Kamera wäre die Kamera bis zum Prozessende offen geblieben; ein erneuter Start hätte 5 s auf den nie ausgelösten `pendingRelease`-Latch gewartet.
Fix: `shutdown()` reiht selbst als letzte Aufgabe `executor.shutdown()` ein; `post()` und `shutdown()` sind synchronisiert, nach `shutdown()` wird `post()` abgelehnt (gibt `false` zurück, wie bisher). Nachher:
```
10:42:31.341 I/ParentService: parent unit stopping
10:42:31.594 I/ParentService: media released
10:42:35.146 I/BabyService: baby unit stopping
10:42:35.251 I/BabyService: media released
```
`ps -T` danach: nur noch der prozessweite `sig-watchdog` (gewollt). Neustart im selben Prozess danach ohne „still releasing“-Wartezeit.

### Kleinigkeit – Log der Codec-Präferenz
`app/src/main/java/de/mohrin/babyphone/baby/ParentSession.kt` loggte `org.webrtc.RtcError@ef14799`; jetzt `-> ok` bzw. `FAILED: <Meldung>`. Ergebnis im Emulator: `video codec preference VP8, VP9, VP9, AV1, rtx, red, ulpfec, flexfec-03 -> ok`.

## Belege der einzelnen Tests

Ausgewertet wurden die `BabyphoneStats`-Zeilen (1/s) mit einem Skript: Zähler pro Sekunde, längster Stillstand, Zustände.

### Bild (Screencap der Eltern-Einheit)
`docs/test-phase1/parent-video-1.png` und `parent-video-2.png` (2 s Abstand): Status „Connected, last heartbeat 1.3 s ago“, das Testbild ist sichtbar und **nicht schwarz/einfarbig** (Verlauf, weißes Quadrat, Bit-Leiste mit Bildzähler). Zwischen den Bildern hat sich das Quadrat bewegt, die Zählerbits und die Farbe haben sich geändert. `docs/test-phase1/baby-screen.png`: Baby-Bildschirm mit 10.0.2.17:47900, Hinweis „Unsecured test build“, „Connected parent units: 1 (receiving: 1)“.

### 10 Minuten stabil
Lauf 1 (10:22:15–10:33:00, Build mit Fix 1+2):
```
parent: lines=642 span=644s, max gap 1.0s, states CONNECTED:642, ice CONNECTED:642
audioPacketsRecv: 699 -> 32896, 50.0/s, longestStall=0.0s
framesDecoded:    196 -> 9157, 13.9/s, longestStall=0.0s
audioLevel 0.30 durchgehend, pingAgeMs max 2007, frameAgeMs max 81, bitrate 319–807 kbit/s
baby: STREAMING:642, audioPacketsSent 50.0/s, framesSent 13.9/s, parents=1 durchgehend
```
Lauf 2 (10:43:20–10:53:20, Endstand mit allen Fixes):
```
parent: lines=598 span=599s, max gap 1.0s, states CONNECTED:598
audioPacketsRecv: 1091 -> 31019, 50.0/s, longestStall=0.0s
framesDecoded:    315 -> 8992, 14.5/s, longestStall=0.0s
audioLevel 0.30 durchgehend, pingAgeMs max 1999, frameAgeMs max 79
```
ICE-Paar: `candidate=host` (direkter LAN-Weg, kein STUN/TURN).

### Bildschirm aus + Doze (Eltern, 10:33:13–10:35:19)
`input keyevent 26` (`mWakefulness=Asleep`), `dumpsys battery unplug`, `cmd deviceidle force-idle` (`mState=IDLE`, `mForceIdle=true`):
```
lines=126, states CONNECTED:126
audioPacketsRecv: 33598 -> 39858, 50.0/s, longestStall=0.0s
framesDecoded:    9361 -> 11187, 14.6/s, longestStall=0.0s
... renderer=false   (Activity nicht sichtbar, Renderer abgehängt – gewollt)
```
`dumpsys audio`: `AudioTrack u/pid:10217/4801 state:started attr: usage=USAGE_MEDIA content=CONTENT_TYPE_MUSIC`. Nach dem Aufwecken wieder `renderer=true`.

### WLAN der Eltern 20 s aus (10:35:42–10:36:02)
```
10:35:42.940 I/Signaling: [baby] closing: read failed: Software caused connection abort
10:35:43.362 role=parent state=RECONNECTING ice=NEW ...
10:36:07.145 I/ParentService: connected to 10.0.2.17:47900
10:36:07.446 I/ParentService: ICE CONNECTED
10:36:10.409 role=parent state=CONNECTED ... audioPacketsRecv=97 framesDecoded=27 attempts=4
```
Baby-Seite: `10:35:47.563 [p1] closing: timeout: no data from peer for 6 s` → `parents=0`, nach Rückkehr `[2] hello` → `parents=1`. Keine verwaiste Sitzung.

### WLAN des Babys 20 s aus, Eltern-Bildschirm aus (10:53:33–10:53:53, Endstand)
```
10:53:38 role=parent state=CONNECTED ... pingAgeMs=4167 audioLevel=0.00 renderer=false
10:53:40.117 I/Signaling: [baby] closing: timeout: no data from peer for 6 s
10:53:41 role=parent state=RECONNECTING
10:54:07.140 I/ParentService: connected to 10.0.2.17:47900
10:54:13 role=parent state=CONNECTED ... audioPacketsRecv=244 audioLevel=0.30 framesDecoded=71 renderer=false
```

### Eltern-App force-stop und Neustart (10:37:13 / 10:37:24)
Baby: `[p2] closing: read failed: Connection reset` → `parents=0` sofort. Nach `am start ... --es role parent --es host 10.0.2.17`: `[3] hello`, `ICE CONNECTED`, danach `role=parent state=CONNECTED audioPacketsRecv=651 audioLevel=0.30 framesDecoded=185`.

### Baby-App force-stop und Neustart
Lauf 1 (10:37:50 force-stop, 10:38:05 Neustart): Eltern `RECONNECTING` ab 10:37:51, Baby lauscht ab 10:38:06.5, Eltern verbindet sich **ohne Eingriff** um 10:38:15.8 (`attempts=5`), danach `audioPacketsRecv` +50/s, `audioLevel=0.30`.
Lauf 2 im Endstand, Eltern-Bildschirm aus (10:54:38 force-stop, 10:54:49 Neustart):
```
10:54:39.327 I/Signaling: [baby] closing: read failed: Connection reset
10:54:50.316 I/SignalingServer: listening on port 47900
10:54:54.354 I/ParentService: connected to 10.0.2.17:47900
10:54:58 role=parent state=CONNECTED ... audioPacketsRecv=149 audioLevel=0.30 framesDecoded=44 renderer=false
```

### Abstürze / Fehler im Log
Keine `FATAL`/`AndroidRuntime`-Abstürze, kein ANR. Die einzigen WebRTC-`E/`-Zeilen (`stun_port.cc`, `connection.cc` auf `eth0`/Cellular) stammen vom ersten, fehlerhaften Build (Busy-Loop). Harmlos: `Factory produced duplicate codecs` (VP9/AV1), `Unable to obtain permission to request a cellular network`.

### Aufräumen
Beide Emulatoren mit `adb -s emulator-5554/5556 emu kill` beendet; `tasklist` zeigt danach keinen `emulator.exe`-, `qemu`- oder `netsim`-Prozess mehr.

## Offen / nicht geprüft (ehrlich)

1. **Echte Kamera und echtes Mikrofon nicht getestet.** Getestet wurde nur der synthetische Weg (Testbild + Ton). `Camera2Capturer`, Kamera-Wächter, `VOICE_RECOGNITION`/`MIC`-Fallback und die Foreground-Service-Typen camera|microphone mit echter Hardware müssen auf dem Pixel 3 geprüft werden.
2. **H.264 nicht geprüft.** Der Emulator hat keinen H.264-Hardware-Encoder; die Präferenzliste enthielt kein H264, es lief VP8. Ob H.264 auf echter Hardware ausgehandelt wird und läuft, ist offen.
3. **Tonqualität:** WebRTC stellt auf Emulatoren selbst auf 8 kHz um (`WebRtcAudioManagerExternal: Running emulator, overriding sample rate to 8 kHz`). Auf echten Geräten nicht gemessen; ob der Ton am Eltern-Lautsprecher (nicht Hörmuschel) hörbar ist, kann nur ein echtes Gerät zeigen.
4. **Bis zu ~6–7 s „Connected“ bei Stille:** Fällt das Baby-WLAN aus, zeigt die Eltern-Einheit noch bis zum 6-s-Timeout „Connected“ (Beleg oben: 10:53:38 `CONNECTED ... audioLevel=0.00`). Das entspricht der Phase-1-Vorgabe (~6 s), der Medien-Wächter mit Warnung nach 3 s kommt erst in Phase 2.
5. **Wiederverbindung nach Baby-Neustart dauert bis zu 10 s** (Backoff 1–10 s laut Spezifikation; gemessen 4–9 s nach „listening“). Für ein Babyphone eher lang; sinnvoll für Phase 2: Backoff bei „connection refused“ kürzer halten oder per NSD sofort neu versuchen.
6. Doze wurde nur auf der Eltern-Einheit erzwungen, nicht auf dem Baby. Die Stop-Aktion in der Benachrichtigung wurde nicht angetippt (nur der Stop-Knopf in der App). Der NSD-Weg mit API < 34 (`resolveService`) wurde nicht getestet (Emulator ist API 36).
7. Kosmetik: `attempts=` im Stats-Log bleibt nach erfolgreicher Verbindung auf dem Wert des erfolgreichen Versuchs (z. B. 4) stehen, bis die Verbindung wieder abbricht.
8. Echte WLAN-Bedingungen (Paketverlust, Router, Funkloch) und lange Nachttests (Stunden, Akku, Wärme) sind im Emulator nicht abbildbar.

## Nachtrag: Test auf echten Handys (27.11.2026, 10:58–11:01)

Baby-Gerät: Pixel 3 (Android 12, 192.168.178.61), echte Rückkamera und echtes Mikrofon. Eltern-Gerät: Pixel 7a (192.168.178.63), Medienlautstärke 0. Gleiches WLAN, Start per Intent-Extras.

- Verbindung beim ersten Versuch, direkt im WLAN (`candidate=host`), Laufzeit ca. 3 Minuten, 130 Statistikzeilen, durchgehend `CONNECTED`, kein Bildalter über 1 s.
- Bild: 640x480, **H.264 Hardware-Encoder**, rund 15 Bilder/s, ca. 1,2 Mbit/s, Bildalter 40–60 ms. Screenshot: `test-phase1/pixel7a-parent.png`.
- Ton: 50 Pakete/s, Quelle `VOICE_RECOGNITION`. Pegel im stillen Raum 0.00–0.01; beim Vibrieren des Pixel 3 stieg er beim Eltern-Gerät auf 0.36–0.59. Das Mikrofon nimmt also wirklich auf.
- Bildschirm des Baby-Geräts 75 s aus (`Dozing`): Kamera und Ton liefen ohne Unterbrechung weiter, kein Kamera-Neustart.
- Akkutemperatur Pixel 3 danach 23,3 °C.

Nicht getestet: Ton hörbar über den Lautsprecher (Lautstärke war 0), mehrere Stunden Laufzeit, WLAN-Abbruch auf echten Geräten, Eltern-Gerät mit Bildschirm aus.

Aufgefallen: Im Querformat passt das Bild auf dem Eltern-Gerät nicht ganz auf den Bildschirm (unten abgeschnitten).
