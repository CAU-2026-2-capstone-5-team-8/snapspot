#!/usr/bin/env bash
# Puts the demo start state on a connected phone (debug build of the app):
#   app data  -> 4 saved places + 1 expired gifticon (store/, shots/)
#   gallery   -> Pictures/SnapSpotDemo, newest first: starbucks, twosome, parisbaguette, dailycoffee
# Existing app data is replaced, so back it up first if it matters.
# Usage: docs/demo/load-demo.sh [adb serial]
set -euo pipefail
cd "$(dirname "$0")"
export MSYS_NO_PATHCONV=1
ADB=${ADB:-adb}
S=(); [ $# -ge 1 ] && S=(-s "$1")
P=com.capstone.snapspot
G=/sdcard/Pictures/SnapSpotDemo
TMP=/data/local/tmp/snapspot-demo

a() { "$ADB" "${S[@]}" "$@"; }

a shell am force-stop $P
a shell mkdir -p $TMP
for f in store/*.json shots/*.jpg; do a push -q "$f" "$TMP/$(basename "$f")"; done
a shell run-as $P mkdir -p files/store files/shots
for f in store/*.json; do a shell run-as $P cp "$TMP/$(basename "$f")" "files/store/$(basename "$f")"; done
for f in shots/*.jpg; do a shell run-as $P cp "$TMP/$(basename "$f")" "files/shots/$(basename "$f")"; done
a shell rm -r $TMP

# Gallery order = file time; the oldest is pushed first so the picker shows starbucks on top.
a shell mkdir -p $G
i=0
for f in place-dailycoffee.png gifticon-parisbaguette.jpg gifticon-twosome.png gifticon-starbucks.png; do
  a push -q "gallery/$f" "$G/$f"
  a shell touch -t "$(date +%Y%m%d)090$i.00" "$G/$f"
  a shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d "file://$G/$f" > /dev/null
  i=$((i + 1))
done
echo "done: open SnapSpot, home should read '흑석동에 저장한 4곳'"
