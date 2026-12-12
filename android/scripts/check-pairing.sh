#!/usr/bin/env bash
# Unlocked Android device, setup complete, sync running. Never submits the code.
set -eu
adb shell am start -W -n io.github.josuegalre.mando/.ui.MainActivity >/dev/null

node() {
    adb exec-out uiautomator dump /dev/tty | sed 's/></>\
</g' | grep 'package="io.github.josuegalre.mando"' | grep -F -B "${2:-0}" "$1" | head -1
}

tap() {
    local row
    row=$(node "$1")
    [[ $row =~ bounds=\"\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\] ]] || {
        echo "Missing $1" >&2; exit 1
    }
    adb shell input tap "$(( (BASH_REMATCH[1] + BASH_REMATCH[3]) / 2 ))" "$(( (BASH_REMATCH[2] + BASH_REMATCH[4]) / 2 ))"
}

tap 'content-desc="Settings"'
tap 'text="Devices &amp; pairing"'
tap 'text="Pair with a code"'
tap 'text="Enter a code"'
[[ $(node '8-character pairing code') ]] || { echo 'Code field missing' >&2; exit 1; }
adb shell input text abcd-efg0
# Compose puts the enabled state on the parent of the button label.
[[ $(node 'text="Pair device"' 1) == *'enabled="false"'* ]] || { echo 'Accepted 0 in a code' >&2; exit 1; }
adb shell input keyevent DEL
adb shell input text h
[[ $(node 'text="Pair device"' 1) == *'enabled="true"'* ]] || { echo 'Rejected abcd-efgh' >&2; exit 1; }
tap 'content-desc="Back"'
[[ $(node 'text="Show a code"') ]] || { echo 'Back skipped method selection' >&2; exit 1; }
tap 'content-desc="Back"'
tap 'content-desc="Back"'
tap 'content-desc="Back"'
