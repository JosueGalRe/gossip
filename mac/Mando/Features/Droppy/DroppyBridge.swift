import AppKit
import Combine
import Darwin
import GossipCoreKit
import Security

struct LastPhoneLocation: Codable {
    let latitudeE6: Int
    let longitudeE6: Int
    let accuracy: Int
    let timestamp: Int64

    func canReplace(_ previous: SavedPhoneLocation?, now: Date = Date()) -> Bool {
        (-90_000_000...90_000_000).contains(latitudeE6) && (-180_000_000...180_000_000).contains(longitudeE6)
            && (1...100_000).contains(accuracy) && timestamp > (previous?.timestamp ?? 0)
            && Double(timestamp) <= (now.timeIntervalSince1970 + 60) * 1000
    }
}

struct SavedPhoneLocation: Codable {
    // Forget removes the coordinates but a reconnect must not restore the same cached fix.
    let timestamp: Int64
    var fix: LastPhoneLocation?

    init(_ fix: LastPhoneLocation) {
        self.timestamp = fix.timestamp
        self.fix = fix
    }
}

/// Local API for the Droppy droplet: newline-delimited JSON over a `0600` Unix socket in Gossip's Application Support
/// folder. Only a client signed by Droppy's team may connect, checked by audit token, because the socket carries
/// notification content and messages and lets the client act on the phone.
///
/// Server → client:
/// - `state`: devices (online, through the relay or not, battery, Do Not Disturb, hotspot; for a phone whether it is near
///   over Bluetooth, whether it locks this Mac when it leaves, and `network`: `transport` and signal `level`) and the peers
///   this Mac is ringing, on connect and on every change.
/// - `notification.posted` / `notification.removed` as they arrive, plus every active one on connect with `replay: true`.
///   Chats may include `chatId`, `chatTitle`, `messages` and `opensChat`. `conversation.open` and `reply` check the
///   notification's `postedAt` timestamp. `location.clear` forgets the selected phone's optional `state` location.
/// - `media`: a device's now-playing state, or `nowPlaying: null` when it stopped. Artwork only when it changed; this fork's
///   phones add `volume`, `shuffle`, `repeat` and `queue` (`id`, `title`, `artist`, `current`, optional `art`: a 48 px
///   base64 JPEG).
/// - `messages.threads`, `messages.history` (the open conversation) and `messages.status` while the client has Messages open.
/// - `apps`: the phone's launchable apps (package, label, icon as base64 PNG) while the client has asked for them.
/// - `clipboard`: a peer's clipboard just landed on this Mac (`deviceId`, `text` cut to 500 characters, or `image`, a
///   small PNG thumbnail).
/// - `clipboard.history`: what peers copied, from `ClipboardHistoryStore` (`enabled`, `entries`: `id`, `text` cut to 500
///   characters, `date`, `pinned`; pinned first, then newest), on connect and on every change.
/// - `messages.contacts` (`requestId`, `contacts`: `name`, `number`, `phoneId`) answering a `messages.contacts` query.
/// - `send.result` (`deviceId`, `requestId`, `ok`: true, false or null if unconfirmed) for `reply` and `messages.send`.
/// - `state` includes `bridgeVersion` 2: clipboard.pin (`id`, `pinned`), clipboard.remove (`id`), file.retry
///   (`deviceId`, `transferId`), optional UUID `requestId` on sends and `sharing` for preview privacy.
/// - `hotspot.result` (`deviceId`, `ok`) after a `hotspot` request; `error` (`message`) when a mirror or app window fails.
///
/// Client → server: `reply` / `dismiss` (`deviceId`, `id`), `action` (`deviceId`, `id`, `index`), `ring` (`deviceId`),
/// `open` (`target`: pair, mirror, messages), `media` (`action`, optional `seekMs`), `volume` (`direction`, or `level` 0-100),
/// `media.mode` (`shuffle`, `repeat`), `media.queue` (`queueId`), `snooze` (`deviceId`, `id`, `minutes` 1-1440),
/// `messages.open` / `messages.close`, `messages.thread` (`threadId`), `messages.send` (`phoneId`, `address`, `body`),
/// `apps` (`deviceId`), `apps.close`, `app.open` (`deviceId`, `package`), `dnd` (`deviceId`, `enabled`), `hotspot`
/// (`deviceId`, `enabled`), `clipboard.copy` (`id` of a history entry, copied whole), `messages.contacts` (`requestId`,
/// `query`: the contacts matching a name or number), `lockOnLeave` (`deviceId`, `enabled`: asks the phone to arm or
/// disarm Lock on Leave for this Mac), `url.open` (`deviceId`, `url`: an http(s) link the phone opens) and `phone.dial`
/// (`deviceId`, `number`: the phone calls it), `file.send` (`deviceId`, `paths`: up to 20 regular files),
/// `file.respond` (`transferId`, `accept`) and `file.cancel` (`transferId`).
///
/// File transfer, server → client: `file.offer` (`transferId`, `deviceId`, `name`, `size`) while a client is connected,
/// which answers it instead of Gossip's alert, and `file.transfer` (`transferId`, `deviceId`, `name`, `size`, `outgoing`,
/// `state`, `bytes`, and `path` once a received file is in Downloads), at most four times a second per transfer.
///
/// All bookkeeping is on the main queue; each client gets a serial queue for its blocking writes.
final class DroppyBridge {
    static let allowedTeamID = "NARHG44L48"
    private static let maxCommandBytes = 64 * 1024
    private static let openTargets: Set<String> = ["pair", "mirror", "messages"]

    static var socketPath: String {
        let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first!
        return appSupport.appendingPathComponent("Gossip/droppy.sock").path
    }

    private final class Client {
        let fd: Int32
        let writeQueue: DispatchQueue
        var readSource: DispatchSourceRead?
        var observesSharing = false
        var messagesOpen = false
        var buffer = Data()

        init(fd: Int32) {
            self.fd = fd
            self.writeQueue = DispatchQueue(label: "dev.vmd1.gossip.droppybridge.client.\(fd)")
        }
    }

    /// Opens a `connect://` URL in this process (pairing, mirroring and Messages windows). Set by `ConnectApp`.
    var openURLs: (([URL]) -> Void)?

