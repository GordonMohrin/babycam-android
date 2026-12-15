# Design "Nachtlicht"

Visuelle Gestaltung von Babycam Local (Android und iPhone). Die Struktur (Gruppen, Reihenfolge)
steht in `UX.md`; dieses Dokument legt nur das *Aussehen* fest. Entwürfe: Design-Canvas
"Babycam Local – Visuelles Design" (im Projekt verlinkt).

## Prinzipien
1. **Ruhig im Dunkeln**: Dunkles Nachtindigo als Grund, warmes Mondgold statt Weiß als Akzent.
   Ein heller Tagmodus folgt dem Systemschema.
2. **Ein Blick genügt**: Status oben, groß, mit Symbol + Farbe + Text (nie nur Farbe).
3. **Rot nur für Alarm, kritische Warnungen und "Beenden".** Bewegung blau, Rückblick violett.
4. **Ziele ≥ 48 dp / 44 pt**, Text ≥ 4,5:1 Kontrast.

## Farben
| Token | Nacht | Tag |
|---|---|---|
| Grund (`background`/`surface`) | `#0E1530` | `#FBF8F1` |
| Karte (`surfaceContainer*`) | `#18214A` | `#F2EDDF` |
| Linie (`outlineVariant`) / Rand (`outline`) | `#2E3A6E` / `#6F7BB0` | `#D9D3C2` / `#5A6490` |
| Akzent (`primary`) | Mond `#FFE7A3` (Text darauf `#0E1530`) | Indigo `#2B3A67` (Text darauf Weiß) |
| Text / gedämpft | `#F3F0E6` / `#C5CBE6` | `#1B2347` / `#434C78` |
| Status gut / Achtung / Alarm | `StatusGood #2E7D32` / `StatusWarn #F9A825` (schwarzer Text) / `StatusBad #C62828` | gleich |

Implementiert in `ui/Theme.kt` (Android) bzw. `Palette` in `BabycamLocalApp.swift` (iOS).

## Form und Schrift
Radien: Karten 18–24, Chips und Schalter voll rund. Abstand 12 zwischen Karten, 16–20 am Rand.
Schrift im Entwurf: Nunito (rund, gut lesbar bei wenig Licht), Titel 800. Die Apps verwenden bisher
die Systemschrift mit kräftigen Titeln; Nunito einzubinden ist ein offener Schritt (Schriftdatei +
Lizenzhinweis), siehe unten.

## Umgesetzt
Android: `Theme.kt` (Farbschemata, Formen), Fensterhintergrund (`window_night`/`window_day`, kein
weißes Aufblitzen), Startbildschirm (Rollenkarten mit Symbol, zuletzt benutzte Rolle zuerst),
`SectionCard`/`TechnicalSection`/`StopButton` (Abstände, Zielhöhen).
iOS: siehe `Palette` und Hintergründe in `ParentView.swift`/`StartView.swift`.

## Offen
- Nunito als App-Schrift (Android `res/font`, iOS Font-Bundle).
- Untere Aktionsleiste (Live, Nachtansicht) aus `UX.md` 4.1: im Entwurf, nicht umgesetzt.
- Nichts davon wurde kompiliert oder auf einem Gerät gesehen (kein SDK in der Entwurfsumgebung).
