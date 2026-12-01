# 05 · Device info

## Request

Opcode 1 on the command characteristic (`…28`), no payload:

```
01 01 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 2a
```

## Response

A notification on `…24` with **status 1**. A response is also unsolicited-safe: it may arrive at any time and
should simply replace the client's cached copy. **Seen on a real device:** two device-info frames arrive on their own, within
a few milliseconds of each other, as soon as notifications are enabled (the first with battery 0, the second with the
real value), before any request is sent.

| Offset | Size | Field | Values | Confidence |
|---|---|---|---|---|
| 0 | 1 | version | `01` | Confirmed |
| 1 | 1 | status | `01` = device info | Confirmed |
| 2–4 | 3 | firmware version | three **BCD** bytes, major, minor, patch: `01 00 15` on a real device is firmware **1.0.15** (the official app's native parser decodes each byte as BCD; the library keeps the raw bytes in `firmwareVersion` and renders them with `firmwareString`) | **Confirmed in the official app** (v3.0.0). Earlier versions of this library showed `1.0.21`. |
| 5 | 1 | frequency | unsigned; meaning unknown | **Unknown** |
| 6 | 1 | language | `0` = Chinese, `1` = English | Confirmed |
| 7 | 1 | backlight | unsigned; presumably brightness or timeout | **Unknown** meaning, parsed |
| 8 | 1 | battery percent | 0–100 | Confirmed (same data as the sensor notification) |
| 9 | 1 | tail-light mode | `0` off, `1` on when dark, `2` on | Confirmed |
| 10 | 1 | mute | `1` = muted | Inferred (never displayed) |
| 11 | 1 | has GPS | `1` = unit has a GPS | Inferred |
| 12 | 1 | distance unit | `0` = km, `1` = miles | Confirmed |
| 13 | 1 | hardware type | `0`–`4` = V0–V4 | Confirmed (parsed, unused) |
| 14 | 1 | brand | `0` SpeedForce, `1` Mustang, `2` Leopard, `3` Leopard Pro, `4` Giant Custom; other = unknown | Confirmed |
| 15 | 1 | wheel code | see the table in [07](07-settings.md#wheel-sizes) | Confirmed |
| 16 | 1 | allows notifications | `1` = alerts enabled | Inferred |
| 17 | 1 | favourite cadence | unsigned; meaning unknown | **Unknown** |
| 18 | 1 | vibrate to wake | `1` = on | Confirmed |
| 19 | 1 | CRC-8 | | Confirmed |

Fields the original app can *read* but offers no way to *change*: frequency, backlight, mute, favourite
cadence, GPS flag. Whether setting opcodes exist for them is **Unknown** (see opcodes 4, 5, 13 in
[07](07-settings.md)).

## Real capture

```
01 01 01 00 15 01 01 1e 09 01 01 01 01 01 03 c3 01 05 01 b7
```

From a real "Leopard Pro": firmware `01 00 15` (1.0.15 as BCD), frequency 1, English, backlight 30,
battery 9 %, tail-light *on when dark*, muted, has GPS, **miles**, hardware **V1**, brand **3 = Leopard Pro**, wheel `0xC3`,
notifications allowed, favourite cadence 5, vibrate-to-wake on. The CRC-8 matches, which confirms the checksum and the
byte positions. The device's advertisement was `SpeedX-25677`, service-data UUID `CD11`, six-byte id `081a1d71fbd4`.

## Synthetic example

```
01 01 01 02 03 32 01 50 4d 02 01 01 01 01 02 8a 01 5a 01 48
```

decodes to: firmware `1.2.3`, frequency 50, English, backlight 80, battery 77 %, tail-light *on*, muted, has
GPS, miles, hardware V1, brand Leopard, wheel `0x8A`, notifications allowed, cadence 90, vibrate-to-wake on.

## How the app uses it

* Called at start-up and after any settings change, to refresh the settings screen.
* The *brand* field is persisted the first time a device reports one, because the advertisement does not
  carry it.
* **Responses must not be matched by arrival alone.** The original app released its command queue on *any*
  device-info frame, so an extra or unsolicited frame let a second command through and corrupted the
  serialisation. A client should only treat a response as the answer to the request it is waiting on.