    private weak var transport: TransportManager?
    private let battery: BatterySyncManager
    private let notifications: NotificationMirrorManager
    private let ring: RingManager
    private let media: MediaControlManager
    private let messages: MessagesManager
    private let screenMirror: ScreenMirrorController
    private let hotspot: InstantHotspot
    private let clipboard: ClipboardSyncManager
    private let proximity: BLEProximityMonitor
    private let trusted: TrustedDevicesStore
    private static let locationKey = "find.lastPhoneLocations"
    private var locations: [String: SavedPhoneLocation] = UserDefaults.standard.data(forKey: locationKey)
        .flatMap { try? JSONDecoder().decode([String: SavedPhoneLocation].self, from: $0) } ?? [:] {
        didSet { UserDefaults.standard.set(try? JSONEncoder().encode(locations), forKey: Self.locationKey) }
    }
    private let fileTransfer: FileTransferCoordinator
    private let phoneFiles: PhoneFilesMounts
    /// When each transfer last went out to clients, and in what state, so progress is sent a few times a second.
    private var transferSent: [String: (state: String, at: Date)] = [:]
    /// The phone's song as this Mac's Now Playing session while a client is connected, so Droppy's player follows it.
    private lazy var phoneNowPlaying = PhoneNowPlaying(media: media)

    private var listenFD: Int32 = -1
    private var acceptSource: DispatchSourceRead?
    private var clients: [Int32: Client] = [:]
    private var sharingObserver: AnyCancellable?
    // Redact the initial replay until the first sharing check finishes.
    private var sharing = true
    private var cancellables = Set<AnyCancellable>()
    /// Notifications each phone is still showing, by device id then Android id.
    private var active: [String: [String: NotificationPostedPayload]] = [:]
    /// What each device last reported as now playing, and the artwork already sent for it.
    private var nowPlaying: [String: NowPlayingState] = [:]
    private var sentArtwork: [String: Data] = [:]
    /// Whether the droplet has Messages open, so `MessagesManager` keeps refreshing on its behalf.
    private var messagesOpen: Bool { clients.values.contains(where: \.messagesOpen) }
    /// The phone whose app list the client is looking at (the droplet's settings), `nil` when none is.
    private var appsDeviceId: String?
    /// Each peer's Do Not Disturb, from its `dnd.state` slot.
    private var dnd: [String: Bool] = [:]
    /// How each phone is online (`transport`, signal `level`), from this fork's `network.state` slot.
    private var network: [String: [String: Any]] = [:]

    /// Read from the transport's queue by `NotificationMirrorManager`, so it is kept apart from `clients`.
    private let clientCountLock = NSLock()
    private var clientCount = 0
    var hasClients: Bool { clientCountLock.withLock { clientCount > 0 } }

    init(transport: TransportManager, battery: BatterySyncManager, notifications: NotificationMirrorManager,
         ring: RingManager, media: MediaControlManager, messages: MessagesManager, screenMirror: ScreenMirrorController,
         hotspot: InstantHotspot, clipboard: ClipboardSyncManager, proximity: BLEProximityMonitor,
         fileTransfer: FileTransferCoordinator, phoneFiles: PhoneFilesMounts, trusted: TrustedDevicesStore = .shared) {
        self.fileTransfer = fileTransfer
        self.phoneFiles = phoneFiles
        self.transport = transport
        self.battery = battery
        self.notifications = notifications
        self.ring = ring
        self.media = media
        self.messages = messages
        self.screenMirror = screenMirror
        self.hotspot = hotspot
        self.clipboard = clipboard
        self.proximity = proximity
        self.trusted = trusted
    }

