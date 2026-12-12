import Foundation
import Combine

struct MessageThread: Identifiable, Equatable, Codable {
    /// `<phoneId>|<phone's thread id>`: unique across phones.
    let id: String
    let phoneId: String
    let phoneName: String
    let remoteId: String
    let address: String
    let name: String?
    let snippet: String
    let date: Date
    let outgoing: Bool
    let unread: Int
    var title: String { name ?? address }

    static func makeId(phoneId: String, remoteId: String) -> String { "\(phoneId)|\(remoteId)" }
}

struct ChatMessage: Identifiable, Equatable, Codable {
    let id: String
    let date: Date
    let outgoing: Bool
    let body: String
    var failed = false
    var sending = false
    var unconfirmed: Bool?
}

/// Pure decoding of the phone's `messages.*` payloads, separate from the manager so it can be tested.
enum MessagesWire {
    static func threads(_ payload: JSONValue, phoneId: String = "", phoneName: String = "") -> [MessageThread] {
        (payload["threads"]?.arrayValue ?? []).compactMap { t in
            guard let id = t["id"]?.stringValue, let date = t["date"]?.numberValue else { return nil }
            return MessageThread(
                id: MessageThread.makeId(phoneId: phoneId, remoteId: id), phoneId: phoneId, phoneName: phoneName, remoteId: id,
                address: t["address"]?.stringValue ?? "", name: t["name"]?.stringValue,
                snippet: t["snippet"]?.stringValue ?? "", date: Date(timeIntervalSince1970: date / 1000),
                outgoing: t["outgoing"]?.boolValue ?? false, unread: Int(t["unread"]?.numberValue ?? 0)
            )
        }
    }

    /// Oldest first, ready to draw top to bottom.
    static func messages(_ payload: JSONValue) -> [ChatMessage] {
        (payload["messages"]?.arrayValue ?? []).compactMap { m in
            guard let id = m["id"]?.stringValue, let date = m["date"]?.numberValue else { return nil }
            return ChatMessage(id: id, date: Date(timeIntervalSince1970: date / 1000),
                               outgoing: m["outgoing"]?.boolValue ?? false, body: m["body"]?.stringValue ?? "")
        }.sorted { $0.date < $1.date }
    }

    static func reasonText(_ reason: String?) -> String? {
        switch reason {
        case "disabled": return "Messages is turned off on your phone. Turn it on in Mando → Sync settings."
        case "no_permission": return "Give Mando permission to read texts on your phone in Sync settings → Messages."
        case "invalid": return "That message couldn't be sent (check the number)."
        case "failed": return "The phone couldn't send that message."
        case nil: return nil
        default: return "The phone reported: \(reason!)."
        }
    }
}

/// The Mac side of the Messages app: asks every connected paired phone (over the encrypted mesh) for its SMS conversations,
/// merges them into one list like a single Messages account, and sends through the phone a conversation belongs to. The
/// phones hold the messages and do all the work (`messages.*`, see `schema/message-types.md`).
///
/// Requests are queries and safe to repeat. A send carries a per-attempt `attemptId` and is re-sent with the **same** id
/// until the phone answers, because the phone texts at most once per id.
final class MessagesManager: ObservableObject {
    enum Viewer { case window, detached, droppy }
    struct Conversation: Equatable {
        var threadId: String?
        var messages: [ChatMessage] = []
    }

    /// Merged across phones, newest first.
    @Published private(set) var threads: [MessageThread] = []
    // The window's composer must never change recipients when Droppy opens a conversation.
    @Published private(set) var conversations: [Viewer: Conversation] = [:]
    var messages: [ChatMessage] { conversations[.window]?.messages ?? [] }
    var openThreadId: String? { conversations[.window]?.threadId }
    @Published private(set) var error: String?
    @Published private(set) var loading = false

    private let transport: TransportManager
    private let devices: TrustedDevicesStore
    private var byPhone: [String: [MessageThread]] = [:]
    private var threadsRequests: [String: String] = [:]   // phoneId -> latest requestId
    private(set) var historyRequests: [String: String] = [:]   // phone-qualified thread id -> latest requestId
    private var pending: [String: PendingSend] = [:]
    /// nil means the phone never confirmed; sending again could duplicate a text.
    let sendResults = PassthroughSubject<(attempt: String, phoneId: String, ok: Bool?), Never>()
    private var retryTimer: Timer?
    /// Set after sending to a new number from the composer, so the conversation opens once the phone lists it.
    private var openAddressWhenListed: [Viewer: (phoneId: String, address: String)] = [:]
    /// Every paired phone's contacts (from the phone, cached on this Mac), by phone id.
    @Published private(set) var contactsByPhone: [String: [PhoneContact]] = [:]
    private let contactsCache = ContactsCache()
    /// Conversations and recent messages from the last sync, shown at once while the phone is asked again.
    private let messagesCache: MessagesCache
    private var assemblers: [String: ContactsAssembler] = [:]
    private var viewers: Set<Viewer> = []
    var isOpen: Bool { !viewers.isEmpty }
    private var cancellables = Set<AnyCancellable>()
    private var refreshTimer: Timer?

