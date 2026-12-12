import AppKit
import Combine
import Foundation
import NetFS

/// Asks a phone for its files over Gossip's encrypted transport (`fs.list`, `fs.read`, see `schema/message-types.md`). Each
/// answer is matched to its request by `requestId` and must come from the phone that was asked; a request with no answer
/// in 20 s fails. Listings and file bytes arrive as raw frames; a refusal or an empty read is a plain envelope.
final class PhoneFilesClient {
    static let chunk = 1 << 20
    private weak var transport: TransportManager?
    private let lock = NSLock()
    private var waiting: [String: (deviceId: String, continuation: CheckedContinuation<Data, Error>)] = [:]

    init(transport: TransportManager) {
        self.transport = transport
        transport.router.register(prefix: "fs.") { [weak self] envelope in
            guard envelope.type == "fs.listing" || envelope.type == "fs.data", !envelope.hasRawFollowup,
                  let id = envelope.payload["requestId"]?.stringValue else { return }
            let reason = envelope.payload["reason"]?.stringValue
            self?.finish(id, from: envelope.senderId, reason.map { .failure(PhoneFilesError(reason: $0)) } ?? .success(Data()))
        }
        for type in ["fs.listing", "fs.data"] {
            transport.setRawHandler(for: type) { [weak self] envelope, raw in
                guard let id = envelope.payload["requestId"]?.stringValue else { return }
                self?.finish(id, from: envelope.senderId, .success(raw))
            }
        }
    }

    func source(for deviceId: String) -> PhoneFileSource { PhoneSource(client: self, deviceId: deviceId) }

    fileprivate func request(_ type: String, to deviceId: String, fields: [String: JSONValue]) async throws -> Data {
        guard let transport else { throw PhoneFilesError.refused("disconnected") }
        let id = UUID().uuidString
        return try await withCheckedThrowingContinuation { continuation in
            lock.withLock { waiting[id] = (deviceId, continuation) }
            var payload = fields
            payload["requestId"] = .string(id)
            do {
                try transport.send(envelope: Envelope(type: type, senderId: IdentityKeyStore.shared.deviceId, recipientId: deviceId,
                                                      ttl: 4, payload: .object(payload)))
            } catch {
                return finish(id, from: deviceId, .failure(error))
            }
            DispatchQueue.global().asyncAfter(deadline: .now() + 20) { [weak self] in
                self?.finish(id, from: deviceId, .failure(PhoneFilesError.timeout))
            }
        }
    }

    private func finish(_ id: String, from deviceId: String, _ result: Result<Data, Error>) {
        let continuation = lock.withLock { () -> CheckedContinuation<Data, Error>? in
            guard waiting[id]?.deviceId == deviceId else { return nil }
            return waiting.removeValue(forKey: id)?.continuation
        }
        continuation?.resume(with: result)
    }
}

private final class PhoneSource: PhoneFileSource {
    let client: PhoneFilesClient
    let deviceId: String

    init(client: PhoneFilesClient, deviceId: String) {
        self.client = client
        self.deviceId = deviceId
    }

    func list(_ path: String) async throws -> PhoneFileListing {
        let data = try await client.request("fs.list", to: deviceId, fields: ["path": .string(path)])
        return try JSONDecoder().decode(PhoneFileListing.self, from: data)
    }

    func read(_ path: String, offset: Int64, length: Int) async throws -> Data {
        try await client.request("fs.read", to: deviceId, fields: [
            "path": .string(path), "offset": .number(Double(offset)), "length": .number(Double(length)),
        ])
    }
}

/// "Show in Finder" for a phone (this fork): asks it for its root first, so a phone with the feature off or without the
/// permission says so before Finder does, then serves it over WebDAV on 127.0.0.1, mounts that read-only with NetFS and
/// opens the volume. A volume is unmounted once its phone has been unreachable for 30 s, and when Gossip quits, so Finder
/// never waits on a server that is gone.
final class PhoneFilesMounts {
    private let client: PhoneFilesClient
    private weak var transport: TransportManager?
    /// By device id; touched on the main thread only.
    private var mounts: [String: (server: PhoneFilesServer, volume: URL)] = [:]
    private var pendingUnmounts: [String: DispatchWorkItem] = [:]
    private var reachability: AnyCancellable?
    private var termination: NSObjectProtocol?

