# Technische Referenzen: RemoteVideoCam (A) und Nanna Baby Monitor (B)

Stand: 2026-11-27. Quelle: nur GitHub-Seiten per Web-Fetch (raw.githubusercontent.com, api.github.com, github.com). Kein Clone, kein Archiv.

**Methodik-Hinweis / Verifikation:** Die Seiteninhalte wurden mit einem Fetch-Tool geholt, das den Text zusammenfasst. Zahlen und Zitate unten sind daher aus zweiter Hand (Zusammenfassung des Quelltexts), nicht Zeile fuer Zeile geprueft. Alles, was ich nicht sehen konnte, ist als **[unverifiziert]** oder **[nicht gelesen]** markiert. Vor jeder Uebernahme einer Zahl: Originaldatei oeffnen.

Lizenzen: A = MIT (Code mit Attribution wiederverwendbar). B = AGPL-3.0 (nur Ideen, kein Code).

---

## A) izivkov/RemoteVideoCam (MIT)

Repo: https://github.com/izivkov/RemoteVideoCam

### A.1 Ueberblick
- Kotlin, Jetpack Compose (Material 3), WebRTC, OpenCV, RxJava/RxAndroid, MVVM. Zwei Modi: Camera (Sender) und Display (Viewer), Audio in beide Richtungen moeglich. README sagt ausdruecklich "not a certified medical device" und empfiehlt ein Backup-Monitoring. (https://github.com/izivkov/RemoteVideoCam)
- Ein einziges Gradle-Modul `app/`, Paket `org.avmedia.remotevideocam`. Die App ist **kein** Service-basiertes Design (siehe A.6).

### A.2 Datei-/Modulkarte (`app/src/main/java/org/avmedia/remotevideocam/`)
Quelle: https://api.github.com/repos/izivkov/RemoteVideoCam/git/trees/HEAD?recursive=1
- `camera/`: `Camera.kt` (Koordinator), `WebRtcServer.kt` (PeerConnectionFactory/PeerConnection, Capture, SDP/ICE), `ConnectionStrategy.kt`, `RobustConnection.kt` (Watchdog), `NetworkServiceConnection.kt` (NSD-Client, Kamera-Seite), `WiFiAwareServiceConnection.kt`, `WiFiDirectServiceConnection.kt`, `CameraToDisplayEventBus.kt`/`DisplayToCameraEventBus.kt`, `FlashlightHandler.kt`, `VideoProcessor(Impl).kt`.
- `display/`: `Display.kt`, `NetworkServiceConnection.kt` (NSD-Registrierung + ServerSocket-Thread), `CameraDataListener.kt`, `customcomponents/VideoViewWebRTC.kt` (Display-PeerConnection, ICE-Recovery), `Sound.kt`, `MirrorImage.kt`.
- `common/`: `ILocalConnection.kt`, `LocalConnectionSocketHandler.kt` (Socket-Transport), `UnifiedDataRouter.kt` (JSON-Routing).
- `utils/`: `AndGate.kt` (Bedingungs-Gatter), `ConnectionUtils.kt`, `WEBRTC_CONNECTION_ANALYSIS.md`.
- `ui/`: Compose-Screens (Main, Camera, Display, Waiting), `MainViewModel`.
- Rollenverteilung: die **Display**-Seite ist TCP-Server (+ NSD-Registrierung), die **Kamera** sucht per NSD und verbindet sich als TCP-Client. Die Kamera erzeugt das SDP-Offer. (Aus `display/NetworkServiceConnection.kt` und `camera/NetworkServiceConnection.kt`.)

### A.3 Discovery
- Reihenfolge laut `WEBRTC_CONNECTION_ANALYSIS.md`: Netzwerk (WLAN), WiFi Aware, WiFi Direct. **Tatsaechlich** gibt `ConnectionStrategy.determineBestConnectionType()` aktuell immer `NETWORK` zurueck, mit Code-Kommentar sinngemaess: WiFi Direct und WiFi Aware funktionieren nicht. (https://raw.githubusercontent.com/izivkov/RemoteVideoCam/HEAD/app/src/main/java/org/avmedia/remotevideocam/camera/ConnectionStrategy.kt)
- Wirksam ist also nur **NSD/mDNS** mit Service-Typ `_org_avmedia_remotevideocam._tcp.`. Display registriert den Dienst auf **festem Port 19400**; Kamera: `discoverServices` -> `resolveService` -> `socket.connect(host, port)`.
- Wichtige Android-Detail-Erkenntnis aus dem Code: Der NSD-TXT-Record braucht mind. ein nicht-leeres key=value, sonst kann der NSD-Dienst auf Android 14 den Discovery-Listener deregistrieren (Parsing-Bug) und die automatische Wiederverbindung bricht. Das ist ein echter, uebertragbarer Fallstrick.
- NSD-Fehlerbehandlung: bei `onStartDiscoveryFailed`/`onResolveFailed` wird sofort neu gestartet, **ohne Delay oder Limit** (Busy-Loop-Risiko).
- Eigener Dienst wird ueber Namen `REMOTE_VIDEO_CAM-<Model>-<IP>` aus den Treffern gefiltert.

### A.4 Signaling / SDP-Transport
- Eigenes TCP, **newline-delimited UTF-8**, Zeile = JSON-String. Kein Handshake, keine Versionierung, keine ACKs. (`common/LocalConnectionSocketHandler.kt`)
- Wrapper: `{"to_display_webrtc": {"type":"offer"|"candidate", ...}}` bzw. `{"to_camera_webrtc": {...answer/candidate}}`; Trickle-ICE ueber denselben Kanal. Steuerbefehle (`CONNECTED`, `DISCONNECTED`, `VIDEO_COMMAND STOP`, `DEVICE_INFO`) ueber den gleichen Kanal.
- Befunde im Transport (alle aus Zusammenfassung des Quelltexts): Connect-Timeout 5 s; **kein Read-Timeout, kein Keepalive, kein SO_KEEPALIVE** -> tote Verbindung wird erst beim naechsten Read/Write bemerkt; Server akzeptiert nur **einen** Client; Empfang liefert nur ueber `(context as? Activity)?.runOnUiThread` -> Nachrichten gehen verloren, wenn der Context keine Activity ist (genau der Hintergrund-/Service-Fall); `stopped` ist nicht `@Volatile`; Sender-Thread blockiert in `take()` und wird bei `close()` nicht unterbrochen.
- `ArrayBlockingQueue(25)` fuer ausgehende Nachrichten.

### A.5 WebRTC-Artefakt und Einstellungen
- Artefakt: `io.getstream:stream-webrtc-android:1.3.10` (laut `gradle/libs.versions.toml`; dort hart im Library-Eintrag). Kotlin 2.4.10, AGP 9.3.2, Compose BOM 2026.08.00 laut derselben Datei. (https://raw.githubusercontent.com/izivkov/RemoteVideoCam/HEAD/gradle/libs.versions.toml) **[Versionsstaende nur aus Fetch-Zusammenfassung; plausibel fuer 2026, nicht gegengeprueft]**
- Issue #19 verlangt Update wegen CVE-2023-5217 (libwebp) -> Aelterer WebRTC-Stand war angreifbar; bei uns Update-Pflege einplanen.
- `PeerConnection`: `RTCConfiguration(emptyList())` – **keine ICE-Server**, keine weiteren Felder, `sdpSemantics` Default. Release 4.5 sagt: lokale Verbindungen brauchen keine externen STUN-Server mehr; Issue #45 zeigte, dass vorher ein STUN-Zugriff im Spiel war und mit Tracker-Blockern brach.
- ICE-Candidate-Filter: lokale und remote Candidates werden verworfen, wenn sie nicht zum gemeinsamen Subnetz passen (String-Match im SDP, `remoteValidIp` aus `DEVICE_INFO`). Laut Analyse-Doc fragil (String-Contains, nur ausgehend, `getCommonSubnet` undefiniert).
- Factory: `setEnableInternalTracer(true)`, `DefaultVideoEncoderFactory(eglContext, true, true)`, `DefaultVideoDecoderFactory`, **Standard-AudioDeviceModule** (keine eigenen ADM-Einstellungen).
- **Audio:** `createAudioSource(MediaConstraints())` – leere Constraints, d.h. keine explizit gesetzten AEC/NS/AGC-Flags (WebRTC-Defaults greifen). Audio-Track-ID "101". Display-Seite: Ton ist **standardmaessig AUS**, wird ueber `track.setEnabled(...)` geschaltet; Sound-Zustand ueber Preference.
- **Video:** `Camera2Enumerator` (Fallback `Camera1Enumerator`), **640x360 @ 30 fps** fest; `setResolution()` hat keine Wirkung. Keine Bitrate-Limits, keine `RtpSender`-Parameter, kein Degradation-Preference.
- Offer-Constraints: `OfferToReceiveAudio/Video = false` (Kamera sendet nur).
- SDP-Observer: `SimpleSdpObserver` ohne Fehlerbehandlung; Kamera-`PeerConnection.Observer` hat **leere** Callbacks (nur `onIceCandidate`). Issue #50 weist darauf hin.

### A.6 Kamera im Hintergrund / Service-Typen
- **Es gibt keinen Foreground-Service.** Das Manifest deklariert keinen `<service>`, kein `FOREGROUND_SERVICE`. Nur `MainActivity` (mit Picture-in-Picture-Support). Permissions: INTERNET, ACCESS_NETWORK_STATE, CHANGE_NETWORK_STATE, CAMERA, RECORD_AUDIO, ACCESS_WIFI_STATE, CHANGE_WIFI_STATE, NEARBY_WIFI_DEVICES (neverForLocation), ACCESS_COARSE/FINE_LOCATION, POST_NOTIFICATIONS. (https://raw.githubusercontent.com/izivkov/RemoteVideoCam/HEAD/app/src/main/AndroidManifest.xml)
- Folge: Kamera lebt nur solange die Activity laeuft (Bildschirm an / PiP). Issue #9 (PiP): Maintainer meldet "quite unstable", Video der Gegenseite stoppt; Issue #5: Crash bei gesperrtem Bildschirm. Kein WakeLock/WifiLock nachgewiesen **[nicht gelesen: MainActivity.kt]**.

### A.7 Reconnect-Logik
- `RobustConnection.kt`: fixer Watchdog **alle 10 s** (Start nach 5 s): wenn nicht verbunden -> `connect()` erneut. WiFi-Direct-Fallback nach `FALLBACK_DELAY_MS = 5000`. Kein Backoff, kein Retry-Limit, keine Zustandsmaschine, kein Per-Verbindungs-Timeout. Bugs: `disconnect()` stoppt den Watchdog nicht (verbindet nach absichtlichem Trennen wieder), `activeConnection` kann veraltet sein.
- Display-Seite (`VideoViewWebRTC.kt`) ist deutlich besser: `onIceConnectionChange`: FAILED -> sofort Recovery; DISCONNECTED -> erst nach 5 s ("stall trigger") und nur wenn auch kein Frame mehr kam; max. 3 Versuche mit Backoff 1/2/4 s; Recovery = **ICE-Restart-Offer** (`IceRestart=true`). Frame-Heartbeat via VideoSink (`lastFrameElapsedRealtimeMs`), `FRAME_FREEZE_TIMEOUT_MS` deklariert, aber ungenutzt. `bye` beendet Session.
- Fehlt: ICE-Restart/Reconnect bei Kamera-Seite, Neustart nach 3 Fehlversuchen, Reconnect nach Socket-Abbruch ist nur ueber Watchdog gedeckt.
- Lifecycle ueber `AndGate`: Server startet nur wenn `connected && view set && camera permission`, sonst `stopServer()` (gibt alles frei).

### A.8 Pairing / Crypto
- **Keine.** Jedes Geraet im LAN, das den NSD-Dienst sieht, kann sich verbinden; kein Pairing, keine Authentisierung, WebRTC-DTLS ist nur selbstsigniert-ad-hoc. TCP-Signaling unverschluesselt.

### A.9 Was fuer ein zuverlaessiges Babyphone fehlt
- Foreground-Service (camera|microphone) + Wake-/WifiLock, Boot-/Neustart-Recovery.
- Alarme: Verbindungsverlust-Alarm am Eltern-Geraet (Ton + Vibration), Akku-/Temperatur-Warnung, "Stream eingefroren"-Alarm (nur als Issue #50 vorgeschlagen), Kamera-App-gekillt-Erkennung.
- Watchdogs: Heartbeat im Signaling-Kanal mit Timeout, Frame- und Audio-Level-Watchdog, App-Neustart-Watchdog.
- Audio-Zuverlaessigkeit: Ton standardmaessig stumm im Display (!), ADM/AudioFocus/Audio-Route ungeprueft, Lautstaerke faellt (Issue #33), Audio-only-Modus (Issue #48).
- Bitrate-/Aufloesungs-Adaption, Network-Change-Handling (Hotspot, VPN, Wechsel WLAN), IPv6/Multi-Interface.

### A.10 Die 10 lehrreichsten Issues (A)
(Repo hat laut Suche wenig reale Fehlerberichte; viele sind Feature-Wuensche. Zustaende zum Abrufzeitpunkt.)
1. #49 "Devices are not connecting" (offen): NSD-Auswahldialog dreht endlos, auf drei Android-17-Geraeten, Hypothese eines neuen Local-Network-Dialogs; **kein Fallback "IP:Port manuell"**. https://github.com/izivkov/RemoteVideoCam/issues/49
2. #37 "WiFi Direct connection type not working" (offen): ICE meldet falsche 192.0.0.x-Adresse im P2P-Modus, Signaling klappt, Medien nicht. https://github.com/izivkov/RemoteVideoCam/issues/37
3. #50 Stream-stalled-Indikator (offen): eingefrorenes Bild sieht aus wie Live; Vorschlag Frame-Heartbeat, dim + "letztes Update". Genau unser Kernthema. https://github.com/izivkov/RemoteVideoCam/issues/50
4. #33 "Problems with sound" (offen): Lautstaerke faellt einige Sekunden nach Start (OnePlus 10T) - typisch AEC/AGC/Audio-Mode-Effekt, unaufgeklaert. https://github.com/izivkov/RemoteVideoCam/issues/33
5. #30 Hotspot-Modus (offen): ein Geraet als Hotspot -> App meldet "WiFi off". Connectivity-Check ueber `TRANSPORT_WIFI` greift beim Hotspot-Host nicht. https://github.com/izivkov/RemoteVideoCam/issues/30
6. #8 "App fails to start, only requires WiFi toast" (geschlossen, 13 Komm.): OnePlus 5T; mobile Daten gewannen gegen WLAN; Abhilfe: App-Daten loeschen / Force-Stop. https://github.com/izivkov/RemoteVideoCam/issues/8
7. #44 Orientierungswechsel (offen): Rotation trennt die Verbindung und erzeugt Reconnect-Loop (v3.95). https://github.com/izivkov/RemoteVideoCam/issues/44
8. #10 "Unable to restart video call" (offen): nach Abbruch nur Neustart der App hilft -> Zustand wird nicht sauber freigegeben. https://github.com/izivkov/RemoteVideoCam/issues/10
9. #9 Picture-in-Picture (geschlossen): PiP macht App instabil, Video der Gegenseite stoppt -> Hintergrundbetrieb ohne Service ist keine Loesung. https://github.com/izivkov/RemoteVideoCam/issues/9
10. #45 "Why it needs location and STUN" (offen): STUN-Abhaengigkeit brach LAN-Betrieb mit Tracker-Blocker; 4.4/4.5 entfernt STUN. https://github.com/izivkov/RemoteVideoCam/issues/45
Weitere: #12 Galaxy-Android-14-Security-Update (kein Detail), #14 VPN-Discovery, #5 Crash bei gesperrtem Bildschirm, #19 CVE-2023-5217, #16 Motion Detection (34 Kommentare, meistgewuenscht).

---

## B) vpilo/nanna-baby-monitor (AGPL-3.0, nur Ideen)

Repo: https://github.com/vpilo/nanna-baby-monitor, AGENTS.md: https://raw.githubusercontent.com/vpilo/nanna-baby-monitor/HEAD/AGENTS.md

### B.1 Ueberblick
- Kotlin Multiplatform (Android + Desktop/JVM), Compose, Koin, Ktor-WebSockets, Android 8+ (API 26), Desktop Java 21 mit FFmpeg via JavaCPP. Kein Konto, keine Cloud, keine Telemetrie; optionaler selbst-hostbarer Relay. Rollen: Server (Kamera, startet Encoding erst wenn Clients verbunden sind) und Client (Monitor). Beliebige Kombinationen Desktop/Android.
- Hinweis: **kein WebRTC**, sondern eigener Stack: MediaCodec (H.264 + Opus) -> eigene Frames -> verschluesselt -> Ktor-WebSocket.

### B.2 Modulkarte (laut AGENTS.md)
`build-logic` (Convention-Plugins, Git-Versionierung), `common`, `model`, `data`, `codec` (Android MediaCodec / Desktop FFmpeg), `camera:{model,data,presentation}` (CameraX auf Android), `errorreport:*` (Session-Logs, Crash-Klassifikation des Vorlaufs, Mail-Handoff), `filters` (Audio-Silence-Filter), `network:{model,internal,security,server,client,presentation}`, `appRelay`, `androidService` (Foreground-Service), `presentation`, `settings:*`, `appCommon`, `appAndroid`, `appDesktop`. Muster: expect/actual, `SharedResourceHolder` (Start/Stop nach Subscriber-Zahl), UseCases, MVVM mit StateFlow.

### B.3 Discovery
- mDNS/NSD (`network/internal/.../discovery/*`), Service-Typ-Konstante `babymonitor`, Port **47813** (Relay 47814). `MulticastLock.kt` auf Android. `DeviceWatchdog`: Probe aller entdeckten Geraete alle **10 s**; nach **3** Fehlern "unreachable", nach **30** (~5 min) wird aufgegeben; Rueckkehr nur ueber neue Announcement. (https://raw.githubusercontent.com/vpilo/nanna-baby-monitor/HEAD/network/internal/src/commonMain/kotlin/org/vpilo/babymonitor/network/internal/discovery/DeviceWatchdog.kt)
- Es existieren Reconnect-Tests (`ReconnectionTest`, `ClientControlReconnectionTest`, `ClientConnectionLifecycleTest`) - das zeigt Priorisierung, Inhalte **[nicht gelesen]**.

### B.4 Transport / Signaling
- Server exponiert WebSocket-Endpoints `/control`, `/audio`, `/video`, `/pair`. Getrennte Streams fuer Audio und Video. Konstanten (Fetch von `network/model/.../Constants.kt`): `WEBSOCKET_PING_PERIOD` 30 s, `WEBSOCKET_TIMEOUT` 10 s, `RECONNECTION_TIMEOUT` 3 s, `WEBSOCKET_CONNECTION_ATTEMPT_DELAY` 100 ms, `SERVER_STOP_GRACE_PERIOD` 5 s, Relay-Handshake 10 s / Rendezvous 15 s, `TLS_SERVER_NAME` "BabyMonitorDevice".
- Versionierung im Handshake (`VersioningProtocol`, `VersionMismatch*`, Issue #17) - UI warnt bei inkompatiblen Staenden. Gute Idee.
- `WebSocketConnectionHandler.run()` macht einen Versuch und wirft Fehler; Retry liegt in der aufrufenden Schicht **[nicht gelesen]**. Fehler werden klassifiziert (Version, Zertifikat/Pairing widerrufen, Protokoll).

### B.5 Codec / Medien-Einstellungen
- Video: H.264/AVC (kein HEVC), Surface-Input, SPS/PPS gecacht und vor Keyframes eingefuegt, Annex-B-Ausgabe; fixe Bitrate-Konstante (`MediaFormats.Video.BIT_RATE`, Wert **nicht gesehen**), keine Bitrate-Adaption, Keyframe per `PARAMETER_KEY_REQUEST_SYNC_FRAME` (laut Review ungenauer Zaehler). FPS-Stufen: low 10 / medium 20 / high 30 (`CameraConstants.kt`), min 10.
- Audio: **Opus** via MediaCodec, Sample-Rate/Bitrate **nicht gesehen**; kein AEC/NS/AGC im Encoder. Silence-Filter vor dem Encoder: RMS-Schwelle -20 bis -60 dBFS (einstellbar), nach laenger Stille werden Frames **gedroppt**, ein lauter Frame stellt wieder her.
- Fuer ein Babyphone relevant: Silence-Gate spart Daten/Akku, ist aber auch ein Ausfallrisiko (Schwellenwert falsch -> leises Weinen wird verworfen). Wir sollten das nur als Hinweis/Signal nutzen, nicht als Drop.
- Low-light-Boost: `AutoBrightnessController.kt`; Issue #8 will Brightness-Korrektur auf Client-Seite.

### B.6 Kamera im Hintergrund / Service-Typen
- `androidService`: `AndroidServiceHost` (nur Service im Manifest), `foregroundServiceType="camera|microphone|mediaPlayback"` im Manifest. Zur Laufzeit: Server `CAMERA|MICROPHONE`, Client `MEDIA_PLAYBACK`, undecided `0`; API < 30 -> 0. Ongoing-Notification (`IMPORTANCE_DEFAULT`), "Schliessen"-Action, `START_STICKY` bei gueltiger Rolle, `START_NOT_STICKY` bei Close oder fehlender Rolle. Manifest-Permissions: FOREGROUND_SERVICE, FOREGROUND_SERVICE_MEDIA_PLAYBACK, POST_NOTIFICATIONS; **kein WAKE_LOCK** deklariert, **keine** `FOREGROUND_SERVICE_CAMERA/MICROPHONE` in diesem Modul-Manifest sichtbar **[unverifiziert, ggf. im App-Manifest gemerged]**. Wake-/WifiLock im Service-Host nicht gefunden (Zusammenfassung); `MulticastLock` nur fuer Discovery.
- `BackgroundServiceRegistration`: idempotentes start/stop, "released"-Flag unterdrueckt Stop-Callbacks, `reportStopped()` meldet plattform-initiiertes Beenden nur einmal an den Owner. Sauberes Lifecycle-Muster.
- Issue #15 (offen): "Close and change role" stoppt nicht alle Komponenten, Service-Host kann beim Rollenwechsel abstuerzen.

### B.7 Reconnect-Logik
- Zeitkonstanten s. B.3/B.4; Auto-Reconnect zum "letzten Server" existiert (Issue #2: bevorzugt aktuell lokal statt Relay, auch wenn man vorher remote verbunden war).
- Detail der Backoff-Strategie **[nicht gelesen]** (liegt in `DefaultNetworkClientRepository`/`ClientConnectionTransport`).

### B.8 Pairing / Crypto
Aus `network/security/*` (PairingHandshake.kt, SessionFrameCipher.kt) und Issue #36:
- Pairing einmalig im LAN. Server zeigt QR + **6-stelligen Code**, beide kurz gueltig. QR-Payload: Geraete-ID + PIN; seit Issue #36 (geschlossen 2026-10-07) soll das **Server-Zertifikat-Fingerprint** im QR stehen, damit ein Man-in-the-Middle nicht offline die PIN raten kann.
- Ablauf: ECDH-Schluesseltausch (Kurve **nicht gesehen**) -> HKDF-SHA256 (Info "babymonitor-pairing-s") fuer Session-Secret; Transcript T = ClientPub || ServerPub || ServerCertFingerprint || ClientCertFingerprint; PIN -> HKDF -> HMAC-Key (Kommentar im Code: schuetzt nicht gegen Brute-Force, PIN ist schwach); gegenseitige Bestaetigung Mc = HMAC(k_pin, "c"||T), Ms = HMAC(k_pin, "s"||T). AGENTS.md nennt zusaetzlich PBKDF2 und AEAD fuer Session-/Relay-Pfade.
- Jedes Geraet hat TLS-Identitaet (KeyStore), `PinnedTrustManager` pinnt das beim Pairing gelernte Zertifikat. Pro Peer genau ein gespeichertes Pairing, in beiden Rollen gueltig; Pairing kann von der Kamera widerrufen werden (Close-Reason VIOLATED_POLICY -> `PairingRevokedException`).
- Session: AES-256-GCM pro Frame, Nonce = 4 Nullbytes + 8-Byte-Zaehler, Frame = Zaehler || Ciphertext || 16-Byte-Tag; **kein eigener Replay-Schutz** (verlaesst sich auf WebSocket-Reihenfolge).
- Relay: leitet nur opake verschluesselte Frames weiter, Access-Handshake vor jedem Endpunkt.

### B.9 Was fuer ein zuverlaessiges Babyphone fehlt
- Kein Alarm bei Verbindungsverlust/Stream-Stillstand am Client erkennbar (Reconnect, aber kein hartnaeckiger Alarm) **[unverifiziert, nur Repo-Struktur/Issues gesehen]**.
- Kein WakeLock/Doze-Handling nachgewiesen; keine Akku-/Temperatur-/Speicher-Warnung der Kamera.
- Keine Bitrate-/FPS-Adaption zur Laufzeit (feste Bitrate), nur manuelle Qualitaetsstufen.
- Kein Kamera-Watchdog (Kamera haengt, Encoder-Stall), keine Self-Restart-Pfad bei Kamerafehler im Service.
- Issue #10: Bluetooth-Headset-Play kann unerwartet Audio starten ("Quiet client mode").

### B.10 Die 10 lehrreichsten Issues (B)
Der Tracker (24 Issues, https://github.com/vpilo/nanna-baby-monitor/issues) ist ueberwiegend Maintainer-Planung, kaum Nutzer-Fehlerberichte. Die lehrreichsten:
1. #36 Client sendet Bestaetigung vor Serverpruefung (geschl.): Offline-PIN-Brute-Force bei LAN-MitM; Fix: Cert-Fingerprint in QR / PAKE. https://github.com/vpilo/nanna-baby-monitor/issues/36
2. #17 Versionierung im Handshake (geschl.): verhindert stille Inkompatibilitaet. https://github.com/vpilo/nanna-baby-monitor/issues/17
3. #15 Close/Rollenwechsel stoppt nicht alles (offen): haengende Discovery, Service-Host-Crash. https://github.com/vpilo/nanna-baby-monitor/issues/15
4. #2 Exakte automatische Wiederverbindung (offen): lokal vs. remote nicht verwechseln. https://github.com/vpilo/nanna-baby-monitor/issues/2
5. #14 GlRenderer.release() haengt bei hoher Aufloesung (geschl.). https://github.com/vpilo/nanna-baby-monitor/issues/14
6. #10 Quiet client mode (offen): Bluetooth-Play startet Audio ungewollt. https://github.com/vpilo/nanna-baby-monitor/issues/10
7. #6 Kamera/Mikro duerfen fehlen (offen): sauber melden statt abbrechen. https://github.com/vpilo/nanna-baby-monitor/issues/6
8. #59 Keine Frontkamera-Option (offen): Samsung-Tablet, nur Rueckkamera. https://github.com/vpilo/nanna-baby-monitor/issues/59
9. #1 Crash-/Fehlerreport (geschl.): CoroutineExceptionHandler + Private-Logfile + Mail-Handoff. https://github.com/vpilo/nanna-baby-monitor/issues/1
10. #11/#9 Relay-Verbesserung und Config-Check (offen): Relay ist fuer Laien zu schwer (Hole Punching, Erreichbarkeitsanzeige). https://github.com/vpilo/nanna-baby-monitor/issues/11, https://github.com/vpilo/nanna-baby-monitor/issues/9
(#13 Memory-Leak/LeakCanary, #12 Runtime-Permissions, #35 Windows-Firewall-vs-Discovery ebenfalls relevant.)

---

## C) Was als Ideen uebernehmen (lizenzsicher)

**Aus A (MIT - Code mit Attribution erlaubt, aber nicht empfehlenswert 1:1):**
- NSD-Muster inkl. **nicht-leerem TXT-Record** (Android-14-Bug) und Service-Typ-Konvention; Eigenfilter ueber Namen.
- Display-seitige ICE-Recovery (Stall-Trigger 5 s + Frame-Heartbeat + 3 Versuche mit Backoff 1/2/4 s + ICE-Restart-Offer): gutes Grundgeruest, aber auf beide Seiten und mit unbegrenzter Endlosschleife (statt 3) ausbauen.
- Zeilenbasiertes JSON-Signaling: nur als Idee; wir sollten ein sauberes Protokoll mit Version/ACK/Ping nehmen.
- Subnetz-Filter fuer ICE-Candidates ist eine nuetzliche Idee (Mobilfunk-Interface raushalten), aber robust implementieren (Interface-Binding / `networkBinding`, nicht String-Match).
- Falls Code kopiert wird: MIT-Lizenztext + Copyright-Hinweis von izivkov beilegen.

**Aus B (AGPL - nur Ideen, kein Code):**
- Ein-Foreground-Service mit **rollenabhaengigem Service-Typ** (Kamera `camera|microphone`, Eltern `mediaPlayback`), START_STICKY nur bei gueltigem Zustand, idempotentes Start/Stop mit "released"-Flag.
- **Pairing per QR + 6-stelligem Code** mit kurzer Gueltigkeit; **Zertifikats-Fingerprint im QR** (Issue #36), gegenseitige HMAC-Bestaetigung ueber Transcript, TLS-Pinning, Widerruf durch die Kamera.
- Getrennte Kanaele fuer Control/Audio/Video; Protokoll-Versionierung mit klarer Nutzerwarnung.
- DeviceWatchdog-Idee (Probes alle 10 s, 3 Fehlschlaege = unreachable, Rueckkehr melden).
- Silence-Filter mit Sensitivitaet (nur als Meldung/Statistik, nicht Daten dropppen).
- Fehlerreport/Crash-Klassifikation der Vorsitzung, Debug-Menue.
- Tests fuer Reconnect-Szenarien als eigene Kategorie (nachbauen mit eigenen Tests).

## D) Was anders machen (unser Babyphone)

1. **Hintergrundbetrieb zuerst:** Foreground-Service ab Tag 1 (Kamera: `camera|microphone`; Eltern: Ton als `mediaPlayback`), plus `PARTIAL_WAKE_LOCK` und `WifiLock (WIFI_MODE_FULL_HIGH_PERF/LOW_LATENCY)`, Battery-Optimization-Whitelist-Anleitung, Neustart nach Kill/Reboot. (A hat das gar nicht, B nur teils.)
2. **Zwei-Ebenen-Watchdog:** (a) Transport-Heartbeat mit Timeout, (b) Medien-Watchdog (Frames *und* Audio-Pegel/Pakete), (c) Kamera-/Encoder-Stall -> Pipeline-Neustart. Ausfall nach X s -> **lauter Alarm** am Eltern-Geraet (Ton + Vibration, ueber Stumm/DND per Alarm-Stream). Issue #50 (A) zeigt: ein eingefrorenes Bild sieht sonst "live" aus.
3. **Reconnect ohne Limit** mit Backoff-Deckel (z.B. max. 10 s), ICE-Restart + voller Neuaufbau + Wechsel auf Fallback; kein Zustand, der nur durch App-Neustart heilt (A #10).
4. **Ton darf nie lautlos ausfallen:** Display-Ton nicht standardmaessig aus (A), AudioFocus/Route/Bluetooth-Handling, Audio-only-Fallback bei schlechter Verbindung (A #48), unabhaengiger Audio-Pfad (z.B. getrennter Track/Kanal mit Prioritaet), AEC/NS/AGC bewusst konfigurieren und mit Geraetetests absichern (A #33 Lautstaerkeabfall). Silence-Gate nur als Anzeige.
5. **Netzwerk:** Kein STUN/Internet noetig; Verbindung an das WLAN-Netz binden, Hotspot-/VPN-Faelle (A #30/#14) erkennen; **manueller IP:Port-/Code-Fallback** wenn NSD scheitert (A #49); Android-Local-Network-Permission (neu in Android 17 laut Issue-Vermutung, **unverifiziert**) beruecksichtigen; WiFi Direct erst spaeter und mit eigenem Test.
6. **Stabiles Bild:** Bitrate/Aufloesung/FPS adaptiv (WebRTC `degradationPreference`, `maxBitrate`), Nachtmodus/Low-light, Rotation ohne Verbindungsabbruch (A #44), Stuetzen bei Kamerawechsel (A fixte Freeze nach Kamerawechsel).
7. **Sicherheit** von Anfang an: Pairing wie B (QR + Code + Fingerprint), DTLS-Fingerprint-Pinning (bei WebRTC) bzw. TLS-Pinning; Versionierung im Handshake.
8. **Observability:** Lokales, exportierbares Session-Log, Verbindungs-Timeline, Crash-Klassifikation (B-Idee), Diagnosebildschirm (Netzwerk, Codec, Akku).
9. **Update-Pflege:** WebRTC-Library aktuell halten (A #19, CVE), Abhaengigkeiten pinnen.
10. **Tests:** Reconnect-/Netz-Wechsel-Szenarien in der VM und am echten Handy (Flugmodus, WLAN-Toggle, App-Kill, Doze, Rotation), wie von B vorgemacht.
11. **Plattformentscheidung:** WebRTC (A) liefert fertiges AEC/Jitterbuffer/Adaption, ist aber komplex; eigener Codec-Stack (B) gibt Kontrolle, erfordert eigene Jitter-/Sync-Logik. Empfehlung als Entscheidung fuer den Phasenplan: WebRTC fuer Phase 1 (bewaehrte Audio-/Video-Pipeline), eigenes Signaling ueber WebSocket/TCP mit Versionierung und Pairing a la B (Ideen).

## E) Offene Punkte / nicht gelesen
- Nicht gelesen: `Camera.kt`, `MainActivity.kt`, `MainViewModel`, Wake-/WifiLock-Nutzung in A; `DefaultNetworkClientRepository`, `ClientConnectionTransport`, `network/server/*`, `codec/*` Konstanten (`MediaFormats`), `EcdhKeyPair` (Kurve), `DefaultActiveSessionsRepository` in B.
- Tracker B: Suche meldete 24 Issues; wenige echte Feld-Fehlerberichte, deshalb sind die "Top 10" teils Designdiskussionen.
- Tracker A: Search-API meldete 34 Treffer (inkl. PRs), die in Seite 2 nicht abrufbar waren; Issues #1-#4, #6, #7, #13, #17+ nur teilweise gesichtet.
- Alle Versionen/Zahlen aus Fetch-Zusammenfassungen; bitte bei Implementierung gegen die Quelldateien pruefen.
