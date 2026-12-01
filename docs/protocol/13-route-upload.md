# 13 · Route upload

> **Status: Confirmed in the official app (v3.0.0) and against a Bluetooth capture of its route send; the unit accepts every packet, but
> a route was never seen drawn on the unit (see "Observed on a real unit").** Reconstructed from the decompiled Java and the
> disassembled native parser, then compared byte for byte with the image the official app sent for the same route.

The official app let a rider plan a route (Mapbox or Google Directions) and "synchronise" it to the unit. The bike computer
then draws the route with a start dot, a destination dot and an arrow for the rider's position. It is a **polyline only**:
no maneuvers, no instruction text, no turn arrows. The feature was shipped, not hidden: the button appears for every
hardware type except V2.

Library API: `BikeComputer.uploadRoute(RouteData): Flow<TransferProgress>`. Encoding: `RouteCodec`, `Ota`.

## Sequence

The transfer is the unit's firmware-update machinery: the phone announces it, then the *device pulls* packets one by one.

```mermaid
sequenceDiagram
    participant P as Phone
    participant D as Device
    P->>D: write 0x28: OtaStart (opcode 7, type 16, 1.0.1, packet count)
    D-->>P: notify 0x24: status 7, flag 1, packet index 0
    P->>D: write 0x28: OtaPacketStart (opcode 9)
    P->>D: write 0x27: ten 20-byte chunks of packet 0
    D-->>P: notify 0x24: status 7, flag 1, packet index 1
    Note over P,D: repeat until the device has every packet
    D-->>P: notify 0x24: status 7, flag 2 (complete)
```

* **OtaStart:** `01 07 10 01 00 01 [count lo] [count hi] … [crc8]`: process type `0x10` (16 = route), the three version
  bytes `1.0.1` as plain bytes, and the number of 190-byte packets. `Commands.otaStart`.
* **Status 7** (on `…24`): byte 2 process type, byte 3 flag, bytes 4-5 little-endian packet index. Flag 1: send that packet.
  Flag 2: complete. Flag 3: the checksum failed, send it again. Flag 4: type-specific cleanup (ignored).
* **Status 6** with byte 2 = `3`: the device gave up waiting ("OTA packet timeout"). The library fails the transfer.
* There is no retry or timeout in the official app: if the device goes quiet it waits for ever. This library waits
  `BikeConfig.transferRetryAfterMillis` (6 s; 60 s for the very first request) and then sends `OtaStart` again, up to
  `transferMaxRetries` (5) times in a row without any progress in between. A device that has lost its place **resumes from the
  packet it still needs** (observed on hardware: after a failed attempt the next one asked for the same packet again), so
  nothing is sent twice. A status 6 with code 3 ("timed out waiting for packets") is handled the same way, after a one second pause.
  Only when the retries run out does the transfer fail (`BikeTimeoutException` if the device stayed silent, `TransferException`
  if it kept reporting timeouts).

## Packet (200 bytes on `…27`, written as ten 20-byte writes)

