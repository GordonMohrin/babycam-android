# Zwei-Geraete-Test auf EINEM Windows-11-PC mit Android-Emulatoren

Stand: 2026-11-27. Host: Windows 11 Pro, Ryzen 5 5600X (12 Threads), 32 GB RAM, Emulator **37.2.13**, WHPX aktiv (`emulator -accel-check`: "WHPX(10.0.26300) is installed and usable"). Systemabbild `android-36 google_apis_playstore x86_64`.

Kennzeichnung: **[VERIFIZIERT]** = heute auf diesem PC ausprobiert. **[DOKU]** = in offizieller Doku gelesen (URL). **[UNVERIFIZIERT]** = Wissen/Suchergebnis, nicht geprueft.

---

## 0. Wichtigste Erkenntnisse (TL;DR)

1. **Kein TURN-Server, kein Port-Forwarding noetig.** Seit Emulator 36.5 haengen alle Emulator-Instanzen auf demselben Host an einem *gemeinsamen virtuellen WLAN* (`wlan0`, 10.0.2.16, 10.0.2.17, ...). Das ist der Standard in 37.2.13. **[VERIFIZIERT]**: zwei Emulatoren bekamen `10.0.2.17` und `10.0.2.16`, **ICMP-Ping, TCP und UDP gehen direkt von A nach B** (RTT ~2-5 ms). Damit sehen sich auch WebRTC-Host-Kandidaten direkt. Die alte Redir-Methode (Abschnitt 2b) und TURN (Abschnitt 3) sind nur noch Fallback. Quelle: https://developer.android.com/studio/run/emulator-networking-interconnect , https://developer.android.com/studio/run/emulator-networking-address
2. **Headless klappt** (`-no-window`): Bootet, `adb`, `screencap`, `uiautomator dump`, Kamera-App mit Virtual-Scene-Kamera laufen. **[VERIFIZIERT]**
3. **Ton ist der heikle Teil:** Ohne `-allow-host-audio` liefert der Emulator Stille (Nullen) als Mikrofon. Fuer Tests daher eine **App-interne Test-Tonquelle** (Sinus/Beep) einbauen, nicht auf Host-Mikro verlassen. Emulator kann Audio-Pfad nur grob pruefen. Siehe Abschnitt 5.
4. **Netzwerk-Drosselung (`-netspeed/-netdelay`, `network delay/speed`) wirkt NUR auf Ethernet/Cellular, nicht auf das neue Emulator-WLAN** **[DOKU]**. Fuer Verbindungsabbrueche nutzt man `svc wifi disable/enable` (verifiziert). Fuer Paketverlust/Jitter: In-App-Fault-Injection oder Host-Proxy (Abschnitt 6).
5. **Es hing zusaetzlich ein echtes Handy am PC:** `adb devices -l` zeigte `89WX0HX69 device model:Pixel_3` (autorisiert). Bei zwei Emulatoren + Handy immer `adb -s <serial>` benutzen.

---

## 1. Zwei Emulator-Instanzen gleichzeitig

### 1a. Voraussetzungen (WHPX)
- Windows empfiehlt **Windows Hypervisor Platform (WHPX)**; AEHD (Android Emulator Hypervisor Driver) wird am **31.12.2026 eingestellt**. HAXM ist raus. **[DOKU]** https://developer.android.com/studio/run/emulator-acceleration
- Pruefen: `emulator -accel-check` -> hier `WHPX(10.0.26300) is installed and usable.` **[VERIFIZIERT]**
- Mehrere Instanzen sind vorgesehen: Konsolen-Ports 5554..5682 (Paare console/adb), "64 concurrent virtual devices". `-port 5554` / `-port 5556` (gerade Zahl!). **[DOKU]** https://developer.android.com/studio/run/emulator-commandline

### 1b. Zweite AVD (empfohlen) vs. `-read-only`
- `-read-only`: "allow running multiple instances of emulators on the same AVD, but cannot save snapshot" (`emulator -help`). **[VERIFIZIERT als Hilfetext]**, selbst **nicht** getestet. Risiko: gleiche AVD = gleiche WLAN-MAC; die Hilfe nennt `-wifi-mac-address` fuer genau diesen Fall (read-only + Snapshot). **[UNVERIFIZIERT]**, ob zwei Read-only-Instanzen im geteilten WLAN saubere unterschiedliche IPs bekommen.
- **Empfehlung: zwei getrennte AVDs** (sauber, jede mit eigenem Zustand/Berechtigungen, eigene MAC).