    init(transport: TransportManager) {
        self.transport = transport
        client = PhoneFilesClient(transport: transport)
        reachability = transport.$connectedDeviceIds.combineLatest(transport.$relayedDeviceIds)
            .receive(on: DispatchQueue.main)
            .sink { [weak self] direct, relayed in self?.reachabilityChanged(direct.union(relayed)) }
        termination = NotificationCenter.default.addObserver(forName: NSApplication.willTerminateNotification, object: nil,
                                                             queue: .main) { [weak self] _ in self?.unmountAll() }
    }

    /// Opens the phone's volume, mounting it first if needed. Throws `PhoneFilesError` with the phone's reason.
    @MainActor
    func show(deviceId: String, name: String) async throws {
        if let volume = mounts[deviceId]?.volume, FileManager.default.fileExists(atPath: volume.path) {
            NSWorkspace.shared.open(volume)
            return
        }
        let source = client.source(for: deviceId)
        _ = try await source.list("/")
        let server = try PhoneFilesServer(root: WebDAV.volumeName(name), source: source)
        try await server.start()
        do {
            guard let url = server.url else { throw PhoneFilesError.refused("mount_failed") }
            let volume = try await Self.mount(url, user: server.auth.user, password: server.auth.password)
            mounts[deviceId] = (server, volume)
            NSWorkspace.shared.open(volume)
        } catch {
            server.stop()
            throw error
        }
    }

    private func reachabilityChanged(_ reachable: Set<String>) {
        for deviceId in mounts.keys {
            if reachable.contains(deviceId) {
                pendingUnmounts.removeValue(forKey: deviceId)?.cancel()
            } else if pendingUnmounts[deviceId] == nil {
                let work = DispatchWorkItem { [weak self] in
                    self?.pendingUnmounts[deviceId] = nil
                    self?.unmount(deviceId)
                }
                pendingUnmounts[deviceId] = work
                DispatchQueue.main.asyncAfter(deadline: .now() + 30, execute: work)
            }
        }
    }

    private func unmount(_ deviceId: String) {
        guard let mount = mounts.removeValue(forKey: deviceId) else { return }
        FileManager.default.unmountVolume(at: mount.volume, options: [.withoutUI]) { error in
            if let error { gossipError("Gossip: unmount \(mount.volume.path) failed: \(error.localizedDescription)") }
            mount.server.stop()
        }
    }

    /// Synchronous, since the process is about to end; forced, so an open file in Finder does not keep it.
    private func unmountAll() {
        for (_, mount) in mounts {
            Darwin.unmount(mount.volume.path, MNT_FORCE)
            mount.server.stop()
        }
        mounts.removeAll()
    }

    private static func mount(_ url: URL, user: String, password: String) async throws -> URL {
        try await withCheckedThrowingContinuation { continuation in
            DispatchQueue.global(qos: .userInitiated).async {
                let open = NSMutableDictionary()
                open[kNAUIOptionKey] = kNAUIOptionNoUI
                let options = NSMutableDictionary()
                options[kNetFSMountFlagsKey] = MNT_RDONLY
                options[kNetFSSoftMountKey] = true
                var points: Unmanaged<CFArray>?
                let status = NetFSMountURLSync(url as CFURL, nil, user as CFString, password as CFString, open, options, &points)
                if status == 0, let path = (points?.takeRetainedValue() as? [String])?.first {
                    continuation.resume(returning: URL(fileURLWithPath: path, isDirectory: true))
                } else {
                    gossipError("Gossip: mounting \(url.path) failed with \(status)")
                    continuation.resume(throwing: PhoneFilesError.refused("mount_failed"))
                }
            }
        }
    }
}
