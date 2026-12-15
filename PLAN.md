# Babyphone – Phasenplan

Stand: 28.11.2026. Grundlage: [RECHERCHE.md](RECHERCHE.md) und die Detailberichte in [research/](research/).

## Leitlinien

1. **Stille darf nie „alles gut“ heißen.** Das Eltern-Handy zeigt nur dann „OK“, wenn wirklich gerade Ton ankommt. Alles andere ist ein sichtbarer und hörbarer Fehler.
2. **Ton vor Bild.** Wird die Verbindung schlecht, wird zuerst das Bild schlechter, nie der Ton.
3. **Ohne fremde Server.** Im WLAN reden die zwei Handys direkt miteinander. Kein Konto, keine Cloud, keine Werbung, kein Zeitlimit.
4. **Erst Zuverlässigkeit, dann Komfort.** Schlaflieder und Statistik kommen nach Alarm und Wiederverbindung.

## Was andere Apps falsch machen (aus rund 400 gelesenen Play-Store-Bewertungen)

| Fehler der anderen | Beispiele | Wie wir es besser machen | Phase |
|---|---|---|---|
| Verbindung weg, App zeigt trotzdem „Baby schläft“ / „Ton aktiv“ | Babyphone 3G, Saby, Dormi | Herzschlag alle 1–2 s; „OK“ nur bei echtem Ton-Eingang; lauter Alarm nach ~10 s ohne Daten | 2 |
| App wird im Hintergrund / bei Bildschirm aus beendet | Dormi, Babyphone 3G, Cloud Baby Monitor | Vordergrund-Dienst mit Kamera/Mikrofon-Typ, WakeLock, WifiLock ab Tag 1; Nachttest im Einrichtungs-Assistenten; dunkler „Bildschirm-an“-Modus als Ausweg | 1, 4 |
| Kein Ton, zu leise, Ton aus der Hörmuschel, Echo | Annie, Bibino, Cloud | Wiedergabe immer über Lautsprecher, eigene Lautstärke; Rauschunterdrückung aus, damit leise Geräusche hörbar bleiben; Pegelanzeige auf beiden Seiten | 1, 2 |
| Server des Anbieters fällt aus, nichts geht mehr | Babyphone 3G (Silvester 2023), Bibino | Direktverbindung im WLAN, kein Server nötig | 1 |
| Bild friert ein und sieht wie live aus; 2 s+ Verzögerung | BabyCam, Bibino | „Bild ist X s alt“ + roter Rahmen; Kamera-Wächter startet die Kamera neu; Bildrate/Bitrate passt sich an | 2 |
| Alarm kommt nicht, zu spät oder dauernd falsch | Bibino, Babyphone 3G | Ton läuft immer durch, Erkennung ist nur Zusatz; Empfindlichkeit mit Live-Pegel; Testalarm-Knopf | 4 |
| Fremde sehen das Baby (Hotel-WLAN) | BabyCam (Arjona) | Kopplung nur per QR-Code im selben Raum, verschlüsselt; Baby-Handy zeigt, wer zuschaut | 3 |
| Kopplung nach Update kaputt | Bibino, Saby | Protokoll mit Versionsnummer, alte Gegenstelle wird mitgetestet; QR + Code + manuelle IP als Ausweichwege | 3 |
| Abo-Fallen, Zeitlimit schaltet lautlos ab, Werbung weckt Baby | Annie, Saby, Dormi, Bibino | gibt es bei uns nicht | – |
| „Verbindungsfehler“ ohne Erklärung | BabyCam | konkrete Fehlertexte, Diagnose-Protokoll zum Teilen | 2 |

## Technik-Entscheidungen

