import AppKit
import Foundation
import UserNotifications
import GossipCoreKit
import ImageIO
import Combine

/// Mirrors Android notifications (`notification.posted` / `notification.removed`) onto
/// this Mac as local `UserNotifications`, and — for notifications whose source supports
/// a chat-style text reply (`hasReplyAction`) — lets the user reply inline from the Mac
/// notification banner, sending the typed text back to Android as `notification.reply`
/// so it round-trips into the real Android conversation.
///
/// Registers its two inbound handlers with `TransportManager.router` and installs itself
/// as the `UNUserNotificationCenterDelegate` (wired up from `ConnectApp`/`AppDelegate`,
/// following the same "feature owns its own wiring" pattern as `PairingViewModel`).
final class NotificationMirrorManager: NSObject, ObservableObject {
    static let replyCategoryIdentifier = "dev.vmd1.gossip.notification.reply"
    static let replyActionIdentifier = "dev.vmd1.gossip.notification.replyAction"
    static let codeCategoryIdentifier = "dev.vmd1.gossip.notification.code"
    static let replyCodeCategoryIdentifier = "dev.vmd1.gossip.notification.replyCode"
    static let buttonActionPrefix = "dev.vmd1.gossip.notification.button."
    static let smartReplyActionPrefix = "dev.vmd1.gossip.notification.smart."
    static let copyCodeActionIdentifier = "dev.vmd1.gossip.notification.copyCode"

    /// Prefix applied to the source device ID + Android-supplied notification `id` to
    /// form the local `UNNotificationRequest` identifier, so `notification.removed` (and
    /// a received reply/dismiss) can map back to both the originating *device* and its
    /// notification without a separate side table. Encoding the source device matters
    /// once more than one Android device can post notifications into the mesh — a bare
    /// `id` could otherwise collide between two different phones/tablets, and a reply or
    /// dismiss must be routed back to the specific device that posted the original
    /// notification, not broadcast to all of them.
    private static let identifierPrefix = "dev.vmd1.gossip.androidNotification."
    private static let identifierSeparator = "|"

    private weak var transportManager: TransportManager?
    private let identity: IdentityKeyStore
    private let notificationCenter = UNUserNotificationCenter.current()

    /// What we believe is showing, what was removed, and what the user dismissed here; see `NotificationMirrorBook`
    /// and `pollForDismissedNotifications`'s doc for why it exists.
    private let book = NotificationMirrorBook()
    private var dismissPollTimer: Timer?

    private var inboxSubscription: AnyCancellable?
    @Published private(set) var authorizationStatus: UNAuthorizationStatus = .notDetermined
    /// The inbox and Droppy share the phone's live notifications, independent of local banner permission.
    @Published private(set) var active: [String: [String: NotificationPostedPayload]] = [:]
    var onPosted: ((String, NotificationPostedPayload) -> Void)?
    var onRemoved: ((String, String) -> Void)?
    let replyResults = PassthroughSubject<(attempt: String, device: String, ok: Bool), Never>()

    /// Set by `ConnectApp`: true while the Droppy droplet is showing phone notifications, so they are not shown twice.
    /// Called on the transport's queue.
    var suppressesLocalBanners: () -> Bool = { false }

    init(transportManager: TransportManager, identity: IdentityKeyStore = .shared) {
        self.transportManager = transportManager
        self.identity = identity
        super.init()
        registerCategory()
        registerHandlers()
        refreshAuthorizationStatus()
        startDismissPolling()
        inboxSubscription = Publishers.CombineLatest(TrustedDevicesStore.shared.$devices, transportManager.featureSettings.$version)
            .dropFirst()
            .sink { [weak self] devices, _ in
                guard let self else { return }
                let enabled = self.transportManager?.featureSettings.isEnabled(.notifications) == true
                for (device, posts) in active where !enabled || !devices.contains(where: { $0.id == device }) {
                    active[device] = nil
                    for id in posts.keys { onRemoved?(device, id) }
                }
            }
    }

    /// Re-queries the current authorization status. The user can flip this in System
    /// Settings at any time outside the app, so callers should refresh at moments that
    /// are actually informative — e.g. `ConnectApp` does this on every transport
    /// reconnect, since that's when a real mirrored notification is about to matter.
    func refreshAuthorizationStatus() {
        notificationCenter.getNotificationSettings { [weak self] settings in
            DispatchQueue.main.async {
                self?.authorizationStatus = settings.authorizationStatus
            }
        }
    }

