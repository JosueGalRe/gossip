import XCTest
import AppKit
import Security
@testable import Mando

final class MandoTests: XCTestCase {
    func testPhoneHandoffAcceptsOnlyWebLinksAndDialableNumbers() {
        XCTAssertEqual(PhoneControls.Command.open("https://example.com").message?.type, "url.open")
        XCTAssertNil(PhoneControls.Command.open("intent://example.com").message)
        XCTAssertNil(PhoneControls.Command.open("https:///missing-host").message)
        XCTAssertNil(PhoneControls.Command.open("https://a b").message)
        XCTAssertEqual(PhoneControls.Command.call("+1 (555) 123-4567").message?.payload["number"]?.stringValue, "+15551234567")
        XCTAssertNil(PhoneControls.Command.call("555;456").message)
        XCTAssertNil(PhoneControls.Command.call(" + ").message)
    }

    @MainActor
    func testDetachedChatSurvivesClosingAndReopeningWorkspace() throws {
        let app = NSApplication.shared
        let delegate = try XCTUnwrap(app.delegate)
        delegate.application?(app, open: [URL(string: "mando://messages")!])
        let window = try XCTUnwrap(app.windows.first { $0.delegate is MandoWorkspace && $0.isVisible })
        let workspace = try XCTUnwrap(window.delegate as? MandoWorkspace)
        defer { MessagesWindow.close(); workspace.window?.close() }
        MessagesWindow.show(manager: workspace.services.messages)
        let chat = try XCTUnwrap(app.windows.first { $0.title == "Messages" && $0 !== window && $0.isVisible })
        window.close()
        XCTAssertTrue(chat.isVisible)
        XCTAssertTrue(workspace.services.messages.isOpen)
        XCTAssertNil(workspace.window)
        _ = delegate.applicationShouldHandleReopen?(app, hasVisibleWindows: true)
        XCTAssertTrue(workspace.window?.isVisible == true)
        XCTAssertEqual(workspace.destination, .messages)
        chat.close()
        XCTAssertTrue(workspace.window?.isVisible == true)
    }

    @MainActor
    func testDeepLinksSelectToolsInOneWorkspace() throws {
        let app = NSApplication.shared
        let delegate = try XCTUnwrap(app.delegate)
        for scheme in ["connect", "mando"] {
            let links = [URL(string: "\(scheme)://mirror")!, URL(string: "\(scheme)://messages")!]
            delegate.application?(app, open: [links[0]])
            let window = try XCTUnwrap(app.windows.first { $0.delegate is MandoWorkspace && $0.isVisible })
            defer { window.close() }
            let workspace = try XCTUnwrap(window.delegate as? MandoWorkspace)
            XCTAssertEqual(workspace.destination, .mirroring)
            delegate.application?(app, open: [links[1]])
            XCTAssertEqual(workspace.destination, .messages)
            XCTAssertEqual(app.windows.filter { $0.delegate is MandoWorkspace && $0.isVisible }, [window])
            XCTAssertFalse(app.windows.contains { $0.title == "Messages" && $0.isVisible && $0 !== window })
        }
    }

    func testDeniedKeychainAccessCannotBeMistakenForFirstLaunch() throws {
        XCTAssertThrowsError(try KeychainBlobStore.keychainData(status: errSecAuthFailed, result: nil))
        XCTAssertThrowsError(try KeychainBlobStore.keychainData(status: errSecInteractionNotAllowed, result: nil))
        XCTAssertNil(try KeychainBlobStore.keychainData(status: errSecItemNotFound, result: nil))
        let existing = Data([1, 2, 3])
        XCTAssertEqual(try KeychainBlobStore.keychainData(status: errSecSuccess, result: existing as NSData), existing)
    }

    func testPreferencesSurviveTheRenameWithoutOverwritingLaterChoices() throws {
        let oldID = UUID().uuidString
        let newID = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: newID))
        defer {
            defaults.removePersistentDomain(forName: oldID)
            defaults.removePersistentDomain(forName: newID)
        }
        defaults.setPersistentDomain(["feature.messages.enabled": false, "relay.enabled": true,
                                      "messagesLauncher.autoInstall": true], forName: oldID)
        defaults.set(false, forKey: "relay.enabled")
        migrateGossipPreferences(defaults: defaults, from: oldID)
        XCTAssertFalse(FeatureSettings(defaults: defaults).isEnabled(.messages))
        XCTAssertFalse(defaults.bool(forKey: "relay.enabled"))
        XCTAssertNil(defaults.persistentDomain(forName: newID)?["messagesLauncher.autoInstall"])
        defaults.removeObject(forKey: "feature.messages.enabled")
        migrateGossipPreferences(defaults: defaults, from: oldID)
        XCTAssertTrue(FeatureSettings(defaults: defaults).isEnabled(.messages))
    }
}