    func start() {
        // A test host skips SingleInstanceGuard; binding here would unlink the running Gossip's socket.
        guard ProcessInfo.processInfo.environment["XCTestConfigurationFilePath"] == nil else { return }
        guard listenFD < 0, let transport else { return }
        guard openListener() else { return }

        transport.router.register(prefix: "device.location") { [weak self] envelope in
            guard envelope.type == "device.location", !envelope.broadcast,
                  envelope.recipientId == IdentityKeyStore.shared.deviceId else { return }
            DispatchQueue.main.async {
                guard let self, FeatureSettings.shared.isEnabled(.findDevice),
                      self.trusted.devices.contains(where: { $0.deviceId == envelope.senderId && $0.deviceType == .androidPhone }),
                      let fix = try? self.notifications.decode(LastPhoneLocation.self, from: envelope.payload),
                      fix.canReplace(self.locations[envelope.senderId]) else { return }
                self.locations[envelope.senderId] = SavedPhoneLocation(fix)
                self.broadcastState()
            }
        }
        Publishers.CombineLatest(trusted.$devices, FeatureSettings.shared.$version)
            .receive(on: DispatchQueue.main)
            .sink { [weak self] devices, _ in
                guard let self else { return }
                let phones = Set(devices.filter { $0.deviceType == .androidPhone }.map(\.deviceId))
                for id in locations.keys where !phones.contains(id) || !FeatureSettings.shared.isEnabled(.findDevice) {
                    locations[id] = nil
                }
                broadcastState()
            }.store(in: &cancellables)
        transport.router.register(prefix: "notification.posted") { [weak self] envelope in
            DispatchQueue.main.async { self?.handlePosted(envelope) }
        }
        transport.router.register(prefix: "notification.removed") { [weak self] envelope in
            DispatchQueue.main.async { self?.handleRemoved(envelope) }
        }
        transport.router.register(prefix: "notification.reply_result") { [weak self] envelope in
            guard envelope.type == "notification.reply_result",
                  let id = envelope.payload["attemptId"]?.stringValue, UUID(uuidString: id) != nil,
                  let ok = envelope.payload["ok"]?.boolValue else { return }
            DispatchQueue.main.async { self?.sendResult(id, deviceId: envelope.senderId, ok: ok) }
        }
        messages.sendResults.sink { [weak self] result in
            self?.sendResult(result.attempt, deviceId: result.phoneId, ok: result.ok)
        }.store(in: &cancellables)
        transport.addOnStateChanged { [weak self] change in
            guard let self else { return }
            if change.slot == "notification.active" {
                handleActive(deviceId: change.deviceId, valueJSON: change.valueJSON)
            } else if change.slot == GossipCoreKit.dndSlot() {
                let value = change.valueJSON.flatMap { try? JSONSerialization.jsonObject(with: Data($0.utf8)) as? [String: Any] }
                dnd[change.deviceId] = value?["enabled"] as? Bool
                broadcastState()
            } else if change.slot == "network.state" {
                let value = change.valueJSON.flatMap { try? JSONSerialization.jsonObject(with: Data($0.utf8)) as? [String: Any] }
                if let transport = value?["transport"] as? String, ["wifi", "cellular", "ethernet", "none"].contains(transport) {
                    var entry: [String: Any] = ["transport": transport]
                    if let level = value?["level"] as? Int, (0...4).contains(level) { entry["level"] = level }
                    network[change.deviceId] = entry
                } else {
                    network[change.deviceId] = nil
                }
                broadcastState()
            }
        }
        clipboard.onRemoteCopy = { [weak self] deviceId, text, png in
            DispatchQueue.main.async { self?.broadcastClipboard(from: deviceId, text: text, png: png) }
        }
        // Entries and the on/off switch both come through `objectWillChange`; read them on the next turn.
        ClipboardHistoryStore.shared.objectWillChange
            .receive(on: DispatchQueue.main)
            .sink { [weak self] in self?.broadcastClipboardHistory() }
            .store(in: &cancellables)

        // `@Published` fires before the new value is stored, so read it on the next main-queue turn.
        Publishers.Merge4(
            transport.$connectedDeviceIds.map { _ in () },
            transport.$relayedDeviceIds.map { _ in () },
            battery.$batteryBySenderId.map { _ in () },
            ring.$ringingPeers.map { _ in () }
        )
        .receive(on: DispatchQueue.main)
        .sink { [weak self] in self?.broadcastState() }
        .store(in: &cancellables)

        proximity.$nearbyDeviceIds
            .removeDuplicates()
            .receive(on: DispatchQueue.main)
            .sink { [weak self] _ in self?.broadcastState() }
            .store(in: &cancellables)

        fileTransfer.offerHandler = { [weak self] offer in
            guard let self, !self.clients.isEmpty else { return false }
            self.broadcast(["type": "file.offer", "transferId": offer.transferId, "deviceId": offer.peerId,
                            "name": offer.name, "size": offer.size])
            return true
        }
        fileTransfer.changes
            .sink { [weak self] info in self?.transferChanged(info) }
            .store(in: &cancellables)

        media.$nowPlayingByDevice
            .receive(on: DispatchQueue.main)
            .sink { [weak self] latest in self?.mediaChanged(latest) }
            .store(in: &cancellables)

        Publishers.Merge3(
            messages.$threads.map { _ in () },
            messages.$error.map { _ in () },
            messages.$loading.map { _ in () }
        )
        .receive(on: DispatchQueue.main)
        .sink { [weak self] in self?.broadcastThreads() }
        .store(in: &cancellables)

        // The BLE monitor publishes on every advertisement; only an actual change of a phone's hotspot is news.
        hotspot.objectWillChange
            .debounce(for: .milliseconds(300), scheduler: DispatchQueue.main)
            .map { [weak self] in self?.hotspotStates() ?? [:] }
            .removeDuplicates()
            .sink { [weak self] _ in self?.broadcastState() }
            .store(in: &cancellables)

        screenMirror.$lastError
            .compactMap { $0 }
            .receive(on: DispatchQueue.main)
            .sink { [weak self] message in self?.broadcast(["type": "error", "message": message]) }
            .store(in: &cancellables)

        // Icons arrive in batches right after the list; one broadcast for the lot.
        Publishers.Merge3(
            screenMirror.$appsByDevice.map { _ in () },
            screenMirror.$iconsByDevice.map { _ in () },
            screenMirror.$appsError.map { _ in () }
        )
        .debounce(for: .milliseconds(300), scheduler: DispatchQueue.main)
        .sink { [weak self] in self?.broadcastApps() }
        .store(in: &cancellables)

        messages.$conversations
            .map { $0[.droppy] }
            .removeDuplicates()
            .receive(on: DispatchQueue.main)
            .sink { [weak self] _ in self?.broadcastHistory() }
            .store(in: &cancellables)
    }

    // MARK: - Socket

    private func openListener() -> Bool {
        let path = Self.socketPath
        let dir = (path as NSString).deletingLastPathComponent
        try? FileManager.default.createDirectory(atPath: dir, withIntermediateDirectories: true,
                                                 attributes: [.posixPermissions: 0o700])
        unlink(path)

        let fd = socket(AF_UNIX, SOCK_STREAM, 0)
        guard fd >= 0 else { gossipError("Gossip: droppy bridge socket() failed: \(errno)"); return false }

        var addr = sockaddr_un()
        addr.sun_family = sa_family_t(AF_UNIX)
        let pathBytes = Array(path.utf8)
        guard pathBytes.count < MemoryLayout.size(ofValue: addr.sun_path) else {
            gossipError("Gossip: droppy bridge socket path too long")
            close(fd)
            return false
        }
        withUnsafeMutableBytes(of: &addr.sun_path) { raw in
            raw.copyBytes(from: pathBytes)
            raw[pathBytes.count] = 0
        }
        let bound = withUnsafePointer(to: &addr) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { bind(fd, $0, socklen_t(MemoryLayout<sockaddr_un>.size)) }
        }
        guard bound == 0, chmod(path, 0o600) == 0, listen(fd, 4) == 0 else {
            gossipError("Gossip: droppy bridge bind/listen failed: \(errno)")
            close(fd)
            return false
        }

