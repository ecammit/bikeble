# 01 · GATT profile

## Service and characteristics

All UUIDs share one 128-bit base. Only the two hex digits after `0751CD` vary:

```
0751CDxx-A473-4EA1-B985-38F488DE94DC
```

| `xx` | Name (this library) | Direction | Property used | Payload | Confidence |
|---|---|---|---|---|---|
| `10` | **Service** | – | – | – | Confirmed |
| `20` | `REALTIME_PREVIEW` | device → phone | notify | not decoded | Confirmed (exists, subscribed); content **Unknown** |
| `22` | `SENSOR` | device → phone | notify | 20-byte frame, CRC-8 | Confirmed |
| `23` | `PROPERTY_WRITE` | phone → device | write without response | 20-byte frame, CRC-8 | Confirmed |
| `24` | `COMMAND_RESPONSE` | device → phone | notify | 20-byte frame, CRC-8 | Confirmed |
| `26` | `DATA_SYNC` | device → phone | notify | 20-byte chunks of a 200-byte envelope | Confirmed |
| `27` | `ROUTE_OTA_WRITE` | phone → device | write without response | route/firmware upload | declared in the original app, never used; **Unknown** |
| `28` | `COMMAND_WRITE` | phone → device | write without response | 20-byte frame, CRC-8 | Confirmed |
| `29` | `MESSAGE_WRITE` | phone → device | write without response | 200-byte envelope as ten 20-byte writes | **Inferred** (alerts were never wired to the UI) |

The names `COMMAND_RESPONSE`, `PROPERTY_WRITE` and so on come from the original app's constants
(`CHARACTERISTIC_COMMAND_RESPONSE_NOTIFICATION`, `CHARACTERISTIC_PROPERTY_WRITE`…).

## Descriptors

Each notify characteristic carries the standard **Client Characteristic Configuration Descriptor**,
`00002902-0000-1000-8000-00805f9b34fb`. Notifications are enabled by writing **`01 00`** (notify, not
indicate). On Android this must be paired with a local `setCharacteristicNotification(char, true)`;
CoreBluetooth does both in `setNotifyValue(true, for:)`.

## Write type

The original app sets `WRITE_TYPE_NO_RESPONSE` on **every** characteristic write and never uses
write-with-response. Whether the device would also accept acknowledged writes is **Unknown**; there is no
reason to try.

## MTU

The original app never calls `requestMtu`, so the link runs at the default ATT MTU of 23 bytes: 20 bytes
of payload per write or notification. The protocol's 20-byte frames and 20-byte envelope chunks are sized to
this. A client **should not negotiate a larger MTU**: a larger MTU would not change the frame sizes, and
whether the firmware tolerates it is untested.

## Subscription order

After connecting (and pairing, if needed) the original app enables notifications in this order, one write at a
time, each waiting for the previous descriptor write to complete:

1. `…24` command responses
2. `…26` data sync
3. `…20` realtime preview
4. `…22` sensor

Then it requests device info ([05](05-device-info.md)). Whether the order matters is **Unknown**; keeping it
costs nothing. The realtime-preview characteristic is subscribed but its notifications are only logged, never
decoded; the library follows suit because the device may expect the subscription.

## Operation serialisation

GATT allows only one outstanding operation at a time. The original app guarded this with a semaphore that was
released from the write callbacks (`onCharacteristicWrite`, `onDescriptorWrite`) *without looking at the
status*, and acquired but never released on several error paths, so one failed write would block all later
traffic forever. A conforming client should: serialise operations, check each completion status, and apply a
timeout (the library uses 5 s) in case a callback never arrives.

## The V2 profile that was never used

Commented-out code in the original app defines a second UUID family, `605ACDxx-A473-4EA1-B985-38F488DE94DC`:

| `xx` | Name in original source |
|---|---|
| `50` | service (and, apparently by mistake, also the property-write characteristic) |
| `51` | command write |
| `52` | command response (notify) |
| `53` | route/OTA write |
| `54` | config notify (notify) |
| `55` | notify (notify) |

This profile is the one the official app uses for **V4** units (the "S605"); it is not used by V0–V3 and not
supported by this library. What is known from the official app is summarised in [12](12-v4-profile-notes.md).
