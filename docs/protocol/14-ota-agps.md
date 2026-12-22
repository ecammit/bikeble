# 14 · A-GPS data update

> **Status: Confirmed on hardware (2026-11-03): the unit stores and reports the new data after an update.**

A GPS unit gets its first fix much faster when it is handed satellite prediction data ("assisted GPS"). The official app
downloaded a u-blox AssistNow Offline file (`current_14d.alp`, valid 14 days) and pushed it to the bike computer over the
same transfer machinery as routes ([13](13-route-upload.md)), with process type `4`.

## Asking how old the data is

`RequestAgpsInfo` (opcode 2) is answered by status 2: a little-endian u32 at bytes 2-5, the epoch seconds when the data was
produced (0 for none). The official app showed a warning once it was 12 days old or more. `BikeComputer.readAgpsInfo()`.

## Sending new data

`BikeComputer.updateAgps(data, producedAtEpochSeconds)`, where the timestamp is the time of the update (the app passes the current time); status 2 reports it back afterwards, which is how the "age" of the data is known. Sequence and packet layout as in [13](13-route-upload.md) with
process type 4; the image is a 512-byte header followed by the file:

| Header offset | Field |
|---|---|
| 0-3 | little-endian u32 checksum of the file (the sum described in [13](13-route-upload.md)) |
| 4-7 | little-endian u32 length of the file |
| 508-511 | little-endian u32 epoch seconds: **the moment of sending** (the official app wrote the phone's current time, not the file's age), at an offset that comes from a constant borrowed from a map SDK whose value is 508 |

The start request counts the header, so `packets = ceil((512 + length) / 190)`.

## Where the file comes from

The official app downloaded `http://alp.u-blox.com/current_14d.alp` (public; the same file is served over https). A file is about 105 KB and
valid for 14 days. The library takes whatever bytes it is given and does not download anything; the Android app downloads it from u-blox
itself and checks its structure before sending.

## Related: the extended info request

`RequestExtendedInfo` (opcode 4) is answered by status 4 with the Bluetooth address, a warranty date, the total distance in
kilometres and the total time; the field widths are inferred ([06](06-commands.md)). `BikeComputer.readExtendedInfo()`.

## Observed on a real unit (2026-11-03)

A capture of a complete A-GPS transfer (557 packets, 105,692 bytes with the header) showed:

* The unit answered every packet with status 6 and code `1`, asked for the next with status 7 flag 1 (packet indices 0 to 556 in order, never out of range, no repeats), roughly 3 packets a second with a pause of about 1.5 s every 10 s, and finished with status 7 flag 2, 0.5 s after the last packet.
* Asked for the age (opcode 2) six times over the next 30 s, it answered status 2 with **all zero** bytes: no data, although it had accepted the transfer. Before the update it had reported an age of about 2,186 days. The cause is **Unknown**: the unit may only record the new time when it next applies the data (a restart, or a GPS start), or it may have rejected the data after receiving it.
* An earlier attempt on the same unit timed out. It is not in the capture. A unit may need time to clear flash before asking for the first packet, so the first wait is now longer (`BikeConfig.transferStartTimeoutMillis`, 60 s).

## Resolved by a capture of the official app (2026-11-03)

A Bluetooth HCI capture of the official app's "Localization file" update (it works on this unit: afterwards the app shows the data as up to
date) showed exactly how it differs from what this library first sent:

* The header numbers are **little-endian**, not big-endian: checksum `cc d0 e4 60` (0x60e4d0cc, the sum of little-endian 16-bit words over the
  file, which the library already computed correctly), length `dc 9a 01 00` (105,180), and the update time `6e 3e ea 6a` at offset 508. Everything
  else in the 512 bytes is zero (offset 8 too: the extra time copy tried earlier was not needed).
* Packet layout, packet count (557 for 105,180 bytes), last-packet length (52), `OtaStart` bytes and the unit's replies were already identical.
* The official app's connect-time questions (ops 4, 1, 2, 14, then a summary request) are not needed.

The earlier hypotheses in this document (time at offset 8, preparing the unit) were wrong; the cause was the byte order.

Confirmed after the fix, with the library's own transfer: about 90 seconds after the last packet the unit's status 2 reports exactly the time written at
offset 508 (the moment the update was started). **The unit clears its stored time when a transfer starts and reports 0 until it has checked and stored
the new data**, so a reading taken right after completion (or after starting another transfer) shows "no data". Timeouts (status 6 code 3 followed by
the unit asking for the same packet again) happen a few times per transfer, also with the official app, and are harmless.

## A file with a missing block is discarded (2026-12-22)

**File layout** (from two files, 2026-11-03 and 2026-12-22): `B5 62 50 01`, a u16 length (58), then 29 little-endian u16 slots; a slot doubled plus 8 is the
file offset of a block. Blocks (about 3.3 KB each) start with the same 4 bytes (a GPS time of week, then the GPS week twice) and carry a running number
in the third byte of the data after that marker. A complete file has 32 blocks numbered 0x41 to 0x60; the table lists 0x42 to 0x5E, and the first block and the
last two are not listed. The block identifiers are the same in u-blox's 1, 2, 3, 5, 7, 10 and 14 day files while the block sizes scale with the duration, and there are 32 blocks, so each block is probably one GPS satellite's predictions (the missing 0x53 would be satellite 19); that is an inference, not something the file says.

**The bad file:** u-blox sometimes serves a file that lacks one block (0x53 on 2026-12-22): its table slot is `0` and the block is absent, while everything else
is intact and the file ends normally, so it is not truncated; the generator simply left the block out. Sent to a unit, the file was acknowledged packet by packet and
the transfer finished normally, and the unit then reported no data for more than 6 minutes, twice (it clears its old data when a transfer starts). The complete file of
2026-11-03, sent next, was accepted and reported 0 days almost at once. So the unit validates the file after the transfer and silently drops one with a gap; check the
table for zero entries before sending, and try again later when the file is complete.

**Repair that works (2026-12-22):** pointing the empty slot at the start of the next block (so the missing block exists with zero length), and changing nothing
else, made the unit accept the file: it reported 0 days within about a minute. The Android app applies this repair to a file with up to three empty
slots (each followed by a used one) before sending it. Whether the unit uses the other satellites' data correctly was not tested beyond the age report.

