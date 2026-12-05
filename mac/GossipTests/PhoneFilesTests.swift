import XCTest
@testable import Gossip

final class PhoneFilesTests: XCTestCase {
    private final class Fixture: PhoneFileSource {
        let photo = Data((0..<3000).map { UInt8($0 % 251) })

        func list(_ path: String) async throws -> PhoneFileListing {
            switch path {
            case "/":
                return PhoneFileListing(item: .init(name: "0", dir: true, size: 0, mtime: 0),
                                        entries: [.init(name: "DCIM", dir: true, size: 0, mtime: 1_700_000_000_000)])
            case "/DCIM":
                return PhoneFileListing(item: .init(name: "DCIM", dir: true, size: 0, mtime: 0),
                                        entries: [.init(name: "a & b.jpg", dir: false, size: 3000, mtime: 0)])
            default:
                throw PhoneFilesError.notFound
            }
        }

        func read(_ path: String, offset: Int64, length: Int) async throws -> Data {
            guard path == "/DCIM/a & b.jpg" else { throw PhoneFilesError.notFound }
            return photo.subdata(in: Int(offset)..<min(photo.count, Int(offset) + length))
        }
    }

    private final class Credentials: NSObject, URLSessionTaskDelegate {
        let user: String, password: String
        init(user: String, password: String) { self.user = user; self.password = password }

        func urlSession(_ session: URLSession, task: URLSessionTask, didReceive challenge: URLAuthenticationChallenge,
                        completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
            guard challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodHTTPDigest else {
                return completionHandler(.performDefaultHandling, nil)
            }
            completionHandler(.useCredential, URLCredential(user: user, password: password, persistence: .forSession))
        }
    }

    func testPathsStayUnderTheRoot() {
        XCTAssertEqual(WebDAV.phonePath(target: "/Pixel%209/", root: "Pixel 9"), "/")
        XCTAssertEqual(WebDAV.phonePath(target: "/Pixel%209/DCIM/a%20b.jpg?x=1", root: "Pixel 9"), "/DCIM/a b.jpg")
        XCTAssertNil(WebDAV.phonePath(target: "/Pixel%209/DCIM/../../etc", root: "Pixel 9"))
        XCTAssertNil(WebDAV.phonePath(target: "/Other/DCIM", root: "Pixel 9"))
        XCTAssertEqual(WebDAV.href(root: "Pixel 9", path: "/DCIM/a & b.jpg", dir: false), "/Pixel%209/DCIM/a%20%26%20b.jpg")
        XCTAssertEqual(WebDAV.volumeName("Pixel 9/Pro: XL"), "Pixel 9Pro XL")
        XCTAssertTrue(WebDAV.isFinderJunk("._DCIM"))
        XCTAssertFalse(WebDAV.isFinderJunk("DCIM"))
    }

    func testRanges() {
        XCTAssertEqual(WebDAV.range("bytes=100-199", size: 3000), 100...199)
        XCTAssertEqual(WebDAV.range("bytes=2900-", size: 3000), 2900...2999)
        XCTAssertEqual(WebDAV.range("bytes=-10", size: 3000), 2990...2999)
        XCTAssertEqual(WebDAV.range("bytes=0-99999", size: 3000), 0...2999)
        XCTAssertNil(WebDAV.range("bytes=3000-", size: 3000))
        XCTAssertNil(WebDAV.range("bytes=0-1,5-6", size: 3000))
        XCTAssertNil(WebDAV.range("items=0-1", size: 3000))
    }

    func testDigestNeedsThePassword() {
        let auth = DigestAuth(user: "gossip", password: "secret", realm: "Gossip", nonce: "n1")
        func header(password: String, uri: String = "/a") -> String {
            let ha1 = DigestAuth.md5("gossip:Gossip:\(password)"), ha2 = DigestAuth.md5("GET:\(uri)")
            let response = DigestAuth.md5("\(ha1):n1:00000001:c1:auth:\(ha2)")
            return #"Digest username="gossip", realm="Gossip", nonce="n1", uri="\#(uri)", qop=auth, nc=00000001, cnonce="c1", response="\#(response)""#
        }
        XCTAssertTrue(auth.accepts(header(password: "secret"), method: "GET", target: "/a"))
        XCTAssertFalse(auth.accepts(header(password: "wrong"), method: "GET", target: "/a"))
        XCTAssertFalse(auth.accepts(header(password: "secret"), method: "GET", target: "/b"))
        XCTAssertFalse(auth.accepts(nil, method: "GET", target: "/a"))
    }

    func testServesFoldersAndRangesBehindDigest() async throws {
        let fixture = Fixture()
        let server = try PhoneFilesServer(root: "Pixel 9", source: fixture)
        try await server.start()
        defer { server.stop() }
        let base = try XCTUnwrap(server.url)
        let session = URLSession(configuration: .ephemeral,
                                 delegate: Credentials(user: server.auth.user, password: server.auth.password), delegateQueue: nil)

        var propfind = URLRequest(url: base.appendingPathComponent("DCIM/"))
        propfind.httpMethod = "PROPFIND"
        propfind.setValue("1", forHTTPHeaderField: "Depth")
        let (listing, listed) = try await session.data(for: propfind)
        XCTAssertEqual((listed as? HTTPURLResponse)?.statusCode, 207)
        let xml = String(decoding: listing, as: UTF8.self)
        XCTAssertTrue(xml.contains("<D:href>/Pixel%209/DCIM/a%20%26%20b.jpg</D:href>"), xml)
        XCTAssertTrue(xml.contains("<D:displayname>a &amp; b.jpg</D:displayname>"), xml)

        var get = URLRequest(url: base.appendingPathComponent("DCIM/a & b.jpg"))
        get.setValue("bytes=100-199", forHTTPHeaderField: "Range")
        let (bytes, got) = try await session.data(for: get)
        XCTAssertEqual((got as? HTTPURLResponse)?.statusCode, 206)
        XCTAssertEqual(bytes, fixture.photo.subdata(in: 100..<200))

        var put = URLRequest(url: base.appendingPathComponent("DCIM/new.txt"))
        put.httpMethod = "PUT"
        put.httpBody = Data("x".utf8)
        let (_, refused) = try await session.data(for: put)
        XCTAssertEqual((refused as? HTTPURLResponse)?.statusCode, 405)

        let (_, anonymous) = try await URLSession(configuration: .ephemeral).data(from: base)
        XCTAssertEqual((anonymous as? HTTPURLResponse)?.statusCode, 401)
    }
}
