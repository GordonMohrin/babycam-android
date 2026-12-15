# Testbericht Phase 2 (Ausfallsicherheit) – zwei Emulatoren

Datum: 27.11.2026, 14:51–16:19. Host: Windows 11, Emulator 37.2.13, AVDs `bm_a` (Baby, `emulator-5554`, WLAN 10.0.2.17) und `bm_b` (Eltern, `emulator-5556`, 10.0.2.16), beide `-no-window -no-audio -no-boot-anim -no-snapshot -gpu swangle`, also **stumm**. Baby immer mit `--ez synthetic true` (Testbild + 440-Hz-Ton), beide mit `--ez silentAlarm true` (Alarm läuft komplett durch, aber ohne Ton und Vibration). Alle adb-Befehle mit `-s emulator-55xx`; die echten Handys wurden nicht angefasst.

Ausgewertet wurden die `BabyphoneStats`-Zeilen (1/s) und die `BabyphoneAlarm`-/`BabyphoneDiag`-Zeilen mit einem kleinen Skript (Zustandswechsel, Zähler pro Sekunde, längste Lücke).

**Zu den Zeiten:** Die Uhr des Eltern-Emulators ging 1,1 s nach (Baby 0,2 s). Alle Zeiten unten sind auf die Eltern-Uhr umgerechnet und zählen ab dem Moment, in dem der Störbefehl abgesetzt wurde. `silenceMs` (Zeit seit dem letzten Ton) aus dem Log ist der genaueste Wert und steht in Klammern. „Ton wieder da“ heißt: WebRTC-Pakete kommen wieder an.

## Ergebnis auf einen Blick

| # | Szenario | Erwartung | Ergebnis | Gemessen |
|---|---|---|---|---|
| 1 | Grundlauf 10 min | keine Warnung, kein Fehlalarm, Ton ohne Lücke | ✅ | 600 Zeilen, 599× OK (1× STARTING beim Start), nie Alarm. Ton 49,9 Pakete/s, Bild 14,5/s, längste Lücke 0 s. Herzschlag max. 1,0 s alt, Bild max. 71 ms alt. Keine Kamera-/PC-Neustarts. Bilder `01-parent-ok.png`, `01-baby-streaming.png`. |
| 2 | Baby-WLAN 30 s aus | Warnung ~3 s, Alarm ~10 s, Selbstheilung, Alarm erst aus, wenn Ton zurück | ✅ | Warnung 3,3 s (3019), Neuaufbau 5,3 s (5038), **Alarm 10,3 s** (10093). WLAN an → TCP nach 6,5 s, **Alarm aus 9,0 s** nach WLAN an, genau 2,0 s nachdem der Ton wieder lief. |
| 3 | Eltern-WLAN 30 s aus | wie 2 | ✅ (nach Fix A) | Warnung 0,8 s (eigenes Netz weg → sofort, Ursache NO_NETWORK), Neuaufbau 5,4 s, **Alarm 10,4 s** (10081). WLAN an → Netz 5,7 s, TCP 6,2 s, **Alarm aus 9,1 s**. |
| 4 | Flugmodus Baby 30 s | wie 2 | ✅ | Warnung 2,6 s (Herzschlag zu alt), Neuaufbau 5,6 s, **Alarm 10,6 s** (10081). Flugmodus aus → **Alarm aus 7,2 s** danach. |
| 5 | Baby-App force-stop, nach 20 s neu starten | Alarm beim Eltern-Gerät; Eltern verbindet sich selbst | ✅ | Warnung 0,3 s (Verbindung zurückgesetzt), Neuaufbau 4,8 s, **Alarm 9,8 s** (10119); Fehlertext „REFUSED“ (keine Baby-Einheit an der Adresse). Baby neu gestartet → TCP nach **2,4 s** ohne Eingriff, **Alarm aus 5,3 s** danach. |
| 6 | Eltern-App force-stop und neu starten | verbindet neu; Baby zeigt „niemand“ / „1 Eltern-Gerät“ richtig | ✅ | Baby: `parents=0` nach ≤ 0,4 s, Bildschirm „Nobody is listening“ (Bild `06-baby-nobody.png`, danach `06-baby-1parent.png`). Neustart → Baby `parents=1` nach 1,7 s, Eltern OK nach 2,8 s. |
| 7 | Eltern: Bildschirm aus + Doze 3 min, dann Baby abschneiden | Ton läuft weiter; Alarm wird trotz Doze erreicht | ✅ | `mWakefulness=Dozing`, `mState=IDLE` die ganze Zeit (auch nach dem Schnitt). 180 s Ton 50/s, keine Lücke. Baby-WLAN aus in Doze: Warnung 2,5 s, Neuaufbau 5,6 s, **Alarm 10,7 s** (10164). WLAN an → OK nach 7,7 s, Gerät weiter in Doze. |
| 8 | Baby: Bildschirm aus + Doze 3 min | Strom läuft weiter | ✅ | `mWakefulness=Asleep`, `mState=IDLE`. 188 s durchgehend STREAMING, 50 Tonpakete/s, 14,5 Bilder/s, keine Lücke; Eltern 187× OK. |
| 9 | Ton-Notkanal erzwingen (`blockRtcAudio`) | `fallback=ON`, Pakete fließen, kein lauter Alarm, zurück zu normal | ✅ (nach Fix B) | Notkanal trägt den Ton ab 3,4 s ohne WebRTC-Ton: `fallback=ON`, `cause=EMERGENCY_AUDIO`, Stufe Warnung (gelb), 10 Notkanal-Pakete/s, `fallbackLost=0`, `fallbackPlaying=true`. **Kein Alarm** in 60 s. WebRTC-Neuversuche nach 5, 15, 35 s (Abstände 10 und 20 s). Zurückschalten im laufenden Betrieb: OK nach < 1 s, Notkanal 2 s später beendet. Bild: `09-parent-emergency-channel.png`. |
| 10 | Nur-Ton an und wieder aus | Bild stoppt, Kamera aus, Ton läuft, kein Alarm | ✅ (Fix C) | Baby: `camera=OFF videoParents=0` nach < 1 s, keine Kamerabilder mehr (40 s). Eltern: 71× OK, Ton 50/s ohne Lücke, keine Neustarts. Aus → Kamera und Bild nach ~1,5 s zurück. Bild: `10-parent-audio-only.png`, `10-baby-camera-off.png`. |
| 11 | Falsche IP | konkreter Fehlertext, Alarm nach Schonfrist | ✅ | 10.0.2.99: `HOST_UNREACHABLE`, Text „Nobody has the address 10.0.2.99 on this Wi-Fi…“; 192.168.77.5: `OTHER_NETWORK`. Beide: Warnung bei 3,4 s, **Alarm bei 10,5 s** nach Start (`NEVER_CONNECTED`). Bilder `11-parent-wrong-ip-*.png`. |
| 12 | „Alarm stumm“ | stumm nur für diesen Ausfall; neuer Ausfall alarmiert wieder | ✅ | Alarm 10,3 s; Tipp auf „Mute alarm“ → sofort `MUTED`, Alarmton aus; bleibt stumm, solange der Ausfall dauert (23 s). Ton zurück → Alarm aus. Neuer Ausfall 25 s später → **Alarm wieder AN** (schon nach 3 s, weil innerhalb 60 s nach dem letzten Alarm = „wacklige Verbindung“), geht erst nach 10 s stabilem Ton aus. Bild `12-parent-muted.png`. |
| 13 | Akku Baby 10 %, nicht am Strom | Akku-Werte kommen an, Warnung | ✅ | `babyBattery=10 babyCharging=false babyWarnings=LOW_BATTERY` ca. 4 s nach der Änderung; rote Karte „Battery of the baby unit at 10 % and not charging“ + Warn-Benachrichtigung (Kanal `warning`). Zurück auf 100 %/Laden → Warnung nach ~2,5 s weg. Hinweis: Im Emulator reicht `power ac off` nicht, der Status bleibt „charging“; zusätzlich `power status discharging` nötig. Bild `13-parent-low-battery.png`. |
| 14 | Diagnose-Seite und Teilen | Einträge sichtbar, Datei wird erstellt | ✅ | Liste mit Zeitstempeln (Status, Alarm, Notkanal, Baby-Meldungen). „Share log“ öffnet die Android-Teilen-Auswahl; Datei `cache/share/babyphone-diagnostics.txt` (32 KB, 333 Zeilen, Kopf mit App-Version und Gerät), enthält keine SDP/ICE-Daten. Bild `14-parent-diagnostics.png`, `14-parent-share.png`. |
| 15 | 30 min Dauerlauf mit 3 kurzen WLAN-Abbrüchen | nichts bleibt hängen, keine Lecks | ✅ | 15:31:36–16:01:36. Abbrüche: Baby 9 s, Eltern 12 s, Baby 6 s (+ ein ungeplanter 0,2-s-Blip, s. u.). Jedes Mal Alarm (Ausfall jeweils > 10 s, weil das Emulator-WLAN ~5 s zum Wiederverbinden braucht) und Selbstheilung 7–8 s nach WLAN an. Ende: OK. 1784 Zeilen, 1738× OK. Keine Abstürze. Speicher/Threads siehe unten. |

Zusätzlich geprüft:

| Szenario | Ergebnis | Gemessen |
|---|---|---|
| Mikrofon-Ausfall am Baby (`simulateMicFail 15`) | ✅ (Fix E) | Eltern **sofort Alarm** `MIC_FAILED` (gleiche Sekunde wie die Baby-Meldung), Verbindung bleibt. Nach Ende der Störung baut das Baby neu auf, Alarm aus, Bild kommt wieder. Dauer bis zur Erholung siehe „Offen“ Nr. 1. |
| „Niemand hört zu“ am Baby (Eltern weg, Standard 2 min) | ✅ | `nobodyAlert=true` genau bei 120 s, große rote Karte (`16-baby-nobody-listening.png`), verschwindet sofort, wenn ein Eltern-Gerät kommt. |
| Kurzer 0,2-s-WLAN-Blip am Baby | ✅ | WLAN war dadurch ~5 s weg: Warnung, Neuaufbau, **kein Alarm** (Ton fehlte nur 5,6 s), OK nach 6,5 s. |
| Schlusstest mit dem Endstand (2 min + Baby-WLAN 20 s aus) | ✅ | 119× OK, Ton 50/s; Warnung 2,8 s, Neuaufbau 5,3 s, Alarm 10,4 s (10096), danach wieder OK, Alarm aus. |
| `gradlew testDebugUnitTest assembleDebug` | ✅ | 118 Tests, 0 Fehler (vorher 112; neu: 5 in `NetworkWatchTest`, 1 in `SupervisorTest`). |