    private struct PendingSend { let address: String; let body: String; let to: String; var tries: Int; var lastSent: Date; let messageId: String }

    init(transport: TransportManager, devices: TrustedDevicesStore, messagesCache: MessagesCache = MessagesCache()) {
        self.transport = transport
        self.devices = devices
        self.messagesCache = messagesCache
        // Contacts from the last sync are available immediately.
        for phone in devices.devices where phone.deviceType == .androidPhone {
            if let stored = contactsCache.load(phone.deviceId) { contactsByPhone[phone.deviceId] = stored.contacts }
            let cached = messagesCache.loadThreads(phone.deviceId)
            if !cached.isEmpty { byPhone[phone.deviceId] = cached.map { t in
                MessageThread(id: t.id, phoneId: t.phoneId, phoneName: phone.deviceName, remoteId: t.remoteId, address: t.address,
                              name: t.name, snippet: t.snippet, date: t.date, outgoing: t.outgoing, unread: t.unread)
            } }
        }
        rebuild()
        devices.$devices
            .map { Set($0.filter { $0.deviceType == .androidPhone }.map(\.id)) }
            .removeDuplicates().dropFirst()
            .sink { [weak self] ids in
                guard let self else { return }
                byPhone = byPhone.filter { ids.contains($0.key) }
                contactsByPhone = contactsByPhone.filter { ids.contains($0.key) }
                assemblers = assemblers.filter { ids.contains($0.key) }
                for (viewer, conversation) in conversations {
                    let phone = conversation.threadId?.components(separatedBy: "|").first ?? openAddressWhenListed[viewer]?.phoneId
                    if let phone, !ids.contains(phone) { openThread(nil, in: viewer) }
                }
                rebuild()
                if isOpen { DispatchQueue.main.async { [weak self] in self?.refreshThreads() } }
            }.store(in: &cancellables)
        transport.router.register(prefix: "messages.") { [weak self] envelope in
            DispatchQueue.main.async { self?.handle(envelope) }
        }
        transport.addOnStateChanged { [weak self] change in
            guard change.slot == "messages.state" else { return }
            DispatchQueue.main.async { self?.stateChanged(from: change.deviceId) }
        }
        // A phone that connects (or reconnects) after the window opened must not leave "isn't connected" on screen.
        Publishers.Merge3(transport.$connectedDeviceIds.map { _ in () }, transport.$meshReachableDeviceIds.map { _ in () },
                          transport.$relayedDeviceIds.map { _ in () })
            .debounce(for: .milliseconds(300), scheduler: DispatchQueue.main)
            .sink { [weak self] in if self?.isOpen == true { self?.refreshThreads() } }
            .store(in: &cancellables)
    }

    /// Paired phones, connected ones first.
    var phones: [TrustedDevice] {
        devices.devices.filter { $0.deviceType == .androidPhone }
            .sorted { (isReachable($0.deviceId) ? 0 : 1) < (isReachable($1.deviceId) ? 0 : 1) }
    }

    var reachablePhones: [TrustedDevice] { phones.filter { isReachable($0.deviceId) } }

    private func isReachable(_ id: String) -> Bool {
        transport.connectedDeviceIds.contains(id) || transport.meshReachableDeviceIds.contains(id) || transport.relayedDeviceIds.contains(id)
    }

    var openThread: MessageThread? { threads.first { $0.id == openThreadId } }

    /// Loads the conversation list from every connected phone.
    func open(_ viewer: Viewer = .window) {
        guard viewers.insert(viewer).inserted else { return }
        // Self-healing: a reply or connection change can be missed, so the list is also re-requested every 15 s while open
        // (a repeat request just gets a fresh answer).
        refreshTimer?.invalidate()
        refreshTimer = Timer.scheduledTimer(withTimeInterval: 15, repeats: true) { [weak self] _ in
            if self?.isOpen == true { self?.refreshThreads() }
        }
        refreshThreads()
    }

    /// Asks a phone for its contacts; it answers "unchanged" if the stored list is still current. A pure query.
    private func requestContacts(from phoneId: String) {
        var payload: [String: JSONValue] = ["requestId": .string(UUID().uuidString)]
        if let digest = contactsCache.load(phoneId)?.digest { payload["haveDigest"] = .string(digest) }
        send("messages.contacts_request", to: phoneId, payload)
    }

