#!/bin/zsh
# Read-only survey of the head unit over ADB (HANDOFF.md section 7.2). Nothing is written to the unit.
# Usage: ./survey.sh            (after `adb connect <ip>:5555` and accepting "Allow debugging?")
set -u
ADB="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"
OUT="$(dirname "$0")/results/survey-$(date +%Y%m%d-%H%M%S)"
mkdir -p "$OUT"
"$ADB" get-state >/dev/null 2>&1 || { echo "No device. Run: adb connect <ip>:5555, then accept on the head unit."; exit 1; }

run() {  # run <file> <command...>: save one shell command's output
  local f="$1"; shift
  echo "== $f"
  "$ADB" shell "$@" > "$OUT/$f.txt" 2>&1
  head -15 "$OUT/$f.txt"
}

run build      'getprop ro.build.version.release; getprop ro.build.type; getprop ro.product.model; getprop ro.build.fingerprint; uname -a'
run id         'id; echo ---; su -c id 2>&1; echo ---; which su'
run nodes      'ls -lZ /dev/zj_bt_serial /dev/ttyS* 2>&1'
run processes  'ps -A -o USER,PID,PPID,NAME,ARGS 2>/dev/null || ps -A'
run services   'service list'
run packages   'pm list packages -f'
run initrc     'grep -rIl -iE "zj_bt|gocsdk|3152|carplay|iap" /system/etc/init /vendor/etc/init /odm/etc/init /*.rc 2>/dev/null'
run getprop    'getprop'
run bins       'ls -l /system/bin /system/xbin /vendor/bin 2>/dev/null | grep -iE "goc|zj|bt|blue|carplay|iap|tw"'
run netstat    'netstat -tlnpu 2>/dev/null || cat /proc/net/tcp /proc/net/tcp6 /proc/net/unix'
run selinux    'getenforce; echo ---; ls -Z /dev | grep -iE "zj|ttyS3"'

echo
echo "== Highlights"
grep -iE "goc|zj|carplay|iap|bt" "$OUT/processes.txt" "$OUT/services.txt" "$OUT/packages.txt" | head -60
echo
echo "Saved to $OUT"