### Speicher und Threads im Dauerlauf

| | Start (15:31) | Ende (16:01) | nach 10 weiteren Neuverbindungen |
|---|---|---|---|
| Baby: PSS / Threads / offene Dateien | 114,5 MB / 40 / 160 | 121,3 MB / 41 / 168 | – / 41–42 / 165–167 |
| Eltern: PSS / Threads / offene Dateien | 112,9 MB / 49 / 220 | 120,1 MB / 50 / 230 | – / 50 / 222–233 |

Kein Wachstum pro Neuverbindung erkennbar (Threads stabil ±1, offene Dateien schwanken, steigen aber nicht). Die +7 MB PSS über 30 min liegen im normalen Rahmen (kein GC erzwungen); für eine echte Leck-Aussage braucht es einen Nachttest über Stunden.

## Gefundene und behobene Fehler

### Fix A – Frisch aufgebaute Verbindung wurde gleich wieder abgerissen (Eltern-WLAN zurück)
`net/NetworkWatch.kt`, `parent/ParentService.kt`. Wenn das WLAN zurückkommt, meldet Android die Adressen oft in zwei Schritten: erst IPv4, eine halbe Sekunde später zusätzlich IPv6. Der zweite Schritt wurde als „addresses changed“ gemeldet, und die Eltern-Einheit hat daraufhin die gerade aufgebaute, funktionierende Verbindung (Notkanal-Ton lief schon, ICE verbunden) absichtlich getrennt und neu aufgebaut. Log vorher:
```
15:04:27.454 connected to 10.0.2.17:47900
15:04:28.092 level ALARM -> ALARM cause=EMERGENCY_AUDIO       (Ton kam schon an)
15:04:28.111 NetworkWatch: addresses changed: ...,10.0.2.16/24,fec0::.../64,fec0::.../64
15:04:28.111 reconnect: addresses changed                     (Verbindung weggeworfen)
```
Fix: Kommen nur Adressen hinzu, heißt das jetzt „addresses added“: ein laufender Verbindungsversuch wird sofort wiederholt, eine bestehende Verbindung bleibt. Nur wenn eine Adresse verschwindet oder ersetzt wird, wird neu verbunden. Neuer Unit-Test `NetworkWatchTest` (5 Fälle). Nachher im Dauerlauf (15:48:52): `addresses added: ...` 0,5 s nach dem Verbindungsaufbau, Verbindung bleibt, OK 2 s später.

### Fix B – Test-Schalter `blockRtcAudio` beim Zurückschalten: Fehlalarm „Signal ist still“
`parent/ParentService.kt`. Wird der Notkanal-Test im laufenden Betrieb wieder ausgeschaltet, blieb die WebRTC-Tonspur abgeschaltet: Pakete kamen an, aber der Pegel war genau 0 → nach 3 s Warnung `SILENT_SIGNAL`, nach 10 s **Alarm**. (Nebenbei ein schöner Beweis, dass die Erkennung „Pakete da, aber nichts zu hören“ funktioniert.) Nur der Debug-Schalter war betroffen. Fix: Die Tonspur folgt dem Schalter sofort. Nachher: OK in < 1 s, Notkanal 2 s später aus, kein Alarm.

### Fix C – Nur-Ton-Modus zeigte das letzte Bild weiter an
`ui/ParentScreen.kt`. Im Nur-Ton-Modus blieb das letzte Kamerabild in voller Farbe stehen, nur mit dem Schild „Audio only – picture is off“ darüber. Ein stehendes Bild des Babys darf aber nie wie ein aktuelles aussehen. Fix: Die Bildfläche wird im Nur-Ton-Modus schwarz abgedeckt. Vorher/Nachher: `10-parent-audio-only.png` zeigt den Endstand.

### Fix D – Diagnosezeile ohne Bild
`ui/ParentScreen.kt`, `values/strings.xml`, `values-de/strings.xml`. Ohne Bild stand dort „- · - fps · 30 kbit/s · - · RTT 2 ms“. Jetzt „No picture · 30 kbit/s · RTT 2 ms“ bzw. „Kein Bild · …“. Nur Kosmetik.

### Fix E – Unnötiger zweiter Neustart nach Mikrofon-Erholung
`parent/Supervisor.kt`, `parent/ParentService.kt`. Baut das Baby nach einem Mikrofon-Ausfall seine Medien neu auf, kommt eine neue PeerConnection auf der alten TCP-Verbindung. Die Eltern-Einheit hat dann sofort „Bild hängt“ gemeldet und noch einen Neustart verlangt, weil sie die Bild-Wartezeit ab dem 70 s alten Verbindungsbeginn gezählt hat statt ab der neuen PeerConnection:
```
16:07:36.145 [p1] new PeerConnection: media stack rebuilt
16:07:36.618 [p1] new PeerConnection: parent asked: picture stalled (-1 ms)
```
Fix: Die Überwachung bekommt das Alter der aktuellen PeerConnection (`peerAgeMs`); eine neue PeerConnection hat ihre vollen 8 s, bevor wegen fehlendem Bild neu gestartet wird. Neuer Unit-Test `newPeerConnectionOnOldTcpConnectionGetsItsFullVideoGracePeriod`. Nachher: kein zweiter Neustart, Bild kommt nach dem Neuaufbau von selbst.

### Fix F – Baby-Einstellung „10 min“ umgebrochen
`ui/BabyScreen.kt`. Der Knopf „10 min“ wurde zweizeilig, weil die Beschriftung „Hint after“ in derselben Zeile stand. Beschriftung steht jetzt darüber (`16-baby-settings.png`). Nur Kosmetik.

README an drei Stellen ergänzt (Nur-Ton deckt das Bild ab, neue PeerConnection hat eigene 8 s, „addresses added“).

## Offen / beobachtet, nicht geändert

1. **Mikrofon-Erholung dauert bis zu 30 s.** Nach Ende der (simulierten) Mikrofon-Störung hat das Baby erst 29 s später wieder aufgebaut, weil die Mikrofon-Probe mit wachsendem Abstand prüft (2, 4, 8, 15, 30 s). So lange klingelt der Alarm bei den Eltern weiter, obwohl das Mikrofon schon wieder frei ist (z. B. nach einem Telefonat am Baby-Handy). Vorschlag: Abstand auf höchstens 5–10 s begrenzen. Das ist eine Design-Entscheidung, deshalb nicht geändert.
2. **Akku-Änderungen kommen bis zu ~5 s verzögert** an (der Baby-Status liest den Akku im 5-s-Takt). Für Akkuwarnungen unkritisch.
3. **„Lädt“ = Ladestatus ODER Stecker.** Der Emulator meldete nach `power ac off` weiter `status: charging`, die App zeigte deshalb „charging“. Auf echten Handys prüfen, ob es dort solche Mischzustände gibt.
4. **Alarm schon nach 3 s bei schnellem zweitem Ausfall** (innerhalb 60 s nach einem Alarm). So gewollt („wacklige Verbindung“), hat aber den ersten Eltern-WLAN-Test verfälscht (Alarm nach 2,2 s); deshalb wurde Szenario 3 mit Abstand wiederholt.
5. Im Test-Modus `blockRtcAudio` läuft das Bild weiter, obwohl der Text „picture unavailable“ sagt – der Schalter blockiert nur den Ton. Im echten Fall (WebRTC hängt) gibt es auch kein Bild.
6. Emulator-WLAN braucht nach `svc wifi enable` 5–9 s, bis wieder Pakete fließen; deshalb wird aus einem 6-s-Abbruch ein Ausfall von > 10 s (mit Alarm). Auf echten Geräten anders.
7. Kosmetik: Diagnose-Seite hat sehr großen Zeilenabstand; im Stats-Log steht beim Start einmal „level STARTING -> STARTING“ (Ursachenwechsel).
8. Das Test-Skript hatte im Dauerlauf einen Fehler (Windows-Zeilenende im Plan), dadurch war der erste geplante Abbruch nur 0,2 s lang. Die drei richtigen Abbrüche wurden danach von einem zweiten Skript im selben Lauf gesetzt.

## Nicht im Emulator testbar – bitte auf den echten Handys prüfen

1. **Alarm wirklich laut:** bei Medienlautstärke 0, Klingelton stumm und „Bitte nicht stören“; Vibration; Anheben des Alarm-Kanals auf 70 % und Zurücksetzen; Ausweich-Benachrichtigung mit eigenem Alarmton. (Alle Tests liefen mit `silentAlarm`, die Emulatoren sind stumm.)
2. **Alarm in echtem Doze / bei Herstellern mit aggressivem Akkusparen** (Xiaomi, Samsung …), Bildschirm stundenlang aus; „Mute alarm“ direkt aus der Benachrichtigung (getestet wurde nur der Knopf in der App).
3. **Echte Kamera:** Kamera-Wächter (Neustart bei hängender Kamera), Kamera wirklich freigegeben im Nur-Ton-Modus (im Emulator nur synthetische Quelle: `camera=OFF`, keine Bilder mehr).
4. **Echtes Mikrofon:** Ausfall durch ein echtes Telefonat oder eine andere App, Erkennung „digitale Stille“ / `isClientSilenced`, Wechsel `VOICE_RECOGNITION` → `MIC`, eigene Aufnahme für den Notkanal (Android 10+ und darunter).
5. **Notkanal im echten Fehlerfall** (WebRTC hängt, TCP lebt) und ob der 8-kHz-Ton am Lautsprecher verständlich ist.
6. **Echtes WLAN:** Paketverlust, Router-Neustart, Wechsel zwischen zwei Access Points / WLANs (echter Adresswechsel → „addresses changed“), Funkloch.
7. **Eltern-Neustart durch das System** (`START_STICKY`) und der AlarmManager-Wächter – `force-stop` schaltet beides absichtlich ab, daher hier nicht prüfbar.
8. **Temperatur-Warnung** (Emulator meldet fest 25 °C) und der leise Doppelpiepton „niemand hört zu“ (nur stumm getestet).
9. Akku-/Ladeanzeige mit echtem Ladegerät; Teilen des Diagnose-Logs in eine echte App (nur die Auswahl wurde geöffnet).
10. NSD-Suche (alle Tests per IP), mehrere Eltern-Geräte gleichzeitig, Android < 10 / API < 26 als Baby-Gerät.

## Aufräumen

Am Ende App auf beiden Emulatoren mit `am force-stop` beendet und beide Emulatoren mit `adb -s emulator-5554/5556 emu kill` heruntergefahren.

---

# Nachtrag Phase 2b – Abnahmetest der drei neuen Funktionen (0.2.1 / 0.2.2)

