import SwiftUI

struct NotificationsView: View {
    @ObservedObject var bridge: DroppyBridge
    @ObservedObject var manager: NotificationMirrorManager
    @ObservedObject var transport: TransportManager
    @ObservedObject private var devices = TrustedDevicesStore.shared
    @State private var query = ""

    private struct Item: Identifiable {
        let device: TrustedDevice
        let post: NotificationPostedPayload
        var id: String { "\(device.id)|\(post.id)" }
    }

    private var items: [Item] {
        devices.devices.flatMap { device in
            (manager.active[device.id] ?? [:]).values.map { Item(device: device, post: $0) }
        }.filter { item in
            query.isEmpty || [item.post.appName, item.post.title, item.post.body, item.device.deviceName]
                .contains { $0.localizedCaseInsensitiveContains(query) }
        }.sorted { $0.post.timestamp > $1.post.timestamp }
    }

    var body: some View {
        let results = items
        VStack(spacing: 0) {
            if manager.authorizationStatus == .denied && !bridge.hasClients {
                HStack {
                    Text("Notification banners are off on this Mac.")
                    Button("Open System Settings…", action: SettingsView.openNotifications)
                }.padding(12)
            }
            List(results) { item in
                NotificationRow(manager: manager, device: item.device, post: item.post,
                                online: transport.connectivity(item.device.id) != .none)
            }
            .listStyle(.inset)
            .overlay {
                if results.isEmpty {
                    ContentUnavailableView(query.isEmpty ? "No Active Notifications" : "No Results", systemImage: "bell")
                }
            }
        }
        .searchable(text: $query, prompt: "Search notifications")
        .onAppear { manager.refreshAuthorizationStatus() }
        .onReceive(NotificationCenter.default.publisher(for: NSApplication.didBecomeActiveNotification)) { _ in
            manager.refreshAuthorizationStatus()
        }
    }
}

