#!/usr/bin/env bash
set -euo pipefail

PKG="io.redpotify.app"
PREV_APK="${1:-previous-release-universal.apk}"
NEW_APK="${2:-app/build/outputs/apk/release/app-universal-release.apk}"

adb root
adb wait-for-device
sleep 2

echo "=== 1. Install previous signed release ($PREV_APK) ==="
adb install "$PREV_APK"
V1=$(adb shell dumpsys package "$PKG" | awk '/versionCode=/ {print $1; exit}' | tr -d '\r')
INSTALL_T1=$(adb shell dumpsys package "$PKG" | awk '/firstInstallTime=/ {print $0; exit}' | tr -d '\r')
echo "Installed previous version: $V1 ($INSTALL_T1)"

echo "=== 2. Launch previous release & persist sentinel in private app data ==="
adb shell am start -n "$PKG/.MainActivity"
sleep 5
PID1=$(adb shell pidof "$PKG" | tr -d '\r')
echo "Previous app running with PID=$PID1"
if [ -z "$PID1" ]; then
  echo "ERROR: Previous release did not launch!"
  adb logcat -d -t 80
  exit 1
fi
adb shell "mkdir -p /data/data/$PKG/files /data/data/$PKG/no_backup && echo 'redpotify-upgrade-sentinel-ok' > /data/data/$PKG/files/upgrade_sentinel.txt && echo 'redpotify-session-dir-ok' > /data/data/$PKG/no_backup/session_upgrade_sentinel.txt && ls -la /data/data/$PKG/files/ /data/data/$PKG/no_backup/"

echo "=== 3. Upgrade IN-PLACE with new signed release ($NEW_APK) — NO uninstall ==="
adb install -r "$NEW_APK"
V2=$(adb shell dumpsys package "$PKG" | awk '/versionCode=/ {print $1; exit}' | tr -d '\r')
INSTALL_T2=$(adb shell dumpsys package "$PKG" | awk '/firstInstallTime=/ {print $0; exit}' | tr -d '\r')
echo "Upgraded version: $V2 ($INSTALL_T2)"

if [ "$V1" = "$V2" ]; then
  echo "ERROR: versionCode did not increase ($V1 -> $V2)!"
  exit 1
fi
if [ "$INSTALL_T1" != "$INSTALL_T2" ]; then
  echo "ERROR: firstInstallTime changed ($INSTALL_T1 -> $INSTALL_T2) — not an in-place upgrade!"
  exit 1
fi

echo "=== 4. Confirm persisted app data & no_backup session storage survived in-place upgrade ==="
SENTINEL=$(adb shell cat "/data/data/$PKG/files/upgrade_sentinel.txt" | tr -d '\r\n')
SESSION_SENTINEL=$(adb shell cat "/data/data/$PKG/no_backup/session_upgrade_sentinel.txt" | tr -d '\r\n')
echo "Sentinel after upgrade: $SENTINEL | Session dir sentinel: $SESSION_SENTINEL"
if [ "$SENTINEL" != "redpotify-upgrade-sentinel-ok" ] || [ "$SESSION_SENTINEL" != "redpotify-session-dir-ok" ]; then
  echo "ERROR: App data or no_backup session storage did NOT survive upgrade!"
  exit 1
fi

echo "=== 5. Launch upgraded release and verify healthy process (no crash) ==="
adb shell am force-stop "$PKG"
adb shell am start -n "$PKG/.MainActivity"
sleep 6
PID2=$(adb shell pidof "$PKG" | tr -d '\r')
echo "Upgraded app running cleanly with PID=$PID2"
if [ -z "$PID2" ]; then
  echo "ERROR: Upgraded release failed to stay alive!"
  adb logcat -d -t 80
  exit 1
fi

echo "IN_PLACE_UPGRADE_VERIFIED_OK ($V1 -> $V2, data survived intact)"
