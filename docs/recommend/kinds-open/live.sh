#!/bin/sh
# Run the app's taste suggestions on real Kakao data (sim/TasteLive.kt, no Gemini) once per kind table,
# then print the results side by side. Needs KAKAO_REST_KEY in local.properties; about 20 s a table.
#
#   sh docs/recommend/kinds-open/live.sh <out dir>     (the same out dir as embed.py and compare.py)
#
# The app's own table runs as "gemini"; <out>/none, <out>/rank/* and <out>/anchor/* go in with -PtasteKindsDir.
set -e
OUT=$(cd "$1" && pwd)
ROOT=$(cd "$(dirname "$0")/../../.." && pwd)
HERE=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$OUT/live"
cd "$ROOT"

run() { # label [table dir]
  if [ -n "$2" ]; then
    ./gradlew -q :app:testDebugUnitTest -PtasteLive -PtasteLiveOffline "-PtasteKindsDir=$2" > /dev/null
  else
    ./gradlew -q :app:testDebugUnitTest -PtasteLive -PtasteLiveOffline > /dev/null
  fi
  python3 -I -c "import sys, xml.etree.ElementTree as E; print(E.parse(sys.argv[1]).getroot().find('system-out').text or '')" \
    app/build/test-results/testDebugUnitTest/TEST-com.capstone.snapspot.sim.TasteLive.xml > "$OUT/live/$1.md"
  echo "done: $1" >&2
}

run gemini
run none "$OUT/none"
for d in "$OUT"/rank/* "$OUT"/anchor/*; do
  [ -d "$d" ] || continue
  run "$(basename "$(dirname "$d")")-$(basename "$d")" "$d"
done
python3 -I "$HERE/summary.py" "$OUT/live"
