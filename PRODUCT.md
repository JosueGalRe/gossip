# Product

<!-- impeccable:product-schema 1 -->

## Platform

android

## Users

People using an Android phone or tablet alongside a Mac or another paired device.
On a phone, the primary job is to control the selected computer without leaving the remote.

## Product Purpose

Mando connects personal devices for input, file transfer, mirroring and sync. Pair once,
see which device is reachable, and act on it directly.

## Positioning

The phone is both a remote and a participant in an encrypted device mesh. A user can
choose what the phone shares independently of which computer they are controlling.

## Operating Context

Pairing involves two screens on the same network. Daily use includes switching targets,
using the Android share sheet and resuming after a connection or permission changes.

## Capabilities and Constraints

QR pairing and camera-free codes use different verification flows. Mando connects directly
over LAN or Tailscale. Relay is self-hosted only: no upstream directory or default server.
Mirroring and Universal Control require a direct link.
Android grants access per capability. Gossip is the protocol, Mando the app.

## Brand Commitments

Follow the native Android identity and cursor mark in [the design system](docs/design-system.md).

## Evidence on Hand

The Android client in `android/app/src/main` and its device checks in `android/scripts`
are the reference for supported actions and real connection states.

## Product Principles

- Make the destination clear before sending data or input.
- Keep local settings accessible even when the remote is offline.
- Explain what a permission enables and offer a way forward without it.
- Distinguish a saved preference from a working connection.

## Accessibility & Inclusion

Respect system text size and motion settings. Label controls and communicate status in words.
