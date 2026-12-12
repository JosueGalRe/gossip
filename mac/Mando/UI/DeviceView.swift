import SwiftUI

extension Connectivity {
    var label: String {
        switch self {
        case .direct: return "Direct connection"
        case .relayed: return "Connected via relay"
        case .mesh: return "Via another device"
        case .none: return "Offline"
        }
    }

    var color: Color {
        switch self {
        case .direct: return .green
        case .relayed: return .teal
        case .mesh: return .blue
        case .none: return .secondary
        }
    }
}

struct DeviceView: View {
    let device: TrustedDevice
    @ObservedObject var workspace: MandoWorkspace
    @ObservedObject var transport: TransportManager
    @ObservedObject var mirror: ScreenMirrorController
    @ObservedObject var battery: BatterySyncManager
    @ObservedObject var proximity: BLEProximityMonitor
    @ObservedObject var transfers: FileTransferCoordinator
    @ObservedObject var controls: PhoneControls
    @ObservedObject private var features = FeatureSettings.shared
    private var link: Connectivity { transport.connectivity(device.id) }
    private var services: MacServices { workspace.services }
    private var canMirror: Bool { device.deviceType.isAndroid && features.isEnabled(.screenMirroring) }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                header
                if canMirror && link == .direct {
                    AppWindowPickerView(device: device, controller: mirror, transport: transport, compact: true) {
                        workspace.destination = .apps
                    }
                    .frame(minHeight: 125, alignment: .top)
                }
                if let error = mirror.lastError { Text(error).foregroundStyle(.red) }
                if features.isEnabled(.media) { NowPlayingView(device: device, media: services.media, transport: transport) }
                GroupBox {
                    VStack(spacing: 12) {
                        if device.deviceType.isAndroid {
                            HStack {
                                Label("Device files", systemImage: "folder")
                                Spacer()
                                Button("Open in Finder") { workspace.openFiles(device) }
                                    .disabled(link != .direct && link != .relayed)
                            }
                            Divider()
                        }
                        HStack {
                            Label("File transfers", systemImage: "arrow.up.arrow.down")
                            Spacer()
                            if let status = transfers.status(for: device.id) { Text(status).foregroundStyle(.secondary).lineLimit(1) }
                            Button("View Transfers") { workspace.destination = .files }
                        }
                        if device.deviceType.isAndroid {
                            Divider()
                            HandoffButtons(device: device, controls: controls, online: link != .none)
                        }
                    }.padding(8)
                }
                if device.deviceType.isAndroid {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Device Controls").font(.headline)
                        GroupBox {
                            VStack(spacing: 12) {
                                if features.isEnabled(.dnd), let enabled = controls.dnd[device.id] {
                                    RemoteSwitch(title: "Do Not Disturb", symbol: "moon", enabled: enabled) {
                                        controls.send(.dnd($0), to: device.id)
                                    }.disabled(link == .none)
                                    Divider()
                                }
                                if device.deviceType == .androidPhone && features.isEnabled(.lockOnLeave) {
                                    RemoteSwitch(title: "Lock this Mac when the phone leaves", symbol: "lock",
                                                 enabled: device.lockOnLeaveEnabled) {
                                        controls.send(.lockOnLeave($0), to: device.id)
                                    }.disabled(link == .none)
                                    Divider()
                                }
                                HStack {
                                    Label("Universal Control", systemImage: "display.2")
                                    Spacer()
                                    Button(features.isEnabled(.universalControl) ? "Arrange Devices…" : "Settings…") {
                                        workspace.destination = features.isEnabled(.universalControl) ? .control : .general
                                    }
                                }
                                if device.deviceType == .androidPhone && features.isEnabled(.hotspot) {
                                    HotspotToggle(device: device, hotspot: services.hotspot, inline: true)
                                }
                                if features.isEnabled(.findDevice), let location = controls.locations[device.id]?.fix {
                                    Divider()
                                    locationRow(location)
                                }
                            }.padding(8)
                        }
                    }
                }
            }
            .frame(maxWidth: 640, alignment: .leading)
            .padding(24)
            .frame(maxWidth: .infinity)
            .contentShape(Rectangle())
        }
        .modifier(FileDrop(device: device, workspace: workspace))
        .toolbar {
            if features.isEnabled(.findDevice) {
                RingButton(device: device, ring: services.ring).disabled(link == .none)
            }
            Button("Device Info", systemImage: "info.circle") { workspace.sheet = .info(device.id) }
                .help("Device Info")
        }
    }

    private var header: some View {
        HStack(spacing: 24) {
            if device.deviceType == .androidPhone {
                Image(.phoneArtwork).resizable().scaledToFit().frame(width: 116)
                    .shadow(color: .black.opacity(0.18), radius: 4, y: 3).accessibilityHidden(true)
            } else {
                Image(systemName: device.deviceType.symbolName).resizable().scaledToFit()
                    .foregroundStyle(.secondary).frame(width: 116, height: 116).accessibilityHidden(true)
            }
            VStack(alignment: .leading, spacing: 12) {
                Text(device.deviceName).font(.largeTitle.bold()).lineLimit(2).textSelection(.enabled)
                HStack(spacing: 8) {
                    Circle().fill(link.color).frame(width: 8, height: 8)
                    Text(link.label)
                    if link != .none, let network = controls.network[device.id], network.transport != "none" {
                        Text(network.transport == "wifi" ? "Wi-Fi" : network.transport.capitalized)
                            .help(network.signal.map { "Signal: \($0) of 4" } ?? "")
                    }
                    if features.isEnabled(.battery), let level = battery.batteryBySenderId[device.id] {
                        BatteryLabel(battery: level)
                    }
                    if proximity.nearbyDeviceIds.contains(device.id) { Text("· Nearby") }
                }.foregroundStyle(.secondary).font(.callout)
                HStack {
                    if canMirror {
                        MirrorButton(device: device, controller: mirror, transport: transport)
                            .buttonStyle(.borderedProminent)
                    }
                    Button("Send Files…", systemImage: "paperplane") { transfers.chooseAndSend(to: device) }
                        .disabled(link != .direct)
                }
                .controlSize(.large)
                if link != .direct {
                    Text(canMirror ? "Connect directly on the same network to mirror, launch apps or send files." :
                            "Connect directly to send files.").font(.callout).foregroundStyle(.secondary)
                }
            }
        }
    }

    private func locationRow(_ location: LastPhoneLocation) -> some View {
        let position = "\(Double(location.latitudeE6) / 1e6),\(Double(location.longitudeE6) / 1e6)"
        return HStack {
            Label("Last location", systemImage: "location")
            Text(Date(timeIntervalSince1970: Double(location.timestamp) / 1000), style: .relative)
                .foregroundStyle(.secondary).help("Within \(location.accuracy) m")
            Spacer()
            if let url = URL(string: "maps://?q=\(position)") {
                Link("Open in Maps", destination: url)
            }
            Button("Clear Location", systemImage: "xmark.circle") { controls.clearLocation(device.id) }
                .labelStyle(.iconOnly).buttonStyle(.borderless).help("Clear Location")
        }
    }
}

