package app.andronix.ubuntuterm;

import android.content.Context;

import java.io.File;

/**
 * Builds the PRoot command line and environment for the Ubuntu rootfs.
 * The flags follow the Andronix installer's internal/proot/proot.go
 * (which follows proot-distro's lessons): kill-on-exit, link2symlink for
 * hard links on data partitions, sysvipc, a spoofed kernel release for
 * modern glibc, root as uid 0, and the /dev, /proc, /sys binds.
 */
public final class ProotBuilder {

    private final Context mContext;

    public ProotBuilder(Context context) {
        mContext = context;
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
        // proot's own environment: find libtalloc next to libproot.so (the
        // runtime copy is named libtalloc.so.2, the name bionic looks for),
        // keep its temp dir inside our cache (Andronix sets PROOT_TMP_DIR
        // the same way) and turn off the seccomp filter, which phones can
        // refuse.
        e.add("LD_LIBRARY_PATH=" + nativeDir + ":" + files);
        e.add("PROOT_TMP_DIR=" + cache);
        e.add("PROOT_NO_SECCOMP=1");
        return e.toArray(new String[0]);
    }

    /**
     * bionic resolves shared libraries by the exact name in DT_NEEDED
     * ("libtalloc.so.2"), but the packaging only keeps "lib*.so" names, so
     * the bundled copy (libtalloc.so) is mirrored under its real name in the
     * app's files dir once, before the first session starts.
     */
    public void prepareLibraries() {
        try {
            File src = new File(mContext.getApplicationInfo().nativeLibraryDir, "libtalloc.so");
            File dst = new File(mContext.getFilesDir(), "libtalloc.so.2");
            if (!src.exists()) {
                return;
            }
            if (dst.exists() && dst.length() == src.length()) {
                return;
            }
            java.io.InputStream in = new java.io.FileInputStream(src);
            java.io.OutputStream out = new java.io.FileOutputStream(dst);
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            in.close();
            out.close();
        } catch (Exception ignored) {
        }
    }
}
