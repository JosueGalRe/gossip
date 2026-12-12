// Modified for Mando from vmd1/gossip.
import XCTest
@testable import Mando

final class MessagesTests: XCTestCase {
    @MainActor
    func testDroppyDoesNotChangeTheWindowRecipient() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = TrustedDevicesStore(fileURL: root.appendingPathComponent("devices.json"))
        store.addDevice(deviceId: "phone", publicKeyBase64: "k", deviceName: "Pixel", deviceType: .androidPhone)
        let cache = MessagesCache(root: root)
        cache.saveThreads(["1", "2"].map {
            MessageThread(id: "phone|\($0)", phoneId: "phone", phoneName: "Pixel", remoteId: $0, address: "+1555\($0)",
                          name: nil, snippet: "", date: Date(), outgoing: false, unread: 0)
        }, for: "phone")
        let manager = MessagesManager(transport: TransportManager(trustedDevices: store), devices: store, messagesCache: cache)
        manager.open()
        manager.openThread("phone|1")
        let window = try XCTUnwrap(manager.historyRequests["phone|1"])
        manager.open(.droppy)
        manager.openThread("phone|2", in: .droppy)
        let droppy = try XCTUnwrap(manager.historyRequests["phone|2"])
        func reply(_ request: String, thread: String, body: String) {
            manager.handle(Envelope(type: "messages.history", senderId: "phone", payload: .object([
                "requestId": .string(request), "threadId": .string(thread),
                "messages": .array([.object(["id": .string("m"), "body": .string(body), "date": .number(1)])])
            ])))
        }
        reply(droppy, thread: "2", body: "Island")
        reply(window, thread: "1", body: "Window")
        reply(droppy, thread: "2", body: "Duplicate")
        XCTAssertEqual(manager.messages.first?.body, "Window")
        XCTAssertEqual(manager.conversations[.droppy]?.messages.first?.body, "Island")
        manager.open(.detached)
        manager.openThread("phone|2", in: .detached)
        XCTAssertEqual(manager.openThread?.address, "+15551")
        manager.openThread(nil, in: .detached)
        XCTAssertEqual(manager.openThreadId, "phone|1")
        manager.close(.detached)
        manager.close(.droppy)
        XCTAssertEqual(manager.openThread?.address, "+15551")
        XCTAssertTrue(manager.isOpen)
        manager.open(.droppy)
        manager.startComposing()
        manager.close()
        XCTAssertEqual(manager.conversations[.droppy]?.threadId, "phone|2")
        XCTAssertTrue(manager.isOpen)
        manager.close(.droppy)
        XCTAssertFalse(manager.isOpen)
        store.revoke(deviceId: "phone")
        XCTAssertTrue(manager.threads.isEmpty)
        XCTAssertNil(manager.conversations[.droppy]?.threadId)
        XCTAssertTrue(manager.conversations[.droppy]?.messages.isEmpty == true)
    }

    func testDecodesThreadsAndSkipsMalformed() {
        let payload: JSONValue = .object(["threads": .array([
            .object(["id": .string("1"), "address": .string("+1555"), "name": .string("Ann"), "snippet": .string("hi"),
                     "date": .number(1_700_000_000_000), "outgoing": .bool(true), "unread": .number(2)]),
            .object(["address": .string("no id")]),
        ])])
        let threads = MessagesWire.threads(payload, phoneId: "p1", phoneName: "Pixel")
        XCTAssertEqual(threads.count, 1)
        XCTAssertEqual(threads[0].id, "p1|1", "ids are unique across phones")
        XCTAssertEqual(threads[0].phoneName, "Pixel")
        XCTAssertEqual(threads[0].title, "Ann")
        XCTAssertTrue(threads[0].outgoing)
        XCTAssertEqual(threads[0].unread, 2)
        XCTAssertEqual(threads[0].date.timeIntervalSince1970, 1_700_000_000)
    }

    func testHistoryIsSortedOldestFirst() {
        let payload: JSONValue = .object(["messages": .array([
            .object(["id": .string("b"), "date": .number(200), "outgoing": .bool(true), "body": .string("2")]),
            .object(["id": .string("a"), "date": .number(100), "outgoing": .bool(false), "body": .string("1")]),
        ])])
        XCTAssertEqual(MessagesWire.messages(payload).map(\.id), ["a", "b"])
    }

    func testReasonsAreHumanReadable() {
        XCTAssertNil(MessagesWire.reasonText(nil))
        XCTAssertTrue(MessagesWire.reasonText("disabled")!.contains("turned off"))
        XCTAssertTrue(MessagesWire.reasonText("no_permission")!.contains("permission"))
    }

    func testMessagesIsOnByDefaultAndOwnsItsPrefix() {
        XCTAssertEqual(FeatureSettings.feature(forMessageType: "messages.send"), .messages)
        XCTAssertEqual(FeatureSettings.feature(forMessageType: "messages.state"), .messages)
        let settings = FeatureSettings(defaults: UserDefaults(suiteName: "msg-\(UUID().uuidString)")!)
        XCTAssertTrue(settings.isMessageAllowed(type: "messages.threads"))
    }
}