Datum: 27.11.2026, 17:30–18:15. Gleicher Aufbau wie oben: AVDs `bm_a` (Baby, `emulator-5554`, 10.0.2.17) und `bm_b` (Eltern, `emulator-5556`, 10.0.2.16), beide `-no-window -no-audio -no-boot-anim -no-snapshot -gpu swangle`, also **stumm**. Baby mit `--ez synthetic true --ez silentAlarm true`, Eltern mit `--es host 10.0.2.17 --ez silentAlarm true`. Alle adb-Befehle mit `-s emulator-55xx`; die echten Handys wurden nicht angefasst.

Geprüft wurden die drei neuen Funktionen: **Stopp am Baby beendet auch die Eltern-Einheit ohne Alarm**, **Bild immer quer**, **Zurückschauen (Look-back)**.

**Zu den Zeiten:** Vor jeder Störung wurde auf beiden Geräten eine Marke ins Log geschrieben (`log -t MARK …`) und erst danach der Störbefehl abgesetzt. Alle Zeiten zählen ab dieser Marke auf der Uhr des Eltern-Geräts, sind also eher ein paar Zehntelsekunden zu lang. `silenceMs` steht in Klammern.

**Neue Test-Hilfen (dieser Durchgang):**
- Das synthetische Testbild hat jetzt eine **Oben-Markierung**: einen schwarzen Pfeil auf weißem Feld in der Mitte. Der Pfeil zeigt dorthin, wo eine echte Rückkamera (Sensor-Ausrichtung 90°) bei der gerade gemessenen Lage des Handys „oben in der Welt“ sehen würde. Wählt das Baby die Bilddrehung richtig, zeigt der Pfeil beim Eltern-Gerät **nach oben**. Neues Baby-Feld `synthUp` (Richtung des Pfeils im Kamerapuffer, 0/90/180/270). Logik `LandscapeRotation.worldUpInBuffer`, mit Unit-Test.
- Neues Eltern-Feld `lookbackFrameId`: welches gespeicherte Bild die Rückschau gerade zeigt (-1 = live oder Lücke). Damit lässt sich automatisch prüfen, dass die Rückschau vorwärts läuft (+10 pro Sekunde).

## Ergebnis auf einen Blick

| # | Szenario | Erwartung | Ergebnis | Gemessen |
|---|---|---|---|---|
| 1 | Regression: 3 min stabil, dann Baby-WLAN 20 s aus | immer OK; Warnung ~3 s, Alarm ~10 s, Selbstheilung | ✅ | 174 Zeilen vor dem Schnitt, 173× OK (1× STARTING beim Start), Ton 49,8 Pakete/s, Bild 14,1/s, immer `frameSize=640x480`, längste Ton-Lücke 0,5 s. Schnitt: Warnung **3,3 s** (3019), Neuaufbau 5,3 s, **Alarm 10,4 s** (10091). WLAN an → Alarm aus und OK 10,9 s danach (Emulator-WLAN braucht ~8 s). Schlusstest mit dem Endstand: 187/188× OK, Warnung 2,8 s, Neuaufbau 5,3 s, Alarm 10,4 s (10094), Alarm aus 10,8 s nach WLAN an. |
| 2a | Stopp am Baby mit dem echten Knopf (`input tap`) | Eltern enden in ~1 s, keine Alarmstufe, „Baby unit was stopped“, 60 s kein Neuversuch | ✅ | Tipp auf „Stop“ → Rückfrage „Stop the baby unit?“ (`2b-02-baby-stop-confirm.png`). „Keep monitoring“ → nichts passiert (Eltern OK, Baby `STREAMING parents=1`). „Stop monitoring“ → Eltern-Meldung **0,2 s** nach der Marke, letzte Zeile `level=STOPPED alarm=OFF stoppedByBaby=true reason=stopped_by_user`, davor nur OK (keine Warnung, kein Alarm). Dienst beendet, Benachrichtigung Nr. 6 im Kanal `warning` (wegen `silentAlarm` ohne Ton), Karte „Baby unit was stopped … (Stop pressed on the baby unit)“ (`2b-02-parent-baby-stopped.png`). In den 60 s danach **keine einzige Logzeile**, kein Verbindungsversuch. |
| 2b | Stopp über die Benachrichtigung des Babys | wie 2a | ✅ | Aktion „Stop“ in der Benachrichtigung (`2b-02-baby-notification-stop.png`) öffnet dieselbe Rückfrage; nach „Stop monitoring“ Eltern-Meldung 0,2 s nach der Marke, 62 s lang kein Neuversuch. |
| 3 | Baby `am force-stop` und Baby-WLAN aus | Eltern **alarmieren** (kein „gestoppt“) | ✅ | force-stop: Warnung 0,5 s, Neuaufbau 5,0 s, **Alarm 10,1 s** (10080), `cause=BABY_UNREACHABLE errorKind=REFUSED stoppedByBaby=false`. Baby neu gestartet → OK ohne Eingriff. WLAN aus: Alarm, `stoppedByBaby=false`. Hinweis: dieser WLAN-Schnitt kam 9 s nach dem Ende des force-stop-Alarms, deshalb Alarm schon nach 3,6 s (gewollte Regel „wacklige Verbindung“); mit Abstand siehe Nr. 1 und 6: Alarm nach 10,4–10,8 s. |
| 4 | Bildausrichtung: hochkant, quer links, quer rechts, flach; jeweils Bildschirm sperren | Eltern-Bild immer quer (`frameSize` Breite > Höhe), Bilder laufen weiter, Testbild in beiden Querlagen aufrecht | ✅ | Siehe Tabelle unten. In allen 12 Zuständen `frameSize=640x480`, Bild ~14/s, Stufe OK. Pfeil in beiden Querlagen nach oben, auch mit Sperrbildschirm (der das Display auf hochkant zwingt). Übersicht `2b-04-parent-orientation-overview.png`. |
| 5 | Zurückschauen: Puffer, −10 s 1×/3×/6×/7×, Rückkehr zu live, „Live“, Bilder hoch/quer, Ton bleibt live | Puffer ~60 s und begrenzt; Sprünge richtig, max. −60 s; Rückschau läuft vorwärts und kehrt selbst zurück; Ton läuft weiter, Stufe OK | ✅ | Puffer nach 90 s: `lookbackBufferedMs=60000`, **601 Bilder, 7,68 MB** (Grenze 48 MB), ~12,8 KB pro Bild. 1×: `lookbackPosMs=10000`, nach **10,1 s** von selbst live (`lookbackAutoLive` +1). 3×: 30000, nach **30,1 s** live. 6×: 60000, „Live“ → sofort 0. 7×: bleibt bei **60000** (7. Tipp wirkungslos, Knopf „−10 s“ ausgegraut). Bild-Nr. steigt in der Rückschau um 10/s (`lookbackFrameId` 592 → 653 in 5 s). Während jeder Rückschau: Stufe OK, Ton 50 Pakete/s, Pegel 0,30. Bilder `2b-05-parent-replay-10s-portrait.png`, `-30s-portrait`, `-60s-portrait`, `-60s-later`, `2b-05-parent-replay-landscape.png`. |
| 6 | Rückschau + Baby-WLAN aus | Warnung/Alarm pünktlich und über der Rückschau sichtbar; danach Lücke als „kein Bild“ | ✅ (nach Fix G) | Rückschau −40 s, WLAN aus: Warnung **3,4 s** (3033), Neuaufbau 5,5 s, **Alarm 10,5 s** (10112), Alarm aus 6,9 s nach WLAN an (erster Durchlauf: 2,7 / 10,8 s). Über dem Rückschau-Bild gelber Streifen „LIVE: No sound – checking…“ + roter „LIVE: the live picture is 4 s old“, beim Alarm rotes Band oben + roter Streifen „LIVE: ALARM: no sound“ (`2b-06-parent-replay-warning.png`, `2b-06-parent-replay-alarm.png`). Danach von −60 s abgespielt: 12 s lang `lookbackGap=true`, schwarzes Feld „No picture in this stretch“ (`2b-06-parent-replay-gap.png`); der Rest der 30-s-Lücke lag schon außerhalb der 60 s. |
| 7 | Rückschau-Verbrauch 10 min | CPU und Speicher vertretbar, kein Wachstum nach vollem Puffer, keine Tonaussetzer | ✅ | 607 Zeilen, alle OK, nie Alarm. Ton jede Sekunde 50–51 Pakete, **0 Sekunden ohne Ton**, längste Lücke 0,5 s, Notkanal nie aktiv, 0 WebRTC-Neustarts, Bild 14,4/s, Bild max. 71 ms alt. Puffer ab Minute 1 konstant 600–602 Bilder / 7,59–7,68 MB; 6106 Bilder gespeichert, 1 verworfen (Encoder belegt), 0 Fehler; JPEG 0,5–1,8 ms, Kopie 2,5–3,7 ms pro Bild. Speicher/CPU siehe Tabelle unten. |
| 8a | Nur-Ton an / aus | an: Puffer hört auf; aus: Puffer läuft wieder | ✅ | An: `lookback=AUDIO_ONLY` in < 1 s, `lookbackEncoded` bleibt 65 s lang stehen (6618), Baby `camera=OFF videoParents=0`, Stufe OK, „−10 s“/„Live“ ausgeblendet (`2b-08-parent-audio-only.png`). Die alten Bilder altern raus (nach 60 s 0 Bilder). Aus: `lookback=ON`, Puffer wächst wieder ~10 Bilder/s, Baby-Kamera OK. |
| 8b | Eltern-Gerät drehen während einer Rückschau | kein Absturz, Position bleibt | ✅ | Rückschau −30 s, Display hoch → quer (90) → quer (270) → hoch: `lookbackPosMs` bleibt 30000, gleiche Prozess-ID, kein Absturz, Rückschau läuft danach normal zu Ende. Querformat-Bild `2b-05-parent-replay-landscape.png`. |

### Szenario 4 im Detail (Baby-Emulator, Lage per `adb emu sensor set acceleration`)

Für den Test wurde am Baby-Emulator ein Wisch-Sperrbildschirm eingeschaltet (`locksettings set-disabled false`, am Ende zurückgesetzt) und Auto-Drehen an. „Gesperrt“ = `keyevent 26` (Bildschirm aus, `mWakefulness=Asleep`) und danach geweckt mit sichtbarem Sperrbildschirm (`isKeyguardShowing=true`, Display auf `ROTATION_0` gezwungen). Reihenfolge: quer links → flach → quer rechts → hochkant.

