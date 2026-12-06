#!/usr/bin/env bash
# Takes all documentation screenshots automatically and renders them.
#
#   tools/screenshots/run.sh                              all shots
#   tools/screenshots/run.sh 01-catalog-table 12-hover    only these
#
# Steps: build + publish the plugins locally, copy samples/demo to build/screenshots/kmp-resources-demo (the shots
# change the project, the original stays untouched), build the "KMP Screenshot Helper" app and get the macOS
# screen recording permission for it (System Settings opens; the permission is removed again at the end), start a
# sandboxed Android Studio with the screenshot driver (tools/screenshots/driver), then copy the images to
# screenshots/raw and render screenshots/out + docs/assets/screenshots with render.py.
#
# During the run (a few minutes) the IDE window must stay in front: do not use mouse or keyboard.
# Env: SKIP_PERMISSION=1  debug run without the helper: the driver paints the windows itself (no native title bars);
#                         images stay in build/screenshots/capture, screenshots/raw and the renderings are untouched.
#      SCREENSHOT_IDE     IDE app to use (default: Android Studio).
#      KEEP_OPEN=1        the IDE stays open after the shots, for debugging.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
WORK="$ROOT/build/screenshots"
# Not below build/: the plugin's usage index skips every path containing "/build/".
DEMO="$ROOT/.intellijPlatform/screenshots/kmp-resources-demo"
CAPTURE="$WORK/capture"
HELPER_DIR="$WORK/helper"
HELPER_APP="$WORK/KMP Screenshot Helper.app"
HELPER_ID="dev.robdoes.kmpresources.screenshot-helper"
RAW="$ROOT/screenshots/raw"
IDE="${SCREENSHOT_IDE:-}"
if [[ -z "$IDE" ]]; then
  for candidate in "/Applications/Android Studio.app" "/Volumes/MacSSD/dev-environment/Android Studio.app"; do
    [[ -d "$candidate" ]] && IDE="$candidate" && break
  done
fi
[[ -d "$IDE" ]] || { echo "Android Studio not found; set SCREENSHOT_IDE=/path/to/IDE.app" >&2; exit 1; }
ONLY="$(IFS=,; echo "$*")"
mkdir -p "$WORK" "$RAW"

# --- Screen recording via the helper app ----------------------------------------------------------------------
helper() { # helper <mode>: runs the app via `open` (so macOS attributes the permission to it) and waits for it
  rm -f "$HELPER_DIR/status"
  open -n "$HELPER_APP" --args "$1" "$HELPER_DIR" 2>/dev/null
  for _ in $(seq 1 50); do [[ -s "$HELPER_DIR/status" ]] && break; sleep 0.1; done
  cat "$HELPER_DIR/status" 2>/dev/null || echo "unknown"
}

stop_helper() {
  [[ -d "$HELPER_DIR" ]] && touch "$HELPER_DIR/stop"
  if [[ -n "${HELPER_USED:-}" ]]; then
    sleep 1
    if tccutil reset ScreenCapture "$HELPER_ID" >/dev/null 2>&1; then
      echo "Screen recording permission of KMP Screenshot Helper removed again."
    else
      echo "Could not remove the permission; switch off 'KMP Screenshot Helper' in System Settings > Privacy & Security > Screen Recording." >&2
    fi
  fi
}
trap stop_helper EXIT

if [[ -n "${SKIP_PERMISSION:-}" ]]; then
  echo "SKIP_PERMISSION set - debug run, the driver paints the windows itself."
  HELPER_ARG=""
else
  echo "==> Building KMP Screenshot Helper"
  rm -rf "$HELPER_APP" "$HELPER_DIR"
  mkdir -p "$HELPER_APP/Contents/MacOS" "$HELPER_DIR"
  swiftc -O "$ROOT/tools/screenshots/ScreenshotHelper.swift" -o "$HELPER_APP/Contents/MacOS/ScreenshotHelper" 2>/dev/null
  cat > "$HELPER_APP/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>CFBundleIdentifier</key><string>$HELPER_ID</string>
  <key>CFBundleName</key><string>KMP Screenshot Helper</string>
  <key>CFBundleExecutable</key><string>ScreenshotHelper</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleVersion</key><string>1</string>
  <key>LSUIElement</key><true/>
