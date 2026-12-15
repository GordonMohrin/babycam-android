# Babyphone im Google Play Store – Plan für den geschlossenen Test (Beta)

Stand: 29. November 2026. Ziel: **geschlossener Test** mit Beta-Testern, die App **so, wie sie jetzt aussieht**
(kein Restyling – Style kommt während der Beta). Vorlage war `tinnitus-notch-android/play/`.
Alles, was sich vorbereiten lässt, liegt hier; offen (⏳) ist, was du selbst tun musst.

| Was | Wo | Status |
|---|---|---|
| App Bundle 0.2.7 (versionCode 9, Bewegungsalarm), mit deinem Upload-Schlüssel signiert | `app/build/outputs/bundle/release/app-release.aab` (neu bauen: `./gradlew :app:bundleRelease`, Schlüssel in `~/.android-keys/babyphone-upload.properties`) | ✅ gebaut + signiert (09.12.) · ✅ als Release-Entwurf "9 (0.2.7)" im geschlossenen Test (Alpha) gespeichert, Versionshinweise EN+DE · ⏳ du: prüfen und zur Überprüfung senden |
| Link zur Datenschutzerklärung in der App (Pflicht bei Kamera/Mikrofon) | Startbildschirm + Diagnose, `ui/PrivacyLink.kt` → `https://mohrin.de/babyphone/privacy.html` | ✅ |
| Datenschutzerklärung EN + DE | `play/datenschutz.html` | ✅ geschrieben · ✅ online (`sh play/deploy-privacy.sh`, Status 200) |
| Texte (Name, Kurz-/Langbeschreibung, Versionshinweise), EN + DE | `fastlane/metadata/android/en-US/`, `…/de-DE/` | ✅ |
| Antworten für alle Formulare („App-Inhalte“) | `play/app-inhalte.md` | ✅ (inkl. Vordergrunddienst-Texte §8) |
| Demo-Videos für die Vordergrunddienste (Baby: camera+microphone, Eltern: mediaPlayback) | `play/fgs-demo-baby-camera-microphone.mp4`, `play/fgs-demo-parent-mediaPlayback.mp4` (je 40 s, Emulatoren) | ✅ nicht gelistet auf YouTube, in der Erklärung eingetragen |
| Icon 512×512 (aus dem jetzigen Launcher-Icon), Feature-Grafik 1024×500, je 7 Screenshots 1080×2160 (EN + DE, Release 0.2.5 auf Emulatoren) | `fastlane/metadata/android/*/images/` · Feature-Grafik neu zeichnen: `sh play/grafik/render.sh` (Texte in `play/grafik/feature.html`) | ✅ · ⏳ bei neuem App-Namen Feature-Grafik und Screenshots neu (Name steht im Startbildschirm und im WLAN-Namen „Babyphone <Modell>“) |
| Developer-Konto | vorhanden (Notch-App) | ✅ |
| Geschlossener Test: ≥ 12 Tester × 14 Tage am Stück | Play Console | ⏳ du |
| Quellcode öffentlich (wegen „open source“) | GitHub, ein erster Commit | ⏳ du – **vor der Produktion**; bis dahin sagt der Store-Text „Open source soon“ |

## Fertige Dateien (alles in `babyphone/`)
| Was | Datei |
|---|---|
| App Bundle 0.2.5 / versionCode 7 (signiert) | `app/build/outputs/bundle/release/app-release.aab` |
| Datenschutzerklärung (EN + DE) | `play/datenschutz.html` → `https://mohrin.de/babyphone/privacy.html` |
| Upload-Skript Datenschutz | `play/deploy-privacy.sh` (+ `play/deploy-target.local`, privat) |
| Formular-Antworten, Tester-Text, FGS-Texte | `play/app-inhalte.md` |
| FGS-Videos | `play/fgs-demo-baby-camera-microphone.mp4`, `play/fgs-demo-parent-mediaPlayback.mp4` |
| Name, Kurz-, Langbeschreibung | `fastlane/metadata/android/{en-US,de-DE}/title.txt`, `short_description.txt`, `full_description.txt` |
| Versionshinweise | `fastlane/metadata/android/{en-US,de-DE}/changelogs/7.txt` |
| Icon 512×512 | `fastlane/metadata/android/{en-US,de-DE}/images/icon.png` |
| Feature-Grafik 1024×500 | `fastlane/metadata/android/{en-US,de-DE}/images/featureGraphic.png` |
| Screenshots 1080×2160 (je 7) | `fastlane/metadata/android/{en-US,de-DE}/images/phoneScreenshots/1.png … 7.png` |
| Grafik-Quellen | `play/grafik/feature.html`, `play/grafik/icon.html`, `play/grafik/render.sh` |

