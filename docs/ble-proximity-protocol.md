<!-- Modified for Mando from vmd1/gossip. -->
# BLE proximity protocol

Wire-level contract for `BLEProximityMonitor` (Mac: `mac/Mando/Features/Proximity/BLEProximityMonitor.swift`;
Android: `android/app/src/main/kotlin/io/github/josuegalre/mando/features/proximity/BLEProximityMonitor.kt`). This is
**not** an `Envelope`-shaped message — see `docs/adr/0002-device-group-addressing.md` — because it
happens entirely at the BLE advertisement/scan level, with no connection and no Noise session. It's
documented here rather than in `schema/message-types.md` for that reason, per this repo's `CLAUDE.md`
convention that any wire-level contract between the two codebases needs one documented source of truth.

## Roles

- **Android phones**: BLE peripheral (always advertise), plus an on-demand, caller-owned-lifecycle
  secondary central/scan role (`BLEProximityMonitor.startHotspotRequestScan`/`.stopHotspotRequestScan`
  on Android) used only when this phone itself wants to request Instant Hotspot from a nearby
  hotspot-providing phone (`docs/ble-hotspot-protocol.md`'s multi-device requirement) — never running
  continuously like the primary roles below, and not needed on Mac/tablet (see next bullet).
- **Mac, Android tablets**: BLE central only — scan continuously, never advertise. Already sufficient
  for these to *request* hotspot too: their existing continuous scan plus the capability byte above
  answers "which nearby trusted device offers hotspot" with no extra scan needed.

The primary advertise-vs-scan split above is deliberately not symmetric (matching the original ask:
"hotspot from available android-phones... nearby, detected by Mac and android-tablet"), but
`BLEProximityMonitor` is built generically over `DeviceType` on both platforms so a future device type
(e.g. a WearOS watch) can take on either role without a redesign — and, concretely, a phone already
does take on both roles today via the on-demand scan above, precisely because Instant Hotspot needed a
phone to be able to request from another phone, not just provide.

## Advertisement payload

A standard **legacy** BLE advertisement (no extended-advertising API needed) carrying a single
manufacturer-specific-data AD structure — there's no service-UUID AD structure, because a 128-bit
service UUID (18 bytes) plus this manufacturer data wouldn't fit in the legacy 31-byte payload budget
alongside the mandatory 3-byte flags AD structure the platform adds automatically:

- **Company ID**: `0xFFFF` (the Bluetooth SIG's reserved "for testing" ID — acceptable here since
  Connect is a personal project, not a shipped product requiring a registered company ID).
- **Bytes 0–1 of the manufacturer-specific data**: a fixed 2-byte magic, `0x43 0x6E` (ASCII "Cn"),
  distinguishing Connect's advertisements from other devices/apps that also happen to use the `0xFFFF`
  test company ID.
- **Bytes 2–9**: a **keyed, rotating tag**: the first 8 bytes of `HMAC-SHA256(beaconKey, "gossip-ble-v1" ‖ u64be(window))`,
  where `beaconKey` is a random 32-byte key each device generates once and `window = floor(unixSeconds / 60)`.
  (Earlier versions advertised a constant hash of the X25519 public key; anyone who knew that public key — it is
  in the roster gossip and the pairing QR — could replay it, and any passer-by could track the phone by it.)
  The key reaches trusted peers over the Noise-encrypted mesh (`ble.beacon_key`, `schema/message-types.md`), so
  only they can compute the tag. A scanner accepts the tags from 15 windows back through the next one
  (`MAX_TAG_AGE_WINDOWS`, plus one window of clock skew) of every trusted device whose key it holds, and rebuilds
  that table as the window moves. The advertiser swaps the tag into its running advertising set
  (`AdvertisingSet.setAdvertisingData`) as each window ends; restarting the advertisement instead left the phone
  silent for up to 17 s. A sleeping phone rotates late, because its timer stops with the CPU: overnight the tag
  fell more than one window behind and the Mac locked at second :15 of the minute, again and again. Fifteen windows
  is about as long as the Bluetooth stack keeps one advertising address (7m54s–13m52s on a Pixel), so a longer
  tag life links nothing an observer couldn't already link. Vectors: `schema/ble-beacon-vectors.json`.
  **Limits:** a recording of an advertisement can still be replayed for up to ~17 minutes (a relay attack); what
  is gone is forging one from public information, and tracking by a constant identifier. BLE presence should
  still be treated as a convenience signal, not authentication.
- **Byte 10 (optional): capability flags**, added for Instant Hotspot (`docs/ble-hotspot-protocol.md`).
  Bit 0 (`0x01`) = "this device currently offers itself as an Instant Hotspot source" — only ever set
  by an Android **phone** with the "Provide Instant Hotspot" toggle on (`OnboardingPreferences.
  provideHotspotEnabled`, off by default). Absent entirely on a peer running a build from before this
  byte existed, or on a phone with the toggle off — a scanning device must treat a too-short
  manufacturer-data payload (`data.size < 11` on Android; `manufacturerData.count < 13` on Mac, which
  includes the 2-byte company ID CoreBluetooth doesn't strip) as "no capability signal," not as a
  malformed advertisement; bytes 0–9 above remain the only required fields. Exists specifically so a
  requester can learn "does this nearby phone offer hotspot" from the scan alone — deliberately not
  gated behind opening a real GATT connection, which would defeat the point of a lightweight capability
  check. See `BLEProximityMonitor.hotspotAvailable(deviceId)` (Android) /
  `BLEProximityMonitor.isHotspotAvailable(deviceId:)` (Mac).
  Bit 1 (`0x02`) = "this device's Instant Hotspot is *currently on*" — distinct from bit 0
  ("willing to provide if asked"); updated live from `HotspotStateManager`'s own
  `WIFI_AP_STATE_CHANGED_ACTION` observer (`BLEProximityMonitor.setHotspotOn`, Android). Added after a
  real live-testing gap: `hotspot.state_update` (the richer mesh-broadcast signal, see
  `schema/message-types.md`) is the only thing that carries the SSID and works at any range, but it goes
  stale the instant the mesh connection between the two devices drops, with nothing to correct it until
  reconnected — a Mac showing a stale "on" belief then sent the wrong request when tapped. This bit has
  no such dependency, since BLE proximity never needed a Wi-Fi/mesh connection to begin with. UI merges
  the two sources, preferring this bit's value whenever the peer is currently BLE-nearby (fresher by
  construction) while keeping the mesh report's `ssid` — see `MainActivity.kt`'s/`PairedDevicesScreen.kt`'s
  `bleHotspotOnProvider`/`mergedHotspotState` (Mac: `MenuBarView.swift`). See
  `BLEProximityMonitor.isHotspotOn(deviceId)` (Android) / `BLEProximityMonitor.isHotspotOn(deviceId:)` (Mac).

Total AD structure: 1 (length) + 1 (type 0xFF) + 2 (company ID) + 2 (magic) + 8 (fingerprint) + 1
(capability flags) = 15 bytes, still comfortably under the legacy budget alongside the mandatory 3-byte
flags AD structure.

A scanning device recomputes this same 8-byte fingerprint for each row in its own `TrustedDevices` table
(hashing that row's already-stored `publicKeyBase64`/`publicKey`) and matches it against what it observes
over BLE — no new pairing step, no new field on `TrustedDevice`. Scanning filters on the manufacturer ID
+ magic prefix (Android: `ScanFilter.setManufacturerData` with a mask covering only those bytes; Mac:
scans without a service-UUID filter and checks the magic prefix itself once `CBAdvertisementDataManufacturerDataKey`
is read — CoreBluetooth's central role isn't subject to iOS's background-scanning service-UUID
requirement, so this is fine for a plain macOS app).

## Confirmed proximity, not a single reading

Per-`deviceId` state, reset whenever it stops being observed:

- **Enter range**: 2 consecutive advertisements at RSSI ≥ **−75 dBm**.
- **Leave range**: 6 seconds elapse with no advertisement *at or above* **−75 dBm** — a weak
  advertisement below the floor does **not** reset this timer, only one that clears the RSSI floor
  does. Confirmed live this distinction matters: an earlier version reset the timer on any reception
  at all regardless of strength, which meant a device sitting right at the boundary — still audible,
  just weak — could advertise forever without ever being declared "gone," since something was always
  arriving even as the signal degraded. Weak-but-present and fully-absent now count the same way.
- **Lock on leave (Mac)**: wait **30 seconds** from the last qualifying advertisement before
  locking. A stationary phone can miss the 6-second window repeatedly. The nearby indicator
  and hotspot still expire after 6 seconds; the phone's manual lock command is immediate.
  Measured over half an hour with a Pixel at −40 to −60 dBm on the desk, the Mac heard nothing at
  all for 10–12 s three times; 15 s still locked once (a silence of 16 s or more) with the phone
  right there. Weak readings were rare, so these are reception gaps, not a lower RSSI floor's job.
  Sleep is not absence: nothing is scanned between `NSWorkspace.willSleepNotification` and
  `didWakeNotification` (a dark wake posts no `didWake`), so nothing expires then, and the 30 seconds
  start over at the wake. Counting it locked the Mac the moment it woke, phone on the desk.

At the advertise interval the phone uses (`AdvertisingSetParameters.INTERVAL_MEDIUM`, what
`ADVERTISE_MODE_BALANCED` was: roughly one advertisement every ~250ms, scanned with `allowDuplicates: true`),
6 seconds of total silence is still on the order of 24 consecutive missed advertisements, not a hair-trigger.
In practice a Mac hears far fewer: measured with the phone at −50 dBm on the desk, nothing arrived in about
three of every four seconds, with silences of up to 6 s outside a tag rotation. It was `ADVERTISE_MODE_LOW_LATENCY` (~100ms, ~60
missed) until that proved to be a needless background radio cost; `ADVERTISE_MODE_LOW_POWER` (~1s, ~6
missed) is too few for this timeout. The TX power stays `ADVERTISE_TX_POWER_HIGH`: the −75 dBm floor is
calibrated against it, and a lower level shrinks the "in range" radius. Revisit if real
background/Doze-throttled advertise intervals (slower than foreground) turn out to make even this
trigger-happy in practice — this number assumes the foreground-like advertise rate holds.

These thresholds are a starting point, not a final tuning — see the "verify empirically" note in
`docs/architecture.md` and this feature's handoff. Expect to adjust the RSSI floor and timeout further
once tested against real walking-away-with-the-phone behavior over longer, non-benchtop sessions.

## What this primitive does *not* do

It only ever answers "is trusted device X currently within confirmed BLE range." It carries no message
traffic of its own. Features built on it decide what "in range" / "left range" *means*:

- Lock-on-leave on Mac uses the phone's `lock_on_leave.config` to decide whether to lock
  locally. In the macOS unified log, subsystem `io.github.josuegalre.mando`, category `lock`
  distinguishes a `bluetooth` departure from a `phone` command.
- Instant Hotspot's `hotspot.toggle_request`/`hotspot.status` exchange cannot make that assumption (the
  whole point is reaching a phone with no shared Wi-Fi) and travels over a separate BLE GATT channel —
  documented separately once that channel is built.
