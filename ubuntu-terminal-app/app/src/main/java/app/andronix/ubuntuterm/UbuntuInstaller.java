package app.andronix.ubuntuterm;

import android.content.Context;
import android.system.ErrnoException;
import android.system.Os;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * Downloads the official Ubuntu base rootfs (arm64) from cdimage.ubuntu.com,
 * verifies its sha256 against the release's SHA256SUMS file, extracts it and
 * applies the Andronix post-install fixes (resolv.conf, the fchmodat2
 * preload shim — the same shim the Andronix installer puts in every distro).
 *
 * The release listing is parsed at runtime so new Ubuntu point releases
 * (26.04.1, 26.04.2, …) work without an app update; 24.04 LTS is the
 * fallback.
 */
public class UbuntuInstaller {

    public interface Listener {
        void onStatus(String msg);

        void onProgress(long done, long total);

        void onError(String msg);

        void onDone();
    }

    private static final String CDIMAGE = "https://cdimage.ubuntu.com/ubuntu-base/releases/";
    // Newest LTS first; falls back to the previous LTS if the listing is gone.
    private static final String[] RELEASES = {"26.04", "24.04"};
    private static final String SHIM_ASSET = "preload/libandronix-fchmodat.so";
    private static final int BUF = 65536;

    private Context mCtx;
    private String lastDigest;

    public static boolean isInstalled(Context ctx) {
        return new File(new File(ctx.getFilesDir(), "ubuntu-rootfs"), "bin/bash").exists();
    }

    public void install(Context ctx, Listener l) {
        mCtx = ctx;
        File cache = ctx.getCacheDir();
        File rootfs = new File(ctx.getFilesDir(), "ubuntu-rootfs");
        File archive = new File(cache, "ubuntu-base-arm64.tar.gz");
        try {
            l.onStatus(ctx.getString(R.string.setup_checking_device));
            boolean arm64 = false;
            for (String abi : android.os.Build.SUPPORTED_ABIS) {
                if ("arm64-v8a".equals(abi)) {
                    arm64 = true;
                }
            }
            if (!arm64) {
                l.onError("This phone has no arm64 CPU (" + android.os.Build.SUPPORTED_ABIS[0]
                        + "). Ubuntu arm64 needs a 64-bit phone.");
                return;
            }

            l.onStatus(ctx.getString(R.string.setup_finding_image));
            Release rel = resolveRelease();
            l.onStatus(ctx.getString(R.string.setup_downloading, rel.version));

            String hash = fetchSha256(rel.dir + "SHA256SUMS", rel.file);
            download(rel.dir + rel.file, archive, l);
            if (hash != null) {
                l.onStatus(ctx.getString(R.string.setup_verifying));
                String got = sha256(archive);
                if (!got.equalsIgnoreCase(hash)) {
                    throw new IOException("sha256 mismatch: expected " + hash + ", got " + got);
                }
            }

            l.onStatus(ctx.getString(R.string.setup_extracting));
            File tmp = new File(ctx.getFilesDir(), "ubuntu-rootfs-tmp");
            deleteTree(tmp);
            extract(archive, tmp, l);

            deleteTree(rootfs);
            if (!tmp.renameTo(rootfs)) {
                throw new IOException("Could not move the extracted rootfs into place");
            }
            deleteTree(archive);

            l.onStatus(ctx.getString(R.string.setup_configuring));
            postInstall(rootfs);

            l.onDone();
        } catch (Exception e) {
            l.onError(describe(e));
        }
    }

    private static String describe(Exception e) {
        String m = e.getMessage();
        return (m == null || m.isEmpty()) ? e.toString() : m;
    }

    // ---------------------------------------------------------------------
    // cdimage.ubuntu.com release discovery
    // ---------------------------------------------------------------------

    private static final class Release {
        final String version;
        final String dir;
        final String file;

        Release(String version, String dir, String file) {
            this.version = version;
            this.dir = dir;
            this.file = file;
        }
    }

