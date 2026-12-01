# Changelog

## 0.1.0 (unreleased)

First extraction from the SmartBikeTool Android app.

* Kotlin Multiplatform library for Android and iOS (plus JVM, for offline tooling and tests).
* Pure-Kotlin protocol codec: CRC-8/CRC-16, BCD, every command and settings builder, device-info, sensor
  and sync parsers, envelope reassembly with resynchronisation.
* `BikeComputer` session: pairing, subscription, device info, settings, alerts, activity sync with
  timeouts, integrity checks and typed errors.
* Android (`BluetoothGatt`) and iOS (CoreBluetooth) transports and scanners.
* Protocol documentation under `docs/protocol`.

Validated on a real device (Android 16, "Leopard Pro" V1): discovery, device info, battery, and a full ride download.
Purged-ride support: when the device lists a ride but has no data points for it, the library reports `ActivityDataUnavailable` and calls
`SyncStore.markDataUnavailable` instead of retrying or failing (new abstract method on `SyncStore`).

Setting writes (time, vibrate-to-wake, tail-light, distance unit, language) were also verified and reverted on the device.
That settled the sync-finished layout (result in byte 3: 0 success, 2 nothing new), the units (metres, seconds, m/s), the coordinate sign and no-fix encoding, the
fragment CRC and the fragment types; see `docs/protocol/10-open-questions.md`.

Bugs fixed relative to the app's original BLE code are listed in `docs/protocol/08-activity-sync.md`
and `docs/protocol/09-alerts.md` ("Differences from the original app").

## Unreleased

Aligned with the official SpeedX app (v3.0.0, decompiled):

* **Fixed:** the firmware version is BCD (`01 00 15` is 1.0.15, not 1.0.21); the maximum heart rate uses opcode 14 (u16) and
  opcode 11 (one byte), not a two-byte opcode 11; alerts no longer wait for status 9, which is the device asking the phone
  to hang up a call.
* **Added:** parsing of statuses 2, 4, 6, 7 and 9; `BikeComputer.readExtendedInfo()`, `readAgpsInfo()`, `uploadRoute()` and
  `updateAgps()` (a transfer over the route/OTA characteristic with timeouts and resend); `RouteCodec`, `Ota`; `BikeEvent.HangUpRequested`;
  `BikeConfig.transferIdleTimeoutMillis`.
* Docs 12-14 (V4 notes, route upload, A-GPS); V4 stays unsupported by design.
* Transfers to the device announce themselves again when the device goes quiet or reports a timeout (`TransferProgress.Retrying`, `BikeConfig.transferRetryAfterMillis`, `transferMaxRetries`), instead of failing at the first 15 s of silence.
* Before a transfer the library now asks for the extended info, A-GPS age and OTA info (as the official app does on connecting); `readOtaInfo()`; the OTA info envelope (type 3) is no longer dropped; the A-GPS header carries the time at offset 8 as well as 508.
* **Fixed:** the 512-byte header of A-GPS and route transfers is little-endian (a capture of the official app showed it; it was written big-endian and the unit silently discarded the data). The A-GPS time is written only at offset 508.
* Removed the experimental `RouteVariant` switches (every variation tried on hardware gave the same result as the official app's image, which `RouteCodec.encode` now reproduces). Route and A-GPS transfers are confirmed against captures of the official app.
* `RouteData.waypoints` (up to `RouteCodec.MAX_WAYPOINTS` = 48, default start and destination) written to the route header.
* Warning: on a real unit (firmware 1.0.15) routes with 10 or 48 waypoints crashed it; leave `RouteData.waypoints` at its default of two.