final class ContactsTests: XCTestCase {
    private let ann = PhoneContact(id: "1", name: "Ann Lee", numbers: ["+44 7700 900123"])
    private let bob = PhoneContact(id: "2", name: "Bob Stone", numbers: ["07911 123456", "+1 555 010 9999"])

    func testSuggestionsByNameWordStartThenContains() {
        let found = ContactMatching.suggestions(for: "le", in: [ann, bob])
        XCTAssertEqual(found.first?.contact.name, "Ann Lee", "word start (Lee) beats contains")
        XCTAssertEqual(ContactMatching.suggestions(for: "stone", in: [ann, bob]).map(\.contact.name), ["Bob Stone"])
        XCTAssertTrue(ContactMatching.suggestions(for: "", in: [ann, bob]).isEmpty)
        XCTAssertTrue(ContactMatching.suggestions(for: "zz", in: [ann, bob]).isEmpty)
    }

    func testSuggestionsByNumberUseTheMatchingNumber() {
        let found = ContactMatching.suggestions(for: "555010", in: [ann, bob])
        XCTAssertEqual(found.first?.contact.name, "Bob Stone")
        XCTAssertEqual(found.first?.number, "+1 555 010 9999")
    }

    func testNumbersCompareAcrossFormats() {
        XCTAssertEqual(ContactMatching.normalize("+44 7700 900123"), ContactMatching.normalize("07700900123"))
    }

    func testPagesAssembleOnlyWhenComplete() {
        var a = ContactsAssembler()
        XCTAssertNil(a.add(digest: "d", page: 1, pages: 2, contacts: [bob]))
        XCTAssertNil(a.add(digest: "d", page: 1, pages: 2, contacts: [bob]), "a repeated page changes nothing")
        XCTAssertEqual(a.add(digest: "d", page: 0, pages: 2, contacts: [ann])?.map(\.name), ["Ann Lee", "Bob Stone"])
    }

    func testNewDigestRestartsCollection() {
        var a = ContactsAssembler()
        _ = a.add(digest: "old", page: 0, pages: 2, contacts: [ann])
        XCTAssertNil(a.add(digest: "new", page: 1, pages: 2, contacts: [bob]), "the stale page of the old list is dropped")
        XCTAssertEqual(a.add(digest: "new", page: 0, pages: 2, contacts: [ann])?.count, 2)
    }

    func testCacheRoundTripAndPathSafety() {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("contacts-\(UUID().uuidString)")
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let cache = ContactsCache(root: dir)
        cache.save(.init(digest: "x", contacts: [ann]), for: "phone")
        XCTAssertEqual(ContactsCache(root: dir).load("phone")?.contacts, [ann])
        cache.save(.init(digest: "x", contacts: [ann]), for: "../escape")
        XCTAssertNil(cache.load("../escape"))
    }

    func testMessagesCacheRoundTripsAndSkipsUnconfirmed() {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("msgcache-\(UUID().uuidString)")
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let cache = MessagesCache(root: dir)
        let thread = MessageThread(id: "p|1", phoneId: "p", phoneName: "Phone", remoteId: "1", address: "+447700900123", name: "Ann",
                                   snippet: "hi", date: Date(timeIntervalSince1970: 1000), outgoing: false, unread: 2)
        cache.saveThreads([thread], for: "p")
        XCTAssertEqual(MessagesCache(root: dir).loadThreads("p"), [thread])
        let sent = ChatMessage(id: "m1", date: Date(timeIntervalSince1970: 1), outgoing: true, body: "yo")
        cache.saveMessages([sent, ChatMessage(id: "local-x", date: Date(), outgoing: true, body: "pending", sending: true)], for: "p|1")
        XCTAssertEqual(cache.loadMessages("p|1"), [sent])
        XCTAssertEqual(cache.loadThreads("nobody"), [])
    }
}
