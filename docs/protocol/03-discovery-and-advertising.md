# 03 · Discovery and advertising

## What the device advertises

The device advertises **service data** (AD type `0x16`) under a 16-bit UUID that identifies its hardware
generation. This, rather than the primary service UUID or a device name, is what the original app scans for.

| Hardware generation | Service-data UUID | 128-bit form | Supported by original app |
|---|---|---|---|
| V0 | `CD10` | `0000cd10-0000-1000-8000-00805f9b34fb` | yes |
| V1 | `CD11` | `0000cd11-0000-1000-8000-00805f9b34fb` | yes (the only generation with tail-light UI) |
| V2 | `CD12` | `0000cd12-0000-1000-8000-00805f9b34fb` | yes |
| V3 | `CD13` | `0000cd13-0000-1000-8000-00805f9b34fb` | yes |
| V4 | `CD14` | `0000cd14-0000-1000-8000-00805f9b34fb` | **no**: not supported here; the official app drives it through the separate `605ACDxx` profile ([12](12-v4-profile-notes.md)) |

The service-data **payload** is at least six bytes. **The first six bytes are a per-unit identifier** (they
are very likely the device's Bluetooth address or a derivative of it, but this is not verified). Any bytes
after the sixth are ignored. **Confirmed** for the six-byte minimum and its use as an identifier;
**Unknown** what the remaining bytes, if any, contain.

## Scan filter

The original app uses Android's `CompanionDeviceManager` with one `BluetoothLeDeviceFilter` per generation,
each containing a `ScanFilter` with service data for that UUID and an **empty** data array, which acts as
"any payload". Equivalent filters on other stacks:

* **Android `BluetoothLeScanner`**: `ScanFilter.Builder().setServiceData(ParcelUuid(uuid), ByteArray(0))`,
  one filter per generation. This is what `AndroidBikeScanner` does.
* **iOS CoreBluetooth** cannot filter on service data at the OS level. Scan without a service filter and
  inspect `advertisementData[CBAdvertisementDataServiceDataKey]` (a dictionary of `CBUUID` → `Data`) in the
  discovery callback. This is what `CoreBluetoothCentral` does. Because the device does not advertise its
  primary service UUID, scanning *by service* (`scanForPeripherals(withServices:)`) would find nothing.

## Device identity

```
id = lowercase hex of serviceData[0..5]          e.g. "a4c13817b2f0"   (12 characters)
hardwareType = generation whose UUID carried the data
```

The original app uses this 12-character string as the database primary key for the device and keeps the
Bluetooth address separately (`address`). A client should do the same: **iOS never reveals the hardware
address**, so the service-data identifier is the only value available on both platforms. Use
`DeviceIdentity.fromServiceData` to compute it.

If an advertisement contains several matching entries, the first whose UUID maps to a known generation wins.

## Advertised name

The device may also advertise a local name; the original app displays `BluetoothDevice.getName()` and
falls back to nothing special. Its format is **Unknown** and not needed by the protocol.

## After discovery

Once a device has been chosen, connect to it and follow [04 · Pairing and bonding](04-pairing-and-bonding.md).
The hardware generation reported in the *device-info response* ([05](05-device-info.md)) should equal
the generation seen in the advertisement; the original app trusts the advertisement and ignores the
response field.
