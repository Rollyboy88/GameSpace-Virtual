package com.gamespace.virtual;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.util.Base64;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import androidx.annotation.NonNull;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import io.flutter.embedding.android.FlutterActivity;
import io.flutter.embedding.engine.FlutterEngine;
import io.flutter.plugin.common.MethodCall;
import io.flutter.plugin.common.MethodChannel;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.entity.pm.InstallResult;
import top.niunaijun.blackbox.utils.LaunchTrace;
import top.niunaijun.blackbox.utils.ObbHelper;

public class MainActivity extends FlutterActivity {
    private static final String CHANNEL = "gamespace/engine";
    private static final int USER_ID = 0;
    private static final int REQ_IMPORT_APK = 4107;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private MethodChannel channel;
    private MethodChannel.Result pendingImportResult;
    private final Map<String, String> iconCache = new HashMap<>();
    private volatile long lastLaunchAt = 0;
    private volatile long lastExportAt = 0;
    private volatile String lastLaunchedPkg;
    private volatile int autoRelaunchCount = 0;
    private static final int MAX_AUTO_RELAUNCH = 2;

    @Override
    public void configureFlutterEngine(@NonNull FlutterEngine flutterEngine) {
        super.configureFlutterEngine(flutterEngine);
        channel = new MethodChannel(flutterEngine.getDartExecutor().getBinaryMessenger(), CHANNEL);
        channel.setMethodCallHandler(this::onMethodCall);
    }

    @Override
    public void onResume() {
        super.onResume();
        // Tell Flutter UI to re-check permissions when returning from Settings / dialog
        if (channel != null) {
            mainHandler.post(() -> {
                if (channel != null) {
                    channel.invokeMethod("onHostResume", null);
                }
            });
        }
        // Returning from a game session: capture the full trace of what happened
        // after the launch (updates, restarts, exits) before it ages out.
        if (lastLaunchAt > lastExportAt) {
            mainHandler.postDelayed(() -> exportDiagnostics("resume"), 3000);
            mainHandler.postDelayed(() -> checkAutoRelaunch("resume"), 4000);
        }
    }

    private void onMethodCall(@NonNull MethodCall call, @NonNull MethodChannel.Result result) {
        try {
            switch (call.method) {
                case "phoneApps":
                    runAsync(result, this::listPhoneApps);
                    break;
                case "containerApps":
                    runAsync(result, this::listContainerApps);
                    break;
                case "addToContainer": {
                    String pkg = call.argument("package");
                    runAsync(result, () -> addToContainer(pkg));
                    break;
                }
                case "removeFromContainer": {
                    String pkg = call.argument("package");
                    runAsync(result, () -> removeFromContainer(pkg));
                    break;
                }
                case "launchApp": {
                    String pkg = call.argument("package");
                    runAsync(result, () -> launchApp(pkg));
                    break;
                }
                case "launchTrace":
                    runAsync(result, LaunchTrace::read);
                    break;
                case "exportLogs": {
                    Boolean includeLogcat = call.argument("logcat");
                    runAsync(result, () -> exportLogs(includeLogcat == null || includeLogcat));
                    break;
                }
                case "permissionStatus":
                    result.success(permissionStatus());
                    break;
                case "requestPermission": {
                    String type = call.argument("type");
                    requestPermission(type);
                    result.success(true);
                    break;
                }
                case "importPackage":
                    openImportPicker(result);
                    break;
                case "gmsStatus":
                    result.success(gmsStatus());
                    break;
                case "installGms":
                    runAsync(result, this::installGms);
                    break;
                default:
                    result.notImplemented();
            }
        } catch (Throwable t) {
            result.error("ENGINE_ERROR", String.valueOf(t.getMessage()), null);
        }
    }

    private Map<String, Object> launchApp(String pkg) {
        // Manual launch from the UI: reset the watchdog budget.
        lastLaunchedPkg = pkg;
        autoRelaunchCount = 0;
        return doLaunchApp(pkg);
    }