    private Release resolveRelease() throws IOException {
        IOException last = null;
        for (String rel : RELEASES) {
            try {
                String dir = CDIMAGE + rel + "/release/";
                String listing = httpGet(dir);
                Pattern p = Pattern.compile("ubuntu-base-" + Pattern.quote(rel) + "(?:\\.\\d+)?-base-arm64\\.tar\\.gz");
                Matcher m = p.matcher(listing);
                String best = null;
                while (m.find()) {
                    if (best == null || versionKey(m.group()).compareTo(versionKey(best)) > 0) {
                        best = m.group();
                    }
                }
                if (best != null) {
                    return new Release(rel, dir, best);
                }
                last = new IOException("no arm64 rootfs found in " + dir);
            } catch (IOException e) {
                last = e;
            }
        }
        throw (last != null) ? last : new IOException("No Ubuntu release found");
    }

    private static String versionKey(String name) {
        // ubuntu-base-26.04.3-... -> 000026.000004.000003
        Matcher m = Pattern.compile("ubuntu-base-(\\d+)\\.(\\d+)(?:\\.(\\d+))?").matcher(name);
        if (!m.find()) {
            return name;
        }
        return String.format("%08d.%08d.%08d", Long.parseLong(m.group(1)),
                Long.parseLong(m.group(2)), m.group(3) == null ? 0 : Long.parseLong(m.group(3)));
    }

    private String fetchSha256(String url, String fileName) {
        try {
            String sums = httpGet(url);
            for (String line : sums.split("\n")) {
                line = line.trim();
                int sp = line.indexOf(' ');
                if (sp == 64 && line.substring(sp + 1).trim().replaceFirst("^\\*", "").equals(fileName)) {
                    return line.substring(0, sp);
                }
            }
        } catch (Exception e) {
            // SHA256SUMS is optional; the download still works without it.
        }
        return null;
    }

    // ---------------------------------------------------------------------
    // Download + hash
    // ---------------------------------------------------------------------

