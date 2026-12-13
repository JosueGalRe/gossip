import SwiftUI
import CoreBluetooth
import UserNotifications

struct SettingsView: View {
    @ObservedObject var workspace: MandoWorkspace
    @ObservedObject var notifications: NotificationMirrorManager
    @ObservedObject var droppy: DroppyBridge
    @ObservedObject private var features = FeatureSettings.shared
    @ObservedObject private var control = UniversalControlCoordinator.shared
    @ObservedObject private var devices = TrustedDevicesStore.shared
    @State private var commandMapping = UniversalControlSettings.commandMapping
    @State private var typingMode = UniversalControlSettings.typingMode
    @State private var bluetooth = CBManager.authorization

    var body: some View {
        Form {
            switch workspace.destination {
            case .general:
                Section {
                    HStack(spacing: 12) {
                        Image(nsImage: NSApp.applicationIconImage).resizable().frame(width: 56, height: 56)
                        VStack(alignment: .leading) {
                            Text("Mando").font(.title2.bold())
                            Text(version).foregroundStyle(.secondary).textSelection(.enabled)
                        }
                        Spacer()
                        Button("Run Setup Again…") { workspace.destination = .setup }
                    }
                    Button("Pair Device…", action: workspace.pair)
                }
                settings("Device controls", [.screenMirroring, .media, .hotspot])
                settings("Keyboard & mouse", [.phoneInput, .universalControl])
                controlSettings
            case .sync:
                settings("Sync with this Mac", [.clipboard, .notifications, .messages, .dnd, .battery])
                Section {
                    Button("Set Up Do Not Disturb Sync…") { workspace.sheet = .dnd }
                } footer: {
                    Text("Turning off a feature stops this Mac from sending or receiving it. Your other devices keep their own settings.")
                }
            case .permissions:
                permissions
            case .connection:
                RelaySettingsSection(settings: .shared, transport: workspace.services.transport)
                trustedDevices
            case .privacy:
                settings("Device security", [.lockOnLeave, .findDevice])
                trustedDevices
                Section("Local data") {
                    Button("Manage Clipboard History…") { workspace.destination = .clipboard }
                }
            default: EmptyView()
            }
        }
        .formStyle(.grouped)
        .toggleStyle(.switch)
        .id(workspace.destination)
        .onAppear(perform: refresh)
        .onReceive(NotificationCenter.default.publisher(for: NSApplication.didBecomeActiveNotification)) { _ in refresh() }
    }

    private var version: String {
        let info = Bundle.main.infoDictionary
        let short = info?["CFBundleShortVersionString"] as? String ?? "unknown"
        if let build = info?["CFBundleVersion"] as? String, build != short, build != "1" {
            return "Version \(short) (\(build))"
        }
        return "Version \(short)"
    }

    private func settings(_ title: String, _ items: [Feature]) -> some View {
        Section(title) {
            ForEach(items) { feature in
                Toggle(isOn: Binding(get: { features.isEnabled(feature) }, set: { enabled in
                    if !enabled && feature == .screenMirroring { workspace.services.mirror.stopAll() }
                    if !enabled && feature == .messages { MessagesWindow.close() }
                    features.setEnabled(feature, enabled)
                })) {
                    Text(feature.title)
                    Text(feature.detail)
                }
            }
        }
    }

    private var controlSettings: some View {
        Section("Universal Control") {
            Button("Arrange Devices…") { workspace.destination = .control }
            Picker("Command key acts as", selection: $commandMapping) {
                Text("Control (⌘C copies)").tag(HIDKeyTable.CommandMapping.control)
                Text("Meta / Windows key").tag(HIDKeyTable.CommandMapping.meta)
            }
            .onChange(of: commandMapping) { _, value in UniversalControlSettings.commandMapping = value }
            Picker("Typing", selection: $typingMode) {
                Text("Characters (best for non-US layouts)").tag(ControlTypingMode.characters)
                Text("Key codes").tag(ControlTypingMode.keys)
            }
            .onChange(of: typingMode) { _, value in UniversalControlSettings.typingMode = value }
            Text("Move the pointer over the edge of your display to switch devices. Press ⌃⌥⌘Esc to return to this Mac.")
                .font(.callout).foregroundStyle(.secondary)
        }
        .disabled(!features.isEnabled(.universalControl))
    }