## 0. Entscheidungen
- **Name im Store:** „Babycam Local: Baby Monitor“ / „Babycam Local: Video-Babyphone“ (Gordon, 29.11.; App-Label „Babycam Local“). Der App-Name auf dem
  Handy bleibt „Babyphone“ (Arbeitsname; der endgültige Name ist in `../PLAN.md` noch offen – bis zur Produktion
  ändern geht, der Paketname `de.mohrin.babyphone` ist danach aber fest).
  *Grund: Im Titel sind „free“, „no ads“, Ranglisten und Emojis verboten; ein beschreibender Zusatz hilft bei
  der Suche. „Babyphone“ allein ist im Deutschen ein Gattungsbegriff und kaum auffindbar.*
- **Claim** (von dir entschieden): „Forever free, no ads, open source.“ / „Für immer kostenlos, ohne Werbung,
  Open Source.“ – **nur in der langen Beschreibung**. *Grund: Google verbietet „Free“/„No Ads“ ausdrücklich
  in Titel und Kurzbeschreibung (und in Grafiken); in der langen Beschreibung ist eine zutreffende Aussage
  erlaubt.* ⏳ **Offener Punkt:** Das Repo ist noch nicht öffentlich, und die Beschreibung muss zum Zeitpunkt
  der Prüfung stimmen. Deshalb steht in der Beta direkt am Claim: „Forever free, no ads. Open source soon: the
  source code will be published before the public release.“ / „Für immer kostenlos, ohne Werbung. Bald Open
  Source: Der Quellcode wird vor der öffentlichen Version veröffentlicht.“ Sobald das Repo öffentlich ist,
  beide `full_description.txt` auf deine Fassung zurückstellen.
  *„Kostenlos“ ist bei Google endgültig: eine kostenlose App kann man später nicht mehr kostenpflichtig machen.*
- **Ehrlichkeit zur fehlenden Kopplung:** Store-Text, Versionshinweise, Tester-Hinweis und Datenschutzerklärung
  sagen klar: Jeder im selben WLAN kann zuschauen, nur im eigenen WLAN nutzen, Kopplung per QR-Code kommt später.
- **Datensicherheit:** vorsichtig „Ton, Videos, Diagnose erhoben, nicht geteilt, flüchtig, **nicht** durchgehend
  verschlüsselt“ (Begründung in `app-inhalte.md` §7). *Grund: Daten verlassen das Baby-Gerät; der Ton-Notkanal
  und die Statusnachrichten laufen unverschlüsselt über TCP, also greift die E2E-Ausnahme nicht. Ab Phase 3 neu
  bewerten.*
- **Zielgruppe 18+**, Kategorie **Parenting**, **keine** Gesundheits-App (keine Atem-/Schlafüberwachung).
- **Deutsch mit „du“** in den Store-Texten – wie in der App.
- **Kontakt:** gordon.mohrin@gmail.com (öffentlich); in der Datenschutzerklärung nur Name + E-Mail.
- **App-Signatur:** wie bei der Notch-App – Google verwaltet den App-Signaturschlüssel, unser Schlüssel ist der
  Upload-Schlüssel. Wer vorher eine Debug-APK installiert hat, muss sie einmal deinstallieren.

---