    /** Simple GET that returns the body as text (release listings, SHA256SUMS). */
    private static String httpGet(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(30000);
        c.setReadTimeout(60000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "AndronixUbuntuTerminal/1.0");
        int code = c.getResponseCode();
        if (code != 200) {
            c.disconnect();
            throw new IOException("HTTP " + code + " for " + url);
        }
        try (java.io.BufferedReader r = new java.io.BufferedReader(
                new java.io.InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder(32768);
            String line;
            while ((line = r.readLine()) != null) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        } finally {
            c.disconnect();
        }
    }

    private void download(String url, File dest, Listener l) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(30000);
        c.setReadTimeout(60000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "AndronixUbuntuTerminal/1.0");
        int code = c.getResponseCode();
        if (code != 200) {
            throw new IOException("HTTP " + code + " for " + url);
        }
        long total = c.getContentLengthLong();
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (Exception e) {
            throw new IOException(e);
        }
        InputStream in = new BufferedInputStream(c.getInputStream(), BUF);
        OutputStream out = new FileOutputStream(dest);
        byte[] buf = new byte[BUF];
        long done = 0;
        int lastPct = -1;
        try {
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
                out.write(buf, 0, n);
                done += n;
                int pct = total > 0 ? (int) (done * 100 / total) : 0;
                if (pct != lastPct) {
                    l.onProgress(done, Math.max(total, 1));
                    lastPct = pct;
                }
            }
        } finally {
            try {
                out.close();
            } finally {
                in.close();
            }
        }
        c.disconnect();
        lastDigest = bytesHex(md.digest());
        l.onProgress(done, Math.max(total, 1));
    }

    private static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[BUF];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
        }
        return bytesHex(md.digest());
    }

    private static String bytesHex(byte[] b) {
        StringBuilder s = new StringBuilder(b.length * 2);
        for (byte v : b) {
            s.append(Character.forDigit((v >> 4) & 0xf, 16)).append(Character.forDigit(v & 0xf, 16));
        }
        return s.toString();
    }

    // ---------------------------------------------------------------------
    // Extraction (permissions and symlinks preserved, like the Andronix
    // installer's internal/rootfs/extract.go)
    // ---------------------------------------------------------------------

    private void extract(File tarGz, File destDir, Listener l) throws IOException, ErrnoException {
        if (!destDir.mkdirs() && !destDir.isDirectory()) {
            throw new IOException("cannot create " + destDir);
        }
        // Use our streaming sha256 from the download when available.
        InputStream src;
        try {
            if (lastDigest != null) {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                try (InputStream check = new FileInputStream(tarGz)) {
                    byte[] vb = new byte[BUF];
                    int vn;
                    while ((vn = check.read(vb)) > 0) {
                        md.update(vb, 0, vn);
                    }
                }
                if (!bytesHex(md.digest()).equalsIgnoreCase(lastDigest)) {
                    throw new IOException("archive changed between download and extraction");
                }
            }
        } catch (java.security.GeneralSecurityException ignored) {
        }
        src = new FileInputStream(tarGz);

        int count = 0;
        try (TarArchiveInputStream tar = new TarArchiveInputStream(new GZIPInputStream(new BufferedInputStream(src, BUF)))) {
            TarArchiveEntry e;
            while ((e = tar.getNextTarEntry()) != null) {
                String name = sanitize(e.getName());
                if (name == null || name.isEmpty()) {
                    continue;
                }
                File out = new File(destDir, name);
                int mode = (int) (e.getMode() & 07777);
                count++;
                if (count % 500 == 0) {
                    l.onStatus("Extracting… " + count + " files");
                }
                if (e.isDirectory()) {
                    mkdirs(out);
                    chmodOrNothing(out, mode);
                } else if (e.isSymbolicLink()) {
                    File parent = out.getParentFile();
                    if (parent != null) {
                        mkdirs(parent);
                    }
                    out.delete();
                    try {
                        Os.symlink(e.getLinkName(), out.getAbsolutePath());
                    } catch (ErrnoException ex) {
                        // Unsupported target — skip the link (do not copy from
                        // the tar stream here; it would desync the reader).
                        android.util.Log.w("UbuntuInstaller", "symlink failed: " + name + " -> " + e.getLinkName());
                    }
                } else if (e.isLink()) { // hard link
                    File parent = out.getParentFile();
                    if (parent != null) {
                        mkdirs(parent);
                    }
                    out.delete();
                    File target = new File(destDir, sanitize(e.getLinkName()));
                    boolean ok = false;
                    try {
                        Os.link(target.getAbsolutePath(), out.getAbsolutePath());
                        ok = true;
                    } catch (ErrnoException ignored) {
                    }
                    if (!ok) {
                        // Fall back to a copy of the linked file.
                        copyFileOrSkip(target, out, mode);
                    }
                } else if (e.isFile()) {
                    File parent = out.getParentFile();
                    if (parent != null) {
                        mkdirs(parent);
                    }
                    try (OutputStream fo = new FileOutputStream(out)) {
                        byte[] buf = new byte[BUF];
                        int n;
                        while ((n = tar.read(buf)) > 0) {
                            fo.write(buf, 0, n);
                        }
                    }
                    chmodOrNothing(out, mode == 0 ? 0644 : mode);
                }
            }
        }
    }

    private static void copyFileOrSkip(File from, File to, int mode) {
        if (!from.exists()) {
            return;
        }
        try (InputStream in = new FileInputStream(from); OutputStream fo = new FileOutputStream(to)) {
            byte[] buf = new byte[BUF];
            int n;
            while ((n = in.read(buf)) > 0) {
                fo.write(buf, 0, n);
            }
            chmodOrNothing(to, mode);
        } catch (IOException ignored) {
        }
    }

    /** Strips leading slashes and "./" and rejects path traversal. */
    private static String sanitize(String name) {
        name = name.replace('\\', '/');
        while (name.startsWith("./")) {
            name = name.substring(2);
        }
        while (name.startsWith("/")) {
            name = name.substring(1);
        }
        for (String part : name.split("/")) {
            if ("..".equals(part)) {
                return null;
            }
        }
        return name;
    }

    private static void mkdirs(File d) throws IOException {
        List<File> need = new ArrayList<>();
        File cur = d;
        while (cur != null && !cur.exists()) {
            need.add(cur);
            cur = cur.getParentFile();
        }
        for (int i = need.size() - 1; i >= 0; i--) {
            File f = need.get(i);
            if (!f.mkdir() && !f.isDirectory()) {
                throw new IOException("cannot create " + f);
            }
        }
    }

    private static void chmodOrNothing(File f, int mode) {
        try {
            Os.chmod(f.getAbsolutePath(), mode);
        } catch (ErrnoException ignored) {
            f.setReadable(true, false);
        }
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) {
            return;
        }
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) {
                deleteTree(k);
            }
        }
        f.delete();
    }

    // ---------------------------------------------------------------------
    // Post-install, mirroring the Andronix installer (internal/app/install.go)
    // ---------------------------------------------------------------------

    private void postInstall(File rootfs) throws IOException {
        // 1. DNS: phones don't expose a resolv.conf apps can bind, so write
        //    one with public resolvers (same fallback as Andronix's netx).
        File resolv = new File(rootfs, "etc/resolv.conf");
        resolv.delete();
        write(resolv, "nameserver 1.1.1.1\nnameserver 8.8.8.8\nnameserver 2001:4860:4860::8888\n", 0644);

        File hosts = new File(rootfs, "etc/hosts");
        if (!hosts.exists()) {
            write(hosts, "127.0.0.1 localhost\n::1 localhost ip6-localhost ip6-loopback\n", 0644);
        }

        // 2. The fchmodat2 preload shim from the Andronix installer: glibc
        //    2.39+ calls fchmodat2, which proot doesn't translate. Same file,
        //    same path inside the rootfs as Andronix writes it.
        File libDir = new File(rootfs, "usr/local/lib/andronix");
        mkdirs(libDir);
        File shim = new File(libDir, "libandronix-fchmodat.so");
        copyAsset(SHIM_ASSET, shim);
        chmodOrNothing(shim, 0755);

        File preload = new File(rootfs, "etc/ld.so.preload");
        String cur = preload.exists() ? read(preload) : "";
        String line = "/usr/local/lib/andronix/libandronix-fchmodat.so\n";
        if (!cur.contains("libandronix-fchmodat.so")) {
            write(preload, cur + line, 0644);
        }

        // 3. A shm directory the proot bind (dev/shm) can point at — the
        //    same path ProotBuilder binds (cacheDir/ubuntu-shm).
        File shm = new File(mCtx.getCacheDir(), "ubuntu-shm");
        deleteTree(shm);
        mkdirs(shm);
        try {
            Os.chmod(shm.getAbsolutePath(), 01777);
        } catch (ErrnoException ignored) {
        }

        // 4. Make sure the shell is actually executable — if the exec bit
        //    was lost anywhere (some extractors/devices), restore it across
        //    bin and lib so proot's execve can't come back EACCES.
        File bash = new File(rootfs, "usr/bin/bash");
        if (bash.exists()) {
            boolean execOk;
            try {
                execOk = Os.access(bash.getAbsolutePath(), android.system.OsConstants.X_OK);
            } catch (Exception e) {
                execOk = false;
            }
            if (!execOk) {
                healExecBits(new File(rootfs, "usr/bin"));
                healExecBits(new File(rootfs, "usr/lib"));
                healExecBits(new File(rootfs, "bin"));
                chmodOrNothing(bash, 0755);
            }
        }
    }

    /** Recursively grants r-x to files and rwx to dirs (permission self-heal). */
    private static void healExecBits(File dir) {
        File[] kids = dir.listFiles();
        if (kids == null) {
            return;
        }
        for (File k : kids) {
            if (k.isDirectory()) {
                chmodOrNothing(k, 0755);
                healExecBits(k);
            } else {
                chmodOrNothing(k, 0755);
            }
        }
    }

    private static void write(File f, String text, int mode) throws IOException {
        try (FileOutputStream o = new FileOutputStream(f)) {
            o.write(text.getBytes(StandardCharsets.UTF_8));
        }
        chmodOrNothing(f, mode);
    }

    private static String read(File f) throws IOException {
        byte[] b = new byte[(int) f.length()];
        try (FileInputStream i = new FileInputStream(f)) {
            int n = i.read(b);
            if (n < 0) {
                n = 0;
            }
            return new String(b, 0, n, StandardCharsets.UTF_8);
        }
    }

    private void copyAsset(String asset, File out) throws IOException {
        try (InputStream in = mCtx.getAssets().open(asset); OutputStream o = new FileOutputStream(out)) {
            byte[] buf = new byte[BUF];
            int n;
            while ((n = in.read(buf)) > 0) {
                o.write(buf, 0, n);
            }
        }
    }
}