| Lage (Schwerkraft x / y / z) | Display Baby (offen / gesperrt) | Baby: `frameRotation` / `deviceRotation` / `synthUp` | Eltern: `frameSize`, Bilder | Pfeil beim Eltern-Gerät |
|---|---|---|---|---|
| quer links (9,8 / 0 / 0) | 90 / 0 | 0 / 90 / 0 – gesperrt gleich | 640x480, +29 Bilder in 2 s, offen und gesperrt | **oben** (`2b-04-parent-landleft.png`, `-landleft-locked.png`) |
| flach (0 / 0 / 9,8) | 90 / 0 | 0 / 90 / 0 (letzte Querlage bleibt) | 640x480, Bilder laufen | oben (Pfeil folgt der letzten klaren Lage) |
| quer rechts (−9,8 / 0 / 0) | 270 / 0 | 180 / 270 / 180 – gesperrt gleich | 640x480, Bilder laufen | **oben** (`2b-04-parent-landright.png`, `-landright-locked.png`); die Zähler-Leiste steht jetzt unten, weil der Puffer um 180° gedreht ist – so gewollt |
| hochkant (0 / 9,8 / 0) | 0 / 0 | 180 / 270 / 270 (letzte Querlage bleibt) | 640x480, Bilder laufen | zur Seite (nach rechts) – der bekannte, akzeptierte 90°-Fall |

Beobachtung Emulator: Der zusammengesetzte Schwerkraftsensor des Emulators braucht nach `sensor set` 2–3 s, beim direkten Umdrehen von quer links auf quer rechts sogar **über 8 s**, und läuft dabei über Zwischenwerte (z. B. −0,8 / −6,4 / 7,4 = „kopfüber“). Die App hat diese Zwischenlage richtig ignoriert (kopfüber ist keine Querlage, die alte Wahl blieb). Ein Zwischenbild aus dem ersten Durchlauf wurde deshalb verworfen und mit 15 s Wartezeit wiederholt.

**Was das synthetische Bild NICHT beweist:** Der Pfeil wird aus derselben Schwerkraft gezeichnet, die auch die Drehung auswählt. Bewiesen ist damit: die Auswahl der Drehung (immer quer, die richtige der beiden Querlagen, auch bei Sperrbildschirm und Bildschirm aus) und der ganze Weg der Drehung bis zum Eltern-Bildschirm (Kodierung, Übertragung, Anzeige ohne Verzerrung). **Nicht** bewiesen ist, dass der Puffer einer echten Kamera wirklich so liegt, wie ihre gemeldete Sensor-Ausrichtung sagt (manche Hersteller melden falsch), die Frontkamera (gespiegelt), Camera1-Geräte, und ob der echte Schwerkraftsensor bei gesperrtem Handy weiter Werte liefert. Das muss am echten Handy geprüft werden (siehe unten).

### Speicher und CPU des Eltern-Geräts mit Rückschau (10 min, Bildschirm an)

| Zeitpunkt | Puffer | PSS gesamt | Java-Heap | Native-Heap | Threads |
|---|---|---|---|---|---|
| Minute 0 (8 s nach Start) | 6,7 s / 64 Bilder / 0,8 MB | 117,1 MB | 20,2 MB | 25,7 MB | 51 |
| Minute 1 (Puffer voll) | 60 s / 601 / 7,67 MB | 135,5 MB | 32,4 MB | 26,2 MB | 50 |
| Minute 2 | 60 s / 601 / 7,66 MB | 138,3 MB | 34,4 MB | 26,5 MB | 50 |
| Minute 5 | 60 s / 601 / 7,62 MB | 139,5 MB | 33,7 MB | 26,8 MB | 50 |
| Minute 10 | 60 s / 601 / 7,64 MB | 140,2 MB | 33,9 MB | 26,9 MB | 50 |
| zum Vergleich: Puffer abgeschaltet (`--es lookback trim`, 90 s) | 0 | 126,0 MB | 19,7 MB | – | – |
| zum Vergleich: Phase 2 ohne Rückschau (Dauerlauf oben) | – | 112,9 → 120,1 MB (30 min) | – | – | 49–50 |

CPU (aus `/proc/<pid>/stat`, Minute 1–10): **25,9 % eines Kerns** mit Rückschau (`top`: 23–28 %); im selben Lauf mit abgeschaltetem Puffer 27,4 %. Der Mehrverbrauch der Rückschau geht im Emulator im Rauschen unter (der Großteil ist Bild-Dekodieren und -Anzeigen bei eingeschaltetem Bildschirm). Speicher: Die Rückschau kostet ~14 MB (Java-Heap 20 → 34 MB); nach vollem Puffer wächst nichts mehr (Minute 2 → 10: +1,9 MB PSS, Java-Heap gleich, Threads gleich).

## Gefundene und behobene Fehler (Phase 2b)

### Fix G – Rückschau sagte „der Ton ist live“, während kein Ton ankam
`ui/LookbackUi.kt`, `ui/LiveStrip.kt`, `values/strings.xml`, `values-de/strings.xml`. Unten in der Rückschau stand immer „Back to live in N s · the sound is live“ – auch bei Warnung und Alarm (Bild im ersten Durchlauf von Szenario 6). Gemeint war „der Ton wird nicht zurückgespult“, gelesen wird es aber als „Ton ist in Ordnung“. Das widerspricht dem Grundsatz „Stille darf nie wie alles gut aussehen“. Jetzt steht dort bei Warnung, Alarm (auch stummgeschaltet) und Notkanal „Back to live in N s · live sound: see the warning above“ bzw. „Zurück zu live in N s · Live-Ton: siehe Warnung oben“. Neuer Unit-Test `replayFooterSaysTheSoundIsLiveOnlyWhileItIsOk`. Nachher: Szenario 6 wiederholt, Text richtig (`2b-06-*.png`).

### Fix H – Diagnosezeile „- · - fps · - kbit/s · 640×480“ ohne Bild
`ui/ParentScreen.kt`. Fix D (oben) griff nur, solange noch nie ein Bild kam. Nach einem Verbindungsabbruch behält die Anzeige die alte Bildgröße, deshalb stand dort „- · - fps · - kbit/s · 640×480 · RTT - ms“, im Nur-Ton-Modus „VP8 · 0 fps · 31 kbit/s · 640×480“. Jetzt heißt es ohne laufendes Bild (fps unbekannt oder 0) „No picture · … kbit/s · RTT … ms“ bzw. „Kein Bild · …“. Nur Kosmetik.

Keine Fehler in Stopp-Logik, Bilddrehung oder Rückschau-Puffer gefunden. Das Protokoll ist unverändert (keine neuen Nachrichten), deshalb `docs/PROTOCOL.md` unverändert; README ergänzt (Oben-Markierung, `synthUp`, `lookbackFrameId`, Text der Rückschau-Fußzeile).

`gradlew testDebugUnitTest assembleDebug`: ✅ 171 Tests, 0 Fehler (neu: 1 in `LandscapeRotationTest`, 1 in `LiveStripTest`).

## Offen / beobachtet, nicht geändert (Phase 2b)

1. **Alarm schon nach 3,6 s** bei einem WLAN-Schnitt kurz nach einem anderen Alarm (Szenario 3) – gewollte Regel „wacklige Verbindung“ (siehe Offen Nr. 4 oben), kein Fehler.
2. Im **Nur-Ton-Modus** bleiben die alten Rückschau-Bilder bis zu 60 s im Speicher (nicht erreichbar, weil die Knöpfe ausgeblendet sind) und altern dann raus. Unkritisch (wenige MB), man könnte sie sofort freigeben.
3. Eine Rückschau von −60 s zeigt während des ganzen Abspielens „−60 s“ und den Fortschrittsbalken ganz links; „−10 s“ bleibt ausgegraut (älter gibt es nichts). So gewollt.
4. Die Benachrichtigung „Baby unit was stopped“ kam wegen `silentAlarm` ohne Ton; der fallende Zweiklang auf dem Alarm-Kanal wurde aus demselben Grund nicht abgespielt (die Emulatoren sind ohnehin stumm).
5. Emulator: Sensor-Umschaltung langsam (siehe Szenario 4), WLAN braucht nach `svc wifi enable` ~8 s.

## Nicht im Emulator testbar – bitte auf den echten Handys prüfen (Phase 2b)

1. **Bildausrichtung mit echter Kamera:** Pixel 3 (und ein Handy eines anderen Herstellers) als Baby quer links, quer rechts, hochkant und flach legen, jeweils sperren und entsperren: Das Eltern-Bild muss immer quer **und aufrecht** sein (echtes Motiv, z. B. ein Zettel mit Schrift). Baby-Stats `frameRotation`, `deviceRotation`, `cameraSensor`, `gravitySensor`, `gravityAgeMs` (muss bei gesperrtem Handy klein bleiben) notieren. Frontkamera (falls keine Rückkamera) und ein altes Camera1-Gerät, wenn vorhanden.
2. **Rückschau mit echtem Kamerabild:** Größe pro Bild (erwartet 25–50 KB, also 15–30 MB für 60 s), `lookbackCopyMs` mit Hardware-Decoder (Textur-Rücklesen), `lookbackDropped`, CPU und Akku des Eltern-Handys über eine Stunde; das Live-Bild darf dabei nicht ruckeln.
3. **Rückschau bei echtem Speichermangel** (`onTrimMemory` vom System, nicht per Test-Schalter) auf einem Handy mit wenig RAM.
4. **Rückschau und Bildschirm aus / App verlassen** am echten Handy: Die Rückschau endet, nach dem Aufwecken ist das Bild live (in diesem Durchgang nicht wiederholt).
5. **Stopp-Hinweis hörbar:** fallender Zweiklang 3× auf dem Alarm-Kanal bei Medienlautstärke 0, Heads-up-Benachrichtigung mit Ton, Text auf dem Sperrbildschirm des Eltern-Handys.
6. **Stopp bei mehreren Eltern-Geräten** gleichzeitig, und Stopp bei schlechtem WLAN (geht das `bye` verloren, muss Alarm kommen – so gewollt).
7. Wie oben: lauter Alarm, echtes Doze, Herstellereigenheiten.

## Aufräumen (Phase 2b)

App auf beiden Emulatoren mit `am force-stop` beendet, `svc power stayon false`, Sperrbildschirm und Auto-Drehen am Baby-Emulator zurückgesetzt, beide Emulatoren mit `adb -s emulator-5554/5556 emu kill` heruntergefahren; danach kein `emulator.exe`-/`qemu`-Prozess mehr, `adb devices` zeigt nur noch das echte Handy (nicht angefasst).

## Nachtrag: echte Kamera (Pixel 3 als Baby-Gerät, Emulator als Eltern-Gerät)

27.11.2026, Version 0.2.2. Das Pixel 7a war nicht angeschlossen, deshalb lief das Eltern-Gerät im Emulator (Verbindung über das Heim-WLAN zum Pixel 3, Alarm stumm).