    /// Contacts matching what the user is typing in the recipient field, across phones.
    func suggestions(for query: String) -> [(contact: PhoneContact, number: String, phoneId: String)] {
        contactsByPhone.flatMap { phoneId, list in
            ContactMatching.suggestions(for: query, in: list).map { (contact: $0.contact, number: $0.number, phoneId: phoneId) }
        }.prefix(6).map { $0 }
    }

    /// The contact name for a number, if the phone's contacts know it (used when the phone sent no name).
    func contactName(forNumber number: String, phoneId: String) -> String? {
        let n = ContactMatching.normalize(number)
        return contactsByPhone[phoneId]?.first { $0.numbers.contains { ContactMatching.normalize($0) == n } }?.name
    }

    func close(_ viewer: Viewer = .window) {
        viewers.remove(viewer)
        guard !isOpen else { return }
        refreshTimer?.invalidate(); refreshTimer = nil
    }

    func refreshThreads() {
        guard FeatureSettings.shared.isEnabled(.messages) else { error = "Messages is turned off in Mando's Settings on this Mac."; return }
        guard !phones.isEmpty else { loading = false; error = "No paired phone."; return }
        let targets = reachablePhones
        guard !targets.isEmpty else {
            // Not an error yet: Gossip may have just started. The connection observer refreshes as soon as a phone appears.
            error = threads.isEmpty ? "Connecting to your phone…" : "Your phone isn't connected. Showing the last conversations."
            loading = false
            return
        }
        error = nil; loading = true
        for phone in targets {
            let id = UUID().uuidString
            threadsRequests[phone.deviceId] = id
            send("messages.threads_request", to: phone.deviceId, ["requestId": .string(id), "limit": .number(100)])
            requestContacts(from: phone.deviceId)
        }
        let visible = Set(viewers.compactMap { conversations[$0]?.threadId })
        for thread in threads where visible.contains(thread.id) { loadHistory(thread) }
    }

    func openThread(_ id: String?, in viewer: Viewer = .window) {
        openAddressWhenListed[viewer] = nil
        let thread = threads.first { $0.id == id }
        conversations[viewer] = Conversation(threadId: id, messages: thread.map { messagesCache.loadMessages($0.id) } ?? [])
        historyRequests = historyRequests.filter { id, _ in conversations.values.contains { $0.threadId == id } }
        if let thread { loadHistory(thread) }
    }

    /// The conversation with `address` on `phoneId`, if one exists (numbers compare regardless of formatting).
    func thread(forAddress address: String, phoneId: String) -> MessageThread? {
        let n = ContactMatching.normalize(address)
        return threads.first { $0.phoneId == phoneId && ContactMatching.normalize($0.address) == n }
    }

    func startComposing() {
        openThread(nil)
    }

    private func loadHistory(_ thread: MessageThread) {
        let id = UUID().uuidString
        historyRequests[thread.id] = id
        send("messages.history_request", to: thread.phoneId, ["requestId": .string(id), "threadId": .string(thread.remoteId), "limit": .number(100)])
    }

    /// Sends `body` to `address` through `phoneId`. Shows it in the conversation right away, marked sending until the phone confirms.
    func send(body: String, to address: String, via phoneId: String, attempt: String = UUID().uuidString, from viewer: Viewer = .window) {
        guard !body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        guard pending[attempt] == nil else { return }
        let messageId = "local-\(attempt)"
        if viewer != .droppy || conversations[viewer]?.threadId != nil {
            conversations[viewer, default: Conversation()].messages.append(
                ChatMessage(id: messageId, date: Date(), outgoing: true, body: body, sending: true))
        }
        if viewer != .droppy, conversations[viewer]?.threadId == nil { openAddressWhenListed[viewer] = (phoneId, address) }
        pending[attempt] = PendingSend(address: address, body: body, to: phoneId, tries: 1, lastSent: Date(), messageId: messageId)
        transmit(attempt)
        retryTimer = retryTimer ?? Timer.scheduledTimer(withTimeInterval: 2, repeats: true) { [weak self] _ in self?.retryPending() }
    }

    private func transmit(_ attempt: String) {
        guard let p = pending[attempt] else { return }
        send("messages.send", to: p.to, ["attemptId": .string(attempt), "address": .string(p.address), "body": .string(p.body)])
    }

    private func retryPending() {
        for (attempt, p) in pending where Date().timeIntervalSince(p.lastSent) > 4 {
            if p.tries >= 4 || !devices.isTrusted(deviceId: p.to) || !FeatureSettings.shared.isEnabled(.messages) {
                markMessage(p.messageId) { $0.sending = false; $0.failed = true; $0.unconfirmed = true }
                pending[attempt] = nil
                sendResults.send((attempt, p.to, nil))
            } else {
                pending[attempt]?.tries += 1
                pending[attempt]?.lastSent = Date()
                transmit(attempt) // same attemptId: the phone sends it at most once
            }
        }
        if pending.isEmpty { retryTimer?.invalidate(); retryTimer = nil }
    }

