# Writing a transport

A [`BleTransport`](../../bikeble/src/commonMain/kotlin/org/bikeble/transport/BleTransport.kt) is the library's only
contact with a Bluetooth stack. Implement it to support another platform (desktop, a BLE library such as
Kable, a simulator).

Required behaviour:

1. **`linkState`** reports `CONNECTED` only once services are discovered and the bike-computer service
   (`GattProfile.SERVICE`) with its characteristics is present. After an unexpected drop it must return to
   `CONNECTING` (if you auto-reconnect) or `DISCONNECTED`, and later become `CONNECTED` again; the session
   re-initialises on every transition to `CONNECTED`.
2. **`bondState`** is `UNKNOWN` if the platform cannot tell. Otherwise track `NONE → BONDING → BONDED`.
3. **`notifications`** is a hot flow that emits the raw bytes from every subscribed characteristic, in
   arrival order, never dropping under normal load (`MutableSharedFlow(extraBufferCapacity = 1024)`).
4. **`enableNotifications`** writes the CCCD `01 00` (and, where required, the local enable) and returns when done.
5. **`write`** is *write without response* of at most 20 bytes, serialised with every other operation, and
   returns once the platform has accepted the data. Respect platform flow control (iOS
   `canSendWriteWithoutResponse`).
6. Every operation fails with a `BikeException` subclass (`NotConnectedException`, `GattException`,
   `BikeTimeoutException`, `BlePermissionException`) instead of hanging. **Give each operation its own timeout.**
7. `connect()` returns immediately and is idempotent; `disconnect()` stops reconnecting; `close()` frees everything.

Test your transport with the protocol's own end-to-end suite by running `SessionTest`'s scenarios against it
(use `FakeBike` in `commonTest` as the reference for how the device side behaves).
