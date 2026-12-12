# Mando for Android

## 1. Identity
The phone is a remote. The selected computer, its reachability and the two ways
to control it come first. Local settings work independently of that connection.
Use the cursor with linked nodes on the dotted pad and in setup.

## 2. Color
Use `ConnectTheme` and Material 3 Expressive. System uses dynamic color from
Android 12; Mint is the fallback. Keep the saved accent, graphite and porcelain
surfaces. Pair each fill with its `on` role. Use primary for the active key,
secondary containers for peer actions, and neutral surfaces for unavailable input.

## 3. Type
Use system type, emphasized display for the target, headline for the pad and
setup, title for list labels, body for detail. Reserve monospace for codes.
Ellipsize long names, wrap descriptions, and let controls grow with font scale.

## 4. Layout
Use 4/8/12/16/20/24 dp spacing and safe drawing/IME insets. Center the remote and
setup at up to 600 dp wide. At 840 dp the remote and local actions sit side by
side in up to 1040 dp. Settings keep Back above one scrolling body; searches
own a lazy list. In the remote, only the active pad handles pointer gestures.

## 5. Components
- One large, dotted trackpad with a separate keyboard key. Keep both visible
  offline. Paused and unpaired states offer Resume and Pair respectively.
- Connected buttons share a narrow seam; keep their hit areas fixed on press.
  Ring becomes Stop in place. Keep keyboard shortcuts in reach above the IME.
- Group related settings with rounded outer corners and Material segmented
  spacing. A switch toggles the whole row unless the label opens configuration.
  A selected accent shows a check. Show actionable permissions first.
- Setup and settings share pairing methods. Keep QR contrast independent of
  theme, distinguish verification from pairing, and show progress while waiting.

## 6. Motion
Use the Expressive motion scheme for presses, state changes and page fades.
Respond on touch, not on animation completion. Respect system animation scale.
Never animate the position of a target under a finger or loop motion at rest.

## 7. Depth
Use tonal surfaces, shape and spacing instead of outlined cards. Keep distinct
silhouettes for the cursor, the pad and the keyboard. Reserve elevation for
overlays such as the device menu, dialogs and bottom sheets.

## 8. Accessibility and constraints
Keep targets at least 48 dp, label icon-only actions, and pair status colors
with text. Check light/dark, small windows, enlarged text and tablet widths.
The widget and notification use Android RemoteViews, outside the Compose theme.