| Thema | Entscheidung | Grund |
|---|---|---|
| Sprache / UI | Kotlin, Jetpack Compose | wie im Notch-Projekt, Werkzeuge sind da |
| Übertragung | WebRTC (`io.github.webrtc-sdk:android`), im WLAN ohne STUN/TURN | Verschlüsselung, Jitter-Puffer und Bitraten-Anpassung inklusive; Eigenbau wäre 4–8 Wochen. Die Stream-Bibliothek ist seit 09/2025 ohne Update. |
| Verbindungsaufbau | Baby-Handy ist der Server: eigener TCP-Kanal für Signalisierung und Herzschlag | kein Server nötig; der Herzschlag läuft unabhängig vom Medienstrom |
| Finden | NSD/mDNS im WLAN, QR-Code (Phase 3), manuelle IP als Notnagel | mDNS ist nicht überall zuverlässig |
| Ton | Opus mono, Fehlerkorrektur an, Echo-/Rausch-/Pegelautomatik aus | leises Atmen und Wimmern sollen ankommen |
| Ton-Notkanal | zweiter, einfacher Tonweg über den TCP-Kanal, falls WebRTC hängt | „Ton funktioniert immer“ (Phase 2) |
| Android-Version | minSdk 24 (Android 7) wenn die Bibliothek es zulässt, sonst 26; target 36 | alte Schubladen-Handys als Baby-Gerät |
| Sprache der App | Code und Standardtexte englisch, deutsche Übersetzung dabei | öffentliches Projekt |
| Testen | zwei Emulatoren (`bm_a`, `bm_b`, teilen sich ein virtuelles WLAN), stumm; künstliche Bild-/Tonquelle im Debug-Build; Pixel 3 für echte Kamera/Mikrofon | automatisch prüfbar ohne Menschen |
| Paketname | `de.mohrin.babyphone` (Arbeitsname „Babyphone“) | änderbar bis zur Veröffentlichung |

## Phasen

### Phase 0 – Vorbereitung ✅
- Recherche Apps, Bewertungen, Technik
- Build-Umgebung, zwei Emulatoren, Pixel 3 per ADB (Android 12) erreichbar

### Phase 1 – Grundfunktion ✅
Ziel: Baby-Handy sendet Bild und Ton, Eltern-Handy zeigt und spielt es ab – auch bei ausgeschaltetem Bildschirm.
- Startbildschirm: „Baby-Gerät“ oder „Eltern-Gerät“
- Baby-Gerät: Kamera + Mikrofon, Vordergrund-Dienst, WakeLock/WifiLock, zeigt eigene IP
- Eltern-Gerät: findet Baby-Gerät im WLAN (NSD) oder per IP, zeigt Bild, spielt Ton über Lautsprecher
- Verbindungsstatus sichtbar (verbunden / verbindet / getrennt)
- Debug: künstliche Bild- und Tonquelle, Statistik-Zeilen im Log
- Abnahme: 2 Emulatoren 10 min stabil; Pixel 3 als Baby-Gerät mit echtem Bild und Ton