    // MARK: - Setup

    /// Registers the `UNNotificationCategory` carrying the inline-reply action, so any
    /// notification posted with this category shows a reply field. Must happen before a
    /// notification using it is delivered (safe to call multiple times).
    private func registerCategory() {
        let replyAction = UNTextInputNotificationAction(
            identifier: Self.replyActionIdentifier,
            title: "Reply",
            options: [],
            textInputButtonTitle: "Send",
            textInputPlaceholder: "Message"
        )
        let copyAction = UNNotificationAction(identifier: Self.copyCodeActionIdentifier, title: "Copy code", options: [])
        let categories = [
            UNNotificationCategory(identifier: Self.replyCategoryIdentifier, actions: [replyAction], intentIdentifiers: [], options: []),
            UNNotificationCategory(identifier: Self.codeCategoryIdentifier, actions: [copyAction], intentIdentifiers: [], options: []),
            UNNotificationCategory(identifier: Self.replyCodeCategoryIdentifier, actions: [copyAction, replyAction], intentIdentifiers: [], options: []),
        ]
        notificationCenter.getNotificationCategories { existing in
            self.notificationCenter.setNotificationCategories(existing.union(categories))
        }
    }

    private func registerHandlers() {
        transportManager?.router.register(prefix: "notification.posted") { [weak self] envelope in
            self?.handlePosted(envelope)
        }
        transportManager?.router.register(prefix: "notification.removed") { [weak self] envelope in
            self?.handleRemoved(envelope)
        }
        transportManager?.router.register(prefix: "notification.reply_result") { [weak self] envelope in
            guard envelope.type == "notification.reply_result",
                  let id = envelope.payload["attemptId"]?.stringValue, UUID(uuidString: id) != nil,
                  let ok = envelope.payload["ok"]?.boolValue else { return }
            DispatchQueue.main.async { self?.replyResults.send((id, envelope.senderId, ok)) }
        }
        // Which notifications each phone is still mirroring is a synchronised state slot (see `docs/plans/state-sync.md`):
        // the core keeps it correct across disconnects, so a removal that was lost is repaired here.
        transportManager?.addOnStateChanged { [weak self] change in
            guard change.slot == "notification.active" else { return }
            self?.handleActive(sender: change.deviceId, valueJSON: change.valueJSON)
        }
    }

    /// Requests local-notification authorization if not already granted/denied.
    /// Safe to call repeatedly (e.g. on every launch); macOS only prompts once.
    func requestAuthorizationIfNeeded() {
        notificationCenter.getNotificationSettings { settings in
            guard settings.authorizationStatus == .notDetermined else { return }
            self.notificationCenter.requestAuthorization(options: [.alert, .sound, .badge]) { granted, error in
                if let error {
                    gossipError("Gossip: notification authorization request failed: \(error)")
                } else {
                    NSLog("Gossip: notification authorization granted=\(granted)")
                }
                self.refreshAuthorizationStatus()
            }
        }
    }

    // MARK: - Inbound: notification.posted / notification.removed