## 1. Datenschutzerklärung online stellen ⏳ – **Blocker, zuerst erledigen**
Am 29. 11. liefert <https://mohrin.de/babyphone/privacy.html> noch **HTTP 404**. Die App verlinkt diese URL,
und die Console braucht sie im Feld „Datenschutzerklärung“ – mit totem Link lehnt die Prüfung ab. Also
**vor** App-Anlage und Release:
Aus dem Ordner `babyphone/`: `sh play/deploy-privacy.sh` (scp nach `index/babyphone/privacy.html`, danach
prüft `curl` den Status – **muss 200 sein**). Benutzer/Host liest das Skript aus `play/deploy-target.local`
(liegt schon da, steht in `.gitignore`, nie veröffentlichen). Falls der Ordner `index/babyphone/` noch fehlt,
steht der `mkdir`-Befehl im Skript. Danach die URL im Browser öffnen.

## 2. App in der Play Console anlegen
**Alle Apps → App erstellen** → Name „Babycam Local: Baby Monitor“ (✅ am 29.11. angelegt, zuerst als „Babyphone: Wi-Fi Baby Monitor“) · Standardsprache **Englisch (USA)** ·
**App** · **Kostenlos** · Erklärungen (Programmrichtlinien, US-Exportgesetze) bestätigen.

## 3. App-Inhalte ausfüllen
Alles unter **Richtlinien → App-Inhalte** – fertige Antworten in **`play/app-inhalte.md`**, in dieser Reihenfolge:
Datenschutz-URL · App-Zugriff · Werbung · Werbe-ID · Einstufung (IARC) · Zielgruppe 18+ · Datensicherheit ·
Gesundheits-Apps („keine“) · Regierung/Finanzen/Nachrichten · (nach dem AAB-Upload) **Vordergrunddienste mit
Video-Links**.

## 4. Store-Eintrag
**Wachstum → Store-Präsenz → Haupteintrag:** Texte aus `fastlane/metadata/android/en-US/`, Grafiken aus
`…/en-US/images/`. Dann **Übersetzungen verwalten → Deutsch (Deutschland)** und `…/de-DE/` eintragen.
**Store-Einstellungen:** Kategorie **Parenting**, Tags, Kontakt-E-Mail (siehe `app-inhalte.md`).
KI-Kennzeichnung (falls gefragt): wie bei Notch „Assets nicht kennzeichnen“, wenn die Grafiken echte
Screenshots bzw. per Skript gezeichnet sind.

## 5. Testen – Pflicht für persönliche Konten
Für persönliche Konten, die nach dem 13. 11. 2023 angelegt wurden, verlangt Google vor der Produktion einen
**geschlossenen Test mit mindestens 12 Testern, die 14 Tage am Stück dabei sind** (wer aus- und wieder
eintritt, fängt bei Tag 0 an; die Bedingung muss beim Antrag noch erfüllt sein).

1. **Interner Test** (optional, sofort): Testen → Interner Test → Release erstellen → AAB hochladen →
   dich selbst als Tester → über den Play Store auf **zwei** Handys installieren und kurz prüfen
   (Baby-Gerät + Eltern-Gerät, Bildschirm aus, Alarm bei WLAN aus).
2. **Vordergrunddienste erklären:** Nach dem ersten Upload fragt die Console die drei Typen ab
   (`app-inhalte.md` §8). Videos vorher als „Nicht gelistet“ auf YouTube hochladen.
3. **Geschlossener Test:** Testen → Geschlossener Test → Track anlegen → gleiches AAB → Versionshinweise aus
   `changelogs/7.txt` → Länder: alle → Tester als E-Mail-Liste oder Google Group (**mindestens 12**, besser
   14–15) → Feedback-Kanal: deine E-Mail; Tester-Text aus `app-inhalte.md` („Hinweis für Tester“).
   *Achtung für die Tester: Sie brauchen zwei Android-Handys – oder testen zu zweit/mit einem alten Handy.*
4. Nach 14 Tagen: **Dashboard → Zugriff auf die Produktion beantragen** (Fragebogen: über den Test, über die
   App, Produktionsreife). Vorher Repo veröffentlichen (Claim) und idealerweise Phase 3 (Kopplung) fertig.

