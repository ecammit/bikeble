# Protocol overview

This directory documents the Bluetooth Low Energy protocol spoken by a family of cycling computers that were
sold under several brand names (SpeedForce, Mustang, Leopard, Leopard Pro, Giant custom editions) by a company
that no longer exists. The protocol was reverse engineered from the behaviour of a third-party Android app and
the original vendor app's traffic; no vendor documentation exists. Everything here is therefore a statement
about *what has been observed to work*, not about what the firmware promises.

## How to read the confidence tags

Every field in these documents carries one of three tags:

| Tag | Meaning |
|---|---|
| **Confirmed** | Implemented by the original app that shipped to real users, and exercised by them. The byte layout is known to work against real hardware. |
| **Inferred** | Implemented by the original app's code but never exercised (dead code), or deduced from comments in it. The layout is plausible, not proven. |
| **Unknown** | The bytes are known to exist but their meaning is not. |

Open questions that need an actual device to settle are collected in
[10-open-questions.md](10-open-questions.md), together with a checklist for settling them.

## Architecture in one picture

```mermaid
flowchart LR
    phone["Phone (GATT client)"]
    dev["Bike computer (GATT server)"]
    phone -->|"write w/o response: 0x23 settings"| dev
    phone -->|"write w/o response: 0x28 commands and acks"| dev
    phone -->|"write w/o response: 0x29 alert chunks"| dev
    dev -->|"notify: 0x24 command responses"| phone
    dev -->|"notify: 0x22 sensors (battery)"| phone
    dev -->|"notify: 0x26 bulk data sync"| phone
    dev -->|"notify: 0x20 realtime preview"| phone
```

The device is a GATT server exposing one custom primary service. The phone is the client and does all of:

1. **Discovery** by scanning for a vendor-specific *service-data* UUID ([03](03-discovery-and-advertising.md)).
2. **Pairing**: connect, send a fixed "client hello" string plus the phone's name, and let the operating
   system bond ([04](04-pairing-and-bonding.md)).
3. **Subscribing** to four notify characteristics, then asking for device info ([05](05-device-info.md)).
4. **Configuring** the device: clock, language, units, wheel size, tail-light, vibrate-to-wake
   ([07](07-settings.md)).
5. **Downloading recorded rides** with a request/acknowledge protocol over a 200-byte envelope format
   ([08](08-activity-sync.md)).
6. **Pushing alerts** (calls and texts) to show on the device screen ([09](09-alerts.md)).

## Message formats at a glance

| Used for | Size | Integrity | Characteristics |
|---|---|---|---|
| **Frame**: commands, settings, responses, sensor data | exactly 20 bytes | CRC-8 in byte 19 | `…28`, `…23`, `…24`, `…22` |
| **Envelope**: sync data from device; alerts to device | exactly 200 bytes, sent as ten 20-byte chunks | CRC-16 in bytes 198–199 | `…26`, `…29` |

Both start with a **version byte, always `0x01`**. Multi-byte integers are **little-endian**. Dates and times
are **binary-coded decimal**. Details: [02](02-framing-and-checksums.md).

## Design observations worth knowing

* **Everything is sized to the default ATT MTU of 23 bytes** (20 bytes of payload). The original app never
  negotiates a larger MTU, and neither should a client of this protocol.
* **Writes are all "write without response".** The protocol supplies its own acknowledgements where it
  needs them (the sync acks); settings writes are fire-and-forget and have no reply.
* **There is no sequence number at the chunk level.** A single lost or duplicated 20-byte notification
  during a sync shifts every later envelope; clients must resynchronise using the envelope header and CRC
  (see [08](08-activity-sync.md#resynchronisation)).
* **There is no application-level authentication.** The "client hello" string is the same for every device
  and every phone. Security comes only from the Bluetooth bond that the operating system establishes.
* **Time has no zone.** The phone sets the device's clock to the phone's *local* time and the device
  stamps rides in that same local time. Nothing in the data says which zone that was
  ([02](02-framing-and-checksums.md#dates-and-times)).

## Hardware generations

Devices advertise one of five service-data UUIDs, `0000CD10…CD14`, which this documentation calls hardware
generations V0–V4. This library supports V0–V3. V4 (the "S605") uses a different GATT layout under a second UUID
family (`605ACDxx-…`) and is deliberately **not supported**: the official app's handshake for it hands the unit the
user's cloud session token, profile and Wi-Fi password so it can talk to the vendor's servers. See
[12](12-v4-profile-notes.md).

## Map of this documentation

| Document | Contents |
|---|---|
| [01 GATT profile](01-gatt-profile.md) | Service, characteristics, descriptors, write types |
| [02 Framing and checksums](02-framing-and-checksums.md) | Frame/envelope layout, CRC-8, CRC-16, BCD, byte order |
| [03 Discovery](03-discovery-and-advertising.md) | Advertisement contents, hardware generations, device identity |
| [04 Pairing](04-pairing-and-bonding.md) | Connect/pair sequence, client hello, bonding |
| [05 Device info](05-device-info.md) | The 20-byte device-info response |
| [06 Commands](06-commands.md) | Command characteristic: opcodes and layouts |
| [07 Settings](07-settings.md) | Property characteristic: opcodes, enums, wheel-size table |
| [08 Activity sync](08-activity-sync.md) | Downloading rides: envelope, fragments, state machine, errors |
| [09 Alerts](09-alerts.md) | Showing call/text notifications on the device |
| [10 Open questions](10-open-questions.md) | What is not known, and how to find out |
| [11 Platform notes](11-platform-notes.md) | Android and iOS behaviours that affect a client |
| [12 V4 profile notes](12-v4-profile-notes.md) | The unsupported `605ACDxx` generation and why |
| [13 Route upload](13-route-upload.md) | Sending a route to the device: sequence, packets, header |
| [14 A-GPS update](14-ota-agps.md) | A-GPS age and data update, extended device info |
| [Appendix: test vectors](appendix-test-vectors.md) | Byte-exact examples for building a compatible implementation |