private struct RemoteSwitch: View {
    let title: String
    let symbol: String
    let enabled: Bool
    let request: (Bool) -> Bool
    @State private var pending = false
    @State private var failed = false

    var body: some View {
        HStack {
            Label(title, systemImage: symbol)
            Spacer()
            if failed { Text("Not confirmed").foregroundStyle(.secondary) }
            if pending { ProgressView().controlSize(.small) }
            Toggle(title, isOn: Binding(get: { enabled }, set: { value in
                pending = request(value)
                failed = !pending
            }))
            .toggleStyle(.switch).labelsHidden().disabled(pending)
        }
        .onChange(of: enabled) { pending = false; failed = false }
        .task(id: pending) {
            guard pending else { return }
            try? await Task.sleep(for: .seconds(8))
            if !Task.isCancelled { pending = false; failed = true }
        }
    }
}

private struct HandoffButtons: View {
    let device: TrustedDevice
    let controls: PhoneControls
    let online: Bool
    @State private var calling = false
    @State private var presented = false
    @State private var input = ""
    @State private var failed = false

    var body: some View {
        HStack {
            Label("On \(device.deviceName)", systemImage: device.deviceType.symbolName).lineLimit(1)
            Spacer()
            if device.deviceType == .androidPhone {
                Button("Call…") { present(call: true) }.disabled(!online)
            }
            Button("Open Link…") { present(call: false) }.disabled(!online)
        }
        .popover(isPresented: $presented) {
            let command = calling ? PhoneControls.Command.call(input) : .open(input)
            VStack(alignment: .leading, spacing: 12) {
                Text(calling ? "Call from \(device.deviceName)" : "Open on \(device.deviceName)").font(.headline)
                TextField(calling ? "Phone number" : "https://example.com", text: $input)
                if calling { Text("The call may start immediately.").foregroundStyle(.secondary) }
                if !online || failed { Text("Check the device connection.").foregroundStyle(.secondary) }
                HStack {
                    Spacer()
                    Button("Cancel") { presented = false }.keyboardShortcut(.cancelAction)
                    Button(calling ? "Call" : "Open Link") {
                        if controls.send(command, to: device.id) { presented = false } else { failed = true }
                    }.disabled(!online || command.message == nil).buttonStyle(.borderedProminent)
                }
            }.padding(16).frame(width: 320)
        }
    }

