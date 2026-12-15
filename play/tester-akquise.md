# Babycam Local – Tester für den geschlossenen Test (Entwurf 30.11.2026)

Gleiches Vorgehen wie bei Notch und BeforeAfter (`../../beta-akquise/AUFTRAG.md`): eigene Google-Gruppe, jeder
darf beitreten. Die Gruppe ist im geschlossenen Test als Testerliste eingetragen. Tester finden über
Test-for-Test auf Reddit und in den Tester-Gruppen. Ziel: mindestens 12 Tester, besser 15–16 als Reserve,
14 Tage am Stück.

## Links
- Gruppe: https://groups.google.com/g/babycam-local-testers
  (Mitglieder sehen die Liste, posten dürfen nur Mitglieder, mitlesen darf jeder)
- Opt-in: https://play.google.com/apps/testing/de.mohrin.babyphone
- Play Store: https://play.google.com/store/apps/details?id=de.mohrin.babyphone

## Reihenfolge
1. ✅ Gruppe anlegen (Captcha musste Gordon lösen)
2. ✅ (30.11.) Gruppe im Track „Closed testing – Alpha“ als Testerliste eintragen, Feedback-Kanal = Gruppe
3. ✅ (30.11.) Release 7 (0.2.5) zur Prüfung gesendet. Bis zur Freigabe ist der Opt-in-Link tot
   („App not available“), deshalb **erst nach der Freigabe** um Tester werben
3a. ✅ (30.11.) Release 7 freigegeben (Publishing overview: „Last published on 30 November 2026“), Opt-in-Link geht
4. ✅ (30.11.) Reddit-Post live: https://old.reddit.com/r/AndroidAppTesters/comments/1y97dtl/ (Flair „12 Testers
   Needed“). Offen: Antworten unter dem Post beantworten + in Tauschgruppen werben. Abwechsel-Regel: Babycam zuerst an neue Partner
5. Tester-Stand täglich: Gruppenmitglieder + Play Console „testers opted in“

## Besonderheit dieser App
Zum Testen braucht man **zwei Android-Handys im selben WLAN** (Baby-Gerät + Eltern-Gerät). Viele Tauschpartner
haben nur eins. Für den 14-Tage-Zähler reicht es, wenn sie die App installiert lassen und einmal öffnen; das
sagen wir offen: „one phone is enough to count, two phones to really try it“.

## Reddit (r/AndroidAppTesters) – Fassung 30.11., von Gordon freigegeben (30.11.), posten per `run.py --ja` sobald Google den Release freigibt
Titel:
```
[Test for Test] video baby monitor from two old phones – wi-fi only, no account, no ads. I test yours back
```
Text:
```
looking for testers for my 14-day closed test.

it turns two android phones into a video baby monitor: one phone sits by the crib, the other one is with
you. picture and sound go straight over your own wi-fi – no account, no cloud, no ads. if the
connection drops you get a loud alarm instead of a silent screen.

1. join the group: https://groups.google.com/g/babycam-local-testers
2. install: https://play.google.com/store/apps/details?id=de.mohrin.babyphone

one phone is enough to count as a tester. if you have a second (old) phone on the same wi-fi, you can
try the whole thing – feedback on that is gold.

please keep it installed for the 14 days. drop your group + play store link below and i'll test yours
back on my pixel 7 / android 16.
```

Kurzbaustein für Antworten (Stil wie bisher: klein, ohne App-Namen, ohne Klarnamen):
```
would you test mine back?
group: https://groups.google.com/g/babycam-local-testers
play store: https://play.google.com/store/apps/details?id=de.mohrin.babyphone
```

## Technik Reddit
- Gordons Chrome-Brücke `../../deepseek-browser/` (Playwright-Erweiterung, Konto cOlz23, old.reddit):
  `snap.py` liest (getestet 30.11.: geht), `post_comments.py` kommentiert, `reply_comments.py` antwortet.
  Ein **neuer eigener Post** (Submit) geht mit diesen Skripten nicht → `run.py --ja "…"` (DeepSeek, kostet ein
  paar Cent) oder Gordon postet selbst. `--ja` nur nach Gordons Freigabe des konkreten Posts.
- Keine DMs, 10 s ± 1 s Abstand zwischen Kommentaren, reCAPTCHA nie lösen.