## 6. Spätere Updates in der Beta
1. In `app/build.gradle.kts` `versionCode` +1 und `versionName` anpassen.
2. Neue Versionshinweise `fastlane/metadata/android/*/changelogs/<versionCode>.txt` (≤ 500 Zeichen).
3. AAB bauen und im Track „Geschlossener Test“ hochladen.
4. Bei neuen Berechtigungen oder Datenflüssen: `datenschutz.html` + Datensicherheit anpassen (z. B. Phase 3).

---

## Stand in der Console (29.11. abends, von Claude eingetragen)
- ✅ Datenschutz-URL, Anmeldedaten für Prüfer, Werbung Nein, Zielgruppe 18+, Behörden-App Nein, Werbe-ID Nein,
  Finanz-/Gesundheitsfunktionen keine
- ✅ Datensicherheit (Video optional, Ton + Diagnose Pflicht, alles flüchtig, nichts geteilt) gespeichert.
  Die Store-Vorschau zeigt deshalb „Keine Daten erhoben“
- ✅ Store-Eintrag EN (Standard) + DE: Texte, Icon, Feature-Grafik, je 7 Screenshots. KI-Kennzeichnung:
  „nicht kennzeichnen“ (Grafiken per HTML gerendert, Screenshots echt)
- ✅ Store-Einstellungen: Kategorie Parenting, Kontakt-E-Mail
- ✅ Geschlossener Test „Closed testing – Alpha“: 178 Länder, Release-**Entwurf** 7 (0.2.5) mit AAB und
  Versionshinweisen EN + DE. **Am 30.11. zur Prüfung gesendet** (16 Änderungen, „Changes in review“;
  Google: meist bis 7 Tage). Restwarnungen nur Deobfuscation-/Debug-Symbole
- ✅ Altersfreigabe (IARC, 30.11.): ESRB Everyone, PEGI 3, ClassInd L, IARC 3+ – aber **USK 16** wegen
  „erhöhte Kommunikationsrisiken“ (Nutzer interagieren, kein Blockieren/Melden, nicht nur Eingeladene).
  Mit Kopplung (Phase 3) neuen Fragebogen: „nur eingeladene“ = Ja → USK sollte sinken
- ✅ Tester-Gruppe babycam-local-testers angelegt (30.11.) und im Track als Testerliste + Feedback-URL eingetragen.
  Ablauf und Texte: `play/tester-akquise.md`
- ✅ Vordergrunddienst-Erklärung (30.11.): camera → Background camera streaming, microphone → Background audio
  input, mediaPlayback → Media playback; Videos (nicht gelistet): Baby https://youtu.be/yGl7tyOQXCc · Eltern https://youtu.be/PhIBld-g9uY

## Was noch bei dir liegt (⏳)
- [x] Datenschutzseite online (Status 200)
- [x] App in der Console anlegen, App-Inhalte und Store-Eintrag eintragen
- [x] Release-AAB hochladen (als Entwurf)
- [x] FGS-Videos (Baby, Eltern) als „Nicht gelistet“ auf YouTube hochladen, Links in die Erklärung
- [x] Release 7 (0.2.5) zur Prüfung gesendet (30.11.)
- [ ] Tester sammeln (≥ 12, besser 15), Google Group oder E-Mail-Liste, 14 Tage dabeibleiben lassen
- [ ] **Vor der Produktion:** Repo öffentlich machen (ein erster Commit), dann in beiden `full_description.txt`
      „Open source soon …“ durch „open source“ ersetzen
- [ ] Vor dem Veröffentlichen des Repos: `play/deploy-target.local` bleibt draußen (steht in `.gitignore`)
- [ ] Für die Produktion: Screenshots/Feature-Grafik auf echten Handys mit echtem Zimmer neu aufnehmen
      (jetzt Emulator: Name „Babyphone sdk_gphone64_x86_64“, Testbild, Screenshot 3 zeigt „Keine Antwort von …“)
