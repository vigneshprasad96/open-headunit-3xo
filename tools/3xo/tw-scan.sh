#!/bin/zsh
# tw-scan: search TopWay apps pulled by `hu twapks` for the headlight / backlight signal.
# Disassembles each APK/jar with the SDK's dexdump (read only), then lists the strings and the code
# around them that mention light, brightness, night or dimming, and every TWUtil open/write.
#   ./tw-scan.sh [dir]        default results/tw-apks; output in <dir>/scan/
set -u
DIR="${1:-${0:A:h}/results/tw-apks}"; OUT="$DIR/scan"; mkdir -p "$OUT"
DEXDUMP=$(ls -d ~/Library/Android/sdk/build-tools/*/dexdump | tail -1)
WORDS='ill[^a-z]|illum|backlight|back_light|bright|dimm|night|headl|lamp|light_|_light|car_mode|ILL'
for f in "$DIR"/*.apk(N) "$DIR"/*.jar(N); do
  name=${f:t:r}; tmp=$(mktemp -d); unzip -q -o "$f" 'classes*.dex' -d "$tmp" 2>/dev/null
  [ -n "$(ls "$tmp"/*.dex 2>/dev/null)" ] || { rm -rf "$tmp"; continue; }
  for d in "$tmp"/*.dex; do "$DEXDUMP" -d "$d" 2>/dev/null; done > "$OUT/$name.dis"
  rm -rf "$tmp"
  grep -E "const-string.*\"[^\"]*($WORDS)" -i "$OUT/$name.dis" | sed 's/.*const-string[^"]*//' | sort | uniq -c | sort -rn > "$OUT/$name.strings"
  grep -E 'invoke-[a-z/]+ .*;\.(open:\(\[S|write:\(I|addHandler:)' "$OUT/$name.dis" | sed 's/^.*|[0-9a-f]*: //' | sort | uniq -c | sort -rn > "$OUT/$name.twutil"
  printf '%-40s %6s light strings, %5s TWUtil calls\n' "$name" "$(wc -l < "$OUT/$name.strings" | tr -d ' ')" "$(wc -l < "$OUT/$name.twutil" | tr -d ' ')"
done
echo "Results in $OUT (*.strings, *.twutil; full disassembly in *.dis)"
