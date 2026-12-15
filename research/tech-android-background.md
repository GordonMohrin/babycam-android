# Android 13-17: Dauerbetrieb von Kamera/Mikrofon bei Bildschirm aus (Babyphone)

Stand der Recherche: 27.11.2026. Quellen sind fast ausschliesslich die offizielle Android-Doku (developer.android.com), dazu dontkillmyapp.com.
Seitentexte wurden als Daten behandelt, nicht als Anweisungen.

Kennzeichnung der Aussagen:
- **[V]** = in einer abgerufenen Quelle direkt belegt (URL daneben).
- **[A]** = Ableitung / Schlussfolgerung von mir aus belegten Fakten. Muss auf echten Geraeten getestet werden.
- **[U]** = Allgemeinwissen oder Erinnerung, in dieser Recherche NICHT gegen eine Quelle geprueft. Vor dem Verlass darauf verifizieren.

Hinweis zu API-Namen: Android 13 = API 33, 14 = 34, 15 = 35, 16 = 36, 17 = 37.
Ob Android 17 zum Zeitpunkt der Recherche final ausgerollt ist, habe ich nicht geprueft. Die Doku-Seiten fuer 17 existieren und nennen "Beta 3" an einer Stelle (Audio-Hardening), daher koennen sich Details noch aendern.

---

## 0. Management-Zusammenfassung (die 12 Dinge, die zaehlen)