    private func handlePosted(_ envelope: Envelope) {
        guard let posted = try? decode(NotificationPostedPayload.self, from: envelope.payload) else {
            gossipError("Gossip: failed to decode notification.posted payload")
            return
        }

        let postedIdentifier = localIdentifier(for: posted.id, sourceDeviceId: envelope.senderId)
        if book.isStale(postedIdentifier, postedAt: posted.timestamp) { return }
        DispatchQueue.main.async { [weak self] in
            guard let self, !book.isStale(postedIdentifier, postedAt: posted.timestamp),
                  (active[envelope.senderId]?[posted.id]?.timestamp ?? Int64.min) <= posted.timestamp else { return }
            active[envelope.senderId, default: [:]][posted.id] = posted
            onPosted?(envelope.senderId, posted)
        }
        if suppressesLocalBanners() { return }
        // A live notification updates as it goes (a timer, a delivery): a banner per update would be noise.
        if posted.live != nil { return }

        let content = UNMutableNotificationContent()
        content.title = String(posted.appName.prefix(80))
        content.subtitle = String(posted.title.prefix(200))
        content.body = String(posted.body.prefix(2000))
        content.userInfo = ["androidNotificationId": posted.id, "sourceDeviceId": envelope.senderId]
        // A login code in the text gets a "Copy code" button. The code is found here, on the text this Mac already has;
        // it is never auto-pasted, and the notification shows it as usual.
        let code = OneTimeCode.detect(title: posted.title, body: posted.body)
        if let code { content.userInfo["oneTimeCode"] = code }
        let buttons = Array((posted.actions ?? []).prefix(3))
        let smart = posted.hasReplyAction ? Array((posted.smartReplies ?? []).prefix(3)) : []
        if !smart.isEmpty { content.userInfo["smartReplies"] = smart }
        let category = Self.category(hasReply: posted.hasReplyAction, code: code != nil, actions: buttons, smartReplies: smart)
        if let category {
            content.categoryIdentifier = category.identifier
        } else {
            switch (posted.hasReplyAction, code != nil) {
            case (true, true): content.categoryIdentifier = Self.replyCodeCategoryIdentifier
            case (true, false): content.categoryIdentifier = Self.replyCategoryIdentifier
            case (false, true): content.categoryIdentifier = Self.codeCategoryIdentifier
            case (false, false): break
            }
        }

        // The conversation's own picture, when sent, replaces the app's launcher icon; a notification picture comes second.
        let images: [(String?, String)] = [(posted.avatarBase64 ?? posted.iconBase64, "png"), (posted.pictureBase64, "jpg")]
        attachImages(images, to: content) { [weak self] contentWithImages in
            guard let self else { return }
            // The removal may have arrived while the images were being decoded.
            if self.book.isStale(postedIdentifier, postedAt: posted.timestamp) { return }
            let request = UNNotificationRequest(
                identifier: postedIdentifier,
                content: contentWithImages,
                trigger: nil
            )
            let post = {
                self.notificationCenter.add(request) { error in
                    if let error {
                        gossipError("Gossip: failed to post mirrored notification: \(error)")
                    } else {
                        // add() can succeed without permission. Never infer a phone dismissal from a hidden banner.
                        DispatchQueue.main.async {
                            guard self.authorizationStatus == .authorized || self.authorizationStatus == .provisional,
                                  !self.book.isStale(postedIdentifier, postedAt: posted.timestamp) else { return }
                            self.book.recordShown(request.identifier)
                        }
                    }
                }
            }
            if let category {
                // The category has to exist before a notification that uses it is delivered.
                self.notificationCenter.getNotificationCategories { existing in
                    self.notificationCenter.setNotificationCategories(existing.union([category]))
                    post()
                }
            } else {
                post()
            }
        }
    }

    /// The button set for one notification's layout: Copy code, suggested replies, the notification's own buttons, Reply.
    /// The identifier is derived from the layout, so notifications that look alike share one category.
    static func category(hasReply: Bool, code: Bool, actions: [NotificationActionInfo], smartReplies: [String]) -> UNNotificationCategory? {
        if actions.isEmpty && smartReplies.isEmpty { return nil } // the fixed reply / code / reply+code categories cover these
        var list: [UNNotificationAction] = []
        if code { list.append(UNNotificationAction(identifier: copyCodeActionIdentifier, title: "Copy code", options: [])) }
        for (i, text) in smartReplies.enumerated() {
            list.append(UNNotificationAction(identifier: "\(smartReplyActionPrefix)\(i)", title: text, options: []))
        }
        for a in actions {
            list.append(UNNotificationAction(identifier: "\(buttonActionPrefix)\(a.index)", title: a.title, options: []))
        }
        if hasReply {
            list.append(UNTextInputNotificationAction(identifier: replyActionIdentifier, title: "Reply", options: [],
                                                      textInputButtonTitle: "Send", textInputPlaceholder: "Message"))
        }
        var key = "\(hasReply)|\(code)"
        for a in list { key += "|\(a.identifier)=\(a.title)" }
        var h: UInt64 = 5381
        for b in key.utf8 { h = (h &* 33) &+ UInt64(b) }
        return UNNotificationCategory(identifier: "dev.vmd1.gossip.notification.dyn.\(String(h, radix: 16))", actions: list,
                                      intentIdentifiers: [], options: [])
    }

