import CryptoKit
import Foundation
import Network

/// One file or folder on a phone's shared storage, as `fs.listing` describes it (`mtime` in ms since 1970).
struct PhoneFileEntry: Codable, Equatable {
    let name: String
    let dir: Bool
    let size: Int64
    let mtime: Int64
}

/// `fs.listing`'s raw frame: the item asked for and, for a folder, what it holds.
struct PhoneFileListing: Codable, Equatable {
    let item: PhoneFileEntry
    var entries: [PhoneFileEntry]?
}

enum PhoneFilesError: Error, Equatable {
    case notFound, timeout, refused(String)

    init(reason: String) { self = reason == "not_found" ? .notFound : .refused(reason) }
}

/// What the WebDAV server reads: the phone through `PhoneFilesClient`, a fixture in tests.
protocol PhoneFileSource: AnyObject {
    func list(_ path: String) async throws -> PhoneFileListing
    func read(_ path: String, offset: Int64, length: Int) async throws -> Data
}

/// The parts of WebDAV the server speaks, kept pure so they are testable: paths, hrefs, PROPFIND's answer and Range.
enum WebDAV {
    /// The volume name Finder shows (webdavfs names the mount after the URL's last path component).
    static func volumeName(_ phoneName: String) -> String {
        let clean = phoneName.filter { $0 != "/" && $0 != ":" && !$0.isNewline }.trimmingCharacters(in: .whitespaces)
        return clean.isEmpty ? "Phone" : String(clean.prefix(60))
    }

    /// `/Pixel%209/DCIM` under root `Pixel 9` is the phone's `/DCIM`; nil outside the root or with a `.` or `..` segment.
    static func phonePath(target: String, root: String) -> String? {
        let raw = target.split(separator: "?", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? ""
        guard let decoded = raw.removingPercentEncoding, !decoded.contains("\0") else { return nil }
        let parts = decoded.split(separator: "/").map(String.init)
        guard parts.first == root, !parts.dropFirst().contains(where: { $0 == ".." || $0 == "." }) else { return nil }
        return "/" + parts.dropFirst().joined(separator: "/")
    }

    static func href(root: String, path: String, dir: Bool) -> String {
        let segments = [root] + path.split(separator: "/").map(String.init)
        let encoded = segments.map { $0.addingPercentEncoding(withAllowedCharacters: unreserved) ?? $0 }
        return "/" + encoded.joined(separator: "/") + (dir ? "/" : "")
    }

    static func join(_ folder: String, _ name: String) -> String { folder == "/" ? "/" + name : folder + "/" + name }

    /// Files Finder looks for on every volume; the phone never has them, so they are answered without asking it.
    static func isFinderJunk(_ name: String) -> Bool {
        name.hasPrefix("._") || finderNames.contains(name)
    }

    static func multistatus(root: String, items: [(path: String, entry: PhoneFileEntry)]) -> String {
        var xml = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<D:multistatus xmlns:D=\"DAV:\">"
        for (path, entry) in items {
            let modified = Date(timeIntervalSince1970: Double(entry.mtime) / 1000)
            xml += "<D:response><D:href>\(escape(href(root: root, path: path, dir: entry.dir)))</D:href><D:propstat><D:prop>"
            xml += "<D:displayname>\(escape(path == "/" ? root : entry.name))</D:displayname>"
            xml += entry.dir
                ? "<D:resourcetype><D:collection/></D:resourcetype>"
                : "<D:resourcetype/><D:getcontentlength>\(entry.size)</D:getcontentlength>"
            xml += "<D:getlastmodified>\(httpDate(modified))</D:getlastmodified>"
            xml += "<D:creationdate>\(isoDate.string(from: modified))</D:creationdate>"
            xml += "</D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>"
        }
        return xml + "</D:multistatus>"
    }

    /// `bytes=a-b`, `bytes=a-` or `bytes=-n` inside `size`; nil for anything else, which is then served whole.
    static func range(_ header: String?, size: Int64) -> ClosedRange<Int64>? {
        guard let header, header.hasPrefix("bytes="), size > 0 else { return nil }
        let spec = header.dropFirst(6)
        guard !spec.contains(","), let dash = spec.firstIndex(of: "-") else { return nil }
        let first = spec[..<dash], last = spec[spec.index(after: dash)...]
        if first.isEmpty {
            guard let count = Int64(last), count > 0 else { return nil }
            return max(0, size - count)...(size - 1)
        }
        guard let start = Int64(first), start >= 0, start < size else { return nil }
        guard let end = last.isEmpty ? size - 1 : Int64(last).map({ min($0, size - 1) }), start <= end else { return nil }
        return start...end
    }

    static func httpDate(_ date: Date) -> String { httpFormatter.string(from: date) }

    static func escape(_ text: String) -> String {
        text.replacingOccurrences(of: "&", with: "&amp;").replacingOccurrences(of: "<", with: "&lt;")
            .replacingOccurrences(of: ">", with: "&gt;").replacingOccurrences(of: "\"", with: "&quot;")
    }

    private static let unreserved = CharacterSet(charactersIn: "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-._~")
    private static let finderNames: Set<String> = [
        ".DS_Store", ".localized", ".hidden", ".Spotlight-V100", ".metadata_never_index", ".metadata_never_index_unless_rootfs",
        ".metadata_direct_scope_only", ".TemporaryItems", ".Trashes", ".fseventsd", ".VolumeIcon.icns", "Backups.backupdb",
        ".ql_disablethumbnails", ".ql_disablecache", ".com.apple.timemachine.donotpresent",
    ]
    private static let httpFormatter: DateFormatter = {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = TimeZone(identifier: "GMT")
        formatter.dateFormat = "EEE, dd MMM yyyy HH:mm:ss 'GMT'"
        return formatter
    }()
    private static let isoDate = ISO8601DateFormatter()
}

/// HTTP Digest (RFC 7616, MD5, qop=auth) with one password and nonce per server: Finder sends the password hashed, and
/// another user on this Mac, who can see the mount's URL, cannot read the phone through it.
struct DigestAuth {
    let user: String
    let password: String
    let realm: String
    let nonce: String

