// Modified for Mando from vmd1/gossip.
import SwiftUI
import AppKit
import UserNotifications
import Combine
import CryptoKit

@main
struct ConnectApp: App {
    @NSApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate

    private let workspace: MandoWorkspace
    private let dndSyncManager: DNDSyncManager
    private let lockOnLeaveManager: LockOnLeaveManager
    /// Shares this Mac's BLE beacon key (a direct-only state slot) and stores peers'; held for its handlers.
    private let beaconKeyManager: BeaconKeyManager
    private let phoneInputManager: PhoneInputManager

    /// Holds the `connectionState` subscription that starts and stops clipboard watching and refreshes the notification
    /// authorization (see `init()`). Must live somewhere with the app's own lifetime, not a SwiftUI view's —
    /// `MenuBarView`'s content (and any `.onChange` on it) isn't guaranteed to exist until the
    /// user opens the tray at least once, the same bug `transport.start()`/`onOpenURLs` already
    /// hit twice in this codebase. A `State` class box because `ConnectApp` itself is a struct.
    private final class SubscriptionBox { var cancellable: AnyCancellable? }
    private let subscriptions = SubscriptionBox()
    // TEMPORARY: retains the in-flight debug-hotspot-request client so it isn't
    // deallocated before its async GATT exchange completes — remove alongside the
    // debug URL hook itself once real UI testing supersedes it.
    private final class HotspotClientBox { var client: HotspotGattClient? }
    private let debugHotspotClientBox = HotspotClientBox()
    private let fallbackDialSubscriptions = SubscriptionBox()

