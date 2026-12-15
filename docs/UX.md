# UX: Aufbau und Gruppierung der Bedienelemente

Stand: 2026-12-15 (Android 0.3.0 + Eltern-Gerät iOS). Dieses Dokument beschreibt die
**Informationsarchitektur** der App: was auf welchem Bildschirm steht, in welcher Reihenfolge,
in welcher Gruppe und warum. Es ist die Grundlage für das visuelle Design (Farben, Typografie,
Formen, Icons): Das Design ändert das *Aussehen*, nicht die hier festgelegte *Struktur*, ohne dass
dieses Dokument mit angepasst wird. Gleicher Inhalt in `babycam-android/docs/UX.md` und
`babycam-ios/docs/UX.md`.

## 1. Wofür die App benutzt wird (Nutzungssituationen)

| Situation | Wer, wo | Was zählt |
|---|---|---|
| **Einrichten** (einmalig, ruhig, Licht an) | Beide Handys in der Hand | Rollen wählen, koppeln (Code), Kamera ausrichten, Test |
| **Abends starten** (jeden Tag, in zwei Minuten) | Baby-Gerät ans Ladekabel, Eltern-Gerät aufs Nachttisch | Starten mit möglichst wenigen Tippern, sicher sein, dass es läuft |
| **Nachts schauen** (halb wach, dunkel, eine Hand, oft 3 Uhr) | Eltern-Gerät, Display grell | Auf einen Blick: *alles gut?* Dann wieder schlafen. Lautstärke/Helligkeit ohne Suchen. |
| **Nachts reagieren** (Alarm, Bewegung, Warnung) | Eltern-Gerät | Ursache sofort lesen, Alarm stumm schalten, zurückspulen. Nie eine Bedienung, die versehentlich die Überwachung beendet. |
| **Problem suchen** (selten) | Beide Handys | Technische Werte, Diagnose teilen |

Daraus folgen die Grundsätze:

1. **Ein Blick genügt.** Oben steht, ob alles gut ist (Status, Alarm). Ohne Scrollen.
2. **Was nachts verstellt wird, liegt direkt unter dem Bild**, nicht zwischen Technik-Zeilen.
3. **Warnungen stehen beim Status**, nicht in der Mitte der Einstellungen.
4. **Selten Gebrauchtes ist eingeklappt** (Technik, Diagnose), Wichtiges ist nie versteckt.
5. **Beenden liegt ganz unten, abgesetzt, und fragt nach.** Die Überwachung versehentlich
   zu beenden (Hosentasche, müder Daumen) ist der schlimmste Fehler der App.
6. **Eine Hand, Daumen unten**: große Ziele (mind. 48 dp / 44 pt), wichtige Dinge im unteren
   Bildschirmdrittel, nichts, was eine Wischgeste mit zwei Fingern braucht (Zoom ist die Ausnahme
   und nur ein Zusatz).

## 2. Farbsemantik (bleibt bei jedem Design erhalten)

| Bedeutung | Farbe heute | Regel |
|---|---|---|
| Alles gut | Grün (`StatusGood`) | Nur, wenn Ton wirklich ankommt |
| Achtung / Warnung | Gelb (`StatusWarn`), schwarzer Text | Etwas ist nicht in Ordnung, aber noch kein Alarm |
| Alarm / Fehler / Beenden | Rot (`StatusBad`) | Nur Alarm, kritische Warnungen und Beenden |
| Bewegung erkannt | Blau (`MotionColor`) | Klar anders als Alarm-Rot |
| Zurückspulen (nicht live) | Violett (`LookbackColor`) | Alles, was *nicht live* ist, sieht anders aus |

Rot darf nicht für Dekoration oder für etwas Harmloses benutzt werden, sonst wirkt der echte Alarm
nicht mehr.

## 3. Bildschirme und ihre Struktur

Zustände in der App (`MainActivity.Screen`): **Start → Baby-Gerät | Eltern-Gerät → Diagnose**.

### 3.1 Start (unverändert)

