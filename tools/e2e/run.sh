#!/usr/bin/env bash
# End-to-end test of the IDE plugin in the real Android Studio (with its Compose and Android plugins).
#
#   tools/e2e/run.sh                                   all scenarios
#   tools/e2e/run.sh rename-in-code undo-rename-in-code  only these (some build on earlier ones)
#
# Builds and publishes the plugins locally, copies samples/demo (the scenarios change the project, the original stays
# untouched), starts a sandboxed Android Studio with the driver plugin (tools/screenshots/driver, mode "e2e") and
# runs the scenarios of Scenarios.kt. Each one drives the UI like a user and checks catalog, generated XML and code
# on disk. No screen recording permission is needed. Keep hands off mouse and keyboard while the IDE is open.
#
# Result: build/e2e/result.txt ("OK" or one line per failed scenario), details in build/e2e/driver.log.
# Env: SCREENSHOT_IDE  IDE app to use (default: Android Studio).
#      KEEP_OPEN=1     the IDE stays open afterwards, for debugging.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
OUT="$ROOT/build/e2e"
# Not below build/: the plugin's usage index skips every path containing "/build/".
DEMO="$ROOT/.intellijPlatform/e2e/kmp-resources-demo"
IDE="${SCREENSHOT_IDE:-}"
if [[ -z "$IDE" ]]; then
  for candidate in "/Applications/Android Studio.app" "/Volumes/MacSSD/dev-environment/Android Studio.app"; do
    [[ -d "$candidate" ]] && IDE="$candidate" && break
  done
fi
[[ -d "$IDE" ]] || { echo "Android Studio not found; set SCREENSHOT_IDE=/path/to/IDE.app" >&2; exit 1; }
ONLY="$(IFS=,; echo "$*")"

echo "==> Building and publishing the plugins locally"
"$ROOT/gradlew" -p "$ROOT" publishToMavenLocal -q

echo "==> Copying the demo project"
rm -rf "$DEMO"
mkdir -p "$(dirname "$DEMO")"
rsync -a --exclude build --exclude .gradle --exclude .kotlin --exclude .idea/workspace.xml "$ROOT/samples/demo/" "$DEMO/"
( cd "$DEMO" && git init -q -b main && git add -A && git -c user.name=demo -c user.email=demo@example.invalid commit -qm "demo" )
echo "==> Generating the Res accessors of the demo"
"$DEMO/gradlew" -p "$DEMO" -q kmpResourcesSync prepareKotlinIdeaImport generateComposeResClass \
  generateResourceAccessorsForCommonMain generateExpectResourceCollectorsForCommonMain generateActualResourceCollectorsForJvmMain

# A sandbox IDE left over from an interrupted run would lock the sandbox.
pkill -f "intellijPlatform/sandbox/screenshot-driver" 2>/dev/null && sleep 3 || true
rm -rf "$OUT"
mkdir -p "$OUT"
echo "==> Running the scenarios in ${IDE##*/} - hands off mouse and keyboard until the IDE has closed"
"$ROOT/gradlew" -p "$ROOT" :screenshot-driver:screenshots -q --no-configuration-cache \
  -Pscreenshots.ide="$IDE" -Pscreenshots.project="$DEMO" -Pscreenshots.out="$OUT" -Pscreenshots.only="$ONLY" \
  -Pscreenshots.mode=e2e ${KEEP_OPEN:+-Pscreenshots.keepOpen=1} || true

echo
grep -E "^[0-9:]+ (PASSED|FAILED) " "$OUT/driver.log" 2>/dev/null | sed -E 's/^[0-9:]+ //; s/(FAILED [^:]+):.*/\1/' || true
echo
if [[ "$(cat "$OUT/result.txt" 2>/dev/null)" == "OK" ]]; then
  echo "All scenarios passed."
else
  echo "Failures (details in $OUT/driver.log):"
  cat "$OUT/result.txt" 2>/dev/null || echo "No result.txt - see $OUT/driver.log and the IDE log"
  exit 1
fi
