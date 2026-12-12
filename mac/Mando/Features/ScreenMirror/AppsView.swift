import SwiftUI

struct AppsView: View {
    @ObservedObject var workspace: MandoWorkspace
    @ObservedObject var transport: TransportManager
    let devices: [TrustedDevice]

    var body: some View {
        if let device = devices.first(where: { $0.id == workspace.targetID }) ?? devices.first {
            VStack(spacing: 12) {
                Picker("Apps on", selection: Binding(get: { device.id }, set: { workspace.targetID = $0 })) {
                    ForEach(devices) { Text($0.deviceName).tag($0.id) }
                }.fixedSize()
                if transport.connectivity(device.id) == .direct {
                    AppWindowPickerView(device: device, controller: workspace.services.mirror, transport: transport)
                        .id(device.id)
                } else {
                    ContentUnavailableView("Direct connection required", systemImage: "wifi.slash",
                        description: Text("Connect \(device.deviceName) and this Mac to the same network to open apps."))
                }
            }.padding(16)
        } else {
            ContentUnavailableView {
                Label("No Android Devices", systemImage: "square.grid.2x2")
            } actions: { Button("Pair Device…", action: workspace.pair) }
        }
    }
}

struct AppWindowPickerView: View {
    let device: TrustedDevice
    @ObservedObject var controller: ScreenMirrorController
    let transport: TransportManager
    var compact = false
    var showAll: (() -> Void)?
    @State private var query = ""
    @State private var hovered: String?
    @State private var timedOut = false
    @State private var request = 0

    private var apps: [ScreenMirrorController.PhoneApp]? { controller.appsByDevice[device.id] }

    var body: some View {
        VStack(spacing: 12) {
            if compact {
                HStack {
                    Text("Android Apps").font(.headline)
                    Spacer()
                    Button("View All", systemImage: "chevron.right") { showAll?() }
                        .labelStyle(.titleAndIcon).buttonStyle(.link)
                }
            } else {
                TextField("Search apps", text: $query).textFieldStyle(.roundedBorder)
                    .frame(maxWidth: 320)
            }
            if let error = controller.appsError[device.id] {
                Text(error).foregroundStyle(.secondary)
                Button("Retry") { request += 1 }
            } else if let apps {
                if compact {
                    HStack(alignment: .top, spacing: 8) {
                        ForEach(Array(apps.lazy.filter { !$0.disabled }.prefix(5))) { app in tile(app) }
                    }
                } else {
                    let shown = query.isEmpty ? apps : apps.filter { $0.label.localizedCaseInsensitiveContains(query) }
                    ScrollView {
                        LazyVGrid(columns: [GridItem(.adaptive(minimum: 96, maximum: 120), spacing: 12)], spacing: 16) {
                            ForEach(shown) { app in tile(app) }
                        }.padding(12)
                    }
                    .overlay { if shown.isEmpty { Text("No Results").foregroundStyle(.secondary) } }
                }
            } else if timedOut {
                Button("No response from \(device.deviceName). Try again") { request += 1 }
            } else { ProgressView("Loading apps…").controlSize(.small) }
            if !compact, let error = controller.lastError { Text(error).foregroundStyle(.red) }
        }
        .task(id: request) {
            timedOut = false
            controller.requestApps(deviceId: device.id, transport: transport)
            try? await Task.sleep(for: .seconds(12))
            if !Task.isCancelled { timedOut = true }
        }
    }

    private func tile(_ app: ScreenMirrorController.PhoneApp) -> some View {
        let open = controller.isAppOpen(app.package, on: device.id)
        let size: CGFloat = compact ? 48 : 60
        return Button {
            controller.start(deviceId: device.id, deviceName: device.deviceName, transport: transport, app: app)
        } label: {
            VStack(spacing: 8) {
                Group {
                    if let icon = controller.iconsByDevice[device.id]?[app.package] {
                        Image(nsImage: icon).resizable().interpolation(.high)
                    } else {
                        Image(systemName: "app.fill").resizable().foregroundStyle(.tertiary)
                    }
                }
                .frame(width: size, height: size)
                .opacity(app.disabled ? 0.45 : 1)
                .overlay(alignment: .bottomTrailing) {
                    if open { Circle().fill(.tint).frame(width: 10, height: 10) }
                }
                Text(app.label).font(.callout).multilineTextAlignment(.center).lineLimit(compact ? 1 : 2)
                if app.disabled { Text("Disabled").font(.caption).foregroundStyle(.secondary) }
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 8)
            .background(Color.primary.opacity(hovered == app.id ? 0.07 : 0), in: RoundedRectangle(cornerRadius: 12))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .onHover { hovered = $0 ? app.id : nil }
        .help(app.disabled ? "\(app.label) is disabled on the phone; opening it enables it first." : "Open \(app.label)")
    }
}