    init() {
        // Must come before anything that binds a port, starts BLE or watches the pasteboard.
        SingleInstanceGuard.exitIfAnotherInstanceIsRunning()
        if !ProductionBlobStore.isRunningUnderTest {
            migrateGossipPreferences()
        }
        let transport = TransportManager()
        let screenMirror = ScreenMirrorController()
        let pairingViewModel = PairingViewModel(transportManager: transport)
        let mediaControl = MediaControlManager(transportManager: transport)
        let notificationMirror = NotificationMirrorManager(transportManager: transport)
        UNUserNotificationCenter.current().delegate = notificationMirror
        dndSyncManager = DNDSyncManager(transportManager: transport)
        let clipboardSync = ClipboardSyncManager(transportManager: transport)
        let roster = RosterGossipManager(transportManager: transport)
        beaconKeyManager = BeaconKeyManager(transportManager: transport)
        phoneInputManager = PhoneInputManager()
        phoneInputManager.register(on: transport.router)
        phoneInputManager.publishStatus(on: transport)
        // Permission and the switch can change at any time; the core ignores an unchanged value, so a timer is enough.
        let phoneInput = phoneInputManager
        Timer.scheduledTimer(withTimeInterval: 5, repeats: true) { [weak transport] _ in
            if let transport { phoneInput.publishStatus(on: transport) }
        }
        let messagesManager = MessagesManager(transport: transport, devices: TrustedDevicesStore.shared)
        let bleMonitor = BLEProximityMonitor(trustedDevicesStore: TrustedDevicesStore.shared)
        let hotspotStates = HotspotStateManager(transportManager: transport)
        let hotspot = InstantHotspot(states: hotspotStates, ble: bleMonitor)
        lockOnLeaveManager = LockOnLeaveManager(
            transportManager: transport,
            trustedDevicesStore: TrustedDevicesStore.shared,
            bleProximityMonitor: bleMonitor
        )
        let ring = RingManager(transportManager: transport)
        let fileTransfer = FileTransferCoordinator(transport: transport)
        let battery = BatterySyncManager(transportManager: transport)
        battery.start()
        UniversalControlCoordinator.shared.configure(transport: transport)
        let phoneFiles = PhoneFilesMounts(transport: transport)
        let controls = PhoneControls(transport: transport)
        let droppyBridge = DroppyBridge(transport: transport, battery: battery, notifications: notificationMirror,
                                    ring: ring, media: mediaControl, messages: messagesManager, screenMirror: screenMirror,
                                    hotspot: hotspot, clipboard: clipboardSync, proximity: bleMonitor, fileTransfer: fileTransfer,
                                    phoneFiles: phoneFiles, controls: controls)
        workspace = MandoWorkspace(services: MacServices(
            transport: transport, pairing: pairingViewModel, roster: roster, mirror: screenMirror,
            messages: messagesManager, notifications: notificationMirror, media: mediaControl,
            clipboard: clipboardSync, proximity: bleMonitor, hotspot: hotspot, battery: battery,
            ring: ring, transfers: fileTransfer, phoneFiles: phoneFiles, controls: controls, droppy: droppyBridge
        ))
        appDelegate.workspace = workspace
        fileTransfer.showingInbox = { [weak workspace] in
            workspace?.destination == .files && workspace?.window?.isKeyWindow == true
        }
        droppyBridge.start()
        // While the droplet is connected it shows notifications and battery alerts; Mando's own would be duplicates.
        notificationMirror.suppressesLocalBanners = { [weak droppyBridge] in droppyBridge?.hasClients == true }
        battery.suppressesLowBatteryAlert = { [weak droppyBridge] in droppyBridge?.hasClients == true }

        // Must run unconditionally at process launch, not from the menu-bar
        // dropdown's `.onAppear` (the previous location): for a
        // `.menuBarExtraStyle(.window)` scene, that content only composes —
        // and `.onAppear` only fires — the first time the user actually opens
        // the tray. Auto-reconnecting to an already-trusted peer (the entire
        // point of a background sync app) was silently never happening after
        // a fresh launch until the user happened to click the menu-bar icon.
        transport.start()
        notificationMirror.requestAuthorizationIfNeeded()

        // Same reasoning as `transport.start()` above, and the same bug: this was
        // previously wired from `MenuBarView`'s `.onAppear`, so `connect://` URLs
        // (from the Shortcuts "When Focus is turned on/off" automations) were
        // silently dropped by `AppDelegate.application(_:open:)`'s `onOpenURLs?(urls)`
        // no-op on `nil` until the user opened the menu bar tray at least once after
        // launch.
        appDelegate.onOpenURLs = { [dndSyncManager, bleMonitor, debugHotspotClientBox, screenMirror, transport, weak workspace] urls in
            for url in urls {
                guard url.scheme == "mando" || url.scheme == "connect" else { continue }
                if url.host == "pair" {
                    workspace?.pair()
                } else if url.host == "messages" {
                    workspace?.show(.messages)
                } else if url.host == "mirror" {
                    workspace?.show(.mirroring)
                } else if isDebugHookURL(url) {
                    // Developer hooks (`open connect://debug-mirror` etc.). They exist only in Debug builds: in a
                    // shipped app any web page or app could open these URLs and start mirroring a phone's screen.
                    #if DEBUG
                    if url.host == "debug-mirror" || url.host == "debug-stop-mirror" {
                        // TEMPORARY debug hook: `open connect://debug-mirror` starts on-device mirroring of
                        // the first connected trusted Android device without clicking the tray (remove
                        // once there's UI-driven test coverage); `debug-stop-mirror` ends it.
                        if url.host == "debug-stop-mirror" { screenMirror.stop(); continue }
                        let target = TrustedDevicesStore.shared.devices.first { transport.hostWithZone(for: $0.deviceId) != nil }
                        guard let target else { NSLog("debug-mirror: no connected trusted device"); continue }
                        NSLog("debug-mirror: starting for \(target.deviceName)")
                        screenMirror.start(deviceId: target.deviceId, deviceName: target.deviceName, transport: transport)
                    } else if url.host == "debug-hotspot-request" {
                        // TEMPORARY debug hook to live-test HotspotGattClient end to end
                        // before there's a scriptable UI path — remove once this is
                        // exercised through the real "Request Hotspot" menu bar button
                        // instead.
                        let phones = TrustedDevicesStore.shared.devices.filter { $0.deviceType == .androidPhone }
                        guard let deviceId = phones.first?.deviceId,
                              let peripheralId = bleMonitor.peripheralIdentifierByDeviceId[deviceId] else {
                            continue
                        }
                        let client = HotspotGattClient()
                        debugHotspotClientBox.client = client
                        client.requestToggle(providerId: deviceId, peripheralIdentifier: peripheralId, enable: true) { result in
                            debugHotspotClientBox.client = nil
                        }
                    }
                    #endif
                } else {
                    dndSyncManager.handleIncomingURL(url)
                }
            }
        }
        droppyBridge.openURLs = appDelegate.onOpenURLs

        // Same reasoning as `transport.start()`/`onOpenURLs` above: must not depend on
        // `MenuBarView`'s content ever having appeared. In particular
        // `reportInitialSyncState()` reconciling a pre-existing DND mismatch needs to fire
        // on *every* connect, including the very first one after a fresh launch — which is
        // exactly the case most likely to happen before the user has ever opened the tray.
        let clipboard = clipboardSync
        subscriptions.cancellable = transport.$connectionState.sink { [clipboard, notificationMirror] state in
            if case .connected = state {
                clipboard.start()
                notificationMirror.refreshAuthorizationStatus()
            } else {
                clipboard.stop()
            }
        }

        // Mac normally only ever *discovers* peers (Bonjour browse) — it has no equivalent
        // to Android's fallback dial loop, so a Mac that isn't on the paired phone's LAN/mDNS
        // domain (e.g. bridged only by a Tailscale tunnel) has no path back to CONNECTED at
        // all. Mirrors Android's `SyncForegroundService.runFallbackDialLoop`: while not
        // connected/handshaking, and only if the user configured a fallback address for a
        // trusted device (Trusted Devices list in the menu), periodically dial it directly on
        // the fixed port, bypassing discovery. See `TrustedDevice.fallbackHost` and
        // `docs/wire-protocol.md`.
        // Dials *every* trusted device with a configured fallback host that
        // isn't already connected — not just the first one found while fully
        // idle. With a mesh, this Mac may already be connected to some
        // trusted devices while still needing to fallback-dial others.
        let trustedDevices = TrustedDevicesStore.shared
        let tailnet = TailnetAddresses(transport: transport)
        fallbackDialSubscriptions.cancellable = Timer.publish(every: 15, on: .main, in: .common)
            .autoconnect()
            .sink { [transport, trustedDevices, tailnet] _ in
                for target in trustedDevices.allDevices() {
                    // One typed in wins; else the tailnet address the device published (Tailscale, set up by itself).
                    guard let host = target.fallbackHost.flatMap({ $0.isEmpty ? nil : $0 }) ?? tailnet.host(for: target.deviceId)
                    else { continue }
                    guard !transport.connectedDeviceIds.contains(target.deviceId) else { continue }
                    guard let keyData = Data(base64Encoded: target.publicKeyBase64),
                          let staticKey = try? Curve25519.KeyAgreement.PublicKey(rawRepresentation: keyData)
                    else { continue }
                    transport.connect(toFallbackHost: host, remoteStaticKey: staticKey, deviceId: target.deviceId)
                }
            }
    }

