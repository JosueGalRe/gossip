import SwiftUI

struct FilesView: View {
    @ObservedObject var workspace: MandoWorkspace
    @ObservedObject var transfers: FileTransferCoordinator
    @ObservedObject var transport: TransportManager
    @ObservedObject private var store = TrustedDevicesStore.shared

    var body: some View {
        Form {
            Section {
                ForEach(store.devices) { device in
                    let link = transport.connectivity(device.id)
                    HStack {
                        Label(device.deviceName, systemImage: device.deviceType.symbolName).lineLimit(1)
                        Spacer()
                        if device.deviceType.isAndroid {
                            Button("Open in Finder") { workspace.openFiles(device) }
                                .disabled(link != .direct && link != .relayed)
                        }
                        Button("Send Files…") { transfers.chooseAndSend(to: device) }.disabled(link != .direct)
                    }
                    .contentShape(Rectangle())
                    .modifier(FileDrop(device: device, workspace: workspace))
                }
                if store.devices.isEmpty { Button("Pair Device…", action: workspace.pair) }
            } header: { Text("Devices") } footer: {
                Text("Drop files onto a directly connected device to send them. Android storage opens read-only in Finder.")
            }
            Section("Transfers this session") {
                if let status = transfers.status { Text(status).foregroundStyle(.secondary) }
                else { Text("No transfers yet").foregroundStyle(.secondary) }
                ForEach(transfers.activity, id: \.transferId) { info in
                    if let device = store.device(for: info.peerId) {
                        HStack(spacing: 12) {
                            Image(systemName: info.outgoing ? "arrow.up.doc" : "arrow.down.doc").font(.title2)
                            VStack(alignment: .leading, spacing: 4) {
                                Text(info.name).lineLimit(1).truncationMode(.middle)
                                Text("\(device.deviceName) · \(ByteCountFormatter.string(fromByteCount: info.size, countStyle: .file)) · \(info.state.capitalized)")
                                    .font(.callout).foregroundStyle(.secondary)
                                if !info.finished {
                                    ProgressView(value: Double(info.bytes), total: Double(max(info.size, 1)))
                                }
                            }
                            Spacer()
                            if !info.outgoing && info.state == "offered" {
                                Button("Decline") { transfers.respond(info.transferId, accept: false) }
                                Button("Accept") { transfers.respond(info.transferId, accept: true) }
                            } else if !info.finished {
                                Button("Cancel") { transfers.cancel(info.transferId) }
                            } else if info.outgoing && info.state != "done" {
                                Button("Retry") {
                                    transfers.manager.retry(info.transferId, to: device.id) { problem in
                                        DispatchQueue.main.async { workspace.problem = problem }
                                    }
                                }.disabled(transport.connectivity(device.id) != .direct)
                            }
                        }
                    }
                }
            }
        }
        .formStyle(.grouped)
        .toolbar {
            Button("Open Downloads", systemImage: "arrow.down.circle") {
                if let url = FileManager.default.urls(for: .downloadsDirectory, in: .userDomainMask).first {
                    NSWorkspace.shared.open(url)
                }
            }.help("Open Downloads")
        }
    }
}
