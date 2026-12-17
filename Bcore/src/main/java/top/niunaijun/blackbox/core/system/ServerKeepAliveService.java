package top.niunaijun.blackbox.core.system;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;

/**
 * Runs in the engine's server process. Every other process of the host (the host app itself and
 * each app inside the container) binds to it while it runs, so Android ranks the server as
 * important as its most important client, the standard rule for bound services. Without a client
 * the server becomes a cached process, Android freezes it, and calls into it fail with
 * "FAILED BINDER TRANSACTION". This replaces the always-on daemon notification.
 */
public class ServerKeepAliveService extends Service {
    private final IBinder binder = new Binder();

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }
}