    var challenge: String { "Digest realm=\"\(realm)\", qop=\"auth\", algorithm=MD5, nonce=\"\(nonce)\"" }

    func accepts(_ header: String?, method: String, target: String) -> Bool {
        guard let header, header.lowercased().hasPrefix("digest ") else { return false }
        let fields = Self.fields(header.dropFirst(7))
        guard fields["username"] == user, fields["realm"] == realm, fields["nonce"] == nonce,
              fields["uri"] == target, let response = fields["response"] else { return false }
        let ha1 = Self.md5("\(user):\(realm):\(password)"), ha2 = Self.md5("\(method):\(target)")
        let expected: String
        if let qop = fields["qop"] {
            guard qop == "auth", let count = fields["nc"], let cnonce = fields["cnonce"] else { return false }
            expected = Self.md5("\(ha1):\(nonce):\(count):\(cnonce):\(qop):\(ha2)")
        } else {
            expected = Self.md5("\(ha1):\(nonce):\(ha2)")
        }
        let a = Array(expected.utf8), b = Array(response.lowercased().utf8)
        return a.count == b.count && zip(a, b).reduce(0) { $0 | ($1.0 ^ $1.1) } == 0
    }

    static func md5(_ text: String) -> String {
        Insecure.MD5.hash(data: Data(text.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    /// `key=value` and `key="value, with commas"` pairs, keys lowercased.
    static func fields(_ text: Substring) -> [String: String] {
        var result: [String: String] = [:]
        var rest = text
        while true {
            rest = rest.drop { $0 == " " || $0 == "," }
            guard let equals = rest.firstIndex(of: "=") else { return result }
            let key = rest[..<equals].trimmingCharacters(in: .whitespaces).lowercased()
            rest = rest[rest.index(after: equals)...]
            let value: Substring
            if rest.first == "\"" {
                rest = rest.dropFirst()
                let close = rest.firstIndex(of: "\"") ?? rest.endIndex
                value = rest[..<close]
                rest = close < rest.endIndex ? rest[rest.index(after: close)...] : rest[close...]
            } else {
                let comma = rest.firstIndex(of: ",") ?? rest.endIndex
                value = rest[..<comma]
                rest = rest[comma...]
            }
            result[key] = value.trimmingCharacters(in: .whitespaces)
        }
    }
}

struct HTTPRequest {
    let method: String
    let target: String
    /// Header names lowercased.
    let headers: [String: String]

    init?(head: Data) {
        guard let text = String(data: head, encoding: .utf8) else { return nil }
        var lines = text.components(separatedBy: "\r\n")
        let start = lines.removeFirst().split(separator: " ")
        guard start.count == 3 else { return nil }
        method = String(start[0])
        target = String(start[1])
        var headers: [String: String] = [:]
        for line in lines {
            guard let colon = line.firstIndex(of: ":") else { continue }
            headers[line[..<colon].lowercased()] = line[line.index(after: colon)...].trimmingCharacters(in: .whitespaces)
        }
        self.headers = headers
    }
}

/// A read-only WebDAV server on 127.0.0.1 that serves one phone's shared storage for Finder to mount. It answers OPTIONS,
/// PROPFIND, GET and HEAD and says `DAV: 1` (no locking), so macOS mounts it read-only; anything that writes is refused.
/// Listings are kept 10 s, since Finder asks for the same folder many times while it draws it.
final class PhoneFilesServer {
    let root: String
    let auth: DigestAuth
    private let source: PhoneFileSource
    private let listener: NWListener
    private let queue = DispatchQueue(label: "gossip.phonefiles.webdav")
    private let cacheLock = NSLock()
    private var cache: [String: (listing: PhoneFileListing, at: Date)] = [:]
    private static let allowed = "OPTIONS, PROPFIND, GET, HEAD"
    private static let headEnd = Data("\r\n\r\n".utf8)

    init(root: String, source: PhoneFileSource) throws {
        self.root = root
        self.source = source
        auth = DigestAuth(user: "gossip", password: Self.random(), realm: "Gossip", nonce: Self.random())
        let parameters = NWParameters.tcp
        parameters.requiredLocalEndpoint = .hostPort(host: .ipv4(.loopback), port: .any)
        listener = try NWListener(using: parameters)
    }

    var url: URL? {
        listener.port.flatMap { URL(string: "http://127.0.0.1:\($0.rawValue)" + WebDAV.href(root: root, path: "/", dir: true)) }
    }

    /// Listens on a free loopback port; returns once it is ready.
    func start() async throws {
        let ready = OneShot<Void>()
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            ready.continuation = continuation
            listener.stateUpdateHandler = { state in
                switch state {
                case .ready: ready.resume(.success(()))
                case .failed(let error): ready.resume(.failure(error))
                case .cancelled: ready.resume(.failure(CancellationError()))
                default: break
                }
            }
            listener.newConnectionHandler = { [weak self] connection in self?.accept(connection) }
            listener.start(queue: queue)
        }
    }

    func stop() { listener.cancel() }

    private func accept(_ connection: NWConnection) {
        connection.start(queue: queue)
        receive(on: connection, buffer: Data())
    }

    /// Reads the head and the whole body before answering: closing with unread bytes would reset the connection and
    /// lose the answer.
    private func receive(on connection: NWConnection, buffer: Data) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 65_536) { [weak self] data, _, isComplete, error in
            guard let self else { return connection.cancel() }
            var buffer = buffer
            if let data { buffer.append(data) }
            guard let end = buffer.range(of: Self.headEnd) else {
                if buffer.count > 65_536 || isComplete || error != nil { connection.cancel() } else { self.receive(on: connection, buffer: buffer) }
                return
            }
            guard let request = HTTPRequest(head: buffer[buffer.startIndex..<end.lowerBound]) else {
                return self.send(connection, status: 400)
            }
            let bodyLength = Int(request.headers["content-length"] ?? "0") ?? 0
            let received = buffer.distance(from: end.upperBound, to: buffer.endIndex)
            if received < bodyLength {
                if bodyLength > 1 << 20 || isComplete || error != nil { return connection.cancel() }
                return self.receive(on: connection, buffer: buffer)
            }
            Task { await self.handle(request, on: connection) }
        }
    }

