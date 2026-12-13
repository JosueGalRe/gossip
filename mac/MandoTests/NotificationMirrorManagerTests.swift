// Modified for Mando from vmd1/gossip.
import XCTest
@testable import Mando
import GossipCoreKit

final class NotificationMirrorManagerTests: XCTestCase {
    @MainActor
    func testInboxKeepsPostsByDeviceWithoutLocalBanners() async throws {
        let transport = TransportManager()
        let suite = "inbox-\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        transport.featureSettings = FeatureSettings(defaults: defaults)
        let manager = NotificationMirrorManager(transportManager: transport)
        manager.suppressesLocalBanners = { true }
        let posts = expectation(description: "Both phones posted")
        posts.expectedFulfillmentCount = 2
        manager.onPosted = { _, _ in posts.fulfill() }
        for phone in ["a", "b"] {
            transport.router.route(Mando.Envelope(type: "notification.posted", senderId: phone, payload: .object([
                "id": .string("42"), "appPackage": .string("chat"), "appName": .string("Chat"),
                "title": .string("Hello"), "body": .string(phone), "hasReplyAction": .bool(true), "timestamp": .number(1)
            ])))
        }
        await fulfillment(of: [posts], timeout: 2)
        let removed = expectation(description: "One phone removed the post")
        manager.onRemoved = { device, id in
            XCTAssertEqual(device, "a")
            XCTAssertEqual(id, "42")
            removed.fulfill()
        }
        transport.router.route(Mando.Envelope(type: "notification.removed", senderId: "a", payload: .object(["id": .string("42")])))
        await fulfillment(of: [removed], timeout: 2)
        XCTAssertNil(manager.active["a"]?["42"])
        XCTAssertEqual(manager.active["b"]?["42"]?.body, "b")
        manager.onRemoved = nil
        transport.featureSettings.setEnabled(.notifications, false)
        XCTAssertTrue(manager.active.isEmpty)
    }

    func testOnlyStructuredRoutesOpenNativeChats() throws {
        let manager = makeManager()
        func url(_ app: String, _ route: String) throws -> String? {
            let item = try manager.decode(NotificationPostedPayload.self, from: .object([
                "id": .string("1"), "appPackage": .string(app), "appName": .string("Chat"), "title": .string("Ana"),
                "body": .string("https://discord.com/channels/@me/333333333333333333"), "hasReplyAction": .bool(true),
                "timestamp": .number(42), "chatRoute": .string(route)
            ]))
            return item.chatDestination?.url.absoluteString
        }
        XCTAssertEqual(try url("com.Slack", "T12345678/C12345678"), "slack://channel?team=T12345678&id=C12345678")
        XCTAssertEqual(try url("com.discord", "@me/123456789012345678"), "discord://-/channels/@me/123456789012345678")
        XCTAssertEqual(try url("org.telegram.messenger", "+15555550123"), "tg://resolve?phone=15555550123")
        XCTAssertNil(try url("com.Slack", "T12345678/C12345678&text=bad"))
        XCTAssertNil(try url("com.discord", ""))
        XCTAssertNil(try url("other", "+15555550123"))
    }

    func testPrecisePermissionCanRefineTheSameFixUnlessCleared() {
        let coarse = LastPhoneLocation(latitudeE6: 0, longitudeE6: 0, accuracy: 2000, timestamp: 800_000)
        let precise = LastPhoneLocation(latitudeE6: 1000, longitudeE6: 2000, accuracy: 31, timestamp: coarse.timestamp)
        var saved = SavedPhoneLocation(coarse)
        XCTAssertTrue(precise.canReplace(saved))
        XCTAssertFalse(coarse.canReplace(SavedPhoneLocation(precise)))
        XCTAssertFalse(coarse.canReplace(saved))
        saved.fix = nil
        XCTAssertFalse(precise.canReplace(saved))
    }

    func testLastFixCannotBeRolledBackOrPoisoned() {
        let now = Date(timeIntervalSince1970: 1000)
        let fix = LastPhoneLocation(latitudeE6: 0, longitudeE6: 0, accuracy: 500, timestamp: 800_000)
        var previous = SavedPhoneLocation(fix)
        XCTAssertTrue(fix.canReplace(nil, now: now))
        previous.fix = nil
        XCTAssertFalse(fix.canReplace(previous, now: now))
        XCTAssertTrue(LastPhoneLocation(latitudeE6: 0, longitudeE6: 0, accuracy: 500, timestamp: 900_000).canReplace(previous, now: now))
        XCTAssertFalse(LastPhoneLocation(latitudeE6: 91_000_000, longitudeE6: 0, accuracy: 1, timestamp: 900_000).canReplace(previous, now: now))
        XCTAssertFalse(LastPhoneLocation(latitudeE6: 0, longitudeE6: 0, accuracy: 1, timestamp: 2_000_000).canReplace(previous, now: now))
    }

