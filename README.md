<!-- Modified for Mando from vmd1/gossip. -->
> [!NOTE]
> **Mando** is the Mac and Android client in this fork of [vmd1/gossip](https://github.com/vmd1/gossip). [Get Mando](#getting-the-fork) for the Droppy integration and [other additions](#what-this-fork-adds).

<div align="center">

<img src="mac/Mando/Resources/Assets.xcassets/AppIcon.appiconset/icon_128x128@2x.png" alt="Mando" width="96" height="96">

# Mando

**Your Mac and your Android devices, working as one.**

Notifications, clipboard, Do Not Disturb, media, screen mirroring and Universal Control between a Mac and Android phones and tablets.
Connect directly over your local network or Tailscale, or use your own relay. No Mando account.

[![License: Apache 2.0](https://img.shields.io/badge/license-Apache%202.0-blue)](LICENSE)

[**Download Mando**](https://github.com/JosueGalRe/mando/releases/latest) · [Getting started](docs/getting-started.md) · [FAQ](docs/faq.md) · [Roadmap](ROADMAP.md)

<a href="site/video/gossip.mp4"><img src="site/video/gossip.gif" alt="Demo: a phone notification appears on the Mac and is answered inline, then the Mac's cursor moves onto the phone and turns on a setting" width="720"></a>
<br><sub>Watch with sound: <a href="site/video/gossip.mp4">gossip.mp4</a></sub>

</div>

---

## What this fork adds

- **Your phone in the notch.** A local bridge feeds the [Mando droplet](https://github.com/JosueGalRe/mando-droplet) for [Droppy](https://getdroppy.app): the phone's notifications (reply, dismiss, or use the app's own buttons), battery, media, SMS, clipboard arrivals, its apps as Mac windows, its Do Not Disturb and hotspot, and Ring. The bridge is a Unix socket that only accepts processes signed by Droppy's team. While Droppy is connected, the Mac doesn't show the same notification twice.
- **Richer notifications.** Sender photos, pictures, the app's own action buttons, suggested replies and live ongoing notifications such as progress, timers and calls, plus the phone's volume from the Mac.
- **Chat notifications.** Mando’s Notifications inbox and the droplet show recent messages included by Android and can open a Slack, Discord or Telegram chat when a supported destination is available. Replies check that the phone still has the same notification.
- **Last location.** On Android, choose a paired Mac and turn on **⋮ → Share last location**. Choose **Precise** or **Approximate**. If you already granted approximate access, tap **Use precise location** to request a fresh GPS reading. Only that Mac gets the latest fix. The ± value is the estimated accuracy, not the distance to your Mac. Pause or restart ends sharing. Open Maps or clear the saved location in Mando or the droplet’s battery menu.
- **Automatic Tailscale connections.** Paired devices exchange their tailnet addresses (`100.64.0.0/10`) while connected. For another VPN or a fixed host, set **Advanced → Fallback address** on that device. Clear it to use Tailscale automatically again.
- **One Mac workspace.** Open Mando from Spotlight or the menu bar. Choose a device, browse tools and change settings in one window. Mirrored screens and Android apps open separately; Messages can pop out too. `mando://mirror`, `mando://messages`, `mando://pair`, existing `connect://` links and Focus automations still work.
- **Mando for Android.** Tap the trackpad to control your Mac or the keyboard to type immediately. Send files and Ring target the selected device. Clipboard history, Permissions and Sync settings belong to the phone. The theme follows Material You by default; choose Mint or another accent in Settings.
- **File transfers on Android.** Offer files to a directly connected device from Mando or the Android share sheet. Accept or decline incoming files from the notification. Accepted files land in Downloads.
- **Pause and resume on Android** from the app, the status notification, a Quick Settings tile or a home screen widget. The status notification says what Mando is doing and has a quiet mode. Android group summary notifications aren't mirrored.
- **Hardening.**
  - Multi-device trust is off: a trusted device can't add devices this one never paired with, so pair each device directly.
  - Cleaning up stale scrcpy servers only kills Gossip's own sessions.
  - Phone apps opened as Mac windows show the phone's remote-access indicator, like mirroring does.
  - With a team ID (a free Apple Development certificate is enough), the Mac keeps its secrets in the login Keychain instead of files.

### Getting the fork

Download the [latest release](https://github.com/JosueGalRe/mando/releases/latest):

- **Mac:** [Mando-Mac.zip](https://github.com/JosueGalRe/mando/releases/latest/download/Mando-Mac.zip) for Apple Silicon and Intel.
- **Android:** [Mando-arm64-v8a.apk](https://github.com/JosueGalRe/mando/releases/latest/download/Mando-arm64-v8a.apk) for 64-bit ARM devices, or [Mando.apk](https://github.com/JosueGalRe/mando/releases/latest/download/Mando.apk) if you're unsure. Install just one.
- **Optional:** [Mando for Droppy](https://github.com/JosueGalRe/mando-droplet/releases/latest).

To build from source, see [Building and signing](docs/building-and-signing.md).

```bash
cd mac
scripts/use-apple-development-signing.sh   # after adding a free Apple Development certificate in Xcode
scripts/build-core.sh
xcodegen generate
xcodebuild -project Mando.xcodeproj -scheme Mando -configuration Release -destination 'platform=macOS' build
```

```bash
cd android
./gradlew assembleDebug                    # app/build/outputs/apk/debug/Mando-debug.apk
```

- On Mac, quit Gossip and move `Mando.app` into `/Applications` for launch at login. [Upgrading from Gossip](docs/getting-started.md#1-install-the-mac-app) keeps the Mac's data and imports preferences. macOS may ask for permissions again.
- On Android, Mando (`io.github.josuegalre.mando`) installs alongside Gossip and earlier builds of Mando (`dev.vmd1.gossip`). Pair and grant permissions again on the first launch. The old app keeps its data.
- Upgrading an existing `io.github.josuegalre.mando` install keeps its data. After the Kotlin package change, check notification access and device admin for Lock on Leave, and re-add any missing widgets or Quick Settings tiles.
- Run the fork on the Mac and on the phone. Mixing it with upstream builds isn't tested.
- For the notch, install [Droppy](https://getdroppy.app) and then [the droplet](https://github.com/JosueGalRe/mando-droplet#install).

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
| 💬 | **Messages** | Read and reply to SMS in the workspace or a separate window, with contact names and cached conversations. |
| 🪟 | **Android apps as Mac windows** | Open a phone app as its own Mac window on a virtual display, so the phone's screen stays free. *Needs Shizuku.* |
| ⌨️ | **Phone as trackpad and keyboard** | Use the phone as a trackpad and keyboard for the Mac. |
| 🕘 | **Clipboard history** | Searchable, pinnable history of what you copied, kept on each device only. |
| 🔁 | **Android to Android mirroring** | Mirror and control a phone or tablet from another Android device. |
| 🛡️ | **Multi-device trust** | Pair two devices once and every device they already trust learns about the new one. |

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

Unzip [Mando-Mac.zip](https://github.com/JosueGalRe/mando/releases/latest/download/Mando-Mac.zip), move `Mando.app` to `/Applications` and open it.

</td>
<td width="33%" valign="top">

**2. Android**

Install [the APK for your device](#getting-the-fork). Allow "install unknown apps" for the app you opened it with.

</td>
<td width="33%" valign="top">

**3. Pair**

In Mando on the Mac, choose **Pair Device…** in the sidebar to show a QR code. In Mando on Android, choose **Scan a QR code** during setup or in **Settings → Devices & pairing**. Enter the six digits from Android on your Mac to confirm.

No camera? Use **Pair with a code** and type the 8-character code.

</td>
</tr>
</table>

Then set up [**Shizuku**](docs/setup-shizuku.md) on the Android device (heavily recommended: mirroring, Universal Control, Instant Hotspot on Android 16+ and background clipboard reading need it) and grant permissions as prompted; each unlocks one feature and all are skippable. The full walkthrough is in [Getting started](docs/getting-started.md).

> [!IMPORTANT]
> Keep every device on the **same version**. Update the Mac app and all your Android devices together.
> Self-hosted-only relay support starts **after v2.6**. With relay enabled, v2.6 still checks the upstream directory even if you set a custom server.

## How it works

- **Local first.** Devices find each other on the local network and connect directly over TCP. No account, no cloud, nothing sent to the project's authors.
- **Away from home.** If a direct connection isn't available, you can [run your own relay](relay/README.md). Save its `wss://` address under **Connectivity** on Mac or **Settings → Relay** on Android, then enable it. Mando has no default relay. The relay sees metadata, not message contents. Screen mirroring and Universal Control require a direct connection.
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
| `mac/Mando` | Mac app (Swift) |
| `android/app/src/main/kotlin/io/github/josuegalre/mando` | Android app (Kotlin) |
| `desktop/core` | Shared Rust core: transport, trust, state sync, pairing, feature logic |
| `relay/` | Relay server (TypeScript) and Docker image; also serves the website |
| `schema/` | Message type registry, the contract between the apps |
| `site/` | The project website |

</details>

## Contributing

Issues and pull requests are welcome. Build and test instructions are in [Building and signing](docs/building-and-signing.md).

## License

[Apache 2.0](LICENSE)
