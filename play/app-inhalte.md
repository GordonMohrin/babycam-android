# Play Console – Antworten für „App-Inhalte“ und Store-Einstellungen (Babyphone)

Zum Kopieren in die Play Console (Bereich **Richtlinien → App-Inhalte**, in neueren Consoles
**Überwachen und verbessern → Richtlinien und Programme → App-Inhalte**). Hier stehen die Antworten, die zu
dieser App passen; Begründungen in *kursiv*. Stand: 29. 11. 2026, Version 0.2.5 (versionCode 7, Beta, noch ohne Kopplung) –
das ist genau das AAB `app/build/outputs/bundle/release/app-release.aab`.

Grundlage aus dem Code (geprüft):
- Baby-Gerät → Eltern-Geräte (bis 4) **direkt im WLAN**: Bild + Ton per WebRTC (**DTLS-SRTP verschlüsselt**,
  Gegenstelle aber nicht geprüft), keine STUN/TURN-Server.
- Daneben ein **unverschlüsselter TCP-Kanal** (Port 47900, JSON-Zeilen): `hello` mit dem Modellnamen
  (`Build.MODEL`), `status` mit Akku %, Laden, Akkutemperatur, Mikro-/Kamera-Zustand, Kameraliste, Helligkeit,
  Zahl der Eltern-Geräte; ICE-Kandidaten mit lokalen IPs; Herzschlag. **Der Ton-Notkanal (G.711 µ-law, 8 kHz)
  läuft ebenfalls unverschlüsselt über diesen TCP-Kanal.**
- NSD/mDNS: Baby-Gerät heißt im WLAN „Babyphone <Modell>“.
- Keine Server, keine SDKs für Werbung/Analyse/Absturzberichte. `INTERNET` nur fürs lokale Netz; ins Internet
  geht nur der Datenschutz-Link (öffnet den Browser).
- Lokal: SharedPreferences `settings` (Rolle, letzte Adresse, Ziel des Eltern-Geräts Host/Port/Name, Nur-Ton,
  Helligkeit, Kamera, Piep-Einstellungen, Herzschlag-Zeitstempel); Diagnose-Protokoll `files/diag/diag.log`
  (+ `diag.1.log`, je 512 KB; enthält IPs und Modellnamen, nie Bild/Ton), Weitergabe nur über „Protokoll teilen“
  (Android-Teilen-Menü); Rückblick 60 s **nur im RAM** des Eltern-Geräts. `allowBackup=false`, Backup-Regeln
  schließen alles aus.
- Der Signalisierungs-Server bindet an **alle** Netzwerk-Schnittstellen (nicht nur WLAN) – siehe offene Punkte in PLAN.md.

---

## 1. Datenschutzerklärung
**URL:** `https://mohrin.de/babyphone/privacy.html`
*Datei: `play/datenschutz.html` (EN + DE auf einer Seite; Verantwortlicher Gordon Mohrin, gordon.mohrin@gmail.com).
Hochladen mit `sh play/deploy-privacy.sh` (Zugang steht in `play/deploy-target.local`, nicht im Skript). Die App verlinkt genau diese URL schon (Startbildschirm und Diagnose,
`ui/PrivacyLink.kt`) – Google verlangt den Link bei Kamera/Mikrofon auch in der App.* ⏳ **Blocker:** *Stand 29. 11. liefert die URL noch
**404**. Erst hochladen und Status 200 prüfen, dann App anlegen und Release einreichen – sonst lässt sich das
Feld nicht sinnvoll ausfüllen und die Prüfung lehnt wegen toter Datenschutz-URL ab.*

## 2. App-Zugriff
**Alle Funktionen sind ohne besondere Zugriffsrechte verfügbar.** *(kein Login, kein Konto, keine Bezahlschranke)*
*Optional ins Feld „Anleitung“ bzw. bei Rückfragen der Prüfer (englisch):*
> No login is needed. The app needs two Android phones on the same Wi-Fi: open the app on phone A, tap "Baby unit" and then "Start baby unit"; open it on phone B and tap "Parent unit" – phone B lists phone A automatically (or enter the IP address shown on phone A).