    /// "Progress: 40%" for a determinate progress notification; nothing for other kinds (macOS banners have no bar).
    static func progressLine(_ live: NotificationLive?) -> String? {
        guard let live, live.kind == "progress" else { return nil }
        if live.indeterminate == true || (live.max ?? 0) <= 0 { return "In progress…" }
        let pct = Int(min(100, max(0, Double(live.progress ?? 0) * 100 / Double(live.max ?? 1))))
        return "Progress: \(pct)%"
    }

    private func handleRemoved(_ envelope: Envelope) {
        guard let removed = try? decode(NotificationRemovedPayload.self, from: envelope.payload) else {
            gossipError("Gossip: failed to decode notification.removed payload")
            return
        }
        let identifier = localIdentifier(for: removed.id, sourceDeviceId: envelope.senderId)
        book.recordRemoval(identifier, at: envelope.ts)
        DispatchQueue.main.async { [weak self] in self?.removeActive(envelope.senderId, id: removed.id) }
        notificationCenter.removeDeliveredNotifications(withIdentifiers: [identifier])
    }

    private func removeActive(_ device: String, id: String) {
        guard active[device]?.removeValue(forKey: id) != nil else { return }
        onRemoved?(device, id)
    }

    /// The `notification.active` slot of `sender`: the ids it is still mirroring (`nil` when cleared, which means none).
    /// Anything from that phone shown here that is not on the list (and has been here for more than `syncGrace`) was a
    /// lost `notification.removed`, so it is removed. Anything the user dismissed here that the phone still lists was a
    /// lost `notification.dismiss`, so it is sent again. Applying the same list twice changes nothing.
    private func handleActive(sender: String, valueJSON: String?) {
        let ids = valueJSON
            .flatMap { try? JSONDecoder().decode(NotificationSyncPayload.self, from: Data($0.utf8)) }?.ids ?? []
        let live = Set(ids.map { localIdentifier(for: $0, sourceDeviceId: sender) })
        DispatchQueue.main.async { [weak self] in
            guard let self else { return }
            for id in (active[sender] ?? [:]).keys where !live.contains(localIdentifier(for: id, sourceDeviceId: sender)) {
                removeActive(sender, id: id)
            }
        }
        let outcome = book.applySync(liveIdentifiers: live, owns: { [weak self] in self?.decodeLocalIdentifier($0)?.sourceDeviceId == sender })
        if !outcome.remove.isEmpty { notificationCenter.removeDeliveredNotifications(withIdentifiers: outcome.remove) }
        for identifier in outcome.redismiss {
            if let (source, androidId) = decodeLocalIdentifier(identifier) { sendDismiss(id: androidId, to: source) }
        }
    }

    /// Self-healing substitute for a dismiss callback macOS won't reliably give us: unlike
    /// iOS, `userNotificationCenter(_:didReceive:)` is *not* consistently invoked with
    /// `UNNotificationDismissActionIdentifier` for a plain banner swipe/close on macOS
    /// (confirmed directly — zero deliveries for a swipe-dismissed banner in testing, even
    /// with unconditional logging at the very top of that delegate method, so this isn't a
    /// bug in how we handle the callback, the callback itself just doesn't come). Instead,
    /// periodically diff the real delivered-notifications list against the book of shown notifications
    /// (everything we posted and haven't already resolved): anything that dropped out
    /// without us removing it ourselves was dismissed by the user, so tell Android.
    private func startDismissPolling() {
        let timer = Timer(timeInterval: 5, repeats: true) { [weak self] _ in
            self?.pollForDismissedNotifications()
        }
        RunLoop.main.add(timer, forMode: .common)
        dismissPollTimer = timer
    }

    private func pollForDismissedNotifications() {
        guard !book.isEmpty, authorizationStatus == .authorized || authorizationStatus == .provisional else { return }
        notificationCenter.getDeliveredNotifications { [weak self] delivered in
            guard let self else { return }
            let stillShowing = Set(delivered.map { $0.request.identifier })
            let dismissedIdentifiers = self.book.shownIdentifiers.subtracting(stillShowing)
            guard !dismissedIdentifiers.isEmpty else { return }
            DispatchQueue.main.async {
                for identifier in dismissedIdentifiers {
                    self.book.recordDismissedHere(identifier)
                    if let (sourceDeviceId, androidId) = self.decodeLocalIdentifier(identifier) {
                        self.sendDismiss(id: androidId, to: sourceDeviceId)
                    }
                }
            }
        }
    }

