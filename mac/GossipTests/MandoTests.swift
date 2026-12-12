import XCTest
import AppKit
import Security
@testable import Gossip

final class MandoTests: XCTestCase {
    @MainActor
    func testDeepLinksReuseIndependentWindows() throws {
        let app = NSApplication.shared
        let delegate = try XCTUnwrap(app.delegate)
        for scheme in ["connect", "mando"] {
            let links = [URL(string: "\(scheme)://mirror")!, URL(string: "\(scheme)://messages")!]
            delegate.application?(app, open: links)
            let mirror = try XCTUnwrap(app.windows.first { $0 is DeviceMirroringWindow && $0.isVisible })
            defer { mirror.close() }
            let messages = try XCTUnwrap(app.windows.first { $0.title == "Messages" && $0.isVisible })
            delegate.application?(app, open: links)
            XCTAssertEqual(app.windows.filter { $0 is DeviceMirroringWindow && $0.isVisible }, [mirror])
            XCTAssertEqual(app.windows.filter { $0.title == "Messages" && $0.isVisible }, [messages])
            messages.close()
            XCTAssertTrue(mirror.isVisible)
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