## 3. Werbung
**Nein, meine App enthält keine Werbung.**

## 4. Werbe-ID (Advertising ID)
**Nein**, die App verwendet keine Werbe-ID. *(keine `AD_ID`-Berechtigung, keine Werbe-/Analyse-SDKs; nach dem
ersten Release-Build kurz im zusammengeführten Manifest prüfen, dass keine Bibliothek `AD_ID` einschleppt)*

## 5. Einstufung des Inhalts (IARC-Fragebogen)
- E-Mail-Adresse für die Einstufung: `gordon.mohrin@gmail.com`
- Kategorie: **„Alle anderen App-Typen“** (Utility, Productivity, Communication, or Other)
- Gewalt, Angst, Sexualität, Nacktheit, vulgäre Sprache, Drogen/Alkohol/Tabak, Glücksspiel, Hass: **überall Nein**
- „Können Nutzer miteinander interagieren oder Inhalte austauschen (Sprache, Text, Bilder, Audio)?“ **Ja**
  *Begründung: Das Baby-Gerät überträgt Live-Bild und -Ton an Eltern-Geräte – das können Handys verschiedener
  Personen sein (zwei Eltern), und in der Beta kann sich jeder im WLAN verbinden. Ehrlicher ist „Ja“; das ergibt
  nur den Hinweis „Nutzer interagieren“, keine höhere Altersstufe. Es gibt keinen Chat, kein Profil, keinen
  Kontakt zu Fremden über das Internet.*
- Teilt den aktuellen Standort mit anderen Nutzern: **Nein**
- Digitale Käufe: **Nein** · Webbrowser oder Suchmaschine: **Nein** · Inhalte aus dem Internet (UGC-Plattform): **Nein**
- *Erwartetes Ergebnis: USK 0 / PEGI 3 / ESRB Everyone, mit Zusatzhinweis „Nutzer interagieren“.*
- **Tatsächlich (abgesendet 30.11.):** PEGI 3, ESRB Everyone, IARC 3+, aber **USK 16** („erhöhte Kommunikationsrisiken“).
  Weitere Antworten: UGC Hauptquelle Nein, öffentliches Teilen von Nacktheit/Gewalt Nein, Blockieren/Melden/
  Chat-Moderation Nein, „nur eingeladene Freunde“ Nein (Beta: jeder im WLAN), Online-Inhalte Nein,
  altersbeschränkte Produkte Nein, Belohnungen/NFT Nein, News/Bildung Nein.

## 6. Zielgruppe und Inhalte
- Altersgruppen: **18 und älter** (nur diese)
- *Damit gelten die Familien-Richtlinien nicht. Die App ist ein Werkzeug für Eltern und andere Erwachsene –
  Kinder bedienen sie nicht, sie werden nur gefilmt.*
- „Könnte der Store-Eintrag unbeabsichtigt Kinder ansprechen?“ **Nein**
  *Wichtig für die Grafiken: keine Comic-Babys, Kuscheltiere, Kinderfarben oder Kinderfiguren in Icon,
  Feature-Grafik und Screenshots. Google lehnt sonst ab („könnte Kinder ansprechen“). Echte Screenshots der App
  (Text, Status, Testbild) sind unproblematisch.*
- „Zugriff für Minderjährige einschränken“ (Restrict Minor Access): **nicht nötig** *(optional; würde auch
  minderjährige Tester ausschließen)*

## 7. Datensicherheit (Data safety)
*Kernfrage: Zählt die Übertragung zwischen den eigenen Handys als „Erhebung“? Google definiert „collect“ als
„transmitting data from your app off a user's device“ – das passiert hier (Bild/Ton verlassen das Baby-Gerät),
auch wenn der Entwickler nie etwas bekommt. Die Ausnahme „Ende-zu-Ende-Verschlüsselung“ (nur Sender und
Empfänger können es lesen) greift in der Beta **nicht vollständig**: Der Ton-Notkanal und die Statusnachrichten
gehen unverschlüsselt durchs WLAN, und die Gegenstelle wird nicht geprüft. Deshalb die vorsichtige, ehrliche
Antwort: Bild, Ton und Gerätestatus als „erhoben“ angeben, „nicht geteilt“, „flüchtig verarbeitet“,
„nicht durchgehend verschlüsselt“. Lieber eine strengere Angabe als eine, die Google später als falsch wertet.*

