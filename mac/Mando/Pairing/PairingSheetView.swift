// Modified for Mando from vmd1/gossip.
import SwiftUI

struct PairingSheetView: View {
    @ObservedObject var pairingViewModel: PairingViewModel
    let onDismiss: () -> Void
    @State private var enteredCode = ""
    @State private var typedPairingCode = ""
    @FocusState private var focusCode: Bool

    var body: some View {
        VStack(spacing: 16) {
            switch pairingViewModel.state {
            case .idle:
                ProgressView("Preparing…")
            case .showingQR, .waitingForPhone:
                Text("Pair a Device").font(.title.bold())
                Text("Scan this code with Mando on your phone or tablet on the same network.")
                    .foregroundStyle(.secondary)
                if let image = pairingViewModel.qrImage {
                    Image(nsImage: image).interpolation(.none).resizable().frame(width: 240, height: 240)
                        .padding(16).background(.white, in: RoundedRectangle(cornerRadius: 16))
                        .accessibilityLabel("Pairing QR code")
                }
                HStack {
                    ProgressView().controlSize(.small)
                    Text("Waiting for a device…").foregroundStyle(.secondary)
                }
                Divider()
                HStack {
                    Button("Show a Code") { pairingViewModel.showCode() }
                    Button("Enter a Code…") { pairingViewModel.beginEnteringCode() }
                }
            case .showingCode(let code, let attemptsLeft):
                Text("Enter this code on your paired device").font(.headline)
                Text(code).font(.system(size: 40, weight: .semibold, design: .monospaced)).textSelection(.enabled)
                Text("On the device you already trust, choose to add a device by code. Only enter it on a device you own.")
                if let attemptsLeft {
                    Text("Incorrect code. \(attemptsLeft) tries left.").foregroundStyle(.orange)
                }
            case .enteringCode:
                Text("Enter the code from the new device").font(.headline)
                codeField("ABCD-EFGH", text: $typedPairingCode)
                Button("Pair") {
                    pairingViewModel.submitCode(typedPairingCode)
                    typedPairingCode = ""
                }
                .keyboardShortcut(.defaultAction)
                .disabled(typedPairingCode.filter { $0.isLetter || $0.isNumber }.count != 8)
            case .searching:
                ProgressView("Looking for the new device…")
            case .confirmingTrust(let deviceName, let code):
                Text("Trust \(deviceName)?").font(.title2.bold())
                Text("Enter the 6-digit code shown on that device. Only continue if you’re looking at it right now.")
                codeField("123 456", text: $enteredCode)
                HStack {
                    Button("Reject") { enteredCode = ""; pairingViewModel.rejectTrust() }
                    Button("Confirm") { enteredCode = ""; pairingViewModel.confirmTrust() }
                        .keyboardShortcut(.defaultAction)
                        .disabled(!PairingCode.entryMatches(enteredCode, expected: code))
                }
            case .paired(let name):
                Image(systemName: "checkmark.circle.fill").font(.largeTitle).foregroundStyle(.green)
                Text("Paired with \(name)").font(.title2.bold())
                Button("Done", action: onDismiss).keyboardShortcut(.defaultAction)
                    .task {
                        try? await Task.sleep(for: .seconds(1.2))
                        if !Task.isCancelled { onDismiss() }
                    }
            case .failed(let reason):
                Text("Pairing failed").font(.title2.bold())
                Text(reason).foregroundStyle(.secondary)
                Button("Try Again") {
                    pairingViewModel.reset()
                    pairingViewModel.startPairing()
                }
            }
            if case .paired = pairingViewModel.state {} else {
                Button("Cancel", action: onDismiss).keyboardShortcut(.cancelAction)
            }
        }
        .multilineTextAlignment(.center)
        .padding(24)
        .frame(width: 410)
        .onAppear { if pairingViewModel.state == .idle { pairingViewModel.startPairing() } }
        .onDisappear { pairingViewModel.reset() }
    }

    private func codeField(_ prompt: String, text: Binding<String>) -> some View {
        TextField(prompt, text: text)
            .font(.system(.title2, design: .monospaced))
            .textFieldStyle(.roundedBorder)
            .frame(width: 200)
            .focused($focusCode)
            .onAppear { focusCode = true }
    }
}
