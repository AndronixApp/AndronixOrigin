# Ubuntu Terminal (standalone APK)

**Android phone ke liye ek alag Ubuntu Linux environment — ek APK.** No root, no Termux.

A real Ubuntu 26.04 LTS (arm64) shell in a terminal on your phone, using the same
approach as the Andronix installer in this repository: **PRoot + the distro's own
root filesystem**, packaged as a single standalone app.

## Kya hai isme (What's inside)

| Piece | Source |
| --- | --- |
| Terminal emulator UI | [Termux](https://github.com/termux/termux-app) `terminal-emulator` + `terminal-view` (GPLv3), vendored in `terminal-emulator/` and `terminal-view/` |
| PRoot binary | Termux's official aarch64 `proot` build, fetched at build time by `scripts/fetch-termux-binaries.sh` (packed as `libproot.so`) |
| PRoot launch flags | Same as the Andronix installer's `internal/proot/proot.go` (`--kill-on-exit`, `--link2symlink`, `--sysvipc`, kernel spoof, `/dev /proc /sys` binds, fake root) |
| Ubuntu rootfs | Official `ubuntu-base-26.04*-base-arm64.tar.gz` from cdimage.ubuntu.com, downloaded on first launch, sha256-verified against the release `SHA256SUMS` |
| `fchmodat2` preload shim | The very `guest/preload/aarch64/libandronix-fchmodat.so` from this repo, installed into `/usr/local/lib/andronix/` + `/etc/ld.so.preload` exactly like the Andronix installer does |

First launch downloads ~35–40 MB (the rootfs) and extracts it into the app's
private storage. After that the app starts Ubuntu straight away.

## Install

1. Copy the APK (`app-release.apk`) to your phone and install it
   (allow "install unknown apps"). Needs **arm64 (64-bit)** phone, Android 7+.
2. Open the app — first run downloads and extracts Ubuntu (keep internet on).
3. You land in an Ubuntu root shell (`bash -l`). Try `apt update`.

## How to build the APK

The APK is built by GitHub Actions on every push touching `ubuntu-terminal-app/`
(workflow: `.github/workflows/build-ubuntu-apk.yml`). The signed release APK and
a debug APK are uploaded as the `ubuntu-terminal-apk` artifact — download it
from the run page (`Actions → Build Ubuntu Terminal APK → Artifacts`).

Build locally instead:

```sh
bash ubuntu-terminal-app/scripts/fetch-termux-binaries.sh   # puts libproot.so + libtalloc.so in jniLibs
gradle -p ubuntu-terminal-app :app:assembleDebug
# output: ubuntu-terminal-app/app/build/outputs/apk/debug/app-debug.apk
```

Requirements: JDK 17, Android SDK (API 35) + NDK 27.2.12479018, Gradle 8.11+.

### Signing

`ci-release.p12` is a self-signed release keystore committed to the repo
(alias `ubuntuterm`, passwords `andronix-ubuntuterm` — documented on purpose,
it only signs this demo app). Every CI release APK is signed with it, so a new
version installs over an old one without uninstalling. For your own signing,
replace the file and the `-Prelease.*` flags in the workflow.

## Notes / limits (v1)

- **arm64 phones only** (Ubuntu arm64 rootfs; 32-bit and Intel need separate builds).
- 16 KB page-size devices (newer Android 15+/16 phones) are supported: the app
  bundles a 16 KB-linked PRoot pair (`libproot16.so`, from
  [Retrorerr/Portal](https://github.com/Retrorerr/Portal), talloc static) and
  picks it automatically via the kernel page size — a 4 KB-linked loader dies
  there with the loader's silent FATAL exit code 182.
- The app targets **SDK 28 on purpose** (exactly like Termux): Android 10+
  blocks `exec()` of binaries in the writable app data dir for apps targeting
  API 29+, and PRoot must `exec()` bash inside the extracted rootfs. That
  also means it is **sideload-only** — the Play Store would reject a
  targetSdk-28 build.
- The Ubuntu session lives as long as the app — Android may kill it in the
  background (no foreground service yet). Don't leave long jobs unattended.
- `/sdcard` is bound into Ubuntu. On Android 10 and older grant storage
  permission; on Android 11+ tap "Allow storage access" in setup to give
  "All files access".
- DNS uses public resolvers (1.1.1.1 / 8.8.8.8) written into the rootfs — the
  same fallback the Andronix installer applies.
- No desktop yet — this is the **terminal** edition (as requested). XFCE/X11
  desktops can be layered on later, the same way Andronix does it.
- `PROOT_NO_SECCOMP=1` and `PROOT_TMP_DIR` are set like Andronix/proot-distro
  do for phones.

## Licenses

- This app: **GPLv3** (it includes GPLv3 Termux terminal code).
- Termux terminal-emulator/terminal-view: GPLv3 © Termux contributors.
- PRoot: GPL-2.0 (Termux build). Ubuntu rootfs: Ubuntu/CC-BY-SA (cdimage).

The `morluto/rea` repository linked in the request is a reverse-engineering
agent toolkit and is not needed for this APK — the Andronix installer in this
repo already contains everything Ubuntu-on-Android needs.
