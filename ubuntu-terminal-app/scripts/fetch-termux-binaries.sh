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
UA="Mozilla/5.0 (X11; Linux x86_64) AndronixUbuntuAPK/1.0"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

mkdir -p "$OUT"

die() { echo "ERROR: $*" >&2; exit 1; }

echo "==> Reading the Termux package index (aarch64)…"
if ! curl -fsSL -A "$UA" "$APT/dists/stable/main/binary-aarch64/Packages" -o "$TMP/Packages"; then
    echo "plain Packages failed, trying Packages.gz…"
    curl -fsSL -A "$UA" "$APT/dists/stable/main/binary-aarch64/Packages.gz" -o "$TMP/Packages.gz"
    gunzip -c "$TMP/Packages.gz" > "$TMP/Packages"
fi
[ -s "$TMP/Packages" ] || die "package index is empty"
echo "    index size: $(wc -c < "$TMP/Packages") bytes"

pkg_file() {
    # The Filename: line of the named package's newest block.
    grep -A 40 "^Package: $1\$" "$TMP/Packages" | grep -m 1 "^Filename: " | cut -d' ' -f2 || true
}

fetch_deb() {
    local pkg="$1" fname
    fname="$(pkg_file "$1")"
    [ -n "$fname" ] || die "package '$1' not found in the Termux index"
    echo "==> $pkg: $APT/$fname"
    curl -fsSL -A "$UA" "$APT/$fname" -o "$TMP/$pkg.deb"
    [ -s "$TMP/$pkg.deb" ] || die "downloaded $pkg.deb is empty"
    dpkg-deb -x "$TMP/$pkg.deb" "$TMP/$pkg"
    echo "    $(dpkg-deb -f "$TMP/$pkg.deb" Package) $(dpkg-deb -f "$TMP/$pkg.deb" Version)"
    echo "    Depends: $(dpkg-deb -f "$TMP/$pkg.deb" Depends)"
}

# --- proot (the user-space chroot that runs Ubuntu without root) ---
fetch_deb proot
# NB: avoid `find | head` in a pipefail script — find can die on SIGPIPE and
# `set -e` would abort. Capture everything, then take the first match.
PROOT_BIN="$(find "$TMP/proot" -type f -name proot || true)"
PROOT_BIN="${PROOT_BIN%%$'\n'*}"
[ -n "$PROOT_BIN" ] || die "proot binary not found inside the deb"
file "$PROOT_BIN"
cp "$PROOT_BIN" "$OUT/libproot.so"

# --- libtalloc (proot's core dependency) ---
fetch_deb libtalloc || fetch_deb talloc
TALLOC_LIB="$(find "$TMP/libtalloc" "$TMP/talloc" -type f -name 'libtalloc.so*' 2>/dev/null || true)"
TALLOC_LIB="${TALLOC_LIB%%$'\n'*}"
[ -n "$TALLOC_LIB" ] || die "libtalloc not found inside the deb"
file "$TALLOC_LIB"
cp "$TALLOC_LIB" "$OUT/libtalloc.so"

# --- libandroid-shmem (proot's other dependency: POSIX shm over ashmem) ---
fetch_deb libandroid-shmem || echo "WARNING: libandroid-shmem not found; proot may still run" >&2
SHMEM_LIB="$(find "$TMP/libandroid-shmem" -type f -name 'libandroid-shmem.so*' 2>/dev/null || true)"
SHMEM_LIB="${SHMEM_LIB%%$'\n'*}"
if [ -n "$SHMEM_LIB" ]; then
    file "$SHMEM_LIB"
    cp "$SHMEM_LIB" "$OUT/libandroid-shmem.so"
fi

# --- proot's loader (proot execs this to launch the guest program) ---
# Termux builds proot with PROOT_UNBUNDLE_LOADER=$PREFIX/libexec/proot, so
# the loader ships as a separate file in the deb. It must end up on
# app_data_file storage at runtime (staged by ProotBuilder into filesDir):
# exec'ing it from nativeLibraryDir (apk_data_file) fails with EACCES on
# Android 14+ once proot has set PR_SET_NO_NEW_PRIVS — with no avc denial,
# which makes proot print a misleading execve("/usr/bin/bash") error.
LOADER="$(find "$TMP/proot" -type f -path '*libexec/proot/loader*' || true)"
LOADER="${LOADER%%$'\n'*}"
[ -n "$LOADER" ] || die "proot loader (libexec/proot/loader) not found inside the deb"
file "$LOADER"
cp "$LOADER" "$OUT/libproot-loader.so"

# --- sanity checks ---
echo "==> Checks:"
file "$OUT/libproot.so" | grep -qi "aarch64" || die "proot is not aarch64"
ls -la "$OUT"
NEEDED="$(readelf -d "$OUT/libproot.so" | grep NEEDED || true)"
echo "$NEEDED"
if echo "$NEEDED" | grep -q "libandroid-support"; then
    echo "WARNING: proot needs libandroid-support; add that deb too" >&2
fi

echo "==> Done: jniLibs ready (libproot.so, libproot-loader.so, libtalloc.so, libandroid-shmem.so)"