    private func handle(_ request: HTTPRequest, on connection: NWConnection) async {
        guard auth.accepts(request.headers["authorization"], method: request.method, target: request.target) else {
            return send(connection, status: 401, headers: ["WWW-Authenticate": auth.challenge])
        }
        guard let path = WebDAV.phonePath(target: request.target, root: root) else { return send(connection, status: 404) }
        switch request.method {
        case "OPTIONS":
            send(connection, status: 200, headers: ["DAV": "1", "Allow": Self.allowed])
        case "PROPFIND":
            do {
                let entry = try await stat(path)
                var items = [(path: path, entry: entry)]
                if entry.dir, request.headers["depth"] != "0" {
                    items += (try await list(path).entries ?? []).filter { !WebDAV.isFinderJunk($0.name) }
                        .map { (path: WebDAV.join(path, $0.name), entry: $0) }
                }
                send(connection, status: 207, headers: ["Content-Type": "application/xml; charset=utf-8"],
                     body: Data(WebDAV.multistatus(root: root, items: items).utf8))
            } catch {
                send(connection, status: Self.status(for: error))
            }
        case "GET", "HEAD":
            do {
                let entry = try await stat(path)
                guard !entry.dir else { return send(connection, status: 405, headers: ["Allow": "OPTIONS, PROPFIND"]) }
                await serve(path, entry: entry, range: WebDAV.range(request.headers["range"], size: entry.size),
                            headOnly: request.method == "HEAD", on: connection)
            } catch {
                send(connection, status: Self.status(for: error))
            }
        default:
            send(connection, status: 405, headers: ["Allow": Self.allowed])
        }
    }

