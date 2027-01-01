#!/bin/sh
# Builds the skin for TopWay's Radio app into app/src/main/assets/skins/radio.apk.
# Needs: ANDROID_HOME, a debug keystore (KEYSTORE, password "android"). Run from the repository's top folder.
set -e
T="$ANDROID_HOME/build-tools/36.0.0"; OUT=app/src/main/assets/skins/radio.apk; W=$(mktemp -d)
mkdir -p "$W/res/drawable-mdpi-v4" "$W/res/drawable-sw450dp-mdpi-v13"
swift skins/draw-radio.swift "$W/res" app/src/main/res/font/inter_bold.ttf app/src/main/res/font/inter_semibold.ttf ${1:+"$1"}
# Flat shapes: no stretched corners. Colours are written out, as a skin cannot use the app's own resources.
shape() { for d in drawable-mdpi-v4 drawable-sw450dp-mdpi-v13; do cat > "$W/res/$d/$1.xml" <<X
<?xml version="1.0" encoding="utf-8"?>
<inset xmlns:android="http://schemas.android.com/apk/res/android" android:insetLeft="$5dp" android:insetRight="$5dp">
    <shape android:shape="rectangle"><solid android:color="$2" /><corners android:radius="$3dp" />$6<size android:height="$4dp" /></shape>
</inset>
X
done; }
shape bg "#FF101114" 0 480 0
shape fl_bg "#00000000" 0 132 0
shape b_bg "#00000000" 0 65 0
for n in b_c_bg_normal b_hb_bg_normal; do shape $n "#FF1C1D21" 24 65 4; done
for n in b_c_bg_pressed b_hb_bg_pressed b_l_bg_pressed b_r_bg_pressed; do shape $n "#FF34373F" 24 65 4; done
shape tl_bg_normal "#FF1C1D21" 20 56 0
shape tl_bg_pressed "#FF34373F" 20 56 0
shape tl_bg_focused_normal "#FF3A3E48" 20 56 0 '<stroke android:width="2dp" android:color="#FFF2F4F7" />'
"$T/aapt2" compile --dir "$W/res" -o "$W/res.zip"
"$T/aapt2" link --no-auto-version -I "$ANDROID_HOME/platforms/android-34/android.jar" --manifest skins/radio/AndroidManifest.xml -o "$W/skin.apk" "$W/res.zip"
"$T/zipalign" -f 4 "$W/skin.apk" "$W/aligned.apk"
"$T/apksigner" sign --ks "$KEYSTORE" --ks-pass pass:android --min-sdk-version 24 --out "$OUT" "$W/aligned.apk"
rm -f "$OUT.idsig"; rm -rf "$W"; ls -l "$OUT"
