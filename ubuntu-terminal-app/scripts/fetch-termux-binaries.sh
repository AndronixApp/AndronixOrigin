#!/usr/bin/env bash
# Fetch the PRoot binary and its libtalloc dependency (Termux aarch64 builds)
# and pack them into the APK's jniLibs directory.
#
# Android 10+ blocks exec() of files inside the (writable) app data directory,
# but the native library directory stays executable — so proot and talloc are
# shipped as lib<name>.so entries and exec'd from nativeLibraryDir. This is
# the standard standalone-Linux-on-Android trick (no Termux install needed).
#
# Usage: scripts/fetch-termux-binaries.sh   (run from the repo root or CI)
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
OUT="$REPO_ROOT/ubuntu-terminal-app/app/src/main/jniLibs/arm64-v8a"
APT="https://packages.termux.dev/apt/termux-main"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

mkdir -p "$OUT"

echo "==> Reading the Termux package index (aarch64)…"
curl -fsSL "$APT/dists/stable/main/binary-aarch64/Packages" -o "$TMP/Packages"

pkg_file() {
    # The Filename: line of the named package's newest block.
    grep -A 30 "^Package: $1\$" "$TMP/Packages" | grep -m 1 "^Filename: " | cut -d' ' -f2
}

fetch_deb() {
    local pkg="$1" fname
    fname="$(pkg_file "$1")"
    if [ -z "$fname" ]; then
        echo "ERROR: package '$1' not found in the Termux index" >&2
        exit 1
    fi
    echo "==> $pkg: $APT/$fname"
    curl -fsSL "$APT/$fname" -o "$TMP/$pkg.deb"
    dpkg-deb -x "$TMP/$pkg.deb" "$TMP/$pkg"
    dpkg-deb -f "$TMP/$pkg.deb" Package Version Depends | sed 's/^/    /'
}

# --- proot (the user-space chroot that runs Ubuntu without root) ---
fetch_deb proot
PROOT_BIN="$(find "$TMP/proot" -type f -name proot | head -1)"
if [ -z "$PROOT_BIN" ]; then
    echo "ERROR: proot binary not found inside the deb" >&2
    exit 1
fi
file "$PROOT_BIN"
cp "$PROOT_BIN" "$OUT/libproot.so"

# --- libtalloc (proot's only non-bionic dependency) ---
fetch_deb libtalloc || fetch_deb talloc
TALLOC_LIB="$(find "$TMP/libtalloc" "$TMP/talloc" -type f -name 'libtalloc.so*' 2>/dev/null | head -1)"
if [ -z "$TALLOC_LIB" ]; then
    echo "ERROR: libtalloc not found inside the deb" >&2
    exit 1
fi
cp "$TALLOC_LIB" "$OUT/libtalloc.so"

# --- sanity checks ---
echo "==> Checks:"
file "$OUT/libproot.so" | grep -qi "aarch64" || { echo "ERROR: proot is not aarch64" >&2; exit 1; }
ls -la "$OUT"
NEEDED="$(readelf -d "$OUT/libproot.so" | grep NEEDED || true)"
echo "$NEEDED"
if echo "$NEEDED" | grep -q "libandroid-support"; then
    echo "WARNING: proot needs libandroid-support; add that deb too" >&2
fi

echo "==> Done: jniLibs ready (libproot.so, libtalloc.so)"
