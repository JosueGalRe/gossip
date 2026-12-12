# Mando for Mac

## 1. Purpose

Control a paired device while working on the Mac. The main window owns navigation;
the menu bar accelerates common commands. Closing a window keeps sync running.
Only a mirrored screen or Android app needs a new window. Detaching Messages is explicit.

## 2. Layout

Use a resizable, unified window and the native [list–detail](https://github.com/changeroa/StyleGallery/blob/main/patterns/split-sidebar/list-detail.md)
pattern. The collapsible sidebar groups Devices, Tools and Settings. The selected
destination owns its scroll; Messages adds a resizable thread list beside the chat.
Keep the active destination clear when switching devices, especially for file drops,
SMS and remote control. Pairing, device info and setup instructions are attached sheets.

## 3. Materials and color

Use the system window background, grouped forms, label colors and accent in both
appearances. Let macOS provide the sidebar and toolbar materials (including Liquid
Glass where available). Reserve graphite and mint for the Mando artwork. Use system
green for direct, teal for relay, blue for mesh, secondary for offline, always with text.

## 4. Type and spacing

System text styles: bold large title for the device, headlines for groups, body
for actions and secondary callouts for status. SF Symbols, real Android app icons
and the cursor mark. Use the shared 4/8/12/16/24 pt scale and native list insets.

## 5. Controls

Device header: artwork, name, route, battery and labeled Mirror/Send commands.
Device actions are shared with contextual menus. Apps show open state, search and
availability. Grouped rows pair local preferences with their explanations. Keep
local settings available offline. Show the reason and next action for unavailable
tools. Distinguish a pending request from a confirmed state. Keep trust checks explicit.

## 6. Motion

Prefer native transitions, stable control positions, and short opacity changes
for state changes. Respect Reduce Motion. Do not animate decorative artwork.

## 7. Accessibility

Keyboard navigation, named icon buttons, menu shortcuts and file pickers as
alternatives to dragging. Use semantic labels and expose connection status in words.
Support long names, window resizing and Reduce Transparency through native controls.

## 8. Scope

Notifications and transfer activity are session data, not a new on-disk history.
Finder owns file browsing; the phone volume is read-only. Screen mirroring, app
windows and Universal Control need a direct link.