| Prüfung | Ergebnis |
|---|---|
| Verbindung Emulator → Pixel 3 | steht, H.264, 640×480, 14–16 Bilder/s, rund 1 Mbit/s |
| Pixel 3 entsperrt, Anzeige quer | gesendetes Bild 640×480 quer |
| Pixel 3 gesperrt (Anzeige springt auf hochkant, Zustand „Dozing“), 45 s | Bild bleibt 640×480 quer, Drehung unverändert, Lagesensor liefert weiter, 60 von 60 Sekunden „OK“, kein Kamera-Neustart |
| Rückblick-Puffer mit echtem Kamerabild | füllt sich, rund 8,6 KB pro Bild (dunkles Bild) |

Nicht geprüft: ob das Bild richtig herum steht (die Kamera lag auf dem Tisch und sah nur Schwarz), der hörbare Alarm, das Eltern-Gerät auf einem echten Handy.

## Nachtrag: beide echten Handys (Pixel 3 = Baby, Pixel 7a = Eltern)

27.11.2026 abends, Version 0.2.2, Alarm im Testmodus stumm (`silentAlarm`), Medienlautstärke am Pixel 7a auf 0.

| Prüfung | Ergebnis |
|---|---|
| Verbindung | direkt im WLAN, H.264, 640×480 quer, 14–16 Bilder/s, rund 1 Mbit/s |
| Medienlautstärke 0 am Eltern-Gerät | sofort Alarm „Du hörst das Baby nicht“ mit Knopf „Lautstärke erhöhen“ (Ursache VOLUME_OFF) |
| Rückblick | Puffer 60 s = 5,1 MB; 3× „−10 s“ → −30 s, läuft vorwärts, nach 30 s von selbst wieder live; Alarm bleibt über dem Rückblick sichtbar |
| WLAN am Baby-Gerät 20 s aus | Herzschlag-Warnung nach 3,0 s, „Baby-Gerät nicht erreichbar“ nach 5,3 s; 9,7 s nach WLAN an wieder Ton (zuerst über den Notkanal), danach Bild |
| Stopp am Baby-Gerät (mit Rückfrage) | Eltern-Gerät endet 0,2 s später ohne Alarm, zeigt „Baby-Gerät wurde gestoppt um 20:28“, kein Neuverbinden |
| Last am Pixel 7a | rund 57 % eines Kerns, 283 MB Speicher (Bildschirm an) |

Aufgefallen (noch offen):
- Baby-Bildschirm zeigt „Camera: none“, obwohl die Kamera läuft und sendet.
- Im Protokoll steht `state=RECONNECTING`, während nur der Lautstärke-Alarm aktiv ist und die Verbindung steht.
- Die Stufen Warnung/Alarm bei WLAN-Ausfall waren hier vom Lautstärke-Alarm überdeckt; gemessen wurden die Ursachen-Wechsel.
- Nach dem Stopp prüfen, ob die Alarm-Benachrichtigung des Eltern-Geräts sicher verschwindet.

Weiter ungeprüft: hörbarer Alarm und Hinweistöne, Ton aus dem Lautsprecher, Bild richtig herum bei aufgestelltem Handy, Stundenlauf.

Nachgebessert und auf beiden Handys nachgeprüft (27.11., 21:26):
- Baby-Bildschirm zeigt jetzt „Camera: back:0“ statt „none“.
- Im Protokoll steht `state=CONNECTED`, wenn nur der Lautstärke-Alarm aktiv ist.
- Nach dem Stopp am Baby-Gerät bleibt am Eltern-Gerät nur der Hinweis „Baby-Gerät wurde gestoppt“; Alarm- und Dauer-Benachrichtigung sind weg (der frühere Verdacht war ein Auslesefehler).

# Nachtrag 0.2.3 – Helligkeit für dunkle Zimmer (Emulatoren)

27.11.2026, Emulatoren `bm_a` (Baby) und `bm_b` (Eltern), Alarm stumm (`silentAlarm`).

| Prüfung | Ergebnis |
|---|---|
| Synthetisches Bild als dunkles Zimmer (`--ez darkRoom true`), Regler per `--ei brightness N` | Stufe 0: synthLuma 20, 14 Bilder/s; 2: +1 EV, synthLuma 40; 4: +2 EV, synthLuma 79 (rxLuma am Eltern-Gerät 89); 5: Restlicht-Modus 5–30 fps, synthLuma 174, Eltern-Gerät 5–6 Bilder/s, Schwelle „Bild veraltet“ 2,2 s; 6: 3–30 fps + Nachtszene, Schwelle 3,0 s; 8/10: Kamera bleibt auf 6, Anzeige ×2 / ×3 |
| Ton und Überwachung während aller Wechsel | durchgehend `level=OK`, kein „Bild veraltet“, keine neue PeerConnection, kein Kamera-Neustart |
| Anzeige | Text unter dem Regler „camera +2 EV · low-light mode: fewer pictures per second (from 3 fps) · night mode · display ×2“; Livebild und Rückblick sichtbar aufgehellt |
| Neuverbinden (Baby-App neu gestartet) | Eltern-Gerät schickt seine Stufe nach dem Hello erneut (Regler 10 → Kamerastufe 6) |
| Eigener Camera2-Capturer mit der Emulator-Kamera | `capturer=camera2-own`, 640×480, Bilder laufen; Kompensation −6..6 × 0,5 EV, fps-Bereiche 2–15, 15–15, 2–30, 30–30. Der Normalbetrieb nutzt dort schon 2–15 fps, daher „Kamera am Anschlag“ für den Restlicht-Modus (ehrlich angezeigt) |

Nicht im Emulator prüfbar (die Emulator-Kamera ignoriert die Belichtungskorrektur, rxLuma blieb 101):
- ob die echte Kamera im dunklen Zimmer mit +EV / Restlicht-Modus wirklich mehr zeigt, wie stark sie rauscht und wie weit die Bildrate fällt;
- ob ein Gerät die Nachtszene oder einen fps-Bereich ablehnt (dann fällt es auf normale Belichtung zurück, Diagnose „camera rejected brightness level …“);
- der Rückfall auf WebRTCs Capturer, falls der eigene die Kamera nicht öffnen kann (`capturer=webrtc-camera2`, `cameraControl=false`, Regler dann nur digital);
- zwei Eltern-Geräte gleichzeitig: die Kamerastufe ist geteilt, das andere Gerät übernimmt sie (`brightnessAdopted`).

# Nachtrag: Helligkeitsregler

27.11.2026, 22:08–22:45. Gleicher Aufbau wie oben: AVDs `bm_a` (Baby, `emulator-5554`) und `bm_b` (Eltern, `emulator-5556`), beide `-no-window -no-audio -no-boot-anim -no-snapshot -gpu swangle`, also **stumm**; beide mit `--ez silentAlarm true`. Baby meist mit `--ez synthetic true`, für Szenario 3 **ohne** (echte Emulator-Kamera „virtual scene“). Alle adb-Befehle mit `-s emulator-55xx`; die echten Handys wurden nicht angefasst. Bilder in `docs/test-phase2/` mit Vorsilbe `2c-`. Die Helligkeit im Bild wurde als mittlere Luma (0–255) des Bildbereichs der Bildschirmfotos gemessen; `rxLuma` ist die Helligkeit des empfangenen Bildes **vor** der digitalen Aufhellung.

Vorher wurden die neun Punkte aus der Code-Prüfung behoben (siehe unten). Beim Test fielen zwei weitere Fehler auf; sie sind ebenfalls behoben und nachgeprüft.

## Ergebnis auf einen Blick

| # | Szenario | Ergebnis | Gemessen |
|---|---|---|---|
| 1 | Regression (synthetisch): 3 min ruhig, dann Baby-WLAN 20 s aus | ✅ | 3 min auf Regler 6 (tiefster Restlicht-Modus, 3 Bilder/s): 181 Zeilen, 179× OK (2× Verbindungsaufbau), Ton 49,5 Pakete/s, kein „Bild veraltet“. Danach 3 min auf Regler 0: immer OK, Ton 50,0/s ohne Lücke, Bild ~14/s. WLAN aus: Warnung **2,6 s**, Neuaufbau 5,6 s, **Alarm 10,6 s** (silenceMs 10093). WLAN an: Alarm aus nach 7,0 s. |
| 2a | Regler per Debug-Befehl und per echtem Schieben (`input swipe`) | ✅ | Debug: 0 → 3 → 5 → 6 → 8 → 2 → 0; Schieben: 4 → 7 → 10 → 6 → 1 → 0 → 5. Das Baby übernimmt jede Stufe nach **unter 0,1 s** (Log-Zeiten, Uhren abgeglichen), das Eltern-Gerät zeigt die bestätigten Werte in der nächsten Sekunde. Werte siehe Tabelle unten. 248 s lang immer OK, Ton 50,0 Pakete/s, **längste Tonlücke 0 s**, `rtcRestarts=0`, `cameraRestarts=0`. |
| 2b | Stufe bleibt erhalten | ✅ | Baby-WLAN 4 s aus → `lightSync=IN_SYNC`, Stufe 5. Eltern-App neu gestartet → IN_SYNC, 5 (gespeichert). Baby-App neu gestartet → Baby meldet 0 Anfragen → **SEND_OWN**, Stufe 5 wieder da. |
| 2c | Mehrere Eltern-Geräte (zweites Eltern-Gerät per `nc` nachgebaut) | ✅ | Eltern-App aus, „FakeParent“ setzt Stufe 2 → Eltern-App startet → **ADOPT** (Regler 3 → 2, nichts überschrieben). Während der Abwesenheit am eigenen Handy verstellt → **SEND_OWN** (die eigene Änderung ist die neueste). Verbunden: die Änderung des anderen Geräts wird übernommen (`brightnessAdopted`). |
| 2d | Kaputte `camera`-Nachrichten | ✅ | `"high"`, fehlend und `null` werden ignoriert, die Verbindung bleibt; `4294967299` wird zu Stufe 6 (nicht mehr zu 3). |
| 3a | Echte Kamera: eigener Capturer | ✅ | `capturer=camera2-own`, 640×480, immer quer (`sentLandscape=true`), Bilder laufen. Kamera: Korrektur −6..6 × 0,5 EV, fps-Bereiche 2–15, 15–15, 2–30, 30–30, keine Nachtszene → `control=true`. |
| 3b | Echte Kamera: Belichtung | ⚠️ Emulator | Stufe 0/2/4/5/6 → `exposureComp` 0 / 1,5 / 3 / 3 / 3 EV wird gesetzt, **aber die Emulator-Kamera ignoriert es**: Bild-Luma 100,1 / 99,9 / 99,9 / 100,0 / 100,0, `rxLuma` immer 101. |
| 3c | Echte Kamera: Restlicht-Modus | ⚠️ Emulator | Nicht möglich: WebRTC wählt bei dieser Kamera schon normal 2–15 fps, einen kleineren Mindestwert gibt es nicht. Die Anzeige sagt das ehrlich: „camera +3 EV · camera at its limit“. Keine Bild-Neustarts, kein Alarm. Den Restlicht-Modus mit sinkender Bildrate zeigt das synthetische Bild (Szenario 2: 15 → 5 → 3 fps, Schwelle „Bild veraltet“ 2000 → 2200 → 3000 ms, nie ausgelöst). |
| 3d | Nur-Ton an/aus, Baby-Bildschirm aus | ✅ | Nur-Ton an: Kamera wirklich zu (`dumpsys media.camera`: „Device 10 is closed“), Eltern-Anzeige „camera is off – applies as soon as the picture is on“. Nur-Ton aus: Kamera wieder an, Stufe 6 sofort wieder angewandt (+3 EV). Baby-Bildschirm 15 s aus: Bilder laufen weiter. |
| 3e | Kamera-Wächter | ✅ | Kamera-App am Baby-Emulator geöffnet (nimmt die Kamera weg): unsere Kamera wird mit Pausen 1, 2, 4, 8, 10 s neu gestartet; der eigene Capturer wird dabei **nicht** aufgegeben (`ownFallback=false`, `ownFailures=0`). Kamera-App zu → Bild nach wenigen Sekunden zurück, Helligkeit wieder angewandt. Eine „hängende“ Kamera ohne Bilder ließ sich im Emulator nicht erzeugen. |
| 4 | Digitale Aufhellung (Regler 6 = ×1, Regler 10 = ×3, gleiche Kamerastufe) | ✅ | Siehe Tabelle unten: Livebild und Rückblick hochkant und quer deutlich heller, `rxLuma` (vor der Aufhellung) bleibt gleich. |
| 5 | Altes Baby-Gerät (per `nc` nachgebaut, ohne `camera_control`) | ✅ | Das Eltern-Gerät schickt keine `camera`-Nachricht, `cameraControl=false`, Text bei Regler 5: „the baby unit's camera cannot be adjusted – this display only · display ×2“. In der Lücke nach dem Verbindungsabbruch bleibt die Aufhellung ×2 (vorher sprang sie auf ×1). Bild `2c-05-parent-old-baby.png`. |

