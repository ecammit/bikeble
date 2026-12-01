import XCTest
@testable import BikeBle

/// Smoke tests that the Kotlin core links and behaves identically when called from Swift.
final class ProtocolTests: XCTestCase {
    private func hex(_ bytes: KotlinByteArray) -> String {
        (0..<Int(bytes.size)).map { String(format: "%02x", UInt8(bitPattern: bytes.get(index: Int32($0)))) }.joined()
    }

    func testRequestDeviceInfoFrameMatchesGolden() {
        let message = Commands.shared.requestDeviceInfo()
        XCTAssertEqual(message.frames.count, 1)
        XCTAssertEqual(hex(message.frames[0]), "010100000000000000000000000000000000002a")
    }

    func testClientHelloFrameMatchesGolden() {
        let message = Commands.shared.clientHello()
        XCTAssertEqual(hex(message.frames[0]), "010c305978613857787021580000000000000083")
    }

    func testBcdRoundTrip() {
        XCTAssertEqual(Bcd.shared.decode(b: Bcd.shared.encode(value: 59)), 59)
    }

    func testDeviceIdentityFromServiceData() {
        let payload = KotlinByteArray(size: 6)
        for i in 0..<6 { payload.set(index: Int32(i), value: Int8(i + 1)) }
        let identity = DeviceIdentity.companion.fromServiceData(serviceData: ["cd11": payload])
        XCTAssertEqual(identity?.id, "010203040506")
        XCTAssertEqual(identity?.hardwareType, HardwareType.v1)
    }
}