    func makeManager() -> NotificationMirrorManager {
        NotificationMirrorManager(transportManager: TransportManager())
    }

    func testLocalIdentifierRoundTrip() {
        let manager = makeManager()
        let local = manager.localIdentifier(for: "android-notif-42", sourceDeviceId: "device-abc")
        XCTAssertTrue(local.hasSuffix("android-notif-42"))
        let decoded = manager.decodeLocalIdentifier(local)
        XCTAssertEqual(decoded?.sourceDeviceId, "device-abc")
        XCTAssertEqual(decoded?.androidId, "android-notif-42")
    }

    func testDecodeLocalIdentifierReturnsNilForUnrelatedIdentifier() {
        let manager = makeManager()
        XCTAssertNil(manager.decodeLocalIdentifier("some.other.identifier"))
    }

    func testDecodeNotificationPostedPayload() throws {
        let manager = makeManager()
        let payload: JSONValue = .object([
            "id": .string("42"),
            "appPackage": .string("com.whatsapp"),
            "appName": .string("WhatsApp"),
            "title": .string("Jane Doe"),
            "body": .string("Running 5 min late"),
            "hasReplyAction": .bool(true),
            "timestamp": .number(1_732_300_000_000)
        ])

        let decoded = try manager.decode(NotificationPostedPayload.self, from: payload)

        XCTAssertEqual(decoded.id, "42")
        XCTAssertEqual(decoded.appPackage, "com.whatsapp")
        XCTAssertEqual(decoded.appName, "WhatsApp")
        XCTAssertEqual(decoded.title, "Jane Doe")
        XCTAssertEqual(decoded.body, "Running 5 min late")
        XCTAssertNil(decoded.iconBase64)
        XCTAssertTrue(decoded.hasReplyAction)
        XCTAssertEqual(decoded.webLinks, [])
    }

    func testOnlyWebLinksAreOffered() throws {
        let payload: JSONValue = .object([
            "id": .string("1"), "appPackage": .string("com.google.android.gm"), "appName": .string("Gmail"),
            "title": .string("t"), "body": .string("b"), "hasReplyAction": .bool(false), "timestamp": .number(1),
            "links": .array([.string("javascript:alert(1)"), .string("https://github.com/a/b/issues/1"), .string("file:///etc/hosts"),
                             .string("http://x.io/p"), .string("https:///nohost")]),
        ])
        let decoded = try makeManager().decode(NotificationPostedPayload.self, from: payload)
        XCTAssertEqual(decoded.webLinks.map(\.absoluteString), ["https://github.com/a/b/issues/1", "http://x.io/p"])
    }

    func testDecodeNotificationRemovedPayload() throws {
        let manager = makeManager()
        let payload: JSONValue = .object(["id": .string("42")])
        let decoded = try manager.decode(NotificationRemovedPayload.self, from: payload)
        XCTAssertEqual(decoded.id, "42")
    }

    func testNotificationReplyPayloadEncodesExpectedFields() throws {
        // The payload is built by the core, and the receiver's `ReplyGuard` accepts each attempt once.
        let json = GossipCoreKit.notificationReplyPayload(notificationId: "42", text: "On my way", attemptId: "attempt-1")
        let guardLogic = GossipCoreKit.ReplyGuard()
        let accepted = try guardLogic.accept(payloadJson: json)
        XCTAssertEqual(accepted?.notificationId, "42")
        XCTAssertEqual(accepted?.text, "On my way")
        XCTAssertNil(try guardLogic.accept(payloadJson: json), "the same attempt is acted on once")
    }

    func testReplyCategoryUsesTextInputAction() {
        XCTAssertEqual(NotificationMirrorManager.replyCategoryIdentifier, "dev.vmd1.gossip.notification.reply")
        XCTAssertEqual(NotificationMirrorManager.replyActionIdentifier, "dev.vmd1.gossip.notification.replyAction")
    }
}