avdmanager braucht JAVA_HOME. Auf diesem PC liegt ein JDK unter `C:\Users\admin\.jdks\jdk-17.0.20.1+1` (keins im PATH). **[VERIFIZIERT]**

```powershell
$sdk="$env:LOCALAPPDATA\Android\Sdk"
$env:JAVA_HOME="$env:USERPROFILE\.jdks\jdk-17.0.20.1+1"; $env:ANDROID_HOME=$sdk
foreach($n in 'bm_a','bm_b'){
  "no" | & "$sdk\cmdline-tools\latest\bin\avdmanager.bat" create avd -n $n `
     -k "system-images;android-36;google_apis_playstore;x86_64" -d pixel_7 --force
  $c="$env:USERPROFILE\.android\avd\$n.avd\config.ini"
  (Get-Content $c) -replace '^hw.ramSize=.*','hw.ramSize=2048' | Set-Content $c
}
```
Die beiden AVDs **`bm_a` (Baby-Einheit) und `bm_b` (Eltern-Einheit)** wurden dabei angelegt (RAM 2048 MB, back camera `virtualscene`). Sie liegen jetzt in `C:\Users\admin\.android\avd\` und koennen weiterverwendet werden. (Hinweis: `hw.camera.front=emulated` wurde nachtraeglich doppelt angehaengt - config.ini bei Gelegenheit bereinigen; siehe Abschnitt 4.) **30.11.2026: bm_a und bm_b auf Gordons Wunsch gelöscht; bei Bedarf mit dem Skript oben neu anlegen.**

### 1c. Starten (headless)
```bash
E="$LOCALAPPDATA/Android/Sdk/emulator/emulator.exe"
"$E" -avd bm_a -port 5554 -no-window -no-audio -no-boot-anim -no-snapshot -gpu swangle_indirect &
"$E" -avd bm_b -port 5556 -no-window -no-audio -no-boot-anim -no-snapshot -gpu swangle_indirect &
adb -s emulator-5554 wait-for-device
until [ "$(adb -s emulator-5554 shell getprop sys.boot_completed | tr -d '\r')" = 1 ]; do sleep 3; done
```
**[VERIFIZIERT]**: beide booteten (Cold Boot, `-no-snapshot`) in unter ~2 Minuten, zwei Instanzen a 2 GB liefen parallel problemlos (Host 32 GB, 12 Threads).

Flag-Hinweise:
- `-gpu`: Die alten Modi `swiftshader_indirect`, `swangle_indirect`, `guest` sind **deprecated seit 36.4.9** **[DOKU]** https://developer.android.com/studio/run/emulator-acceleration . Aktuell gueltig: `auto|host|software|lavapipe|swiftshader|swangle` (`emulator -help-gpu`, **[VERIFIZIERT]**). Mein Start mit `swangle_indirect` wurde trotzdem akzeptiert und lief (wohl auf neuen Modus gemappt) - fuer die Zukunft **`-gpu swangle`** oder **`-gpu software`** nehmen. Mit WHPX-Host-GPU (`-gpu host`) hier nicht getestet.
- `-no-audio`: "Disables audio support" - **auch Mikrofon-Eingang**. Nur setzen, wenn Ton nicht Teil des Tests ist (siehe 5).
- `-no-boot-anim`: beschleunigt Boot. `-no-snapshot` = Cold Boot ohne Snapshot-Laden/-Speichern (deterministisch, aber langsamer; fuer Dauertests mit Snapshot schneller).
- `-memory 2048` ueberschreibt AVD (Bereich 1536..8192 MB). `-cores N` existiert zusaetzlich (nicht in der Doku-Tabelle gefunden, UNVERIFIZIERT).
- Wiederherstellung/Beenden: `adb -s emulator-5554 emu kill` **[VERIFIZIERT]**.
- `-report-console tcp:port` meldet den Konsolenport an ein Skript (fuer Automatisierung mit dynamischen Ports). **[DOKU]**

Kosten: Pro Instanz ~2 GB Gast-RAM + Host-Overhead; 2 Instanzen sind fuer diesen PC unkritisch.

---

## 2. Netzwerk zwischen den beiden Emulatoren

### 2a. Modus Emulator >= 36.5 (Standard, hier aktiv)  **[VERIFIZIERT + DOKU]**
- Beide Emulatoren sind im selben virtuellen WLAN: IPs 10.0.2.16, 10.0.2.17, ... Zuweisung nach Startreihenfolge (hier: `bm_b` -> .16, `bm_a` -> .17; Reihenfolge nicht fix, per Skript auslesen!).
- IP auslesen: `adb -s emulator-5554 shell ip addr show wlan0` (Doku) -> hier `10.0.2.17/24`.
- Es dauert nach Boot noch ~20-30 s, bis `wlan0` die IP hat (direkt nach `boot_completed` war nur `lo` da). Im Testskript auf IP warten. **[VERIFIZIERT]**
- Gemessen (B -> A): `ping` 0 % Verlust, 2-5 ms; **TCP** (`toybox nc -l -p 9000` auf A, `echo ... | toybox nc 10.0.2.17 9000` auf B) kam an; **UDP** (`nc -u -l -p 9101`) kam an. Auf dem Geraet ist `toybox nc` und `ping` vorhanden.
- Zurueck zum alten Modell: `emulator ... -feature -WiFiPacketStream` **[DOKU]**.
- Doku-Hinweis: Unter 36.5 "stability problems from the legacy stack, such as data loss and connection drops" sind behoben (Blog, https://android-developers.googleblog.com/2026/04/Test-Multi-Device-Interactions-with-the-Android-Emulator.html).
- Zusatzflags laut `emulator -help` (37.2.13): `-wifi-server-port <p>` / `-wifi-client-port <p>` ("Weiterleitung von WLAN-Verkehr von einem Emulator zum anderen", Hilfe: `-help-wifi-server-port`). Das ist die *aeltere* WLAN-Brueckenvariante (ein Server, ein Client, Reihenfolge egal, Client verbindet sich automatisch neu). Fuer uns nicht noetig, weil das Default-Sharing bereits funktioniert. **[VERIFIZIERT als Hilfetext, nicht ausprobiert]**
- Eigenes WLAN-SSID/Passwort fuer den simulierten AP: `-netsim-args="--wifi <SSID> <PASSWORD>"` (ab 36.5, **[DOKU]** https://developer.android.com/studio/run/emulator-networking-advanced). Pcap-Mitschnitt: `-netsim-args="--pcap"` (Wireshark).
- Wichtig: **Die Mobilfunk-/Ethernet-Drosselung gilt nicht fuer dieses WLAN** (`-netspeed`, `-netdelay`, `network speed/delay` "Ethernet and Cellular only"). **[DOKU]** https://developer.android.com/studio/run/emulator-console

### 2b. Fallback: Emulator < 36.5 (oder `-feature -WiFiPacketStream`): Redirection  **[DOKU]**
Jede Instanz sitzt hinter einem eigenen Router 10.0.2.0/24 und hat dort selbst 10.0.2.15; 10.0.2.2 = Host-Loopback, 10.0.2.3 = DNS, 10.0.2.1 = Gateway. (https://developer.android.com/studio/run/emulator-networking-address)

TCP-Server in A (Port 6000), TCP-Client in B:
```bash
# A lauscht in der App auf 0.0.0.0:6000 (bzw. 10.0.2.15:6000).
# Redirect: Host 127.0.0.1:5000 -> A:6000   (Konsole von A, Token aus %USERPROFILE%\.emulator_console_auth_token)
adb -s emulator-5554 emu redir add tcp:5000:6000     # "adb emu" nutzt die Konsole direkt, **[VERIFIZIERT: 'redir list' / 'network status' funktionieren via adb emu]**
# B verbindet sich mit 10.0.2.2:5000
```
- `redir add <tcp|udp>:<host-port>:<guest-port>`, `redir list`, `redir del tcp:5000`. UDP ist laut Doku zulaessig (`tcp` oder `udp`). Host-Ports < 1024 brauchen Admin, belegte Host-Ports gehen nicht.
- `adb forward tcp:5000 tcp:6000` geht auch, **aber nur TCP** (adb kennt kein UDP-Forward) und kann nur abgebaut werden, indem man den adb-Server stoppt (Doku sagt das fuer Redirection via adb). Siehe https://developer.android.com/studio/run/emulator-networking-interconnect
- Grenzen: Der Router beherrscht ausgehendes TCP/UDP; **ICMP/Ping und IGMP nicht** (https://developer.android.com/studio/run/emulator-networking-address). Eingehend nur ueber `redir`. Fuer WebRTC (viele UDP-Ports, dynamische Ephemeral-Ports) ist Redir unpraktisch -> dann besser TURN (Abschnitt 3).
- Fuer Umgang mit gerootetem Konsolenzugriff: Konsole nur auf localhost (5554-5585), Token-Auth (`auth <token>`). **[DOKU]**

---

## 3. WebRTC-Medien zwischen zwei Emulatoren

### Ergebnis fuer 37.2.13: Direkt-ICE sollte funktionieren  **[VERIFIZIERT auf Netzwerkebene, WebRTC selbst noch nicht getestet]**
Beide Emulatoren haben unterschiedliche, direkt erreichbare IPs (10.0.2.16/.17), UDP und TCP laufen. Damit sind **Host-Kandidaten ausreichend**; kein STUN/TURN noetig. Empfehlung:
- `RTCConfiguration.iceServers` leer lassen (reines LAN-Szenario ist ohnehin das Produktziel: "local Wi-Fi first").
- In der App ICE-Candidate-Typen und gewaehlten Pair loggen (`getStats()` -> `candidate-pair` mit `state=succeeded`, `nominated=true`, `localCandidateId` -> Typ `host`), damit der Test automatisch beweisen kann, dass der Direktpfad genutzt wurde.
- Wichtig: Die App darf **keine `10.0.2.15`/Loopback-Annahmen** machen und sollte alle Netzwerkinterfaces (wlan0) nutzen; WebRTC-Native-Android listet `wlan0` automatisch.

### Falls der Direktpfad nicht geht (aeltere Emulator-Version, oder `-WiFiPacketStream` deaktiviert)
Symptom: Beide melden Host-Kandidat `10.0.2.15` (oder .16 auf WLAN) -> gegenseitig nicht erreichbar, ICE `failed`. Das ist ein bekanntes Muster (z. B. https://janus.discourse.group/t/android-emulator-failed-to-ice/195 , https://groups.google.com/g/discuss-webrtc/c/MUPTrVwY05w — **UNVERIFIZIERT**, nur Titel/Suche gesichtet).
Optionen, einfach -> aufwendig:
1. **Lokaler TURN auf dem Host (Relay-only)**: Beide Emulatoren erreichen den Host unter `10.0.2.2`. `iceServers = turn:10.0.2.2:3478?transport=udp` (+ `transport=tcp`), `iceTransportPolicy = RELAY` im Test. Die Relay-Adresse, die der TURN dem Peer meldet, muss fuer BEIDE Emulatoren erreichbar sein (= `10.0.2.2` bzw. Host-IP, **nicht** 10.0.2.15/127.0.0.1) -> TURN-Option "relayed/public IP" auf `10.0.2.2` setzen (pion: `-public-ip`). **[UNVERIFIZIERT]**: ob Relay-Ports (Bereich z. B. 49152-65535 UDP) aus Sicht des Emulators ueber `10.0.2.2` erreichbar sind - sollte gehen, da ausgehendes UDP vom Emulator-Router unterstuetzt wird, nicht getestet. Stolperstein aus Foren: TURN-Session von `10.0.2.2` und Allocation-Timeouts (https://groups.google.com/g/turn-server-project-rfc5766-turn-server/c/lcsYxm9qvho , nur Suchsnippet).
   - **pion/turn** Beispiel-Server (Go): `cd examples/turn-server/simple; go build; ./simple -public-ip 10.0.2.2 -users user=pass -port 3478` (Flags `-users -realm -port -public-ip`). Windows: Go-Build ohne Admin moeglich; Repo bezeichnet sich als Bibliothek, nicht als Deploy-Binary (https://github.com/pion/turn , https://github.com/pion/turn/tree/master/examples). **[UNVERIFIZIERT, nicht gebaut]**
   - **coturn**: laeuft nativ nicht gut auf Windows; per WSL/Docker moeglich, dann aber Netzwerk-Mapping der Relay-Ports beachten (Docker Desktop auf Windows ist dafuer unbequem). **[UNVERIFIZIERT]**
   - **node-turn** (npm): konnte ich in der Suche nicht verifizieren - ggf. Alternative, README pruefen.
   - Empfehlung dann: **pion/turn simple** (eine Go-Binary, kein Admin, volle Kontrolle).
2. **ICE-TCP**: In libwebrtc fuer Android nur eingeschraenkt (TCP-Kandidaten werden passiv unterstuetzt, `PeerConnection.TcpCandidatePolicy`). Unterstuetzung/Zuverlaessigkeit nicht geprueft - **nicht empfohlen**.
3. **Medien ueber eigenes Signaling relayen** (App-eigener Fallback): Fuer ein Babyphone sowieso sinnvoll als Ausfallsicherheit. Bei Tests aber dann nicht WebRTC testen. Nur als letzte Option.

**Empfehlung:** Mit 37.2.13 *nichts* davon aufbauen. Zuerst im Emulator-Paar mit leeren iceServers testen. TURN erst bei Bedarf (z. B. spaeter fuer Fernzugriff/Internet-Fallback), dann lieber mit pion.

---

## 4. Emulierte Kamera (headless)

Optionen `-camera-back/-camera-front <mode>`: `emulated | webcam<N> | environment | imagefile:<f> | videofile:<f> | image360:<f> | none`. (`emulator -help-camera-back`, **[VERIFIZIERT]**; Doku: https://developer.android.com/studio/run/emulator-commandline). In der AVD-config.ini: `hw.camera.back=virtualscene|emulated|webcam0|none`.
- **Virtual Scene** (Wert `virtualscene` in config.ini bzw. `environment` als CLI): rendert eine 3D-Szene (Toren1BD) mit OpenGL (hier Software-GPU). Auf diesem PC liegen `resources\Toren1BD.*`, `default.mp4`, `default.jpg`. **[VERIFIZIERT]**
- Test: AVD mit `virtualscene`, headless gestartet, Kamera-App (`am start -a android.media.action.STILL_IMAGE_CAMERA`), CAMERA/RECORD_AUDIO per `pm grant` erteilt. Drei `screencap`s im Abstand von 2 s hatten **unterschiedliche MD5** und zeigten ein Pixelbild der Szene (`dumpsys media.camera`: "Device 1 is open"). => **Headless liefert die Kamera Frames, die sich aendern.** Ob es sich um echte Szenenbewegung oder nur leichte Aenderungen handelt, wurde nicht quantifiziert **[teilweise verifiziert]**.
- Reale Webcam des Hosts: `emulator -webcam-list -avd pixel7` zeigte hier `webcam0` = "Anker PowerConf C200"; Nutzung via `-camera-back webcam0` (nicht getestet; headless unklar, die Webcam waere dann fuer andere Apps belegt).
- **Besser fuer reproduzierbare Tests:** `videofile:<pfad.mp4>` (CLI, laut `-help-camera-back`) mit Testvideo (z. B. laufender Zeitstempel/Zaehler als Bild) -> Eltern-Einheit kann Frames per Screencap/OCR oder Pixelvergleich pruefen. **[UNVERIFIZIERT]** ob `videofile:` auf API 36 stabil laeuft.
- Eine **In-App-Testbildquelle** (generiertes Muster mit Frame-Zaehler + Zeitstempel in `VideoSource`) bleibt die robusteste Loesung, unabhaengig von Emulator-Kamera. Da der Kamerapfad (CameraX/Camera2) ebenfalls zu testen ist, beide Wege vorsehen: `source=camera` und `source=testpattern`.
- Achtung: Ausgabe-Rotation `hw.camera.back.orientation=90` beachten (Virtual-Scene ist im Hochformat, Querformat-Seitenverhaeltnis im Screencap oben schwarz).

---

## 5. Emulator-Mikrofon

Fakten:
- Emulator-Hilfe: `-allow-host-audio` = "Allows sending of audio from audio input devices. **Otherwise, zeroes out audio.**" **[VERIFIZIERT: emulator -help]**
- `-no-audio` = "Disables audio support for this virtual device" (gedacht fuer kaputte Audiotreiber). **[DOKU/VERIFIZIERT]**
- Extended Controls > Microphone: "microphone input is disabled by default... turn on Enable Host Microphone Access" **[DOKU]** https://developer.android.com/studio/run/emulator-extended-controls
- Was `AudioRecord.read()` bei `-no-audio` zurueckgibt: **nicht geprueft** (es gibt keine CLI-Aufnahme auf der Play-Store-Abbildung; dafuer braeuchte man die App). Wahrscheinlich: AudioRecord startet, liefert aber Nullen/Stille (laut obiger Doku "zeroes out audio") - **[UNVERIFIZIERT]**. Kann auch zu Fehlern bei der AudioRecord-Initialisierung fuehren. In der App unbedingt `AudioRecord.getState()`, Rueckgabewerte von `read()` und Peak-/RMS-Pegel loggen.
- Einspeisen von Ton: (a) Host-Mikrofon via `-allow-host-audio` (unzuverlaessig, abhaengig vom Windows-Treiber, nicht automatisierbar); (b) Audio, das auf dem Host abgespielt wird, kann ueber Mikro/Loopback in den Emulator gelangen (Hinweis QA Wolf: https://docs.qawolf.com/qawolf/android-audio-injection , **UNVERIFIZIERT**); (c) **gRPC `injectAudio`** (Emulator-gRPC `-grpc <port>`, Methode `injectAudio` / `streamAudio` zum Mitschneiden der Lautsprecher). Doku nennt es "Injects microphone audio streams" (https://developer.android.com/studio/run/emulator-console). **[DOKU, nicht getestet]**
- **Empfehlung (klar):** Fuer automatisierte Tests eine **App-interne Debug-Tonquelle** (z. B. 440-Hz-Sinus, alle 1 s ein Beep, mit Sequenznummer im Ton oder Frequenz-Wechsel) als `AudioSource` einbauen, abschaltbar per Intent-Extra. Vorteile: deterministisch, keine Host-Audio-Treiber, laeuft headless mit `-no-audio`. Zusaetzlich auf dem Empfaenger: Pegelmessung der *dekodierten* PCM-Daten (RMS/Frequenz via Goertzel) und ins Log schreiben. Den echten Mikrofonpfad (Permission, Foreground-Service-Typ `microphone`, Audiofokus) trotzdem separat auf dem **echten Pixel 3** pruefen - der Emulator kann ihn nicht beweisen.

---

## 6. Bedienung vom Host aus (adb) und Netzwerkausfall

Alles **[VERIFIZIERT]** auf den beiden Emulatoren, sofern nicht anders markiert:

```bash
S="-s emulator-5554"   # immer -s, weil auch ein Pixel 3 angeschlossen ist
adb $S install -r app-debug.apk
# Berechtigungen
adb $S shell pm grant <pkg> android.permission.CAMERA
adb $S shell pm grant <pkg> android.permission.RECORD_AUDIO
adb $S shell pm grant <pkg> android.permission.POST_NOTIFICATIONS        # Android 13+
adb $S shell appops set <pkg> RUN_IN_BACKGROUND allow                    # [UNVERIFIZIERT fuer diese App]
adb $S shell cmd appops set <pkg> SYSTEM_ALERT_WINDOW allow              # falls noetig [UNVERIFIZIERT]
# Start mit Intent-Extras (Rollen-Selektor, Test-Quellen)
adb $S shell am start -n <pkg>/.MainActivity --es role baby --ez testsource true
adb $S shell am start-foreground-service -n <pkg>/.MonitorService --es role baby   # [UNVERIFIZIERT]
# UI lesen / bedienen
adb $S shell uiautomator dump /sdcard/ui.xml && adb $S pull /sdcard/ui.xml     # funktioniert headless
adb $S shell input tap 540 2290 ; adb $S shell input text hello ; adb $S shell input keyevent KEYCODE_BACK
adb $S exec-out screencap -p > shot.png                                         # 1080x2400 PNG, headless OK
# Energiesparen (Doze)
adb $S shell cmd deviceidle force-idle      # "Now forced in to deep idle mode"
adb $S shell cmd deviceidle unforce
adb $S shell dumpsys battery unplug / reset
# Netzwerkausfall / Reconnect
adb $S shell svc wifi disable ; sleep 10 ; adb $S shell svc wifi enable
adb $S shell cmd connectivity airplane-mode enable|disable
adb $S emu network status         # Ethernet/Cellular-Drosselung, NICHT WLAN
```
Messergebnisse:
- `svc wifi disable` auf B: Ping von A nach B **100 % Verlust**; nach `svc wifi enable` hatte B nach ~8 s wieder `10.0.2.16` und Ping lief (0 % Verlust). Perfekt fuer Reconnect-Tests. (Die IP bleibt gleich: gleiche MAC/Reihenfolge, aber nicht garantiert.)
- Airplane-Mode (`cmd connectivity airplane-mode enable`): `settings get global airplane_mode_on` -> 1; `wlan0` hatte nach 3 s keine IP mehr; nach `disable` war sie zurueck. **Achtung:** Befehle gehen an das Standard-Device, wenn `-s` fehlt - ich habe versehentlich A mit in den Flugmodus geschickt und wieder zurueckgesetzt. Immer `-s` setzen!
- `cmd deviceidle force-idle` wirkte ("deep idle"), danach `unforce`; `dumpsys battery` Aenderungen sind Emulator-seitig simulierbar.
- Verbindungsqualitaet drosseln: `adb root` ist auf der **Play-Store-Abbildung nicht erlaubt** ("adbd cannot run as root in production builds"). `tc` existiert zwar (`/system/bin/tc`), aber ohne Root nicht nutzbar -> **kein `tc netem` im Gast**. Alternativen: `google_apis` (ohne Play Store) Abbildung = rootbar -> dann `tc qdisc add dev wlan0 root netem loss 10% delay 100ms` (**UNVERIFIZIERT**); oder Fault-Injection in der App (Debug-Menue: Paket verwerfen/verzoegern); oder Host-seitiger UDP-Proxy (nur wenn Kommunikation ueber Host laeuft, z. B. mit TURN).
- Emulator-Konsole: `adb emu <cmd>` (z. B. `network speed`, `avd snapshot save/load`, `power`, `screenrecord start x.webm`, `redir ...`) - Auth wird von adb automatisch uebernommen **[VERIFIZIERT: `redir list`, `network status`]**. Snapshot-Save/Load ist fuer schnelle Reset-Tests nuetzlich (Doku: https://developer.android.com/studio/run/emulator-console).
- Direkt am Emulator-Konsolen-Telnet (Port 5554) ist `adb emu` einfacher als telnet auf Windows.

---

## 7. Automatisch pruefen, dass Audio/Video wirklich ankommen

Prinzip: die App schreibt periodisch **eine Statuszeile ins Logcat**, der Host liest per `adb logcat -s BabyMon:I` und wertet aus.

Empfohlene Log-Zeilen (Tag `BabyMon`, 1x/s, Empfaenger und Sender):
```
RX video: fps=14.8 frames=1480 decoded=1478 freezeMs=0 resolution=640x480 jitterBufMs=45 pair=host/udp
RX audio: levelRms=0.142 peak=0.61 lastBeepSeq=42 concealed=0 packetsLost=0 jitterMs=6
TX audio: source=testtone level=0.5 captureOk=true
CONN: state=CONNECTED rttMs=3 reconnects=0 ice=succeeded
```
Quellen: WebRTC `getStats()` (inbound-rtp: `framesDecoded`, `framesPerSecond`, `totalAudioEnergy`, `audioLevel`, `packetsLost`, `jitter`, `concealedSamples`), `candidate-pair`. **[Wissen aus WebRTC-Statistik-Spezifikation, UNVERIFIZIERT gegen diese Library-Version]**

Host-Auswertung:
```bash
adb -s emulator-5556 logcat -c
adb -s emulator-5556 logcat -v time -s BabyMon:I > rx.log &
sleep 30
# Assertions: 
grep -E "RX video: fps=([5-9]|[1-3][0-9])\." rx.log | tail -3        # fps ok
grep -E "RX audio:.*levelRms=0\.[1-9]" rx.log | tail -3              # Ton hoerbar (nicht 0.0)
grep "freezeMs=0" rx.log ; grep -c "state=CONNECTED" rx.log
```
Bild: `screencap` der Eltern-Einheit in Intervallen und **Pixelvergleich** (nicht nur MD5 - UI-Uhr kann sich aendern; besser Region-Crop der Videoflaeche). Beispiel:
```bash
adb -s emulator-5556 exec-out screencap -p > a.png ; sleep 2 ; adb -s emulator-5556 exec-out screencap -p > b.png
python -I -c "from PIL import Image, ImageChops; import sys; a=Image.open('a.png').convert('L'); b=Image.open('b.png').convert('L'); box=(0,300,1080,1400); d=ImageChops.difference(a.crop(box),b.crop(box)); import statistics; print('mean diff', sum(d.getdata())/ (d.width*d.height))"   # > Schwellwert = bewegtes Bild
```
(PIL-Beispiel, **UNVERIFIZIERT**, nicht ausgefuehrt). Besser: Das Testmuster der Baby-Einheit enthaelt einen **Frame-Zaehler als QR/Balkencode** oder eindeutige Farbe pro Sekunde; Eltern-Einheit-Log meldet dekodierte Frame-IDs -> End-to-End-Latenz und Frame-Verlust direkt messbar, ohne Screencap.
- Ton: Testton mit wechselnder Frequenz (z. B. 440/880 Hz); Empfaenger detektiert per Goertzel die Frequenz im *dekodierten* Strom -> loggt `toneHz=880`. Host prueft, dass die Frequenzfolge ankommt (auch nach Reconnect).
- Der Eltern-Lautsprecher-Ausgang (AudioTrack) laesst sich zusaetzlich per `adb shell dumpsys audio` (aktive Player/`state:started`) pruefen **[UNVERIFIZIERT]**; echter Hoerbeweis nur am Handy.

---

## 8. Empfohlenes Testsetup (Kurzfassung)

1. Zwei AVDs `bm_a` (Baby) + `bm_b` (Eltern) -> headless starten (Abschnitt 1c), `-gpu swangle`, kein `-no-audio` sobald Audio-Pfad getestet werden soll (Mikrofon liefert dann Stille ausser `-allow-host-audio`).
2. IPs per `adb shell ip addr show wlan0` lesen; Baby-IP per Intent-Extra an Eltern-Einheit oder per NSD/mDNS (NSD ist laut Doku zwischen Emulatoren >=36.5 nutzbar - das waere auch ein **echter Test der Auto-Discovery**!).
3. WebRTC ohne STUN/TURN, ICE-Pair-Typ loggen.
4. Test-Tonquelle + Testmuster + `BabyMon`-Logzeilen -> Host-Skript wertet aus.
5. Ausfaelle: `svc wifi disable/enable`, Airplane-Mode, `am force-stop`, `cmd deviceidle force-idle`, Prozess killen -> Reconnect-/Watchdog-Zeiten messen.
6. Echtes Pixel 3 (angeschlossen, autorisiert) fuer das, was der Emulator nicht kann: echte Kamera/Mikro, Foreground-Service/Doze/Akku, Lautsprecher, echtes WLAN.
7. Kostenpunkt: 2 Emulatoren a 2 GB RAM, unproblematisch auf 32 GB / 12 Threads.

## 9. Offene/ungeprueft gebliebene Punkte
- WebRTC-Verbindung selbst (keine App vorhanden), insb. ICE-Auswahl im Emulator-WLAN, Medien-Durchsatz bei Software-GPU.
- `AudioRecord`-Verhalten bei `-no-audio` und bei `-allow-host-audio` (kein Test-App).
- `-read-only` mit zwei Instanzen derselben AVD (MAC/IP-Konflikt moeglich).
- `videofile:`-Kamera, `-camera-back webcam0` headless.
- TURN-Server (pion/coturn/node-turn) nicht gebaut/gestartet; nur Doku-Recherche.
- `adb root`/`tc netem` nur auf `google_apis` (nicht Play-Store) vermutet.
- `hw.camera.front` ist in beiden AVD-config.ini doppelt (`none` und `emulated`); welcher Wert gilt, wurde nicht geprueft.
- Die `network delay/speed`-Drosselung wirkt laut Doku nicht auf das gemeinsame WLAN (nicht gemessen).

## Quellen
- https://developer.android.com/studio/run/emulator-networking-interconnect
- https://developer.android.com/studio/run/emulator-networking-address
- https://developer.android.com/studio/run/emulator-networking-advanced
- https://developer.android.com/studio/run/emulator-commandline
- https://developer.android.com/studio/run/emulator-acceleration
- https://developer.android.com/studio/run/emulator-console
- https://developer.android.com/studio/run/emulator-extended-controls
- https://android-developers.googleblog.com/2026/04/Test-Multi-Device-Interactions-with-the-Android-Emulator.html
- https://github.com/pion/turn , https://github.com/pion/turn/tree/master/examples
- https://docs.qawolf.com/qawolf/android-audio-injection (nur Suchtreffer)
- https://janus.discourse.group/t/android-emulator-failed-to-ice/195 , https://groups.google.com/g/discuss-webrtc/c/MUPTrVwY05w (nur Suchtreffer)
