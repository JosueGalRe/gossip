import SwiftUI
import CoreBluetooth
import UserNotifications

struct OnboardingView: View {
    var onPairNewDevice: () -> Void
    var onOpenDNDSetup: () -> Void
    @ObservedObject var notifications: NotificationMirrorManager
    @ObservedObject var droppy: DroppyBridge
    var onOpenNotificationSettings: () -> Void
    var onFinish: () -> Void

    private enum Step: Int, CaseIterable {
        case otherDevice, permissions, done
    }

    @State private var step: Step = .otherDevice
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    private var notificationStatus: UNAuthorizationStatus { notifications.authorizationStatus }

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Image(nsImage: NSApp.applicationIconImage).resizable().frame(width: 80, height: 80)
                .frame(maxWidth: .infinity).accessibilityHidden(true)
            Text("Set Up Mando").font(.largeTitle.bold()).frame(maxWidth: .infinity)
            ProgressView(value: Double(step.rawValue + 1), total: Double(Step.allCases.count))
                .accessibilityLabel("Setup progress")
            Group {
                switch step {
                case .otherDevice:
                    otherDeviceStep
                case .permissions:
                    permissionsStep
                case .done:
                    doneStep
                }
            }
            .transition(.opacity)
            .animation(reduceMotion ? nil : .easeOut(duration: 0.18), value: step)
        }
        .padding(24)
        .frame(maxWidth: 480)
        .onAppear { notifications.refreshAuthorizationStatus() }
        .onReceive(NotificationCenter.default.publisher(for: NSApplication.didBecomeActiveNotification)) { _ in
            notifications.refreshAuthorizationStatus()
        }
        // A pairing finished from the first step: carry straight on.
        .onReceive(NotificationCenter.default.publisher(for: .gossipDevicePaired)) { _ in
            if step == .otherDevice { step = .permissions }
        }
    }

    @ViewBuilder
    private var otherDeviceStep: some View {
        Text("Connect your phone or tablet")
            .font(.headline)
        Text(
            "Connect both devices to the same network. Scan a QR code or enter a pairing code to get started."
        )
        .foregroundStyle(.secondary)

        HStack {
            Spacer()
            Button("Pair Later") { step = .permissions }
            Button("Pair Device…", action: onPairNewDevice)
                .keyboardShortcut(.defaultAction)
        }
    }

    @ViewBuilder
    private var permissionsStep: some View {
        Text("Permissions & Sync")
            .font(.headline)
        Text(
            "Choose which features to use. You can change access later in Permissions."
        )
        .foregroundStyle(.secondary)

        permissionRow(
            title: "Bluetooth",
            status: bluetoothStatusText,
            isGood: CBManager.authorization == .allowedAlways,
            detail: "Detect nearby devices for Instant Hotspot and Lock on Leave."
        )

        permissionRow(
            title: "Notifications",
            status: droppy.hasClients ? "Handled by Droppy" : notificationStatusText,
            isGood: droppy.hasClients || notificationStatus == .authorized,
            detail: "Lets Mando show status alerts.",
            action: !droppy.hasClients && notificationStatus == .denied ? onOpenNotificationSettings : nil,
            actionLabel: "Open Notification Settings…"
        )

        permissionRow(
            title: "Do Not Disturb sync (optional)",
            status: nil,
            isGood: false,
            detail: "Use Shortcuts to keep Focus in sync with your phone.",
            action: onOpenDNDSetup,
            actionLabel: "Set Up DND Sync…"
        )

        HStack {
            Spacer()
            Button("Continue") { step = .done }
                .keyboardShortcut(.defaultAction)
        }
    }

    @ViewBuilder
    private var doneStep: some View {
        Text("You're all set")
            .font(.headline)
        Text(
            "Choose a device in the sidebar to get started. Closing the window keeps Mando running in the menu bar."
        )
        .foregroundStyle(.secondary)
        HStack {
            Spacer()
            Button("Finish", action: onFinish)
                .keyboardShortcut(.defaultAction)
        }
    }

    @ViewBuilder
    private func permissionRow(
        title: String,
        status: String?,
        isGood: Bool,
        detail: String,
        action: (() -> Void)? = nil,
        actionLabel: String? = nil
    ) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Text(title).bold()
                if let status {
                    Text(status)
                        .foregroundStyle(isGood ? .green : .secondary)
                        .font(.caption)
                }
            }
            Text(detail)
                .font(.caption)
                .foregroundStyle(.secondary)
            if let action, let actionLabel {
                Button(actionLabel, action: action)
            }
        }
        .padding(.vertical, 4)
    }

    private var bluetoothStatusText: String {
        switch CBManager.authorization {
        case .allowedAlways: return "Allowed"
        case .denied: return "Denied"
        case .restricted: return "Restricted"
        case .notDetermined: return "Not requested yet"
        @unknown default: return "Unknown"
        }
    }

    private var notificationStatusText: String {
        switch notificationStatus {
        case .authorized, .provisional: return "Allowed"
        case .denied: return "Denied"
        case .notDetermined: return "Not requested yet"
        case .ephemeral: return "Allowed (ephemeral)"
        @unknown default: return "Unknown"
        }
    }
}
