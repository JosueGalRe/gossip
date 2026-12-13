# Getting started

Everything you need to go from nothing to a working Mac ↔ Android setup.

Download both apps from the [latest Mando release](https://github.com/JosueGalRe/mando/releases/latest). Upstream downloads install Gossip.

## Before you start

- **Mac:** macOS 14 or newer
- **Android:** Android 10 or newer
- **Network:** put both devices on the same Wi-Fi or LAN
  - Mando discovers devices over the local network (Bonjour/mDNS) and talks to them directly
  - guest networks and "client isolation" settings usually block this — see [Troubleshooting](troubleshooting.md)
- **Optional but recommended:** [set up Shizuku](setup-shizuku.md) on the Android device if you want screen mirroring or Universal Control

## 1. Install the Mac app

- Quit Gossip before installing. Unzip `Mando-Mac.zip`, move `Mando.app` to `/Applications` and open it there to register it for login.
- The Mac app is signed but not notarized. If macOS blocks the first launch, choose **System Settings → Privacy & Security → Open Anyway**.
- **Upgrading from the previous Mac app:** keep the same signing team. Mando reuses `~/Library/Application Support/Gossip`, the login Keychain items and the Droppy socket. It imports your settings once. Allow Keychain access if prompted and grant macOS permissions to **Mando**.
- Remove the previous `Gossip.app`, `Gossip Mirroring.app` and `Gossip Messages.app` from Applications and check **System Settings → General → Login Items** for an old Gossip entry. Don't run both Mac apps against the same data.
- Open **Mando** from Applications, Spotlight or the menu bar. Closing the window leaves sync running. Choose **Quit Mando** in the menu bar to stop it.
- Select a device in the sidebar to mirror it, open an Android app or browse its files in Finder (read-only). Drop files on a directly connected device to send them. **Files & Transfers** shows progress and recent transfers.
- **Messages** opens alongside the sidebar. Choose **Open in New Window** beside the conversation search field to keep a chat visible while using another tool. Mirrored screens and Android apps always have their own windows.
- **⌘0** brings the workspace forward, **⌥⌘1** through **⌥⌘7** open the tools in sidebar order, and **⌘,** opens General.
- Shortcuts can open `mando://mirror`, `mando://messages` or `mando://pair`. Existing `connect://` links still work.

### Mac permissions

- macOS asks for these as features need them; every one is optional
  - **Local Network** — to find and talk to your devices
  - **Bluetooth** — to detect when your phone is nearby (Lock on leave)
  - **Location** — only so Mando can join a phone's Instant Hotspot automatically (a macOS rule for any app that joins Wi-Fi networks)
  - **Notifications** — to show mirrored phone notifications and low-battery alerts
  - **Device Control and Data Access** — for using your phone as a trackpad and keyboard. On macOS 26 or earlier, look for **Accessibility**; on [macOS 27.3 and later](https://developer.apple.com/news/?id=oqng0zjk), use **System & App Protection Override**. [Universal Control](universal-control.md) also needs **Input Monitoring**.
- change any of them later in **System Settings → Privacy & Security**

## 2. Install the Android app

- download `Mando-arm64-v8a.apk` for a 64-bit ARM phone or tablet, or the universal `Mando.apk` if you're unsure. Both install the same app.
- install it
  - Android asks you to allow "install unknown apps" for the app you opened the file with (browser or file manager)
  - it is a side-loaded, self-signed build, not a Play Store app, so Android may warn about it
- open **Mando** to connect a device, choose permissions and check hotspot compatibility. If you used `dev.vmd1.gossip` (including earlier Mando builds), pair again. The new package has its own permissions, settings and clipboard history.

### Android permissions

- the setup screen lists these; each unlocks one feature and all are skippable (grant them later under **Settings → Permissions**)
  - **Post notifications** — shows Mando's sync notification, incoming file offers and notifications from other devices
  - **Notification mirroring** (Notification access) — mirrors this device's notifications to paired devices
  - **Do Not Disturb sync** (Do Not Disturb access) — keeps Focus/DND in sync
  - **Bluetooth** — detects nearby trusted devices
  - **Device admin** — lets a paired phone lock this device when it leaves Bluetooth range
  - **Shizuku** — screen mirroring, Universal Control and more need it; see [Setting up Shizuku](setup-shizuku.md)
- for reliable syncing, let Mando run in the background: aggressive battery optimisation on some phones can stop it (see [Troubleshooting](troubleshooting.md))

## 3. Pair your devices

Connect both devices to the same network. On Android, all three pairing methods are available during setup, under **Pair a device** on the home screen, and in **Settings → Devices & pairing**.

- **Mac ↔ Android**
  - on the Mac: choose **Pair Device…** in the sidebar or open `mando://pair` to show a QR code
  - on Android: tap **Scan a QR code** and scan the Mac's screen
  - enter the 6 digits shown on Android into the Mac and confirm
- **Android ↔ Android**
  - on one device: tap **Show my QR code**
  - on the other: choose **Scan a QR code** and scan it
  - type the 6 digits from the scanner into the first device and tap **Trust and pair**
- **Can't scan a QR code?** (no camera, or no camera permission) pair with a code instead
  - on the new device: choose **Pair with a code** → **Show a code** (Mac: **Show a Code**)
  - on a device that is already paired: choose **Enter a code** (Mac: **Enter a Code…**) and type the 8 characters (case and the dash don't matter)
  - you always type the code into the device that is already paired; both devices must be on the same network
  - the code works for 5 minutes and stops after 5 wrong tries; only use it for a device you own
- pairing is encrypted and happens once per pair
- devices you already trust share their lists, so after you pair a third device with one of them, the others learn about it automatically
- on Android, tap the device in **Settings → Devices & pairing** to edit its settings or **Forget device**

You can reopen setup later: on Android under **Settings → Devices & pairing**, on the Mac under **General → Run Setup Again…**.

### Control your Mac from Mando

On the Mac, enable **Phone as trackpad & keyboard** in Mando and [allow Mando to control your Mac](#mac-permissions) under **System Settings → Privacy & Security**. On Android, tap the device name to change targets or **⋮** to edit that pairing. Tap **Trackpad** to move the pointer, or the keyboard key to start typing. Tap once to click, tap with two fingers to right-click, slide two fingers to scroll, or double-tap and hold to drag.

**Send files** offers the selected documents to that device over a direct connection. **Ring** changes to **Stop** while the device rings. **Pause sync** stops synchronization for all pairings. **Sync settings** controls what this phone shares, and **Permissions** shows which Android grants are missing.

Turn on **Settings → Mac controls** on Android to add previous, play/pause and next to the sync notification. Expand it for volume controls and **Pause sync**. Play/pause controls the Mac’s audio; **Pause sync** stops Mando.

## 4. Check the connection

- select a device on the Mac to see how it is reachable
  - **green** — a live direct connection
  - **teal** — connected via relay (including read-only browsing in Finder)
  - **blue** — reachable only through another device (messages still arrive, but features that need a direct link, like Universal Control, do not work)
  - **grey** — not reachable
- On the Mac, use **General**, **Sync** and **Security & Privacy** to turn features on or off. On Android, use **Sync settings**. A feature that is off stops sending and receiving on that device.

## 5. Optional setup

### Mac Do Not Disturb sync

- macOS does not let apps read or change Focus directly, so Mando uses the Shortcuts app
- open **Sync → Set Up Do Not Disturb Sync…** in Mando and follow it once
  - **Reporting** (tell your phone when the Mac's Focus changes): two Shortcuts *automations* — "When Focus is turned on" and "When Focus is turned off" — each with an **Open URL** action: `mando://dnd?state=on` and `mando://dnd?state=off`; turn off **Ask Before Running** for both
  - **Control** (let your phone change the Mac's Focus): two Shortcuts named exactly `Connect Turn On DND` and `Connect Turn Off DND`, each with a **Set Focus** action (On / Off)

### Instant Hotspot

- Android 10–15: grant the secure-settings permission once from a computer (see [Setting up Shizuku](setup-shizuku.md#instant-hotspot-without-shizuku-android-1015))
- Android 16 and newer: needs Shizuku running
- on the phone, **Settings → Instant Hotspot** (or the **Test Hotspot Methods** button in setup) checks which method works on your phone

### Screen mirroring and Universal Control

- both need Shizuku running on the Android device — see [Setting up Shizuku](setup-shizuku.md)
- Universal Control also needs two Mac permissions — see [Universal Control](universal-control.md)

## Updating and uninstalling

- **update:** install the new release over the old one
  - the Mac app and the Android app both keep their data and pairings
  - Android updates Mando in place only with the same package (`io.github.josuegalre.mando`) and signing key
- **uninstall Mac:** quit Mando from the menu bar and delete `Mando.app`. This keeps its settings, Keychain items and data under `~/Library/Application Support/Gossip`.
- **uninstall Android:** remove the app as usual; also remove Mando from Shizuku's authorised apps if you want
