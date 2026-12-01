# 04 · Pairing and bonding

## Summary

Pairing has two parts that happen at the same time and are easy to conflate:

1. **Application-level hello.** The phone writes a fixed "client hello" frame and its own name to the
   device. This is *not* a secret or a key: it is the same ten ASCII characters for every phone and every
   device. **Confirmed.**
2. **Operating-system bonding.** The device (or the first protected GATT access) triggers the OS to bond
   with it: the OS shows its pairing prompt, exchanges keys, and records a bond. All real security comes
   from this step. **Confirmed that it happens**; exactly what triggers it is **Unknown**
   ([10](10-open-questions.md#bond-trigger)).

## Sequence

```mermaid
sequenceDiagram
    autonumber
    participant P as Phone
    participant D as Device
    P->>D: connect (autoConnect), discover services
    Note over P: bond state is NONE, so pairing is needed
    P->>D: write 0x28: ClientHello (opcode 12)
    P->>D: write 0x23: SetDeviceName (opcode 10)
    D-->>P: (OS pairing dialog / key exchange)
    Note over P,D: bond state NONE, BONDING, BONDED
    P->>D: subscribe 0x24, 0x26, 0x20, 0x22
    P->>D: write 0x28: RequestDeviceInfo (opcode 1)
    D-->>P: notify 0x24: DeviceInfo (status 1)
```

For a device that is **already bonded**, steps 3–5 are skipped: the phone reconnects, discovers services,
subscribes, and requests device info.

## Observed on a real device

A phone that was *already bonded* to the device (from the original app) needed **no client hello and no name write**: the
library connected, subscribed, requested device info and was ready within about a second. The hello is therefore only for
a first-time pairing, and what triggers the OS bond itself is still not known (the bond already existed).

## Client hello (opcode 12 on `…28`)

A normal 20-byte command frame:

| Offset | Value |
|---|---|
| 0 | `01` |
| 1 | `0c` (12) |
| 2–11 | ASCII `0Yxa8Wxp!X` (10 bytes) |
| 12–18 | `00` padding (the field is 17 bytes wide) |
| 19 | CRC-8 |

Complete example, with its CRC: `01 0c 30 59 78 61 38 57 78 70 21 58 00 00 00 00 00 00 00 83`.

The string was taken from the original app's source. It is the same for every device. Because it is a
protocol constant rather than a credential, this library embeds it (`Commands.CLIENT_HELLO_TEXT`).
It is sent on the **command** characteristic; do not confuse it with opcode 12 on the **property**
characteristic, which is "set distance unit" ([07](07-settings.md)).

There is **no explicit response** to the hello. The original app held its command queue until the OS
reported `BOND_BONDED`, then released it.

## Set device name (opcode 10 on `…23`)

Sent immediately after the hello. Tells the device what to call this phone.

| Offset | Value |
|---|---|
| 1 | `0a` (10) |
| 2–17 | phone name, UTF-8, at most 16 bytes, zero padded |

The original app takes the name from Android's `Settings.Global.DEVICE_NAME`. If that setting was unset it
dereferenced null inside a background task, silently aborting pairing and leaving the queue deadlocked.
`BikeConfig.deviceName` replaces it; choose anything non-empty.

## Bond handling

### Android

* The bond state is observable: `BluetoothDevice.getBondState()` and the `ACTION_BOND_STATE_CHANGED`
  broadcast (`BOND_NONE` → `BOND_BONDING` → `BOND_BONDED`).
* The original app does **not** call `createBond()`. It sends hello + name and waits; the OS prompt
  appears on its own. After `BOND_BONDED` it starts its normal start-up. After a fall back to `BOND_NONE`
  (user declined, or timeout) it forgets the device.
* `AndroidGattTransport` reproduces this by default and has an opt-in flag, `createBondExplicitly`, for a
  device that does not trigger bonding itself.

### iOS

* CoreBluetooth does **not** expose the bond state at all. The OS starts pairing the first time the app
  touches a characteristic that requires encryption, and shows its own dialog.
* The library's iOS transport therefore reports `BondState.UNKNOWN`. Whether the hello must be sent is
  decided by the app: pass `isKnownDevice = false` the first time and `true` afterwards.
* A sign that pairing did not complete is that the device-info request is never answered. The library retries
  it (default 3 × 5 s) and then reports `Phase.FAILED`.

## Failure modes seen or inferred

| Situation | Original app | This library |
|---|---|---|
| User rejects the pairing dialog | `BOND_NONE` received; device removed | `PairingFailedException("…rejected")` |
| No bond change for a long time | waits forever | `PairingFailedException("…timed out")` after 60 s (configurable) |
| Hello written but device never answers device-info | queue stalled | `BikeTimeoutException` after 3 attempts; `Phase.FAILED`; `reinitialize()` retries |
| Link drops during pairing | state not reset | in-flight work cancelled, state reset |