**Überblick**
- „Erhebt oder teilt deine App erforderliche Nutzerdatentypen?“ **Ja**
- „Werden alle von deiner App erhobenen Nutzerdaten bei der Übertragung verschlüsselt?“ **Nein**
  *(Bild/Ton per WebRTC ja, Ton-Notkanal und Status nein – „alle“ stimmt also nicht. Ab Phase 3 mit
  verschlüsseltem Kanal auf „Ja“ ändern.)*
- Konto: **Die App ermöglicht keine Kontoerstellung / kein Login.**
- „Bietest du Nutzern eine Möglichkeit, das Löschen ihrer Daten zu beantragen?“ **Nein**
  *(Es gibt beim Entwickler nichts zu löschen: Nichts wird an uns übertragen oder irgendwo außerhalb der Handys
  gespeichert; die übertragenen Daten werden nur live angezeigt/abgespielt. Lokale Daten löscht man durch
  Deinstallieren. Falls die Console eine Option wie „Daten werden automatisch gelöscht“ anbietet, die wählen.
  Die Frage erscheint meist nur bei Apps mit Konto – zeigt die Console sie nicht, entfällt sie einfach.)*

**Datentypen** – genau diese drei ankreuzen:

| Kategorie → Datentyp | Erhoben | Geteilt | Flüchtig verarbeitet | Pflicht/optional | Zweck |
|---|---|---|---|---|---|
| Audio → **Sprach- oder Tonaufnahmen** | Ja | Nein | **Ja** | **Pflicht** (Kern der App) | App-Funktionen |
| Fotos und Videos → **Videos** | Ja | Nein | **Ja** | **Optional** (Nur-Ton-Modus schaltet das Bild ab) | App-Funktionen |
| App-Info und -Leistung → **Diagnose** | Ja | Nein | **Ja** | **Pflicht** | App-Funktionen |

*Begründungen:*
- *Ton/Video: Live-Übertragung vom Baby- zum Eltern-Gerät. Flüchtig = nur im Speicher und nicht länger als für
  die Echtzeit-Anzeige nötig; der Rückblick (60 s Bild, nur RAM, nie auf Disk, weg beim Stoppen) ist Teil
  dieser Live-Anzeige. Es gibt keine Aufnahme-Funktion.*
- *„Geteilt“ heißt bei Google: an **Dritte** übertragen. Empfänger sind die eigenen Eltern-Geräte des Nutzers,
  nicht Dritte. (Dass in der Beta auch Fremde im WLAN zuschauen könnten, ist eine Sicherheitslücke, keine
  gewollte Weitergabe – steht offen in Store-Text und Datenschutzerklärung.)*
- *Diagnose: Akkustand, Ladezustand, Akkutemperatur, Mikro-/Kamera-Zustand gehen ans Eltern-Gerät – Google
  nennt „battery life“ ausdrücklich als Beispiel für „Diagnostics“.*
- *Nicht angekreuzt:*
  - *Geräte- oder andere IDs: Der Modellname („Pixel 7a“) ist kein Kennzeichen eines einzelnen Geräts (Google
    meint IMEI, MAC, Werbe-ID, Installations-ID). Lokale IP-Adressen sind reine Verbindungstechnik und werden
    nicht zur Standortbestimmung genutzt.*
  - *Diagnose-Protokoll teilen: geschieht nur auf ausdrücklichen Tipp über das Android-Teilen-Menü an ein Ziel,
    das der Nutzer wählt; die App selbst überträgt nichts („nutzerinitiierte Aktion“).*
  - *Standort, Kontakte, Fotos, Dateien, Kalender, Nachrichten, Finanzen, Gesundheit, installierte Apps,
    Websuche: nichts davon.*
- *Später (Phase 3, Kopplung + verschlüsselter Kanal): Sobald wirklich **alles** Ende-zu-Ende verschlüsselt und
  die Gegenstelle geprüft ist, darf man laut Google „keine Daten erhoben“ angeben – dann neu bewerten.*