    private func attachImages(_ images: [(String?, String)], to content: UNMutableNotificationContent, completion: @escaping (UNMutableNotificationContent) -> Void) {
        var attachments: [UNNotificationAttachment] = []
        for (base64, ext) in images {
            guard let base64, base64.utf8.count <= Self.maxIconBase64Chars, let data = Data(base64Encoded: base64),
                  Self.isReasonableIcon(data) else { continue }
            let tmpURL = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + "." + ext)
            do {
                try data.write(to: tmpURL)
                attachments.append(try UNNotificationAttachment(identifier: UUID().uuidString, url: tmpURL, options: nil))
            } catch {
                gossipError("Gossip: failed to attach notification image: \(error)")
                try? FileManager.default.removeItem(at: tmpURL) // a rejected attachment isn't moved, so don't leave it behind
            }
        }
        if !attachments.isEmpty { content.attachments = attachments }
        completion(content)
    }

    static let maxIconBase64Chars = 400_000
    static let maxIconBytes = 256 * 1024
    static let maxIconPixels = 4_000_000

    /// A real, modestly sized image: refuses non-images and decompression bombs before anything touches disk.
    static func isReasonableIcon(_ data: Data) -> Bool {
        guard data.count <= maxIconBytes,
              let source = CGImageSourceCreateWithData(data as CFData, nil),
              let props = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let w = props[kCGImagePropertyPixelWidth] as? Int, let h = props[kCGImagePropertyPixelHeight] as? Int,
              w > 0, h > 0 else { return false }
        return w * h <= maxIconPixels
    }

    // MARK: - Outbound: notification.reply

    /// Targeted at the specific device that posted the original notification — not
    /// broadcast — since with more than one Android device in the mesh, a reply must
    /// only be delivered to whichever one actually owns that notification/conversation.
    @discardableResult
    func sendReply(id: String, text: String, to sourceDeviceId: String, attemptId: String = UUID().uuidString,
                   postedAt: Int64? = nil) -> Bool {
        guard let transportManager else { return false }
        do {
            // The payload shape (and the per-attempt id the receiver de-duplicates on) is the core's.
            let payloadData = Data(GossipCoreKit.notificationReplyPayload(notificationId: id, text: text, attemptId: attemptId).utf8)
            guard case .object(var fields) = try JSONDecoder().decode(JSONValue.self, from: payloadData) else { return false }
            if let postedAt { fields["postedAt"] = .number(Double(postedAt)) }
            let envelope = Envelope(
                type: "notification.reply",
                senderId: identity.deviceId,
                recipientId: sourceDeviceId,
                payload: .object(fields)
            )
            try transportManager.send(envelope: envelope)
            return true
        } catch {
            gossipError("Gossip: failed to send notification.reply: \(error)")
            return false
        }
    }

    // MARK: - Outbound: notification.action

    /// Presses one of the source notification's own buttons. Targeted like `sendReply`, with a fresh `attemptId` per press
    /// that the phone de-duplicates on (pressing a button can have effects outside the app).
    func sendAction(id: String, index: Int, to sourceDeviceId: String) {
        guard let transportManager else { return }
        do {
            let payloadData = try JSONEncoder().encode(NotificationActionPayload(id: id, index: index, attemptId: UUID().uuidString))
            let payloadJSON = try JSONDecoder().decode(JSONValue.self, from: payloadData)
            let envelope = Envelope(type: "notification.action", senderId: identity.deviceId, recipientId: sourceDeviceId, payload: payloadJSON)
            try transportManager.send(envelope: envelope)
        } catch {
            gossipError("Gossip: failed to send notification.action: \(error)")
        }
    }

    func snooze(id: String, minutes: Int, on device: String) {
        guard (1...1440).contains(minutes) else { return }
        try? transportManager?.send(envelope: Envelope(type: "notification.snooze", senderId: identity.deviceId,
            recipientId: device, payload: .object(["id": .string(id), "durationMs": .number(Double(minutes * 60_000))])))
    }

    func openChat(id: String, postedAt: Int64, from device: String) -> Bool {
        guard let current = active[device]?[id], current.timestamp == postedAt,
              let chat = current.chatDestination,
              let app = NSWorkspace.shared.urlForApplication(withBundleIdentifier: chat.bundle) else { return false }
        NSWorkspace.shared.open([chat.url], withApplicationAt: app, configuration: .init()) { _, error in
            if error != nil { DispatchQueue.main.async { NSWorkspace.shared.open(app) } }
        }
        return true
    }

    // MARK: - Outbound: notification.dismiss

    /// Targeted at the specific device that posted the original notification — see
    /// `sendReply`'s doc for why this can't be a broadcast once there's more than one
    /// Android device in the mesh.
    func sendDismiss(id: String, to sourceDeviceId: String) {
        guard let transportManager else { return }
        do {
            let payloadData = try JSONEncoder().encode(NotificationDismissPayload(id: id))
            let payloadJSON = try JSONDecoder().decode(JSONValue.self, from: payloadData)
            let envelope = Envelope(
                type: "notification.dismiss",
                senderId: identity.deviceId,
                recipientId: sourceDeviceId,
                payload: payloadJSON
            )
            try transportManager.send(envelope: envelope)
        } catch {
            gossipError("Gossip: failed to send notification.dismiss: \(error)")
        }
    }

    // MARK: - Helpers

    func localIdentifier(for androidId: String, sourceDeviceId: String) -> String {
        Self.identifierPrefix + sourceDeviceId + Self.identifierSeparator + androidId
    }

    /// Splits a local identifier back into `(sourceDeviceId, androidId)`. Returns `nil`
    /// for anything not produced by `localIdentifier(for:sourceDeviceId:)` — including,
    /// notably, identifiers from a pre-mesh build that only encoded a bare `androidId`
    /// with no separator; there's no way to recover a source device for those, so they're
    /// just treated as unrecognized rather than guessed at.
    func decodeLocalIdentifier(_ identifier: String) -> (sourceDeviceId: String, androidId: String)? {
        guard identifier.hasPrefix(Self.identifierPrefix) else { return nil }
        let remainder = identifier.dropFirst(Self.identifierPrefix.count)
        guard let separatorIndex = remainder.range(of: Self.identifierSeparator) else { return nil }
        let sourceDeviceId = String(remainder[remainder.startIndex..<separatorIndex.lowerBound])
        let androidId = String(remainder[separatorIndex.upperBound...])
        return (sourceDeviceId, androidId)
    }

    func decode<T: Decodable>(_ type: T.Type, from payload: JSONValue) throws -> T {
        let data = try JSONEncoder().encode(payload)
        return try JSONDecoder().decode(T.self, from: data)
    }
}

