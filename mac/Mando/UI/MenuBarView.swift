// Modified for Mando from vmd1/gossip.
import SwiftUI

struct MenuBarView: View {
    @ObservedObject var workspace: MandoWorkspace
    @ObservedObject private var devices = TrustedDevicesStore.shared
    @ObservedObject private var features = FeatureSettings.shared

    var body: some View {
        let services = workspace.services
        if let selected = devices.devices.first(where: { $0.id == workspace.targetID }) ?? devices.devices.first {
            MenuStatus(device: selected, transport: services.transport, battery: services.battery,
                       proximity: services.proximity, mirror: services.mirror, transfers: services.transfers)
            DeviceCommands(device: selected, workspace: workspace)
            if devices.devices.count > 1 {
                Menu("Switch Device") {
                    ForEach(devices.devices) { device in
                        Button(device.deviceName, systemImage: device.id == selected.id ? "checkmark" : device.deviceType.symbolName) {
                            workspace.targetID = device.id
                            if case .device = workspace.destination { workspace.destination = .device(device.id) }
                        }
                    }
                }
            }
            Divider()
        } else {
            Button("Pair Device…", systemImage: "plus.circle", action: workspace.pair)
        }
        if features.isEnabled(.messages) {
            Button("Messages", systemImage: "message") { workspace.show(.messages) }
        }
        if features.isEnabled(.notifications) {
            Button("Notifications", systemImage: "bell") { workspace.show(.notifications) }
        }
        Button("Clipboard", systemImage: "list.clipboard") { workspace.show(.clipboard) }
        if features.isEnabled(.media) { MediaMenu(media: services.media, transport: services.transport) }
        Divider()
        Button("Open Mando") { workspace.show() }.keyboardShortcut("0")
        Button("Settings…") { workspace.show(.general) }.keyboardShortcut(",")
        Divider()
        Button("Quit Mando") { NSApp.terminate(nil) }.keyboardShortcut("q")
    }
}

private struct MenuStatus: View {
    let device: TrustedDevice
    @ObservedObject var transport: TransportManager
    @ObservedObject var battery: BatterySyncManager
    @ObservedObject var proximity: BLEProximityMonitor
    @ObservedObject var mirror: ScreenMirrorController
    @ObservedObject var transfers: FileTransferCoordinator
    @ObservedObject private var features = FeatureSettings.shared

    var body: some View {
        let level = features.isEnabled(.battery) ? battery.batteryBySenderId[device.id] : nil
        let nearby = proximity.nearbyDeviceIds.contains(device.id)
        Text(device.deviceName)
        Text([transport.connectivity(device.id).label, level.map { "\($0.level)%" + ($0.isCharging ? " charging" : "") },
              nearby ? "Nearby" : nil].compactMap { $0 }.joined(separator: " · "))
        if let error = mirror.lastError { Text(error) }
        if let status = transfers.status(for: device.id) { Text(status) }
        Divider()
    }
}

struct DeviceCommands: View {
    let device: TrustedDevice
    let workspace: MandoWorkspace
    @ObservedObject private var transport: TransportManager
    @ObservedObject private var features = FeatureSettings.shared

    init(device: TrustedDevice, workspace: MandoWorkspace) {
        self.device = device
        self.workspace = workspace
        self.transport = workspace.services.transport
    }

    var body: some View {
        let services = workspace.services
        let link = transport.connectivity(device.id)
        if device.deviceType.isAndroid, features.isEnabled(.screenMirroring) {
            MirrorButton(device: device, controller: services.mirror, transport: transport)
            Button("Open Android App…", systemImage: "square.grid.2x2") {
                workspace.targetID = device.id
                workspace.show(.apps)
            }.disabled(link != .direct)
        }
        Button("Send Files…", systemImage: "paperplane") { services.transfers.chooseAndSend(to: device) }
            .disabled(link != .direct)
        if device.deviceType.isAndroid {
            Button("Open in Finder", systemImage: "folder") { workspace.openFiles(device) }
                .disabled(link != .direct && link != .relayed)
        }
        if features.isEnabled(.findDevice) {
            RingButton(device: device, ring: services.ring).disabled(link == .none)
        }
        if device.deviceType == .androidPhone, features.isEnabled(.hotspot) {
            HotspotToggle(device: device, hotspot: services.hotspot)
        }
        Button("Device Info…", systemImage: "info.circle") {
            workspace.show(.device(device.id))
            workspace.sheet = .info(device.id)
        }
    }
}

private struct MediaMenu: View {
    @ObservedObject var media: MediaControlManager
    @ObservedObject var transport: TransportManager

    var body: some View {
        ForEach(TrustedDevicesStore.shared.devices) { device in
            if let song = media.nowPlayingByDevice[device.id], transport.connectivity(device.id) != .none {
                Menu("Now Playing on \(device.deviceName)") {
                    Text(song.title)
                    if !song.artist.isEmpty { Text(song.artist) }
                    PlaybackButtons(media: media, deviceID: device.id, playing: song.isPlaying)
                }
            }
        }
    }
}

struct PlaybackButtons: View {
    @ObservedObject var media: MediaControlManager
    let deviceID: String
    let playing: Bool

    var body: some View {
        Button("Previous", systemImage: "backward.fill") { media.sendCommand(.previous, to: deviceID) }
        Button(playing ? "Pause" : "Play", systemImage: playing ? "pause.fill" : "play.fill") {
            media.sendCommand(playing ? .pause : .play, to: deviceID)
        }
        Button("Next", systemImage: "forward.fill") { media.sendCommand(.next, to: deviceID) }
    }
}
