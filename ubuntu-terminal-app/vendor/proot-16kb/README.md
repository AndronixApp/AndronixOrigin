# Prebuilt PRoot pair for 16 KB page-size devices (arm64)

`libproot.so` + `libproot_loader.so` — rebuilt together from one tree with
`-Wl,-z,max-page-size=16384` so the loader works on Android 15+/16 devices
with 16 KB memory pages (4 KB-linked loaders fail with the loader's silent
FATAL exit code 182 on those kernels; see termux/proot PR #344 and
Retrorerr/Portal PR #1 which rebuilt these).

Source: https://github.com/Retrorerr/Portal (assets/libs/arm64-v8a),
GPL-2.0 (proot). They are copied into
`app/src/main/jniLibs/arm64-v8a/` as `libproot16.so` and
`libproot-loader16.so`; ProotBuilder picks them at runtime when
`getconf PAGESIZE` is 16384, and uses the Termux pair for 4 KB phones.

talloc is statically linked in this proot build (DT_NEEDED: libc, libdl
only), so libtalloc/libandroid-shmem are not needed on the 16 KB path.