// MARK: - UNUserNotificationCenterDelegate

extension NotificationMirrorManager: UNUserNotificationCenterDelegate {
    /// Shows mirrored notifications even while Connect is the frontmost app.
    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification,
        withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void
    ) {
        completionHandler([.banner, .sound, .list])
    }

    /// Catches the user's inline reply, a plain notification tap, or an explicit dismiss
    /// (swipe away / click the close button — macOS reports this as
    /// `UNNotificationDismissActionIdentifier`, same as iOS) and forwards the
    /// corresponding action back to Android as `notification.reply` / `notification.dismiss`.
    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse,
        withCompletionHandler completionHandler: @escaping () -> Void
    ) {
        defer { completionHandler() }

        guard let (sourceDeviceId, androidId) = decodeLocalIdentifier(response.notification.request.identifier) else { return }

        switch response.actionIdentifier {
        case Self.copyCodeActionIdentifier:
            if let code = response.notification.request.content.userInfo["oneTimeCode"] as? String {
                NSPasteboard.general.clearContents()
                NSPasteboard.general.setString(code, forType: .string)
            }
        case let id where id.hasPrefix(Self.buttonActionPrefix):
            if let index = Int(id.dropFirst(Self.buttonActionPrefix.count)) { sendAction(id: androidId, index: index, to: sourceDeviceId) }
        case let id where id.hasPrefix(Self.smartReplyActionPrefix):
            let replies = response.notification.request.content.userInfo["smartReplies"] as? [String] ?? []
            if let i = Int(id.dropFirst(Self.smartReplyActionPrefix.count)), replies.indices.contains(i) {
                sendReply(id: androidId, text: replies[i], to: sourceDeviceId)
            }
        case Self.replyActionIdentifier:
            guard let textResponse = response as? UNTextInputNotificationResponse else { return }
            sendReply(id: androidId, text: textResponse.userText, to: sourceDeviceId)
        case UNNotificationDismissActionIdentifier:
            // In practice macOS rarely if ever delivers this (see `pollForDismissedNotifications`,
            // the actual mechanism this relies on) — kept as a fast path in case some
            // interaction or future macOS version does provide it.
            book.forget(response.notification.request.identifier)
            sendDismiss(id: androidId, to: sourceDeviceId)
        default:
            break
        }
    }
}

