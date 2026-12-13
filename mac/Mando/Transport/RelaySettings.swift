// Modified for Mando from vmd1/gossip.
import Foundation
import Combine
import GossipCoreKit

/// The relay choice is shared across paired devices. Only a configured server can be enabled.
final class RelaySettings: ObservableObject {
    static let shared = RelaySettings()

    private let defaults: UserDefaults
    private static let enabledKey = "relay.enabled"
    private static let customURLKey = "relay.customURL"
    private static let changedAtKey = "relay.changedAt"

    @Published private(set) var enabled: Bool
    @Published private(set) var customURL: String
    /// When the user last edited these settings (ms since the epoch; 0 = never). The newest edit wins across the mesh
    /// (`desktop/core/src/features/relay_config.rs`); adopting a peer's choice keeps the peer's timestamp.
    private(set) var changedAt: Int64
    /// Called after a local edit or an adoption, so the transport can publish the `relay.config` slot.
    var onChange: ((GossipCoreKit.RelayConfig) -> Void)?
    var now: () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        let saved = defaults.string(forKey: Self.customURLKey) ?? ""
        let origin = try? RelayEndpointPolicy.normalizeOrigin(saved).get()
        customURL = origin ?? ""
        let wasEnabled = defaults.bool(forKey: Self.enabledKey)
        enabled = origin != nil && wasEnabled
        // Don't publish a legacy opt-in or a malformed address as a request to clear another device's server.
        let unusable = origin == nil && (wasEnabled || !saved.isEmpty)
        changedAt = unusable ? 0 : Int64(defaults.integer(forKey: Self.changedAtKey))
    }

    /// What the mesh shares: the on/off choice and the custom address (nil when unset).
    var config: GossipCoreKit.RelayConfig {
        GossipCoreKit.RelayConfig(enabled: enabled, customUrl: customURL.isEmpty ? nil : customURL, changedAt: changedAt)
    }

    /// A user edit: stamps the change so it propagates, then publishes it.
    func setEnabled(_ value: Bool) {
        guard value != enabled, !value || !customURL.isEmpty else { return }
        defaults.set(value, forKey: Self.enabledKey)
        enabled = value
        stampAndPublish()
    }

    func setCustomURL(_ value: String) {
        let origin = (try? RelayEndpointPolicy.normalizeOrigin(value).get()) ?? ""
        guard origin != customURL, !origin.isEmpty || value.isEmpty else { return }
        if origin.isEmpty { enabled = false }
        defaults.set(enabled, forKey: Self.enabledKey)
        defaults.set(origin, forKey: Self.customURLKey)
        customURL = origin
        stampAndPublish()
    }

    private func stampAndPublish() {
        changedAt = relayConfigNextChangedAt(nowMs: now(), current: changedAt)
        defaults.set(Int(changedAt), forKey: Self.changedAtKey)
        onChange?(config)
    }

    /// Adopts a newer choice from a paired device. Keeps the peer's timestamp (so re-applying it, or hearing it echoed
    /// back, changes nothing) and never bumps `changedAt` itself. Returns whether anything changed.
    @discardableResult
    func adopt(_ incoming: GossipCoreKit.RelayConfig) -> Bool {
        // Older clients can enable a directory-selected relay without specifying a server.
        var incoming = incoming
        if let url = incoming.customUrl {
            guard case .success(let origin) = RelayEndpointPolicy.normalizeOrigin(url) else { return false }
            incoming.customUrl = origin
        } else if incoming.enabled { return false }
        guard relayConfigSupersedes(candidate: incoming, current: config) else { return false }
        let url = incoming.customUrl ?? ""
        defaults.set(incoming.enabled, forKey: Self.enabledKey)
        defaults.set(url, forKey: Self.customURLKey)
        defaults.set(Int(incoming.changedAt), forKey: Self.changedAtKey)
        enabled = incoming.enabled
        customURL = url
        changedAt = incoming.changedAt
        onChange?(config)
        return true
    }
}

/// Persists the mesh topic secret and epoch the engine reports (`TopicChanged`). The secret decides who can find this
/// mesh on the relay, so it lives in the Keychain like the identity keys (a throwaway file under XCTest).
final class RelayTopicStore {
    static let shared = RelayTopicStore()

    private struct Stored: Codable {
        var secret: Data
        var epoch: UInt64
    }

    private let blob: SecretBlobStore

    init(blob: SecretBlobStore) { self.blob = blob }

    convenience init() {
        self.init(blob: ProductionBlobStore.make(account: "relay-topic"))
    }

    func load() -> (secret: Data, epoch: UInt64)? {
        guard let data = blob.read(), let stored = try? JSONDecoder().decode(Stored.self, from: data),
              stored.secret.count == 32 else { return nil }
        return (stored.secret, stored.epoch)
    }

    @discardableResult
    func save(secret: Data, epoch: UInt64) -> Bool {
        guard let data = try? JSONEncoder().encode(Stored(secret: secret, epoch: epoch)) else { return false }
        return blob.write(data)
    }
}
