// Modified for Mando from vmd1/gossip.
import XCTest
@testable import Mando

final class DeviceMirroringRowsTests: XCTestCase {
    private func device(_ id: String, _ name: String, _ type: DeviceType) -> TrustedDevice {
        TrustedDevice(deviceId: id, publicKeyBase64: "k", deviceName: name, deviceType: type, addedAt: Date(), signingPublicKeyBase64: nil)
    }

    func testListsOnlyMirrorableDevicesConnectedFirstThenByName() {
        let devices = [device("mac", "Other Mac", .mac), device("t", "Tablet", .androidTablet),
                       device("p", "Pixel", .androidPhone), device("a", "Alpha", .androidPhone)]
        let rows = DeviceMirroringRows.rows(devices: devices, connectedIds: ["t"], batteries: ["t": BatteryState(level: 50, isCharging: false)])
        XCTAssertEqual(rows.map(\.id), ["t", "a", "p"])   // Mac excluded; connected tablet first; then Alpha, Pixel
        XCTAssertEqual(rows.first?.battery, BatteryState(level: 50, isCharging: false))
        XCTAssertEqual(rows.map(\.isConnected), [true, false, false])
    }

    func testEmptyWhenNothingIsPaired() {
        XCTAssertTrue(DeviceMirroringRows.rows(devices: [], connectedIds: [], batteries: [:]).isEmpty)
    }
}

final class DeviceConnectivityTests: XCTestCase {
    func testDirectBeatsMeshBeatsNone() {
        XCTAssertEqual(DeviceConnectivity.classify("a", directIds: ["a"], meshIds: ["a"]), .direct)
        XCTAssertEqual(DeviceConnectivity.classify("b", directIds: ["a"], meshIds: ["b"]), .mesh)
        XCTAssertEqual(DeviceConnectivity.classify("c", directIds: ["a"], meshIds: ["b"]), .none)
    }

    func testMeshReachableIsHeardRecentlyNotDirectAndNotUs() {
        let now = Date(timeIntervalSince1970: 1_000_000)
        let heard: [String: Date] = [
            "fresh": now.addingTimeInterval(-10), "stale": now.addingTimeInterval(-DeviceConnectivity.meshTTL - 1),
            "direct": now.addingTimeInterval(-5), "me": now.addingTimeInterval(-1), "edge": now.addingTimeInterval(-DeviceConnectivity.meshTTL + 1)
        ]
        XCTAssertEqual(DeviceConnectivity.meshReachable(lastHeard: heard, directIds: ["direct"], selfId: "me", now: now), ["fresh", "edge"])
    }

    func testMirrorRowsSortDirectThenMeshThenOffline() {
        func dev(_ id: String) -> TrustedDevice { TrustedDevice(deviceId: id, publicKeyBase64: "k", deviceName: id, deviceType: .androidPhone, addedAt: Date()) }
        let rows = DeviceMirroringRows.rows(devices: [dev("c-off"), dev("b-mesh"), dev("a-direct")],
                                            connectedIds: ["a-direct"], meshIds: ["b-mesh"], batteries: [:])
        XCTAssertEqual(rows.map(\.id), ["a-direct", "b-mesh", "c-off"])
        XCTAssertEqual(rows.map(\.isConnected), [true, false, false])   // only a direct connection can mirror
    }
}
