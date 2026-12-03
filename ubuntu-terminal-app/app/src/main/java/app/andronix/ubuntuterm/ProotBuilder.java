package app.andronix.ubuntuterm;

import android.content.Context;

import java.io.File;

/**
 * Builds the PRoot command line and environment for the Ubuntu rootfs.
 * The flags follow the Andronix installer's internal/proot/proot.go
 * (which follows proot-distro's lessons): kill-on-exit, link2symlink for
 * hard links on data partitions, sysvipc, a spoofed kernel release for
 * modern glibc, root as uid 0, and the /dev, /proc, /sys binds.
 *
 * Two PRoot pairs are bundled and picked at runtime by the kernel's page
 * size (Os.sysconf(_SC_PAGESIZE)):
 *  - the Termux build (4 KB-linked): proot + loader + talloc + shmem, used
 *    on classic 4 KB-page phones;
 *  - the 16 KB-linked pair (libproot16.so + libproot-loader16.so, rebuilt
 *    from one tree, talloc static — see vendor/proot-16kb/README.md), used
 *    on Android 15+/16 devices with 16 KB pages, where the 4 KB loader
 *    dies with its silent FATAL exit code 182 on the first guest exec.
 */
public final class ProotBuilder {

    private final Context mContext;
    private final boolean m16k;

    public ProotBuilder(Context context) {
        mContext = context;
        long pageSize;
        try {
            pageSize = android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE);
        } catch (Exception e) {
            pageSize = 4096;
        }
        m16k = pageSize >= 16384;
    }

    public String[] args(String rootfsPath) {
        java.util.ArrayList<String> a = new java.util.ArrayList<>();

        a.add("--kill-on-exit");
        a.add("--link2symlink");
        a.add("--sysvipc");
        a.add("--kernel-release=6.12.0-andronix");

        a.add("-0");           // fake root
        a.add("-w");
        a.add("/root");        // cwd inside
        a.add("-r");
        a.add(rootfsPath);

        a.add("-b");
        a.add("/dev");
        a.add("-b");
        a.add("/proc");
        a.add("-b");
        a.add("/sys");
        a.add("-b");
        a.add("/dev/urandom:/dev/random");
        a.add("-b");
        a.add("/proc/self/fd:/dev/fd");
        a.add("-b");
        a.add("/proc/self/fd/0:/dev/stdin");
        a.add("-b");
        a.add("/proc/self/fd/1:/dev/stdout");
        a.add("-b");
        a.add("/proc/self/fd/2:/dev/stderr");

        File shm = new File(mContext.getCacheDir(), "ubuntu-shm");
        if (!shm.exists() && !shm.mkdirs() && !shm.isDirectory()) {
            shm = mContext.getCacheDir();
        }
        a.add("-b");
        a.add(shm.getAbsolutePath() + ":/dev/shm");

        if (new File("/sdcard").exists()) {
            a.add("-b");
            a.add("/sdcard");
        }

        a.add("/bin/bash");
        a.add("-l");
        return a.toArray(new String[0]);
    }

    public String[] env() {
        String nativeDir = mContext.getApplicationInfo().nativeLibraryDir;
        String cache = mContext.getCacheDir().getAbsolutePath();
        String files = mContext.getFilesDir().getAbsolutePath();
        java.util.ArrayList<String> e = new java.util.ArrayList<>();
        e.add("PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin");
        e.add("HOME=/root");
        e.add("SHELL=/bin/bash");
        e.add("USER=root");
        e.add("TERM=xterm-256color");
        e.add("LANG=C.UTF-8");
        e.add("TMPDIR=/tmp");
        e.add("EXTERNAL_STORAGE=/sdcard");
        // proot's own environment: find libtalloc next to the staged copies,
        // point PROOT_LOADER at the staged loader (app_data_file — see
        // prepareLibraries), keep its temp dir inside our cache (Andronix
        // sets PROOT_TMP_DIR the same way) and turn off the seccomp filter,
        // which phones can refuse.
        e.add("LD_LIBRARY_PATH=" + nativeDir + ":" + files);
        e.add("PROOT_LOADER=" + files + "/proot-loader/loader");
        e.add("PROOT_TMP_DIR=" + cache);
        e.add("PROOT_NO_SECCOMP=1");
        return e.toArray(new String[0]);
    }

    /** The PRoot binary to exec, matched to the kernel's page size. */
    public String prootBinary() {
        String nativeDir = mContext.getApplicationInfo().nativeLibraryDir;
        return nativeDir + (m16k ? "/libproot16.so" : "/libproot.so");
    }

    /**
     * bionic resolves shared libraries by the exact name in DT_NEEDED
     * ("libtalloc.so.2"), but packaging only keeps "lib*.so" names — and
     * proot's loader must be exec'd from app_data_file storage, never from
     * nativeLibraryDir (apk_data_file): on Android 14+ exec fails with EACCES
     * there once proot sets PR_SET_NO_NEW_PRIVS (no avc denial is logged, so
     * proot only prints a misleading execve("/usr/bin/bash") error). So the
     * loader (page-size-matched) and, on 4 KB phones, libtalloc.so.2 are
     * staged into the app's files dir before the first session: mode 0755,
     * atomic rename, re-staged when the APK update changes the size — the
     * same layout Termux uses ($PREFIX/libexec/proot/loader).
     */
    public void prepareLibraries() {
        if (m16k) {
            stageNativeLib("libproot-loader16.so", "proot-loader/loader");
        } else {
            stageNativeLib("libproot-loader.so", "proot-loader/loader");
            stageNativeLib("libtalloc.so", "libtalloc.so.2");
        }
    }

    private void stageNativeLib(String srcName, String dstRel) {
        try {
            File src = new File(mContext.getApplicationInfo().nativeLibraryDir, srcName);
            if (!src.exists()) {
                return;
            }
            File dst = new File(mContext.getFilesDir(), dstRel);
            File dir = dst.getParentFile();
            if (dir != null && !dir.isDirectory() && !dir.mkdirs()) {
                return;
            }
            if (dst.exists() && dst.length() == src.length()) {
                return; // already staged
            }
            File tmp = new File(dir, dst.getName() + ".tmp");
            java.io.InputStream in = new java.io.FileInputStream(src);
            java.io.OutputStream out = new java.io.FileOutputStream(tmp);
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            in.close();
            out.close();
            try {
                android.system.Os.chmod(tmp.getAbsolutePath(), 0755);
            } catch (Exception ignored) {
                tmp.setReadable(true, true);
                tmp.setExecutable(true, true);
            }
            if (!tmp.renameTo(dst)) {
                dst.delete();
                tmp.renameTo(dst);
            }
        } catch (Exception e) {
            android.util.Log.w("ProotBuilder", "staging " + srcName + " failed: " + e);
        }
    }
}
