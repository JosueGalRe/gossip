#!/bin/sh
# Modified for Mando from vmd1/gossip.
# Builds the Swift side of the interop tests: a harness around the Mac app's real crypto/envelope sources.
# Output: desktop/target/interop/swift-harness. The Rust interop test skips itself when this is missing.
set -eu
here="$(cd "$(dirname "$0")/.." && pwd)"
repo="$(cd "$here/.." && pwd)"
out="$here/target/interop"
mkdir -p "$out"
swiftc -O -o "$out/swift-harness" \
  "$repo/mac/Mando/Transport/Envelope.swift" \
  "$repo/mac/Mando/Transport/EnvelopeSigning.swift" \
  "$here/interop/swift/main.swift"
echo "built $out/swift-harness"
