<!-- Modified for Mando from vmd1/gossip. -->
# Troubleshooting

Find your symptom, try the fixes in order. If nothing helps, see [Getting logs](#getting-logs) and open an issue.

## Devices can't find or connect to each other

- **Check the basics**
  - both devices are on the **same Wi-Fi or LAN** (not a guest network, not mobile data)
  - Mando is running on the Mac (menu bar) and sync is active on Android
  - Wi-Fi is on, and a VPN is not routing local traffic elsewhere
- **Router blocks device-to-device traffic**
  - "client isolation", "AP isolation" and most guest networks stop devices talking to each other, and also block discovery
  - turn that setting off, or put both devices on the main network
- **macOS Local Network permission**
  - **System Settings → Privacy & Security → Local Network** → make sure Mando is switched on
- **Discovery works but the connection doesn't**
  - restart Mando on both devices
  - toggle Wi-Fi off and on on the Android device
- **Devices are on different networks**
  - if you use Tailscale, check that it was active on both devices while Mando was connected. Clear **Advanced → Fallback address** in the paired device's settings to use the shared address automatically.
  - for another VPN, enter the peer's IP address or hostname there. If you're using a [self-hosted relay](../relay/README.md) and the devices can't reach each other directly, check that both have the same server address and the relay is on. Changes sync only once the devices can communicate.
  - if you run both Android packages, only one can listen on port `7913`. Mando can advertise another port on the LAN, but a direct connection to the phone's fallback IP uses `7913`. Pause sync in the old app, then pause and resume Mando to reclaim the port.
- **The icon is blue, not green**
  - blue means "reachable through another device only"; the features that need a direct link (Universal Control, screen mirroring) will not work until it turns green
  - move both devices onto the same network and wait a minute

## Pairing fails

- check the QR code is fully visible and the camera has permission (Android: allow the camera when asked)
- make sure both devices are on the same network while pairing
- confirm on **both** screens — an unconfirmed pairing times out
- still failing: **Forget This Device…** on both sides, restart Mando on both, then pair again
- a device you removed on purpose will not reconnect on its own — pair it again

## The Android side stops syncing in the background

- Mando runs as a foreground service; some phones kill background apps aggressively
- set Mando to **Unrestricted** battery use (usually **Settings → Apps → Mando → Battery**) and turn off "put unused apps to sleep" for it
  - the wording and place differ by manufacturer — [dontkillmyapp.com](https://dontkillmyapp.com/) lists the steps for each brand
- keep the persistent Mando notification enabled; hiding it can let the system stop the service

## Notifications

- **Phone notifications don't show on the Mac**
  - Android: open **Permissions** in Mando and grant **Notification access** and **Show notifications**
  - check the app you expect is allowed under **Sync settings → Notifications → Forwarded apps**
  - Mac: check **Permissions → Notifications** in Mando. If Droppy is connected, it handles the banners.
  - enable **Notifications** in **Sync settings** on Android and **Sync** on the Mac
- **Replies don't send**
  - the original app has to be able to reply from a notification; if its notification has no reply field on the phone, Mando cannot add one
- **Notifications are dropped silently**
  - on Android, without the **Post notifications** permission the system discards mirrored notifications without any error

## Clipboard

- **Text syncs but not while Mando is in the background (Android)**
  - Android only lets the foreground app read the clipboard; the optional background reader needs [Shizuku](setup-shizuku.md) (text only)
- **Nothing syncs**
  - enable **Clipboard** in **Sync settings** on Android and **Sync** on the Mac
  - text and images (as PNG) sync

## Do Not Disturb sync

- **Android doesn't follow the Mac (or the other way round)**
  - grant **Do Not Disturb access** on Android (setup screen, or **Settings → Permissions**)
  - on the Mac, complete **Do Not Disturb Sync Setup…** — the Shortcuts must exist with exactly the names shown (`Connect Turn On DND`, `Connect Turn Off DND`), and the two automations must have **Ask Before Running** off
  - see [Getting started](getting-started.md#mac-do-not-disturb-sync)

## Lock on leave

- Bluetooth permission must be granted on both devices
- on the Android device that should be locked, grant **Device admin** (setup screen)
- the phone has to be paired and the feature switched on for that specific device

## Instant Hotspot

- **Android 16 and newer:** [Shizuku](setup-shizuku.md) must be running and Mando allowed in it
- **Android 10–15:** run `adb shell pm grant io.github.josuegalre.mando android.permission.WRITE_SECURE_SETTINGS` once (see [Setting up Shizuku](setup-shizuku.md#instant-hotspot-without-shizuku-android-1015))
- run **Test Hotspot Methods** (setup screen, or **Settings → Instant Hotspot** on the phone) to see which method works on your phone
- the Mac needs **Location Services** allowed for Mando so it can join the hotspot automatically

## Screen mirroring

- **Mirror does nothing or fails**
  - [Shizuku](setup-shizuku.md) must be **running** (it stops after a reboot) and Mando allowed in it
  - the device must be reachable from the Mac
  - check **Screen mirroring** is on in **Sync settings** on the device
- **No audio**
  - audio capture depends on the Android version and the app being mirrored; some apps block it

## Universal Control

- **Dragging to the edge does nothing**
  - the device card in **Arrange Devices…** must say **Ready**; if it says **Connecting…** or shows an error, fix that first
  - a banner at the top of **Arrange Devices…** means input capture is not running — see "Mando still asks for permission to control the Mac" below
  - the device must be placed so one of its edges touches your Mac's screen, and you must push on the matching edge of the Mac
  - the device must be directly connected (green icon), with Shizuku running
- **"Connecting…" then "device didn't respond"**
  - the device is running an older build without Universal Control — update it to the same release as the Mac
  - or Universal Control is switched off on the device (**Sync settings**)
  - or the device is not reachable directly
- **Mando still asks for permission to control the Mac**
  - macOS ties the permission to the app's code signature, so after you replace the app with a differently signed build the switch can look on while the new app is not covered
  - in **System Settings → Privacy & Security**, open **Device Control and Data Access** ([the name varies by macOS version](getting-started.md#mac-permissions)) and **Input Monitoring**. In each, remove Mando with **−**, reopen Mando, and add it again.
  - or reset it from Terminal, then reopen Mando and approve the prompts:

```bash
tccutil reset Accessibility io.github.josuegalre.mando
tccutil reset ListenEvent io.github.josuegalre.mando
```

- **A second pointer appears on the Mac**
  - update to a build that includes the gesture fix (three-finger swipes used to hand the cursor back to macOS)
  - press **Control + Option + Command + Esc** to jump back to the Mac if things get confused
- **The mouse stutters or jumps**
  - almost always Wi-Fi latency — see [Universal Control](universal-control.md#if-the-mouse-stutters) for the AirDrop/AWDL explanation and what to try
- **The cursor leaves the device early or late**
  - Android accelerates the cursor by an amount that depends on timing; Mando corrects for it near the edges, but a very slow network can lag behind
- **Typing into a password field doesn't work**
  - macOS hides secure input from all apps; this is expected
- **The device's screen is off**
  - the cursor entering should wake it; if it doesn't, check Shizuku is running

## Shizuku

- **Shizuku is not running** — it stops after every reboot; start it again ([Setting up Shizuku](setup-shizuku.md#3-start-shizuku))
- **Shizuku keeps stopping on its own** — see [If Shizuku keeps stopping](setup-shizuku.md#if-shizuku-keeps-stopping) for the USB-setting tips and an optional community fork with a watchdog
- **Mando is not listed in Shizuku** — open **Permissions → Shizuku** in Mando and choose **Allow**

## Mac app issues

- **No icon in the menu bar**
  - open Mando from Spotlight or Applications. A crowded menu bar can hide the quick menu (check the notch area or a menu-bar manager)
  - make sure it is running: `pgrep -x Mando`. If Gossip is already running, quit it before launching Mando. Both share the Mac's data and only one can run at a time.
  - if Mando asks for Keychain access, allow it to read the existing items. Denying access stops startup to protect your pairings.
- **Gatekeeper blocks the app**
  - **System Settings → Privacy & Security → Open Anyway**, or `xattr -dr com.apple.quarantine /Applications/Mando.app`
- **The app won't launch after an update**
  - quit any old copy from the menu bar or Activity Monitor, then open the new one
  - only one copy can run at a time

## Android app issues

- **"App not installed" when updating**
  - Android only accepts an update signed with the same key as the installed app; uninstall the old build first (you will need to pair again)
- **Install is blocked**
  - allow "install unknown apps" for the app you opened the APK with
- **The setup screen keeps appearing**
  - grant or skip each permission, then tap **Finish**; you can rerun it from **Settings → Devices & pairing**

## Getting logs

- **what the downloaded (release) apps log**
  - they log failures only: warnings and errors on Android, error-level messages on the Mac
  - they deliberately do not log routine activity, addresses, device names or network names
  - for full detail, run a debug build ([Building and signing](building-and-signing.md)); debug builds log everything
- **Mac**
  - open **Console.app**, select your Mac, and filter on `Mando`
  - or stream from Terminal:

```bash
log stream --predicate 'process == "Mando"' --info
```

- **Android** (with USB or wireless debugging on, from a computer):

```bash
adb logcat | grep -i gossip
```

- include
  - macOS and Android versions, device models, and the Mando release number (in Android's app info and in the Mac app's Get Info)
  - what you expected, what happened, and the lines around the first error
- open an [issue](https://github.com/vmd1/gossip/issues)

## Resetting

- **One device:** **Forget This Device…** in the device menu, then pair again
- **Mac pairings:** use **Forget This Device…** on each device. Deleting the app alone retains pairing data, which can live in the login Keychain or `~/Library/Application Support/Gossip/secrets/` depending on the signing identity.
- **Everything on Android:** **Settings → Apps → Mando → Storage → Clear data**, or uninstall and reinstall
