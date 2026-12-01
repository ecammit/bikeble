# 11 · Platform notes

Behaviours of the operating systems that a client of this protocol has to cope with.

## Android

| Topic | Notes |
|---|---|
| Permissions | API 31+: `BLUETOOTH_CONNECT` to connect; `BLUETOOTH_SCAN` to scan with `BluetoothLeScanner` (not needed when the device is obtained from `CompanionDeviceManager`). API ≤ 30: `BLUETOOTH` and `BLUETOOTH_ADMIN` are install-time; scanning needs `ACCESS_FINE_LOCATION`. |
| Discovery without scanning | `CompanionDeviceManager.associate` with a `BluetoothLeDeviceFilter` per hardware generation (the original app's approach) shows a system chooser and needs no scan permission. Requires `android.software.companion_device_setup`. |
| `autoConnect` | `connectGatt(…, autoConnect = true)` makes the stack reconnect whenever the device is in range, at the cost of slower first connection. It keeps the `BluetoothGatt` object alive across drops: **hold on to it** and close it when finished. The original app discarded the returned object, leaking an auto-connect client in the Bluetooth stack after every foreground/background cycle. |
| Callback threads | GATT callbacks arrive on binder threads. Do no UI or database work in them. |
| API 33 | `writeCharacteristic(char, value, type)`, `writeDescriptor(desc, value)` and `onCharacteristicChanged(gatt, char, value)` replace the deprecated forms that mutated the characteristic. `AndroidGattTransport` supports both. |
| Bond state | Observable via `ACTION_BOND_STATE_CHANGED`. A receiver registered per pairing attempt and never unregistered on every outcome leaked in the original. |
| Background | The original app dropped the connection ~0.7 s after leaving the foreground. A multi-minute download therefore died when the screen turned off. Keep the connection in a foreground service of type `connectedDevice` (API 34+: `FOREGROUND_SERVICE_CONNECTED_DEVICE`; API 33+: `POST_NOTIFICATIONS` for the notification). |
| MTU | Do not request one; see [01](01-gatt-profile.md#mtu). |

## iOS

| Topic | Notes |
|---|---|
| Permission | `NSBluetoothAlwaysUsageDescription` in Info.plist; the first `CBCentralManager` creation prompts. |
| Identity | A peripheral's `identifier` is a per-phone UUID, not a hardware address. Use the six-byte service-data identifier ([03](03-discovery-and-advertising.md)) as the device key, and persist the peripheral `identifier` to reconnect (`retrievePeripherals(withIdentifiers:)`). |
| Scanning | `scanForPeripherals(withServices:)` cannot match service *data*. Scan with `nil` services and filter in the callback. Background scanning requires a service-UUID filter, so it is **not available** for this device. |
| Bonding | Not observable. The OS pairs on first access of an encrypted characteristic. See [04](04-pairing-and-bonding.md#ios). |
| Writes without response | Check `canSendWriteWithoutResponse` before every write, and wait for `peripheralIsReady(toSendWriteWithoutResponse:)` when it is false. Writing blindly drops data silently. `CoreBluetoothTransport` does this. This matters for the ten back-to-back chunks of an alert. |
| Connection | `connect` never times out and doubles as "connect when it appears". There is no `autoConnect` flag; reconnect from `didDisconnectPeripheral`. |
| State restoration | Not implemented; would be needed to receive a completed ride while the app is suspended. |
| Notify state | `setNotifyValue(true, for:)` completes through `didUpdateNotificationStateFor`; it can fail with an authentication error until pairing finishes. |

## Both

* The protocol is half-duplex in spirit: never issue a second GATT operation before the first completes.
* Treat the connection as unreliable. Clear any partial envelope on disconnect and re-subscribe after every
  reconnect; notification subscriptions are not preserved across connections on the device side.
