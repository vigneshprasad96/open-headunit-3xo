# Open Headunit 3XO: notes and tools

For the Mahindra XUV 3XO's TopWay head unit (Allwinner T3, Android 10, 1280x480).

| | |
|---|---|
| [console-session.md](console-session.md) | Checklist for a laptop console session (install, settings snapshot, headlight hunt, logs) |
| [settings-plan.md](settings-plan.md) | Settings simplification plan and decisions |
| [gocsdk-reverse-engineering.md](gocsdk-reverse-engineering.md) | How the car's Bluetooth daemon (gocsdk) carries wireless CarPlay |
| [design/](design/) | Home screen designs (Horizon) and the CarPlay dock icon |
| [../../tools/3xo/](../../tools/3xo/) | `hu` (laptop console client), `tw-scan.sh` (TopWay app scan), survey scripts |

Not in this repository, on purpose: signing keys, the CarPlay accessory identity, drive logs (they
hold the hotspot password and phone addresses), and TopWay's own binaries.
