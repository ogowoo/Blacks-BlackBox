package top.niunaijun.blackbox.fake.service;

import android.content.Intent;
import android.os.IBinder;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Cross-profile apps service, fully virtualized (mvp43).
 *
 * A virtual profile has no managed/work profile to switch to, so
 * every query answers neutral (no target profiles, interaction
 * across profiles not available). Passthrough is not an option: the
 * real CrossProfileAppsServiceImpl.verifyCallingPackage rejects the
 * guest package under the host uid ("Package com.android.vending
 * does not belong to 10619") and Play does not catch it --
 * CrossProfileApps.getTargetUserProfiles() killed the Play main
 * process when Walt opened the account page (11:35 / 11:36:43
 * FATAL in the mvp42 log). Same class as supervision (mvp37) /
 * backup (mvp38): privileged identity services must answer for the
 * virtual profile, never pass through.
 *
 * Service name is Context.CROSS_PROFILE_APPS_SERVICE
 * ("crossprofileapps"); the stub class is resolved reflectively.
 * On devices without the service getWho() returns null and
 * injectHook() skips.
 */
public class ICrossProfileAppsProxy extends BinderInvocationStub {
    public static final String TAG = "CrossProfileDiag";
    private static final String SERVICE_NAME = "crossprofileapps";

    private static final Set<String> LOGGED = ConcurrentHashMap.newKeySet();

    public ICrossProfileAppsProxy() {
        super(BRServiceManager.get().getService(SERVICE_NAME));
    }

    @Override
    protected Object getWho() {
        try {
            IBinder service = BRServiceManager.get().getService(SERVICE_NAME);
            if (service == null) {
                Slog.w(TAG, "crossprofileapps service not found, hook skipped");
                return null;
            }
            Class<?> stub = Class.forName("android.content.pm.ICrossProfileApps$Stub");
            Method asInterface = stub.getMethod("asInterface", IBinder.class);
            return asInterface.invoke(null, service);
        } catch (Throwable t) {
            Slog.w(TAG, "getWho failed: " + t);
            return null;
        }
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(SERVICE_NAME);
        Slog.i(TAG, "inject crossprofileapps -> virtual (no target profiles)");
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        String name = method.getName();
        if ("asBinder".equals(name)) return this;
        if ("toString".equals(name)) return "ICrossProfileAppsProxy(virtual)";
        if ("hashCode".equals(name)) return System.identityHashCode(proxy);
        if ("equals".equals(name)) return proxy == (args != null && args.length > 0 ? args[0] : null);

        Object result;
        Class<?> rt = method.getReturnType();
        if (List.class.isAssignableFrom(rt)) {
            result = Collections.emptyList();
        } else if (rt == CharSequence.class || rt == String.class) {
            result = "";
        } else if (Intent.class.isAssignableFrom(rt)) {
            result = new Intent();
        } else {
            result = VirtualPackageInstaller.neutralValue(rt);
        }
        if (LOGGED.add(name)) {
            Slog.i(TAG, name + " -> neutral (virtual, no cross profile)");
        }
        return result;
    }
}
