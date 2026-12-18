#!/usr/bin/env bash
# Puts the official freenet-core node (arm64 Linux, static musl build) in the APK as
# jniLibs/arm64-v8a/libfreenet.so: Android only runs files from the native library directory.
# Source: https://github.com/freenet/freenet-core (AGPL-3.0), the release named below.
set -euo pipefail
# Bumping the version: also set FREENET_SHA256 (from that release's SHA256SUMS.txt).
version="${FREENET_VERSION:-0.2.178}"
sha256="${FREENET_SHA256:-74e9121c77b05635c07693d1fa19a24f74a6ee46c32d62ac6be2956f2884838a}"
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