private struct NotificationRow: View {
    let manager: NotificationMirrorManager
    let device: TrustedDevice
    let post: NotificationPostedPayload
    let online: Bool
    @State private var draft = ""
    @State private var pending: String?
    @State private var feedback: String?

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            if let icon = image(post.avatarBase64) ?? image(post.iconBase64) {
                icon.resizable().scaledToFit().frame(width: 36, height: 36)
            } else { Image(systemName: "bell.fill").font(.title2).frame(width: 36, height: 36).foregroundStyle(.secondary) }
            VStack(alignment: .leading, spacing: 6) {
                HStack {
                    Text("\(post.appName) · \(device.deviceName)").lineLimit(1)
                    Spacer()
                    if online {
                        Text(Date(timeIntervalSince1970: Double(post.timestamp) / 1000), style: .relative)
                    } else { Text("Offline") }
                    options
                    Button("Dismiss on device", systemImage: "xmark.circle") {
                        manager.sendDismiss(id: post.id, to: device.id)
                    }.labelStyle(.iconOnly).disabled(!online)
                }.font(.callout).foregroundStyle(.secondary)
                if !post.title.isEmpty { Text(post.title).font(.headline).textSelection(.enabled) }
                if let messages = post.messages, messages.count > 1 {
                    DisclosureGroup(post.body.isEmpty ? "Conversation" : post.body) {
                        ForEach(Array(messages.suffix(20).enumerated()), id: \.offset) { _, message in
                            Text("\(message.outgoing ? "You" : message.sender ?? post.title): \(message.text)")
                                .textSelection(.enabled).frame(maxWidth: .infinity, alignment: .leading)
                        }
                    }
                } else if !post.body.isEmpty { Text(post.body).textSelection(.enabled) }
                if let picture = image(post.pictureBase64) {
                    picture.resizable().scaledToFit().frame(maxWidth: 320, maxHeight: 180)
                        .clipShape(RoundedRectangle(cornerRadius: 8))
                }
                if let progress = NotificationMirrorManager.progressLine(post.live) { Text(progress) }
                if let base = post.live?.chronometerBase, base > 0 {
                    let date = Date(timeIntervalSince1970: Double(base) / 1000)
                    if post.live?.countDown == true {
                        Text(timerInterval: min(Date.now, date)...date, countsDown: true).monospacedDigit()
                    } else {
                        Text(date, style: .timer).monospacedDigit()
                    }
                }
                if let actions = post.actions, !actions.isEmpty {
                    HStack {
                        ForEach(Array(actions.prefix(3).enumerated()), id: \.offset) { _, action in
                            Button(action.title) { manager.sendAction(id: post.id, index: action.index, to: device.id) }
                        }
                    }.disabled(!online)
                }
                if post.hasReplyAction {
                    HStack {
                        TextField("Reply", text: $draft).textFieldStyle(.roundedBorder).onSubmit(reply)
                        if let suggestions = post.smartReplies, !suggestions.isEmpty {
                            Menu("Suggested Replies", systemImage: "text.bubble") {
                                ForEach(Array(suggestions.prefix(3).enumerated()), id: \.offset) { _, text in
                                    Button(text) { draft = text }
                                }
                            }.menuStyle(.borderlessButton).labelStyle(.iconOnly).fixedSize()
                        }
                        Button("Send", systemImage: "arrow.up.circle.fill", action: reply)
                            .labelStyle(.iconOnly).disabled(draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }.disabled(!online || pending != nil)
                }
                if let feedback { Text(feedback).font(.caption).foregroundStyle(.secondary) }
            }
        }
        .padding(.vertical, 12)
        .buttonStyle(.borderless)
        .onReceive(manager.replyResults) { result in
            guard result.attempt == pending, result.device == device.id else { return }
            pending = nil
            if result.ok { draft = "" }
            feedback = result.ok ? "Sent" : "Couldn’t send reply."
        }
        .task(id: pending) {
            guard pending != nil else { return }
            try? await Task.sleep(for: .seconds(15))
            if !Task.isCancelled { pending = nil; feedback = "Delivery not confirmed." }
        }
    }

    private func image(_ base64: String?) -> Image? {
        guard let base64, base64.utf8.count <= NotificationMirrorManager.maxIconBase64Chars,
              let data = Data(base64Encoded: base64), NotificationMirrorManager.isReasonableIcon(data),
              let image = NSImage(data: data) else { return nil }
        return Image(nsImage: image)
    }

    private var options: some View {
        Menu("More Actions", systemImage: "ellipsis.circle") {
            if post.chatDestination != nil {
                Button("Open Chat") {
                    if !manager.openChat(id: post.id, postedAt: post.timestamp, from: device.id) {
                        feedback = "This chat is unavailable on this Mac."
                    }
                }
            }
            if let code = OneTimeCode.detect(title: post.title, body: post.body) {
                Button("Copy Code") {
                    NSPasteboard.general.clearContents()
                    NSPasteboard.general.setString(code, forType: .string)
                }
            }
            ForEach(Array(post.webLinks.enumerated()), id: \.offset) { _, url in
                Link(url.absoluteString, destination: url)
            }
            Menu("Snooze") {
                ForEach([15, 30, 60], id: \.self) { minutes in
                    Button("\(minutes) minutes") { manager.snooze(id: post.id, minutes: minutes, on: device.id) }
                }
            }.disabled(!online)
        }.menuStyle(.borderlessButton).labelStyle(.iconOnly).fixedSize()
    }

    private func reply() {
        let text = draft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard online, !text.isEmpty, pending == nil else { return }
        guard text.utf16.count <= 4000 else { feedback = "Reply is too long."; return }
        let attempt = UUID().uuidString
        guard manager.active[device.id]?[post.id]?.timestamp == post.timestamp,
              manager.sendReply(id: post.id, text: text, to: device.id, attemptId: attempt, postedAt: post.timestamp) else {
            feedback = "Couldn’t send reply."
            return
        }
        pending = attempt
        feedback = "Sending…"
    }
}
