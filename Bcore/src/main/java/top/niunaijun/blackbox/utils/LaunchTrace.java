package top.niunaijun.blackbox.utils;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Process;
import android.provider.MediaStore;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import top.niunaijun.blackbox.BlackBoxCore;

/**
 * Durable, process-shared launch diagnostics.
 *
 * All host processes (:black, :p0..:p49 and the main process) share the same
 * app uid and therefore the same internal files directory. Lines are appended
 * to files/launch_diag.log with O_APPEND so failures survive process death and
 * can be inspected/exported from the UI.
 */
public final class LaunchTrace {
    private static final String FILE_NAME = "launch_diag.log";
    private static final long MAX_BYTES = 256L * 1024L;
    private static final long TRIM_TARGET_BYTES = 128L * 1024L;
    private static final int LOGCAT_LIMIT_BYTES = 4 * 1024 * 1024;
    private static final Object LOCK = new Object();

    private static volatile File sTraceFile;
    private static volatile String sProcessName;

    private LaunchTrace() {
    }

    public static void init(Context context) {
        if (context == null) {
            return;
        }
        try {
            File dir = context.getFilesDir();
            if (dir != null) {
                sTraceFile = new File(dir, FILE_NAME);
            }
        } catch (Throwable ignored) {
        }
        try {
            String pkg = context.getPackageName();
            sProcessName = pkg;
            File procFile = new File("/proc/self/cmdline");
            if (procFile.canRead()) {
                try (FileInputStream in = new FileInputStream(procFile)) {
                    byte[] buf = new byte[256];
                    int len = in.read(buf);
                    if (len > 0) {
                        int end = 0;
                        while (end < len && buf[end] != 0) {
                            end++;
                        }
                        String cmd = new String(buf, 0, end, StandardCharsets.UTF_8).trim();
                        if (!cmd.isEmpty()) {
                            sProcessName = cmd;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static File getTraceFile() {
        File file = sTraceFile;
        if (file != null) {
            return file;
        }
        try {
            Context context = BlackBoxCore.getContext();
            if (context != null) {
                init(context);
                file = sTraceFile;
            }
        } catch (Throwable ignored) {
        }
        return file;
    }

    public static File getFile() {
        return getTraceFile();
    }

    public static String getProcessName() {
        if (sProcessName == null) {
            try {
                Context context = BlackBoxCore.getContext();
                if (context != null) {
                    init(context);
                }
            } catch (Throwable ignored) {
            }
        }
        return sProcessName;
    }

    public static void log(String tag, String message) {
        append(tag, message, null);
    }

    public static void log(String tag, String message, Throwable t) {
        append(tag, message, t);
    }

    private static void append(String tag, String message, Throwable t) {
        try {
            File file = getTraceFile();
            if (file == null) {
                return;
            }
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            String time = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date());
            String proc = getProcessName();
            StringBuilder sb = new StringBuilder(192);
            sb.append(time)
                    .append(" [pid=").append(Process.myPid())
                    .append(" proc=").append(proc == null ? "?" : proc)
                    .append("] ").append(tag).append(": ").append(message == null ? "null" : message)
                    .append('\n');
            if (t != null) {
                StringWriterCompat.write(sb, t);
            }
            byte[] data = sb.toString().getBytes(StandardCharsets.UTF_8);
            synchronized (LOCK) {
                try (FileOutputStream out = new FileOutputStream(file, true)) {
                    out.write(data);
                    out.flush();
                } catch (Throwable ignored) {
                }
                trimIfNeeded(file);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void trimIfNeeded(File file) {
        try {
            long length = file.length();
            if (length <= MAX_BYTES) {
                return;
            }
            byte[] all;
            try (FileInputStream in = new FileInputStream(file)) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) {
                    bos.write(buf, 0, n);
                }
                all = bos.toByteArray();
            }
            int start = Math.max(0, all.length - (int) TRIM_TARGET_BYTES);
            // Start at the next full line so a trace line is never cut in half.
            while (start < all.length && all[start] != '\n') {
                start++;
            }
            if (start < all.length) {
                start++;
            }
            try (FileOutputStream out = new FileOutputStream(file, false)) {
                out.write(all, start, all.length - start);
                out.flush();
            }
        } catch (Throwable ignored) {
        }
    }

    public static String read() {
        try {
            File file = getTraceFile();
            if (file == null || !file.exists()) {
                return "(launch trace empty)";
            }
            long length = file.length();
            long skip = Math.max(0, length - MAX_BYTES);
            try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
                if (skip > 0) {
                    raf.seek(skip);
                    raf.readLine();
                }
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = raf.readLine()) != null) {
                    // RandomAccessFile.readLine() decodes as ISO-8859-1; traces are ASCII+UTF-8.
                    sb.append(new String(line.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8));
                    sb.append('\n');
                }
                return sb.length() == 0 ? "(launch trace empty)" : sb.toString();
            }
        } catch (Throwable t) {
            return "(failed to read launch trace: " + t + ")";
        }
    }

    public static String exportLogs(Context context, boolean includeLogcat) {
        Context ctx = context != null ? context : BlackBoxCore.getContext();
        if (ctx == null) {
            return null;
        }
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        String pkg = "virtual";
        try {
            pkg = ctx.getPackageName();
        } catch (Throwable ignored) {
        }
        String fileName = pkg + "_launch_diag_" + stamp + ".txt";
        String report = buildReport(ctx, includeLogcat);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                ContentResolver resolver = ctx.getContentResolver();
                ContentValues values = new ContentValues();
                values.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
                values.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
                values.put(MediaStore.Downloads.RELATIVE_PATH,
                        Environment.DIRECTORY_DOWNLOADS + "/logs");
                Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (uri != null) {
                    try (OutputStream out = resolver.openOutputStream(uri, "w")) {
                        if (out != null) {
                            out.write(report.getBytes(StandardCharsets.UTF_8));
                            out.flush();
                        }
                    }
                    return "Downloads/logs/" + fileName;
                }
            } catch (Throwable t) {
                Slog.e("LaunchTrace", "MediaStore export failed: " + t.getMessage());
            }
        }

        try {
            File base = ctx.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS);
            if (base == null) {
                base = ctx.getFilesDir();
            }
            File dir = new File(base, "logs");
            if (!dir.exists()) {
                dir.mkdirs();
            }
            File outFile = new File(dir, fileName);
            try (FileOutputStream out = new FileOutputStream(outFile, false)) {
                out.write(report.getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
            return outFile.getAbsolutePath();
        } catch (Throwable t) {
            Slog.e("LaunchTrace", "File export failed: " + t.getMessage());
            return null;
        }
    }

    private static String buildReport(Context ctx, boolean includeLogcat) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append("CODEX MASTER RAJ VIRTUAL - launch diagnostics\n");
        sb.append("Generated: ").append(new Date().toString()).append('\n');
        sb.append("Package: ").append(safePackage(ctx)).append('\n');
        sb.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" | Android ").append(Build.VERSION.RELEASE)
                .append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("ABIs: ");
        try {
            sb.append(java.util.Arrays.toString(Build.SUPPORTED_ABIS));
        } catch (Throwable ignored) {
        }
        sb.append('\n');
        sb.append("\n===== LAUNCH TRACE =====\n");
        sb.append(read());
        if (includeLogcat) {
            sb.append("\n===== LOGCAT SNAPSHOT (logcat -d) =====\n");
            sb.append(readLogcatSnapshot());
        }
        return sb.toString();
    }

