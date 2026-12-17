package top.niunaijun.blackbox.fake.service;

import java.lang.reflect.Method;

import black.android.app.BRISearchManagerStub;
import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;

/**
 * Android's search service looks an activity up by its component to read its search setup.
 * An app's own activities are unknown to Android in the container, and the service fails
 * with a NullPointerException that crashes the app. Apps in the container have no
 * system search setup, so the answer is "none".
 */
public class ISearchManagerProxy extends BinderInvocationStub {

    public ISearchManagerProxy() {
        super(BRServiceManager.get().getService("search"));
    }

    @Override
    protected Object getWho() {
        return BRISearchManagerStub.get().asInterface(BRServiceManager.get().getService("search"));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService("search");
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @ProxyMethod("getSearchableInfo")
    public static class GetSearchableInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return null;
        }
    }
}