| Offset | Size | Field |
|---|---|---|
| 0 | 1 | `01` |
| 1 | 1 | process type (16) |
| 2-3 | 2 | total packet count, little-endian |
| 4-5 | 2 | this packet's index, little-endian |
| 6-7 | 2 | number of valid data bytes, little-endian (190, less in the last packet) |
| 8-197 | 190 | data, zero padded |
| 198-199 | 2 | CRC-16/XMODEM over bytes 1-197, little-endian ([02](02-framing-and-checksums.md#crc-16)) |

## Image: 512-byte header, then segments

> **Byte order, learned the hard way.** The decompiled official code names its helper "big-endian", and the first version of this library
> wrote every header number big-endian. A Bluetooth capture of the official app's A-GPS update (same kind of header) shows
> **little-endian**: the length field is `dc 9a 01 00` for 105,180 bytes. With the wrong order the unit accepted every packet and then
> discarded the whole image without telling the phone. All header numbers are now little-endian, which a capture of the official app's
> route send confirmed too.

| Header offset | Field |
|---|---|
| 0-3 | little-endian u32 checksum of the segment bytes: sum of little-endian 16-bit words (a last odd byte counts as is), 32-bit, no folding; `0` if longer than 126,976 bytes |
| 4-7 | little-endian u32 length of the segment bytes |
| 8 | flag; the official app wrote `0` for phones in China-zone locales, `1` otherwise. **Unknown** meaning; the library writes `1` |
| 9-12 | little-endian u32 total distance in metres |
| 13-16 | little-endian u32 total duration in seconds |
| 17-20 | little-endian u32 total number of points |
| 21-22 | little-endian u16 number of segments (the official app made one per navigation step; the library writes segments of at most 100 points) |
| 23 | number of waypoints, 0-48 (`RouteData.waypoints`; the default is 2: the start and the destination; see "Observed on a real unit") |
| 24+10n | waypoint n: 5-byte latitude, 5-byte longitude (up to 48) |

Each **segment**: u16 little-endian point count, 30 zero bytes, then 10 bytes per point: 5-byte latitude then 5-byte longitude.
The official app refused more than 2000 points on the V1 and 1000 on the later unit; the library limits routes to 900 points, so that with the point repeated at each segment boundary the total stays under 1000.

The official app sent one segment per navigation step, and every step began on the point where the previous one ended, so that point is stored twice. The library imitates this (segments of at most 100 points sharing their boundary point). The first version wrote one segment for the whole route; whether the device cares is **Unknown** (see the checklist).

## Coordinates

Five bytes, the same as ride samples ([08](08-activity-sync.md)): byte 0 is the hundreds digit with bit 7 set for negative,
byte 1 the whole degrees (0-99), then three pairs of fractional digits. Truncated, not rounded. Examples (`RouteCodecTest`):

| Value | Bytes |
|---|---|
| 42.850219 | `00 42 85 02 19` |
| -78.704034 | `80 78 70 40 34` |
| 100.5 | `01 00 50 00 00` |

## Does anything start the navigation?

**Nothing more is sent.** When the device reports that it has everything (status 7, flag 2), the official app only shows a "synchronised" toast and closes the screen. Its switch on the finished process type has no case for routes: the *activate* command (opcode 8, with a bit mask) is used only for firmware images (BLE, MCU, UI, font, power), never for routes or A-GPS data. The app's help text says the unit shows the route by itself once the sync is complete, and that a long press of the main button ends navigation. Whether the unit also needs a GPS fix (and so fresh A-GPS data) or movement before it leaves its "send a route from the app" screen is **Unknown**.

The checksum (sum of little-endian 16-bit words, 0 above 126,976 bytes), the packet layout, the CRC-16, the coordinate encoding and the order of messages were all checked against the official app's code and its native library.

## Hardware checklist

1. Sniff the official app's route transfer (HCI snoop or nRF) and compare byte for byte with `RouteCodecTest`.
2. Send a 2-point route with header byte 8 = `0`, then `1`; see what the screen shows.
3. A route of about 20 points as one segment versus several.
4. Corrupt the header checksum, a packet CRC-16 and the point counts, one at a time, to see which the device enforces.
5. Try 500, 1000 and 2001 points to find the real limit on a V1.
6. Cancel half-way and see what the device does (the official app never told it).
7. Write type of the opcode-7 request (the official app left it at the characteristic's default).
8. A route at longitude 100° or more.

## Observed on a real unit (2026-11-03)

A capture of the official app sending its built-in test route (800-byte image, 5 packets, start request `01 07 10 01 00 01 05 00`) was compared with this
library's encoder for the same points. The images are identical except two bytes, caused by the official app truncating a floating-point
coordinate one unit lower (checksum low byte and one coordinate digit). So: little-endian header numbers, byte 8 = 1, waypoint count 0 for a plain route,
latitude then longitude, 30 zero bytes after each segment's point count, consecutive segments sharing their boundary point, and nothing sent
before or after the image beyond what the app does on every connection.

The unit showed the same thing for the official app's route as for this library's: the route outline for about a second, then nothing. With a GPS fix
outdoors and A-GPS data current, no route was drawn persistently for either sender, so the data format is not the cause; **what makes the unit
display a route is Unknown** (the unit's navigation screen may need a start position near the route, or a firmware newer than 1.0.15).
Observed on firmware 1.0.15: a route of two segments (27.8 km) restarted the unit when zoomed to 1 km, and an 800-point route made it sluggish; the
limit of 900 points is a ceiling, not a recommendation. Idle units power themselves off mid-transfer, which looks like a stalled transfer.

**Start dot (2026-11-03):** with the waypoint count at 0, as in the official app's test route, the unit drew the line but no start dot; with the first and
last point written as two waypoints (count 2) it drew a start dot. The library therefore writes those two waypoints. The unit's firmware may treat
the list differently from what the official app's routing service produced, which is **Unknown**.

`RouteData.waypoints` accepts up to `RouteCodec.MAX_WAYPOINTS` (48, which is what fits in the header) positions. The official app wrote the rider's chosen
positions there. What the unit does with more than two is **Unknown**; the Android app sends only the default two (see the note at the end: more crashed the unit).

**Waypoints on a real unit (2026-11-03):** routes with 48 and with 10 waypoints (evenly spaced) each made the unit crash and restart; 2 (start and destination) is safe and is what the Android app sends. Treat more than two as unsafe on firmware 1.0.15, although the header has room for 48.
