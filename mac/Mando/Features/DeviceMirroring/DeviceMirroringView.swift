import SwiftUI

struct DeviceMirroringView: View {
    @ObservedObject var trustedDevicesStore: TrustedDevicesStore
    @ObservedObject var transportManager: TransportManager
    @ObservedObject var screenMirrorController: ScreenMirrorController
    @ObservedObject var batterySyncManager: BatterySyncManager
    @ObservedObject var featureSettings: FeatureSettings

    var body: some View {
        let rows = DeviceMirroringRows.rows(
            devices: trustedDevicesStore.devices, connectedIds: transportManager.connectedDeviceIds,
            meshIds: transportManager.meshReachableDeviceIds, relayedIds: transportManager.relayedDeviceIds,
            batteries: batterySyncManager.batteryBySenderId
        )
        Form {
            Section {
                ForEach(rows) { row in
                    if let device = trustedDevicesStore.device(for: row.id) {
                        HStack(spacing: 12) {
                            Image(systemName: row.deviceType.symbolName).font(.title2).foregroundStyle(row.connectivity.color)
                            VStack(alignment: .leading, spacing: 4) {
                                Text(row.name).font(.headline)
                                HStack {
                                    Text(row.connectivity.label)
                                    if featureSettings.isEnabled(.battery), let battery = row.battery {
                                        BatteryLabel(battery: battery)
                                    }
                                }.foregroundStyle(.secondary)
                            }
                            Spacer()
                            MirrorButton(device: device, controller: screenMirrorController, transport: transportManager)
                        }
                    }
                }
                if rows.isEmpty { Text("Choose Pair Device in the sidebar to add an Android phone or tablet.") }
            } footer: {
                Text("Connect directly on the same network to mirror and control one device at a time.")
            }
            if let error = screenMirrorController.lastError { Text(error).foregroundStyle(.red) }
        }.formStyle(.grouped)
    }
}