### Regler → Werte (synthetisches Bild, Szenario 2)

| Regler | Kamera (Baby) | Bildrate | Schwelle „Bild veraltet“ | Anzeige |
|---|---|---|---|---|
| 0 | 0 EV, 15–15 fps | ~14/s | 2000 ms | ×1 |
| 1 | +0,67 EV | ~14/s | 2000 ms | ×1 |
| 2 | +1 EV | ~14/s | 2000 ms | ×1 |
| 3 | +1,67 EV | ~14/s | 2000 ms | ×1 |
| 4 | +2 EV | ~14/s | 2000 ms | ×1 |
| 5 | +2 EV, Restlicht 5–30 fps | ~5/s | 2200 ms | ×1 |
| 6 | +2 EV, 3–30 fps, Nachtszene | ~3/s | 3000 ms | ×1 |
| 7 / 8 / 10 | wie 6 | ~3/s | 3000 ms | ×1,5 / ×2 / ×3 |

### Digitale Aufhellung: gemessene Bild-Luma

| Bild | ×1 | ×3 |
|---|---|---|
| Livebild hochkant (synthetisch, dunkles Zimmer, Kamerastufe 6) | 206,8 | 231,8 |
| Livebild quer | 201,0 | 224,4 |
| Rückblick −10 s hochkant | 192,6 | 235,4 |
| Rückblick −10 s quer | 191,5 | 232,7 |
| Livebild hochkant, echte Emulator-Kamera (mittleres Grau, rxLuma 101) | 98,5 | **175,8** |

Das synthetische Bild ist auf Kamerastufe 6 schon sehr hell, daher ist der Unterschied dort kleiner; beim mittelgrauen Kamerabild ist er deutlich. Bilder: `2c-04-live-g1/g3-portrait/landscape.png`, `2c-04-replay-g1/g3-portrait/landscape.png`, `2c-04-realcam-live-s6/s10.png`.

Weitere Bilder: `2c-02-parent-slider-0.png`, `2c-02-parent-slider-5.png`, `2c-03-parent-realcam-level0.png`, `2c-03-baby-realcam.png`, `2c-03-parent-realcam-b0…b6.png`, `2c-03-parent-realcam-after-audioonly.png`.

## Behobene Fehler

Aus der Code-Prüfung:
1. **Eine Kamera ohne jede Einstellmöglichkeit meldete „einstellbar“.** Jetzt gilt `control=true` nur, wenn die Kamera positive Belichtungskorrektur, einen fps-Bereich mit kleinerem Mindestwert oder eine Nachtszene hat. Sonst hellt das Eltern-Gerät über den ganzen Regler digital auf.
2. **Kurze Kamera-Störungen schalteten den eigenen Capturer für immer ab.** Jetzt zählen nur Fehler, die gegen den Capturer sprechen (Sitzung oder Anfrage abgelehnt, oder die Sitzung läuft, aber 5 s kommt kein Bild). „Kamera belegt“, Trennung und Gerätefehler zählen nicht (im Test mit der Kamera-App bestätigt). Nach einem Rückfall wird der eigene Capturer wieder versucht, sobald die Kamera wieder gebraucht wird oder ein Eltern-Gerät die Helligkeit erhöht (höchstens einmal pro Minute).
3. **fps-Bereiche wurden gerundet angefordert** (z. B. 7500..30000 als 7000..30000). Jetzt wird genau der gelistete Bereich angefordert; Bereiche unter 1 fps gehen nicht mehr verloren.
4. **Die Kamera konnte offen bleiben**, wenn sie beim Abbau gerade öffnete. Jetzt wartet das Stoppen (höchstens 3 s), bis das Öffnen fertig ist, und schließt die Kamera.
5. **Ein wieder verbundenes Eltern-Gerät überschrieb die geteilte Stufe** mit seinem gespeicherten Wert. Jetzt entscheidet der erste Status nach dem Hello: gleiche Stufe → nichts; Baby neu gestartet (0 Anfragen) oder hier zwischendurch verstellt → eigene Stufe senden; sonst die Stufe des Babys übernehmen. Neu im Status: `light.seq`.
6. **Der Status direkt nach einer Änderung zeigte noch die alten Kamerawerte** (kurz „Kamera am Anschlag“). Jetzt sagt `light.applied`, ob die Werte schon gelten, und das Baby schickt sofort einen neuen Status, sobald die Kamera sie übernommen hat.
7. **Bei ausgeschalteter Kamera** stand „Kamera am Anschlag“ oder „Auto“. Jetzt: „Kamera ist aus – gilt, sobald das Bild wieder an ist“.
8. **Altes Baby-Gerät: die Aufhellung sprang in jeder Verbindungslücke.** Das Eltern-Gerät merkt sich jetzt (auch über einen Neustart), dass die Kamera nicht folgt.
9. **Eine kaputte `camera`-Nachricht beendete die Verbindung**, riesige Zahlen liefen über. Jetzt wird sie ignoriert bzw. auf 6 begrenzt.

Beim Test gefunden:
10. **Neue PeerConnection, während die Baby-Kamera ausgefallen ist.** Wenn eine andere App die Kamera hatte, baute das Eltern-Gerät nach 8 s „Bild hängt“ die Verbindung neu auf (kurze Tonunterbrechung), obwohl das nichts helfen kann. Jetzt nicht mehr, solange das Baby `camera=failed` meldet.
11. **Neue PeerConnection sofort nach der Rückkehr der Kamera**, bevor das erste Bild kommen konnte. Jetzt bekommt die Kamera wieder 8 s Zeit (wie nach dem Ausschalten von Nur-Ton). Nachgeprüft: Kamera-App auf und zu → `rtcRestarts=0`, Bild nach wenigen Sekunden zurück.

Unit-Tests dazu: `light/BrightnessReviewFixesTest.kt` (neu), `protocol/CameraControlProtocolTest.kt` und `parent/SupervisorTest.kt` erweitert. `testDebugUnitTest` und `assembleDebug` laufen durch.

## Auffällig, aber kein Fehler der App

- Ohne synthetische Quelle liefert das stumme Emulator-Mikrofon (`-no-audio`) meist nur Nullen; das Baby meldet dann richtig „Mikrofon ausgefallen“ und das Eltern-Gerät alarmiert (stumm). Solange die Kamera-App offen ist, nimmt Android unserer App außerdem das Mikrofon weg – auch das wird richtig gemeldet.
- Die Emulator-Kamera ignoriert Belichtungskorrektur und hat keinen kleineren fps-Bereich als den, den WebRTC schon normal wählt.

## Auf den echten Handys im dunklen Zimmer prüfen

Pixel 3 als Baby-Gerät, Zimmer abgedunkelt (nur Nachtlicht oder Licht aus dem Flur):
1. Regler 0 → 4: wird das Bild Stufe für Stufe heller? Wie stark rauscht es bei +3 EV? (`exposureComp`, `rxLuma` im Eltern-Log)
2. Regler 5 und 6: wird das Bild noch heller, und wie weit fällt die Bildrate wirklich (`fpsRange`, Bilder/s am Eltern-Gerät)? Kein „Bild veraltet“, kein Alarm.
3. Regler 7–10: ist die digitale Aufhellung im Livebild und im Rückblick angenehm oder zu körnig?
4. Steht im Text unter dem Regler, was wirklich passiert („camera +… EV“, „low-light mode … (from N fps)“, „night mode“ oder „camera at its limit“)?
5. Diagnose prüfen: lehnt die Kamera eine Einstellung ab („camera rejected brightness level …“)? Bleibt `capturer=camera2-own` die ganze Nacht (`ownFallback=false`)?
6. Taschenlampe/Blitz darf nie angehen.
7. Mit zwei Eltern-Handys: eines verstellt, das andere folgt; ein Handy kurz aus dem WLAN und zurück – es darf die Stufe des anderen nicht überschreiben.
8. Kamera kurz von einer anderen App belegen lassen (Kamera-App öffnen und schließen): das Bild kommt zurück, der Ton läuft ohne neuen Verbindungsaufbau weiter.

## Nachtrag: Helligkeitsregler auf den echten Handys (27.11., Version 0.2.3)

Pixel 3 als Baby-Gerät, Pixel 7a als Eltern-Gerät, Alarm stumm. Das Zimmer war dämmrig, nicht stockdunkel.