1. **Babyeinheit = Foreground Service mit `camera|microphone`.** Er muss gestartet werden, waehrend die App sichtbar ist (Nutzer tippt "Start"). Danach darf der Bildschirm aus gehen, Kamera und Mikro laufen weiter. [V] fg-service-types, restrictions-bg-start
2. **Nach Neustart oder Absturz kann der Dienst Kamera/Mikro NICHT selbststaendig neu starten.** BOOT_COMPLETED-Receiver duerfen `camera` und `microphone` Dienste nicht starten, und Kamera/Mikro-Dienste aus dem Hintergrund bekommen keinen Zugriff (while-in-use). [V] Konsequenz: Wiederanlauf braucht eine Nutzeraktion (Tipp auf Benachrichtigung = zulaessige Ausnahme) und die Elterneinheit muss den Ausfall melden. Das Verhalten bei START_STICKY nach Prozess-Kill ist nicht dokumentiert, siehe 2.4. [U]
3. **Die Elterneinheit ist der Wachhund.** Weil die Babyeinheit sich nicht zuverlaessig selbst heilen kann, muss die Elterneinheit "Verbindung weg / Bild eingefroren / Ton stumm" aktiv als Alarm melden (Heartbeat, Totmannschalter).
4. **Elterneinheit-Wiedergabe = Foreground Service `mediaPlayback`, ebenfalls aus dem Vordergrund gestartet.** Ab Android 17 ist das fuer Audio im Hintergrund praktisch Pflicht (Background Audio Hardening): ohne passenden FGS wird Audio stumm unterdrueckt, ohne Fehlermeldung. [V] bg-audio
5. **Lokales Netz: ab Target SDK 37 braucht die App die Runtime-Permission `ACCESS_LOCAL_NETWORK`** (Gruppe NEARBY_DEVICES), sonst scheitern TCP/UDP im LAN, auch ueber OkHttp/Sockets. Bei Target 36 oder niedriger wird sie implizit ueber INTERNET gewaehrt. [V] local-network-permission
6. **WifiLock hilft bei Bildschirm aus auf Android 14+ nicht mehr wie frueher:** `WIFI_MODE_FULL_HIGH_PERF` ist seit API 34 deprecated und wird auf `WIFI_MODE_FULL_LOW_LATENCY` abgebildet, und dieser Lock ist nur aktiv bei Bildschirm AN und App im Vordergrund. [V] WifiManager-Referenz. Das ist ein starkes Argument fuer den "Schwarzbild-Nachtmodus" (Bildschirm an, dunkel) als Standard oder Fallback fuer die Babyeinheit.
7. **Strom: Babyeinheit immer am Ladegeraet betreiben.** Doze greift laut Doku bei "unplugged and stationary", und App Standby wird beim Anstecken aufgehoben. [V] doze-standby
8. **Batterie-Optimierung ausnehmen (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`)** ist Play-seitig eingeschraenkt; die Android-Doku listet "Safety app" ausdruecklich als akzeptablen Anwendungsfall. Ob ein Babyphone darunter faellt, entscheidet Play-Review. [V] fuer die Tabelle, [A] fuer die Einordnung.
9. **OEM-Killer (Xiaomi, Huawei, OnePlus, Samsung, Oppo) sind das groesste reale Risiko**, nicht die AOSP-Regeln. Loesung: gefuehrtes Onboarding, Selbsttest ueber Nacht, Exit-Reason-Logging, Alarm bei Ausfall.
10. **Alarm auf der Elterneinheit:** eigener Alarmton auf `USAGE_ALARM`, Notification-Channel mit hoher Wichtigkeit, optional DND-Bypass (benoetigt vom Nutzer erteilten Zugriff auf Nicht-stoeren-Richtlinie). Full-Screen-Intent ist ab Android 14 (Target 34+) auf Anruf- und Wecker-Apps beschraenkt, also nicht verlassbar. [V]
11. **NSD (mDNS) nie als einziger Weg.** Kopplung per QR-Code (IP, Port, Schluessel) plus mDNS zum Wiederfinden plus manuelle IP als Notnagel. Ab Android 17 betrifft die lokale-Netz-Permission auch UDP-Broadcast und mDNS. [V]
12. **Mikrofon-Quelle konfigurierbar machen** (MIC / UNPROCESSED / VOICE_COMMUNICATION / CAMCORDER) und mit leisen Geraeuschen testen. Auf `VOICE_COMMUNICATION` lauert laut Doku Echo-Cancellation und Auto-Gain, das leises Atmen wegfiltern kann [A].

---

## 1. Foreground-Service-Typen im Detail

Quelle: https://developer.android.com/develop/background-work/services/fgs/service-types

Ab Android 14 (API 34) und Target 34+ muss jeder FGS mindestens einen Typ im Manifest deklarieren, plus die Typ-Permission zusaetzlich zu `FOREGROUND_SERVICE`. [V]

| Typ | Manifest-Permission | Runtime-Voraussetzung | BOOT_COMPLETED-Start (Target 15+) | Zeitlimit | Fuer uns |
|---|---|---|---|---|---|
| `camera` | `FOREGROUND_SERVICE_CAMERA` | `CAMERA` gewaehrt; unterliegt while-in-use | **verboten** [V] | keins dokumentiert [V]* | Babyeinheit (Pflicht) |
| `microphone` | `FOREGROUND_SERVICE_MICROPHONE` | `RECORD_AUDIO` gewaehrt; while-in-use | **verboten** (schon seit Android 14) [V] | keins dokumentiert* | Babyeinheit (Pflicht); Elterneinheit nur fuer Sprechen zum Kind |
| `mediaPlayback` | `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | keine | **verboten** [V] | keins dokumentiert* | Elterneinheit (Audio/Video-Wiedergabe) |
| `connectedDevice` | `FOREGROUND_SERVICE_CONNECTED_DEVICE` | mindestens eine von: CHANGE_NETWORK_STATE, CHANGE_WIFI_STATE, CHANGE_WIFI_MULTICAST_STATE, NFC, TRANSMIT_IR (Manifest) oder BLUETOOTH_*/UWB (Runtime) oder USB | in der Boot-Liste nicht aufgefuehrt [V] | keins dokumentiert* | optional, siehe unten |
| `specialUse` | `FOREGROUND_SERVICE_SPECIAL_USE` | keine | nicht aufgefuehrt | keins | Notnagel, braucht Begruendung im Manifest und Play-Review |
| `shortService` | keine | keine | -- | ca. 3 min | **nicht verwenden** (zaehlt auch nicht als Hintergrund-Audio-FGS ab 17) |
| `dataSync` | `..._DATA_SYNC` | keine | verboten | 6 h pro 24 h (Target 35+) | **nicht verwenden** (Timeout!) |

\* Die Doku nennt Timeouts nur fuer `dataSync`, `mediaProcessing` (6 h/24 h) und `shortService`. https://developer.android.com/develop/background-work/services/fgs/timeout [V]. Dass `camera`/`microphone` nie ein Limit bekommen, ist daraus nur indirekt abgeleitet [A]. Die Android-17-Release-Notes (https://developer.android.com/about/versions/17/release-notes) habe ich nicht gelesen, dort koennten weitere FGS-Aenderungen stehen [U].

Wichtig: **Nicht `dataSync` waehlen**, nur weil es keine Runtime-Voraussetzung hat. Das 6-Stunden-Limit wuerde die Babyeinheit in jeder Nacht abschiessen (RemoteServiceException, wenn `onTimeout` nicht reagiert). [V]

### Empfehlung Typen

- **Babyeinheit:** `android:foregroundServiceType="camera|microphone"`.
  Falls spaeter auch Wiedergabe (Schlaflied) auf der Babyeinheit: separater Service `mediaPlayback` oder Typ ergaenzen.
- **Elterneinheit:** `mediaPlayback` (Wiedergabe des Streams). Wenn zusaetzlich Sprechen zum Kind: `microphone` nur waehrend des Sprechens, gestartet durch Nutzeraktion.
- `connectedDevice` ist fachlich unpassend (gedacht fuer Bluetooth/USB/NFC-Peripherie); die Doku erwaehnt "network connection" als Beispiel [V], aber `mediaPlayback` ist der semantisch sauberere Typ und hat die Audio-Hardening-Anbindung. [A]

### Play-Console-Pflicht

Bei Target 14+ muessen die FGS-Typen in der Play Console unter Richtlinien > App-Inhalte deklariert werden (Details: https://support.google.com/googleplay/android-developer/answer/13392821). [V] aus der Typen-Seite. Fuer Kamera/Mikro verlangt Play dort in der Praxis eine Beschreibung und ein Demo-Video [U].

---

## 2. While-in-use-Regel, Start aus dem Hintergrund, Neustart/Absturz

Quelle: https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start

### 2.1 Kernaussagen [V]

- Ab Target 12: FGS-Start aus dem Hintergrund ist verboten (`ForegroundServiceStartNotAllowedException`), ausser Ausnahmen.
- Zusaetzlich fuer `camera`/`microphone`/`location`: Der FGS darf nicht im Hintergrund **erzeugt** werden, auch nicht mit einer Ausnahme, weil die App die while-in-use-Permission dann nicht hat. Ab Android 14 gibt es sofort `SecurityException` (Target 14+).
- `PermissionChecker.checkSelfPermission()` taeuscht: liefert GRANTED auch im Hintergrund.
- Ausnahmen, bei denen ein im Hintergrund gestarteter Dienst trotzdem while-in-use-Zugriff hat: Start durch Systemkomponente, durch Interaktion mit **Benachrichtigung**, App-Widget, PendingIntent einer anderen sichtbaren App, Device-Owner-DPC, VoiceInteractionService, `START_ACTIVITIES_FROM_BACKGROUND`.
- Logcat-Hinweis bei Verstoss: `Foreground service started from background can not have location/camera/microphone access: service SERVICE_NAME`.

### 2.2 Konsequenz fuer den Start

Start nur aus einer sichtbaren Activity (Button "Babyphone starten") oder aus einer Benachrichtigungs-Aktion, die der Nutzer tippt. Danach darf die App in den Hintergrund und der Bildschirm aus gehen. Doku zum Typ `camera`: "Continue to access the camera from the background, such as video chat apps". [V]

### 2.3 Nach Neustart (BOOT_COMPLETED) [V]

- Ab Target 15: BOOT_COMPLETED-Receiver duerfen `dataSync`, `camera`, `mediaPlayback`, `phoneCall`, `mediaProjection`, `microphone` nicht als FGS starten, sonst `ForegroundServiceStartNotAllowedException`. https://developer.android.com/about/versions/15/behavior-changes-15
- Fuer `microphone` galt das schon seit Android 14.
- Test: `adb shell am compat enable FGS_BOOT_COMPLETED_RESTRICTIONS <pkg>` und `adb shell am broadcast -a android.intent.action.BOOT_COMPLETED <pkg>`.

**Design-Folge:** Nach einem Reboot kann die Babyeinheit nicht "von allein" wieder senden. Statt zu scheitern:
1. Boot-Receiver (RECEIVE_BOOT_COMPLETED) postet eine hochpriorisierte Benachrichtigung "Babyphone nach Neustart fortsetzen, hier tippen".
2. Tipp startet Activity oder Service-Aktion (Notification-Interaktion ist eine dokumentierte Ausnahme). [V]
3. Die Elterneinheit erkennt "Baby offline" und alarmiert (siehe Abschnitt 11).
4. Optional: Auf der Babyeinheit eine Android-"App pinning"/Kiosk-Strategie oder dedizierte Telefon-Einstellungen empfehlen (Auto-Bildschirmsperre, Auto-Update/Neustart aus). [U]

### 2.4 Nach Absturz / Prozess-Kill [A]/[U]

Die Doku beschreibt `START_STICKY`-Wiederanlauf und while-in-use nicht ausdrucklich (meine Abfrage der Seite lieferte dazu nichts). Aus den Regeln folgt: Ein vom System neu gestarteter Dienst laeuft im Hintergrund; ob er als "von einer Systemkomponente gestartet" zaehlt und while-in-use bekommt, ist unklar. Nach Praxisberichten bekommt er Kamera/Mikro nicht [U].
**Nicht darauf verlassen.** Pflichttest (siehe Testplan): `adb shell am kill <pkg>`, `adb shell am crash <pkg>`, Prozess per `kill` beenden und beobachten, ob Kamera/Mikro wieder liefern oder die Logzeile "can not have ... camera/microphone access" erscheint.
Strategie unabhaengig vom Ergebnis: Crash erkennen, Benachrichtigung "Tippen zum Fortsetzen" posten, Elterneinheit alarmieren, `ApplicationExitInfo` beim naechsten Start auslesen und loggen. [A]

### 2.5 Weitere Hintergrund-Start-Ausnahmen, die hier NICHT helfen

- Ausnahme "Nutzer schaltet Batterieoptimierung fuer die App aus" erlaubt FGS-Start aus dem Hintergrund [V], aber camera/microphone brauchen trotzdem while-in-use. Die while-in-use-Ausnahmeliste enthaelt diese Ausnahme nicht. [V/A]
- `SYSTEM_ALERT_WINDOW` ab Target 15 nur mit sichtbarem Overlay. [V] Nicht verwenden.
- Exakter Alarm: "not affected by foreground service launch restrictions" [V] (alarms-Doku), aber auch das gibt keine while-in-use-Rechte [A].
- FCM High-Priority ist ebenfalls eine Start-Ausnahme [V], widerspricht aber dem lokalen/ohne-Dritte-Ansatz des Projekts. Nur der Vollstaendigkeit halber erwaehnt.

---

## 3. Berechtigungen je API-Stufe

Quellen: fg-service-types, notification-permission (https://developer.android.com/develop/ui/views/notifications/notification-permission), local-network-permission.

| Permission | Wo | ab API | Zweck / Anmerkung |
|---|---|---|---|
| `CAMERA` (Runtime) | Baby | immer | Pflicht |
| `RECORD_AUDIO` (Runtime) | Baby (Eltern bei Sprechfunktion) | immer | Pflicht |
| `FOREGROUND_SERVICE` | beide | 28 | normal, nur Manifest |
| `FOREGROUND_SERVICE_CAMERA` | Baby | 34 | normal |
| `FOREGROUND_SERVICE_MICROPHONE` | Baby | 34 | normal |
| `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | Eltern | 34 | normal |
| `POST_NOTIFICATIONS` (Runtime) | beide | 33 | siehe 3.1 |
| `WAKE_LOCK` | beide | immer | PARTIAL_WAKE_LOCK und WifiLock (WifiLock braucht WAKE_LOCK laut Referenz [V]) |
| `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE` | beide | immer | Netzzugriff, Netzstatus |
| `CHANGE_WIFI_MULTICAST_STATE` | beide | immer | MulticastLock (mDNS) auf aelteren Plattformstaenden, siehe 12 |
| `ACCESS_LOCAL_NETWORK` (Runtime, Gruppe NEARBY_DEVICES) | beide | **37** (nur bei Target 37+) | siehe 3.2 |
| `NEARBY_WIFI_DEVICES` | -- | 33 | **fuer uns nicht noetig.** In Android 16 war es nur die temporaere Opt-in-Freigabe fuer Local-Network-Tests, jetzt deprecated [V] |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | beide (optional) | 23 | Play-Policy-Risiko, siehe 6 |
| `USE_FULL_SCREEN_INTENT` | Eltern (optional) | 29 / eingeschraenkt ab 34 | siehe 10 |
| `ACCESS_NOTIFICATION_POLICY` | Eltern (optional) | 23 | Zugriff auf Nicht-stoeren-Richtlinie, nur durch Nutzer in den Einstellungen erteilbar |
| `RECEIVE_BOOT_COMPLETED` | beide | immer | nur um nach Reboot die "Fortsetzen"-Benachrichtigung zu posten |
| `SCHEDULE_EXACT_ALARM` / `USE_EXACT_ALARM` | Eltern (optional) | 31 / 33 | siehe 9.3 |

### 3.1 POST_NOTIFICATIONS [V]

- Android 13+: Runtime-Permission, Benachrichtigungen sind bei Neuinstallation standardmaessig aus.
- FGS startet auch ohne die Permission ("Apps don't need to request the POST_NOTIFICATIONS permission in order to launch a foreground service"), die Benachrichtigung muss aber da sein. Bei Ablehnung sieht der Nutzer FGS nur im Task-Manager, nicht in der Leiste.
- **Fuer uns kritisch:** Ohne POST_NOTIFICATIONS keine Alarm-Benachrichtigungen auf der Elterneinheit. Permission frueh im Onboarding anfordern und bei Ablehnung die App als "nicht alarmfaehig" markieren (roter Hinweis, kein Start moeglich).
- Bei Target unter 33 zeigt das System den Dialog selbst beim ersten Activity-Start nach Kanal-Erzeugung. Wir targeten hoeher, also steuern wir den Zeitpunkt selbst. [V]
- `areNotificationsEnabled()` vor jedem Start pruefen, ebenso ob der Alarm-Kanal vom Nutzer stummgeschaltet wurde (`NotificationChannel.getImportance()`). [A]

### 3.2 ACCESS_LOCAL_NETWORK (Android 16/17), Details

Quellen: https://developer.android.com/privacy-and-security/local-network-permission, https://developer.android.com/about/versions/17/behavior-changes-17, https://developer.android.com/about/versions/16/behavior-changes-16

**Zeitstrahl [V]**
- Android 16 (API 36): Opt-in per `adb shell am compat enable RESTRICT_LOCAL_NETWORK <pkg>` plus Reboot; Freigabe ueber `NEARBY_WIFI_DEVICES`. Diese Anleitung ist inzwischen **deprecated**.
- Android 17 (API 37): Erzwingung fuer Apps mit **Target SDK 37+**. Permission `ACCESS_LOCAL_NETWORK`, Teil der Gruppe `NEARBY_DEVICES`. Wer schon eine andere NEARBY_DEVICES-Permission (z. B. Bluetooth) gewaehrt hat, wird nicht nochmal gefragt.
- Apps mit Target **36 oder niedriger**: Zugriff bleibt ueber INTERNET implizit erlaubt (temporaer, bis Target auf 37 steigt). Doku ausdruecklich: bei Target < 37 `ACCESS_LOCAL_NETWORK` weder ins Manifest noch zur Laufzeit anfordern.

**Was betroffen ist [V]:** Alles Netzwerk, Raw-Sockets, OkHttp/Cronet, WebView (erbt Status), `.local`-Aufloesung:
- Ausgehende TCP-Verbindung: Permission noetig
- Eingehende TCP-Verbindung annehmen: Permission noetig
- UDP senden und empfangen (unicast, multicast, broadcast): Permission noetig
- Ausnahme: DNS-Server im LAN auf Port 53.
- Definition "lokales Netz" (Android-16-Seite): link-local 169.254/16, CGNAT 100.64/10, RFC1918 (10/8, 172.16/12, 192.168/16), IPv6 link-local u. a., zusaetzlich Multicast 224.0.0.0/4, ff00::/8 und Broadcast 255.255.255.255. Mobilfunk und VPN sind ausgenommen.

**Fehlerbilder [V]:** TCP-Connect -> Timeout; UDP und sonstige Verweigerung -> `EPERM`; NDK: `android_getnetworkblockedreason(fd)` liefert `ANDROID_NETWORK_BLOCKED_REASON_LNP`.

**Zwei Pfade fuer Target 37+ [V]:**
- Pfad A, Picker: `NsdManager` mit `DiscoveryRequest.FLAG_SHOW_PICKER` zeigt einen System-Dialog, der Nutzer waehlt EIN Geraet, die App darf dessen Adresse ohne `ACCESS_LOCAL_NETWORK` ansprechen (Grant bleibt ueber Reboots). Die NsdManager-Referenz erwaehnt zusaetzlich: **das Bewerben (Registrieren) eines eigenen Dienstes braucht immer `ACCESS_LOCAL_NETWORK`** (Code-Kommentar im Beispiel "Note this always requires the ACCESS_LOCAL_NETWORK permission"). https://developer.android.com/reference/android/net/nsd/NsdManager
- Pfad B, Runtime-Permission (breiter Zugriff): erforderlich fuer "komplexe Faelle wie Smart Home". Der Doku-Zaehler-Reset-Mechanismus erlaubt erneutes Anfragen nach frueherer Ablehnung der NEARBY_DEVICES-Gruppe.

**Folgerung fuer das Babyphone [A]**
- Die Babyeinheit nimmt eingehende Verbindungen an (oder sendet UDP/RTP) -> braucht bei Target 37 die Permission. Picker-Pfad reicht nicht, weil er nur die Gegenseite (Ausgehend zum gewaehlten Geraet) befreit.
- Wir brauchen Pfad B. Onboarding-Schritt "Zugriff auf Geraete in der Naehe/lokales Netzwerk erlauben", mit Erklaerung. Wenn verweigert oder spaeter widerrufen: harte Warnung, kein Start; Widerruf zur Laufzeit erkennen (Verbindungsabbrueche mit EPERM/Timeout) und in den Status uebersetzen ("Lokales Netzwerk blockiert").
- Entscheidung Target: zunaechst Target 36 + compileSdk 37, Verhalten in einer Android-17-VM mit `targetSdk 37` getrennt testen; spaeter auf 37 heben. Mit Target 36 bleibt LAN implizit offen [V]. Wann Play Neu-Apps/Updates auf Target 37 zwingt, habe ich nicht geprueft [U].
- Manifest-Snippet siehe Abschnitt 14 (nur fuer Target-37-Variante).

---

## 4. Wake Locks, WifiLock, Doze, App Standby

### 4.1 WifiLock [V]

Quelle: https://developer.android.com/reference/android/net/wifi/WifiManager (Konstanten) und https://developer.android.com/reference/android/net/wifi/WifiManager.WifiLock

- `WIFI_MODE_FULL`: deprecated seit API 29, "non-functional and will have no impact".
- `WIFI_MODE_FULL_HIGH_PERF` (API 12): **deprecated seit API 34**. Jede Anfrage wird automatisch durch `WIFI_MODE_FULL_LOW_LATENCY` ersetzt. Urspruenglich: kein Wi-Fi-Powersave, aktiv auch bei Bildschirm aus oder App im Hintergrund, Beispiel "Sprachanruf nach Bildschirm aus".
- `WIFI_MODE_FULL_LOW_LATENCY` (API 29): "Wi-Fi will operate with a priority to achieve low latency". Drei Einschraenkungen:
  1. nur aktiv bei Verbindung zu einem Access Point
  2. **nur aktiv bei Bildschirm AN**
  3. **nur aktiv, wenn die erwerbende App im Vordergrund laeuft**
  Nebenwirkungen: mehr Akkuverbrauch, evtl. weniger Durchsatz, seltenere Wi-Fi-Scans (Roaming zum besten AP kann leiden).
- Wer beide Locks haelt: LOW_LATENCY gilt bei Vordergrund + Bildschirm an, HIGH_PERF sonst. (Nur bis API 33 sinnvoll, ab 34 wird HIGH_PERF umgemappt.)
- WifiLock kann weder "Wi-Fi aktiviert" noch Flugmodus uebersteuern. Braucht `WAKE_LOCK`.

**Folgerung [A]:**
- Android 13 und aelter: `WIFI_MODE_FULL_HIGH_PERF` halten (funktioniert bei Bildschirm aus).
- Android 14+: Bei Bildschirm aus gibt es **keinen dokumentierten Lock mehr**, der Wi-Fi dauerhaft aus dem Powersave haelt. Moegliche Gegenmassnahmen:
  - Bildschirm an halten (dunkel/schwarz, "Nachtmodus"), App im Vordergrund -> LOW_LATENCY wirkt. Zusaetzlich ist die App dann "Top-Zustand", die staerkste Prozess-Prioritaet. Preis: Akku/Waerme/Display, aber Babyeinheit hängt ohnehin am Strom.
  - Bei Bildschirm aus: kontinuierlicher Datenstrom (Video/Audio fliesst staendig, ergibt natuerlichen Wi-Fi-Dauerverkehr), Heartbeat alle 1-2 s, adaptiver Jitter-Buffer, schnelle Reconnect-Logik. Wie stark Powersave ohne Lock Latenzspitzen erzeugt, ist geraeteabhaengig, daher messen. [U]
- Trotzdem `WifiLock` immer erwerben und beim Stoppen freigeben (Leak-sicher in `try/finally`). Welche Modi greifen, im Log festhalten (`wifiLock.isHeld`). [A]

### 4.2 Wake Lock (CPU)

- `PARTIAL_WAKE_LOCK` im FGS halten, damit CPU bei Bildschirm aus nicht schlaeft. In Doze werden Wake Locks aber ignoriert, ausser die App steht auf der Ausnahmeliste. [V] (doze-standby). FGS + Ladegeraet vermeidet Doze meist, siehe unten.
- Wake-Lock-Tag stabil und aussagekraeftig waehlen (z. B. `babyphone:stream`); manche OEM-Killer schauen auf Tags/Dauer (historisch Huawei EMUI 4: Force-Stop nach 60 min Wakelock, Whitelist-Tags AudioMix, AudioIn u. a.; EMUI-4-spezifisch und veraltet, nicht nachahmen). [V] dontkillmyapp.com/huawei
- Immer mit Timeout oder sauberem Release; "dauerhafter" Wake Lock ohne Release wird in Android-Vitals als "Stuck partial wake lock" gemeldet [U].

### 4.3 Doze und App Standby [V]

Quelle: https://developer.android.com/training/monitoring-device-state/doze-standby

- Doze: Geraet **unplugged**, still liegend, Bildschirm aus -> Netz suspendiert, Wake Locks ignoriert, Standard-Alarme verschoben, kein WLAN-Scan, JobScheduler/WorkManager laufen nicht. Wartungsfenster werden mit der Zeit seltener. Verlassen bei Bewegung, Bildschirm an oder **Ladegeraet**.
- App Standby: App gilt als idle, wenn Nutzer sie nicht anfasst UND sie keinen Vordergrundprozess (Activity **oder Foreground Service**) und keine sichtbare Benachrichtigung hat. Beim Anstecken endet Standby. Die Doku warnt: keinen FGS nur starten, um Standby zu umgehen.
- `setAlarmClock()` feuert auch in Doze ("system exits Doze shortly before those alarms fire"); `setExactAndAllowWhileIdle` max. 1x pro 9 Minuten und App. [V] -> Nicht als Heartbeat-Ersatz geeignet.
- Teilweise Ausnahme (Allowlist): Netz und Partial Wake Locks auch in Doze; Alarme/Jobs weiter eingeschraenkt. Abfragen mit `PowerManager.isIgnoringBatteryOptimizations(pkg)`.
- Ob ein laufender FGS in Doze das Netz behaelt, steht in der abgerufenen Seite nicht ausdruecklich; in der Praxis gilt Prozess-Prioritaet des FGS als aktiv [U]. **Muss getestet werden:** `adb shell dumpsys deviceidle force-idle`, dann Stream beobachten; ausserdem `adb shell dumpsys battery unplug`. Test-Befehle: `adb shell dumpsys deviceidle unforce`, `adb shell dumpsys battery reset`.

**Empfehlung [A]:** Beide Geraete am Ladegeraet (Babyeinheit zwingend, Elterneinheit dringend empfohlen: dann kein Doze). Batterieoptimierung zusaetzlich ausnehmen lassen als zweite Schutzschicht.

---

## 5. Kamera ohne Vorschau im Service, Bildschirm aus, Geraet gesperrt

- Dokumentiert [V]: `camera`-FGS "Continue to access the camera from the background". Kein Anzeigeerfordernis. Sperrbildschirm ist kein Hindernis, solange der FGS laeuft und wie in Abschnitt 2 gestartet wurde.
- Ohne Vorschau-Surface [A]: Camera2 verlangt mindestens ein Ausgabeziel in der CaptureSession; geeignet ist die Eingabe-Surface eines `MediaCodec`-Encoders (H.264/H.265) oder eine `ImageReader`-Surface. CameraX braucht einen `LifecycleOwner`; im Service entweder `LifecycleService` (androidx.lifecycle-service) oder direkt Camera2. Blogbehauptung "Camera2 doesn't require a preview surface" (https://dev.to/superfunicular/how-an-android-phone-keeps-recording-video-with-the-screen-off-foreground-services-camera2-and-nfa) ist keine offizielle Quelle, aber technisch plausibel [U]. Camera2-Pfad bevorzugen, weil er bei Dauerbetrieb (Fehlerbehandlung, Auto-Fokus/Belichtung, FPS-Range) mehr Kontrolle bietet [A].
- CameraX-Entwicklerhinweis (Google Group): Aktive FGS-Benachrichtigung genuegt, die Restriktionen sollen nur "silent" Kameraoeffnung verhindern. https://groups.google.com/a/android.com/g/camerax-developers/c/S-SVqEY1-Cg [U-Qualitaet: Forenbeitrag].
- Kamera kann dem Dienst entzogen werden (Nutzer startet Kamera-App auf dem Baby-Handy, Datenschutz-Schalter, hoeher priorisierter Client): `CameraDevice.StateCallback.onDisconnected/onError` und `CameraManager.AvailabilityCallback` auswerten und mit Backoff neu oeffnen; Dauer ohne Frames messen und an Eltern melden ("Bild eingefroren"). [A]/[U]
- Quick-Settings-Schalter "Kamerazugriff/Mikrofonzugriff" (Android 12+) liefern schwarze Frames/Stille ohne Exception [U]. Erkennung ueber Heuristik: Frame-Stillstand, durchgehend Sample-Wert 0 ueber N Sekunden -> Warnung "Kamera/Mikro blockiert".
- Beim Eingang eines Anrufs oder bei Fremdnutzung des Mikrofons kann Android Aufnahme stumm schalten (`AudioRecordingConfiguration.isClientSilenced()`, `AudioManager.registerAudioRecordingCallback`, ab API 29) [U]. Callback registrieren und Status an Eltern melden. Test mit echtem Anruf auf dem Baby-Handy ("Do not disturb" oder Zweitgeraet ohne SIM), sonst Luecke.

### Bildschirm schwarz/gedimmt statt aus (Fallback "Nachtmodus")

Zweck: Hoechste Prozess-Prioritaet (sichtbare Activity), WifiLock LOW_LATENCY aktiv (siehe 4.1), umgeht OEM-Killer, die bei Bildschirm-aus zuschlagen (z. B. Oppo laut dontkillmyapp: "Background services are killed whenever the screen turns off" [V] dontkillmyapp.com/oppo).
- `getWindow().addFlags(FLAG_KEEP_SCREEN_ON)`, Helligkeit `screenBrightness = 0.0f`/Minimum (`BRIGHTNESS_OVERRIDE_OFF` gibt es: `WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_OFF = 0f`, kann aber je nach Geraet den Bildschirm ganz dunkel schalten), komplett schwarzes UI, Touch gesperrt (Doppeltipp lang zum Entsperren), Statusleiste ausblenden (Immersive). Details und OLED-Einbrenn-/Waerme-Risiko: [U], testen.
- Kamera-Indikator (gruener Punkt, Android 12+) und Benachrichtigung bleiben sichtbar; bewusst so (Transparenz). [U]
- Empfehlung [A]: **Zwei Betriebsarten** anbieten: "Standard" (Bildschirm aus, FGS) und "Sicher" (Schwarzbild, App im Vordergrund). Welche als Default gilt, nach Nachttest (Abschnitt 13) auf den Zielgeraeten festlegen. Bei bekannt boesen OEMs automatisch "Sicher" vorschlagen.

---

## 6. Batterieoptimierung und Play-Policy

Quelle: https://developer.android.com/training/monitoring-device-state/doze-standby (Abschnitt "Support for other use cases" und Tabelle "Acceptable use cases for exemption") [V]

- Zwei Wege: `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` (Einstellungsliste, fuer die meisten Apps) oder `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` (Direkt-Dialog, nur bei akzeptablem Anwendungsfall).
- Doku-Hinweis: "Google Play policies prohibit apps from requesting direct exemption from Power Management features ... unless the core function of the app is adversely affected."
- Tabelle "akzeptabel": u. a. "Safety app: Apps that keep their users and their families safe" (akzeptabel), Messenger nur wenn FCM technisch nicht moeglich, Peripherie-Begleiter mit Dauerverbindung.
- [A] Ein Babyphone laesst sich als "Safety/Familie"-Fall argumentieren, ist aber Auslegungssache. Risiko: Review lehnt ab. Sicherer Weg ist `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` (oeffnet die Liste, Nutzer waehlt die App selbst) plus gefuehrtes Onboarding. Fuer Eigenbau/Sideload (kein Play) irrelevant.
- `isIgnoringBatteryOptimizations()` beim Start und regelmaessig pruefen, Status im UI zeigen ("Akkuoptimierung: aus / EIN (Risiko)").

---

## 7. OEM-Killer und Nutzerfuehrung

Quelle: https://dontkillmyapp.com/ (Ranking: Huawei #1, Xiaomi #2, OnePlus #3, Samsung #4, je 5 Punkte "Schweregrad"; Oppo #8 mit 4) [V] sowie Herstellerseiten.
Die Seite beschreibt MIUI 10 bis 14, nicht ausdruecklich HyperOS oder HarmonyOS. Menuepfade variieren je Version, daher in der App nur grob fuehren und Screenshots/Texte pro Hersteller pflegen. Einstellungs-Intents einzelner Hersteller sind undokumentiert und koennen brechen. [V/U]

| Hersteller | Wichtigste Nutzer-Schritte (Quelle dontkillmyapp) |
|---|---|
| **Xiaomi (MIUI)** | App im Recents-Switcher **sperren** (Schloss); Autostart erlauben (Einstellungen > Apps > App > Autostart); Akku > "Keine Einschraenkungen" fuer die App; "Keep running after screen off"/Energiesparplan "Performance"; ggf. "MIUI-Optimierungen" in Entwickleroptionen aus. Doku nennt Open-Source-Bibliothek zur Autostart-Abfrage (MIUI-autostart, getestet MIUI 10/11/12/14). Entwicklerseitig: keine oeffentliche API. |
| **Samsung (One UI)** | Akku > Hintergrundnutzungsgrenzen: App aus "Schlafende/Tief schlafende Apps" nehmen und in "Nie schlafende Apps" aufnehmen; "Ungenutzte Apps in den Ruhezustand" **aus**; Adaptive Akku aus; Auto-Optimierung aus; pro App "Nicht optimieren". Samsung gibt an, FGS bei Target 14 seit One UI 6.0 wie spezifiziert zu respektieren (Seite fragt noch nach Rueckmeldungen). |
| **Huawei (EMUI/Harmony)** | "Smart tune-up" aus; Akku > App-Start: manuell verwalten, alles an; Autostart-Manager erlauben; Energieplan Performance; "Geschuetzte Apps"; "Keep running after screen off". Ab EMUI 9: PowerGenie killt Apps ausserhalb einer Whitelist, Nutzer kann nicht hinzufuegen; die Seite empfiehlt Deinstallation per ADB (nicht zumutbar fuer unsere Zielgruppe). Keine oeffentliche API. |
| **OnePlus (OxygenOS)** | Recents: App sperren (Schloss); Akkuoptimierung fuer App aus (System > Apps > Spezialzugriff); App-Autostart aus/ein je nach Option; "Deep optimization" und "Sleep standby optimization" aus; Firmware-Updates koennen Einstellungen zurueckstellen. |
| **Oppo (ColorOS)** | App in Recents anheften; Startmanager/Floating-App-Liste (com.coloros.safecenter) aktivieren; Akkuoptimierung aus; persistente Benachrichtigung fuer Hintergrunddienst; "Hintergrund ausfuehren" erlauben; ColorOS 6: Auto-Start erlauben. Doku: alle vier Kern-Schritte noetig; Hintergrunddienste wuerden bei Bildschirm-aus beendet. "No known solution on the dev end". |

### Wie wir dem Nutzer helfen [A]

1. **Hersteller erkennen** (`Build.MANUFACTURER`), passende Kurzanleitung mit Bildern zeigen; generische Anleitung als Fallback. Link zu dontkillmyapp.com als "mehr Infos" (nur Link, kein Datenaustausch).
2. **Pflichtschritte erzwingen, wo pruefbar:** POST_NOTIFICATIONS, Kamera/Mikro-Rechte, `isIgnoringBatteryOptimizations`, Local-Network-Permission, Alarm-Kanal nicht stumm. Nicht pruefbar sind Autostart/"Nie schlafen"-Listen -> Nutzer bestaetigt per Checkbox.
3. **Nachttest ("Selbsttest ueber Nacht"):** Beim ersten Einrichten 1-2 Stunden bei Bildschirm aus laufen lassen und Ergebnis auswerten, bevor das Baby darauf vertraut.
4. **Selbstdiagnose:** beim naechsten Start `ActivityManager.getHistoricalProcessExitReasons()` (API 30) auslesen und lokal loggen (Reason, Beschreibung, Zeit). Einschliesslich Android-17-Memory-Limiter: `REASON_OTHER` mit "MemoryLimiter:AnonSwap" in der Beschreibung. [V] fuer Memory-Limiter (17 behavior-changes-all); getHistoricalProcessExitReasons selbst [U].
5. **Speicherverbrauch niedrig halten:** Android 17 fuehrt RAM-abhaengige App-Speicherlimits ein (alle Apps) -> Leaks bei 8-Stunden-Betrieb vermeiden, Buffer wiederverwenden, `adb shell am memory-limiter status` zum Testen. [V]
6. Die Elterneinheit prueft laufend, ob die **Babyeinheit** noch lebt; das ist wichtiger als jede Hersteller-Einstellung (siehe 11).

---

## 8. Thermik und Laden

- Thermal-API [V] (https://developer.android.com/games/optimize/adpf/thermal): `PowerManager.getCurrentThermalStatus()` (API 29), `addThermalStatusListener`, `getThermalHeadroom(forecastSeconds)` ab API 30 (Wert 0.0 bis 1.0, 1.0 = SEVERE). Nicht oefter als alle 10 s aufrufen, sonst NaN; auf manchen Geraeten meldet Status dauerhaft NONE, dann Headroom auswerten (Schwellen 0.85 / 0.95 / 1.0 sind Doku-Heuristik).
- Reaktion [A]: ab Headroom ~0.85 Aufloesung/FPS/Bitrate stufenweise senken (z. B. 720p15 statt 1080p30), ab SEVERE Video auf Standbild-Intervall oder reine Audio-Ueberwachung zurueckfallen, Eltern informieren ("Baby-Handy ist zu heiss"). Audio hat Prioritaet.
- Waerme: Dauer-Kamera + Encoder + Laden erzeugt Waerme; Handy nicht abdecken, nicht unter Kissen; Ladegeraet mit passender Leistung [U]. Akku-Schutz (Ladelimit 80-85 %, z. B. Samsung "Akkuschutz", Pixel "Adaptives Laden") fuer Dauerstrom empfehlenswert, aber herstellerabhaengig [U].
- Akkustand der Babyeinheit regelmaessig an Eltern melden (Warnung unter 20 % und bei "nicht am Ladegeraet", `BatteryManager`), Eltern-Alarm vor dem Ausgehen. [A]

---

## 9. Audio: Erfassung, Fokus, DND, Alarmton

### 9.1 Audio-Quellen fuer leise Geraeusche

Quelle: https://developer.android.com/reference/android/media/MediaRecorder.AudioSource [V]

| Quelle | Doku-Aussage | Einschaetzung fuers Babyphone [A] |
|---|---|---|
| `MIC` (API 1) | "Microphone audio source" | Solide Standardwahl; je nach Geraet moderate Standardverarbeitung |
| `VOICE_COMMUNICATION` (API 11) | "tuned for voice communications such as VoIP ... echo cancellation or automatic gain control if available" | Eher ungeeignet fuer leises Atmen: Rauschunterdrueckung/AGC kann leise Geraeusche abschneiden oder pumpen. Gut nur bei Zwei-Wege-Sprechen (AEC) |
| `UNPROCESSED` (API 24) | "tuned for unprocessed (raw) sound if available, behaves like DEFAULT otherwise" | Beste Basis fuer eigene Verarbeitung (Gain, Limiter, Schwellwert); kann leise klingen, daher eigene Verstaerkung noetig. Unterstuetzung pruefen: `AudioManager.getProperty(PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED)` [U] |
| `CAMCORDER` (API 7) | "tuned for video recording, with the same orientation as the camera if available" | Koennte Richtcharakteristik/Mikro naeher zur Kamera liefern; geraeteabhaengig |
| `VOICE_RECOGNITION` (API 7) | "tuned for voice recognition" | Moegliche Alternative; Verarbeitung herstellerabhaengig |

Empfehlung [A]: In den Einstellungen waehlbar (Standard `UNPROCESSED` wenn unterstuetzt, sonst `MIC`), eigene Verarbeitung: Hochpass ~100 Hz, sanfte Auto-Verstaerkung mit Limiter, optional Noise-Gate nur fuer die Alarmerkennung (nicht fuer den Stream). Mit realistischen leisen Quellen (Atmen aus 2-3 m) pro Zielgeraet testen; Ergebnis pro Geraet speichern. Hersteller-DSP-Verhalten pro Quelle ist [U], nur Praxistest zaehlt.

AudioRecord mit grossem Puffer, hochpriorer Thread, nie auf dem Main-Thread; Auf `AudioRecord.read()`-Fehler und Stille reagieren (Neuinitialisierung).

### 9.2 AudioFocus

- Ab Target 15: Audiofokus anfragen nur als Top-App oder mit laufendem FGS, sonst `AUDIOFOCUS_REQUEST_FAILED`. [V] https://developer.android.com/about/versions/15/behavior-changes-15
- Android 17 (alle Apps): Hintergrund-Wiedergabe, Fokus-Anfragen und Lautstaerke-Aenderungen brauchen sichtbare Activity oder FGS (nicht `shortService`). Bei Target 37 zusaetzlich: der FGS muss while-in-use-faehig sein (also aus dem Vordergrund/auf Nutzeraktion gestartet), **ausser** die App hat die Exact-Alarm-Permission und arbeitet mit `USAGE_ALARM`-Streams. Verstoesse scheitern **still** (Wiedergabe stumm, Lautstaerke-Calls ignoriert, Fokus-Anfrage `AUDIOFOCUS_REQUEST_FAILED`). Beispiel aus der Doku: FGS aus `BOOT_COMPLETED` + Audio -> unterdrueckt. [V] https://developer.android.com/about/versions/17/changes/bg-audio
- Betroffene APIs [V]: `AudioTrack.write`, AAudio, OpenSL ES, damit auch Oboe/ExoPlayer/media3; `requestAudioFocus`; `setStreamVolume`, `setStreamMute`, `adjustStreamVolume`, `adjustVolume`, `adjustSuggestedStreamVolume`, `setRingerMode`.
- Doku-Empfehlungen [V]: media3 `MediaSessionService` verwenden; sonst manuell `mediaPlayback`-FGS, immer aus dem Vordergrund starten; FGS bei transienten Fehlern unter 10 Minuten aktiv halten; FGS erst bei endgueltigem Ende stoppen.
- Test [V]: `adb shell cmd audio set-enable-hardening <enable|disable|throw>`; `adb dumpsys audio` bzw. Logcat nach `AudioHardening` filtern; `level: full` = FGS ohne WIU, `level: partial` = gar kein FGS.
- **Design fuer uns [A]:** Die Elterneinheit startet ihren `mediaPlayback`-FGS beim Nutzer-Tipp "Verbinden". Bei `AUDIOFOCUS_LOSS` (z. B. Anruf, Wecker) **nicht** den Stream beenden, sondern weiter dekodieren (stumm/geduckt), damit der Alarmpfad lebt. Das widerspricht der Standard-Musik-Empfehlung ("bei LOSS stoppen"), ist aber hier gewollt. Dokumentieren, damit niemand es "repariert".
- Lautstaerke der Eltern-Wiedergabe nicht programmatisch aus dem Hintergrund aendern (wird ab 17 ignoriert); stattdessen Nutzer in der UI anleiten oder App-interne Verstaerkung nutzen.

### 9.3 Alarmton, der auch im Stumm-Modus funktioniert

Aussage der Doku [V]: Alarm-Streams (`USAGE_ALARM`) sind von der Hardening-Regel bei Target 37 ausgenommen, wenn die App die **Exact-Alarm-Permission** hat. Das ist die einzige dokumentierte Befreiung vom WIU-Zwang.
- `USE_EXACT_ALARM` wird automatisch gewaehrt und ist nicht widerrufbar, aber Play-Policy-limitiert auf Wecker/Kalender-aehnliche Zwecke [V] (https://developer.android.com/develop/background-work/services/alarms/schedule). Ob ein Babyphone-"Alarm" dazu zaehlt, ist **unwahrscheinlich** [A] (nicht in der gefundenen Quelle enthalten; Play-Seite "exact alarm policy" nicht abgerufen).
- `SCHEDULE_EXACT_ALARM`: vom Nutzer zu gewaehren ("Alarme & Erinnerungen"), bei Neuinstallation ab Target 33 nicht vorgewaehrt, kann widerrufen werden (dann wird die App beendet und Alarme werden geloescht). [V] Alternative, falls wir die Befreiung nutzen wollen; erfordert Onboarding-Schritt und `canScheduleExactAlarms()`.
- **Pragmatischer Weg [A]:** Der Elterneinheit-FGS (`mediaPlayback`) wird ohnehin aus dem Vordergrund gestartet und hat damit WIU. Dann spielt der eigene Alarmton aus diesem FGS heraus (AudioTrack/MediaPlayer mit `AudioAttributes.USAGE_ALARM`, `CONTENT_TYPE_SONIFICATION`), auch ohne Exact-Alarm-Permission. Die Exact-Alarm-Variante bleibt Reserve fuer den Fall, dass der Dienst nur noch ohne WIU lebt.
- **Zweiter, unabhaengiger Alarmweg [A]:** Benachrichtigung mit Alarm-Sound (Notification-Channel mit `AudioAttributes.USAGE_ALARM`, `IMPORTANCE_HIGH`, Vibration). Der Ton wird vom System-Notification-Dienst gespielt und faellt vermutlich nicht unter das App-Audio-Hardening (nicht dokumentiert, [U], testen). Der Kanal-Ton ist nach Erzeugung des Kanals nur noch vom Nutzer aenderbar; Kanal-ID versionieren, wenn Einstellungen geaendert werden muessen.
- Stumm-/Klingelmodus [U]: Alarm-Stream ist vom Klingelton-Stumm getrennt (eigene Lautstaerke). Im "Nicht stoeren"-Modus bleibt er je nach Richtlinie erlaubt oder blockiert ("Nur Wecker" laesst Alarme zu, "Totale Stille" blockiert). Beim Start Alarm-Lautstaerke pruefen (`getStreamVolume(STREAM_ALARM)`, Null -> Warnung im UI) und Nutzer zur Anhebung auffordern.
- **DND-Bypass fuer den Benachrichtigungskanal [V]:** `NotificationChannel.setBypassDnd(true)` wirkt nur, wenn die App Zugriff auf die Nicht-stoeren-Richtlinie hat (`NotificationManager.isNotificationPolicyAccessGranted()`) und der Kanal vom Nutzer noch nicht geaendert wurde; sonst nur durch System. Zugriff erteilt der Nutzer ueber `ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS` [U-Name]. Zusaetzlich greift der Bypass nur im Modus "Prioritaet", wenn die aktive Richtlinie es zulaesst (Javadoc von `canBypassDnd`). [V]
- Android 15 (Target 35): Apps koennen den **globalen** DND-Zustand nicht mehr aendern (nur `AutomaticZenRule`). [V] -> DND nicht programmatisch abschalten; stattdessen Hinweis an den Nutzer und Kanal-Bypass.

### 9.4 Alarm-Entscheidungen an der Quelle

Alarmbedingungen nicht nur auf der Elterneinheit pruefen. Die Babyeinheit meldet Ereignisse (Geraeuschpegel ueber Schwelle, Kamera-/Mikro-Fehler, Akku) ueber den gleichen Kanal; Eltern entscheiden zusaetzlich nach Heartbeat-Ausfall. [A]

---

## 10. Full-Screen-Intent und Benachrichtigungskanal fuer Alarme

- Android 14 [V] (https://developer.android.com/about/versions/14/behavior-changes-14): Fuer Target 34+ sind `USE_FULL_SCREEN_INTENT`-Nutzer **Anruf- und Wecker-Apps**; Play entzieht die Standard-Berechtigung anderen Apps (Frist 31.05.2024). Nutzer koennen sie manuell erlauben. `NotificationManager.canUseFullScreenIntent()` prueft, `Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT` oeffnet die Einstellungen.
- [A] Ein Babyphone-Alarm ist kein "Anruf" oder "Wecker" im Sinn der Policy; Play wird die Berechtigung vermutlich nicht auto-gewaehren. Wir behandeln FSI als **optionalen Bonus**, den der Nutzer manuell aktiviert; nie als einzigen Alarmweg.
- Basis-Alarmpfad [A]:
  - Kanal `alarm_critical`: `IMPORTANCE_HIGH` (Heads-up), Sound `USAGE_ALARM`, Vibration, `setBypassDnd(true)` (falls Zugriff), Lockscreen-Sichtbarkeit PUBLIC (keine sensiblen Inhalte), `setShowBadge(false)`.
  - Notification mit `CATEGORY_ALARM`, `setOngoing(true)`, `setOnlyAlertOnce(false)`, wiederholt per Timer neu posten bis Quittierung (Aktion "Quittieren").
  - Zusaetzlich eigener Alarmton im FGS (9.3) in Schleife mit steigender Lautstaerke.
  - Wenn der Nutzer den Kanal stumm schaltet, die App dies erkennen und warnen (`getNotificationChannel().getImportance()`).
- Foreground-Service-Benachrichtigung der Elterneinheit: niedrigere Wichtigkeit (`IMPORTANCE_LOW`) als eigener Kanal ("Laufender Betrieb"), damit sie nie als Alarm missverstanden wird.
- Allgemeines [U]: Seit Android 12 werden FGS-Benachrichtigungen bis ~10 s verzoegert, ausser `setForegroundServiceBehavior(FOREGROUND_SERVICE_IMMEDIATE)`. `startForeground()` muss kurz nach `startForegroundService()` kommen (sonst ANR/Exception). Ab Android 14 darf der Nutzer FGS-Benachrichtigungen wegwischen, ausser sie sind "ongoing" gesetzt und (je nach Typ) persistent. Alles nicht aus dieser Recherche belegt.

---

## 11. Zuverlaessigkeits-Architektur (Ableitung aus den Regeln)

Weil sich die Babyeinheit nach Reboot/Absturz ohne Nutzer nicht neu starten kann (Abschnitt 2), liegt die Ausfallsicherheit in diesen Bausteinen [A]:

1. **Heartbeat** (z. B. 1 Hz) Baby -> Eltern ueber die Medien-/Kontrollverbindung, mit Zeitstempel, Sequenz, Frame-/Audio-Zaehlern, Akkustand, Thermalstatus, Kamera-/Mikro-Status. Eltern alarmieren bei Heartbeat-Ausfall > N s (konfigurierbar, z. B. 10-15 s), bei Bildstillstand > M s, bei Dauerstille (digitales Null) > K s.
2. **Eltern-Watchdog unabhaengig von der Wiedergabe:** Der Verbindungsmonitor laeuft im FGS, nicht in der Activity. Wenn Wiedergabe-Audio wegen Fokusverlust ruht, bleibt der Alarmpfad aktiv.
3. **Reconnect mit Backoff** auf beiden Seiten; Netzwerk-Callbacks (`ConnectivityManager.NetworkCallback`) fuer WLAN-Wechsel/IP-Aenderung; gespeicherte Peer-Identitaet (Schluessel) statt IP.
4. **Selbstheilung wo erlaubt:** Kamera/Mikro-Reopen im laufenden FGS; Neustart des Streaming-Threads; Neuaufbau des Encoders. Wo nicht erlaubt (Hintergrundstart des FGS): Benachrichtigung + Eltern-Alarm.
5. **"Babyeinheit gestartet"-Bestaetigung sichtbar** (Eltern sehen "Baby-Handy online seit 22:14") um bewusste Starts zu bestaetigen.
6. **Eltern-Heartbeat zurueck:** Auch die Babyeinheit erkennt "Eltern weg" und zeigt/loggt es (hilft bei der Fehlersuche, ist aber kein Alarm).
7. **Diagnose-Log lokal** (Exit-Reasons, Thermal, Netzwechsel, Fokus-Ereignisse, Rechte-Aenderungen, Wake/WifiLock-Zustand), exportierbar, ohne Cloud.

---

## 12. NSD / mDNS: Zuverlaessigkeit und Alternativen

Quellen: https://developer.android.com/reference/android/net/nsd/NsdManager, https://developer.android.com/develop/connectivity/wifi/use-nsd

**Belegtes [V]**
- NsdManager basiert auf DNS-SD (RFC 6763) ueber mDNS. API wird per SDK-Erweiterungen aktualisiert; Version per `SdkExtensions.getExtensionVersion(TIRAMISU)` pruefen.
- `registerServiceInfoCallback(DiscoveryRequest, ...)`: Discovery und Resolve in einem, verfuegbar ab "T extensions 22" (= alle Android 14+). Meldet gefundene Dienste, Aenderungen (IP, TXT) und Verschwinden.
- `resolveService(...)`: **deprecated seit API 34**; Ergebnis kann sofort veralten, weitere Host-Adressen fehlen.
- Multicast-Lock: Vor T-Extensions 7 (Android 12 und niedriger, Android 13 ohne Update) muss `WifiManager.MulticastLock` manuell gehalten werden, selbst im Vordergrund. Ab T-Extensions 7 verwaltet das System den Multicast-Empfang fuer Vordergrund-Apps. Hintergrund-Apps sollten den Lock nur wenn zwingend nehmen.
- Fehlercodes u. a. `FAILURE_ALREADY_ACTIVE`, `FAILURE_MAX_LIMIT` (zu viele offene Anfragen), `FAILURE_INTERNAL_ERROR`, `FAILURE_PERMISSION_DENIED`.
- Ab Android 17 / Target 37: Dienst registrieren braucht immer `ACCESS_LOCAL_NETWORK`; Entdecken geht optional ueber Picker ohne Permission (Abschnitt 3.2).
- Doku-Hinweis: Discovery ist "expensive", bei Pause der Activity stoppen. [V] (use-nsd). Fuer uns: Discovery nur beim Koppeln/Wiederverbinden aktiv, nicht dauerhaft.

**Bekannte Praxisprobleme (Community, nicht offiziell) [U]**: Foren (Stack Overflow, via Suchergebnisse) berichten verpasste Dienste ohne MulticastLock, geraetespezifische Hänger, falsche IP bei `resolveService`, Multicast bei manchen Geraeten standardmaessig aus. Quelle-Beispiele: https://kiwix.lema.org/stackoverflow.com_en_all_2023-11/questions/12799615/android-nsd-not-discovering-all-services, https://kiwix.lema.org/stackoverflow.com_en_all_2023-11/questions/50139191/android-nsd-hangs-runs-forever-device-specific. Zusaetzlich Netzseitig: AP-Client-Isolation, Gast-WLAN, Router mit mDNS-Filter, Mesh-Systeme [U].

**Empfohlene Mehrstufen-Strategie [A]**
1. **Primaer: Kopplung per QR-Code.** Eltern scannen den von der Babyeinheit angezeigten QR mit: Dienstname/ID, aktuelle IP(s), Port, ein Pairing-Geheimnis bzw. Public-Key-Fingerprint (Basis fuer verschluesselte Verbindung, siehe Sicherheitsrecherche). QR erfordert nur Eltern-Kamera, keine Netz-Permission (die Verbindung selbst fordert ab 37 `ACCESS_LOCAL_NETWORK`).
2. **Sekundaer: mDNS (`registerServiceInfoCallback`) zum Wiederfinden** nach IP-Wechsel (DHCP), mit Filter auf die gepaarte ID. Alter-Android-Fallback: `discoverServices` + `resolveService` einzeln nacheinander (nie mehrere parallel), MulticastLock bei Bedarf.
3. **Tertiaer: eigener UDP-Broadcast-/Multicast-Beacon** der Babyeinheit alle paar Sekunden mit ID + Port (+ signiertem Inhalt). Funktioniert, wo mDNS gefiltert wird, braucht aber `ACCESS_LOCAL_NETWORK` ab 37 und ist anfaellig fuer Broadcast-Filter/Powersave (Broadcast/Multicast werden vom AP bei schlafenden Clients nur gebuendelt zugestellt [U]).
4. **Notnagel: Direkteingabe der IP/Hostname** und "letzte bekannte Adresse" zuerst probieren (parallel zu Discovery, "Happy Eyeballs"-artig).
5. **Dauerhafte Identitaet statt IP:** Verbindung immer ueber Schluessel-ID verifizieren; IP/Port sind nur Hinweise. DHCP-Reservierung im Router empfehlen (Hilfetext).
6. Bei Zugriff auf `NetworkCallback`: Verbindungen explizit an das WLAN-Netz binden (`Network.bindSocket`/`ConnectivityManager.bindProcessToNetwork`), damit Mobilfunk-Fallback nicht stoert [U].
7. Optional spaeter: Hotspot-Modus (Babyeinheit als lokaler Hotspot) fuer Orte ohne WLAN; erfordert zusaetzliche Rechte (`NEARBY_WIFI_DEVICES` fuer LocalOnlyHotspot, Android 13+) [U], separat recherchieren.

---

## 13. Testplan (Emulator/VM und echte Geraete)

Wichtig: VM/Emulator kann OEM-Killer, thermisches Verhalten und echte Wi-Fi-Powersave-Effekte nicht abbilden. Handy-Test ist fuer Abschnitt 4/7/8 Pflicht.

| Test | Befehl / Methode | Erwartung / Zweck |
|---|---|---|
| FGS-Start aus Hintergrund | App in Hintergrund, Service per `adb shell am start-foreground-service` | Muss scheitern; Logzeile "Foreground service started from background can not have location/camera/microphone access" bzw. `SecurityException` |
| BOOT_COMPLETED | `adb shell am compat enable FGS_BOOT_COMPLETED_RESTRICTIONS <pkg>`, `adb shell am broadcast -a android.intent.action.BOOT_COMPLETED <pkg>` | `ForegroundServiceStartNotAllowedException`; App zeigt "Fortsetzen"-Benachrichtigung |
| Prozess-Kill/Crash | `adb shell am kill <pkg>`, `adb shell am crash <pkg>` | Klaeren: laeuft Kamera/Mikro nach Sticky-Restart? Dokumentieren! |
| Doze | `adb shell dumpsys battery unplug`, `adb shell dumpsys deviceidle force-idle`; danach `unforce`, `dumpsys battery reset` | Stream laeuft weiter? Heartbeat-Luecken messen |
| App Standby | `adb shell am set-inactive <pkg> true/false`, `get-inactive` | Verhalten pruefen |
| Standby-Bucket | `adb shell am set-standby-bucket <pkg> restricted\|rare...`, `get-standby-bucket` | FGS-Verhalten pro Bucket |
| Audio-Hardening (Android 17) | `adb shell cmd audio set-enable-hardening enable\|throw\|disable`, Logcat `AudioHardening` | Elterneinheit bleibt hoerbar auch bei "enable" fuer Target-36- und 37-Build |
| Local Network (Android 17) | Emulator/VM Android 17; App mit Target 37 ohne Permission starten; dann Permission erteilen/entziehen (`adb shell pm revoke <pkg> android.permission.ACCESS_LOCAL_NETWORK`) | Fehlerbild EPERM/Timeout erkennen; UI zeigt "Lokales Netzwerk blockiert" |
| Local Network (Android 16 Opt-in, nur zum Vergleich) | `adb shell am compat enable RESTRICT_LOCAL_NETWORK <pkg>` + Reboot | Deprecated, nur falls 16-Geraet vorliegt |
| Speicherlimit (Android 17) | `adb shell am memory-limiter status/manual/ignore` | Nachtlauf unter Limit; Leaks |
| Benachrichtigung abgelehnt | `adb shell pm revoke <pkg> android.permission.POST_NOTIFICATIONS` | App meldet "nicht alarmfaehig" |
| Nachttest 8-10 h | Echtgeraete, Bildschirm aus, Ladegeraet an, einmal ohne Ladegeraet, WLAN-Router normal | Bildstillstaende, Audio-Aussetzer, Prozess-Exits, Temperaturverlauf, Akku |
| OEM-Matrix | mindestens ein Geraet je: Pixel/AOSP, Samsung, Xiaomi, OnePlus/Oppo (falls verfuegbar) | Wie lange ueberlebt der Dienst ohne Zusatzeinstellung? Mit Zusatz? |
| Anruf/Fremd-Mikro | echter Anruf auf Baby-Handy | Mikro-Stille erkannt, Eltern alarmiert |
| Kamera-Konflikt | Kamera-App auf Baby-Handy oeffnen | Kamera wird neu geoeffnet bzw. Eltern informiert |

Erste Experimente mit dem angeschlossenen Handy (adb): `adb devices`, `adb shell getprop ro.build.version.release`, `ro.build.version.sdk`, `ro.product.manufacturer`, `adb shell dumpsys deviceidle`, `adb shell dumpsys power | grep -i wake`, `adb logcat -b all` mit Filter auf Paketname.

---

## 14. Konkrete Manifest-Snippets

Hinweis: Reihenfolge und Namen beispielhaft; Paketname/Klassennamen anpassen. [A] fuer die Zusammenstellung, Einzelelemente [V] aus der Doku.

### 14.1 Gemeinsame Permissions

```xml
<manifest xmlns:android="http://schemas.android.com/apk/res/android">

    <!-- Netz -->
    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
    <uses-permission android:name="android.permission.ACCESS_WIFI_STATE" />
    <!-- MulticastLock fuer mDNS auf Plattformstaenden ohne T-Extensions 7 -->
    <uses-permission android:name="android.permission.CHANGE_WIFI_MULTICAST_STATE" />

    <!-- Wach bleiben: Wake Lock und WifiLock -->
    <uses-permission android:name="android.permission.WAKE_LOCK" />

    <!-- Foreground Service -->
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />

    <!-- Benachrichtigungen (Android 13+) -->
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />

    <!-- Nur um nach Neustart die "Fortsetzen"-Benachrichtigung zu posten -->
    <uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />

    <!-- Optional: Akku-Optimierung. Play-Policy beachten (Abschnitt 6) -->
    <uses-permission android:name="android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" />
```

### 14.2 Nur Babyeinheit (Flavor "baby")

```xml
    <uses-permission android:name="android.permission.CAMERA" />
    <uses-permission android:name="android.permission.RECORD_AUDIO" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_CAMERA" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_MICROPHONE" />

    <uses-feature android:name="android.hardware.camera" android:required="true" />
    <uses-feature android:name="android.hardware.microphone" android:required="true" />

    <application ...>
        <service
            android:name=".baby.BabyStreamService"
            android:exported="false"
            android:foregroundServiceType="camera|microphone" />

        <receiver
            android:name=".common.BootReceiver"
            android:exported="false">
            <intent-filter>
                <action android:name="android.intent.action.BOOT_COMPLETED" />
                <action android:name="android.intent.action.MY_PACKAGE_REPLACED" />
            </intent-filter>
        </receiver>
    </application>
```

Im Code: `ServiceCompat.startForeground(this, ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)` (Typen im Code muessen Teilmenge der Manifest-Typen sein [U]); vorher beide Runtime-Rechte pruefen, sonst `SecurityException`. `BootReceiver` startet **keinen** FGS, sondern postet nur die "Tippen zum Fortsetzen"-Benachrichtigung. [V]/[A]

### 14.3 Nur Elterneinheit (Flavor "parent")

```xml
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK" />
    <!-- Optional: nur wenn gewuenscht (Abschnitt 9.3/10) -->
    <uses-permission android:name="android.permission.ACCESS_NOTIFICATION_POLICY" />
    <!-- <uses-permission android:name="android.permission.SCHEDULE_EXACT_ALARM" /> -->
    <!-- <uses-permission android:name="android.permission.USE_FULL_SCREEN_INTENT" /> -->

    <application ...>
        <service
            android:name=".parent.ParentMonitorService"
            android:exported="false"
            android:foregroundServiceType="mediaPlayback" />
    </application>
```

Bei zusaetzlichem Sprechen zum Kind: eigener Service oder Typ `mediaPlayback|microphone` plus `RECORD_AUDIO`, nur nach Nutzeraktion gestartet.

### 14.4 Nur fuer Target SDK 37+

```xml
    <!-- Nur bei targetSdk 37+. Bei targetSdk <= 36 NICHT deklarieren/anfordern (Doku) -->
    <uses-permission android:name="android.permission.ACCESS_LOCAL_NETWORK" />
```

Runtime-Anforderung (Gruppe NEARBY_DEVICES) vor dem ersten LAN-Zugriff, mit Begruendungsdialog und Behandlung von Ablehnung/Widerruf. `NEARBY_WIFI_DEVICES` ist dafuer nicht (mehr) der richtige Weg. [V]

### 14.5 Gradle (Orientierung) [A]

```
compileSdk = 37        // fuer ACCESS_LOCAL_NETWORK, NsdManager-APIs
targetSdk  = 36        // zunaechst; spaeter 37 nach LNP-Implementierung und Tests
minSdk     = 29 oder 31   // Entscheidung offen, siehe unten
```

minSdk-Gedanke [A]: Wunsch war Android 13-17. minSdk 33 vereinfacht (POST_NOTIFICATIONS, Foreground-Typen ab 34 per Lint/Konditionen). Falls aeltere Handys als Babyeinheit dienen sollen (typisch!), minSdk niedriger waehlen und alle Pfade (`FOREGROUND_SERVICE_*` erst ab 34, WifiLock HIGH_PERF bis 33, MulticastLock vor T-Ext. 7) bedingt umsetzen. Mit den Geraeten des Nutzers abstimmen.

---

## 15. Checkliste (Entwicklung und Abnahme)

**Grundlagen**
- [ ] Babyeinheit: FGS `camera|microphone`, nur aus sichtbarer Activity oder Benachrichtigungs-Tipp gestartet
- [ ] Elterneinheit: FGS `mediaPlayback`, aus Vordergrund gestartet; Alarmpfad unabhaengig von der Wiedergabe
- [ ] Rechte-Onboarding: CAMERA, RECORD_AUDIO, POST_NOTIFICATIONS, Local-Network (bei Target 37), Alarm-Kanal nicht stumm, Alarmlautstaerke > 0
- [ ] Kein `dataSync`, kein `shortService`
- [ ] `startForeground()` sofort nach `startForegroundService()`, Benachrichtigung mit `FOREGROUND_SERVICE_IMMEDIATE`, Kanal fuer FGS getrennt vom Alarm-Kanal
- [ ] BOOT_COMPLETED startet keinen camera/microphone/mediaPlayback-FGS, nur Benachrichtigung
- [ ] Verhalten nach Sticky-Restart/Crash getestet und dokumentiert; `ApplicationExitInfo` geloggt

**Netz und Verbindung**
- [ ] WifiLock (HIGH_PERF bis API 33, LOW_LATENCY ab 29/34) + Partial WakeLock, sauber freigegeben
- [ ] Nachtmodus "Schwarzbild" implementiert, Standard je nach Geraetetest
- [ ] Heartbeat, Reconnect mit Backoff, Netzwechsel-Erkennung, Eltern-Alarm bei Ausfall
- [ ] Kopplung: QR-Code (Primaer), mDNS (Wiederfinden), UDP-Beacon (optional), manuelle IP
- [ ] `registerServiceInfoCallback` auf Android 14+, `discoverServices` Fallback darunter; MulticastLock gemaess T-Extensions
- [ ] `ACCESS_LOCAL_NETWORK` nur bei Target 37; Fehlerbild (EPERM/Timeout) -> klare UI-Meldung

**Audio**
- [ ] Audioquelle waehlbar (UNPROCESSED/MIC/VOICE_COMMUNICATION/CAMCORDER), Standard nach Geraetetest, eigener Gain/Limiter
- [ ] Erkennung stumm geschalteter Aufnahme und Kamera-/Mikro-Sperre -> Warnung an Eltern
- [ ] AudioFocus: kein Stopp bei LOSS, Wiedergabe weiter dekodieren; Alarm nutzt `USAGE_ALARM`
- [ ] Android-17-Hardening-Test (`set-enable-hardening enable/throw`) bestanden

**Alarm**
- [ ] Alarm-Kanal `IMPORTANCE_HIGH`, USAGE_ALARM-Ton, Vibration, optional DND-Bypass mit Policy-Zugriff
- [ ] Wiederholung bis Quittierung; Fallback-Eskalation (Ton lauter, zweite Benachrichtigung)
- [ ] Full-Screen-Intent nur als optionaler Bonus; kein Pflichtweg

**Energie und Waerme**
- [ ] Ladegeraet-Hinweis, Akku-Warnungen, Thermal-Listener mit Qualitaetsstufen
- [ ] Batterieoptimierung-Status anzeigen, Weg zu `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`; Play-Policy fuer `REQUEST_...` geklaert
- [ ] Hersteller-Anleitungen (Xiaomi, Samsung, Huawei, OnePlus, Oppo) in der App, Nachttest-Assistent

**Qualitaet**
- [ ] 8-10-h-Test pro Zielgeraet (ladend/nicht ladend, Bildschirm aus/Schwarzbild)
- [ ] Speicher stabil (Android-17-Memory-Limiter), keine Leaks
- [ ] Diagnose-Log exportierbar

---

## 16. Offene Punkte / nicht verifiziert

- Verhalten von `START_STICKY`-Neustart bezueglich Kamera/Mikro (while-in-use) nicht dokumentiert; Pflicht-Test. (Abschnitt 2.4)
- Ob ein FGS in Doze Netzzugang behaelt, und wie stark Wi-Fi-Powersave bei Bildschirm-aus ohne HIGH_PERF-Lock (Android 14+) Latenz erzeugt: geraeteabhaengig, messen.
- Android-17-Release-Notes (https://developer.android.com/about/versions/17/release-notes) und Android-16-Release-Notes nicht gelesen; weitere FGS-/Kamera-/Mikro-Aenderungen sind nicht ausgeschlossen.
- Ob Benachrichtigungston-Ausgabe durch das Android-17-Audio-Hardening betroffen ist (vermutlich nicht, nicht belegt).
- Play-Policy zu `USE_EXACT_ALARM` (genaue Liste erlaubter Zwecke) und zu `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` (aktuelle Policy-Seite) nicht direkt abgerufen; die Support-Seite zu Sensitive Permissions lieferte keinen Treffer. Einordnung "Safety app" stammt aus der Android-Doku-Tabelle.
- Wann Play Target 37 verlangt: nicht geprueft.
- Hersteller-spezifische Menuepfade (HyperOS, HarmonyOS, aktuelle One UI/ColorOS) sind auf dontkillmyapp teils veraltet.
- Mikrofon-Quellen: tatsaechliche Signalverarbeitung (AGC/NS) je Geraet nicht belegt, nur Doku-Beschreibung.
- Alle [U]-Punkte (z. B. Sensor-Privacy-Schalter, `isClientSilenced`, 10-s-FGS-Notification-Delay, FGS-Wegwischbarkeit) vor der Umsetzung gegen aktuelle Doku oder Test pruefen.

---

## Quellen (abgerufen)

- FGS-Typen: https://developer.android.com/develop/background-work/services/fgs/service-types
- FGS-Start aus dem Hintergrund / while-in-use: https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start
- FGS-Timeouts: https://developer.android.com/develop/background-work/services/fgs/timeout
- Android 14 Verhaltensaenderungen (FGS-Typen, Full-Screen-Intent): https://developer.android.com/about/versions/14/behavior-changes-14
- Android 15 Verhaltensaenderungen (BOOT_COMPLETED, Audiofokus, DND): https://developer.android.com/about/versions/15/behavior-changes-15
- Android 16 (alle Apps / Target 16, Local Network Opt-in): https://developer.android.com/about/versions/16/behavior-changes-all, https://developer.android.com/about/versions/16/behavior-changes-16
- Android 17 (alle Apps / Target 17): https://developer.android.com/about/versions/17/behavior-changes-all, https://developer.android.com/about/versions/17/behavior-changes-17
- Background Audio Hardening (17): https://developer.android.com/about/versions/17/changes/bg-audio
- Local Network Permission: https://developer.android.com/privacy-and-security/local-network-permission
- NsdManager: https://developer.android.com/reference/android/net/nsd/NsdManager; NSD-Leitfaden: https://developer.android.com/develop/connectivity/wifi/use-nsd
- WifiManager/WifiLock: https://developer.android.com/reference/android/net/wifi/WifiManager, https://developer.android.com/reference/android/net/wifi/WifiManager.WifiLock
- Doze/App Standby: https://developer.android.com/training/monitoring-device-state/doze-standby
- Alarme/Exact Alarm: https://developer.android.com/develop/background-work/services/alarms/schedule
- Benachrichtigungs-Permission: https://developer.android.com/develop/ui/views/notifications/notification-permission
- NotificationChannel: https://developer.android.com/reference/android/app/NotificationChannel
- Audioquellen: https://developer.android.com/reference/android/media/MediaRecorder.AudioSource
- Thermal-API: https://developer.android.com/games/optimize/adpf/thermal
- dontkillmyapp: https://dontkillmyapp.com/, /xiaomi, /samsung, /huawei, /oneplus, /oppo
- Community/Blog (geringe Verlaesslichkeit): https://dev.to/superfunicular/how-an-android-phone-keeps-recording-video-with-the-screen-off-foreground-services-camera2-and-nfa, https://groups.google.com/a/android.com/g/camerax-developers/c/S-SVqEY1-Cg, https://kiwix.lema.org/stackoverflow.com_en_all_2023-11/questions/12799615/android-nsd-not-discovering-all-services