</dict></plist>
PLIST
  codesign --force --sign - "$HELPER_APP" 2>/dev/null
  HELPER_USED=1

  if [[ "$(helper request)" != "granted" ]]; then
    echo
    echo "==> Please allow screen recording for 'KMP Screenshot Helper' (removed again after the run):"
    echo "    System Settings > Privacy & Security > Screen & System Audio Recording > switch 'KMP Screenshot Helper' ON."
    echo "    If macOS offers 'Quit & Reopen', either button is fine."
    open "x-apple.systempreferences:com.apple.preference.security?Privacy_ScreenCapture"
    granted=""
    for _ in $(seq 1 200); do
      sleep 3
      [[ "$(helper check)" == "granted" ]] && granted=1 && break
    done
    [[ -n "$granted" ]] || { echo "No permission after 10 minutes - aborting." >&2; exit 1; }
  fi
  echo "Screen recording allowed for KMP Screenshot Helper."
  rm -f "$HELPER_DIR/stop"
  open -n "$HELPER_APP" --args serve "$HELPER_DIR"
  for _ in $(seq 1 50); do [[ "$(cat "$HELPER_DIR/status" 2>/dev/null)" == "serving" ]] && break; sleep 0.2; done
  HELPER_ARG="-Pscreenshots.helper=$HELPER_DIR"
fi

# --- Build and demo copy ---------------------------------------------------------------------------------------
echo "==> Building and publishing the plugins locally"
"$ROOT/gradlew" -p "$ROOT" publishToMavenLocal -q

echo "==> Copying the demo project"
rm -rf "$DEMO"
mkdir -p "$(dirname "$DEMO")"
rsync -a --exclude build --exclude .gradle --exclude .kotlin --exclude .idea/workspace.xml "$ROOT/samples/demo/" "$DEMO/"
( cd "$DEMO" && git init -q -b main && git add -A && git -c user.name=demo -c user.email=demo@example.invalid commit -qm "demo" )
echo "==> Generating the Res accessors of the demo (otherwise every Res.* reference is red in the IDE)"
"$DEMO/gradlew" -p "$DEMO" -q kmpResourcesSync prepareKotlinIdeaImport generateComposeResClass \
  generateResourceAccessorsForCommonMain generateExpectResourceCollectorsForCommonMain generateActualResourceCollectorsForJvmMain

# --- Shots -----------------------------------------------------------------------------------------------------
# A sandbox IDE left over from an interrupted run would lock the sandbox.
pkill -f "intellijPlatform/sandbox/screenshot-driver" 2>/dev/null && sleep 3 || true
rm -rf "$CAPTURE"
mkdir -p "$CAPTURE"
echo "==> Taking the shots in ${IDE##*/} - hands off mouse and keyboard until the IDE has closed"
# Without the configuration cache: the run task's argument providers cannot be stored, and a cache failure would
# end the Gradle call while the IDE keeps running.
"$ROOT/gradlew" -p "$ROOT" :screenshot-driver:screenshots -q --no-configuration-cache \
  -Pscreenshots.ide="$IDE" -Pscreenshots.project="$DEMO" -Pscreenshots.out="$CAPTURE" -Pscreenshots.only="$ONLY" \
  ${HELPER_ARG} ${KEEP_OPEN:+-Pscreenshots.keepOpen=1} || true

echo
cat "$CAPTURE/result.txt" 2>/dev/null || echo "No result.txt - see $CAPTURE/driver.log and the IDE log"
if [[ -n "${SKIP_PERMISSION:-}" ]]; then
  echo "Debug run: images stay in $CAPTURE (screenshots/raw and the renderings are not touched)."
  exit 0
fi
cp "$CAPTURE"/*.png "$RAW"/ 2>/dev/null || true

echo "==> Rendering (screenshots/out and docs/assets/screenshots)"
python3 "$ROOT/tools/screenshots/render.py" "$@"