| Regler | Kamera | Bildhelligkeit am Eltern-Gerät (0–255) | Bilder pro Sekunde |
|---|---|---|---|
| 0 (Auto) | normal | 80 | 14–16 |
| 2 | +1,5 EV | 135 | 16 |
| 4 | +3 EV | 152 | 16 |
| 5–6 | +3 EV, Schwachlicht-Modus (7–30 Bilder/s erlaubt) | 152 | 14–16 |
| 7–10 | wie 6, zusätzlich Aufhellen am Eltern-Gerät ×1,5 bis ×3 | 152 (Kamera unverändert) | 16 |

- Der Ton lief bei jedem Verstellen durch (50 Pakete pro Sekunde), kein Neuaufbau der Verbindung, kein Kamera-Neustart.
- Gefundener Fehler: Stufe 6 schaltete den Nachtmodus der Kamera ein. Am Pixel 3 ignoriert die Kamera dann die Belichtungskorrektur, das Bild wurde wieder so dunkel wie auf Auto (152 → 80). Der Nachtmodus der Kamera wird deshalb nicht mehr benutzt. Danach nachgemessen: Stufe 6 bleibt bei 152.
- Der Schwachlicht-Modus hat die Bildrate nicht gesenkt, weil das Zimmer dafür noch hell genug war. Ob er in einem wirklich dunklen Zimmer mehr zeigt, ist offen.
- Bei +3 EV sind helle Flächen (weiße Wand) überstrahlt.

Bilder: `test-phase2/2c-real-pixel7a-slider0.png`, `-slider4.png`, `-slider6.png`, `-slider10.png`.

### Dunkles Zimmer (27.11., 23:11 Uhr)

| Regler | Kamera | Bildhelligkeit von der Kamera (0–255) | Bilder pro Sekunde |
|---|---|---|---|
| 0 (Auto) | normal | 30 | 14–16 |
| 2 | +1,5 EV | 55 (vermutlich schwankte das Restlicht) | 16 |
| 4 | +3 EV | 35 | 14 |
| 5–6 | +3 EV, Schwachlicht-Modus | 33–34 | 16 |
| 10 | wie 6, Anzeige ×3 | 29–34, Anzeige sichtbar heller | 14–16 |

- Im Dunkeln ist die Kamera des Pixel 3 schon auf Auto am Anschlag. Die Belichtungskorrektur bringt dort fast nichts mehr.
- Der Schwachlicht-Modus erlaubt 7–30 Bilder pro Sekunde, die Kamera bleibt aber bei 15 und belichtet nicht länger.
- Wirklich heller macht im Dunkeln nur das Aufhellen am Eltern-Gerät (×3). Man erkennt damit Umrisse, das Bild bleibt aber dunkel.
- Ton, Verbindung und Kamera liefen ohne Unterbrechung durch.
- Offen: feste lange Belichtungszeit mit hoher Empfindlichkeit statt Automatik, und stärkeres Aufhellen als ×3.

Bilder: `test-phase2/2c-real-dark-slider0.png`, `-slider4.png`, `-slider6.png`, `-slider10.png`.

# Nachtrag: Kamera wechseln und Vorschau

28.11.2026, 11:58–12:24, Version 0.2.4 (versionCode 6). Aufbau wie bisher: AVDs `bm_a` (Baby, `emulator-5554`, 10.0.2.17) und `bm_b` (Eltern, `emulator-5556`, 10.0.2.16), beide `-no-window -no-audio -no-boot-anim -no-snapshot -gpu swangle`, also **stumm**; Baby und Eltern mit `--ez silentAlarm true`. Alle adb-Befehle mit `-s emulator-55xx`; die echten Handys wurden nicht angefasst (sie waren auch nicht angeschlossen). Bilder in `docs/test-phase2/` mit Vorsilbe `2d-`.

Teil 1 lief mit den **echten Emulator-Kameras** (ohne `synthetic`): Kamera `10` = hinten, „virtual scene“ (Sensor 90°, berechneter Bildwinkel 116°), Kamera `1` = vorne, „emulated“ (Sensor 270°, 78°). Die App nennt sie „Back (wide)“ und „Front“ – die hintere hat den deutlich größeren Bildwinkel. Teil 2 (Rückfall, Lage, Rückblick, Regression) lief mit der synthetischen Quelle (`--ez synthetic true --ez brokenCamera true`: „Back“ Sensor 90°, „Front (wide)“ Sensor 270°, „External“ startet nie). Eltern-Regler auf 4 (Kamera +3 EV, synthetisch +2 EV), damit man sieht, ob die Helligkeit nach jedem Wechsel wieder gesetzt wird.

Vorher wurden die neun Punkte aus der Code-Prüfung behoben (siehe unten). Danach: `gradlew testDebugUnitTest assembleDebug` grün, **239 Tests**, 0 Fehler (6 neue in `CameraReviewFixesTest`).

## Ergebnis auf einen Blick

| # | Szenario | Ergebnis | Gemessen |
|---|---|---|---|
| 1 | Kameras erkennen | ✅ | `cameras=1:Front\|10:Back_(wide)`, `cameraFov=1:78\|10:116`; Helligkeit je Kamera gelesen: hinten −6..6 × 0,5 EV (evMax 3), vorne −24..24 × 0,167 EV (evMax 4). |
| 2 | Wechsel am Baby per Tipp auf die Auswahl (`input tap` auf „Front“ / „Back (wide)“) | ✅ | 2 Wechsel, je 0,35–0,43 s bis zum ersten Bild der neuen Kamera. Baby-Zeile „Camera: Front (chosen here)“. Bilder `2d-02-baby-front-chosen.png`, `2d-02-baby-back-chosen.png`, Eltern `2d-02-parent-front.png`, `2d-02-parent-back.png`. |
| 3 | Wechsel am Baby per Debug-Befehl (`--es camera next` / `--es camera 1`) | ✅ | 3 Wechsel, 0,27–0,52 s. Die Wahl der Kamera, die schon läuft, ändert nichts (kein Neustart). |
| 4 | Wechsel vom Eltern-Gerät (Knopf „Switch camera“ per Tipp und `--es camera next`) | ✅ | 6 Anfragen, 5 fertige Wechsel, je 0,26–0,47 s. Der Knopf schickt jetzt `next`, das Baby löst es auf: zwei schnelle Tipps = vorne und gleich wieder hinten (der zweite Tipp brach den noch offenen Wechsel sauber ab, keine Fehlermeldung). |
| 5 | Bei **jedem** Wechsel (Reihen 2–4, zusammen 2 min 40 s) | ✅ | `pcRestarts=0`, `rtcRestarts=0`, `cameraRestarts=0`, `mediaRebuilds=0`; Ton **50,0 Pakete/s** auf beiden Seiten (pro Sekunde 45–55), `silenceMs` max. 521; Bild am Eltern-Gerät höchstens **496 ms** alt (beim Doppeltipp), sonst ≤ 360 ms, nie „Bild veraltet“; `videoStaleMs` während des Wechsels 12000, sonst 2000. Immer quer (`sentLandscape=true`, 640×480). Helligkeit jedes Mal wieder gesetzt (`exposureComp` 3,00 → kurz 0,00 → 3,00, `lightApplied` wieder `true`). |
| 6 | Vorschau ohne Eltern-Gerät | ✅ | Baby gestartet, Eltern aus: `preview=on`, `cameraWanted=true`, `dumpsys media.camera`: Device 10 offen, nach 12 s 54 Vorschau-Bilder. Bild `2d-01-baby-preview-noparent.png`. |
| 7 | Bildschirm aus (`keyevent 26`) ohne Eltern-Gerät | ✅ | „setup preview hidden“ und „camera off“ in derselben Millisekunde; `dumpsys`: **Device 10 is closed**. Bildschirm an: Vorschau und Kamera wieder an (< 1 s). |
| 8 | Eltern-Gerät schaut zu: Vorschau aus/an per Knopf, Bildschirm aus/an | ✅ | `cameraRestarts=0`, Kamera blieb an (`cameraWanted` immer `true`, kein „camera off/on“ im Log); Bild am Eltern-Gerät max. **123 ms** alt, am Baby max. 116 ms seit dem letzten Kamerabild – also keine Lücke. Bild `2d-03-baby-preview-hidden.png`. |
| 9 | Eltern-Gerät im Nur-Ton-Modus + Vorschau | ✅ | Nur-Ton an: `videoParents=0`, Kamera läuft für die Vorschau weiter (Device 10 offen). Bildschirm aus → Kamera zu (Device 10 closed). An → Kamera an. Nur-Ton aus → Bild wieder da, `cameraRestarts=0`, Ton 50/s. Bild `2d-04-baby-preview-audioonly-parent.png`. |
| 10 | Wahl bleibt nach Neustart | ✅ | „Front“ gewählt, Baby-App beendet und neu gestartet: `cameraId=1`, Eltern zeigt „Front“, Stufe 4 sofort wieder +3 EV. Gespeichert: `baby_camera=1`, `baby_good_camera=1`. |
| 11 | Gespeicherte Kamera gibt es nicht mehr (Einstellung von Hand auf `99`) | ✅ | Start mit „Back (wide)“, `cameraFailed=99 cameraFailReason=missing`, beide Bildschirme: „The saved camera is no longer available – Back (wide) is used.“ Nach dem ersten Bild steht die Einstellung auf `10`. Bilder `2d-05-*.png`. |
| 12 | Kaputte `camera_select`-Nachrichten (nachgebautes zweites Eltern-Gerät „FakeParent“ per Socket an Port 47900) | ✅ | 11 Nachrichten (ohne `id`, `null`, `""`, `"   "`, Zahl, Liste, Objekt, `true`, unbekannte Id, 500 Zeichen, Steuerzeichen): **Verbindung bleibt**, der Status kommt weiter. Ohne brauchbare Id still ignoriert, unbekannte und überlange Ids als „unknown camera“ ignoriert. `"1\u0000\n"` wird zu `1` bereinigt und wechselt (gewollt nachsichtig). Danach `next` und `10` von FakeParent: das echte Eltern-Gerät zeigt beide Wechsel (letzte Änderung gilt, alle sehen sie). |
| 13 | Kamera lässt sich nicht öffnen (synthetisch „External“, vom Eltern-Gerät gewählt) | ✅ | Sofort zurück auf „Back“, Eltern `level=OK`, nie „Bild veraltet“, `rtcRestarts=0`, Ton 50/s. Beide Bildschirme: „External could not be opened – Back is used again.“ Der Zusatz „(chosen on …)“ verschwindet nach dem Rückfall. Bilder `2d-06-*.png`. |
| 14 | **Neu (Fix 1):** unbewiesene Wahl + Neustart | ✅ | Kamera aus (kein Eltern-Gerät, Bildschirm aus), FakeParent wählt „External“ → „the camera is off, used at its next start“. Baby neu gestartet: „External has not delivered a picture yet; falls back to Back if it fails“, Start schlägt fehl → **nach 0,2 s zurück auf Back**, Meldung wie in 13, Einstellung wieder `synthetic-back`. Vorher wäre das Baby in der Neustart-Schleife ohne Bild hängen geblieben. |
| 15 | Bild richtig herum, hinten und vorne, beide Querlagen (synthetisch, Lage per `adb emu sensor set acceleration`) | ✅ | Links quer: hinten `frameRotation=0`, vorne 0; rechts quer: hinten 180, vorne 180. Der Pfeil im Testbild zeigt in allen vier Fällen am Eltern-Gerät nach oben. Bild `2d-07-parent-orientation-overview.png`. |
| 16 | Rückblick über zwei Wechsel | ✅ | Vorne → hinten gewechselt, dann `−10 s`: die Wiedergabe lief über beide Kameras (Bild `2d-08-parent-lookback-2.png` zeigt die vordere), `lookbackGap=false`, keine Fehler und keine verworfenen Bilder, nach 10 s von selbst zurück auf Live. Ton und Überwachung blieben OK. |
| 17 | Regression: 3 min Strom (mit einem Wechsel in der Mitte), dann Baby-WLAN 20 s aus | ✅ | 177× OK, Ton 50,0/s (45,9–54,5), Bild max. 87 ms alt, keine Neustarts. WLAN aus: Warnung **2,4 s**, Neuaufbau 5,5 s, **Alarm 10,6 s** (silenceMs 10221). WLAN an: das Emulator-WLAN war nach 8,9 s zurück, Alarm aus 2,7 s danach. Kamera danach weiter „Front (wide)“. |
| 18 | Deutsche Oberfläche | ✅ | „Kamera: Hinten (hier gewählt)“, Auswahl „Hinten / Vorne (Weitwinkel) / Extern“. Bild `2d-09-baby-german-chosen-here.png`. |

