import SwiftUI

struct WorkspaceView: View {
    @ObservedObject var workspace: MandoWorkspace
    @ObservedObject private var store = TrustedDevicesStore.shared
    @ObservedObject private var features = FeatureSettings.shared
    @State private var columns = NavigationSplitViewVisibility.all
    @State private var composer = MessageComposer()
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    private var services: MacServices { workspace.services }

    var body: some View {
        NavigationSplitView(columnVisibility: $columns) {
            List(selection: $workspace.destination) {
                Section("Devices") {
                    ForEach(store.devices) { device in
                        Label(device.deviceName, systemImage: device.deviceType.symbolName)
                            .lineLimit(1)
                            .tag(Destination.device(device.id))
                            .contextMenu { DeviceCommands(device: device, workspace: workspace) }
                            .modifier(FileDrop(device: device, workspace: workspace))
                    }
                    Button(action: workspace.pair) { Label("Pair Device…", systemImage: "plus.circle") }
                        .buttonStyle(.plain)
                }
                Section("Tools") {
                    item(.messages, "message")
                    item(.notifications, "bell")
                    item(.clipboard, "list.clipboard")
                    item(.files, "folder")
                    item(.apps, "square.grid.2x2")
                    item(.mirroring, "rectangle.on.rectangle")
                    item(.control, "display.2")
                }
                Section("Settings") {
                    item(.general, "gearshape")
                    item(.sync, "arrow.triangle.2.circlepath")
                    item(.permissions, "hand.raised")
                    item(.connection, "network")
                    item(.privacy, "lock.shield")
                }
            }
            .listStyle(.sidebar)
            .frame(minWidth: 202)
            .navigationSplitViewColumnWidth(min: 202, ideal: 212, max: 300)
            .toolbar(removing: .sidebarToggle)
        } detail: {
            detail
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .navigationTitle(workspace.destination.title)
                .toolbar {
                    ToolbarItem(placement: .navigation) {
                        Button("Toggle Sidebar", systemImage: "sidebar.left") {
                            withAnimation(reduceMotion ? nil : .default) {
                                columns = columns == .detailOnly ? .all : .detailOnly
                            }
                        }.keyboardShortcut("s", modifiers: [.control, .command]).help("Toggle Sidebar")
                    }
                }
        }
        .navigationSplitViewStyle(.balanced)
        .frame(minWidth: 780, minHeight: 500)
        .sheet(item: $workspace.sheet) { sheet in
            switch sheet {
            case .pair:
                PairingSheetView(pairingViewModel: services.pairing) { workspace.sheet = nil }
            case .dnd:
                DNDSetupView { workspace.sheet = nil }
            case .info(let id):
                if let device = store.device(for: id) {
                    DeviceSettingsContentView(device: device, trustedDevicesStore: store, onForget: {
                        workspace.sheet = nil
                        services.roster.revoke(deviceId: id)
                    }, onDone: { workspace.sheet = nil })
                }
            }
        }
        .alert("Mando", isPresented: Binding(get: { workspace.problem != nil }, set: { if !$0 { workspace.problem = nil } })) {
            Button("OK") { workspace.problem = nil }
        } message: { Text(workspace.problem ?? "") }
        .onChange(of: store.devices.map(\.id), initial: true) { _, ids in
            if !ids.contains(where: { $0 == workspace.targetID }) { workspace.targetID = ids.first }
            if case .device(let id) = workspace.destination, !ids.contains(id) {
                workspace.destination = ids.first.map(Destination.device) ?? .general
            }
            if case .info(let id) = workspace.sheet, !ids.contains(id) { workspace.sheet = nil }
        }
        .onReceive(NotificationCenter.default.publisher(for: .gossipDevicePaired)) { note in
            guard workspace.sheet == .pair, let id = note.object as? String else { return }
            workspace.targetID = id
            if workspace.destination != .setup { workspace.destination = .device(id) }
        }
    }

    private func item(_ destination: Destination, _ symbol: String) -> some View {
        Label(destination.title, systemImage: symbol).tag(destination)
    }