## 8. Vordergrunddienste (Foreground service permissions)
Die Console fragt das nach dem ersten AAB-Upload ab. Erklärt sind drei Typen: **camera**, **microphone**
(beide im Dienst `de.mohrin.babyphone.baby.BabyService`, `foregroundServiceType="camera|microphone"`) und
**mediaPlayback** (`de.mohrin.babyphone.parent.ParentService`). Alle drei ankreuzen.

### 8a. Baby-Gerät: Kamera + Mikrofon
- Typen: **Kamera (camera)** und **Mikrofon (microphone)**
- Anwendungsfall Kamera: **Kamera-Streaming im Hintergrund** (Background camera streaming)
- Anwendungsfall Mikrofon: **Audiozugriff im Hintergrund** (Background audio access) – bzw. „Sonstiges“ mit dem Text unten
- **Beschreibung der Funktion (englisch einfügen, je Typ ein eigener Text):**

  **Kamera (camera)** – drei Felder:
  > **What the feature does:** The phone placed next to the baby (the "baby unit") streams a live camera picture over the local Wi-Fi, directly to the parents' phone running the same app (the "parent unit"). No server is involved and nothing is recorded or uploaded. The user starts it by tapping "Baby unit" and then "Start baby unit". An ongoing notification "Baby unit is on" stays visible until the user taps Stop in the app or in the notification.
  >
  > **Why it must run while the user is not in the app:** A baby monitor is used while the baby sleeps. The baby unit's screen is turned off or another app is opened, often for hours, and the parents must keep seeing the baby the whole time. The camera has to keep capturing while the app is in the background and the screen is off; otherwise the parents lose the picture.
  >
  > **Impact if deferred or interrupted:** The task cannot be deferred: the picture is live and only useful in real time. If the system stopped or delayed the service, the parents would no longer see the baby without noticing at once, which is a safety problem. The parent unit would raise a connection-loss alarm, but the baby would be unmonitored until someone restarts the baby unit by hand.

  **Mikrofon (microphone)** – drei Felder:
  > **What the feature does:** The baby unit continuously captures sound from the room through the microphone. It sends the sound live over the local Wi-Fi only to the parent unit, so parents hear the baby cry, cough or wake up. Nothing is recorded, stored or sent to any server. It starts when the user taps "Baby unit" and then "Start baby unit", and shows the ongoing notification "Baby unit is on" until the user stops it.
  >
  > **Why it must run while the user is not in the app:** Sound is the most important signal of a baby monitor and is needed all night while the phone's screen is off and nobody is using the app. The microphone must keep capturing in the background; otherwise the parents hear nothing.
  >
  > **Impact if deferred or interrupted:** Live audio cannot be deferred. If capture stopped or were delayed, parents would hear silence and could not tell that the baby is crying. The app treats missing sound as an error and alarms the parent unit, but the baby would not be monitored until the user restarts the baby unit.
- **Video-Link:** ⏳ `play/fgs-demo-baby-camera-microphone.mp4` (40 s, Release 0.2.5, zwei Emulatoren nebeneinander) als **„Nicht gelistet“** auf YouTube
  hochladen und den Link bei beiden Typen eintragen. Google will sehen, dass der Nutzer es selbst startet
  (Tippen auf „Baby-Gerät“, dann „Baby-Gerät starten“) und dass es bei Bildschirm aus weiterläuft.

### 8b. Eltern-Gerät: Medienwiedergabe
- Typ: **Medienwiedergabe (mediaPlayback)**
- Anwendungsfall: **Medienwiedergabe** (Audio-/Videowiedergabe im Hintergrund, auch Streaming)
- **Beschreibung der Funktion (englisch einfügen):**

  **Medienwiedergabe (mediaPlayback)** – drei Felder:
  > **What the feature does:** The parents' phone (the "parent unit") receives the live sound and picture from the baby unit over the local Wi-Fi. It plays the sound continuously through the loudspeaker. It also checks the connection every few seconds and sounds an alarm if sound stops arriving. It starts when the user taps Connect and shows the ongoing notification "Parent unit is listening" until the user taps Stop.
  >
  > **Why it must run while the user is not in the app:** Parents put the phone down with the screen off, or use other apps, while still listening to the baby, often all night. Playback and the connection watchdog must continue in the background; otherwise the parents stop hearing the baby the moment the screen turns off.
  >
  > **Impact if deferred or interrupted:** Playback of a live audio stream cannot be deferred. If the service were stopped or paused, the parents would hear nothing and would not be warned that monitoring has stopped. Interruption would defeat the purpose of the app and could put the baby at risk.
