# iOS quick start

> The iOS transport compiles and the shared logic is tested, but it has **not yet been exercised against a
> real device**. Please report what you find.

## 1. Add the package

Build the framework (needs full Xcode) and add `swift/` as a local Swift package:

```bash
./scripts/build-xcframework.sh
```

Add `NSBluetoothAlwaysUsageDescription` to your Info.plist; iOS asks for permission the first time you create
a `CoreBluetoothCentral`.

## 2. Scan

```swift
import BikeBle

let central = CoreBluetoothCentral(logger: BikeLoggers.shared.none)   // keep a strong reference
// Observe central.state until it is .poweredOn, then:
for try await found in BikeBleFlow.throwingStream(central.scan(), of: DiscoveredDevice.self) {
    guard found.identity.isSupported else { continue }
    // found.identity.id is the stable per-device key; found.name is the advertised name
}
```

iOS cannot filter on advertised service *data*, so the scan is unfiltered and the library filters. Background
scanning is therefore unavailable for these devices.

## 3. Connect

```swift
let transport = central.transport(device: found)
// or later, from a stored id: central.transport(peripheralIdentifier: savedPeripheralId)

let bike = BikeComputer.companion.create(
    deviceId: found.identity.id, transport: transport, store: myStore,
    config: BikeConfig.companion.defaults(deviceName: UIDevice.current.name))
bike.start(isKnownDevice: previouslyPaired)

Task { for await s in bike.stateUpdates { print(s.phase) } }
```

Save `(identity.id, (transport as! CoreBluetoothTransport).peripheralIdentifier)` after the first successful
connection; pass `isKnownDevice: true` on later launches so the pairing messages are not repeated. iOS does not
reveal the bond state, so you decide.

## 4. Use it

Kotlin `suspend` functions are `async throws` in Swift:

```swift
try await bike.awaitReady(timeoutMillis: 90_000)
try await bike.syncClock()
for try await p in bike.syncUpdates() { print(p) }
```

Kotlin default arguments are **not** visible from Swift, so pass every parameter, or use the Kotlin
`companion.create` helper. `BikeBleFlow.stream` / `throwingStream` turn any Kotlin `Flow` into an
`AsyncStream`.

## 5. Implement `SyncStore`

See [sync-store.md](sync-store.md) for the rules. Kotlin `suspend` requirements are exported as completion-handler
methods, and Swift lets you conform with `async throws` implementations:

```swift
final class RideStore: NSObject, SyncStore {
    func saveSummaries(deviceId: String, summaries: [ActivitySummary]) async throws -> KotlinBoolean {
        try await db.insertNewRides(summaries, device: deviceId)   // never reset a ride you already have
        return KotlinBoolean(bool: true)
    }
    func undownloadedActivities(deviceId: String) async throws -> [ActivitySummary] {
        try await db.ridesNeedingSamples(device: deviceId)
    }
    func saveSamples(deviceId: String, activityStop: DeviceDateTime, samples: [DataSample]) async throws -> KotlinBoolean {
        try await db.upsertSamples(samples, ride: activityStop.toSortableLong(), device: deviceId)  // idempotent
        return KotlinBoolean(bool: true)
    }
    func markDownloaded(deviceId: String, activityStop: DeviceDateTime) async throws {
        try await db.markDownloaded(device: deviceId, ride: activityStop.toSortableLong())
    }
    func markDataUnavailable(deviceId: String, activityStop: DeviceDateTime) async throws {
        try await db.markPurged(device: deviceId, ride: activityStop.toSortableLong())  // never ask for it again
    }
}
```

Throwing from any of these aborts the sync (`StoreException`) without acknowledging the data to the device.

## Running the package's tests

```bash
export DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer
cd swift
xcodebuild test -scheme BikeBle -sdk iphonesimulator -destination 'id=<simulator UDID>'
```

(`xcodebuild` cannot resolve a destination by *name* for a pure package scheme; use `xcrun simctl list` to
find the UDID.)
