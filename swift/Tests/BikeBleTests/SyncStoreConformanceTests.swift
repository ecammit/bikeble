import XCTest
@testable import BikeBle

/// Proves the Swift `SyncStore` example in docs/guides/ios-quickstart.md compiles and is callable from Kotlin.
final class RideStore: NSObject, SyncStore {
    var summaries: [ActivitySummary] = []
    var samples: [DataSample] = []
    var downloaded: [DeviceDateTime] = []
    var unavailable: [DeviceDateTime] = []

    func saveSummaries(deviceId: String, summaries: [ActivitySummary]) async throws -> KotlinBoolean {
        self.summaries += summaries
        return KotlinBoolean(bool: true)
    }
    func undownloadedActivities(deviceId: String) async throws -> [ActivitySummary] { summaries }
    func saveSamples(deviceId: String, activityStop: DeviceDateTime, samples: [DataSample]) async throws -> KotlinBoolean {
        self.samples += samples
        return KotlinBoolean(bool: true)
    }
    func markDownloaded(deviceId: String, activityStop: DeviceDateTime) async throws {
        downloaded.append(activityStop)
    }
    func markDataUnavailable(deviceId: String, activityStop: DeviceDateTime) async throws {
        unavailable.append(activityStop)
    }
}

final class SyncStoreConformanceTests: XCTestCase {
    func testStoreRoundTripFromSwift() async throws {
        let store = RideStore()
        let stop = DeviceDateTime(year: 2024, month: 10, day: 31, hour: 13, minute: 5, second: 9)
        let ok = try await store.saveSummaries(deviceId: "aabbccddeeff", summaries: [])
        XCTAssertTrue(ok.boolValue)
        try await store.markDownloaded(deviceId: "aabbccddeeff", activityStop: stop)
        XCTAssertEqual(store.downloaded.count, 1)
        XCTAssertEqual(stop.toSortableLong(), 20241031130509)
    }

    func testConfigFactoryAndNoOpLoggerAreUsableFromSwift() {
        let config = BikeConfig.companion.defaults(deviceName: "Test")
        XCTAssertEqual(config.deviceName, "Test")
        XCTAssertEqual(config.commandTimeoutMillis, 5000)
        BikeLoggers.shared.none.log(level: .info, message: "no-op")
    }
}
