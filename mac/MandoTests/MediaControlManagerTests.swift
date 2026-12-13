// Modified for Mando from vmd1/gossip.
import XCTest
@testable import Mando

final class MediaControlManagerTests: XCTestCase {
    @MainActor
    func testReconnectingAPausedPhoneDoesNotClaimMacPlayback() {
        let session = PhoneNowPlaying(media: MediaControlManager(transportManager: TransportManager()))
        defer { session.update(nil, enabled: false) }
        var song = NowPlayingState(title: "Song", artist: "Artist", artworkData: nil, isPlaying: false,
                                   positionMs: 1200, durationMs: 9000, packageName: "player")
        session.update(song, enabled: true)
        XCTAssertFalse(session.isActive)
        song.isPlaying = true
        session.update(song, enabled: true)
        XCTAssertTrue(session.isActive)
        song.isPlaying = false
        session.update(song, enabled: true)
        XCTAssertFalse(session.isActive)
    }

    func testParseNowPlayingDecodesFullPayload() throws {
        let artBytes = Data("cover-art-bytes".utf8)
        let payload: JSONValue = .object([
            "title": .string("Song Title"),
            "artist": .string("An Artist"),
            "artBase64": .string(artBytes.base64EncodedString()),
            "isPlaying": .bool(true),
            "positionMs": .number(15000),
            "durationMs": .number(210000),
            "packageName": .string("com.spotify.music")
        ])

        let state = MediaControlManager.parseNowPlaying(payload)

        XCTAssertEqual(state?.title, "Song Title")
        XCTAssertEqual(state?.artist, "An Artist")
        XCTAssertEqual(state?.artworkData, artBytes)
        XCTAssertEqual(state?.isPlaying, true)
        XCTAssertEqual(state?.positionMs, 15000)
        XCTAssertEqual(state?.durationMs, 210000)
        XCTAssertEqual(state?.packageName, "com.spotify.music")
    }

    func testOnlyReachableDevicesShowACard() {
        XCTAssertEqual(MediaControlManager.shownDevices(reported: ["a", "b"], reachable: ["b", "c"]), ["b"])
        XCTAssertTrue(MediaControlManager.shownDevices(reported: ["a"], reachable: []).isEmpty)
    }

    func testParseNowPlayingHandlesMissingOptionalArt() throws {
        let payload: JSONValue = .object([
            "title": .string("T"),
            "artist": .string("A"),
            "isPlaying": .bool(false),
            "positionMs": .number(0),
            "durationMs": .number(0),
            "packageName": .string("com.example")
        ])

        let state = MediaControlManager.parseNowPlaying(payload)

        XCTAssertNotNil(state)
        XCTAssertNil(state?.artworkData)
        XCTAssertEqual(state?.isPlaying, false)
    }

    func testParseNowPlayingReturnsNilWhenRequiredFieldsMissing() throws {
        let payload: JSONValue = .object(["artist": .string("A")])
        XCTAssertNil(MediaControlManager.parseNowPlaying(payload))
    }

    func testCommandPayloadWithoutSeek() throws {
        let payload = MediaControlManager.commandPayload(action: .play, seekMs: nil)
        XCTAssertEqual(payload["action"]?.stringValue, "play")
        XCTAssertNil(payload["seekMs"])
    }

    func testCommandPayloadWithSeek() throws {
        let payload = MediaControlManager.commandPayload(action: .pause, seekMs: 4200)
        XCTAssertEqual(payload["action"]?.stringValue, "pause")
        if case .number(let n) = payload["seekMs"] {
            XCTAssertEqual(n, 4200)
        } else {
            XCTFail("expected seekMs to be a number")
        }
    }

    func testExtrasReadTheForksFieldsAndIgnoreTheirAbsence() {
        let extras = MediaExtras.parse(#"{"title":"T","volume":40,"shuffle":true,"repeat":"one","queue":[{"id":"7","title":"S","current":true,"art":"AAAA"}]}"#)
        XCTAssertEqual(extras.volume, 40)
        XCTAssertEqual(extras.shuffle, true)
        XCTAssertEqual(extras.repeatMode, "one")
        XCTAssertEqual(extras.queue?.first?.id, "7")
        XCTAssertEqual(extras.queue?.first?.current, true)
        XCTAssertEqual(extras.queue?.first?.art, "AAAA")
        XCTAssertEqual(MediaExtras.parse(#"{"title":"T"}"#), MediaExtras())
        XCTAssertEqual(MediaExtras.parse("not json"), MediaExtras())
    }
}
