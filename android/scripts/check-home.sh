#!/usr/bin/env bash
# Run against an unlocked device with setup complete. ANDROID_SERIAL selects the device.
set -eu
adb shell am start -W -n io.github.josuegalre.mando/dev.vmd1.gossip.ui.MainActivity >/dev/null
# The service binds after the first frame. The screen must survive that recomposition.
sleep 1
tree=$(adb exec-out uiautomator dump /dev/tty)
[[ $tree == *'package="io.github.josuegalre.mando"'* ]] || { echo "Mando is not in front" >&2; exit 1; }
for label in Mando 'Clipboard history' Permissions 'Sync settings'; do
    if [[ $tree != *"text=\"$label\""* ]]; then
        echo "Missing $label on the Android home screen" >&2
        exit 1
    fi
done