    private func present(call: Bool) {
        input = ""
        calling = call
        failed = false
        presented = true
    }
}

struct BatteryLabel: View {
    let battery: BatteryState

    var body: some View {
        let low = battery.level <= BatterySyncManager.lowThreshold && !battery.isCharging
        let symbol = battery.isCharging ? "battery.100.bolt" : "battery.\(min(4, max(0, (battery.level + 12) / 25)) * 25)"
        Label("\(battery.level)%", systemImage: symbol)
            .foregroundStyle(low ? Color.red : battery.isCharging ? Color.green : Color.secondary)
            .help(battery.isCharging ? "Charging" : "On battery")
    }
}

struct RingButton: View {
    let device: TrustedDevice
    @ObservedObject var ring: RingManager

    var body: some View {
        let ringing = ring.ringingPeers.contains(device.id)
        let title = ringing ? "Stop Ringing" : "Ring Device"
        Button(title, systemImage: ringing ? "bell.slash" : "bell.and.waves.left.and.right") {
            ring.toggleRing(device.id)
        }.help(title)
    }
}

struct MirrorButton: View {
    let device: TrustedDevice
    @ObservedObject var controller: ScreenMirrorController
    @ObservedObject var transport: TransportManager

    var body: some View {
        let current = controller.mirroringDeviceId == device.id
        let busy = controller.state != .idle
        let title = current && busy ? (controller.state == .starting ? "Cancel Mirroring" : "Stop Mirroring") : "Mirror Screen"
        Button(title, systemImage: current && busy ? "stop.circle" : "rectangle.on.rectangle") {
            if current && busy { controller.stop() }
            else { controller.start(deviceId: device.id, deviceName: device.deviceName, transport: transport) }
        }
        .disabled(busy ? !current : transport.connectivity(device.id) != .direct)
        .help(busy && !current ? "Stop mirroring the other device first." : title)
    }
}

struct HotspotToggle: View {
    let device: TrustedDevice
    @ObservedObject var hotspot: InstantHotspot
    var inline = false
    @State private var failed = false

    var body: some View {
        if let state = hotspot.state(for: device.id) {
            if inline { Divider() }
            Toggle(isOn: Binding(get: { state.enabled }, set: { enable in
                failed = false
                hotspot.request(device.id, enable: enable) { failed = !$0 }
            })) {
                Label(hotspot.isRequesting(device.id) ? "Requesting Hotspot…" : "Instant Hotspot", systemImage: "personalhotspot")
                if state.enabled, let ssid = state.ssid { Text(ssid) }
            }
            .toggleStyle(.switch)
            .disabled(hotspot.isRequesting(device.id))
            if failed { Text("Hotspot request failed. Check Bluetooth and move the phone closer.").foregroundStyle(.secondary) }
        } else if inline {
            Divider()
            HStack {
                Label("Instant Hotspot", systemImage: "personalhotspot")
                Spacer()
                Text("Bring the phone nearby").foregroundStyle(.secondary)
            }
        }
    }
}

