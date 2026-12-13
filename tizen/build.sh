#!/bin/sh
# Packages the Samsung app (and optionally installs it on a TV) with the Tizen CLI.
#
#   ./build.sh <certificate-profile>                 # build FantasyScoreboard.wgt
#   ./build.sh <certificate-profile> <tv-ip>         # build and install on that TV
#
# Needs Tizen Studio (with the TV extensions and Samsung Certificate Extension) and its
# CLI on your PATH, e.g.:  export PATH="$HOME/tizen-studio/tools/ide/bin:$HOME/tizen-studio/tools:$PATH"
set -e
PROFILE="$1"
TV="$2"
if [ -z "$PROFILE" ]; then
  echo "Usage: ./build.sh <certificate-profile> [tv-ip]"; exit 1
fi
HERE="$(cd "$(dirname "$0")" && pwd)"
if [ ! -f "$HERE/js/secrets.js" ]; then
  echo "Note: js/secrets.js is missing, so the app will run in Demo mode."
fi

# Only the app's own files go into the package (not the server, docs or this script).
OUT="$HERE/build"
rm -rf "$OUT"
mkdir -p "$OUT/app"
cp -R "$HERE/config.xml" "$HERE/index.html" "$HERE/icon.png" "$HERE/css" "$HERE/js" "$HERE/fonts" "$HERE/sounds" "$OUT/app/"
rm -f "$OUT/app/js/secrets.example.js"

tizen package -t wgt -s "$PROFILE" -- "$OUT/app"
WGT="$(ls "$OUT/app/"*.wgt | head -n 1)"
mv "$WGT" "$OUT/FantasyScoreboard.wgt"
echo "Built $OUT/FantasyScoreboard.wgt"

if [ -n "$TV" ]; then
  sdb connect "$TV"
  tizen install -n FantasyScoreboard.wgt -s "$TV:26101" -- "$OUT"
  echo "Installed on $TV. Open it from Apps on the TV."
fi
