#!/bin/sh
# Renders the Play feature graphics (1024x500, 24-bit PNG without alpha) from feature.html with headless Chrome.
# Needs Chrome and Python with Pillow. Run from anywhere: sh play/grafik/render.sh
set -e
cd "$(dirname "$0")"
CHROME=${CHROME:-"/c/Program Files/Google/Chrome/Application/chrome.exe"}
HERE=$(cygpath -m "$PWD")
for l in en de; do
  case $l in en) d=en-US;; de) d=de-DE;; esac
  out="../../fastlane/metadata/android/$d/images/featureGraphic.png"
  "$CHROME" --headless=new --disable-gpu --hide-scrollbars --allow-file-access-from-files --force-device-scale-factor=1 \
    --window-size=1024,500 --screenshot="$(cygpath -w "$PWD")\feature_$l.raw.png" "file:///$HERE/feature.html?lang=$l" 2>/dev/null
  python -c "import sys;from PIL import Image;Image.open(sys.argv[1]).convert('RGB').save(sys.argv[2])" "feature_$l.raw.png" "$out"
  rm -f "feature_$l.raw.png"
  echo "$out"
done