- **Video-Link:** ⏳ `play/fgs-demo-parent-mediaPlayback.mp4` (40 s, Release 0.2.5: Verbinden, Home, Benachrichtigung,
  Bildschirm aus, weiter verbunden, Stopp), ebenfalls „Nicht gelistet“.
- *Hinweis zu beiden Videos: aufgenommen auf Emulatoren (virtuelle Kamera-Szene). Falls Google Aufnahmen von
  echten Geräten verlangt, auf den Handys neu aufnehmen.*

*Die Console hat pro Typ drei Felder (Was macht die Funktion / Warum muss sie laufen, wenn der Nutzer nicht in
der App ist / Auswirkung, wenn das System sie aufschiebt oder unterbricht) – die Texte oben sind schon so
aufgeteilt.*

## 9. Weitere Erklärungen
- **Gesundheits-Apps:** **Keine Gesundheitsfunktionen.** *Babyphone überwacht weder Atmung noch Schlaf noch
  Vitalwerte; es überträgt nur Bild und Ton. Deshalb weder „Gesundheit und Fitness“ noch „Medizinisch“ wählen.
  In allen Texten nie „SIDS“, „Atmung“, „schützt dein Baby“ o. Ä. versprechen – steht so auch im Hinweis
  „kein Medizinprodukt“.*
- **Kinderschutz-Standards (Child safety standards):** **nicht betroffen** – Pflicht nur für Apps der Kategorien
  „Soziale Netzwerke“ oder „Dating“ und für Zufalls-Chats. Falls die Console trotzdem fragt: keine sozialen
  Funktionen, keine nutzergenerierten öffentlichen Inhalte.
- Regierungs-App: **Nein** · Finanzfunktionen: **keine** · Nachrichten-App: **Nein**
- Covid-19-Kontaktverfolgung / Gesundheitsstatus: **Nein**
- Foto- und Video-Berechtigungen (`READ_MEDIA_*`): **nicht erklärt, nicht nötig** · exakte Wecker: **nicht
  verwendet** (Watchdog nutzt inexakte AlarmManager-Wecker) · Vollbild-Intent: **nicht verwendet**
- Zugriff auf alle Dateien / Paketsichtbarkeit / Bedienungshilfen / VPN: **nicht verwendet**

---

## Store-Einstellungen
- **App oder Spiel:** App · **Kostenlos** *(Achtung: einmal kostenlos = für immer kostenlos, das lässt sich bei
  Google nicht mehr auf kostenpflichtig ändern – passt zum Claim „Forever free“, ist aber endgültig)*
- **Kategorie:** **Parenting** *(in der deutschen Console die Eltern-Kategorie; Alternative „Tools“. Nicht
  „Gesundheit & Fitness“ oder „Medizin“ – das würde Gesundheitsfunktionen nahelegen.)*
- **Tags:** bis zu 5 aus der Console-Liste, z. B. Baby/Eltern, Video, Überwachung/Kamera – nehmen, was die Liste
  anbietet.
- **Kontakt:** E-Mail `gordon.mohrin@gmail.com` (öffentlich sichtbar) · Website: **leer lassen** oder später das
  GitHub-Repo bzw. `https://mohrin.de/babyphone/` *(gibt es noch nicht – nur die Datenschutzseite)* ·
  Telefon: leer.
- **Standardsprache:** Englisch (USA) · **Übersetzung:** Deutsch (Deutschland)
- **Länder:** für den geschlossenen Test **alle Länder** *(Tester kommen auch aus internationalen Gruppen; die App
  hat keine länderspezifischen Inhalte)*. Für die Produktion später neu entscheiden.

