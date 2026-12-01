# 02 · Framing, checksums and encodings

## Byte order

All multi-byte integers are **little-endian** (least-significant byte first), with two exceptions noted where
they occur ([07](07-settings.md#opcode-8-unknown), which was never used). Unsigned unless stated.

## The 20-byte frame

Used on characteristics `…22`, `…23`, `…24` and `…28`.

```
 offset   0     1        2 ........ 18     19
        ┌─────┬────────┬────────────────┬───────┐
        │0x01 │ opcode │    payload     │ CRC-8 │
        └─────┴────────┴────────────────┴───────┘
          ver  op/status  17 bytes, zero-padded
```

| Offset | Size | Field | Notes |
|---|---|---|---|
| 0 | 1 | version | always `0x01`; frames with any other value are rejected |
| 1 | 1 | opcode (phone→device) or status/type (device→phone) | meaning depends on the characteristic |
| 2–18 | 17 | payload | unused bytes are `0x00` |
| 19 | 1 | CRC-8 | over bytes 1–18; see below |

A frame whose length is not 20, whose version is not 1, or whose CRC does not match must be discarded. The
original app discards silently (logging only); the library additionally raises a warning event.

### CRC-8

* Polynomial `0x07` (x⁸ + x² + x + 1), initial value `0x00`, no input/output reflection, no final XOR
  (the algorithm commonly called CRC-8/SMBUS).
* Computed over **bytes 1 through 18 inclusive** (that is, everything except the version byte and the CRC
  byte itself) of the 20-byte frame.
* Stored in byte 19.

The original code expresses this as a 16-bit shift register with `0x8380`/`0x8000` constants; that is an
unusual spelling of the same thing. It was checked against the table-driven standard algorithm on 20,000
random frames and agrees on all of them. **Confirmed.**

Reference implementation:

```kotlin
fun crc8(frame: ByteArray): Int {
    var crc = 0
    for (i in 1..frame.size - 2) {
        crc = crc xor (frame[i].toInt() and 0xFF)
        repeat(8) { crc = if (crc and 0x80 != 0) ((crc shl 1) xor 0x07) and 0xFF else (crc shl 1) and 0xFF }
    }
    return crc
}
```

Worked example. `RequestDeviceInfo` is version `01`, opcode `01`, 17 zero bytes: the CRC-8 of
`01 00 00 … 00` (bytes 1–18) is `0x2A`, giving

```
01 01 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 2a
```

## The 200-byte envelope

Used on `…26` (device → phone, sync data) and `…29` (phone → device, alerts).

```
 offset   0     1        2-3          4 ................ 195    196-197   198-199
        ┌─────┬────────┬────────┬───────────────────────┬─────────┬─────────┐
        │0x01 │  type  │ total  │ 6 fragments × 32 B    │  index  │ CRC-16  │
        └─────┴────────┴────────┴───────────────────────┴─────────┴─────────┘
```

The layout above is the **sync** envelope ([08](08-activity-sync.md)). The **alert** envelope reuses only the
first byte and the CRC position ([09](09-alerts.md)). In both, bytes 198–199 are the CRC-16 stored
little-endian (low byte first).

An envelope never travels in one piece. It is cut into **ten consecutive 20-byte chunks**, each one a
separate notification (device → phone) or write (phone → device). The receiver concatenates ten chunks to
re-form the 200 bytes. There is **no chunk header or sequence number**.

### CRC-16

* CRC-16/XMODEM: polynomial `0x1021`, initial value `0x0000`, most-significant-bit first, no reflection, no
  final XOR.
* Computed over **bytes 1 through 197 inclusive** of the 200-byte envelope: everything except the version
  byte and the two CRC bytes.
* Stored little-endian: low byte in byte 198, high byte in byte 199.

The lookup table in the original source is the standard 256-entry table for polynomial `0x1021`. **Confirmed.**

Check value: a 12-byte buffer whose bytes 1–9 are the ASCII digits `123456789` yields `0x31C3`, the standard
check value for CRC-16/XMODEM (the library's `crc16StandardCheckValue` test). Full envelope examples are in
[the appendix](appendix-test-vectors.md).

## Dates and times

A timestamp is **six BCD bytes**, in this order:

| Byte | Field | Range | Example for 2024-10-31 13:05:09 |
|---|---|---|---|
| 0 | year − 2000 | 00–99 | `24` |
| 1 | month | 01–12 | `10` |
| 2 | day | 01–31 | `31` |
| 3 | hour | 00–23 | `13` |
| 4 | minute | 00–59 | `05` |
| 5 | second | 00–59 | `09` |

Each byte is two decimal digits: high nibble = tens, low nibble = units. `0x59` means fifty-nine. A nibble
above 9 is invalid.

### No time zone

Neither the phone nor the device sends a zone with a timestamp (the one exception, the zone byte in
`SetTime`, is a configuration value for the device, see [07](07-settings.md#opcode-1-set-time)). The model
that makes the observed behaviour consistent is:

1. The phone sets the device clock to the phone's **local wall-clock time**.
2. The device stamps every ride with its own clock, i.e. in that same local time.
3. A timestamp read back from the device is therefore a wall-clock time in whatever zone the phone was in
   when the clock was last set.

The original app converted received timestamps using the phone's *current* default zone, which is wrong if the
phone travels between zones, or when daylight-saving time changes, after the clock was set. This library keeps
them as zoneless `DeviceDateTime` values and leaves the choice of zone to the application. **Inferred.**

### Possible binary-month variant

A comment in the original app (`RequestActivityData`) shows a disabled retry that, on sync error code 17,
re-sends the request with the month byte as a plain binary number instead of BCD. This only differs for
October, November and December (`0x0A`, `0x0B`, `0x0C` rather than `0x10`, `0x11`, `0x12`). It suggests some
firmware reports or expects binary months. The two encodings cannot collide (`0x0A`–`0x0C` are not valid BCD),
so this library *accepts both when parsing* a month and, during sync, retries a not-found request once with
a binary month. **Inferred; see [10](10-open-questions.md#binary-month).**

## Strings

Text (device name, alert title and message) is **UTF-8**, in a fixed-size, zero-padded field, with no length
byte and no terminator beyond the padding. When the text is longer than the field it is truncated; the library
truncates on a code-point boundary so a multi-byte character is never split. (The original app processed
UTF-16 code units, which split emoji and could skip a wide character yet keep adding narrow ones after it.)
