# 09 · Alerts

> **Status: Confirmed in the official app, not yet on hardware.** The third-party app this library was first
> extracted from never called its alert code, but the *official* SpeedX app v3.0.0 does: an Android
> `NotificationListenerService` forwards phone-call and app notifications, and the layout and sequence below match what
> it sends. It has not been tried on a device with this library.

An alert shows a short notification on the device screen (a call or a text message).

## Sequence

```mermaid
sequenceDiagram
    participant P as Phone
    participant D as Device
    P->>D: write 0x28: AlertRequest (opcode 13)
    Note over P,D: no answer is awaited
    P->>D: write 0x29: chunk 1 of 10
    P->>D: write 0x29: chunks 2 to 9
    P->>D: write 0x29: chunk 10 of 10
```

## Alert envelope (200 bytes, characteristic `…29`)

| Offset | Size | Field |
|---|---|---|
| 0 | 1 | version `01` |
| 1 | 1 | type: `0` = incoming call (title is the caller), `1` = any other app's notification, `2` = the call ended (sent when the phone's in-call notification is removed) |
| 2–17 | 16 | title, UTF-8, zero padded (caller name or sender) |
| 18–197 | 180 | message, UTF-8, zero padded |
| 198–199 | 2 | CRC-16 over bytes 1–197, little-endian ([02](02-framing-and-checksums.md#crc-16)) |

The 200 bytes are written as **ten consecutive 20-byte writes** to `…29`, in order, each written without
response. An example envelope with its chunks is in [the appendix](appendix-test-vectors.md).

## What went wrong in the original

* `executeCommand` removed only the *first* chunk from the command's chunk list, so only the first 20 bytes
  were ever written. The alert path was therefore broken even if the rest was right.
* The alert request waits for a status-9 response that the code never handled, which would have stalled the
  command queue permanently.

The official app writes the request and then immediately the ten chunks (about 15 ms apart); it never waits for a
reply. This library does the same. **Status 9 is not an acknowledgement**: with byte 2 = `1` it is the *device*
asking the phone to hang up the current call (see [06](06-commands.md)); the library reports it as
`BikeEvent.HangUpRequested`.

The official app skips Android's own, system UI and MIUI notifications, truncates the title to 16 bytes and the
text to 180, and only sends alerts while its "message notifications" preference is on.

## Unknowns

* Whether the device needs the alert request first, and what status-9 contains.
* Whether the device expects any pacing between chunks (the library writes them back to back, subject to the
  platform's write-queue flow control).
* Whether other alert types exist, and how long the device displays one.
* What the device does on a title or message that is not valid UTF-8 or contains characters its font lacks.
