// Modified for Mando from vmd1/gossip.
import XCTest
@testable import Mando
import GossipCoreKit

final class RelayEndpointPolicyTests: XCTestCase {
    private func origin(_ text: String, insecure: Bool = false) -> String? {
        if case .success(let value) = RelayEndpointPolicy.normalizeOrigin(text, allowInsecureLoopback: insecure) { return value }
        return nil
    }

    func testAcceptsWssAndNormalizes() {
        XCTAssertEqual(origin("wss://Relay.Example.com"), "wss://relay.example.com")
        XCTAssertEqual(origin(" wss://relay.example.com/ "), "wss://relay.example.com")
        XCTAssertEqual(origin("wss://relay.example.com/connect"), "wss://relay.example.com")
        XCTAssertEqual(origin("wss://relay.example.com:8443"), "wss://relay.example.com:8443")
        XCTAssertEqual(origin("wss://[2001:db8::1]:8443/connect"), "wss://[2001:db8::1]:8443")
    }

    func testRejectsInsecureOrMalformedAddresses() {
        for bad in ["", "relay.example.com", "https://relay.example.com", "ws://relay.example.com", "ws://192.168.1.5:8080",
                    "wss://user:pw@relay.example.com", "wss://relay.example.com/other", "wss://relay.example.com?token=1",
                    "wss://relay.example.com#x", "wss://", "wss://relay.example.com:0", "wss://relay.example.com:99999",
                    "wss://relay.example.com:9999999999999999999999999", "wss://bad%2Fpath"] {
            XCTAssertNil(origin(bad), bad)
        }
        XCTAssertEqual(RelayEndpointPolicy.normalizeOrigin("ws://relay.example.com"), .failure(.insecureScheme))
        XCTAssertEqual(RelayEndpointPolicy.normalizeOrigin("wss://u:p@relay.example.com"), .failure(.credentialsNotAllowed))
    }

    func testPlainWsIsOnlyForLoopbackAndOnlyWhenAllowed() {
        XCTAssertNil(origin("ws://127.0.0.1:8080"), "release behaviour")
        XCTAssertEqual(origin("ws://127.0.0.1:8080", insecure: true), "ws://127.0.0.1:8080")
        XCTAssertEqual(origin("ws://localhost:8080", insecure: true), "ws://localhost:8080")
        XCTAssertEqual(origin("ws://[::1]:8080", insecure: true), "ws://[::1]:8080")
        XCTAssertNil(origin("ws://example.com", insecure: true), "never for a non-loopback host")
        XCTAssertNil(origin("ws://127.0.0.1.evil.com", insecure: true))
    }

    func testOldOptInWithoutAServerDoesNotPropagateOrReactivate() {
        let defaults = UserDefaults(suiteName: "RelayUpgrade-\(UUID().uuidString)")!
        defaults.set(true, forKey: "relay.enabled")
        defaults.set(900, forKey: "relay.changedAt")
        let settings = RelaySettings(defaults: defaults)
        XCTAssertFalse(settings.enabled)
        XCTAssertEqual(settings.changedAt, 0)
        XCTAssertTrue(settings.adopt(.init(enabled: true, customUrl: "wss://my.example.com/connect", changedAt: 500)))
        XCTAssertFalse(settings.adopt(.init(enabled: true, customUrl: nil, changedAt: 901)))
        XCTAssertFalse(settings.adopt(.init(enabled: true, customUrl: "ws://bad.example.com", changedAt: 902)))
        XCTAssertEqual(settings.config.customUrl, "wss://my.example.com")
        XCTAssertTrue(settings.enabled)
    }

    func testLoggableShowsOnlyTheHost() {
        let url = URL(string: "wss://my.example.com/connect?token=secret")!
        XCTAssertEqual(RelayEndpointPolicy.loggable(url), "my.example.com")
    }

    func testStatusLines() {
        XCTAssertEqual(RelayStatusText.line(enabled: false, status: "disabled", errorCode: nil), "Off")
        XCTAssertEqual(RelayStatusText.line(enabled: true, status: "joined", errorCode: nil), "Connected to the relay")
        XCTAssertTrue(RelayStatusText.line(enabled: true, status: "disconnected", errorCode: "upgrade_required").contains("newer version"))
    }