    private Map<String, Object> doLaunchApp(String pkg) {
        lastLaunchedPkg = pkg;
        Map<String, Object> res = new HashMap<>();
        String error = null;
        try {
            if (pkg != null && ObbHelper.needsPrepare(pkg, USER_ID)) {
                mainHandler.post(() -> {
                    if (channel != null) {
                        channel.invokeMethod("onLaunchStatus",
                                "Game resources (OBB) prepare ho rahe hain... launch thoda slow hoga");
                    }
                });
            }
            error = pkg == null ? "Package name empty hai"
                    : BlackBoxCore.get().launchApkDetailed(pkg, USER_ID);
        } catch (Throwable t) {
            error = "Launch crashed: " + t;
            LaunchTrace.log("MainActivity", "launchApp threw", t);
        }
        res.put("ok", error == null);
        res.put("message", error == null ? "Launch request bhej diya" : error);
        res.put("trace", LaunchTrace.read());
        scheduleDiagnosticsExport();
        return res;
    }

    /**
     * After a launch attempt, wait for the guest process to start/crash and
     * export the trace + logcat automatically if anything failed. The user no
     * longer has to find the export button themselves.
     */
    private void scheduleDiagnosticsExport() {
        lastLaunchAt = System.currentTimeMillis();
        // Two windows: early startup and the slow update/restart phase.
        mainHandler.postDelayed(() -> exportDiagnostics("20s"), 20000);
        mainHandler.postDelayed(() -> exportDiagnostics("90s"), 90000);
        // Watchdog: games often kill their own process to restart after an
        // update. If the guest died shortly after launch, relaunch it (bounded).
        mainHandler.postDelayed(() -> checkAutoRelaunch("35s"), 35000);
        mainHandler.postDelayed(() -> checkAutoRelaunch("80s"), 80000);
    }

    private void checkAutoRelaunch(String reason) {
        executor.execute(() -> {
            try {
                String pkg = lastLaunchedPkg;
                if (pkg == null) {
                    return;
                }
                if (System.currentTimeMillis() - lastLaunchAt > 180000) {
                    return;
                }
                String trace = LaunchTrace.read();
                int attemptIdx = trace.lastIndexOf("LAUNCH-ATTEMPT " + pkg);
                if (attemptIdx < 0) {
                    return;
                }
                String after = trace.substring(attemptIdx);
                int dieIdx = after.lastIndexOf("onProcessDie guest=" + pkg);
                if (dieIdx < 0) {
                    return;
                }
                if (after.substring(dieIdx).contains("LAUNCH-ATTEMPT")) {
                    return;
                }
                if (autoRelaunchCount >= MAX_AUTO_RELAUNCH) {
                    LaunchTrace.log("MainActivity",
                            "auto-relaunch limit reached pkg=" + pkg + " reason=" + reason);
                    return;
                }
                autoRelaunchCount++;
                LaunchTrace.log("MainActivity", "auto-relaunch #" + autoRelaunchCount
                        + " pkg=" + pkg + " reason=" + reason);
                mainHandler.post(() -> {
                    if (channel != null) {
                        channel.invokeMethod("onLaunchStatus",
                                "Game band ho gaya tha, dobara launch kar rahe hain...");
                    }
                });
                doLaunchApp(pkg);
            } catch (Throwable t) {
                LaunchTrace.log("MainActivity", "checkAutoRelaunch failed", t);
            }
        });
    }

    private void exportDiagnostics(String reason) {
        executor.execute(() -> {
            try {
                lastExportAt = System.currentTimeMillis();
                // Always export after a launch attempt: even a "successful"
                // dispatch can leave the game on a black screen, and the trace
                // is the only durable evidence across guest processes.
                String path = LaunchTrace.exportLogs(this, true);
                LaunchTrace.log("MainActivity", "diagnostics exported (" + reason + "): " + path);
                if (path != null) {
                    mainHandler.post(() -> {
                        if (channel != null) {
                            channel.invokeMethod("onDiagnosticsSaved", path);
                        }
                    });
                }
            } catch (Throwable ignored) {
            }
        });
    }

