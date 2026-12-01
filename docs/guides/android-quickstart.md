# Android quick start

## 1. Dependencies and permissions

Add the library (composite build while unpublished):

```kotlin
// settings.gradle.kts
includeBuild("../bikeble")
// app/build.gradle.kts
dependencies { implementation("org.bikeble:bikeble") }
```

Manifest:

```xml
<uses-feature android:name="android.hardware.bluetooth_le" android:required="false" />
<uses-permission android:name="android.permission.BLUETOOTH_CONNECT" />          <!-- API 31+ -->
<uses-permission android:name="android.permission.BLUETOOTH" android:maxSdkVersion="30" />
<!-- Only if you scan yourself with AndroidBikeScanner: -->
<uses-permission android:name="android.permission.BLUETOOTH_SCAN" android:usesPermissionFlags="neverForLocation" />
<uses-permission android:name="android.permission.ACCESS_FINE_LOCATION" android:maxSdkVersion="30" />
```

Request `BLUETOOTH_CONNECT` (and `BLUETOOTH_SCAN` if scanning) at runtime with the Activity Result API.
`AndroidGattTransport.connect()` throws `BlePermissionException` if it is missing.

## 2. Find the device

**Option A — CompanionDeviceManager** (no scan permission, system chooser). Build one
`BluetoothLeDeviceFilter` per `HardwareType` whose `ScanFilter` has `setServiceData(ParcelUuid(UUID.fromString(hw.advertisedUuid)), ByteArray(0))`.
From the association result (`ScanResult`), `AndroidBikeScanner.identityOf(scanResult)` yields the
`DeviceIdentity` (`id`, `hardwareType`) and `scanResult.device` is the `BluetoothDevice`.

**Option B — scan**: `AndroidBikeScanner(context).scan().collect { found -> … found.identity, found.platformHandle as BluetoothDevice }`.

Reject `identity.isSupported == false` (hardware generation V4).

## 3. Connect

```kotlin
val transport = AndroidGattTransport(context, device)           // autoConnect = true
val bike = BikeComputer(identity.id, transport, store, BikeConfig(deviceName = Build.MODEL))
bike.start(isKnownDevice = alreadyPairedBefore)                 // ignored on Android: the OS bond state decides
bike.awaitReady()
```

* The first connection shows the system pairing dialog. `state.phase` goes
  `CONNECTING → PAIRING → INITIALIZING → READY`.
* After an unexpected drop the phase returns to `CONNECTING` and the session re-initialises by itself.
* Keep the `BikeComputer` alive as long as you want the connection. Call `close()` to release the GATT client.

## 4. Use it

```kotlin
bike.syncClock()
bike.applySettings(DeviceSettings(language = DisplayLanguage.ENGLISH, wheelCode = 0x8A))
bike.sendAlert(AlertType.TEXT, "Alice", "Running late")

bike.sync().collect { p ->
    when (p) {
        is SyncProgress.Planned -> total = p.total
        is SyncProgress.ActivityProgress -> update(p.envelopesDone, p.envelopesTotal)
        is SyncProgress.Finished -> done(p.downloaded, p.failed)
        else -> Unit
    }
}
```

`sync()` throws on link loss, a silent device (`BikeTimeoutException`) or a storage failure
(`StoreException`); per-ride problems arrive as `SyncProgress.ActivityFailed` and the ride is retried
next time. See [implementing SyncStore](sync-store.md).

## 5. Run it in the background

A sync can take minutes, and Android will cut the connection soon after your app leaves the foreground.
Run the `BikeComputer` from a foreground service of type `connectedDevice`
(`FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`, and `POST_NOTIFICATIONS` for its notification).
The library has no Android service of its own; it is just coroutines.

## Threading

All public functions are safe from any thread. Flows emit on a background dispatcher; collect from
`repeatOnLifecycle` and update UI on the main thread. `BikeConfig.logger` lets you route diagnostics to Logcat.
