# Design system

The Mac and Android apps are **Mando** (`io.github.josuegalre.mando`). The protocol is Gossip.
Android has its own trust store, settings and notification channels. macOS reuses the previous Mac identity
and opens Screen Mirroring and Messages as separate windows in one menu-bar app.

## Android: Mando

The selected computer is the remote control's target, not the scope of the phone's settings.
Keep its name, connection route and battery above the pad. Tapping the name changes targets;
the adjacent menu edits that device. The keyboard opens straight into typing. Send files binds
to the chosen peer before opening the picker. Ring becomes Stop while ringing.

- **Screen:** one scrolling column, safe system insets, 16–24 dp margins, limited width on
  tablets. The three local rows (history, permissions, sync settings) stay available when the
  remote is offline. A paused session replaces the pad with Resume; an empty one offers pairing.
- **Material:** System follows Material You on Android 12+; Mint is the fallback and a selectable
  accent. Graphite `#101918`, petroleum `#20312E`, raised `#28423C`, mint `#91E8C5`,
  porcelain `#EFF8F3`. On light surfaces use deep green `#12604A` for text and `#D6ECE2`
  for secondary actions. A warning uses amber `#FFD38A` (light: `#805006`) and words.
- **Type:** system Material 3 typography. Device name headline large, pad headline small,
  row title title medium, secondary text body small. Names can wrap or ellipsize.
- **Controls:** a 28 dp-radius dotted pad with an independent 18 dp-radius keyboard key;
  paired tonal actions, 24 dp-radius row groups, inset separators, 48 dp minimum targets.
  Distinguish the cursor with its two linked nodes in the launcher, monochrome layer and app.
  Keep disabled controls in place. Present actionable permissions first; never flag success as a warning.
- **Feedback:** native press feedback, short crossfades for state changes, no timed decorative
  animation. Respect system motion and font choices. Gestures stay on the active trackpad only.

## Color

- **Mac**: SwiftUI's default `.tint`/`accentColor`
  already follows the user's own System Settings → Appearance → Accent Color choice, which is
  more native-feeling than overriding it, and defaults to the same system blue for any user who
  hasn't changed it. Forcing a fixed brand color here would work *against* platform convention for
  users who picked a different accent, for no real benefit to a personal utility app.
- **Android**: `ConnectTheme` owns the app's color roles, including the user's saved accent.
- **Status/warning colors** (e.g. the screen-mirroring-active banner, permission-missing warnings)
  use Material3's semantic roles (`errorContainer`/`onErrorContainer` on Android,
  `.foregroundStyle(.red)` on Mac) rather than new custom colors — both already had this
  convention before this doc; it's just being named here so it doesn't drift.

## Spacing

Both platforms already converged independently on the same informal scale without a shared doc —
naming it here so it stays that way rather than drifting per-screen:

- **4pt/dp** — tight spacing within a single control (e.g. between an icon and its label)
- **8pt/dp** — between closely-related elements (a row's internal `HStack`/`Row` spacing)
- **12–16pt/dp** — between distinct rows/sections within one screen
- **24pt/dp** — outer screen padding

Compose screens should use `Arrangement.spacedBy(...)` with these values rather than manual
per-`Spacer` padding; SwiftUI screens should use `VStack(spacing:)`/`.padding()` the same way.

## Motion

Minimal and functional, not decorative — this app's UI is mostly a menu-bar dropdown and a couple
of settings screens, not a place that benefits from flourish:

- **State transitions that change meaning** (e.g. the multi-step onboarding flow advancing, a
  permission's granted/not-granted row appearing or disappearing) should use a short, simple
  cross-fade or slide — Compose's `AnimatedContent`/`AnimatedVisibility` with their default
  durations, SwiftUI's implicit `.animation(.default, value:)` — rather than an instant cut, so
  the UI reads as *responding* to what the user just did rather than just re-rendering.
- **Nothing should animate on a timer or loop** — only in direct response to a state change a user
  action (or a real underlying event, like a device connecting) caused.
- Do not add custom easing curves, spring physics tuning, or multi-stage choreographed animations
  — both platforms' default system animation curves are already tuned for this and match the rest
  of each OS's own UI.

## Iconography

SF Symbols on Mac and Material icons on Android, except for Mando's cursor mark.

Verify the home, trackpad and permissions in both light and dark mode.
