package top.niunaijun.blackbox.utils;

import android.os.Build;
import android.os.Environment;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

import top.niunaijun.blackbox.core.env.BEnvironment;

/**
 * Makes a game's real OBB assets visible inside the virtual space.
 *
 * The virtual storage redirects /sdcard to the host app's private external
 * root, so a guest game that ships its assets in Android/obb/<pkg> cannot see
 * them (BGMI shows "Download failed because the resources could not be found").
 * We mirror each real OBB file into the virtual OBB directory, preferring a
 * symlink and falling back to a copy.
 */
public final class ObbHelper {
    private static final String TAG = "ObbHelper";
    private static final Object LOCK = new Object();

    private ObbHelper() {
    }

    private static File realObbDir(String packageName) {
        try {
            return new File(Environment.getExternalStorageDirectory(), "Android/obb/" + packageName);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Android 11+ blocks Android/obb for other apps even with All Files Access,
     * so OBB files can also be staged in Download/CODEX_OBB/&lt;pkg&gt; where the
     * app can read them. Any version's files (whatever names they have) work.
     */
    private static File stagingObbDir(String packageName) {
        try {
            File downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            return new File(downloads, "CODEX_OBB/" + packageName);
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean hasReadableFiles(File dir) {
        if (dir == null || !dir.isDirectory()) {
            return false;
        }
        File[] files = dir.listFiles();
        if (files == null) {
            return false;
        }
        for (File f : files) {
            if (f.isFile()) {
                return true;
            }
        }
        return false;
    }

    private static File virtualObbDir(String packageName, int userId) {
        try {
            return BEnvironment.getExternalObbDir(packageName, userId);
        } catch (Throwable t) {
            LaunchTrace.log(TAG, "virtual obb dir unavailable", t);
            return null;
        }
    }

    /** True when an OBB exists (real or staged) that is not yet mirrored into the virtual space. */
    public static boolean needsPrepare(String packageName, int userId) {
        try {
            File virtual = virtualObbDir(packageName, userId);
            if (virtual == null) {
                return false;
            }
            File source = hasReadableFiles(realObbDir(packageName))
                    ? realObbDir(packageName) : stagingObbDir(packageName);
            File[] files = source != null ? source.listFiles() : null;
            if (files == null) {
                return false;
            }
            for (File src : files) {
                if (!src.isFile()) {
                    continue;
                }
                File dst = new File(virtual, src.getName());
                if (!dst.exists() || dst.length() != src.length()) {
                    return true;
                }
            }
        } catch (Throwable t) {
            LaunchTrace.log(TAG, "needsPrepare failed", t);
        }
        return false;
    }

    /**
     * Mirrors Android/data/&lt;pkg&gt; into the virtual external data dir.
     * Existing guest files are never overwritten (the guest may have written
     * newer settings); only missing files are copied.
     */
    public static void ensureExternalDataAvailable(String packageName, int userId) {
        try {
            File virtual = BEnvironment.getExternalDataDir(packageName, userId);
            if (virtual == null) {
                return;
            }
            File staging = stagingDataDir(packageName);
            if (staging != null && !staging.exists()) {
                // Make the drop folder visible so the user can place the
                // installed app's Android/data content there.
                staging.mkdirs();
            }
            File real = new File(Environment.getExternalStorageDirectory(), "Android/data/" + packageName);
            File source = hasReadableFiles(real) ? real : staging;
            if (source == null || !source.isDirectory()) {
                return;
            }
            String sourceName = source == real ? "real" : "staging";
            long[] stats = new long[]{0, 0, 0};
            mirrorTree(source, virtual, stats, 0);
            LaunchTrace.log(TAG, "external data mirror done pkg=" + packageName + " source=" + sourceName
                    + " copiedFiles=" + stats[0] + " copiedBytes=" + stats[1] + " skipped=" + stats[2]);
        } catch (Throwable t) {
            LaunchTrace.log(TAG, "ensureExternalDataAvailable failed", t);
        }
    }

    /** Optional staging area for Android/data content: Download/CODEX_DATA/<pkg>. */
    private static File stagingDataDir(String packageName) {
        try {
            File downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            return new File(downloads, "CODEX_DATA/" + packageName);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void mirrorTree(File srcDir, File dstDir, long[] stats, int depth) {
        if (depth > 24) {
            return;
        }
        File[] children = srcDir.listFiles();
        if (children == null) {
            return;
        }
        if (!dstDir.exists() && !dstDir.mkdirs()) {
            return;
        }
        for (File src : children) {
            File dst = new File(dstDir, src.getName());
            if (src.isDirectory()) {
                mirrorTree(src, dst, stats, depth + 1);
            } else if (src.isFile()) {
                if (dst.exists()) {
                    stats[2]++;
                    continue;
                }
                try {
                    copy(src, dst);
                    stats[0]++;
                    stats[1] += src.length();
                } catch (Throwable t) {
                    LaunchTrace.log(TAG, "external data copy failed for " + src, t);
                }
            }
        }
    }

    public static void ensureObbAvailable(String packageName, int userId) {
        synchronized (LOCK) {
            try {
                File virtual = virtualObbDir(packageName, userId);
                if (virtual == null) {
                    return;
                }
                if (!virtual.exists() && !virtual.mkdirs()) {
                    LaunchTrace.log(TAG, "cannot create virtual obb dir " + virtual);
                    return;
                }
                File staging = stagingObbDir(packageName);
                if (staging != null && !staging.exists()) {
                    staging.mkdirs();
                }
                File real = realObbDir(packageName);
                File source;
                String sourceName;
                if (hasReadableFiles(real)) {
                    source = real;
                    sourceName = "real";
                } else {
                    LaunchTrace.log(TAG, "real obb unavailable for " + packageName + " (" + real
                            + "), trying staging dir");
                    source = staging;
                    sourceName = "staging";
                }
                File[] files = source != null ? source.listFiles() : null;
                if (files == null || files.length == 0) {
                    LaunchTrace.log(TAG, "no obb files found for " + packageName
                            + " (real and staging both empty/unreadable)");
                    return;
                }
                LaunchTrace.log(TAG, "mirroring obb from " + sourceName + " dir " + source
                        + " files=" + files.length);
                for (File src : files) {
                    if (!src.isFile()) {
                        continue;
                    }
                    mirror(src, new File(virtual, src.getName()));
                }
            } catch (Throwable t) {
                LaunchTrace.log(TAG, "ensureObbAvailable failed", t);
            }
        }
    }

    private static void mirror(File src, File dst) {
        long srcLen = src.length();
        try {
            if (dst.exists()) {
                long dstLen = dst.length();
                if (dstLen >= srcLen) {
                    // Seed-only: the game may have patched/grown its OBB. Never
                    // replace it with the pristine staged copy or the update
                    // would be undone on every launch and re-downloaded forever.
                    LaunchTrace.log(TAG, "obb already present (keeping, len=" + dstLen
                            + " source=" + srcLen + "): " + dst.getName());
                    return;
                }
                LaunchTrace.log(TAG, "obb shorter than source, replacing: " + dst.getName()
                        + " " + dstLen + " < " + srcLen);
                //noinspection ResultOfMethodCallIgnored
                dst.delete();
            }
            boolean ok = false;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try {
                    java.nio.file.Files.createSymbolicLink(dst.toPath(), src.toPath());
                    ok = canRead(dst);
                    if (!ok) {
                        LaunchTrace.log(TAG, "obb symlink not readable, falling back to copy: " + dst);
                        //noinspection ResultOfMethodCallIgnored
                        dst.delete();
                    }
                } catch (Throwable t) {
                    LaunchTrace.log(TAG, "obb symlink failed, falling back to copy: " + t);
                }
            }
            if (!ok) {
                long start = System.currentTimeMillis();
                copy(src, dst);
                long took = System.currentTimeMillis() - start;
                ok = dst.length() == srcLen;
                LaunchTrace.log(TAG, "obb copied " + src.getName() + " (" + srcLen + " bytes) in "
                        + took + "ms ok=" + ok);
            } else {
                LaunchTrace.log(TAG, "obb linked " + src.getName() + " -> " + src);
            }
        } catch (Throwable t) {
            LaunchTrace.log(TAG, "obb mirror failed for " + src.getName(), t);
        }
    }

    private static boolean canRead(File file) {
        try (InputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[4];
            int n = in.read(buf);
            return n >= 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void copy(File src, File dst) throws Exception {
        byte[] buffer = new byte[1024 * 1024];
        long total = 0;
        long lastLog = 0;
        try (InputStream in = new BufferedInputStream(new FileInputStream(src));
             OutputStream out = new BufferedOutputStream(new FileOutputStream(dst))) {
            int len;
            while ((len = in.read(buffer)) != -1) {
                out.write(buffer, 0, len);
                total += len;
                if (total - lastLog >= 256L * 1024L * 1024L) {
                    lastLog = total;
                    LaunchTrace.log(TAG, "obb copy progress " + total + " bytes");
                }
            }
            out.flush();
        }
    }
}