    /// A file's entry from its folder's listing when that is fresh, else from the phone.
    private func stat(_ path: String) async throws -> PhoneFileEntry {
        if path != "/" {
            let name = (path as NSString).lastPathComponent
            if WebDAV.isFinderJunk(name) { throw PhoneFilesError.notFound }
            if let folder = cached((path as NSString).deletingLastPathComponent) {
                guard let entry = folder.entries?.first(where: { $0.name == name }) else { throw PhoneFilesError.notFound }
                return entry
            }
        }
        return try await list(path).item
    }

    private func list(_ path: String) async throws -> PhoneFileListing {
        if let hit = cached(path), hit.entries != nil || !hit.item.dir { return hit }
        let listing = try await source.list(path)
        cacheLock.withLock {
            let now = Date()
            cache = cache.filter { now.timeIntervalSince($0.value.at) < 10 }
            cache[path] = (listing, now)
        }
        return listing
    }

    private func cached(_ path: String) -> PhoneFileListing? {
        cacheLock.withLock { cache[path].flatMap { Date().timeIntervalSince($0.at) < 10 ? $0.listing : nil } }
    }

    // shortcut: one 1 MiB request to the phone at a time; prefetch the next chunk if large files read slowly.
    private func serve(_ path: String, entry: PhoneFileEntry, range: ClosedRange<Int64>?, headOnly: Bool, on connection: NWConnection) async {
        let span = range ?? 0...max(0, entry.size - 1)
        let length = entry.size == 0 ? 0 : span.upperBound - span.lowerBound + 1
        var headers = ["Content-Length": "\(length)", "Content-Type": "application/octet-stream", "Accept-Ranges": "bytes",
                       "Last-Modified": WebDAV.httpDate(Date(timeIntervalSince1970: Double(entry.mtime) / 1000))]
        if let range { headers["Content-Range"] = "bytes \(range.lowerBound)-\(range.upperBound)/\(entry.size)" }
        guard await write(connection, Self.head(status: range == nil ? 200 : 206, headers: headers)), !headOnly, length > 0 else {
            return Self.finish(connection)
        }
        var offset = span.lowerBound
        while offset <= span.upperBound {
            let want = Int(min(Int64(PhoneFilesClient.chunk), span.upperBound - offset + 1))
            guard let data = try? await source.read(path, offset: offset, length: want), !data.isEmpty,
                  await write(connection, data.prefix(want)) else { return connection.cancel() }
            offset += Int64(min(data.count, want))
        }
        Self.finish(connection)
    }

    private func write(_ connection: NWConnection, _ data: Data) async -> Bool {
        await withCheckedContinuation { continuation in
            connection.send(content: data, completion: .contentProcessed { continuation.resume(returning: $0 == nil) })
        }
    }

    private static func finish(_ connection: NWConnection) {
        connection.send(content: nil, contentContext: .finalMessage, isComplete: true, completion: .contentProcessed { _ in
            connection.cancel()
        })
    }

    private func send(_ connection: NWConnection, status: Int, headers: [String: String] = [:], body: Data = Data()) {
        var headers = headers
        headers["Content-Length"] = "\(body.count)"
        connection.send(content: Self.head(status: status, headers: headers) + body, completion: .contentProcessed { _ in
            Self.finish(connection)
        })
    }

    static func head(status: Int, headers: [String: String]) -> Data {
        var text = "HTTP/1.1 \(status) \(HTTPURLResponse.localizedString(forStatusCode: status).capitalized)\r\nConnection: close\r\n"
        for (name, value) in headers.sorted(by: { $0.key < $1.key }) { text += "\(name): \(value)\r\n" }
        return Data((text + "\r\n").utf8)
    }

    private static func status(for error: Error) -> Int {
        switch error as? PhoneFilesError {
        case .notFound: return 404
        case .refused("no_permission"), .refused("disabled"): return 403
        default: return 503
        }
    }

    private static func random() -> String {
        (0..<24).map { _ in String(format: "%02x", UInt8.random(in: 0...255)) }.joined()
    }
}

/// Resumes a continuation once, whichever callback gets there first.
final class OneShot<Value> {
    private let lock = NSLock()
    var continuation: CheckedContinuation<Value, Error>?

    func resume(_ result: Result<Value, Error>) {
        let pending = lock.withLock { () -> CheckedContinuation<Value, Error>? in
            defer { continuation = nil }
            return continuation
        }
        pending?.resume(with: result)
    }
}
