import SwiftUI

/// One set of connections for the menu, workspace, detached windows and Droppy.
struct MacServices {
    let transport: TransportManager
    let pairing: PairingViewModel
    let roster: RosterGossipManager
    let mirror: ScreenMirrorController
    let messages: MessagesManager
    let notifications: NotificationMirrorManager
    let media: MediaControlManager
    let clipboard: ClipboardSyncManager
    let proximity: BLEProximityMonitor
    let hotspot: InstantHotspot
    let battery: BatterySyncManager
    let ring: RingManager
    let transfers: FileTransferCoordinator
    let phoneFiles: PhoneFilesMounts
    let controls: PhoneControls
    let droppy: DroppyBridge
}

enum Destination: Hashable {
    case device(String), setup, messages, notifications, clipboard, files, apps, mirroring, control
    case general, sync, permissions, connection, privacy

    var title: String {
        switch self {
        case .device: return "Mando"
        case .setup: return "Setup"
        case .messages: return "Messages"
        case .notifications: return "Notifications"
        case .clipboard: return "Clipboard"
        case .files: return "Files & Transfers"
        case .apps: return "Android Apps"
        case .mirroring: return "Screen Mirroring"
        case .control: return "Universal Control"
        case .general: return "General"
        case .sync: return "Sync"
        case .permissions: return "Permissions"
        case .connection: return "Connectivity"
        case .privacy: return "Security & Privacy"
        }
    }
}

final class MandoWorkspace: NSObject, ObservableObject, NSWindowDelegate {
    enum Sheet: Identifiable, Hashable {
        case pair, dnd, info(String)
        var id: Self { self }
    }

    let services: MacServices
    @Published var destination: Destination {
        didSet {
            if case .device(let id) = destination { targetID = id }
        }
    }
    @Published var targetID: String?
    @Published var sheet: Sheet?
    @Published var problem: String?
    private(set) var window: NSWindow?

    init(services: MacServices) {
        self.services = services
        let first = TrustedDevicesStore.shared.devices.first?.id
        targetID = first
        destination = OnboardingPreferences.isCompleted ? first.map(Destination.device) ?? .general : .setup
    }

    func show(_ page: Destination? = nil) {
        if let page { destination = page }
        if window == nil {
            let controller = NSHostingController(rootView: WorkspaceView(workspace: self))
            let window = NSWindow(contentViewController: controller)
            window.styleMask = [.titled, .closable, .miniaturizable, .resizable, .fullSizeContentView]
            window.toolbarStyle = .unified
            window.title = "Mando"
            window.isReleasedWhenClosed = false
            window.delegate = self
            window.setContentSize(NSSize(width: 940, height: 650))
            window.center()
            window.setFrameAutosaveName("MandoWorkspace")
            self.window = window
        }
        NSApp.setActivationPolicy(.regular)
        window?.makeKeyAndOrderFront(nil)
        NSApp.activate()
    }

    func pair() {
        show()
        if sheet == nil { sheet = .pair }
    }

    func windowWillClose(_ notification: Notification) {
        if sheet == .pair { services.pairing.reset() }
        sheet = nil
        services.messages.close()
        window = nil
        Self.hideDockIfIdle(closing: notification.object as? NSWindow)
    }

    static func hideDockIfIdle(closing: NSWindow?) {
        if !NSApp.windows.contains(where: { $0 !== closing && ($0.isVisible || $0.isMiniaturized) && $0.canBecomeMain }) {
            NSApp.setActivationPolicy(.accessory)
        }
    }

    func openFiles(_ device: TrustedDevice) {
        Task { @MainActor in
            do {
                try await services.phoneFiles.show(deviceId: device.id, name: device.deviceName)
            } catch {
                show(.files)
                problem = "Couldn’t open \(device.deviceName) in Finder. Check the connection and allow file access in Mando on the device."
            }
        }
    }
}

extension TransportManager {
    func connectivity(_ id: String) -> Connectivity {
        DeviceConnectivity.classify(id, directIds: connectedDeviceIds, meshIds: meshReachableDeviceIds, relayedIds: relayedDeviceIds)
    }
}
