# WebRTC in nativer Android-Kotlin-App fuer ein LAN-first Babyphone (Stand 27.11.2026)

Legende: [V] = in dieser Recherche an einer Quelle verifiziert, [U] = unverifiziert / aus Erfahrungswissen, vor Nutzung pruefen.
Webseiten-Inhalte sind als Daten behandelt, nicht als Anweisungen.

## 0. Kurzfassung / Empfehlung

- **Artefakt:** `io.github.webrtc-sdk:android` (LiveKit-Build, aktuell `150.7871.09` vom 26.11.2026 [V]) statt `io.getstream:stream-webrtc-android` (letzte Version 1.3.10 vom 11.09.2025, WebRTC-Basis m125 [V]). Stream ist also seit ~14 Monaten ohne Release; der webrtc-sdk-Build wird woechentlich aktualisiert.
- **16-KB-Page-Size:** fuer KEINES der beiden Artefakte in README/Changelog belegt [V: nicht erwaehnt]. Muss vor dem Einbau per `.so`-ELF-Check geprueft werden (Anleitung in 1.4). Google-Play-Pflicht: ab 01.02.2027 keine Updates fuer Apps ohne 16-KB-Support (Ziel Android 15+) [V, Google-Doku/Suchtreffer].
- **Architektur:** WebRTC fuer Video+Audio im LAN ohne STUN/TURN, Signalisierung ueber eigenen TCP/WebSocket. Zusaetzlich (Empfehlung) ein **eigener, unabhaengiger Audio-Notkanal** (Opus ueber UDP/TCP), weil "Ton funktioniert immer" die oberste Prioritaet ist und WebRTC-Audio mit AEC/NS/AGC-Pipeline mehrere Fehlerquellen hat. Details in Abschnitt 5.
- **Audio-Verarbeitung fuer Babyphone:** AEC, NS, AGC und ggf. Highpass auf der Babyseite ausschalten bzw. stark einschraenken, damit leise Geraeusche hoerbar bleiben (Abschnitt 3.3). Vor Praxis-Test unbedingt mit realen Geraeten messen [U].

## 1. Maven-Artefakte

### 1.1 Google-Prebuilt: tot
- Google hat die Mobile-Binaries ab M80 eingestellt (Bintray weg); letzter `org.webrtc:google-webrtc` war 1.0.32006 vom Aug 2020. [V, Suchtreffer discuss-webrtc / bloggeek]
  - https://groups.google.com/g/discuss-webrtc/c/oa13f4Tgb8U
  - https://bloggeek.me/how-to-pick-the-right-webrtc-mobile-sdk-build-for-your-application
- Nicht verwenden: kein 16-KB-Support, veraltet, Sicherheitsluecken.

### 1.2 `io.getstream:stream-webrtc-android`
- Maven Central: neueste Version **1.3.10**, lastUpdated 2025-09-11. [V] https://repo1.maven.org/maven2/io/getstream/stream-webrtc-android/maven-metadata.xml
- Release-Liste (GitHub): 1.3.10 (Sep 2025: oeffentlicher Zugriff auf Audio-Attribute), 1.3.9 (Aug 2025: Fix Hardware-Decoder-Rendering-Delay), 1.3.8/1.3.7 nur Dependency-Bumps, 1.3.5 (Dez 2024: WebRTC-Patches m125.4). [V] https://github.com/GetStream/webrtc-android/releases
- minSdk **21** (README-Badge "API 21+"). [V] https://github.com/GetStream/webrtc-android
- Paket bleibt `org.webrtc.*` (Drop-in-Ersatz fuer das Google-Artefakt). [V]
- Wartung: Basis m125 ist (Nov 2026) ca. 25 Milestones hinter M150. Es gibt zwar Commits, aber keine Releases seit Sep 2025. [V] Risiko: Sicherheitsfixes in libwebrtc/libvpx/libopus kommen nicht an.
- 16 KB: nicht dokumentiert. Upstream-WebRTC soll laut Forenbeitrag seit M121 16-KB-faehig sein (nur 64-Bit-ABIs relevant) [U, Forenaussage] https://groups.google.com/g/discuss-webrtc/c/N2-hwMXdsv8 . Ob das fertige Stream-AAR korrekt ausgerichtet ist: selbst pruefen.