    var body: some Scene {
        MenuBarExtra("Mando", image: .mando) {
            MenuBarView(workspace: workspace)
        }
        .menuBarExtraStyle(.menu)
        .commands {
            CommandGroup(replacing: .appSettings) {
                Button("Settings…") { workspace.show(.general) }.keyboardShortcut(",")
            }
            CommandGroup(replacing: .newItem) {
                Button("Open Mando") { workspace.show() }.keyboardShortcut("0")
                Button("Pair Device…") { workspace.pair() }.keyboardShortcut("n", modifiers: [.command, .shift])
            }
            CommandMenu("Go") {
                Button("Messages") { workspace.show(.messages) }.keyboardShortcut("1", modifiers: [.command, .option])
                Button("Notifications") { workspace.show(.notifications) }.keyboardShortcut("2", modifiers: [.command, .option])
                Button("Clipboard") { workspace.show(.clipboard) }.keyboardShortcut("3", modifiers: [.command, .option])
                Button("Files & Transfers") { workspace.show(.files) }.keyboardShortcut("4", modifiers: [.command, .option])
                Button("Android Apps") { workspace.show(.apps) }.keyboardShortcut("5", modifiers: [.command, .option])
                Button("Screen Mirroring") { workspace.show(.mirroring) }.keyboardShortcut("6", modifiers: [.command, .option])
                Button("Universal Control") { workspace.show(.control) }.keyboardShortcut("7", modifiers: [.command, .option])
            }
        }
    }
}

// Keep existing choices, especially features the user disabled, across the bundle ID change.
func migrateGossipPreferences(defaults: UserDefaults = .standard, from oldID: String = "dev.vmd1.gossip.Gossip") {
    let marker = "migratedGossipPreferences"
    guard !defaults.bool(forKey: marker) else { return }
    let old = defaults.persistentDomain(forName: oldID) ?? [:]
    for (key, value) in old where defaults.object(forKey: key) == nil {
        if key.hasPrefix("feature.") || key.hasPrefix("relay.") || key.hasPrefix("universalControl.") ||
            ["onboarding.completed", "clipboardHistoryEnabled", "find.lastPhoneLocations",
             "dev.vmd1.gossip.tailnetHosts", "NSWindow Frame GossipMessages"].contains(key) {
            defaults.set(value, forKey: key)
        }
    }
    defaults.set(true, forKey: marker)
}

/// `connect://debug-*` developer hooks: recognised only in Debug builds. In Release this is always false, so those
/// URLs fall through to the normal handler and do nothing.
private func isDebugHookURL(_ url: URL) -> Bool {
    #if DEBUG
    return ["debug-mirror", "debug-stop-mirror", "debug-hotspot-request"].contains(url.host)
    #else
    return false
    #endif
}