    private static String safePackage(Context ctx) {
        try {
            return ctx.getPackageName();
        } catch (Throwable t) {
            return "?";
        }
    }

    /**
     * Drops high-frequency UI noise (vsync spam can be megabytes per minute)
     * but always keeps crash/anti-cheat/game lines.
     */
    private static boolean shouldKeepLogLine(String line) {
        if (line.contains("ExitHook") || line.contains("FATAL") || line.contains("signal")
                || line.contains("anogs") || line.contains("anort") || line.contains("ACE")
                || line.contains("CrashKit") || line.contains("UE4") || line.contains("HDmpve")
                || line.contains("pubg") || line.contains("PUBG") || line.contains("tombstone")) {
            return true;
        }
        return !(line.contains("DisplayEventDispatcher") || line.contains("BLASTBufferQueue")
                || line.contains("OpenGLRenderer") || line.contains("HWUI")
                || line.contains("Choreographer") || line.contains("InsetsAnimationCtrlImpl")
                || line.contains("vivo inside perf_lock") || line.contains("Vsync"));
    }

    private static String readLogcatSnapshot() {
        java.lang.Process process = null;
        try {
            process = Runtime.getRuntime().exec(new String[]{"logcat", "-d", "-v", "threadtime"});
            // Keep the NEWEST lines: a crash at the end of the launch is what
            // matters, so drop from the front instead of truncating the tail.
            StringBuilder out = new StringBuilder(8192);
            try (InputStream in = process.getInputStream();
                 BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (!shouldKeepLogLine(line)) {
                        continue;
                    }
                    out.append(line).append('\n');
                    if (out.length() > LOGCAT_LIMIT_BYTES) {
                        int cut = out.length() - LOGCAT_LIMIT_BYTES;
                        int nl = out.indexOf("\n", cut);
                        out.delete(0, nl >= 0 ? nl + 1 : cut);
                    }
                }
            }
            return out.length() == 0 ? "(logcat empty or unavailable)\n" : out.toString();
        } catch (Throwable t) {
            return "(logcat snapshot failed: " + t + ")\n";
        } finally {
            if (process != null) {
                try {
                    process.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static final class StringWriterCompat {
        static void write(StringBuilder sb, Throwable t) {
            try {
                sb.append("  ").append(t.getClass().getName());
                if (t.getMessage() != null) {
                    sb.append(": ").append(t.getMessage());
                }
                sb.append('\n');
                StackTraceElement[] frames = t.getStackTrace();
                if (frames != null) {
                    int limit = Math.min(frames.length, 24);
                    for (int i = 0; i < limit; i++) {
                        sb.append("    at ").append(frames[i]).append('\n');
                    }
                    if (frames.length > limit) {
                        sb.append("    ... ").append(frames.length - limit).append(" more\n");
                    }
                }
                Throwable cause = t.getCause();
                int depth = 0;
                while (cause != null && depth < 3) {
                    sb.append("  Caused by: ").append(cause.getClass().getName());
                    if (cause.getMessage() != null) {
                        sb.append(": ").append(cause.getMessage());
                    }
                    sb.append('\n');
                    cause = cause.getCause();
                    depth++;
                }
            } catch (Throwable ignored) {
            }
        }
    }
}
