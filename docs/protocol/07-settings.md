# 07 · Settings (characteristic `…23`)

Settings are single 20-byte frames written without response to `0751CD23-…`. **No reply is sent.** To
confirm a change, re-read the device info ([05](05-device-info.md)). Opcode numbers here are separate from
those on the command characteristic ([06](06-commands.md)).

| Opcode | Name | Payload | Confidence |
|---|---|---|---|
| 1 | Set time | BCD time + zone byte | **Confirmed on hardware** |
| 2 | Set vibrate-to-wake | `0`/`1` | **Confirmed on hardware** |
| 3 | Set wheel size | wheel code | Confirmed |
| 6 | Set language | `0` Chinese, `1` English | **Confirmed on hardware** |
| 7 | Set tail-light | `0` off, `1` on when dark, `2` on | **Confirmed on hardware** |
| 8 | Unknown | see below | **Unknown**; unused by the original app |
| 9 | Set alerts allowed | `0`/`1` | Inferred (unused) |
| 10 | Set device name | UTF-8, 16 bytes | Confirmed |
| 11 | Set max heart rate | u16 LE | Inferred (unused) |
| 12 | Set distance unit | `0` km, `1` miles | **Confirmed on hardware** |
| 14 | Set max heart rate (v2?) | u16 LE | Inferred (unused) |

Opcodes 4, 5, 13 and anything above 14 are **Unknown**.

**Verified on a real "Leopard Pro":** set-time, vibrate-to-wake, tail-light, distance-unit and language were each sent, the
bike's own device-info response then reported the new value (byte 18, 9, 12 and 6 respectively), and the
changes were visible on its display (clock, units and language). Each was then reverted the same way. Set-wheel and
set-device-name were not exercised. There is **no reply** to a setting write, so a client confirms by requesting
device info, which the library's `applySettings` does automatically.

## Opcode 1 · Set time

| Offset | Size | Field |
|---|---|---|
| 1 | 1 | `01` |
| 2–7 | 6 | BCD timestamp (`yy mm dd hh mm ss`), the phone's **local wall-clock time** |
| 8 | 1 | zone byte |

**Zone byte.** The original app computes the whole-hour offset from UTC, including any daylight-saving
offset, as `ZONE_OFFSET/3600000 + DST_OFFSET/3600000`, with each term truncated *separately*. It encodes it as
a two-digit hexadecimal string whose first digit is the sign:

| Offset from UTC | Zone byte |
|---|---|
| UTC | `0x00` |
| +10 h | `0x0A` (digit `0` then hex `A`) |
| −4 h | `0x14` (digit `1` for west, then `4`) |
| −11 h | `0x1B` |

So: **bit 4 set = west of UTC; low nibble = |hours|.** Fractional offsets cannot be represented (for example
+5:30 India, +5:45 Nepal, −3:30 Newfoundland); the original truncates toward zero, and this library computes the
truncation from the *total* offset (a sum of separately truncated pieces could be off by one hour in zones with
a non-whole standard offset and DST). Whether the device interprets the byte at all (as opposed to just storing
it) is **Unknown**.

Verified: on a phone in US Eastern daylight time the library sent `01 01 26 10 31 16 54 53 14 …` (2026-10-31 16:54:53,
zone byte `0x14` = UTC−4), and the bike then showed the correct local time. Synthetic example, 2024-10-31 13:05:09 at UTC−4:
`01 01 24 10 31 13 05 09 14 00 … [crc]` (see the appendix).

## Opcode 2 · Set vibrate-to-wake

`01 02 [00|01] … [crc]`. When on, a bump wakes the display.

## Opcode 3 · Set wheel size