Nicht im Emulator prüfbar:
- **Spiegelung der Frontkamera:** Die Emulator-Frontkamera zeigt nur ein bewegtes Farbmuster ohne Schrift, das synthetische Testbild zeichnet den Pfeil immer zur echten Oberseite. „Nicht gespiegelt“ geht nur am echten Handy (Schrift vor die Kamera halten).
- **Rückfall auf WebRTCs Aufnehmer bei einem Kamerawechsel (Fix 3)** und **langsames Schließen der alten Kamera (Fix 2):** Der eigene Aufnehmer kommt mit beiden Emulator-Kameras zurecht, und die Emulator-Kamera schließt in Millisekunden.

## Behobene Fehler (aus der Code-Prüfung)

1. **Wahl wurde gespeichert, bevor die Kamera ein Bild geliefert hat; nach Neustart oder Neuaufbau gab es keinen Rückweg** (zwei Prüfpunkte mit derselben Ursache). Jetzt werden zwei Werte gespeichert: die Wahl (für den nächsten Start) und die letzte Kamera, die wirklich ein Bild geliefert hat. Ein neu gebauter Kamera-Wächter (Neustart der App, Neuaufbau nach Mikrofon-Fehler) bekommt die letzte gute Kamera als Rückweg, ohne gute Kamera die Standardkamera. Geprüft in Szenario 14, Unit-Test `startFallbackIsTheLastGoodCamera`.
2. **Die 5-s-Frist zählte schon, während die alte Kamera noch schloss.** Die Frist zählt jetzt ab dem Moment, in dem `startCapture` der neuen Kamera wirklich läuft.
3. **Eine Kamera, die nur unser eigener Aufnehmer nicht kann, wurde nie mit WebRTCs Aufnehmer versucht.** Lehnt die neue Kamera die Sitzung unseres Aufnehmers ab (oder liefert trotz Sitzung kein Bild), wird sie einmal mit WebRTCs Aufnehmer geöffnet (Helligkeit dann nur digital), erst danach geht es zurück. „Eigener Aufnehmer aus“ gilt jetzt pro Kamera, damit eine schwierige Kamera den anderen nicht die Helligkeitssteuerung nimmt.
4. **Schnelle Tipps auf „Kamera wechseln“ landeten bei drei Kameras zweimal auf derselben.** Das Eltern-Gerät schickt jetzt `{"type":"camera_select","id":"next"}`, das Baby rechnet von der Kamera aus, die es gerade wirklich benutzt (auch nach einer Änderung am Baby-Gerät dazwischen). Geprüft in Szenario 4.
5. **„baby unit“ stand englisch in der deutschen Oberfläche, und „gewählt an …“ blieb nach einem Rückfall stehen.** Jetzt „Kamera: Hinten (hier gewählt)“ bzw. „(chosen here)“ aus den Textdateien, und nach einem Rückfall verschwindet der Zusatz. Geprüft in Szenarien 13 und 18.
6. **Kamera-Ids über 32 Zeichen wurden abgeschnitten** (Camera1-Geräte heißen z. B. „Camera 0, Facing back, Orientation 90“, 37 Zeichen). Grenze jetzt 64 Zeichen. Unit-Test `camera1NamesFitTheIdLimit`.
7. **Das Eltern-Gerät liest nur 8 Kameras.** Das Baby schickt jetzt höchstens 8 und nimmt die aktuelle immer mit hinein. Unit-Tests `wireListIsCappedButKeepsTheCurrentCamera`, `wireListSurvivesTheParentsDecoder`.
8. Siehe 1.
9. **Während des Wechsels zeigte das Eltern-Gerät nach 2 s einen roten Rahmen („Bild veraltet“).** Solange das Baby `switching` meldet (auch beim Zurückgehen nach einem Fehlschlag und beim Start mit einer noch unbewiesenen Kamera), gilt das Bild erst nach 12 s als veraltet. Das schiebt auch den Neuaufbau der Verbindung wegen fehlenden Bildes auf mindestens 36 s – ein Kamerawechsel kann die Verbindung (und damit den Ton) also nicht neu starten lassen. Geprüft in Szenario 5 (`videoStaleMs` 12000 während des Wechsels), Unit-Test `staleTimeIsLongerWhileTheBabySwitchesCameras`.

## Beim Test gefunden

- Keine neuen Fehler in Kamerawechsel oder Vorschau. Geändert wurde nur der Text „gewählt an „Baby-Einheit““ → „hier gewählt“ (las sich holprig).
- **Emulator-Mikrofon:** Mit echter Kamera (ohne `synthetic`) liefert das stumme Emulator-Mikrofon (`-no-audio`) nach einer Weile nur noch Nullen; das Baby meldet dann richtig „Mikrofon ausgefallen“, und das Eltern-Gerät alarmiert (stumm). Das stand schon im Bericht zu 0.2.3. Diesmal begann es zweimal direkt nach einem Wechsel auf die hintere „virtual scene“-Kamera und einmal beim Ausschalten des Bildschirms (die Kamera lief dabei durch); Dauerlast auf dem Emulator und das Ein-/Ausblenden der Vorschau lösten es nicht aus. Die App lief weiter: Tonpuffer kamen alle paar Millisekunden (`samplesAgeMs` klein), WebRTC schickte durchgehend 50 Pakete/s, keine Neustarts, und Android meldete die Aufnahme nie als „silenced“. Nach einem Neustart der App kam wieder Rauschen. Wahrscheinlich ein Emulator-Effekt – **am Pixel 3 unbedingt mit echtem Ton gegenprüfen** (Punkt 3 der Liste unten).

## Prüfliste für die echten Handys (Pixel 3 als Baby: hinten, vorne, vorne Weitwinkel)

1. **Welche Kameras zeigt die App?** Stats-Zeile `cameras=` und `cameraFov=` notieren. Erwartung: hinten (~75°), vorne (~75–80°), vorne Weitwinkel (~95–100°) → „Hinten“, „Vorne“, „Vorne (Weitwinkel)“. Fehlt die Weitwinkel-Kamera, steckt sie hinter einer logischen Kamera (in der App nicht wählbar, siehe README) – dann `dumpsys media.camera` ablegen.
2. **Stimmt „Weitwinkel“?** Jede Kamera wählen und vergleichen, ob die als „(Weitwinkel)“ bezeichnete wirklich mehr vom Zimmer zeigt.
3. **Ton beim Wechseln:** Am Baby leise Musik laufen lassen, am Eltern-Gerät zuhören, 5× wechseln (am Baby und am Eltern-Gerät). Der Ton darf nicht aussetzen; Stats `mic=OK`, `nonZeroAgeMs` klein, `pcRestarts=0`, `rtcRestarts=0`.
4. **Vorne nicht gespiegelt und richtig herum:** Ein Blatt mit großer Schrift vor die Frontkamera(s) halten, Baby in beiden Querlagen hinstellen. Am Eltern-Gerät muss die Schrift lesbar (nicht spiegelverkehrt) und aufrecht sein, ebenso in der Vorschau am Baby.
5. **Helligkeit je Kamera:** Regler auf 4, dann wechseln: Der Text unter dem Regler zeigt nach dem Wechsel wieder „camera +X EV“ (`lightApplied=true`).
6. **Vorschau:** App öffnen ohne Eltern-Gerät → Vorschau läuft; Bildschirm sperren → das grüne Kamera-Symbol in der Statusleiste verschwindet (Kamera zu), wenn kein Eltern-Gerät Bild will. Mit Eltern-Gerät: sperren/entsperren und „Vorschau ausblenden“ → kein Ruckeln am Eltern-Gerät.
7. **Scrollen mit Vorschau:** Baby-Bildschirm mit laufender Vorschau rauf und runter schieben – Bildfehler (Flackern, verschobene Fläche)?
8. **Neustart:** Weitwinkel wählen, App beenden und neu starten → wieder Weitwinkel.
9. **Kamera belegt:** Während die App läuft, die Kamera-App öffnen und wieder schließen. Kommt das Bild von selbst zurück? Und: eine Kamera wählen, während die Kamera-App sie belegt – die App geht zurück zur vorigen und sagt es (ein späterer Versuch ist dann wieder von Hand nötig).
10. **Langlauf:** 1 h mit der vorderen Weitwinkel-Kamera (Wärme, Akku, Bildrate).

## Aufräumen

Beide Emulatoren mit `adb emu kill` beendet, `adb devices` danach leer. Die App-Einstellungen in den Emulatoren stehen auf Kamera `10` (echt) bzw. `synthetic-back` (synthetisch).
