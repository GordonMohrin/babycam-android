#!/bin/sh
# Laedt play/datenschutz.html nach https://mohrin.de/babyphone/privacy.html (Link in der App: ui/PrivacyLink.kt).
# Aus dem Ordner babyphone/ starten:  sh play/deploy-privacy.sh
#
# Zugangsdaten stehen NICHT hier, sondern in play/deploy-target.local (per .gitignore ausgeschlossen),
# eine Zeile:  STRATO_SSH=benutzer@host   (optional zweite Zeile: STRATO_KEY=~/.ssh/schluessel)
# Alternativ als Umgebungsvariablen STRATO_SSH / STRATO_KEY setzen.
# Webroot von mohrin.de ist index/. Beim ersten Mal fehlt index/babyphone/ evtl. noch - dann vorher einmal:
#   ssh -i "$STRATO_KEY" "$STRATO_SSH" "mkdir -p index/babyphone"
set -e
[ -f play/deploy-target.local ] && . ./play/deploy-target.local
: "${STRATO_SSH:?STRATO_SSH fehlt (play/deploy-target.local oder Umgebungsvariable)}"
STRATO_KEY="${STRATO_KEY:-$HOME/.ssh/strato_todo}"
scp -i "$STRATO_KEY" play/datenschutz.html "$STRATO_SSH:index/babyphone/privacy.html"
curl -sS -o /dev/null -w "Status: %{http_code} (muss 200 sein)\n" https://mohrin.de/babyphone/privacy.html