    private var trustedDevices: some View {
        Section("Trusted devices") {
            ForEach(devices.devices) { device in
                LabeledContent {
                    Button("Details…") { workspace.sheet = .info(device.id) }
                } label: {
                    Label(device.deviceName, systemImage: device.deviceType.symbolName)
                    if let address = device.fallbackHost { Text(address) }
                }
            }
            if devices.devices.isEmpty { Button("Pair Device…", action: workspace.pair) }
        }
    }

    private func refresh() {
        bluetooth = CBManager.authorization
        notifications.refreshAuthorizationStatus()
    }

    static func openNotifications() {
        if let url = URL(string: "x-apple.systempreferences:com.apple.preference.notifications") {
            NSWorkspace.shared.open(url)
        }
    }

    private var permissions: some View {
        Section("Access on this Mac") {
            permission(ControlEventTap.accessibilityName, "Control the pointer and keyboard.", control.accessibilityGranted) {
                ControlEventTap.requestAccessibility()
                ControlEventTap.openAccessibilitySettings()
            }
            permission("Input Monitoring", "Forward keystrokes with Universal Control.", control.inputMonitoringGranted) {
                ControlEventTap.requestInputMonitoring()
                ControlEventTap.openInputMonitoringSettings()
            }
            permission("Bluetooth", "Detect nearby devices and request Instant Hotspot.", bluetooth == .allowedAlways) {
                if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Bluetooth") {
                    NSWorkspace.shared.open(url)
                }
            }
            if droppy.hasClients {
                LabeledContent("Notifications", value: "Handled by Droppy")
            } else {
                permission("Notifications", "Show phone notifications and battery alerts.",
                           notifications.authorizationStatus == .authorized || notifications.authorizationStatus == .provisional,
                           action: Self.openNotifications)
            }
        }
    }

    private func permission(_ title: String, _ detail: String, _ granted: Bool, action: @escaping () -> Void) -> some View {
        LabeledContent {
            if granted { Label("Allowed", systemImage: "checkmark.circle.fill").foregroundStyle(.green) }
            else { Button("Open System Settings…", action: action) }
        } label: {
            Text(title)
            Text(detail)
        }
    }
}

struct DeviceSettingsContentView: View {
    let device: TrustedDevice
    @ObservedObject var trustedDevicesStore: TrustedDevicesStore
    var onForget: () -> Void
    var onDone: () -> Void
    @State private var showForgetConfirmation = false
    @State private var address = ""
    @State private var invalid = false
    @State private var showAdvanced = false

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Label(device.deviceName, systemImage: device.deviceType.symbolName).font(.title2.bold())
            LabeledContent("Paired", value: device.addedAt.formatted(date: .abbreviated, time: .omitted))
            DisclosureGroup("Advanced", isExpanded: $showAdvanced) {
                VStack(alignment: .leading, spacing: 4) {
                    Text("Fallback address").font(.headline)
                    TextField("IP address or hostname", text: $address)
                        .onChange(of: address) { invalid = false }
                    if invalid { Text("Enter a valid IP address or hostname.").foregroundStyle(.red) }
                    Text("Leave blank to use Tailscale automatically. A manual address overrides it for this device.")
                        .font(.caption).foregroundStyle(.secondary)
                }
                .padding(.top, 8)
            }
            Divider()
            HStack {
                Button("Forget Device…", role: .destructive) { showForgetConfirmation = true }
                Spacer()
                Button("Cancel", action: onDone).keyboardShortcut(.cancelAction)
                Button("Done") {
                    let trimmed = address.trimmingCharacters(in: .whitespacesAndNewlines)
                    if trimmed == (device.fallbackHost ?? "") || trustedDevicesStore.setFallbackHost(deviceId: device.id, fallbackHost: trimmed) {
                        onDone()
                    } else {
                        showAdvanced = true
                        invalid = true
                    }
                }.keyboardShortcut(.defaultAction)
            }
        }
        .padding(24)
        .frame(width: 420)
        .onAppear { address = device.fallbackHost ?? "" }
        .confirmationDialog("Forget \(device.deviceName)?", isPresented: $showForgetConfirmation, titleVisibility: .visible) {
            Button("Forget", role: .destructive, action: onForget)
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("This removes \(device.deviceName) from your trusted devices across the mesh. You’ll need to pair again to reconnect.")
        }
    }
}
