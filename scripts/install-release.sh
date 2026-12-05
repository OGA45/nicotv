#!/usr/bin/env bash
# Build the release APK and install it over the existing (debug-signed) app on the TV. Never uninstalls.
set -euo pipefail

# Usage: scripts/install-release.sh [TV_HOST:PORT]
#   The TV address comes from the argument, the NICOTV_TV env var, or scripts/local.env (git-ignored).
#   JDK 17 and the Android SDK (JAVA_HOME / ANDROID_HOME, adb on PATH) must be set up beforehand;
#   scripts/local.env is a good place to do that too (see scripts/local.env.example).

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
[[ -f "$ROOT/scripts/local.env" ]] && source "$ROOT/scripts/local.env"

PKG=com.example.nicotv
TV="${1:-${NICOTV_TV:-}}"
if [[ -z "$TV" ]]; then
  echo "ERROR: TV address not set. Pass it as an argument (e.g. 192.168.0.10:5555)," >&2
  echo "       set NICOTV_TV, or create scripts/local.env from scripts/local.env.example." >&2
  exit 1
fi
command -v adb >/dev/null || { echo "ERROR: adb not found on PATH (set up the Android SDK first)." >&2; exit 1; }
APK="$ROOT/app/build/outputs/apk/release/app-release.apk"

cd "$ROOT"
./gradlew assembleRelease

[[ -f "$APK" ]] || { echo "ERROR: APK not found: $APK" >&2; exit 1; }

adb connect "$TV"
ADB=(adb -s "$TV")
"${ADB[@]}" get-state >/dev/null

# Refuse to touch the TV while NicoTV is playing.
UID_APP=$("${ADB[@]}" shell dumpsys package "$PKG" 2>/dev/null | tr -d '\r' | sed -n 's/.*userId=\([0-9]*\).*/\1/p' | head -1 || true)
if [[ -n "$UID_APP" ]]; then
  if "${ADB[@]}" shell dumpsys audio 2>/dev/null | tr -d '\r' | grep -E "u/pid:${UID_APP}/|uid:${UID_APP}|${PKG}" | grep -qiE "state:started|started"; then
    echo "NicoTV appears to be playing media (audio track started). Aborting; stop playback and re-run." >&2
    exit 2
  fi
fi

"${ADB[@]}" install -r "$APK"

"${ADB[@]}" shell am start -W -n "$PKG/.MainActivity" | tr -d '\r' | grep -E "TotalTime|Status" || true
sleep 8   # let ProfileInstaller write the baseline profile

"${ADB[@]}" shell input keyevent KEYCODE_HOME
"${ADB[@]}" shell cmd package compile -m speed-profile -f "$PKG"

echo
echo "Done: installed $(du -h "$APK" | cut -f1) release APK over existing app (data preserved)."
echo "Measure cold start:  adb shell am force-stop $PKG; adb shell am start -W -n $PKG/.MainActivity"
