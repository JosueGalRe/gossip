import SwiftUI
import AppKit

/// Clipboard history stays on this Mac even when sync is disabled.
struct ClipboardHistoryView: View {
    @ObservedObject var store: ClipboardHistoryStore
    var onCopy: (ClipboardHistoryEntry) -> Void
    @State private var query = ""
    @State private var confirmClear = false

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Toggle("Keep clipboard history on this Mac", isOn: Binding(get: { store.isEnabled }, set: { store.isEnabled = $0 }))
                .toggleStyle(.switch)
            Text("Stored only on this Mac, never sent to other devices or the relay. Passwords from password managers are skipped.")
                .font(.caption).foregroundStyle(.secondary)
            if store.isEnabled {
                TextField("Search clipboard", text: $query).textFieldStyle(.roundedBorder)
                let entries = store.filtered(query)
                List(entries) { entry in
                    HStack {
                        Button { onCopy(entry) } label: {
                            VStack(alignment: .leading, spacing: 2) {
                                if entry.isImage, let data = store.imageData(for: entry), let image = NSImage(data: data) {
                                    Image(nsImage: image).resizable().scaledToFit().frame(maxHeight: 90, alignment: .leading)
                                        .frame(maxWidth: .infinity, alignment: .leading)
                                        .accessibilityLabel(entry.text)
                                } else {
                                    Text(entry.text).lineLimit(3).frame(maxWidth: .infinity, alignment: .leading)
                                }
                                Text("\(entry.remote ? "From another device · " : "")\(entry.date.formatted(.relative(presentation: .named)))")
                                    .font(.caption2).foregroundStyle(.secondary)
                            }
                        }.buttonStyle(.plain)
                        Button { store.togglePin(entry.id) } label: { Image(systemName: entry.pinned ? "pin.fill" : "pin") }
                            .buttonStyle(.borderless).help(entry.pinned ? "Unpin" : "Pin")
                        Button { store.remove(entry.id) } label: { Image(systemName: "xmark") }
                            .buttonStyle(.borderless).help("Delete")
                    }
                }
                .overlay {
                    if entries.isEmpty {
                        ContentUnavailableView(query.isEmpty ? "No Clipboard History" : "No Results", systemImage: "list.clipboard")
                    }
                }
                HStack {
                    Text("\(store.entries.count) items").font(.caption).foregroundStyle(.secondary)
                    Spacer()
                    Button("Clear All…") { confirmClear = true }.disabled(store.entries.isEmpty)
                }
            } else {
                Spacer()
            }
        }
        .padding(24)
        .frame(minWidth: 380, minHeight: 360)
        .confirmationDialog("Delete all clipboard history, including pinned items?", isPresented: $confirmClear) {
            Button("Clear All", role: .destructive) { store.clear() }
        }
    }
}