    @ViewBuilder private var detail: some View {
        switch workspace.destination {
        case .device(let id):
            if let device = store.device(for: id) {
                DeviceView(device: device, workspace: workspace, transport: services.transport, mirror: services.mirror,
                           battery: services.battery, proximity: services.proximity, transfers: services.transfers, controls: services.controls)
                    .id(id)
            }
        case .setup:
            ScrollView {
                OnboardingView(onPairNewDevice: workspace.pair, onOpenDNDSetup: { workspace.sheet = .dnd },
                               notifications: services.notifications, droppy: services.droppy,
                               onOpenNotificationSettings: SettingsView.openNotifications) {
                    OnboardingPreferences.isCompleted = true
                    workspace.destination = workspace.targetID.map(Destination.device) ?? .general
                }
                .frame(maxWidth: .infinity)
            }
        case .messages:
            if features.isEnabled(.messages) {
                MessagesView(manager: services.messages, compose: composer)
            } else { disabled(.messages, in: .sync) }
        case .notifications:
            if features.isEnabled(.notifications) {
                NotificationsView(bridge: services.droppy, manager: services.notifications, transport: services.transport)
            } else { disabled(.notifications, in: .sync) }
        case .clipboard:
            ClipboardHistoryView(store: .shared) { entry in
                if entry.isImage { services.clipboard.copyImageFromHistory(entry) }
                else { services.clipboard.copyFromHistory(entry.text) }
            }
        case .files:
            FilesView(workspace: workspace, transfers: services.transfers, transport: services.transport)
        case .apps:
            if features.isEnabled(.screenMirroring) {
                AppsView(workspace: workspace, transport: services.transport, devices: store.devices.filter(\.deviceType.isAndroid))
            } else { disabled(.screenMirroring, in: .general) }
        case .mirroring:
            if features.isEnabled(.screenMirroring) {
                DeviceMirroringView(trustedDevicesStore: store, transportManager: services.transport,
                                    screenMirrorController: services.mirror, batterySyncManager: services.battery,
                                    featureSettings: features)
            } else { disabled(.screenMirroring, in: .general) }
        case .control:
            if features.isEnabled(.universalControl), let manager = UniversalControlCoordinator.shared.manager {
                ControlLayoutView(manager: manager, trustedDevices: store, transport: services.transport, battery: services.battery)
                    .toolbar {
                        Button("Control Settings", systemImage: "slider.horizontal.3") { workspace.destination = .general }
                    }
            } else { disabled(.universalControl, in: .general) }
        case .general, .sync, .permissions, .connection, .privacy:
            SettingsView(workspace: workspace, notifications: services.notifications, droppy: services.droppy)
        }
    }

    private func disabled(_ feature: Feature, in page: Destination) -> some View {
        ContentUnavailableView {
            Label("\(feature.title) is off", systemImage: "switch.2")
        } actions: {
            Button("Open \(page.title) Settings") { workspace.destination = page }
        }
    }
}

struct FileDrop: ViewModifier {
    let device: TrustedDevice
    let workspace: MandoWorkspace
    @State private var targeted = false

    func body(content: Content) -> some View {
        content
            .background(targeted ? Color.accentColor.opacity(0.15) : Color.clear, in: RoundedRectangle(cornerRadius: 8))
            .dropDestination(for: URL.self) { urls, _ in
                guard !urls.isEmpty, urls.allSatisfy({ $0.isFileURL && (try? $0.resourceValues(forKeys: [.isRegularFileKey]).isRegularFile) == true }) else {
                    workspace.problem = "Drop regular files from Finder, not folders or links."
                    return false
                }
                guard workspace.services.transport.connectivity(device.id) == .direct else {
                    workspace.problem = "Connect directly to \(device.deviceName) to send files."
                    return false
                }
                workspace.services.transfers.send(urls, to: device)
                workspace.targetID = device.id
                workspace.destination = .files
                return true
            } isTargeted: { targeted = $0 }
    }
}
