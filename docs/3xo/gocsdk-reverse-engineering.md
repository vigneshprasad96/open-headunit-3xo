# gocsdk: Zlink5 CarPlay path (reverse-engineered 2026-12-02)

Binary: `/system/bin/gocsdk` (sha256 95162d8b…d0a7), ARM32 Thumb, stripped. Built "Mar 8 2023",
`ZJ0627CQ11` / `ZJ2301CHENGQIAN2161`, source path `E:/CQ5876/Topway/…`. Runs as root:
`gocsdk /dev/ttyS3 500000`. Tools: radare2 6.2.6 (`./r2.sh`, use `aaa; aae` so string refs resolve).

## Mode
`getprop persist.sys.tw.link` → global `0xa23e4`. Logs: SD (default), Zlink3, Zlink5.
On this unit it is `2` and every zj50 path checks `== 2`, so 2 = Zlink5. `rw.zlink.channel=dingwei`.

## Channels
| Channel | Kind | Use |
|---|---|---|
| `/dev/ttyS3` → `/dev/pts/0` | pty (gocsdk master) | com.tw.bt ↔ gocsdk, GOC `AT#` protocol. Do not touch. |
| `/dev/zj_bt_serial` → `/dev/pts/1` | pty, 0666 | **Zlink text control**: `AT#xx` commands in, `\r\n<CODE…>\r\n` indications out (fd global `0x9d004`, `send_carplay_ind` 0x749fc). Cooked tty (ICRNL seen). |
| `/dev/socket/zj_bt_socket` | unix stream, 0666 | **Raw iAP2 bytes both ways.** `on_zj_socket_connected` stores the client fd in `0x9d29c` (log "zj_fd(%d)"). No greeting. |
| `/dev/socket/goc_control`, `goc_data`, `goc_spp` | unix, 0666 | other gocsdk clients (not studied yet). |

## Raw data (zj_bt_socket)
- iPhone → client: `send_zj50carplay_data(buf,len)` (0x75194) writes raw to the zj fd. Log "zlink5 read %d count".
- client → iPhone: thread at 0x74610 `read(zj_fd, buf, 250)` then `fcn.00034594(len, buf)` = SPP send. Log "zlink5 send %d count".
- No framing in either direction. iAP2 over BT: accessory speaks first with `FF 55 02 00 EE 10`.

## Indications on zj_bt_serial (seen in the boot backlog)
- `IS<f1><f2><12 hex addr>IE`: `send_zj50_carplay_connected` (0x72510), sent when CarPlay SPP connects
  (only in mode 2). f1 = '0' if a state == 0x10 else '1'. Seen: `IS10001122AABBCCIE`.
- `DB<addr12>` (address, 00:11:22:AA:BB:CC), `NAMahindra` (name), `DT`.

## Commands on zj_bt_serial (parser `on_at_carplay_command`, 0x74b40..0x74f50)
Lines end in `\r\n`; must start `AT#`. Prefix match (fcn.0000c1a8 = starts-with).
Mode-2 first group: `HR` (+ contains `2A00F2E500FBDFCDE38680ED60052FC5` → replies
`RSB290F1961FB651392C3E7CAADD488CA0`: Zlink's check of gocsdk), `DR` disconnect device,
`IR` cur BT info, `VR` CarPlay version date.
Then: `VE` local address, `SP` connect SPP address, `SH` SPP disconnect, `SG` SPP send data,
`CD` disconnect device, `QI` cur BT info, `QN` local name, `FC` CARPLAY_CONNECT (table[122]),
`FD` CARPLAY_DISCONNECT (table[123]), `QV` version date, `KY` license.
Command table: 124 codes at `.data` 0x9e198 (index 0 `AT#`), handlers in parallel table 0x9de3c.
(The runtime table the parser reads is in .bss at 0x4b3198; assumed to be a copy of 0x9e198 — verify.)

## Plan
Module route for 2.4.1: connect `zj_bt_socket` (raw iAP2 to DiPlay, car sends the marker first),
watch `zj_bt_serial` for `IS…IE` (link up). Maybe `AT#FC` to ask for the CarPlay link.
