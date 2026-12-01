# bikeble

A Kotlin Multiplatform library (Android + iOS) for talking to a family of Bluetooth Low Energy cycling
computers (sold as SpeedForce, Mustang, Leopard, Leopard Pro and Giant custom editions) whose manufacturer no
longer exists, **plus the first written documentation of their BLE protocol.**

* Pair with a device, read its configuration, set its clock, language, units, wheel size and tail-light.
* Download recorded rides: summaries, then GPS/speed/cadence/heart-rate samples, with integrity checks.
* Push call/text alerts to the device screen (experimental).
* One shared, tested protocol implementation; a thin BLE transport per platform.

> **Status: 0.1, pre-release.** The Android path has been run end to end against a real "Leopard Pro"
> (discovery, connection, device info, battery, a 47-envelope ride download, a no-new-rides sync): see
> [docs/protocol/10-open-questions.md](docs/protocol/10-open-questions.md) for what that settled. Fields not yet seen on
> hardware are labelled in [docs/protocol](docs/protocol/00-overview.md) together with a validation checklist. The iOS transport compiles and
> its shared logic is tested, but it has not yet been run against hardware.

## Modules and targets

| Target | Contents |
|---|---|
| `commonMain` | Protocol codec, `BikeComputer` session, models, transport/store interfaces. No platform imports. |
| `androidMain` | `AndroidGattTransport` (`BluetoothGatt`), `AndroidBikeScanner`. minSdk 26. |
| `iosMain` | `CoreBluetoothCentral`, `CoreBluetoothTransport`. Built as `BikeBleCore.xcframework`. |
| `jvmMain` | Codec and session only (no BLE), for offline tools such as capture analysers. |
| `swift/` | Swift package wrapping the XCFramework with `AsyncStream` helpers. |

## Quick look

```kotlin
val transport = AndroidGattTransport(context, bluetoothDevice)
val bike = BikeComputer(deviceId = "a4c13817b2f0", transport, store = myStore,
                        config = BikeConfig(deviceName = "My Phone"))
bike.start(isKnownDevice = false)

bike.state.collect { s -> println("${s.phase} battery=${s.battery?.percent} fw=${s.info?.firmwareString}") }

bike.awaitReady()
bike.syncClock()
bike.applySettings(DeviceSettings(distanceUnit = DistanceUnit.MILES))
bike.sync().collect { progress -> println(progress) }
```

```swift
let central = CoreBluetoothCentral(logger: BikeLoggers.shared.none)
// … scan, then:
let bike = BikeComputer.companion.create(deviceId: id, transport: central.transport(device: found), store: store, config: BikeConfig.companion.defaults(deviceName: UIDevice.current.name))
bike.start(isKnownDevice: false)
for await state in bike.stateUpdates { print(state.phase) }
```

Full walkthroughs: [Android](docs/guides/android-quickstart.md) · [iOS](docs/guides/ios-quickstart.md) ·
[implementing `SyncStore`](docs/guides/sync-store.md) · [writing another transport](docs/guides/writing-a-transport.md) ·
[capturing traffic](docs/guides/capturing-traffic.md).

## What you must provide

* **Persistence**: implement [`SyncStore`](bikeble/src/commonMain/kotlin/org/bikeble/store/SyncStore.kt). The
  library never touches storage itself.
* **Discovery UI**: either Android's `CompanionDeviceManager` (no scan permission needed), or the supplied
  scanners.
* **Permissions**: see [11 · Platform notes](docs/protocol/11-platform-notes.md).

## Building

Requirements: JDK 17+, the Android SDK (`local.properties` with `sdk.dir`, or `ANDROID_HOME`) and, for iOS
targets, full Xcode.

```bash
export DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer   # if xcode-select points at the CLT
./gradlew :bikeble:jvmTest :bikeble:testAndroidHostTest :bikeble:iosSimulatorArm64Test
./scripts/build-xcframework.sh                                    # then use swift/ as a Swift package
```

## Protocol documentation

Start at [docs/protocol/00-overview.md](docs/protocol/00-overview.md). It documents: the GATT profile,
frame/envelope formats and checksums, discovery, pairing, every command and setting, the activity-sync state
machine, alerts, what is still unknown, and byte-exact test vectors. If you can capture traffic from a real
device, please read [CONTRIBUTING.md](CONTRIBUTING.md).

## Legal

Apache-2.0 (see [LICENSE](LICENSE) and [NOTICE](NOTICE)). Brand names appear only to identify compatible
hardware; this project is not affiliated with or endorsed by any manufacturer or brand owner. The protocol was
reverse engineered for interoperability with discontinued hardware.
