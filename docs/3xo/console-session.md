# Next console session: checklist (prepared 2026-12-08)

The unit has 2.5.3 installed (a slow build, see step 2). Commands run from `tools/3xo` in this repository (or wherever `hu` is).
Results land in `results/`. About 30 minutes with the car on and parked.

## 0. Before connecting
- The Mac and the head unit must be on the same Wi-Fi: both on the iPhone hotspot, or the car in the
  driveway on home Wi-Fi. While the unit runs its own hotspot for CarPlay, the Mac can join "m3xo"
  instead.
- On the unit: ≡ › Head Unit Settings › Apple CarPlay › Troubleshooting › **Laptop console** ›
  Keep on. The screen shows `ip:port` and a code.

## 1. Connect
```
./hu connect <ip:port> <code>        # then: ./hu ping   → expect "ok 2.5.3-3xo (148) 7194e25b"
```

## 2. Install 2.5.5 (non-debuggable, full speed; adds the Wireless Android Auto switch)
2.5.2 and 2.5.3 were built debuggable by mistake, so they run slower than 2.5.1. 2.5.5 fixes that
and adds the headlight tools.
```
./hu install ~/Downloads/"Open Headunit 3XO 2.5.5 test"/com.andrerinas.headunitrevived_2.5.5-3xo_debug.apk
```
Tap **Install** on the unit. The console stops, so switch it on again (step 0) and run
`./hu connect` with the new code. `./hu ping` should then show `2.5.5-3xo (150) c4b4c391`.

## 3. Save the known-good settings (before any simplification)
```
./hu prefs                           # every saved setting → results/prefs-<time>/
./hu settings > results/android-settings-$(date +%Y%m%d).txt
```
These become the fixed defaults of the simplified build (see design/settings-simplification-plan.md).

## 4. Find the headlight signal (driver switches the headlights when asked)
Brightness changes but the app saw nothing in Android's brightness setting or `/sys/class/backlight`.

| step | command | driver does |
|---|---|---|
| a | `./hu watch 60` | headlights on at ~10 s, off at ~30 s, on at ~45 s |
| b | `./hu tw 0x100-0x1ff 60` | the same |
| c | `./hu tw 0x200-0x3ff 60` then `./hu tw 0x600-0x6ff 60` | the same, if b showed nothing |
| d | `./hu tw 0x100-0x1ff 60 16` and `... 17` and `... 1` | the same with the other TWUtil constructors |
| e | `./hu twapks` then `./tw-scan.sh` | nothing (offline: search com.tw.service and the framework for the headlight message) |

As soon as a line flips with the headlights, set it as the rule:
```
./hu headlight 'tw:0x10A:arg1' 0xFF 1       # example: message 0x10A, arg1, on when ==1
./hu headlight 'file:/sys/…/value' 0x1 1     # or a driver file
./hu headlight 'setting:system.xyz' -1 1     # or an Android setting
./hu headlight                               # shows the rule, its last value and the headlights
./hu headlight ''                            # clears it (back to the dimming guess, then the clock)
```
Check: with the home on screen, switch the headlights on. It should turn to dusk within a second.
The rule is kept across restarts. Once it is confirmed, CarPlay's "Follow the car" night mode can use the
same signal (small follow-up build).

## 5. Read the 2.5.2 fixes from the logs (after at least one CarPlay connection on 2.5.4)
```
./hu lastlogs 3
grep -h "hotspot channel\|channelKnown\|frame end marker\|decode p50\|HeadlightSensor" results/drive-*/app.log*
```
- `hotspot channel N from the driver|iw …`: the iPhone is told the real channel (fix for staying on home Wi-Fi).
- `decode p50=` under ~40 ms means the screen-lag fix works (was 85–210 ms).
- `frame end marker dropped` would mean the decoder refused it (then the setting stays off).

## 6. Finish
```
./hu stop
```