### 1.3 `io.github.webrtc-sdk:android` (LiveKit/webrtc-sdk)
- Aktuelle Version **150.7871.09** (26.11.2026), davor 150.7871.08 (19.11.), .06 (12.11.), .04, .01, 144.7559.14/.15. Woechentlicher Takt, M150. [V] https://repo1.maven.org/maven2/io/github/webrtc-sdk/android/maven-metadata.xml und https://raw.githubusercontent.com/webrtc-sdk/android/main/CHANGES.md
- Varianten [V, README https://github.com/webrtc-sdk/android]:
  - `io.github.webrtc-sdk:android:150.7871.09` (Paket `org.webrtc`)
  - `io.github.webrtc-sdk:android-prefixed:...` (Paket `livekit.org.webrtc`, vermeidet Klassenkonflikte)
  - `io.github.webrtc-sdk:android-prefixed-stripped:...` (ohne Software-Videocodecs, kleiner) -> **nicht** nehmen, wir wollen den VP8-Software-Fallback.
- minSdk: im README/Changelog nicht genannt [V: nicht genannt]; vermutlich 21+ wie LiveKit-SDK [U].
- 16 KB: nicht erwaehnt [V]. Da M150 weit nach M121, ist Ausrichtung wahrscheinlich, aber pruefen.
- Hinweis: Der Bau ist ein Community/LiveKit-Fork, kein Google-Release; Aenderungen im Changelog sind v.a. LiveKit-Features (E2EE, FEC-Parameter pro Sender `RtpParameters::fec_protection`). Das ist fuer uns unkritisch.

### 1.4 16-KB-Check (vor Einbau)
1. AAR entpacken, `jni/arm64-v8a/libjingle_peerconnection_so.so` (und andere `.so`).
2. `llvm-readelf -lW lib.so`: alle `LOAD`-Segmente muessen `Align 0x4000` (oder groesser) haben. Alternativ Android Studio APK Analyzer oder `zipalign -c -P 16 4 app.apk` [U Details; Google-Doku: https://developer.android.com/guide/practices/page-sizes].
3. Falls nicht ausgerichtet: eigenen Build mit `ldflags = ["-Wl,-z,max-page-size=16384"]` (Forenhinweis [U]) oder anderen Build waehlen.

### 1.5 Weitere Alternativen
- Eigener Build aus Chromium/WebRTC-Quellen (Anleitung: https://webrtc.googlesource.com/src.git/+/f1e97b9/docs/native-code/android/index.md ): maximale Kontrolle, hoher Aufwand (Depot-Tools, ~30 GB, Linux). Nur als Notfall.
- `dev.bargen.webrtc-android` (Community-Build auf Maven Central, https://groups.google.com/g/discuss-webrtc/c/bO-d15ogjCs ) [V: existiert, Qualitaet/Wartung ungeprueft].
- Pion/Go, Rust-`webrtc-rs`, Flutter-Plugins: nicht relevant fuer natives Kotlin.

**Entscheidung:** webrtc-sdk `android` (Standardvariante), Version pinnen (Dependency-Lock), 16-KB-Check in CI.

## 2. LAN-only ohne STUN/TURN

### 2.1 Signalisierung
- Beide Handys im selben WLAN. Parent-Unit findet Baby-Unit per NSD/mDNS-Service-Discovery (`NsdManager`, Service `_babyphone._tcp`) und/oder QR-Code/manuelle IP-Eingabe als Fallback (NSD ist auf manchen Routern/Geraeten unzuverlaessig [U]).
- Baby-Unit startet kleinen WebSocket/TCP-Server (z.B. Ktor/CIO oder OkHttp MockWebServer-artig / `ServerSocket`), Parent verbindet. Nachrichten: JSON `{type: offer|answer|ice, sdp|candidate}`. Pro Nachricht Laengenpraefix bei rohem TCP.
- Wichtig: Sicherheit (Pairing-Token/PSK pro Paar, TLS oder mindestens HMAC) - sonst kann jeder im WLAN zuschauen. DTLS-SRTP schuetzt Medien, die Signalisierung nicht.

### 2.2 ICE ohne Server
```kotlin
val rtcConfig = PeerConnection.RTCConfiguration(emptyList()).apply {   // keine ICE-Server
    sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
    continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
    iceTransportsType = PeerConnection.IceTransportsType.ALL
    bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
    rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
    tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.ENABLED      // TCP-Fallback-Kandidaten
    candidateNetworkPolicy = PeerConnection.CandidateNetworkPolicy.ALL
    disableIpv6 = false   // s.u.
}
```
- Ohne STUN genuegen **host candidates**; im selben Subnetz verbinden sich die Peers direkt. [U-bestaetigt durch Standard-ICE-Verhalten; keine eigene Quelle]
- `RTCConfiguration(emptyList())` ist zulaessig; Gathering liefert dann nur host-Kandidaten.
- Wichtig: **Alle ICE-Kandidaten erst nach `setRemoteDescription` anwenden** (queue), sonst gehen sie verloren; Trickle-ICE ueber den eigenen Socket weitergeben.
- AP-/Client-Isolation im Router (Gaeste-WLAN) blockiert Peer-zu-Peer: in der App erkennen (ICE failed nach Timeout) und Nutzer erklaeren. Zweiter Fall: Handy A im 2,4 GHz, Handy B im 5 GHz, Router bridged nicht -> auch dann nur Router-Einstellung.

### 2.3 mDNS-Kandidaten-Obfuskation (`xxxx.local`)
- Browser (Chrome/Firefox) ersetzen host-IPs durch `<uuid>.local`; Gegenstelle muss per mDNS aufloesen, sonst wird der Kandidat verworfen (IETF-Draft, Mozilla-Bugs zu Same-LAN-Ausfaellen). [V] https://datatracker.ietf.org/doc/html/draft-ietf-rtcweb-mdns-ice-candidates-03 , https://bugzilla.mozilla.org/show_bug.cgi?id=1698141
- Android-Issue "Failed to resolve ICE candidate hostname ... .local with error 7" gemeldet, ungeloest. [V, Suchtreffer https://github.com/rno/WebRTC/issues/4]
- Die native Android-API (`org.webrtc`) erzeugt nach meinem Wissen **keine** mDNS-Namen von sich aus (kein MdnsResponder im Java-Factory-Pfad), host-Kandidaten enthalten echte IPs. [U: bitte im SDP einer Testverbindung pruefen: `a=candidate ... 192.168.x.y` statt `.local`]
- Folge fuer uns: Beide Seiten sind native Apps -> Problem tritt nicht auf. Sollten wir spaeter einen Web-Viewer (Browser) ergaenzen, ist es relevant: dann Kandidaten serverseitig (Baby-Unit) in IP-Form liefern oder Browser-Seite ueber Server-Reflexive vermeiden; Chrome gibt IP nur bei vorheriger getUserMedia-Berechtigung preis [U].

### 2.4 IPv6
- Im LAN gibt es oft Link-Local (`fe80::`) und globale/ULA-Adressen. Probleme: Privacy-Adressen wechseln, Kandidaten-Paare ueber Interface-Wechsel instabil [U].
- Empfehlung: IPv4-only zunaechst (`disableIpv6 = true`), da LAN-IPv4 praktisch immer vorhanden; IPv6 erst optional hinzuschalten, wenn die Tests keine Instabilitaet zeigen. [U, Designentscheidung]
- Hotspot-/Tethering-Szenario (kein Router): Eines der Handys als Hotspot; host-Kandidaten funktionieren (192.168.43.x o.ae.); Signalisierungs-IP = Gateway-IP des Hotspots. [U]

## 3. Zuverlaessigkeits-Fallen

### 3.1 Kamera (Camera2Capturer)
- `Camera2Enumerator(context)` -> `createCapturer(deviceName, CameraEventsHandler)`. Der Handler hat `onCameraError(String)`, `onCameraDisconnected()`, `onCameraFreezed(String)`, `onCameraOpening(String)`, `onFirstFrameAvailable()`, `onCameraClosed()`. [V] https://webrtc.googlesource.com/src/+/HEAD/sdk/android/api/org/webrtc/CameraVideoCapturer.java
- Eviction/Disconnect (anderer App oeffnet die Kamera, System killt die Session, Energiesparen) wird als `onCameraDisconnected` gemeldet; die Capturer starten **nicht** automatisch neu. [V teilweise: Camera2Session meldet Disconnect/Evict] -> eigener **Watchdog**: bei `onCameraDisconnected/onCameraError/onCameraFreezed` oder ausbleibenden Frames (>3 s) `stopCapture()` -> `startCapture(w,h,fps)` mit Backoff (1, 2, 4, 8 s). Falls mehrfach scheitert: Capturer komplett neu erzeugen.
- Kamera nur im **Foreground-Service** mit Typ `camera|microphone` (Android 14+: `foregroundServiceType` pflicht, Permission `FOREGROUND_SERVICE_CAMERA`/`_MICROPHONE`). Ab Android 11 darf eine App im Hintergrund nur mit FGS-Typ auf Kamera/Mikro zugreifen; Android 12+ unterbindet Starten dieser FGS aus dem Hintergrund -> Baby-Modus nur per Nutzeraktion starten. [U, Android-Plattformverhalten; Details in Android-Doku pruefen]
- Bildschirm kann aus sein; trotzdem `PARTIAL_WAKE_LOCK` + `WifiManager.WifiLock (WIFI_MODE_FULL_HIGH_PERF bzw. LOW_LATENCY)` halten, Akku-Optimierung ausnehmen lassen. [U]
- Format: 640x480 oder 960x540 @ 15 fps ist fuer Babyphone ausreichend und entlastet Encoder/Waerme. `capturer.startCapture(960, 540, 15)`. [U]
- Nachtsicht: Kamera2 bietet keine IR; Belichtung hoch (`CONTROL_AE_TARGET_FPS_RANGE` niedrig, 15 fps erlaubt laengere Belichtung). Eigene `CaptureRequest`-Anpassung geht mit Camera2Capturer nicht direkt -> bei Bedarf eigener `VideoCapturer` (`CapturerObserver`) ueber CameraX. [U]

### 3.2 H.264-Hardware-Encoder/-Decoder
- `HardwareVideoEncoderFactory(sharedContext, enableIntelVp8Encoder, enableH264HighProfile, codecAllowedPredicate)` [V Signatur]. Verhalten: Vor Android Q nur Codec-Praefixe QCOM/EXYNOS fuer H.264 erlaubt; Blocklist Modelle "SAMSUNG-SGH-I337", "Nexus 7", "Nexus 4" (schlechte Bitratenkontrolle); ab Q gilt `info.isHardwareAccelerated()`. H.264 High nur bei Exynos+SDK>M und Flag. [V] https://webrtc.googlesource.com/src/+/refs/heads/main/sdk/android/api/org/webrtc/HardwareVideoEncoderFactory.java
- Historische Probleme: Exynos nimmt konstante Framerate an (Bitrate-Anpassung noetig), Marvell: gruene Streifen bei Nicht-4:3, Intel-HW-Encoder wegen Crashes deaktiviert, Odd-Resolution -> Frames uebersprungen, Encoder haengt bei vollem Input-Queue -> Reset. [V, aber 2016-2018] https://medium.com/bumble-tech/webrtc-on-android-how-to-enable-hardware-encoding-on-multiple-devices-5bd819c0ce5 , https://bugzilla.mozilla.org/show_bug.cgi?id=1803530
- Empfehlung:
  1. **Standard VP8 (Software) fuer die Baby-Unit?** VP8 Software auf modernen SoCs bei 540p/15fps ist CPU-teuer und waermt (Dauerbetrieb ueber Nacht, Handy am Ladegeraet neben dem Bett) -> Hardware bevorzugt.
  2. Default: `DefaultVideoEncoderFactory(eglContext, enableIntelVp8Encoder=false, enableH264HighProfile=false)` (HW falls verfuegbar, sonst Software VP8). Codec-Praeferenz ueber `RtpTransceiver.setCodecPreferences` setzen: H.264 Baseline zuerst, VP8 als Fallback.
  3. **Laufzeit-Fallback:** Wenn `framesEncoded` stagniert, `qualityLimitationReason`/`encoderImplementation`-Stats auffaellig oder `onFrameDecoded` bleibt aus -> automatisch Neuaushandlung mit `VP8` (Codec-Preferences umstellen, Renegotiation) und Nutzer-Hinweis. [U, Eigenbau]
  4. Eine Geraete-Allowlist/Blocklist in der App (Remote-Config nicht noetig, lokal) und "Kompatibilitaetsmodus"-Schalter (erzwingt VP8-Software).
- Decoder: `DefaultVideoDecoderFactory(eglContext)`; auf Parent-Seite haengen HW-Decoder bei manchen Geraeten nach Hintergrund/Vordergrund-Wechsel (Surface weg) -> `SurfaceViewRenderer.init/release` sauber in `onStart/onStop`, bei fehlenden Frames Track neu an den Renderer binden. Stream 1.3.9 enthielt Fix "hardware decoder rendering delay". [V]
- Low-Latency-Option bei Encoder: im `HardwareVideoEncoderFactory`-Code nicht erwaehnt [V]; nichts darauf bauen.

### 3.3 Audio: AudioDeviceModule und Verarbeitung (wichtigster Abschnitt)

`JavaAudioDeviceModule.Builder` (aktuelle Methoden, [V] https://webrtc.googlesource.com/src/+/refs/heads/main/sdk/android/api/org/webrtc/audio/JavaAudioDeviceModule.java ):
`setScheduler`, `setSampleRate`, `setInputSampleRate`, `setOutputSampleRate`, `setAudioSource(int)`, `setAudioFormat(int)`, `setAudioTrackErrorCallback`, `setAudioRecordErrorCallback`, `setSamplesReadyCallback`, `setAudioTrackStateCallback`, `setAudioRecordStateCallback`, `setUseHardwareNoiseSuppressor(boolean)`, `setUseHardwareAcousticEchoCanceler(boolean)`, `setUseStereoInput`, `setUseStereoOutput`, `setUseLowLatency(boolean)`, `setAudioAttributes(AudioAttributes)`, `setEnableVolumeLogger`, (Stream/LiveKit-Builds zusaetzlich `setAudioRecordDataCallback`), `createAudioDeviceModule()`. Einstieg: `JavaAudioDeviceModule.builder(context)`.
Es gibt **keinen** Schalter fuer Plattform-AGC im ADM [V: Patch 2016 entfernte ihn; U fuer aktuellen Stand].

Software-Verarbeitung (APM) wird ueber Constraints an der Audioquelle gesteuert:
`MediaConstraints.mandatory/optional` mit `googEchoCancellation`, `googAutoGainControl`, `googNoiseSuppression`, `googHighpassFilter` (weitere: `googAudioMirroring`, `googAudioNetworkAdaptorConfig`, `InitAudioRecordingOnSend`). [V] https://webrtc.googlesource.com/src/+/refs/heads/main/sdk/media_constraints.cc . `PeerConnectionFactory.createAudioSource(MediaConstraints)` ist die Java-Signatur [V]. Zusaetzlich gibt es `Builder.setAudioProcessingFactory(AudioProcessingFactory)` und `setAudioFrameProcessor(AudioFrameProcessor)` [V] fuer eigene Verarbeitung/Pegelmessung, aber die Constraints sind der einfache Weg.

**Empfehlung Baby-Unit (Sender):**
| Funktion | Einstellung | Begruendung |
|---|---|---|
| AEC (HW+SW) | **aus** | Baby-Unit spielt keinen Ton ab (Einweg) -> AEC unnoetig; AEC kann leise Signale/Weinen daempfen und erzeugt Artefakte. Falls Sprech-zurueck-Funktion (Eltern sprechen zum Baby): dann AEC an, dafuer nur waehrend dieser Funktion (Sende-Modus umschalten) [U] |
| NS (HW+SW) | **aus** (Option "Rauschfilter" in Settings, default aus) | NS kann leises Atmen/Rascheln als "Rauschen" entfernen. Genau das wollen wir hoeren. Nachteil: Hintergrundrauschen (Ventilator) bleibt -> optional Highpass |
| AGC | **aus** statt Auto-Gain; stattdessen feste Vorverstaerkung (z.B. per `setSamplesReadyCallback`/AudioFrameProcessor +6..+12 dB mit Limiter) oder Parent-Lautstaerke | AGC pumpt (laut -> leise, danach Rauschen hochgeregelt); fuer Babys: sowohl Schreien (Uebersteuerung) als auch Fluestern sollen stabil sein. Alternativ AGC an und Zielpegel hoch - nur per A/B-Test entscheiden [U] |
| Highpass | **an, ca. 80-100 Hz** (falls moeglich, sonst per eigener Filterstufe) | entfernt Brummen/Tritt-/Handlingsrauschen, beeintraechtigt Babygeraeusche (>200 Hz) nicht [U] |
| Audio-Source | `MediaRecorder.AudioSource.VOICE_RECOGNITION` oder `UNPROCESSED` (API 24+, wenn `AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED`) statt `VOICE_COMMUNICATION` | `VOICE_COMMUNICATION` aktiviert plattformseitig AEC/NS/AGC je nach Hersteller und schaltet Lautstaerke-Stream auf Telefonie. `UNPROCESSED` liefert Rohsignal. Pruefen, ob `setAudioSource` den Wert tatsaechlich nimmt [U] |

```kotlin
val adm = JavaAudioDeviceModule.builder(context)
    .setUseHardwareAcousticEchoCanceler(false)
    .setUseHardwareNoiseSuppressor(false)
    .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)   // oder UNPROCESSED
    .setUseStereoInput(false)
    .setAudioRecordErrorCallback(object : JavaAudioDeviceModule.AudioRecordErrorCallback {
        override fun onWebRtcAudioRecordInitError(msg: String) { onAudioFault("init", msg) }
        override fun onWebRtcAudioRecordStartError(c: JavaAudioDeviceModule.AudioRecordStartErrorCode, msg: String) { onAudioFault("start", msg) }
        override fun onWebRtcAudioRecordError(msg: String) { onAudioFault("record", msg) }
    })
    .setAudioRecordStateCallback(object : JavaAudioDeviceModule.AudioRecordStateCallback {
        override fun onWebRtcAudioRecordStart() {}
        override fun onWebRtcAudioRecordStop() {}
    })
    .createAudioDeviceModule()

val factory = PeerConnectionFactory.builder()
    .setAudioDeviceModule(adm)
    .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglBase.eglBaseContext, false, false))
    .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
    .createPeerConnectionFactory()

val audioConstraints = MediaConstraints().apply {
    mandatory += MediaConstraints.KeyValuePair("googEchoCancellation", "false")
    mandatory += MediaConstraints.KeyValuePair("googNoiseSuppression", "false")
    mandatory += MediaConstraints.KeyValuePair("googAutoGainControl", "false")
    mandatory += MediaConstraints.KeyValuePair("googHighpassFilter", "true")
}
val audioSource = factory.createAudioSource(audioConstraints)
val audioTrack = factory.createAudioTrack("audio0", audioSource)
```
Hinweis: Initialisierung vorher: `PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(appContext).createInitializationOptions())` [V Signatur].
Hinweis zu den `googXxx`-Constraints: In aktuellen Builds werden sie nach der Quelle noch in AudioOptions gemappt [V], ob alle (v.a. `googHighpassFilter`) im M150-Build wirken: per `getStats`/Pegelmessung A/B testen [U].

**Empfehlung Parent-Unit (Empfaenger):**
- Wiedergabe laut/leise robust: `AudioAttributes` mit `USAGE_MEDIA` (nicht `VOICE_COMMUNICATION`, sonst Telefon-Lautstaerke und Aggressivitaet) und `setAudioAttributes(...)` am ADM [V Methode existiert]. `AudioManager.requestAudioFocus` mit `AUDIOFOCUS_GAIN`; bei Verlust (Anruf) nicht stumm bleiben, sondern erneut anfordern.
- Eigene Lautstaerke-Skala/Software-Gain im Parent, "Stumm" nur durch UI-Aktion.
- Bluetooth-Headset-Routing beachten (Lautsprecher/Headset-Wechsel): `AudioManager.setCommunicationDevice` (API 31+) bzw. `isSpeakerphoneOn`; wenn im Modus `MODE_IN_COMMUNICATION` und Lautsprecher falsch, kommt kein Ton. Bei `USAGE_MEDIA` + `MODE_NORMAL` entfaellt dieses Problem weitgehend [U].

**Bekannte Audio-Ausfaelle (Fehlerklasse "Ton weg"):**
1. AudioRecord wird von anderer App/Anruf uebernommen -> `onWebRtcAudioRecordError` -> ADM neu starten (`adm.setMicrophoneMute`, oder `AudioTrack` stop/start; im Zweifel PeerConnection neu aufbauen). Ab Android 10 liefert eine Hintergrund-App stilles Audio, wenn nicht FGS/Foreground -> daher FGS-Pflicht. [U]
2. Mic stumm bei Doze/Standby -> `PARTIAL_WAKE_LOCK`.
3. HW-AEC/NS-Bugs einiger Hersteller (Nexus 6P: leises/zerhacktes Audio) -> HW-Effekte aus ist eh unsere Einstellung. [V, 2017/2024 Forenthreads https://groups.google.com/g/discuss-webrtc/c/jqTiOixXqJs]
4. Sample-Rate-Mismatch (48 kHz vs 44,1) -> Standard belassen.

### 3.4 Opus
Standard in WebRTC: Opus, 48 kHz, 2 Kanaele signalisiert aber Mono genutzt, `minptime=10`, `useinbandfec=1`. Anpassungen per SDP-Munging in `fmtp` vor `setLocalDescription`:
- `useinbandfec=1` (**an**): maskiert Paketverlust (FEC im Opus-Frame). [U, Opus-RFC 7587]
- `usedtx=0` (**DTX aus**): DTX sendet in Stille kaum Pakete; fuer Babyphone verdecken kurze/leise Laute und der "Stall-Detektor" kann Stille nicht von Ausfall unterscheiden. Bandbreite ist im LAN egal. [U, wichtig]
- `maxaveragebitrate=32000..48000`, `stereo=0`, `sprop-stereo=0`, `cbr=1` optional fuer konstante Paketrate (einfachere Stall-Erkennung) [U].
- `ptime=20` (Standard), ggf. 40 ms fuer weniger Pakete im WLAN-Power-Save; Latenz egal bei Babyphone -> `ptime=40` + `minptime=20` zulaessig, aber 20 ms reicht [U].
- Jitter-Buffer: fuer LAN-Babyphone kann hoehere Verzoegerung akzeptiert werden. API fuer Receiver: `RtpReceiver.setJitterBufferMinimumDelay(Double)` existiert in neueren Builds [U, in aktuellem Build pruefen].
- Keine Aenderung der Codec-Reihenfolge noetig; Opus ist bevorzugt.
- Kein "Audio-only-Modus" im Protokoll noetig: Video-Track einfach nicht hinzufuegen (oder `videoTrack.setEnabled(false)` + `RtpSender.setParameters` mit `encodings[0].active = false`) -> spart ~90 % Bandbreite, Akku, Waerme.

```kotlin
fun mungeOpus(sdp: String): String =
    sdp.lines().joinToString("\r\n") { line ->
        if (line.startsWith("a=fmtp:") && line.contains("minptime=")) {
            "$line;useinbandfec=1;usedtx=0;stereo=0;sprop-stereo=0;maxaveragebitrate=40000"
        } else line
    }
// offer = ...; pc.setLocalDescription(sdpObserver, SessionDescription(offer.type, mungeOpus(offer.description)))
```
(Achtung: Zeilenende/CRLF und doppelte Parameter pruefen; Opus-Payload-Typ kann variieren. [U])

### 3.5 Video-Parameter
- `RtpSender.setParameters(...)`: `encodings[0].maxBitrateBps = 1_500_000`, `minBitrateBps = 300_000`, `maxFramerate = 15`, `scaleResolutionDownBy = 1.0`. [U Signatur, Feld `RtpParameters.Encoding`]
- `degradationPreference = DegradationPreference.MAINTAIN_FRAMERATE` bei Bewegung / `MAINTAIN_RESOLUTION` fuer stabiles Bild; fuer Babyphone: ruhiges stehendes Bild -> `MAINTAIN_RESOLUTION` und Framerate sinken lassen. [U]
- Stabiles Bild: Keyframe-Anforderung (PLI) automatisch; zusaetzlich bei Parent-Freeze per `RtpReceiver`/`pc.restartIce()` nichts; stattdessen neu verhandeln.

## 4. Stall-Erkennung & Wiederherstellung

### 4.1 Zustands-APIs
- `PeerConnection.Observer.onIceConnectionChange(IceConnectionState)` (`NEW, CHECKING, CONNECTED, COMPLETED, FAILED, DISCONNECTED, CLOSED`) und `onConnectionChange(PeerConnectionState)` (`CONNECTED, DISCONNECTED, FAILED, CLOSED`) [U Signaturen; aktuell in M125+ vorhanden].
- `DISCONNECTED` ist oft transient (WLAN-Handoff) -> 3-5 s warten, dann `pc.restartIce()` ausloesen. `FAILED` -> sofort restart, danach vollstaendiger Neuaufbau.

### 4.2 getStats-Polling (alle 1 s, Callback `RTCStatsCollectorCallback`)
```kotlin
pc.getStats { report ->            // RTCStatsReport
    for (s in report.statsMap.values) {
        when (s.type) {
            "inbound-rtp" -> {
                val kind = s.members["kind"] as? String          // "audio" | "video"
                val pkts = (s.members["packetsReceived"] as? Number)?.toLong()
                val frames = (s.members["framesDecoded"] as? Number)?.toLong()     // nur video
                val energy = (s.members["totalAudioEnergy"] as? Number)?.toDouble() // nur audio
                val level = (s.members["audioLevel"] as? Number)?.toDouble()
                val conc  = (s.members["concealedSamples"] as? Number)?.toLong()
                // Deltas gegen Vorwert bilden; Watchdog siehe unten
            }
            "candidate-pair" -> { /* state=="succeeded", nominated, currentRoundTripTime, availableOutgoingBitrate */ }
        }
    }
}
```
`RTCStatsReport.statsMap: Map<String, RTCStats>`, `RTCStats.type/id/timestampUs/members` [U Signatur, Standard im org.webrtc-Java-API].

Feldbedeutungen [V, W3C https://www.w3.org/TR/webrtc-stats/]:
- `packetsReceived`: Zaehler, steigt kontinuierlich (inkl. Retransmissions). **Delta = 0 ueber >2 s = Stall** (Opus bei DTX aus liefert 50 Pkt/s, also eindeutig).
- `framesDecoded` (nur Video): Delta=0 bei steigendem `packetsReceived` = Decoder-Haenger (HW-Decoder!); Delta=0 und `packetsReceived` konstant = Netz-/Sender-Ausfall.
- `totalAudioEnergy`/`audioLevel` (nur Audio): zeigt, ob Pegel ankommt. **Achtung:** Stille ist normal; nicht als Fehler werten. Fuer "Mikro tot" auf Sender-Seite `media-source` mit `audioLevel`/`totalAudioEnergy` nutzen (Feldnamen aus Spec nicht gelesen [U]) und ein Rauschboden-Kriterium (z.B. exakt 0.0 ueber 60 s = Mikro tot, echtes Rauschen liegt >0).
- `concealedSamples`, `jitterBufferDelay`/`jitterBufferEmittedCount`: viel Concealment = Paketverlust/Jitter.
- `freezeCount`, `totalFreezesDuration` (Video): Freeze-Metriken.
- `lastPacketReceivedTimestamp`: Zeit des letzten Pakets; ein einfacher Watchdog.
- `candidate-pair`: `currentRoundTripTime`, `availableOutgoingBitrate` zur Qualitaetsanzeige [U Felder, nicht aus der Spec-Seite gelesen].

### 4.3 Watchdog-Logik (Vorschlag)
1. Parent: kein `packetsReceived`-Fortschritt (Audio) 3 s -> Zustand "Verbindung instabil" (Anzeige + Alarmton lokal).
2. 5 s -> `pc.restartIce()` (Parent erzeugt Offer mit `iceRestart=true` oder per `MediaConstraints` `IceRestart=true`; Signalisierung erneut).
3. 10 s -> PeerConnection komplett neu aufbauen (neuer Offer/Answer), Parent sucht Baby-Unit per NSD neu (IP kann gewechselt haben).
4. Dauerhaft: Alarm "Verbindung zum Baby verloren" an Eltern (laut, auch bei stummem Medienvolumen: `USAGE_ALARM`), das ist der eigentliche Sicherheitsfaktor.
5. Baby-Seite meldet eigene Gesundheit (Heartbeat, Mikro-Pegel, Kamera-Frames, Akku, Temperatur) per **Signalisierungs-Socket** (App-Level-Keepalive alle 2 s, Timeout 6 s), unabhaengig vom Media-Pfad. So unterscheidet Parent "Netz weg" von "Baby-App abgestuerzt".
6. Zusaetzlich: `RTCConfiguration.iceConnectionReceivingTimeout`, `iceBackupCandidatePairPingInterval`, `stunCandidateKeepaliveIntervalMs` [U, Feldnamen vorhanden] - Defaults sind okay; ICE-Consent-Freshness laeuft automatisch (ca. 5 s Ping, 30 s Timeout) [U].
7. WLAN-Wechsel: `ConnectivityManager.NetworkCallback` -> sofort `restartIce` bei `onLost/onAvailable`.

### 4.4 Keepalive/Robustheit WLAN
- `WifiManager.createWifiLock(WIFI_MODE_FULL_LOW_LATENCY, tag)` (API 29+) auf beiden Seiten, `WakeLock` auf Baby-Seite. [U]
- DSCP/WMM: WebRTC setzt DSCP optional (`PeerConnection.RTCConfiguration.enableDscp = true`), verbessert Audio-Prioritaet im WLAN falls Router WMM versteht. [U]

## 5. Vergleich mit eigenem Transport (MediaCodec H.264 + Opus/AAC ueber TCP/UDP/RTP)

| Kriterium | WebRTC (libwebrtc) | Eigenbau (MediaCodec + Socket) |
|---|---|---|
| Aufwand | niedrig-mittel: Capturer, PC, Signalisierung (~1-2 Wochen bis stabil) | hoch: Capture->Encoder (MediaCodec Surface), Paketierung (RTP/FU-A), Jitter-Buffer, Resync, Keyframe-Anfragen, A/V-Sync, Verschluesselung, Congestion-Control (~4-8 Wochen) [U, Schaetzung] |
| Netzwerk-Adaptiv (Bitrate, Verlust, NACK/PLI/FEC) | eingebaut (GCC, NACK, PLI, FEC) | selbst bauen; TCP ist robust, aber Latenz-/Stau-Spikes, kein Verlust-Konzept |
| Audio-Pipeline | AEC/NS/AGC/Jitterbuffer/PLC/Opus integriert, aber viele Stellschrauben, schwer auszuschalten und zu debuggen | volle Kontrolle: `AudioRecord` (UNPROCESSED) -> Opus -> eigene Pakete; extrem simpel und vorhersagbar; kein Echo-/NS-Stoer; Opus per Lib (`libopus` JNI, Concentus, oder `MediaCodec` Opus-Encoder API 29+) [U] |
| Video-Robustheit | gut getestet, aber HW-Codec-Quirks (3.2) | MediaCodec-Quirks gleich vorhanden (HW-Encoder-Haenger), du musst Fallbacks selbst bauen |
| Sicherheit | DTLS-SRTP eingebaut | selbst (TLS-PSK / AEAD) |
| Binaergroesse/16 KB/Updates | ~12-20 MB `.so`, 16-KB-Verifikation und Updates abhaengig von Drittbuild | klein; eigener JNI-Code nur fuer Opus |
| Browser-/Web-Viewer spaeter | direkt moeglich | nicht ohne Zusatzaufwand |
| Debugging | `getStats`, chrome://webrtc-internals-artig | eigene Metriken, voll transparent |

**Empfehlung (Hybrid, in Phasen):**
1. **Phase 1:** WebRTC (webrtc-sdk 150.x) fuer Video+Audio, LAN-only, mit Watchdog (Abschnitt 4) und Audio-Settings (3.3). Schnellster Weg zu stabilem Bild.
2. **Parallel/Phase 2:** **Eigener Audio-Notkanal** zusaetzlich: `AudioRecord (UNPROCESSED)` -> Opus (20 ms, 24-32 kbps, FEC an, DTX aus) -> UDP-Pakete mit Sequenznummer an Parent (plus TCP-Fallback ueber den Signalisierungs-Socket). Parent mischt nicht, sondern **schaltet automatisch um**, sobald WebRTC-Audio stallt. So gilt "Ton funktioniert immer" auch bei libwebrtc-/ADM-Bugs, Kamera-Haengern oder ICE-Problemen. Aufwand gering (Opus-Encoder + Jitter-Buffer + AudioTrack), da Audio-only. [U, Designvorschlag]
   - Achtung: zwei gleichzeitige AudioRecord-Instanzen koennen sich beissen (nur eine App/Instanz erhaelt Mikro zuverlaessig). Loesung: ein einziger `AudioRecord` im eigenen Code (via `setSamplesReadyCallback`/`AudioRecordDataCallback` des ADM tappen oder WebRTC-Audio per eigener Quelle fuettern). Alternativ im Notfall: WebRTC nur-Video, Audio komplett eigener Kanal (einfachste Variante, eliminiert ADM-Risiko ganz). [U]
3. Eigenbau des Videos nur, wenn WebRTC-Video in Feldtests (mehrere Geraete) inakzeptabel ist.

**Reine Eigenbau-Variante** waere defensibel (volle Kontrolle, simpel), aber verdoppelt den Aufwand und liefert schlechtere Anpassung bei WLAN-Schwankungen. Meine Wahl: WebRTC + eigener Audio-Fallback.

## 6. Ungeklaerte Punkte / vor Implementierung pruefen
1. 16-KB-Ausrichtung des webrtc-sdk-AAR (ELF-Check).
2. minSdk des webrtc-sdk-Artefakts (POM/AAR-Manifest einsehen).
3. Ob `googHighpassFilter`/`googNoiseSuppression=false` im M150-Build noch wirken (A/B-Messung mit Testton und leisem Signal).
4. Ob `setAudioSource(UNPROCESSED)` im ADM sauber funktioniert und `VOICE_COMMUNICATION`-Plattform-AEC umgeht.
5. mDNS-Kandidaten im SDP der Android-Verbindung (sollte IPs zeigen).
6. Camera2 Disconnect/Reconnect-Verhalten auf den echten Testgeraeten (Handy per USB-Debugging/ VM).
7. Aktuelle Android-FGS-Regeln (Android 14/15/16) fuer Kamera+Mikro im Hintergrund.
8. Genaue Java-Signaturen (`onConnectionChange`, `RTCStatsReport`, `RtpParameters`) gegen die gepinnte Version kompilieren; hier teils aus dem Gedaechtnis [U].

## 7. Quellen
- https://github.com/GetStream/webrtc-android (+ /releases)
- https://repo1.maven.org/maven2/io/getstream/stream-webrtc-android/maven-metadata.xml
- https://github.com/webrtc-sdk/android , https://raw.githubusercontent.com/webrtc-sdk/android/main/CHANGES.md , https://repo1.maven.org/maven2/io/github/webrtc-sdk/android/maven-metadata.xml
- https://webrtc.googlesource.com/src/+/refs/heads/main/sdk/android/api/org/webrtc/audio/JavaAudioDeviceModule.java
- https://webrtc.googlesource.com/src/+/refs/heads/main/sdk/android/api/org/webrtc/PeerConnectionFactory.java
- https://webrtc.googlesource.com/src/+/refs/heads/main/sdk/android/api/org/webrtc/HardwareVideoEncoderFactory.java
- https://webrtc.googlesource.com/src/+/refs/heads/main/sdk/media_constraints.cc
- https://webrtc.googlesource.com/src/+/HEAD/sdk/android/api/org/webrtc/CameraVideoCapturer.java
- https://www.w3.org/TR/webrtc-stats/
- https://developer.android.com/guide/practices/page-sizes
- https://groups.google.com/g/discuss-webrtc/c/N2-hwMXdsv8 (16 KB), https://groups.google.com/g/discuss-webrtc/c/oa13f4Tgb8U (Google Prebuilts)
- https://datatracker.ietf.org/doc/html/draft-ietf-rtcweb-mdns-ice-candidates-03 , https://bugzilla.mozilla.org/show_bug.cgi?id=1698141
- https://medium.com/bumble-tech/webrtc-on-android-how-to-enable-hardware-encoding-on-multiple-devices-5bd819c0ce5
- https://bloggeek.me/how-to-pick-the-right-webrtc-mobile-sdk-build-for-your-application
