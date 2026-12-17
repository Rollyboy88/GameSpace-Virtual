package com.gamespace.virtual;

import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import androidx.annotation.NonNull;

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

public class MainActivity extends FlutterActivity {
    private static final String CHANNEL = "gamespace/engine";
    private static final int USER_ID = 0;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private MethodChannel channel;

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
                    boolean ok = false;
                    try {
                        ok = pkg != null && BlackBoxCore.get().launchApk(pkg, USER_ID);
                    } catch (Throwable t) {
                        result.error("LAUNCH_ERROR", String.valueOf(t.getMessage()), null);
                        return;
                    }
                    result.success(ok);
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
                default:
                    result.notImplemented();
            }
        } catch (Throwable t) {
            result.error("ENGINE_ERROR", String.valueOf(t.getMessage()), null);
        }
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
                    // Only user-installed apps (same filter as upstream NewBlackbox)
                    if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0) continue;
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
                    out.add(m);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        Collections.sort(out, (a, b) -> String.valueOf(a.get("name")).compareToIgnoreCase(String.valueOf(b.get("name"))));
        return out;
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
            res.put("message", "GameSpace ko khud container me add nahi kar sakte");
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