private struct NowPlayingView: View {
    let device: TrustedDevice
    @ObservedObject var media: MediaControlManager
    @ObservedObject var transport: TransportManager
    @State private var seek: Double?
    @State private var volume: Double?

    var body: some View {
        if let song = media.nowPlayingByDevice[device.id], transport.connectivity(device.id) != .none {
            VStack(spacing: 8) {
                player(song)
                HStack {
                    if song.durationMs > 0 {
                        Slider(value: Binding(get: { seek ?? Double(max(0, min(song.positionMs, song.durationMs))) },
                                              set: { seek = $0 }), in: 0...Double(song.durationMs)) { editing in
                            if !editing, let seek {
                                media.sendCommand(song.isPlaying ? .play : .pause, seekMs: Int(seek), to: device.id)
                                self.seek = nil
                            }
                        }.accessibilityLabel("Playback position")
                    }
                    if let level = song.extras.volume {
                        Image(systemName: "speaker.wave.2").foregroundStyle(.secondary)
                        Slider(value: Binding(get: { volume ?? Double(level) }, set: { volume = $0 }), in: 0...100) { editing in
                            if !editing, let volume {
                                media.sendVolume(Int(volume.rounded()), to: device.id)
                                self.volume = nil
                            }
                        }.accessibilityLabel("Volume").frame(width: 100)
                    }
                }.controlSize(.small)
            }
        }
    }

    private func player(_ song: NowPlayingState) -> some View {
        HStack(spacing: 12) {
            if let data = song.artworkData, let image = NSImage(data: data) {
                Image(nsImage: image).resizable().scaledToFill().frame(width: 48, height: 48)
                    .clipShape(RoundedRectangle(cornerRadius: 8))
            } else { Image(systemName: "music.note").font(.title2) }
            VStack(alignment: .leading, spacing: 4) {
                Text(song.title.isEmpty ? "Now Playing" : song.title).font(.headline)
                Text(song.artist).foregroundStyle(.secondary)
            }.lineLimit(1)
            Spacer()
            PlaybackButtons(media: media, deviceID: device.id, playing: song.isPlaying)
                .labelStyle(.iconOnly).buttonStyle(.borderless)
            Menu("Playback Options", systemImage: "ellipsis.circle") {
                if let volume = song.extras.volume { Text("Volume: \(volume)%") }
                Button("Volume Up") { media.sendVolume(up: true, to: device.id) }
                Button("Volume Down") { media.sendVolume(up: false, to: device.id) }
                if let shuffle = song.extras.shuffle {
                    Button(shuffle ? "Turn Shuffle Off" : "Turn Shuffle On") {
                        media.sendMode(shuffle: !shuffle, repeatMode: nil, to: device.id)
                    }
                }
                if let repeatMode = song.extras.repeatMode {
                    Menu("Repeat") {
                        ForEach(["off", "all", "one"], id: \.self) { mode in
                            Button(mode.capitalized, systemImage: mode == repeatMode ? "checkmark" : "repeat") {
                                media.sendMode(shuffle: nil, repeatMode: mode, to: device.id)
                            }
                        }
                    }
                }
                if let queue = song.extras.queue, !queue.isEmpty {
                    Menu("Queue") {
                        ForEach(queue, id: \.id) { entry in
                            Button(entry.title, systemImage: entry.current == true ? "checkmark" : "music.note") {
                                media.sendQueuePlay(entry.id, to: device.id)
                            }
                        }
                    }
                }
            }.labelStyle(.iconOnly).menuStyle(.borderlessButton).fixedSize()
        }
    }
}
