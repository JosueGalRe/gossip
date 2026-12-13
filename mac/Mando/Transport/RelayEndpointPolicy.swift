// Modified for Mando from vmd1/gossip.
import Foundation

/// Which relay addresses this app is willing to open a socket to. The Rust engine accepts any `ws(s)://` origin (it is
/// shell policy, see `desktop/README.md`); this is where the shell enforces `wss://` only in release
/// builds. Debug builds additionally allow plain `ws://` to the loopback addresses, for local development and
/// the relay end-to-end test.
enum RelayEndpointPolicy {
    #if DEBUG
    static let allowsInsecureLoopback = true
    #else
    static let allowsInsecureLoopback = false
    #endif

    enum Failure: Error, Equatable {
        case malformed
        case insecureScheme
        case credentialsNotAllowed
        case unexpectedComponents
    }

    static func isLoopback(_ host: String) -> Bool {
        host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "[::1]"
    }

    /// Parses a configured address into the `wss://host[:port]` form the engine signs into
    /// joins. Accepts a trailing `/` or `/connect`; rejects credentials, queries, fragments and other paths, and `ws://`
    /// unless it points at loopback in a Debug build.
    static func normalizeOrigin(_ text: String, allowInsecureLoopback: Bool = RelayEndpointPolicy.allowsInsecureLoopback) -> Result<String, Failure> {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, let parts = URLComponents(string: trimmed),
              let scheme = parts.scheme?.lowercased(), let host = parts.encodedHost?.lowercased(),
              !host.isEmpty, !host.contains("%")
        else { return .failure(.malformed) }
        guard scheme == "wss" || scheme == "ws" else { return .failure(.insecureScheme) }
        if scheme == "ws" && !(allowInsecureLoopback && isLoopback(host)) { return .failure(.insecureScheme) }
        guard parts.user == nil, parts.password == nil else { return .failure(.credentialsNotAllowed) }
        guard parts.query == nil, parts.fragment == nil, ["", "/", "/connect"].contains(parts.path) else {
            return .failure(.unexpectedComponents)
        }
        if parts.rangeOfPort != nil, !(1...65535).contains(parts.port ?? 0) { return .failure(.malformed) }
        return .success("\(scheme)://\(host)\(parts.port.map { ":\($0)" } ?? "")")
    }

    /// Final check on the URL the engine asked to open (`RelayConnect`), right before the socket is created: `wss://`
    /// only, to whatever host was configured. In a Debug build `ws://` is also allowed to loopback.
    static func validateConnectURL(_ urlString: String,
                                   allowInsecureLoopback: Bool = RelayEndpointPolicy.allowsInsecureLoopback) -> URL? {
        guard let parts = URLComponents(string: urlString), let scheme = parts.scheme?.lowercased(),
              let host = parts.host?.lowercased(), !host.isEmpty,
              parts.user == nil, parts.password == nil, parts.fragment == nil,
              let url = parts.url else { return nil }
        if scheme == "ws" { return allowInsecureLoopback && isLoopback(host) ? url : nil }
        return scheme == "wss" ? url : nil
    }

    /// A line safe to log: the host only, never the path, query or any token.
    static func loggable(_ url: URL) -> String { url.host ?? "relay" }
}