`01 03 [code] … [crc]`. One byte; see [Wheel sizes](#wheel-sizes). The *device* uses this to turn wheel
revolutions into distance and speed.

## Opcode 6 · Set language

`01 06 [00|01] … [crc]`: `0` Chinese, `1` English. Other values are not known to be valid.

## Opcode 7 · Set tail-light

`01 07 [00|01|02] … [crc]`: `0` off, `1` on when dark (the accessory has a light sensor), `2` always on.
Only generation V1 hardware showed this setting in the original app.

## Opcode 8 · Unknown

The original app contains a builder that is never called. Its layout, reproduced here only for completeness:

| Offset | Size | Contents |
|---|---|---|
| 2 | 1 | `a` |
| 3–6 | 4 | `b`, signed 32-bit, **big-endian** |
| 7–10 | 4 | `c`, signed 32-bit, **big-endian** |

It is the only place in the protocol that uses big-endian integers, which makes its provenance suspicious. This
library does not implement it.

## Opcode 9 · Set alerts allowed

`01 09 [00|01] … [crc]`. Unused by the original app; presumably the on-device master switch for notifications
shown in the "allows notifications" field of the device info.

## Opcode 10 · Set device name

See [04](04-pairing-and-bonding.md#set-device-name-opcode-10-on-23). UTF-8, bytes 2–17, zero padded, max 16 bytes.

## Opcodes 11 and 14 · Set maximum heart rate

Both are used by the official app's heart-rate screen (**confirmed in the official app**, not on hardware):

* opcode 14: `01 0e [lo] [hi] … [crc]`, little-endian beats per minute (`Commands.setMaxHeartRate`).
* opcode 11: `01 0b [bpm] … [crc]`, **one byte**, sent 500 ms later and only to hardware types 2 and 3 (`Commands.setMaxHeartRateByte`).

Earlier versions of this library sent a two-byte value with opcode 11, which was wrong.

## Opcode 12 · Set distance unit

`01 0c [00|01] … [crc]`: `0` kilometres, `1` miles. This changes what the *device displays*; the stored ride
data is not converted (see [10](10-open-questions.md#units)).

## Wheel sizes

The wheel code is one byte. The high nibble roughly groups by rim diameter (`0x5_` = 20", `0x8_` = 26",
`0xC_` = 700C). The table below is the original app's picker. The values are from `arrays.xml`: *both*
columns were typed by hand by the app's author, and the order of `0x61` / `0x60` is reversed relative to
the numeric order, which may be a typo (**Inferred**). Labels use the app's own notation.

| Code | Label |
|---|---|
| `0x00` | 12 * 1.75 |
| `0x01` | 12 * 1.95 |
| `0x10` | 14 * 1.5 |
| `0x11` | 14 * 1.75 |
| `0x20` | 16 * 1.5 |
| `0x21` | 16 * 1.75 |
| `0x22` | 16 * 2.0 |
| `0x23` | 16 * 1-1/8 |
| `0x24` | 16 * 1-3/8 |
| `0x30` | 17 * 1-1/4(369) |
| `0x40` | 18 * 1.5 |
| `0x41` | 18 * 1.75 |
| `0x50` | 20 * 1.25 |
| `0x51` | 20 * 1.35 |
| `0x52` | 20 * 1.50 |
| `0x53` | 20 * 1.75 |
| `0x54` | 20 * 1.95 |
| `0x55` | 20 * 1-1/8 |
| `0x56` | 20 * 1-3/8 |
| `0x61` | 22 * 1-1/2 |
| `0x60` | 22 * 1-3/8 |
| `0x70` | 24 * 1(520) |
| `0x71` | 24 * 3/4 Tubular |
| `0x72` | 24 * 1-1/8 |
| `0x73` | 24 * 1-1/4 |
| `0x74` | 24 * 1.75 |
| `0x75` | 24 * 2.00 |
| `0x76` | 24 * 2.125 |
| `0x80` | 26 * 7/8 |
| `0x81` | 26 * 1(559) |
| `0x82` | 26 * 1(65) |
| `0x83` | 26 * 1.25 |
| `0x84` | 26 * 1-1/8 |
| `0x85` | 26 * 1-3/8 |
| `0x86` | 26 * 1-1/2 |
| `0x87` | 26 * 1.40 |
| `0x88` | 26 * 1.50 |
| `0x89` | 26 * 1.75 |
| `0x8A` | 26 * 1.95 |
| `0x8B` | 26 * 2.00 |
| `0x8C` | 26 * 2.10 |
| `0x8D` | 26 * 2.125 |
| `0x8E` | 26 * 2.35 |
| `0x8F` | 26 * 3.00 |
| `0x90` | 27 * 1(630) |
| `0x91` | 27 * 1-1/8 |
| `0x92` | 27 * 1-1/4 |
| `0x93` | 27 * 1-3/8 |
| `0xA0` | 29 * 2.1 |
| `0xA1` | 29 * 2.3 |
| `0xB0` | 650C Tubuler 26*7/8 |
| `0xB1` | 650 * 20C |
| `0xB2` | 650 * 23C |
| `0xB3` | 650 * 25C(26x1, 571) |
| `0xB4` | 650 * 38A |
| `0xB5` | 650 * 38B |
| `0xC0` | 700 * 18C |
| `0xC1` | 700 * 19C |
| `0xC2` | 700 * 20C |
| `0xC3` | 700 * 23C |
| `0xC4` | 700 * 25C |
| `0xC5` | 700 * 28C |
| `0xC6` | 700 * 30C |
| `0xC7` | 700 * 32C |
| `0xC8` | 700C Tubular |
| `0xC9` | 700 * 35C |
| `0xCA` | 700 * 38C |
| `0xCB` | 700 * 40C |
| `0xCC` | 700 * 42C |
| `0xCD` | 700 * 44C |
| `0xCE` | 700 * 45C |
| `0xCF` | 700 * 47C |

`WheelSizes.all` in the library carries the same table.