### Phase 2 – Ausfallsicherheit (wichtigste Phase) ✅ auf Emulatoren, echte Handys offen
Testbericht: [docs/TEST-PHASE2.md](docs/TEST-PHASE2.md)
- Herzschlag in beide Richtungen, Sequenznummer + Zeitstempel
- Medien-Wächter: kommen Tonpakete? kommen Bilder? Pegel am Eltern-Gerät gemessen
- Stufen: 3 s Warnung → 5 s Neuaufbau der Verbindung → 10 s **lauter Alarm** (Alarm-Lautstärke, auch bei Stumm, Vibration)
- Automatisches Wiederverbinden ohne Limit, bei WLAN-Wechsel sofort
- Ehrliche Anzeige: „Ton kommt an“ mit Pegel, „Bild ist X s alt“, roter Rahmen bei altem Bild
- Kamera-Wächter (Kamera hängt → Neustart), Ton-Notkanal
- Ton vor Bild: Bild wird zuerst gedrosselt; Nur-Ton-Modus
- Akkustand, Ladestatus, Temperatur des Baby-Geräts; Warnung bei niedrigem Akku
- Baby-Gerät piept leise/zeigt an, wenn lange niemand verbunden ist (abschaltbar)
- Diagnose-Protokoll (lokal, teilbar)
- Abnahme: WLAN aus/an, Flugmodus, App-Kill, Doze im Emulator – jedes Mal Alarm und Selbstheilung
- Nachträge von Gordon (27.11., Version 0.2.2): Bild des Baby-Geräts immer quer (Lagesensor statt Anzeige); Stopp am Baby-Gerät beendet auch das Eltern-Gerät ohne Alarm (mit Rückfrage und Hinweiston); Rückblick: letzte Minute Bild im Arbeitsspeicher, Knopf „−10 s“ bis −60 s, Live-Ton und Alarm laufen weiter
- Nachtrag von Gordon (27.11., Version 0.2.3, aus Phase 4 vorgezogen): Helligkeitsregler am Eltern-Gerät – erst Belichtung der Baby-Kamera (bis +3 EV, dann Schwachlicht-Modus), darüber Aufhellen am Eltern-Gerät, auch im Rückblick; ohne Taschenlampe. Auf Pixel 3 + Pixel 7a geprüft; stockdunkles Zimmer noch offen
- Nachtrag von Gordon (28.11., Version 0.2.4): **Kamera wechseln** (aus Phase 5 vorgezogen) – am Baby-Gerät per Auswahl (gespeichert für den nächsten Start) und am Eltern-Gerät per Knopf „Kamera wechseln“; Namen wie „Hinten“, „Vorne (Weitwinkel)“ aus Brennweite und Sensorgröße; nur der Kamera-Aufnehmer wird getauscht, Ton und Verbindung laufen weiter; klappt die neue Kamera nicht, geht es sofort zurück zur vorigen (auch nach einem Neustart). **Einrichtungs-Vorschau** am Baby-Gerät: zeigt genau das gesendete Bild, solange der Bildschirm an ist (auch ohne Eltern-Gerät), ausblendbar; Bildschirm aus → Vorschau weg, Kamera nur noch, wenn ein Eltern-Gerät Bild will. Auf Emulatoren geprüft ([Testbericht](docs/TEST-PHASE2.md#nachtrag-kamera-wechseln-und-vorschau)); offen: Pixel 3 (hinten, vorne, vorne Weitwinkel)
- Offen auf echten Handys: hörbarer Alarm (Lautstärke 0, Stumm, Bitte nicht stören), echtes Mikrofon bei Anruf, Notkanal-Klang, Bild richtig herum, Stundenlauf

### Phase 3 – Kopplung und Sicherheit
- Kopplung per QR-Code (IP, Port, Schlüssel), Ersatz: 6-stelliger Code
- Nur gekoppelte Geräte dürfen verbinden; gegenseitige Prüfung; alles verschlüsselt
- Baby-Gerät zeigt „N Zuschauer“; mehrere Eltern-Geräte gleichzeitig
- Gekoppelte Geräte merken, Wiederfinden nach IP-Wechsel
- Protokoll-Version im Handshake („bitte beide aktualisieren“)

### Phase 4 – Nachtbetrieb
- Geräusch-Alarm mit einstellbarer Schwelle, Live-Pegel, Testalarm
- Einrichtungs-Assistent: Berechtigungen, Akku-Optimierung, Hersteller-Hinweise (Xiaomi, Samsung, Huawei …), 10-Minuten-Nachttest
- Dunkler Modus auf dem Baby-Gerät (Bildschirm schwarz, aber an), automatisches „Bitte nicht stören“
- Nachtsicht: Belichtung und Aufhellen sind seit 0.2.3 fertig (siehe Phase 2); offen: Taschenlampe fernschalten (geht von selbst wieder aus)
- Gegensprechen (gedrückt halten)
- Eltern-Gerät: Ton läuft bei Bildschirm aus weiter, Bild-im-Bild

### Phase 5 – Komfort
- Weißes Rauschen / Schlaflieder (ohne Echo im Tonweg)
- Ereignis-Protokoll (Geräusche, Verbindungen, Akku)
- Zoom, Auflösung wählen (Kamera wechseln ist seit 0.2.4 fertig, siehe Phase 2)
- Hitze-Schutz: Bildrate senken, wenn das Baby-Gerät heiß wird
- Bewegungs-Alarm
- Zuschauen im Browser (PC)

### Phase 6 – Unterwegs (optional)
- Ohne Router: Hotspot eines der Handys, Wi-Fi Direct
- Über Internet: nur mit eigenem kleinen Relay (z. B. zu Hause), nie Pflicht

### Phase 7 – Veröffentlichung
- 16-KB-Seitengröße prüfen (Play-Pflicht), Target 37 (`ACCESS_LOCAL_NETWORK`)
- Tests auf mehreren Herstellern, Datenschutzerklärung, Store-Eintrag
- Lizenz und Quellcode-Veröffentlichung entscheiden

## Offene Punkte für Gordon
- Name der App
- Entschieden (29.11.): Play Store und öffentliches Repo; Claim im Store: „Forever free, no ads, open source“. Erster Commit = Version 1 als Ganzes, danach sind alle Commits öffentlich
- Wird „über Internet“ (Phase 6) gebraucht?
