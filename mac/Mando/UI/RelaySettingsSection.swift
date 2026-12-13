// Modified for Mando from vmd1/gossip.
import SwiftUI

/// What the Settings status line says about the relay, from the engine's `relay_status` string.
enum RelayStatusText {
    static func line(enabled: Bool, status: String, errorCode: String?) -> String {
        guard enabled else { return "Off" }
        switch status {
        case "joined": return "Connected to the relay"
        case "connecting": return "Connecting…"
        case "disconnected":
            if let errorCode, let hint = hint(for: errorCode) { return hint }
            return "Not connected — retrying"
        case "no_topic": return "Waiting for a paired device on the same network (the first connection sets the relay up)"
        default: return "Off"
        }
    }

    private static func hint(for code: String) -> String? {
        switch code {
        case "upgrade_required": return "The relay needs a newer version of Mando"
        case "denied", "join_failed": return "The relay refused this device — retrying"
        case "disabled": return "The relay is switched off by its operator"
        default: return nil
        }
    }
}

struct RelaySettingsSection: View {
    @ObservedObject var settings: RelaySettings
    @ObservedObject var transport: TransportManager
    @State private var draft: String?

    private var address: String {
        (draft ?? settings.customURL).trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var validationError: String? {
        if !address.isEmpty, case .failure(let failure) = RelayEndpointPolicy.normalizeOrigin(address) {
            return Self.message(for: failure)
        }
        return nil
    }

    var body: some View {
        Section {
            HStack {
                TextField("Server address", text: Binding(
                    get: { draft ?? settings.customURL },
                    set: { draft = $0 == settings.customURL ? nil : $0 }
                ), prompt: Text("wss://relay.example.com"))
                    .autocorrectionDisabled()
                    .onSubmit(commitCustomURL)
                if draft != nil {
                    Button(address.isEmpty ? "Clear" : "Save", action: commitCustomURL)
                        .disabled(validationError != nil)
                }
            }
            if let validationError { Text(validationError).font(.caption).foregroundStyle(.red) }
            Toggle("Use self-hosted relay", isOn: Binding(get: { settings.enabled }, set: settings.setEnabled))
                .disabled(!settings.enabled && (settings.customURL.isEmpty || draft != nil))
            LabeledContent("Status") {
                Text(RelayStatusText.line(enabled: settings.enabled, status: transport.relayStatus, errorCode: transport.relayErrorCode))
                    .foregroundStyle(.secondary)
            }
        } header: {
            Text("Relay")
        } footer: {
            Text("Local network and Tailscale connections are automatic. To use a relay, save your server address first. These settings sync across paired devices. The relay sees addresses, timing and data volume, but not encrypted content. Screen mirroring and Universal Control need a direct connection.")
                .font(.caption)
        }
        .onDisappear(perform: commitCustomURL)
    }

    private func commitCustomURL() {
        guard draft != nil, validationError == nil else { return }
        settings.setCustomURL(address)
        draft = nil
    }

    static func message(for failure: RelayEndpointPolicy.Failure) -> String {
        switch failure {
        case .malformed: return "That is not a valid address. Use the form wss://relay.example.com"
        case .insecureScheme: return "The address must start with wss:// (an encrypted connection)."
        case .credentialsNotAllowed: return "Do not put a user name or password in the address."
        case .unexpectedComponents: return "Use just the host, like wss://relay.example.com (no path or query)."
        }
    }
}
