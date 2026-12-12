> [!NOTE]
> This is a fork of [vmd1/gossip](https://github.com/vmd1/gossip). It merges every upstream release and adds a [Droppy](https://getdroppy.app) integration, richer notifications and a few more changes, listed in [What this fork adds](#what-this-fork-adds). Everything after that section is upstream's README: its download links install upstream's Gossip, not this fork.

<div align="center">

<img src="site/icon.png" alt="Gossip" width="96" height="96">

# Gossip

**Your Mac and your Android devices, working as one.**

Notifications, clipboard, Do Not Disturb, media, screen mirroring and Universal Control between a Mac and Android phones and tablets.
Direct on your local network, optionally relayed (end-to-end encrypted) when you're away. No account.

[![Latest release](https://img.shields.io/github/v/release/vmd1/gossip?label=release)](https://github.com/vmd1/gossip/releases/latest)
[![License: Apache 2.0](https://img.shields.io/badge/license-Apache%202.0-blue)](LICENSE)
[![Mac](https://github.com/vmd1/gossip/actions/workflows/mac.yml/badge.svg)](https://github.com/vmd1/gossip/actions/workflows/mac.yml)
[![Android](https://github.com/vmd1/gossip/actions/workflows/android.yml/badge.svg)](https://github.com/vmd1/gossip/actions/workflows/android.yml)

[**Download**](https://github.com/vmd1/gossip/releases/latest) · [Website](https://gossip.vmd1.dev) · [Getting started](docs/getting-started.md) · [FAQ](docs/faq.md) · [Roadmap](ROADMAP.md)

<a href="site/video/gossip.mp4"><img src="site/video/gossip.gif" alt="Demo: a phone notification appears on the Mac and is answered inline, then the Mac's cursor moves onto the phone and turns on a setting" width="720"></a>
<br><sub>Watch with sound: <a href="site/video/gossip.mp4">gossip.mp4</a></sub>

</div>

---

## What this fork adds

- **Your phone in the notch.** A local bridge feeds the [Gossip droplet](https://github.com/JosueGalRe/gossip-droplet) for [Droppy](https://getdroppy.app): the phone's notifications (reply, dismiss, or use the app's own buttons), battery, media, SMS, clipboard arrivals, its apps as Mac windows, its Do Not Disturb and hotspot, and Ring. The bridge is a Unix socket that only accepts processes signed by Droppy's team. While Droppy is connected, the Mac doesn't show the same notification twice.
- **Richer notifications.** Sender photos, pictures, the app's own action buttons, suggested replies and live ongoing notifications such as progress, timers and calls, plus the phone's volume from the Mac.
- **Chat notifications.** The droplet can show recent messages included by Android and open a Slack, Discord or Telegram chat when a supported destination is available. Replies check that the phone still has the same notification.
- **Last location.** On Android, choose a paired Mac and turn on **⋮ → Share last location**. Grant approximate location and keep sync running. Only that Mac gets the latest fix. Pause or restart ends sharing. The droplet’s battery menu opens Maps or forgets the saved fix.
- **Tailscale, set up by itself.** Each device publishes its tailnet address, and when no fallback address was typed in, Gossip dials a paired device's. Only Tailscale's range (`100.64.0.0/10`) is used, so a peer can't point the Mac's dials anywhere else.
- **Mando for Android.** Tap the trackpad to control your Mac or the keyboard to type immediately. Send files and Ring target the selected device. Clipboard history, Permissions and Sync settings belong to the phone. The theme follows Material You by default; choose Mint or another accent in Settings.
- **File transfers on Android.** Offer files to a directly connected device from Mando or the Android share sheet. Accept or decline incoming files from the notification. Accepted files land in Downloads.
- **Pause and resume on Android** from the app, the status notification, a Quick Settings tile or a home screen widget. The status notification says what Gossip is doing and has a quiet mode.
- **Smaller changes.** `connect://pair` opens the Mac's pairing window, the login item registers from `/Applications`, and Android group summary notifications aren't mirrored.
- **Hardening.**
  - Multi-device trust is off: a trusted device can't add devices this one never paired with, so pair each device directly.
  - Cleaning up stale scrcpy servers only kills Gossip's own sessions.
  - Phone apps opened as Mac windows show the phone's remote-access indicator, like mirroring does.
  - With a team ID (a free Apple Development certificate is enough), the Mac keeps its secrets in the login Keychain instead of files.

### Getting the fork

There are no release builds of the fork yet, so build it from source. The prerequisites and details are in [Building and signing](docs/building-and-signing.md).

```bash
cd mac
scripts/use-apple-development-signing.sh   # after adding a free Apple Development certificate in Xcode
scripts/build-core.sh
xcodegen generate
xcodebuild -project Gossip.xcodeproj -scheme Gossip -configuration Release -destination 'platform=macOS' build
```

```bash
cd android
./gradlew assembleDebug                    # app/build/outputs/apk/debug/Mando-debug.apk
```

- Move `Gossip.app` to `/Applications`: the login item registers from there.
- On Mac the fork replaces upstream's Gossip. On Android, Mando (`io.github.josuegalre.mando`) installs alongside Gossip and earlier builds of Mando (`dev.vmd1.gossip`). Pair and grant permissions again on the first launch. The old app keeps its data.
- Run the fork on the Mac and on the phone. Mixing it with upstream builds isn't tested.
- For the notch, install [Droppy](https://getdroppy.app) and then [the droplet](https://github.com/JosueGalRe/gossip-droplet#install).

Droppy bridge v2 adds clipboard pinning and deletion, file retries, screen sharing indicators and send results.
Update both apps for notification replies: Android sends `notification.reply_result` only to the requesting device,
with the original `attemptId` and `ok` indicating whether the reply was handed to the source app. A missing result
is not a refusal; check the phone before resending.

## Features

| | Feature | What it does |
|---|---|---|
| 🖱️ | **Universal Control** | Push the Mac's cursor off a screen edge and keep going on your phone or tablet, with the Mac's mouse and keyboard. *Needs Shizuku.* |
| 📱 | **Screen mirroring** | Mirror and control an Android screen from the Mac, with audio. *Needs Shizuku.* |
| 🔔 | **Notification mirroring** | See phone notifications on the Mac, reply inline, dismiss in sync. |
| 📋 | **Clipboard sync** | Copy on one device, paste on another: text and images. |
| 🌙 | **Do Not Disturb / Focus sync** | Turn it on in one place and it follows everywhere. |
| ▶️ | **Media remote** | See what's playing and control playback on any device. |
| 📶 | **Instant Hotspot** | Turn on your phone's hotspot from the Mac and join it automatically. *Android 16+ needs Shizuku.* |
| 🔒 | **Lock on leave** | Lock a Mac or tablet when your phone walks out of Bluetooth range. |
| 📤 | **File transfer** | Send files up to 2 GiB between your devices (drag onto a device, or the share sheet on Android). The receiver accepts first, and a dropped connection resumes where it stopped. |
| 📍 | **Find my device** | Make a paired device ring at full volume. |
| 🔋 | **Battery sync** | See every device's battery, with low-battery alerts. |
| 💬 | **Messages** | A native Mac app for your phone's SMS conversations, with contact names, replies and a cache so it opens instantly. SMS only for now. |
| 🪟 | **Android apps as Mac windows** | Open a phone app as its own Mac window on a virtual display, so the phone's screen stays free. *Needs Shizuku.* |
| ⌨️ | **Phone as trackpad and keyboard** | Use the phone as a trackpad and keyboard for the Mac. |
| 🕘 | **Clipboard history** | Searchable, pinnable history of what you copied, kept on each device only. |
| 🔁 | **Android to Android mirroring** | Mirror and control a phone or tablet from another Android device. |
| 🛡️ | **Multi-device trust** | Pair two devices once and every device they already trust learns about the new one. |

<p align="center">
<img src="site/img/mac-menu.png" width="330" alt="The Gossip menu bar dropdown">
<img src="site/img/mac-pairing.png" width="200" alt="Pair New Device on the Mac (QR code blurred)">
<img src="site/img/mac-settings-features.png" width="230" alt="Mac Settings with per-feature switches">
</p>

<p align="center">
<img src="site/img/pairing-android.png" width="190" alt="Pairing with a QR code">
<img src="site/img/permissions-android.png" width="190" alt="Optional permissions">
<img src="site/img/features-android.png" width="190" alt="Per-feature switches">
<img src="site/img/relay-android.png" width="190" alt="Relay settings">
</p>

Every feature has its own per-device switch in Settings. How this compares with Apple Continuity, and what's coming next, is in the [roadmap](ROADMAP.md).

## Install

**Requirements:** macOS 14+ (Apple Silicon and Intel; Intel is untested) · Android 10+ · both devices on the same network to pair.

<table>
<tr>
<td width="33%" valign="top">

**1. Mac**

Download `Gossip-Mac.zip` from the [latest release](https://github.com/vmd1/gossip/releases/latest), unzip, and move `Gossip.app` to `/Applications`. Or with Homebrew: `brew install --cask vmd1/apps/gossip` (it also clears the quarantine flag, so there is no "Open Anyway" step).

The app isn't notarized: on first launch choose **System Settings → Privacy & Security → Open Anyway**.

</td>
<td width="33%" valign="top">

**2. Android**

Download `Gossip-Android-universal.apk` from the same release and install it. Allow "install unknown apps" for the app you opened it with.

</td>
<td width="33%" valign="top">

**3. Pair**

Mac menu bar icon → **Pair New Device…** shows a QR code. On Android choose **Scan a QR Code**, then confirm on both screens.

No camera? Use **Pair with a code** and type the 8-character code.

</td>
</tr>
</table>

Then set up [**Shizuku**](docs/setup-shizuku.md) on the Android device (heavily recommended: mirroring, Universal Control, Instant Hotspot on Android 16+ and background clipboard reading need it) and grant permissions as prompted; each unlocks one feature and all are skippable. The full walkthrough is in [Getting started](docs/getting-started.md).

> [!IMPORTANT]
> Keep every device on the **same version**. Update the Mac app and all your Android devices together.

## How it works

- **Local first.** Devices find each other on the local network and connect directly over TCP. No account, no cloud, nothing sent to the project's authors.
- **Away from home.** An optional relay (Settings → Relay, off by default) keeps paired devices connected. Everything is end-to-end encrypted between your devices; the relay only sees metadata. Run [your own](relay/README.md) if you prefer. Screen mirroring and Universal Control stay on the same network.
- **Trust and encryption.** Noise `IK` sessions with pinned keys. You pair by QR code or typed code, and only devices you paired (or that a trusted device vouches for) are accepted.

More in the [architecture overview](docs/architecture.md), the [relay threat model](docs/relay-threat-model.md) and the [FAQ](docs/faq.md).

## Documentation

| For users | For contributors |
|---|---|
| [Getting started](docs/getting-started.md): install, first run, permissions, pairing | [Architecture](docs/architecture.md): how the apps fit together |
| [Setting up Shizuku](docs/setup-shizuku.md): which features need it, how to start it | [Wire protocol](docs/wire-protocol.md): framing, handshake, relay |
| [Universal Control](docs/universal-control.md): setup, shortcuts, limits | [Message types](schema/message-types.md): the registry both apps follow |
| [FAQ](docs/faq.md) and [Troubleshooting](docs/troubleshooting.md) | [Building and signing](docs/building-and-signing.md): build, test, release |
| [Relay](relay/README.md): run your own | [ADRs](docs/adr) and the [roadmap](ROADMAP.md) |

<details>
<summary><b>Repository layout</b></summary>

| Path | What's there |
|---|---|
| `mac/Gossip` | Mac app (Swift) |
| `android/app/src/main/kotlin/dev/vmd1/gossip` | Android app (Kotlin) |
| `desktop/core` | Shared Rust core: transport, trust, state sync, pairing, feature logic |
| `relay/` | Relay server (TypeScript) and Docker image; also serves the website |
| `schema/` | Message type registry, the contract between the apps |
| `site/` | The project website |

</details>

## Contributing

Issues and pull requests are welcome. Build and test instructions are in [Building and signing](docs/building-and-signing.md).

## License

[Apache 2.0](LICENSE)