    private func markMessage(_ id: String, _ change: (inout ChatMessage) -> Void) {
        for (viewer, conversation) in conversations {
            if let i = conversation.messages.firstIndex(where: { $0.id == id }) {
                change(&conversations[viewer, default: conversation].messages[i])
            }
        }
    }

    private func stateChanged(from deviceId: String) {
        guard byPhone[deviceId] != nil || isOpen else { return }
        refreshThreads()
    }

    private func send(_ type: String, to deviceId: String, _ payload: [String: JSONValue]) {
        let envelope = Envelope(type: type, senderId: IdentityKeyStore.shared.deviceId, recipientId: deviceId, ttl: 4, payload: .object(payload))
        try? transport.send(envelope: envelope)
    }

    private func rebuild() {
        threads = byPhone.values.flatMap { $0 }.map { t -> MessageThread in
            guard t.name == nil, let name = contactName(forNumber: t.address, phoneId: t.phoneId) else { return t }
            return MessageThread(id: t.id, phoneId: t.phoneId, phoneName: t.phoneName, remoteId: t.remoteId, address: t.address,
                                 name: name, snippet: t.snippet, date: t.date, outgoing: t.outgoing, unread: t.unread)
        }.sorted { $0.date > $1.date }
        for (viewer, target) in openAddressWhenListed {
            guard let thread = thread(forAddress: target.address, phoneId: target.phoneId) else { continue }
            let waiting = conversations[viewer]?.messages ?? []
            openThread(thread.id, in: viewer)
            conversations[viewer]?.messages = waiting
        }
    }

    func handle(_ envelope: Envelope) {
        let phoneId = envelope.senderId
        guard let phone = phones.first(where: { $0.deviceId == phoneId }) else { return }
        let reason = MessagesWire.reasonText(envelope.payload["reason"]?.stringValue)
        switch envelope.type {
        case "messages.threads":
            guard envelope.payload["requestId"]?.stringValue == threadsRequests[phoneId] else { return }
            loading = false
            if let reason { error = reason; byPhone[phoneId] = nil } else {
                error = nil
                let fresh = MessagesWire.threads(envelope.payload, phoneId: phoneId, phoneName: phone.deviceName)
                byPhone[phoneId] = fresh
                messagesCache.saveThreads(fresh, for: phoneId)
            }
            rebuild()
        case "messages.history":
            guard let remoteId = envelope.payload["threadId"]?.stringValue,
                  let request = envelope.payload["requestId"]?.stringValue else { return }
            let id = MessageThread.makeId(phoneId: phoneId, remoteId: remoteId)
            guard historyRequests[id] == request else { return }
            historyRequests[id] = nil
            if let reason { error = reason; return }
            let history = MessagesWire.messages(envelope.payload)
            for (viewer, conversation) in conversations where conversation.threadId == id {
                let waiting = conversation.messages.filter { $0.sending || $0.failed }
                conversations[viewer]?.messages = history + waiting
            }
            messagesCache.saveMessages(history, for: id)
        case "messages.contacts":
            guard let digest = envelope.payload["digest"]?.stringValue else { return }
            if envelope.payload["unchanged"]?.boolValue == true { return } // our copy is current
            let page = Int(envelope.payload["page"]?.numberValue ?? -1), pages = Int(envelope.payload["pages"]?.numberValue ?? 0)
            let list: [PhoneContact] = (envelope.payload["contacts"]?.arrayValue ?? []).compactMap { c in
                guard let id = c["id"]?.stringValue, let name = c["name"]?.stringValue else { return nil }
                return PhoneContact(id: id, name: name, numbers: (c["numbers"]?.arrayValue ?? []).compactMap(\.stringValue))
            }
            var assembler = assemblers[phoneId] ?? ContactsAssembler()
            let complete = assembler.add(digest: digest, page: page, pages: pages, contacts: list)
            assemblers[phoneId] = assembler
            if let complete {
                contactsByPhone[phoneId] = complete
                contactsCache.save(.init(digest: digest, contacts: complete), for: phoneId)
            }
        case "messages.send_result":
            guard let attempt = envelope.payload["attemptId"]?.stringValue, let p = pending[attempt], p.to == phoneId,
                  let ok = envelope.payload["ok"]?.boolValue else { return }
            pending[attempt] = nil
            sendResults.send((attempt, phoneId, ok))
            if ok {
                markMessage(p.messageId) { $0.sending = false }
                refreshThreads()
            } else {
                markMessage(p.messageId) { $0.sending = false; $0.failed = true }
                error = reason
            }
        default:
            break
        }
    }
}
