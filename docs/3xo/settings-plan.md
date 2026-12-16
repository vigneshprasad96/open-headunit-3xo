# Settings simplification plan (draft, 2026-12-08)

## Why
Most of today's settings were added to find out what works on this car: wireless routes, hotspot vs
Wi-Fi Direct, decoders, audio paths, echo tuning. Those questions are answered now, so each one
should become a **fixed default**, not a switch.

## Where we are today
- **One screen with 3 tabs: Android Auto, Apple CarPlay and Themes.**
  - **Android Auto tab:** 15 categories with Basic/Advanced tiers and a Save button. Basic shows
    15 rows. Advanced shows about 40 more. Developer mode (7 taps on Version) shows about 30
    more.
  - **CarPlay tab:** about 35 rows in 4 sections: Connection, Picture, Sound and calls,
    Troubleshooting. Changes apply at once.
  - **Themes tab:** 4 looks (Aurora, Synthwave, Glass, Horizon) and a Synthwave background option.
- **About 15 sub-screens:** auto-start, auto-connect, dark mode, audio streams, microphone,
  vehicle info, DPI, keymap, loading screen, performance overlay, and more.
- **About 50 Wi-Fi rows are already unreachable** in this build (USB-locked), and 10 more are
  removed for the car.

## Principles
1. **What works becomes the default, and its switch goes.** The working setup is wireless on, the
   car's Bluetooth module route, Car hotspot "m3xo" turned on by the app, start by itself, drop
   the car's Bluetooth during CarPlay, echo cancellation, the frame end marker and the call audio
   path. All of this is fixed in code.
2. **Nothing is deleted in the first round, only hidden.** Every hidden switch can still be
   changed from the laptop console, or under Troubleshooting after 7 taps on Version. If a
   default turns out wrong, the fix is one console command, not a rebuild.
3. **One screen with no tabs and no Save button.** Every change applies at once, with plain
   names and no "experimental".
4. **The saved values on the unit decide the defaults.** The console session snapshots them
   (`hu prefs`) before anything changes, so the simplified build starts exactly where the car
   works today.

## Proposed screen: about 12 rows

| Section | Row | Type | Default | Notes |
|---|---|---|---|---|
| **CarPlay** | Wireless CarPlay | on/off | on | the only connection switch left |
| | Day and night look | Follow the car / Always day / Always night | Follow the car | "Follow the car" uses the headlight signal once found |
| | Icon size | Large / Medium / Small | today's value | |
| | Navigation voice volume | Full … -20 dB | today's value | |
| | Your voice on calls | Normal / Loud / Louder | Loud (+16) | |
| **Android Auto** (if used) | Connect automatically | on/off | today's value | replaces the auto-start and auto-connect sub-screens |
| | Microphone | on/off | on | |
| **Home** | Day and dusk | Follow the headlights / Clock / Always day / Always dusk | Follow the headlights | Horizon only |
| **Car** | Steering-wheel buttons | opens learning | – | |
| | Use as the car's home screen | on/off | today's value | |
| **About** | Version | 7 taps opens Troubleshooting | – | |

## Hidden under Troubleshooting (7 taps on Version)
- **Connection:**
  - Bluetooth route
  - Wi-Fi mode
  - Hotspot name and password
  - Turn the hotspot on by itself
  - Start by itself
  - Check this head unit
- **Picture:**
  - Resolution
  - Frame rate
  - HEVC
  - Smooth video
  - Low-latency decoding (it's a Qualcomm feature and does nothing on this Allwinner unit)
  - Faster CarPlay screen
  - Hide the system bars
  - Rounded corners
  - Right-hand drive (set once for India)
- **Sound:**
  - Music buffers (wired and wireless)
  - 44.1 kHz match
  - Audio focus
  - Buffered music
  - Disconnect the car's Bluetooth
  - Echo cancellation
  - Clearer voices
- **Diagnostics:**
  - Laptop console
  - Save a CarPlay report
  - Frame counter
  - Detailed logs
- **Android Auto:** the whole current Android Auto tab (Basic and Advanced), as it is today.

## Removed from view entirely
- **Themes tab.** Horizon only. Aurora, Synthwave and Glass stay in the code, unreachable, so
  they can come back later.
- **Quick Settings dialog in Android Auto's exit menu.** It shows developer options with none of
  the safeguards.

## Steps
1. **Console session** (`adb/SESSION-console-next.md`): install 2.5.4, snapshot the settings,
   find the headlight signal, and read the logs for the 2.5.2 fixes.
2. **Mockup:** render the new screen at 1280×480 with the Horizon look (as for the home), and
   get your OK.
3. **2.6.0:** build the single screen and the Troubleshooting page. Bake today's values in as
   defaults. A one-time migration keeps anything you set yourself. Add tests that every hidden
   setting is still reachable.
4. **Drive test:** if all is well after a week, a later build deletes the dead code paths
   (Wi-Fi Direct, Android Bluetooth route, the other themes) to make the app smaller.

## Questions for you
1. Do you use **Android Auto** at all, for example a family member's Android phone? If not, its
   whole section and button can go.
2. **Horizon only**, or keep a way to pick the other looks?
3. Which settings do you **actually change** while driving or occasionally? For example
   navigation voice volume, call voice, icon size, day/night.

## Decisions (2026-12-16)
- **Themes:** keep all looks (Aurora, Synthwave, Glass, Horizon). The Themes tab stays.
- **Android Auto:** the user no longer uses an Android phone (parents might later). Keep USB Android Auto and the
  "Wireless Android Auto" (Wireless Helper) switch as they are in 2.5.5. No more wireless-AA work for now;
  the ZJ-socket test waits for an Android phone. Note: Wireless Helper needs Android Auto <= 17.3 (or root).
- **From upstream/LIVI for 2.6.0:** Allwinner `adaptive-playback=0` on the CarPlay decoder (crash candidate),
  hotspot channel left out of 0x5703 when unknown (or a manual channel if TopWay's hotspot settings allow
  one), optional platform AGC as a call setting, upstream AA stability fixes. Not: upstream native CarPlay,
  TsMainUI/reverse-camera fixes, Carlinkit dongles.
- **Still open:** call problem direction; which settings the user changes; TopWay hotspot channel option.