## Store-Eintrag (Dateien)
| Feld | Englisch (Standard) | Deutsch | Zeichen EN / DE (Grenze) |
|---|---|---|---|
| App-Name | `fastlane/metadata/android/en-US/title.txt` | `…/de-DE/title.txt` | 29 / 27 (30) |
| Kurzbeschreibung | `…/en-US/short_description.txt` | `…/de-DE/short_description.txt` | 71 / 71 (80) |
| Vollständige Beschreibung | `…/en-US/full_description.txt` | `…/de-DE/full_description.txt` | 3390 / 3571 (4000) |
| Versionshinweise (versionCode 7) | `…/en-US/changelogs/7.txt` | `…/de-DE/changelogs/7.txt` | 364 / 375 (500) |
| App-Symbol 512×512 | `…/en-US/images/icon.png` | `…/de-DE/images/icon.png` (gleiches Symbol) | ✅ |
| Feature-Grafik 1024×500 | `…/en-US/images/featureGraphic.png` | `…/de-DE/images/featureGraphic.png` | ✅ |
| Smartphone-Screenshots (2–8) | `…/en-US/images/phoneScreenshots/1–7.png` | `…/de-DE/images/phoneScreenshots/1–7.png` | ✅ (7 je Sprache, 1080×2160) |

*Regeln aus der Metadaten-Richtlinie, eingehalten: Name ohne „free“, „no ads“, „best“, Emojis, Großbuchstaben-
Text; Kurzbeschreibung ohne Preis-/Werbeaussagen („free“, „#1“); der Claim steht nur in der langen Beschreibung (dort
erlaubt, solange er stimmt). ⏳ **Offener Punkt am Claim:** Das Repo ist noch nicht öffentlich, deshalb heißt
es in der Beta „Forever free, no ads. Open source soon: the source code will be published before the public
release.“ (DE: „Für immer kostenlos, ohne Werbung. Bald Open Source: …“). Sobald das Repo öffentlich ist,
wieder auf Gordons Fassung „Forever free, no ads, open source.“ / „Für immer kostenlos, ohne Werbung, Open
Source.“ zurückstellen. Keine Vergleiche mit anderen Apps,
keine Testimonials. In Grafiken ebenfalls kein „free“/„no ads“ und keine Ranglisten.*

## Hinweis für Tester (geschlossener Test)
Feld „Feedback-Kanal“ / Beschreibung des Tests – E-Mail `gordon.mohrin@gmail.com` (oder die Google Group).
Text zum Einfügen bzw. für die Einladung:

> **EN:** Thanks for testing Babyphone! You need two Android phones (Android 7 or newer) on the same Wi-Fi. Open the app on one phone, tap "Baby unit" and then "Start baby unit". Then open it on the other phone and tap "Parent unit". Please try a whole night if you can, and tell us when something does not work – the "Diagnostics" button has "Share log" for a log without picture or sound. Important: this beta has no pairing yet, so anyone on the same Wi-Fi could connect. Use it only on your own home Wi-Fi. Feedback: gordon.mohrin@gmail.com. Please stay opted in for at least 14 days.
>
> **DE:** Danke fürs Testen von Babyphone! Du brauchst zwei Android-Handys (ab Android 7) im selben WLAN. Öffne die App auf dem einen Handy, tippe „Baby-Gerät“ und dann „Baby-Gerät starten“. Danach öffne sie auf dem anderen Handy und tippe „Eltern-Gerät“. Probier es wenn möglich eine ganze Nacht und sag Bescheid, wenn etwas nicht klappt – unter „Diagnose“ gibt es „Protokoll teilen“ (ohne Bild und Ton). Wichtig: Diese Beta hat noch keine Kopplung, jeder im selben WLAN könnte sich verbinden. Nutze sie nur in deinem eigenen WLAN zu Hause. Feedback: gordon.mohrin@gmail.com. Bitte bleib mindestens 14 Tage dabei.


## Video-Links für die Vordergrunddienst-Erklärung (YouTube, nicht gelistet, 30.11.)
- Baby-Gerät (camera + microphone): https://youtu.be/yGl7tyOQXCc
- Eltern-Gerät (mediaPlayback): https://youtu.be/PhIBld-g9uY
