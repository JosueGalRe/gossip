import Combine
import Foundation
import GossipCoreKit

struct LastPhoneLocation: Codable {
    let latitudeE6: Int
    let longitudeE6: Int
    let accuracy: Int
    let timestamp: Int64

    func canReplace(_ previous: SavedPhoneLocation?, now: Date = Date()) -> Bool {
        guard (-90_000_000...90_000_000).contains(latitudeE6), (-180_000_000...180_000_000).contains(longitudeE6),
              (1...100_000).contains(accuracy), timestamp > 0,
              Double(timestamp) <= (now.timeIntervalSince1970 + 60) * 1000 else { return false }
        guard let previous else { return true }
        // Android can return the same fix with finer coordinates after a permission upgrade.
        if timestamp == previous.timestamp, let fix = previous.fix { return accuracy < fix.accuracy }
        return timestamp > previous.timestamp
    }
}

struct SavedPhoneLocation: Codable {
    // Forget removes the coordinates but a reconnect must not restore the same cached fix.
    let timestamp: Int64
    var fix: LastPhoneLocation?

    init(_ fix: LastPhoneLocation) {
        self.timestamp = fix.timestamp
        self.fix = fix
    }
}

/// Device state must be available even if the optional Droppy socket can't start.
final class PhoneControls: ObservableObject {
    struct Network: Decodable {
        let transport: String
        let level: Int?

        var signal: Int? { level.flatMap { (0...4).contains($0) ? $0 : nil } }
    }

    enum Command {
        case dnd(Bool), lockOnLeave(Bool), open(String), call(String)

        var message: (type: String, payload: JSONValue)? {
            switch self {
            case .dnd(let enabled): return ("dnd.set", .object(["enabled": .bool(enabled)]))
            case .lockOnLeave(let enabled): return ("lock_on_leave.set", .object(["enabled": .bool(enabled)]))
            case .open(let link):
                guard link.utf16.count <= 2048, !link.contains(where: { $0.isWhitespace }),
                      let url = URL(string: link), ["http", "https"].contains(url.scheme?.lowercased()),
                      url.host?.isEmpty == false else { return nil }
                return ("url.open", .object(["url": .string(link)]))
            case .call(let input):
                let number = input.filter { !" -().".contains($0) }
                guard number.range(of: #"\A\+?[0-9*#]{2,20}\z"#, options: .regularExpression) != nil else { return nil }
                return ("phone.dial", .object(["number": .string(number)]))
            }
        }
    }

    private let transport: TransportManager
    private let trusted: TrustedDevicesStore
    private var subscription: AnyCancellable?
    @Published private(set) var dnd: [String: Bool] = [:]
    @Published private(set) var network: [String: Network] = [:]
    private static let locationKey = "find.lastPhoneLocations"
    @Published private(set) var locations: [String: SavedPhoneLocation] = UserDefaults.standard.data(forKey: locationKey)
        .flatMap { try? JSONDecoder().decode([String: SavedPhoneLocation].self, from: $0) } ?? [:] {
        didSet { UserDefaults.standard.set(try? JSONEncoder().encode(locations), forKey: Self.locationKey) }
    }

    init(transport: TransportManager, trusted: TrustedDevicesStore = .shared) {
        self.transport = transport
        self.trusted = trusted
        transport.addOnStateChanged { [weak self] change in
            guard let self else { return }
            if change.slot == GossipCoreKit.dndSlot() {
                let value = change.valueJSON.flatMap { try? JSONSerialization.jsonObject(with: Data($0.utf8)) as? [String: Any] }
                dnd[change.deviceId] = value?["enabled"] as? Bool
            } else if change.slot == "network.state" {
                network[change.deviceId] = change.valueJSON.flatMap {
                    guard let state = try? JSONDecoder().decode(Network.self, from: Data($0.utf8)),
                          ["wifi", "cellular", "ethernet", "none"].contains(state.transport) else { return nil }
                    return state
                }
            }
        }
        guard !ProductionBlobStore.isRunningUnderTest else { return }
        transport.router.register(prefix: "device.location") { [weak self] envelope in
            guard envelope.type == "device.location", !envelope.broadcast,
                  envelope.recipientId == IdentityKeyStore.shared.deviceId,
                  let data = try? JSONEncoder().encode(envelope.payload),
                  let fix = try? JSONDecoder().decode(LastPhoneLocation.self, from: data) else { return }
            DispatchQueue.main.async {
                guard let self, FeatureSettings.shared.isEnabled(.findDevice),
                      self.trusted.device(for: envelope.senderId)?.deviceType == .androidPhone,
                      fix.canReplace(self.locations[envelope.senderId]) else { return }
                self.locations[envelope.senderId] = SavedPhoneLocation(fix)
            }
        }
        subscription = Publishers.CombineLatest(trusted.$devices, FeatureSettings.shared.$version)
            .receive(on: DispatchQueue.main)
            .sink { [weak self] devices, _ in
                guard let self else { return }
                let phones = Set(devices.filter { $0.deviceType == .androidPhone }.map(\.deviceId))
                for id in locations.keys where !phones.contains(id) || !FeatureSettings.shared.isEnabled(.findDevice) {
                    locations[id] = nil
                }
            }
    }

    func clearLocation(_ id: String) { locations[id]?.fix = nil }

    @discardableResult
    func send(_ command: Command, to id: String) -> Bool {
        guard trusted.isTrusted(deviceId: id), let message = command.message,
              FeatureSettings.shared.isMessageAllowed(type: message.type) else { return false }
        do {
            try transport.send(envelope: Envelope(type: message.type, senderId: IdentityKeyStore.shared.deviceId,
                                                  recipientId: id, payload: message.payload))
            return true
        } catch { return false }
    }
}
