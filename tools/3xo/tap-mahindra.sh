#!/bin/zsh
# The key experiment (HANDOFF.md section 7.3): record every log on the head unit while you tap
# "Mahindra" on the iPhone (Settings > General > CarPlay > Other Cars). Read-only.
# Usage: ./tap-mahindra.sh [seconds]   (default 60)
set -u
ADB="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"
SECS="${1:-60}"
OUT="$(dirname "$0")/results/tap-mahindra-$(date +%Y%m%d-%H%M%S)"
mkdir -p "$OUT"
"$ADB" get-state >/dev/null 2>&1 || { echo "No device connected."; exit 1; }

"$ADB" logcat -c 2>/dev/null; "$ADB" logcat -b all -c 2>/dev/null
"$ADB" shell dmesg -c >/dev/null 2>&1
"$ADB" logcat -b all -v threadtime > "$OUT/logcat.txt" 2>&1 &
LC=$!
echo "Recording for $SECS s. NOW: on the iPhone, Settings > General > CarPlay, tap \"Mahindra\"."
for i in $(seq "$SECS" -1 1); do printf "\r%3d s left " "$i"; sleep 1; done; echo
kill $LC 2>/dev/null; wait $LC 2>/dev/null
"$ADB" shell dmesg > "$OUT/dmesg.txt" 2>&1

echo "Lines: $(wc -l < "$OUT/logcat.txt") logcat, $(wc -l < "$OUT/dmesg.txt") kernel"
echo "== Bluetooth / CarPlay / module lines"
grep -iE "goc|zj_bt|ttyS3|carplay|iap|mfi|com\.tw\.bt|OPENHU|bluetooth|rfcomm|spp" "$OUT/logcat.txt" | head -80
echo "Saved to $OUT"