    func testRelaySettingsDefaultOffAndPersist() {
        let defaults = UserDefaults(suiteName: "RelaySettingsTests-\(UUID().uuidString)")!
        let settings = RelaySettings(defaults: defaults)
        XCTAssertFalse(settings.enabled)
        settings.setEnabled(true)
        XCTAssertFalse(settings.enabled)
        settings.setCustomURL("wss://my.example.com")
        XCTAssertFalse(settings.enabled)
        settings.setEnabled(true)
        let reloaded = RelaySettings(defaults: defaults)
        XCTAssertTrue(reloaded.enabled)
        XCTAssertEqual(reloaded.customURL, "wss://my.example.com")
        var edits: [GossipCoreKit.RelayConfig] = []
        reloaded.onChange = { edits.append($0) }
        reloaded.setCustomURL("ws://bad.example.com")
        XCTAssertEqual(reloaded.customURL, "wss://my.example.com")
        XCTAssertTrue(reloaded.enabled)
        reloaded.setCustomURL("")
        XCTAssertEqual(edits.count, 1)
        XCTAssertEqual(edits.first?.enabled, false)
        XCTAssertNil(edits.first?.customUrl)
        let cleared = RelaySettings(defaults: defaults)
        XCTAssertFalse(cleared.enabled)
        XCTAssertNil(cleared.config.customUrl)
        XCTAssertEqual(cleared.changedAt, edits.first?.changedAt)
    }

    func testRelaySettingsFollowTheNewestEditAcrossTheMesh() {
        let settings = RelaySettings(defaults: UserDefaults(suiteName: "RelaySync-\(UUID().uuidString)")!)
        var published: [GossipCoreKit.RelayConfig] = []
        settings.onChange = { published.append($0) }
        settings.now = { 1_000 }
        XCTAssertEqual(settings.changedAt, 0, "never edited")
        // A peer's choice is adopted by a device that was never edited, keeping the peer's timestamp.
        let theirs = GossipCoreKit.RelayConfig(enabled: true, customUrl: "wss://eu.example.com", changedAt: 500)
        XCTAssertTrue(settings.adopt(theirs))
        XCTAssertTrue(settings.enabled)
        XCTAssertEqual(settings.customURL, "wss://eu.example.com")
        XCTAssertEqual(settings.changedAt, 500)
        // Applying it again, or an older choice, changes nothing.
        XCTAssertFalse(settings.adopt(theirs))
        XCTAssertFalse(settings.adopt(GossipCoreKit.RelayConfig(enabled: false, customUrl: nil, changedAt: 400)))
        XCTAssertTrue(settings.enabled)
        // A local edit is stamped and published, and beats what was adopted.
        settings.setEnabled(false)
        XCTAssertEqual(settings.changedAt, 1_000)
        XCTAssertEqual(published.last?.enabled, false)
        XCTAssertFalse(settings.adopt(theirs), "the older peer choice no longer wins")
        // Setting the same value is not an edit.
        let before = published.count
        settings.setEnabled(false)
        XCTAssertEqual(published.count, before)
    }

    func testTopicStoreRoundTripsAndRejectsBadData() {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("topic-\(UUID().uuidString).json")
        defer { try? FileManager.default.removeItem(at: url) }
        let store = RelayTopicStore(blob: FileBlobStore(url: url))
        XCTAssertNil(store.load())
        XCTAssertTrue(store.save(secret: Data(repeating: 9, count: 32), epoch: 3))
        XCTAssertEqual(store.load()?.epoch, 3)
        XCTAssertEqual(store.load()?.secret, Data(repeating: 9, count: 32))
        try? Data("junk".utf8).write(to: url)
        XCTAssertNil(store.load())
    }

    func testConnectivityClassifiesRelayedBetweenDirectAndMesh() {
        XCTAssertEqual(DeviceConnectivity.classify("a", directIds: ["a"], meshIds: [], relayedIds: ["a"]), .direct)
        XCTAssertEqual(DeviceConnectivity.classify("b", directIds: [], meshIds: ["b"], relayedIds: ["b"]), .relayed)
    }
}