Zwei große Rollen-Buttons (Baby-Gerät, Eltern-Gerät), der zuletzt benutzte ist hervorgehoben,
darüber evtl. die Karte „Baby-Gerät wurde um hh:mm beendet", unten der Datenschutz-Link.
Offen für später: zuletzt benutzte Rolle an erster Stelle, Start-Direktlink („Wie gestern").

### 3.2 Eltern-Gerät, laufend (Hauptbildschirm der Nacht) – **umgestaltet**

Reihenfolge von oben nach unten (Hochformat; Querformat identisch, nur das Bild füllt die Breite
und der Status liegt als Streifen darüber):

| # | Gruppe | Inhalt | Anmerkung |
|---|---|---|---|
| – | **Banner** (fest oben, volle Breite) | Alarm-Banner (rot, mit „Stumm"), darunter Bewegungs-Banner (blau, „Zurückspulen" / „OK") und gelber Hinweis „Pause" | Nie von etwas anderem verdeckt, Alarm immer ganz oben |
| 1 | **Achtung** | Statuskarte (Ampel + Text + Pegel) · Warnkarten des Baby-Geräts (Akku, Hitze, Kamera) · Lautstärke-Warnungen (Medien/Alarm aus oder leise) mit Button · letzte Fehlermeldung | Alles, was Aufmerksamkeit braucht, in einem Block direkt unter dem Status. Vorher lagen die Warnungen mitten in der Liste. |
| 2 | **Bild** | Video (Tippen: Vollbild, Doppeltipp/Pinch: Zoom) · Zurückspul-Leiste (−10 s, −5 s, +5 s, +10 s, Live, gepuffert) | Unverändert. |
| 3 | **Ton & Bild** (Karte) | Lautstärke in der App (Regler + „Zurücksetzen") · Helligkeit (Regler + „Auto") · Schalter „Nur Ton" | Das, was nachts nachgestellt wird. Zuerst, vorher lag es verstreut. Helligkeit entfällt, wenn „Nur Ton" aktiv ist. |
| 4 | **Bewegungsalarm** (Karte, mit eigener Überschrift) | Schalter + Statuszeile · Empfindlichkeit · Bereich (ganzes Bild / wählen) · Hinweis mit Button **Nachtansicht** · letzte Bewegungen | Nachtansicht gehört hierher, weil sie nur mit aktivem Bewegungsalarm sinnvoll ist (sie endet, wenn er ausgeschaltet wird). Details nur sichtbar, wenn der Alarm an ist. |
| 5 | **Baby-Gerät** (Karte) | Name · Akku/Laden/Temperatur · Kamera (aktuelle + „Wechseln") · „Baby-Gerät in Standby schalten" | Alles über das Gerät am Bett an einer Stelle. |
| 6 | **Technik & Diagnose** (eingeklappt) | Codec, Bilder/s, Bitrate, Größe, Ping · Button „Diagnose" | Eingeklappt, weil sie im Alltag nie gebraucht werden. Der Zustand (auf/zu) bleibt über Drehen erhalten. |
| 7 | **Beenden** | Roter Button, fragt „Überwachung beenden?" (Bestätigung) | Ganz unten, abgesetzt. **Neu: Bestätigung auch auf Android** (iOS hatte sie schon). |

Vollbild: nur Alarm-Banner, Bewegungs-Banner, Statusstreifen (nur wenn nicht alles gut) und Bild.
Nachtansicht: schwarz, ein Satz Status in 30 % Weiß, Bildschirm auf 2 %. Sie endet bei Alarm,
Warnung, Bewegung, Pause-Hinweis, Ausschalten des Bewegungsalarms und Verlassen der App.

### 3.3 Eltern-Gerät, Sonderzustände (unverändert)

* **Koppeln**: nur Code-Eingabe (4 Buchstaben, große Schrift), kein Alarm, kein Bild.
* **Standby des Baby-Geräts**: Karte mit großem Button „Überwachung starten", Name des
  Baby-Geräts, Akku, „Trennen".
* **Baby-Gerät auswählen** (nicht verbunden): gefundene Geräte (antippen), manuelle Adresse,
  „Zurück", „Alle Baby-Geräte vergessen".
* **Beendet-Hinweis**: „Baby-Gerät wurde um hh:mm beendet" (kein Alarm, absichtlich).

### 3.4 Baby-Gerät, laufend – **umgestaltet** (Android)

Das Baby-Gerät steht meist am Ladekabel im Regal. Wichtig sind: *Hört jemand zu?* und *Ist es
sicher abgelegt?* Alles andere nur beim Einrichten.

| # | Gruppe | Inhalt |
|---|---|---|
| 1 | **Wer hört zu?** | „2 Eltern-Geräte verbunden" (grün) bzw. „Niemand hört zu" (gelb, nach der eingestellten Zeit rot und groß) · Namen · Mikrofon-Fehler (rot) · Notkanal-Hinweis · Fehler/Test-Hinweise |
| 2 | **Sicher abgelegt?** | Akku + Laden (gelb, wenn nicht geladen) · „Bildschirm darf aus, Handy am Ladegerät lassen" |
| 3 | **Überwachung / Standby** | Karte „Standby" mit Start-Button, oder Button „In Standby schalten" |
| 4 | **Einrichten** | Vorschau (einklappbar) · Kamera-Auswahl |
| 5 | **Koppeln** | Code (groß), gekoppelte Eltern-Geräte, „Neuer Code", „Alle entfernen" |
| 6 | **Verbindung** | Adresse(n) für Eltern-Geräte, WLAN-Name, Kamera/Mikrofon-Quelle, Helligkeit, Kamera-Zustand |
| 7 | **Hinweis bei „niemand hört zu"** | Piep-Schalter, Zeit-Auswahl |
| 8 | **Beenden** (mit Bestätigung, schon vorhanden) · Diagnose |

Neu gegenüber vorher: Zuhörer-Status steht ganz oben (vorher hinter Standby-Karte und Kopplungs-Karte),
Akku direkt darunter, der große Kopplungs-Code rutscht hinter Vorschau/Kamera (er wird nur einmal
pro neuem Eltern-Gerät gebraucht), Beenden bleibt zuletzt.

### 3.5 Eltern-Gerät iOS

Wie 3.2. Unterschiede, die gewollt bleiben: Lautstärke-Warnung weist auf die Seitentasten und den
Systemregler hin (iOS erlaubt keine App-Änderung), Auswahl der Kamera als Menü neben „Wechseln",
Start (Baby-Gerät auswählen) als Liste. Auf iOS gibt es kein Baby-Gerät.

## 4. Was **nicht** umgesetzt wurde (Vorschläge für die nächste Runde)

Sortiert nach Nutzen für die Nacht:

1. **Untere Aktionsleiste** (fest am unteren Rand, im Daumenbereich): *Nachtansicht*, *Stumm*
   (wenn Alarm), *Live* (wenn zurückgespult). Heute liegt „Nachtansicht" mitten im Scrollbereich.
   Erfordert einen Entwurf für Hochformat/Querformat und Vollbild.
2. **Nachtmodus-Schnellstart**: Ein Button „Gute Nacht" (setzt Helligkeit niedrig, Bewegungsalarm
   an, öffnet die Nachtansicht). Spart abends vier Tipper.
3. **Start-Abkürzung**: Bei „Eltern-Gerät" automatisch mit dem letzten Baby-Gerät verbinden
   (iOS hat „Zuletzt benutzt").
4. **Einrichtungs-Assistent** beim ersten Start: Rolle → Berechtigungen → Code → Kamera ausrichten
   → Testalarm, statt vieler einzelner Karten.
5. **Einstellungen als eigener Bildschirm** (Zahnrad oben rechts): Empfindlichkeit, Bereich,
   Piep-Einstellung. Der Hauptbildschirm bliebe auf *Ansehen* beschränkt.
6. **Lautstärke-Regler nahe am Daumen** (Seitenregler oder Stufen-Buttons „leiser/lauter").

## 5. Hinweise für das visuelle Design

* **Struktur bleibt**: Gruppen (1–7 in 3.2) sind Karten; die Reihenfolge ist Absicht. Wer sie
  ändern will, ändert zuerst dieses Dokument.
* **Karten**: heute `Card` (Material 3) bzw. Karte mit `secondarySystemBackground` (iOS) und
  Abstand 10 dp / 12 pt. Karten mit eigener Überschrift: „Ton & Bild", „Baby-Gerät", „Technik &
  Diagnose"; die Bewegungs-Karte bringt ihre Überschrift („Bewegungsalarm") selbst mit.
* **Einklappen**: nur „Technik & Diagnose" (Pfeil rechts, ganze Zeile antippbar). Hell/Dunkel:
  Material-Farbschema `BabyphoneTheme` (Nachtblau/Mondgelb), automatisch nach System.
* **Zielgrößen**: Hauptbuttons heute 52–64 dp hoch (Beenden, Verbinden, Standby-Start). Kleinere
  Ziele (Zurückspul-Tasten, Auswahlknöpfe) sollten nicht unter 48 dp / 44 pt fallen.
* **Schriftgrößen**: Alles muss auch mit großer Systemschrift lesbar bleiben (das Zurückspul-Raster
  bricht dafür schon um).
* **Nachts**: helle Flächen vermeiden. Nachtansicht und Vollbild sind schwarz. Auch Dunkelmodus der
  normalen Ansicht sollte nicht heller als nötig sein (kein reines Weiß als Fläche).
* **Texte**: kurz, ruhig, ohne Ausrufezeichen. Alarm-Texte nennen *Ursache und Dauer*
  („Seit 12 s kein Ton"), nicht nur „Fehler".
* **Barrierefreiheit**: Bezeichner (`testTag` / `accessibilityIdentifier`) wie `motion.toggle`,
  `camera.switch`, `parent.stop` bleiben bestehen, die UI-Tests hängen daran.

## 6. Änderungen dieser Runde (Code)

Android: `ui/ParentScreen.kt` (`InfoPanel` in Gruppen, `SectionCard`, `TechnicalSection`,
`StopButton` mit Bestätigung), `ui/BabyScreen.kt` (neue Reihenfolge), Strings (`section_*`,
`parent_stop_confirm_*`) in EN und DE.
iOS: `ParentView.swift` (`InfoPanel` in Gruppen, `SectionBox`, eingeklappte Technik),
`MotionViews.swift` (Hintergrund der Hinweiskarte, damit sie in der Karte sichtbar bleibt),
Strings `section_sound_picture`, `section_technical`, `role_baby`.

Nicht neu getestet: Die Änderungen wurden ohne Android-SDK/Xcode geschrieben (nur Code-Review).
Vor einer Test-Version bitte `./gradlew testDebugUnitTest assembleDebug` und die iOS-UI-Tests
laufen lassen; die UI-Tests suchen Elemente unter `parent.*`, `camera.*`, `motion.*` – ihre
Position im Scrollbereich hat sich verschoben.