    private Map<String, Object> exportLogs(boolean includeLogcat) {
        Map<String, Object> res = new HashMap<>();
        String path = null;
        try {
            path = LaunchTrace.exportLogs(this, includeLogcat);
        } catch (Throwable t) {
            LaunchTrace.log("MainActivity", "exportLogs threw", t);
        }
        res.put("success", path != null);
        res.put("path", path);
        res.put("message", path != null ? ("Logs export ho gaye: " + path) : "Logs export failed");
        return res;
    }

    private void openImportPicker(MethodChannel.Result result) {
        try {
            if (pendingImportResult != null) {
                pendingImportResult.success(importResult(false, true, "Another import is already in progress"));
            }
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                    "application/vnd.android.package-archive",
                    "application/octet-stream",
                    "application/zip",
                    "application/x-zip-compressed"
            });
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            pendingImportResult = result;
            startActivityForResult(intent, REQ_IMPORT_APK);
        } catch (Throwable t) {
            pendingImportResult = null;
            result.error("IMPORT_ERROR", String.valueOf(t.getMessage()), null);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_IMPORT_APK) {
            return;
        }
        MethodChannel.Result result = pendingImportResult;
        pendingImportResult = null;
        if (result == null) {
            return;
        }
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) {
            result.success(importResult(false, true, "Cancelled"));
            return;
        }
        Uri uri = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Throwable ignored) {
        }
        runAsync(result, () -> importPackageUri(uri));
    }

    private Map<String, Object> importPackageUri(Uri uri) {
        Map<String, Object> res = new HashMap<>();
        try {
            InstallResult r = BlackBoxCore.get().installPackageAsUser(uri, USER_ID);
            boolean ok = r != null && r.success;
            res.put("success", ok);
            res.put("cancelled", false);
            res.put("message", ok ? "Container me add ho gaya"
                    : (r != null && r.msg != null ? r.msg : "Install failed"));
        } catch (Throwable t) {
            res.put("success", false);
            res.put("cancelled", false);
            res.put("message", "Install failed: " + t.getMessage());
        }
        return res;
    }

    private Map<String, Object> importResult(boolean success, boolean cancelled, String message) {
        Map<String, Object> res = new HashMap<>();
        res.put("success", success);
        res.put("cancelled", cancelled);
        res.put("message", message);
        return res;
    }

    private Map<String, Object> gmsStatus() {
        Map<String, Object> map = new HashMap<>();
        boolean supported = false;
        boolean installed = false;
        try {
            supported = BlackBoxCore.get().isSupportGms();
        } catch (Throwable ignored) {
        }
        try {
            installed = BlackBoxCore.get().isInstallGms(USER_ID);
        } catch (Throwable ignored) {
        }
        map.put("supported", supported);
        map.put("installed", installed);
        return map;
    }

    private Map<String, Object> installGms() {
        Map<String, Object> res = new HashMap<>();
        try {
            InstallResult r = BlackBoxCore.get().installGms(USER_ID);
            boolean ok = r != null && r.success;
            res.put("success", ok);
            res.put("message", ok ? "GMS install ho gaya"
                    : (r != null && r.msg != null ? r.msg : "GMS install failed"));
        } catch (Throwable t) {
            res.put("success", false);
            res.put("message", "GMS install failed: " + t.getMessage());
        }
        return res;
    }

    private void runAsync(MethodChannel.Result result, Callable<Object> task) {
        executor.execute(() -> {
            try {
                final Object value = task.call();
                mainHandler.post(() -> result.success(value));
            } catch (Throwable t) {
                mainHandler.post(() -> result.error("ENGINE_ERROR", String.valueOf(t.getMessage()), null));
            }
        });
    }

    private Map<String, Object> permissionStatus() {
        Map<String, Object> map = new HashMap<>();
        int sdk = Build.VERSION.SDK_INT;
        boolean allFiles = false;
        boolean storage = false;
        try {
            allFiles = BlackBoxCore.get().hasAllFilesAccess();
        } catch (Throwable ignored) {
        }
        try {
            storage = BlackBoxCore.get().hasStoragePermission();
        } catch (Throwable ignored) {
        }
        boolean granted = sdk >= Build.VERSION_CODES.R ? allFiles : storage;
        boolean overlay = false;
        try {
            overlay = Settings.canDrawOverlays(this);
        } catch (Throwable ignored) {
        }
        map.put("sdk", sdk);
        map.put("allFiles", allFiles);
        map.put("storage", storage);
        map.put("granted", granted);
        map.put("overlay", overlay);
        return map;
    }

    private void requestPermission(String type) {
        try {
            if ("overlay".equals(type)) {
                Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
                return;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                BlackBoxCore.get().requestAllFilesAccess(this);
            } else {
                BlackBoxCore.get().requestStoragePermission(this);
            }
        } catch (Throwable ignored) {
        }
    }

    private List<Map<String, Object>> listPhoneApps() {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            PackageManager pm = getPackageManager();
            Intent main = new Intent(Intent.ACTION_MAIN, null);
            main.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> resolved = pm.queryIntentActivities(main, 0);
            Set<String> seen = new HashSet<>();
            String self = getPackageName();
            for (ResolveInfo ri : resolved) {
                try {
                    ApplicationInfo ai = ri.activityInfo.applicationInfo;
                    if (ai == null) continue;
                    String pkg = ai.packageName;
                    if (pkg == null || pkg.equals(self) || seen.contains(pkg)) continue;
                    // User-installed apps + updated system apps + popular preloaded apps
                    boolean systemApp = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                    boolean updatedSystem = (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
                    if (systemApp && !updatedSystem && !isPopularPackage(pkg)) continue;
                    seen.add(pkg);
                    String label;
                    try {
                        label = String.valueOf(pm.getApplicationLabel(ai));
                    } catch (Throwable t) {
                        label = pkg;
                    }
                    Map<String, Object> m = new HashMap<>();
                    m.put("name", label);
                    m.put("package", pkg);
                    m.put("icon", iconFor(pkg, ai));
                    m.put("version", versionFor(pkg));
                    m.put("size", apkSize(ai));
                    out.add(m);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        Collections.sort(out, (a, b) -> String.valueOf(a.get("name")).compareToIgnoreCase(String.valueOf(b.get("name"))));
        return out;
    }

    private List<Map<String, Object>> listContainerApps() {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            List<ApplicationInfo> apps = BlackBoxCore.get().getInstalledApplications(0, USER_ID);
            if (apps == null) return out;
            PackageManager pm = getPackageManager();
            String self = getPackageName();
            Set<String> seen = new HashSet<>();
            for (ApplicationInfo ai : apps) {
                try {
                    if (ai == null || ai.packageName == null) continue;
                    String pkg = ai.packageName;
                    if (pkg.equals(self) || seen.contains(pkg)) continue;
                    seen.add(pkg);
                    String label;
                    try {
                        CharSequence cs = pm.getApplicationLabel(ai);
                        label = cs != null ? cs.toString() : pkg;
                    } catch (Throwable t) {
                        try {
                            label = String.valueOf(BlackBoxCore.getPackageManager().getApplicationLabel(ai));
                        } catch (Throwable t2) {
                            label = pkg;
                        }
                    }
                    if (label == null || label.equals("null")) label = pkg;
                    Map<String, Object> m = new HashMap<>();
                    m.put("name", label);
                    m.put("package", pkg);
                    m.put("icon", iconFor(pkg, ai));
                    m.put("version", containerVersionFor(pkg));
                    m.put("size", apkSize(ai));
                    out.add(m);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        Collections.sort(out, (a, b) -> String.valueOf(a.get("name")).compareToIgnoreCase(String.valueOf(b.get("name"))));
        return out;
    }

    private boolean isPopularPackage(String pkg) {
        if (pkg == null) return false;
        String p = pkg.toLowerCase();
        return p.contains("pubg") || p.contains("bgmi") || p.contains("tencent")
                || p.contains("freefire") || p.contains("free.fire") || p.contains("dts.")
                || p.contains("garena") || p.contains("guardian")
                || p.contains("facebook") || p.contains("twitter");
    }

    private Drawable loadIconDrawable(String packageName, ApplicationInfo ai) {
        PackageManager pm = getPackageManager();
        Drawable drawable = null;
        try {
            drawable = pm.getApplicationIcon(packageName);
        } catch (Throwable ignored) {
        }
        if (drawable != null) return drawable;
        String src = null;
        try {
            if (ai != null) {
                src = ai.sourceDir != null ? ai.sourceDir : ai.publicSourceDir;
            }
        } catch (Throwable ignored) {
        }
        if (src != null) {
            try {
                PackageInfo archive = pm.getPackageArchiveInfo(src, 0);
                if (archive != null && archive.applicationInfo != null) {
                    archive.applicationInfo.sourceDir = src;
                    archive.applicationInfo.publicSourceDir = src;
                    drawable = archive.applicationInfo.loadIcon(pm);
                }
            } catch (Throwable ignored) {
            }
        }
        if (drawable == null && ai != null) {
            try {
                drawable = ai.loadIcon(pm);
            } catch (Throwable ignored) {
            }
        }
        if (drawable == null) {
            try {
                PackageManager bpm = BlackBoxCore.getPackageManager();
                if (bpm != null) drawable = bpm.getApplicationIcon(packageName);
            } catch (Throwable ignored) {
            }
        }
        return drawable;
    }

    private String iconFor(String packageName, ApplicationInfo ai) {
        if (packageName == null) return "";
        String cached = iconCache.get(packageName);
        if (cached != null) return cached;
        Drawable drawable = loadIconDrawable(packageName, ai);
        String encoded = "";
        if (drawable != null) {
            try {
                int size = 96;
                Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(bitmap);
                drawable.setBounds(0, 0, size, size);
                drawable.draw(canvas);
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
                encoded = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
            } catch (Throwable ignored) {
            }
        }
        if (!encoded.isEmpty()) {
            iconCache.put(packageName, encoded);
        }
        return encoded;
    }

    private String versionFor(String packageName) {
        try {
            PackageInfo info = getPackageManager().getPackageInfo(packageName, 0);
            return info.versionName != null ? info.versionName : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private String containerVersionFor(String packageName) {
        try {
            PackageInfo info = BlackBoxCore.getBPackageManager()
                    .getPackageInfo(packageName, 0, USER_ID);
            return info != null && info.versionName != null ? info.versionName : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private long apkSize(ApplicationInfo ai) {
        try {
            if (ai != null && ai.sourceDir != null) {
                return new File(ai.sourceDir).length();
            }
        } catch (Throwable ignored) {
        }
        return 0L;
    }

    private Map<String, Object> addToContainer(String pkg) {
        Map<String, Object> res = new HashMap<>();
        if (pkg == null) {
            res.put("success", false);
            res.put("message", "Invalid package");
            return res;
        }
        if (pkg.equals(getPackageName())) {
            res.put("success", false);
            res.put("message", "CODEX MASTER ko khud container me add nahi kar sakte");
            return res;
        }
        try {
            InstallResult r = BlackBoxCore.get().installPackageAsUser(pkg, USER_ID);
            boolean ok = r != null && r.success;
            res.put("success", ok);
            res.put("message", ok ? "Added to container" : (r != null && r.msg != null ? r.msg : "Install failed"));
        } catch (Throwable t) {
            res.put("success", false);
            res.put("message", "Install failed: " + t.getMessage());
        }
        return res;
    }

    private Map<String, Object> removeFromContainer(String pkg) {
        Map<String, Object> res = new HashMap<>();
        try {
            if (pkg != null) {
                BlackBoxCore.get().uninstallPackageAsUser(pkg, USER_ID);
                res.put("success", true);
                res.put("message", "Removed from container");
            } else {
                res.put("success", false);
                res.put("message", "Invalid package");
            }
        } catch (Throwable t) {
            res.put("success", false);
            res.put("message", "Remove failed: " + t.getMessage());
        }
        return res;
    }
}
