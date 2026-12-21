#!/usr/bin/env bash
# Puts the nodes in the APK. First the official freenet-core node (arm64 Linux, static musl build) in the APK as
# jniLibs/arm64-v8a/libfreenet.so: Android only runs files from the native library directory.
# Source: https://github.com/freenet/freenet-core (AGPL-3.0), the release named below.
set -euo pipefail
# Bumping the version: also set FREENET_SHA256 (from that release's SHA256SUMS.txt).
version="${FREENET_VERSION:-0.2.179}"
sha256="${FREENET_SHA256:-489acbf405159c4ee4aade101a5890c760dddcaeaeda7c87a7742c2c74f82294}"
base="https://github.com/freenet/freenet-core/releases/download/v${version}"
archive="freenet-aarch64-unknown-linux-musl.tar.gz"
dest="$(cd "$(dirname "$0")/.." && pwd)/app/src/main/jniLibs/arm64-v8a"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

curl -fsSL -o "$tmp/$archive" "$base/$archive"
echo "$sha256  $tmp/$archive" | sha256sum -c -
tar -xzf "$tmp/$archive" -C "$tmp" freenet
mkdir -p "$dest"
install -m 0755 "$tmp/freenet" "$dest/libfreenet.so"
echo "freenet $version -> $dest/libfreenet.so"

# The call node: libp2p-rtc's rtc-node as an Android library (MIT, https://github.com/free-network/libp2p-rtc).
# It is published only as the rolling `nightly` release, so it is checked against that release's SHA256SUMS
# (every build takes the nightly of the day) instead of a pinned hash.
rtc="https://github.com/free-network/libp2p-rtc/releases/download/nightly"
curl -fsSL -o "$tmp/RTC_SUMS" "$rtc/SHA256SUMS"
curl -fsSL -o "$tmp/rtc-node-android-aarch64.so.gz" "$rtc/rtc-node-android-aarch64.so.gz"
(cd "$tmp" && grep "  rtc-node-android-aarch64.so.gz\$" RTC_SUMS | sha256sum -c -)
gunzip -c "$tmp/rtc-node-android-aarch64.so.gz" > "$dest/librtc_node.so"
echo "rtc-node nightly $(grep -o '^[0-9a-f]\{12\}' <(grep aarch64.so.gz "$tmp/RTC_SUMS")) -> $dest/librtc_node.so"
