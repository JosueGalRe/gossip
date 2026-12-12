#!/usr/bin/env bash
# A connected Mac with Settings → Mac controls enabled. Reads only; never sends a key.
set -eu
keys=$(adb shell cmd notification list)
status=$(grep -F '|io.github.josuegalre.mando|1001|null|' <<<"$keys") || { echo 'Missing sync notification' >&2; exit 1; }
[[ $keys != *'|io.github.josuegalre.mando|4108|null|'* ]] || { echo 'Separate Mac controls notification' >&2; exit 1; }
record=$(adb shell "cmd notification get '$status'")
for action in 'Volume down' Previous 'Play or pause' Next 'Volume up'; do
    [[ $record == *"\"$action\""* ]] || { echo "Missing $action on sync notification" >&2; exit 1; }
done
