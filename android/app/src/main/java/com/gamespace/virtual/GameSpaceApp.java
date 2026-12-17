package com.gamespace.virtual;

import android.app.Application;
import android.content.Context;
import android.util.Log;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.configuration.AppLifecycleCallback;
import top.niunaijun.blackbox.app.configuration.ClientConfiguration;

/**
 * Host Application for the BlackBox virtual engine.
 * Initialisation follows the upstream NewBlackbox demo app flow.
 */
public class GameSpaceApp extends Application {
    private static final String TAG = "GameSpaceApp";

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        try {
            BlackBoxCore.get().closeCodeInit();
        } catch (Throwable t) {
            Log.e(TAG, "closeCodeInit failed", t);
        }
        try {
            BlackBoxCore.get().onBeforeMainApplicationAttach(this, base);
        } catch (Throwable t) {
            Log.e(TAG, "onBeforeMainApplicationAttach failed", t);
        }
        try {
            BlackBoxCore.get().doAttachBaseContext(base, new ClientConfiguration() {
                @Override
                public String getHostPackageName() {
                    return base.getPackageName();
                }

                @Override
                public boolean isHideRoot() {
                    return false;
                }

                @Override
                public boolean isEnableDaemonService() {
                    // Same default as upstream demo (preference default = false)
                    return false;
                }

                @Override
                public boolean isUseVpnNetwork() {
                    return false;
                }

                @Override
                public boolean isDisableFlagSecure() {
                    return false;
                }
            });
        } catch (Throwable t) {
            Log.e(TAG, "doAttachBaseContext failed", t);
        }
        try {
            BlackBoxCore.get().addAppLifecycleCallback(new AppLifecycleCallback());
        } catch (Throwable t) {
            Log.e(TAG, "addAppLifecycleCallback failed", t);
        }
        try {
            BlackBoxCore.get().onAfterMainApplicationAttach(this, base);
        } catch (Throwable t) {
            Log.e(TAG, "onAfterMainApplicationAttach failed", t);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        try {
            BlackBoxCore.get().doCreate();
        } catch (Throwable t) {
            Log.e(TAG, "BlackBoxCore.doCreate failed", t);
        }
    }
}