- [ ] **Vor der Produktion:** Markenrecherche „Babycam“ (DPMA/EUIPO; Konkurrenz-App „BabyCam“ von ArjonaSoftware, Marke Reer)
- [ ] Nach Phase 3 (Kopplung + Verschlüsselung): Beta-Hinweise aus Store-Text und Datenschutzerklärung nehmen,
      Datensicherheit neu bewerten („verschlüsselt: Ja“, ggf. „keine Daten erhoben“)

## Offene Punkte / Hinweise an die Entwicklung
- Der Signalisierungs-Server des Baby-Geräts lauscht auf **allen** Netzwerk-Schnittstellen (`bind(InetSocketAddress(port))`),
  nicht nur im WLAN. Im Mobilfunknetz ist er meist hinter NAT nicht erreichbar, aber z. B. in einem
  Hotspot-/Firmen-/Hotelnetz schon. Die Texte sagen „nur im eigenen WLAN nutzen“; technisch sauberer wäre es,
  nur an WLAN-/Ethernet-Adressen zu binden (Phase 3).
- Nach dem ersten Release-Build das zusammengeführte Manifest prüfen: keine zusätzlichen Berechtigungen
  (z. B. `AD_ID`) aus Bibliotheken.
- Falls die Prüfung trotz allem „Sprach-/Tonaufnahmen erhoben“ ohne Löschweg bemängelt: Antwort in §7 erklärt,
  dass nichts beim Entwickler ankommt.

## Checkliste
- [x] 0 Name, Claim, Ehrlichkeit, Datensicherheit, Zielgruppe, Kategorie entschieden
- [x] 1 Datenschutzerklärung online (Status 200)
- [x] 2 App in der Console angelegt
- [x] 3 App-Inhalte ausgefüllt (inkl. Vordergrunddienste, 30.11.)
- [x] 4 Store-Eintrag EN + DE mit Grafiken
- [ ] 5 Interner Test ok · geschlossener Test ≥ 12 Tester × 14 Tage · Produktionszugang beantragt

## Quellen (geprüft am 29. 11. 2026)
- Datensicherheit (Definition „collect“/„share“, Ausnahmen E2E, flüchtige Verarbeitung, nutzerinitiierte
  Weitergabe, Datentypen): [Play Console Help – Provide information for Google Play's Data safety section](https://support.google.com/googleplay/android-developer/answer/10787469?hl=en)
- Metadaten (verboten: „Free“, „No Ads“, „#1“, „Best“ in Titel/Kurzbeschreibung/Grafiken; Titel ≤ 30 Zeichen):
  [Metadata policy](https://support.google.com/googleplay/android-developer/answer/9898842?hl=en) ·
  [Store listing best practices](https://support.google.com/googleplay/android-developer/answer/13393723?hl=en)
- Zielgruppe / Familien / „Zugriff für Minderjährige einschränken“: [Target audience and app content](https://support.google.com/googleplay/android-developer/answer/9867159?hl=en)
- Vordergrunddienste (Felder: Beschreibung, Auswirkung, Video, Anwendungsfall; camera/microphone/mediaPlayback):
  [Foreground service requirements](https://support.google.com/googleplay/android-developer/answer/13392821?hl=en)
- Testpflicht (12 Tester, 14 Tage am Stück, Konten nach 13. 11. 2023): [App testing requirements for new personal developer accounts](https://support.google.com/googleplay/android-developer/answer/14151465?hl=en)
- Gesundheits-Kategorien: [Health app categories](https://support.google.com/googleplay/android-developer/answer/13996367?hl=en)
- Kinderschutz-Standards (nur Social/Dating/Zufalls-Chat): [Child Safety Standards policy](https://support.google.com/googleplay/android-developer/answer/14747720?hl=en)
- Ziel-API (neue Apps ab 31. 8. 2026: API 36 – die App hat targetSdk 36 ✅): [Target API level requirements](https://support.google.com/googleplay/android-developer/answer/11926878?hl=en)