// MARK: - Payload shapes (schema/message-types.md: notification.posted / notification.removed / notification.reply)

struct NotificationPostedPayload: Codable {
    let id: String
    let appPackage: String
    let appName: String
    let title: String
    let body: String
    let iconBase64: String?
    let hasReplyAction: Bool
    let timestamp: Int64
    // Richer content (all optional; an older phone sends none of it).
    let avatarBase64: String?
    let pictureBase64: String?
    let actions: [NotificationActionInfo]?
    let smartReplies: [String]?
    let live: NotificationLive?
    /// The `http(s)` links in its text, the app's own link spans first.
    let links: [String]?
    struct Message: Codable {
        let timestamp: Int64
        let sender: String?
        let text: String
        let outgoing: Bool
    }
    let chatId: String?
    let chatTitle: String?
    let messages: [Message]?
    let chatRoute: String?

    // Only app-supplied identifiers, never URLs in the body or a scheme supplied by the phone.
    var chatDestination: (bundle: String, url: URL)? {
        guard let route = chatRoute, route.count <= 64 else { return nil }
        let parts = route.split(separator: "/", omittingEmptySubsequences: false)
        switch appPackage {
        case "com.Slack":
            guard route.range(of: #"\AT[A-Z0-9]{8,16}/[CDG][A-Z0-9]{8,16}\z"#, options: .regularExpression) != nil,
                  let url = URL(string: "slack://channel?team=\(parts[0])&id=\(parts[1])") else { return nil }
            return ("com.tinyspeck.slackmacgap", url)
        case "com.discord":
            guard route.range(of: #"\A(@me|[1-9][0-9]{15,19})/[1-9][0-9]{15,19}\z"#, options: .regularExpression) != nil,
                  let url = URL(string: "discord://-/channels/\(route)") else { return nil }
            return ("com.hnc.Discord", url)
        case "org.telegram.messenger", "org.telegram.messenger.web":
            guard route.range(of: #"\A\+[1-9][0-9]{6,14}\z"#, options: .regularExpression) != nil,
                  let url = URL(string: "tg://resolve?phone=\(route.dropFirst())") else { return nil }
            return ("ru.keepcoder.Telegram", url)
        default: return nil
        }
    }

    /// [links] a receiver may offer to open: `http` and `https` URLs only, at most 3.
    var webLinks: [URL] {
        (links ?? []).compactMap(URL.init(string:))
            .filter { ["http", "https"].contains($0.scheme?.lowercased() ?? "") && $0.host?.isEmpty == false }
            .prefix(3).map { $0 }
    }
}

struct NotificationActionInfo: Codable {
    let index: Int
    let title: String
}

struct NotificationLive: Codable {
    let kind: String
    let progress: Int?
    let max: Int?
    let indeterminate: Bool?
    let chronometerBase: Int64?
    // Sent by this fork's phones only: the source's category, a countdown chronometer, Android 16's Live Updates.
    var category: String? = nil
    var countDown: Bool? = nil
    var promoted: Bool? = nil
}

struct NotificationActionPayload: Codable {
    let id: String
    let index: Int
    let attemptId: String
}

struct NotificationRemovedPayload: Codable {
    let id: String
}

/// The `notification.active` state slot: ids of every notification the phone is still mirroring. See `handleActive`.
struct NotificationSyncPayload: Codable {
    let ids: [String]
}

struct NotificationDismissPayload: Codable {
    let id: String
}