        listenFD = fd
        let source = DispatchSource.makeReadSource(fileDescriptor: fd, queue: .main)
        source.setEventHandler { [weak self] in self?.acceptClient() }
        source.resume()
        acceptSource = source
        NSLog("Gossip: droppy bridge listening on \(path)")
        return true
    }

    private func acceptClient() {
        let fd = accept(listenFD, nil, nil)
        guard fd >= 0 else { return }
        var on: Int32 = 1
        setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &on, socklen_t(MemoryLayout<Int32>.size))
        guard Self.peerIsDroppy(fd) else {
            gossipError("Gossip: droppy bridge refused a client not signed by team \(Self.allowedTeamID)")
            close(fd)
            return
        }

        let client = Client(fd: fd)
        let source = DispatchSource.makeReadSource(fileDescriptor: fd, queue: .main)
        source.setEventHandler { [weak self, weak client] in
            guard let self, let client else { return }
            self.read(from: client)
        }
        source.setCancelHandler { close(fd) }
        client.readSource = source
        clients[fd] = client
        clientCountLock.withLock { clientCount = clients.count }
        source.resume()
        updateNowPlaying()

        send(stateMessage(), to: client)
        // `replay` marks what was already showing, so the client lists it without announcing it as new.
        for (deviceId, byId) in active {
            for posted in byId.values {
                var message = postedMessage(deviceId: deviceId, posted)
                message["replay"] = true
                send(message, to: client)
            }
        }
        for (deviceId, state) in nowPlaying {
            send(mediaMessage(deviceId: deviceId, state, includeArtwork: true), to: client)
        }
        send(clipboardHistoryMessage(), to: client)
    }

    /// The connecting process must be signed by Droppy's team (Droppy and Droppy Playground both are). Checked by audit
    /// token rather than pid, which a process could recycle between `accept` and the check.
    private static func peerIsDroppy(_ fd: Int32) -> Bool {
        var token = audit_token_t()
        var length = socklen_t(MemoryLayout<audit_token_t>.size)
        guard getsockopt(fd, SOL_LOCAL, LOCAL_PEERTOKEN, &token, &length) == 0 else { return false }
        let tokenData = withUnsafeBytes(of: &token) { Data($0) }

        var code: SecCode?
        guard SecCodeCopyGuestWithAttributes(nil, [kSecGuestAttributeAudit: tokenData] as CFDictionary, [], &code) == errSecSuccess,
              let code else { return false }
        var requirement: SecRequirement?
        let text = "anchor apple generic and certificate leaf[subject.OU] = \"\(allowedTeamID)\"" as CFString
        guard SecRequirementCreateWithString(text, [], &requirement) == errSecSuccess, let requirement else { return false }
        return SecCodeCheckValidity(code, [], requirement) == errSecSuccess
    }

    private func read(from client: Client) {
        var chunk = [UInt8](repeating: 0, count: 16 * 1024)
        let count = Darwin.read(client.fd, &chunk, chunk.count)
        guard count > 0 else { drop(client); return }
        client.buffer.append(contentsOf: chunk[0..<count])
        while let newline = client.buffer.firstIndex(of: 0x0A) {
            let line = client.buffer[client.buffer.startIndex..<newline]
            client.buffer.removeSubrange(client.buffer.startIndex...newline)
            handleCommand(Data(line), from: client)
        }
        if client.buffer.count > Self.maxCommandBytes { drop(client) }
    }

    private func drop(_ client: Client) {
        guard clients.removeValue(forKey: client.fd) != nil else { return }
        clientCountLock.withLock { clientCount = clients.count }
        updateNowPlaying()
        client.readSource?.cancel()
        if client.messagesOpen, !messagesOpen { messages.close(.droppy) }
        if clients.isEmpty { appsDeviceId = nil }
        if client.observesSharing { updateSharingObserver() }
    }

    private func send(_ message: [String: Any], to client: Client) {
        guard JSONSerialization.isValidJSONObject(message),
              var data = try? JSONSerialization.data(withJSONObject: message) else { return }
        data.append(0x0A)
        let fd = client.fd
        client.writeQueue.async {
            data.withUnsafeBytes { raw in
                var offset = 0
                while offset < raw.count {
                    let written = write(fd, raw.baseAddress! + offset, raw.count - offset)
                    if written <= 0 { return }
                    offset += written
                }
            }
        }
    }

    private func transferChanged(_ info: FileTransferInfo) {
        let now = Date()
        if let last = transferSent[info.transferId], last.state == info.state, now.timeIntervalSince(last.at) < 0.25 { return }
        transferSent[info.transferId] = (info.state, now)
        if ["done", "failed", "rejected", "cancelled"].contains(info.state) { transferSent[info.transferId] = nil }
        var message: [String: Any] = ["type": "file.transfer", "transferId": info.transferId, "deviceId": info.peerId,
                                      "name": info.name, "size": info.size, "outgoing": info.outgoing,
                                      "state": info.state, "bytes": info.bytes]
        if !info.outgoing, info.state == "done",
           let downloads = FileManager.default.urls(for: .downloadsDirectory, in: .userDomainMask).first {
            message["path"] = downloads.appendingPathComponent(info.name).path
        }
        broadcast(message)
    }

    private func broadcast(_ message: [String: Any]) {
        for client in clients.values { send(message, to: client) }
    }

    // MARK: - Commands

    /// macOS has no universal capture flag. Match mirroring and active sharing controls,
    /// never the mere presence of a meeting app. No screen pixels or titles leave the Mac.
    static func sharingIndicator(owner: String, title: String) -> Bool {
        if owner == "Control Center" || owner == "ControlCenter" {
            return title.contains("AudioVideoModule") || title.contains("ScreenSharing")
        }
        return ["is sharing your screen", "you are screen sharing", "stop sharing", "sharing your entire screen",
                "está compartiendo tu pantalla", "dejar de compartir"].contains { title.localizedCaseInsensitiveContains($0) }
    }

    private static func screenShared() -> Bool {
        if CGDisplayIsInMirrorSet(CGMainDisplayID()) != 0 { return true }
        let windows = CGWindowListCopyWindowInfo([.optionOnScreenOnly, .excludeDesktopElements], kCGNullWindowID) as? [[String: Any]]
        return windows?.contains {
            guard let owner = $0[kCGWindowOwnerName as String] as? String,
                  let title = $0[kCGWindowName as String] as? String else { return false }
            return sharingIndicator(owner: owner, title: title)
        } == true
    }

    private func updateSharingObserver() {
        guard clients.values.contains(where: \.observesSharing) else {
            sharingObserver = nil
            sharing = true
            return
        }
        guard sharingObserver == nil else { return }
        sharingObserver = Timer.publish(every: 2, tolerance: 0.3, on: .main, in: .common)
            .autoconnect().prepend(Date())
            .receive(on: DispatchQueue(label: "dev.vmd1.gossip.sharing", qos: .utility))
            .map { _ in Self.screenShared() }.removeDuplicates()
            .receive(on: DispatchQueue.main)
            .sink { [weak self] shared in
                self?.sharing = shared
                self?.broadcastState()
            }
    }

    private func sendResult(_ id: String, deviceId: String, ok: Bool?) {
        broadcast(["type": "send.result", "requestId": id, "deviceId": deviceId, "ok": ok.map { $0 as Any } ?? NSNull()])
    }

    private func handleCommand(_ data: Data, from client: Client) {
        guard let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let type = object["type"] as? String else { return }
        let string = { (key: String, limit: Int) -> String? in
            guard let value = object[key] as? String, !value.isEmpty, value.count <= limit else { return nil }
            return value
        }
        let isTrusted = { (deviceId: String) in self.trusted.devices.contains { $0.deviceId == deviceId } }

        switch type {
        case "privacy.observe":
            guard let enabled = object["enabled"] as? Bool else { return }
            client.observesSharing = enabled
            updateSharingObserver()
        case "conversation.open":
            guard let device = string("deviceId", 200), isTrusted(device), let id = string("id", 1000),
                  let current = active[device]?[id], current.timestamp == object["postedAt"] as? Int64,
                  let chat = current.chatDestination,
                  let app = NSWorkspace.shared.urlForApplication(withBundleIdentifier: chat.bundle) else {
                send(["type": "error", "message": "This chat is no longer available."], to: client)
                return
            }
            NSWorkspace.shared.open([chat.url], withApplicationAt: app, configuration: .init()) { _, error in
                if error != nil { DispatchQueue.main.async { NSWorkspace.shared.open(app) } }
            }
        case "reply":
            guard let deviceId = string("deviceId", 200), isTrusted(deviceId), let id = string("id", 1000),
                  let text = string("text", 4000) else { return }
            let attempt = string("requestId", 36).flatMap(UUID.init(uuidString:)) ?? UUID()
            let postedAt = object["postedAt"] as? Int64
            if (object["postedAt"] != nil && (postedAt == nil || active[deviceId]?[id]?.timestamp != postedAt))
                || !notifications.sendReply(id: id, text: text, to: deviceId, attemptId: attempt.uuidString, postedAt: postedAt) {
                sendResult(attempt.uuidString, deviceId: deviceId, ok: false)
            }
        case "dismiss":
            guard let deviceId = string("deviceId", 200), isTrusted(deviceId), let id = string("id", 1000) else { return }
            notifications.sendDismiss(id: id, to: deviceId)
        case "action":
            guard let deviceId = string("deviceId", 200), isTrusted(deviceId), let id = string("id", 1000),
                  let index = object["index"] as? Int, (0..<10).contains(index) else { return }
            notifications.sendAction(id: id, index: index, to: deviceId)
        case "location.clear":
            guard let id = string("deviceId", 200), isTrusted(id) else { return }
            locations[id]?.fix = nil
            broadcastState()
        case "ring":
            guard let deviceId = string("deviceId", 200), isTrusted(deviceId) else { return }
            ring.toggleRing(deviceId)
        case "open":
            guard let target = string("target", 20), Self.openTargets.contains(target),
                  let url = URL(string: "connect://\(target)") else { return }
            openURLs?([url])
        case "media":
            guard let action = string("action", 20).flatMap(MediaCommandAction.init(rawValue:)) else { return }
            // A seek travels with the command that keeps the current state: play while playing, pause while paused.
            let seekMs = (object["seekMs"] as? Int).map { max(0, $0) }
            media.sendCommand(action, seekMs: seekMs)
        case "volume":
            if let level = object["level"] as? Int {
                media.sendVolume(min(100, max(0, level)))
                return
            }
            guard let direction = string("direction", 4), direction == "up" || direction == "down" else { return }
            media.sendVolume(up: direction == "up")
        case "media.mode":
            let repeatMode = string("repeat", 3).flatMap { ["off", "all", "one"].contains($0) ? $0 : nil }
            media.sendMode(shuffle: object["shuffle"] as? Bool, repeatMode: repeatMode)
        case "media.queue":
            guard let queueId = string("queueId", 32) else { return }
            media.sendQueuePlay(queueId)
        case "snooze":
            // Hidden on the phone for a while; Android posts it again afterwards, and it is mirrored again.
            guard let deviceId = string("deviceId", 200), isTrusted(deviceId), let id = string("id", 1000),
                  let minutes = object["minutes"] as? Int, (1...1440).contains(minutes) else { return }
            try? transport?.send(envelope: Envelope(type: "notification.snooze", senderId: IdentityKeyStore.shared.deviceId,
                                                    recipientId: deviceId,
                                                    payload: .object(["id": .string(id), "durationMs": .number(Double(minutes * 60_000))])))
        case "messages.open":
            client.messagesOpen = true
            messages.open(.droppy)
            broadcastThreads()
            broadcastHistory()
        case "messages.close":
            client.messagesOpen = false
            if !messagesOpen { messages.close(.droppy) }
        case "messages.thread":
            guard let threadId = string("threadId", 400), messages.threads.contains(where: { $0.id == threadId }) else { return }
            if messages.conversations[.droppy]?.threadId == threadId { broadcastHistory() }
            else { messages.openThread(threadId, in: .droppy) }
        case "messages.contacts":
            // Names for the droplet's recipient field and its AI tool, from the contacts Gossip keeps; a pure query.
            guard let requestId = string("requestId", 64), let query = string("query", 100) else { return }
            let contacts = messages.suggestions(for: query).map { ["name": $0.contact.name, "number": $0.number, "phoneId": $0.phoneId] }
            broadcast(["type": "messages.contacts", "requestId": requestId, "contacts": contacts])
        case "lockOnLeave":
            // The phone arms Lock on Leave for the computers it lists, so the switch is a request to the phone.
            guard let deviceId = string("deviceId", 200), isTrusted(deviceId), let enabled = object["enabled"] as? Bool else { return }
            try? transport?.send(envelope: Envelope(type: "lock_on_leave.set", senderId: IdentityKeyStore.shared.deviceId,
                                                    recipientId: deviceId, payload: .object(["enabled": .bool(enabled)])))
        case "url.open":
            guard let deviceId = string("deviceId", 200), isTrusted(deviceId), let url = string("url", 2048),
                  let scheme = URL(string: url)?.scheme?.lowercased(), scheme == "http" || scheme == "https" else { return }
            try? transport?.send(envelope: Envelope(type: "url.open", senderId: IdentityKeyStore.shared.deviceId,
                                                    recipientId: deviceId, payload: .object(["url": .string(url)])))
        case "phone.dial":
            guard let deviceId = string("deviceId", 200), isTrusted(deviceId), let number = string("number", 64) else { return }
            try? transport?.send(envelope: Envelope(type: "phone.dial", senderId: IdentityKeyStore.shared.deviceId,
                                                    recipientId: deviceId, payload: .object(["number": .string(number)])))
        case "file.send":
            guard let deviceId = string("deviceId", 200), let device = trusted.devices.first(where: { $0.deviceId == deviceId }),
                  let paths = object["paths"] as? [String], (1...20).contains(paths.count) else { return }
            let urls = paths.map { URL(fileURLWithPath: $0) }.filter { url in
                (try? url.resourceValues(forKeys: [.isRegularFileKey]).isRegularFile) == true
            }
            if !urls.isEmpty { fileTransfer.send(urls, to: device) }
        case "files.show":
            // The phone's storage in Finder; a refusal goes back so the droplet can say what to turn on.
            guard let deviceId = string("deviceId", 200), let device = trusted.devices.first(where: { $0.deviceId == deviceId }) else { return }
            Task { @MainActor [weak self] in
                do {
                    try await self?.phoneFiles.show(deviceId: deviceId, name: device.deviceName)
                } catch {
                    let reason: String
                    switch error as? PhoneFilesError {
                    case .refused(let why): reason = why
                    case .notFound: reason = "not_found"
                    case .timeout, nil: reason = "timeout"
                    }
                    self?.broadcast(["type": "files.error", "deviceId": deviceId, "reason": reason])
                }
            }
        case "file.respond":
            guard let id = string("transferId", 100), let accept = object["accept"] as? Bool else { return }
            fileTransfer.respond(id, accept: accept)
        case "file.cancel":
            guard let id = string("transferId", 100) else { return }
            fileTransfer.cancel(id)
        case "file.retry":
            guard let id = string("transferId", 64), let deviceId = string("deviceId", 200), isTrusted(deviceId) else { return }
            fileTransfer.manager.retry(id, to: deviceId) { [weak self] reason in
                DispatchQueue.main.async { self?.broadcast(["type": "error", "message": reason]) }
            }
        case "messages.send":
            guard let phoneId = string("phoneId", 200), isTrusted(phoneId), let address = string("address", 64),
                  let body = string("body", 2000) else { return }
            let attempt = string("requestId", 36).flatMap(UUID.init(uuidString:)) ?? UUID()
            guard FeatureSettings.shared.isEnabled(.messages), body.utf16.count <= 1600,
                  !body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
                sendResult(attempt.uuidString, deviceId: phoneId, ok: false)
                return
            }
            let thread = messages.thread(forAddress: address, phoneId: phoneId)
            if messages.conversations[.droppy]?.threadId != thread?.id { messages.openThread(thread?.id, in: .droppy) }
            messages.send(body: body, to: address, via: phoneId, attempt: attempt.uuidString, from: .droppy)
        case "apps":
            // What Gossip already has right away, then the phone's fresh list and any new icons.
            guard let deviceId = string("deviceId", 200), isTrusted(deviceId), let transport else { return }
            appsDeviceId = deviceId
            broadcastApps()
            screenMirror.requestApps(deviceId: deviceId, transport: transport)
        case "apps.close":
            appsDeviceId = nil
        case "app.open":
            // A phone app as its own Mac window; one already open comes forward.
            guard let deviceId = string("deviceId", 200), isTrusted(deviceId), let package = string("package", 200),
                  let transport, let device = trusted.devices.first(where: { $0.deviceId == deviceId }) else { return }
            let label = screenMirror.appsByDevice[deviceId]?.first { $0.package == package }?.label ?? package
            let wasOpen = screenMirror.isAppOpen(package, on: deviceId)
            screenMirror.start(deviceId: deviceId, deviceName: device.deviceName, transport: transport,
                               app: .init(package: package, label: label))
            if wasOpen { NSApp.activate(ignoringOtherApps: true) }
        case "dnd":
            guard let deviceId = string("deviceId", 200), isTrusted(deviceId), let enabled = object["enabled"] as? Bool else { return }
            try? transport?.send(envelope: Envelope(type: "dnd.set", senderId: IdentityKeyStore.shared.deviceId,
                                                    recipientId: deviceId, payload: .object(["enabled": .bool(enabled)])))
        case "hotspot":
            guard let deviceId = string("deviceId", 200), isTrusted(deviceId), let enabled = object["enabled"] as? Bool else { return }
            hotspot.request(deviceId, enable: enabled) { [weak self] ok in
                self?.broadcast(["type": "hotspot.result", "deviceId": deviceId, "ok": ok])
            }
        case "clipboard.copy", "clipboard.pin", "clipboard.remove":
            // Only what the client was shown: a peer's copy, by id, so the whole text and not the 500-character preview.
            guard let id = string("id", 64).flatMap(UUID.init(uuidString:)),
                  let entry = ClipboardHistoryStore.shared.entries.first(where: { $0.id == id && $0.remote && !$0.isImage }) else { return }
            if type == "clipboard.remove" {
                ClipboardHistoryStore.shared.remove(id)
            } else if type == "clipboard.pin" {
                guard let pinned = object["pinned"] as? Bool, pinned != entry.pinned else { return }
                ClipboardHistoryStore.shared.togglePin(id)
            } else if clipboard.copyFromHistory(entry.text) {
                send(["type": "clipboard.copied", "id": id.uuidString], to: client)
            } else {
                send(["type": "error", "message": "Couldn't copy to the Mac clipboard."], to: client)
            }
        default:
            break
        }
    }

    // MARK: - Notifications

    private func handlePosted(_ envelope: Envelope) {
        guard let posted = try? notifications.decode(NotificationPostedPayload.self, from: envelope.payload) else { return }
        active[envelope.senderId, default: [:]][posted.id] = posted
        broadcast(postedMessage(deviceId: envelope.senderId, posted))
    }

    private func handleRemoved(_ envelope: Envelope) {
        guard let removed = try? notifications.decode(NotificationRemovedPayload.self, from: envelope.payload) else { return }
        forget(deviceId: envelope.senderId, id: removed.id)
    }

    /// The phone's list of what it still shows; anything else was a lost `notification.removed`.
    private func handleActive(deviceId: String, valueJSON: String?) {
        let ids = valueJSON
            .flatMap { try? JSONDecoder().decode(NotificationSyncPayload.self, from: Data($0.utf8)) }?.ids ?? []
        let live = Set(ids)
        for id in (active[deviceId] ?? [:]).keys where !live.contains(id) {
            forget(deviceId: deviceId, id: id)
        }
    }

    private func forget(deviceId: String, id: String) {
        guard active[deviceId]?.removeValue(forKey: id) != nil else { return }
        broadcast(["type": "notification.removed", "deviceId": deviceId, "id": id])
    }

    private func postedMessage(deviceId: String, _ posted: NotificationPostedPayload) -> [String: Any] {
        var message: [String: Any] = [
            "type": "notification.posted",
            "deviceId": deviceId,
            "id": posted.id,
            "appPackage": posted.appPackage,
            "appName": posted.appName,
            "title": posted.title,
            "body": posted.body,
            "hasReply": posted.hasReplyAction,
            "timestamp": posted.timestamp,
        ]
        if let icon = posted.iconBase64 { message["iconBase64"] = icon }
        if let avatar = posted.avatarBase64 { message["avatarBase64"] = avatar }
        if let picture = posted.pictureBase64 { message["pictureBase64"] = picture }
        if let actions = posted.actions, !actions.isEmpty {
            message["actions"] = actions.map { ["index": $0.index, "title": $0.title] as [String: Any] }
        }
        if let replies = posted.smartReplies, !replies.isEmpty { message["smartReplies"] = replies }
        if let id = posted.chatId, !id.isEmpty, id.count <= 256 { message["chatId"] = id }
        if let title = posted.chatTitle, !title.isEmpty { message["chatTitle"] = String(title.prefix(160)) }
        if let messages = posted.messages {
            message["messages"] = messages.suffix(20).map { item -> [String: Any] in
                var row: [String: Any] = ["timestamp": item.timestamp, "text": String(item.text.prefix(2000)), "outgoing": item.outgoing]
                if let sender = item.sender { row["sender"] = String(sender.prefix(128)) }
                return row
            }
        }
        if posted.chatDestination != nil { message["opensChat"] = true }
        let links = posted.webLinks
        if !links.isEmpty { message["links"] = links.map(\.absoluteString) }
        if let live = posted.live {
            var entry: [String: Any] = [
                "indeterminate": live.indeterminate ?? false,
                "countDown": live.countDown ?? false,
                "promoted": live.promoted ?? false,
            ]
            if let category = live.category { entry["category"] = category }
            if let progress = live.progress { entry["progress"] = progress }
            if let max = live.max { entry["progressMax"] = max }
            if let base = live.chronometerBase { entry["chronometerBaseMs"] = base }
            message["live"] = entry
        }
        return message
    }

    // MARK: - Media

    private func updateNowPlaying() {
        phoneNowPlaying.update(media.nowPlaying, enabled: !clients.isEmpty)
    }

    private func mediaChanged(_ latest: [String: NowPlayingState]) {
        defer { updateNowPlaying() }
        for (deviceId, state) in latest where nowPlaying[deviceId] != state {
            nowPlaying[deviceId] = state
            let artworkChanged = sentArtwork[deviceId] != state.artworkData
            sentArtwork[deviceId] = state.artworkData
            broadcast(mediaMessage(deviceId: deviceId, state, includeArtwork: artworkChanged))
        }
        for deviceId in nowPlaying.keys where latest[deviceId] == nil {
            nowPlaying[deviceId] = nil
            sentArtwork[deviceId] = nil
            broadcast(["type": "media", "deviceId": deviceId, "nowPlaying": NSNull()])
        }
    }

    private func mediaMessage(deviceId: String, _ state: NowPlayingState, includeArtwork: Bool) -> [String: Any] {
        var playing: [String: Any] = [
            "title": state.title,
            "artist": state.artist,
            "isPlaying": state.isPlaying,
            "positionMs": state.positionMs,
            "durationMs": state.durationMs,
            "packageName": state.packageName,
        ]
        if includeArtwork, let artwork = state.artworkData { playing["artworkBase64"] = artwork.base64EncodedString() }
        if let volume = state.extras.volume { playing["volume"] = volume }
        if let shuffle = state.extras.shuffle { playing["shuffle"] = shuffle }
        if let repeatMode = state.extras.repeatMode { playing["repeat"] = repeatMode }
        if let queue = state.extras.queue {
            playing["queue"] = queue.map { entry -> [String: Any] in
                var row: [String: Any] = ["id": entry.id, "title": entry.title, "artist": entry.artist ?? "",
                                          "current": entry.current ?? false]
                if let art = entry.art { row["art"] = art }
                return row
            }
        }
        return ["type": "media", "deviceId": deviceId, "nowPlaying": playing]
    }

    // MARK: - Messages

    private func broadcastThreads() {
        guard messagesOpen else { return }
        let threads: [[String: Any]] = messages.threads.prefix(100).map { thread in
            [
                "id": thread.id,
                "phoneId": thread.phoneId,
                "title": thread.title,
                "address": thread.address,
                "snippet": thread.snippet,
                "date": thread.date.timeIntervalSince1970,
                "outgoing": thread.outgoing,
                "unread": thread.unread,
            ]
        }
        var status: [String: Any] = ["type": "messages.status", "loading": messages.loading]
        if let error = messages.error { status["error"] = error }
        for client in clients.values where client.messagesOpen {
            send(["type": "messages.threads", "threads": threads], to: client)
            send(status, to: client)
        }
    }

    private func broadcastHistory() {
        guard messagesOpen, let conversation = messages.conversations[.droppy], let threadId = conversation.threadId else { return }
        let items: [[String: Any]] = conversation.messages.suffix(100).map { message in
            [
                "id": message.id,
                "date": message.date.timeIntervalSince1970,
                "outgoing": message.outgoing,
                "body": message.body,
                "sending": message.sending,
                "failed": message.failed,
                "unconfirmed": message.unconfirmed == true,
            ]
        }
        for client in clients.values where client.messagesOpen {
            send(["type": "messages.history", "threadId": threadId, "messages": items], to: client)
        }
    }

    // MARK: - State

    private func broadcastClipboard(from deviceId: String, text: String?, png: Data?) {
        var message: [String: Any] = ["type": "clipboard", "deviceId": deviceId]
        if let text { message["text"] = String(text.prefix(500)) }
        if let png, let thumbnail = Self.thumbnail(png, maxSide: 240) { message["image"] = thumbnail.base64EncodedString() }
        guard message.count > 2 else { return }
        broadcast(message)
    }

    private func broadcastClipboardHistory() {
        guard !clients.isEmpty else { return }
        broadcast(clipboardHistoryMessage())
    }

    /// Only text peers copied: this Mac's own copies are already in Droppy's clipboard history, and an image entry's
    /// `text` is just a label ("Image 800×600").
    private func clipboardHistoryMessage() -> [String: Any] {
        let store = ClipboardHistoryStore.shared
        let entries: [[String: Any]] = store.filtered("").filter { $0.remote && !$0.isImage }.prefix(100).map { entry in
            [
                "id": entry.id.uuidString,
                "text": String(entry.text.prefix(500)),
                "date": entry.date.timeIntervalSince1970,
                "pinned": entry.pinned,
            ]
        }
        return ["type": "clipboard.history", "enabled": store.isEnabled, "entries": entries]
    }

    /// A PNG no larger than `maxSide` on its long edge, for a preview.
    private static func thumbnail(_ png: Data, maxSide: CGFloat) -> Data? {
        guard let image = NSImage(data: png), image.size.width > 0, image.size.height > 0 else { return nil }
        let scale = min(1, maxSide / max(image.size.width, image.size.height))
        let size = NSSize(width: (image.size.width * scale).rounded(), height: (image.size.height * scale).rounded())
        guard let rep = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: Int(size.width), pixelsHigh: Int(size.height),
                                         bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true, isPlanar: false,
                                         colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0) else { return nil }
        NSGraphicsContext.saveGraphicsState()
        NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: rep)
        image.draw(in: NSRect(origin: .zero, size: size))
        NSGraphicsContext.restoreGraphicsState()
        return rep.representation(using: .png, properties: [:])
    }

    /// Each phone's hotspot as the menu bar shows it: `"on"`, `"on <ssid>"` or `"off"`; phones with no reading left out.
    private func hotspotStates() -> [String: String] {
        guard FeatureSettings.shared.isEnabled(.hotspot) else { return [:] }
        var states: [String: String] = [:]
        for device in trusted.devices where device.deviceType == .androidPhone {
            guard let state = hotspot.state(for: device.deviceId) else { continue }
            states[device.deviceId] = state.enabled ? (state.ssid.map { "on \($0)" } ?? "on") : "off"
        }
        return states
    }

    private func broadcastApps() {
        guard let deviceId = appsDeviceId, let apps = screenMirror.appsByDevice[deviceId] else {
            if let deviceId = appsDeviceId, let error = screenMirror.appsError[deviceId] {
                broadcast(["type": "apps", "deviceId": deviceId, "apps": [], "error": error])
            }
            return
        }
        let icons = screenMirror.iconsByDevice[deviceId] ?? [:]
        let list: [[String: Any]] = apps.map { app in
            var entry: [String: Any] = ["package": app.package, "label": app.label]
            if let tiff = icons[app.package]?.tiffRepresentation,
               let png = NSBitmapImageRep(data: tiff)?.representation(using: .png, properties: [:]) {
                entry["icon"] = png.base64EncodedString()
            }
            return entry
        }
        broadcast(["type": "apps", "deviceId": deviceId, "apps": list])
    }

    private func broadcastState() {
        guard !clients.isEmpty else { return }
        broadcast(stateMessage())
    }

    private func stateMessage() -> [String: Any] {
        let online = transport?.connectedDeviceIds ?? []
        let relayed = transport?.relayedDeviceIds ?? []
        let hotspots = FeatureSettings.shared.isEnabled(.hotspot)
            ? Dictionary(uniqueKeysWithValues: trusted.devices.filter { $0.deviceType == .androidPhone }
                .compactMap { device in hotspot.state(for: device.deviceId).map { (device.deviceId, $0) } })
            : [:]
        let devices: [[String: Any]] = trusted.devices.map { device in
            var entry: [String: Any] = [
                "id": device.deviceId,
                "name": device.deviceName,
                "type": device.deviceType.rawValue,
                "online": online.contains(device.deviceId) || relayed.contains(device.deviceId),
                "relayed": relayed.contains(device.deviceId),
            ]
            if let state = battery.batteryBySenderId[device.deviceId] {
                entry["battery"] = ["level": state.level, "charging": state.isCharging]
            }
            if let enabled = dnd[device.deviceId] { entry["dnd"] = enabled }
            if device.deviceType == .androidPhone {
                entry["near"] = proximity.nearbyDeviceIds.contains(device.deviceId)
                if FeatureSettings.shared.isEnabled(.findDevice), let fix = locations[device.deviceId]?.fix {
                    entry["location"] = ["latitudeE6": fix.latitudeE6, "longitudeE6": fix.longitudeE6,
                                         "timestamp": fix.timestamp, "accuracy": fix.accuracy] as [String: Any]
                }
                // Absent while Lock on Leave is off on this Mac: the switch could do nothing then.
                if FeatureSettings.shared.isEnabled(.lockOnLeave) { entry["lockOnLeave"] = device.lockOnLeaveEnabled }
            }
            if let state = network[device.deviceId] { entry["network"] = state }
            if let state = hotspots[device.deviceId] {
                var value: [String: Any] = ["enabled": state.enabled]
                if let ssid = state.ssid { value["ssid"] = ssid }
                entry["hotspot"] = value
            }
            return entry
        }
        return ["type": "state", "devices": devices, "ringing": Array(ring.ringingPeers),
                "bridgeVersion": 2, "sharing": sharing]
    }
}
