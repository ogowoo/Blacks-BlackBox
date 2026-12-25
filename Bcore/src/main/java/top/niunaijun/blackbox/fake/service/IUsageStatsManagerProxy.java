package top.niunaijun.blackbox.fake.service;

import android.os.IBinder;

import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Usage-stats service, fully virtualized (mvp38).
 *
 * A virtual profile has no usage history of its own, and the host's
 * real usage stats must never leak to guests, so every query answers
 * neutral (no stats, app not inactive, active standby bucket) and
 * every mutation is swallowed. Passthrough is not an option: the real
 * UsageStatsService AppOps-checks GET_USAGE_STATS against the
 * guest package name paired with the host uid and throws
 * SecurityException, uncaught by callers. In the mvp37 log GMS's
 * netscheduler-queue-handler died on isAppInactive() over and over,
 * killing the GMS main process each time -- the same class of bug as
 * supervision (mvp37) / backup (mvp38): privileged identity services
 * must answer for the virtual profile, never passthrough.
 *
 * Service name is Context.USAGE_STATS_SERVICE ("usagestats"); the stub
 * class is resolved reflectively like ISupervisionManagerProxy. On
 * devices without the service getWho() returns null and injectHook()
 * skips.
 */
public class IUsageStatsManagerProxy extends BinderInvocationStub {
    public static final String TAG = "UsageDiag";
    private static final String SERVICE_NAME = "usagestats";

    // UsageStatsManager.STANDBY_BUCKET_ACTIVE
    private static final int STANDBY_BUCKET_ACTIVE = 10;

    private static final Set<String> LOGGED = ConcurrentHashMap.newKeySet();

    public IUsageStatsManagerProxy() {
        super(BRServiceManager.get().getService(SERVICE_NAME));
    }

    @Override
    protected Object getWho() {
        try {
            IBinder service = BRServiceManager.get().getService(SERVICE_NAME);
            if (service == null) {
                Slog.w(TAG, "usagestats service not found, hook skipped");
                return null;
            }
            Class<?> stub = Class.forName("android.app.usage.IUsageStatsManager$Stub");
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
        Slog.i(TAG, "inject usagestats -> virtual (no usage history)");
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        String name = method.getName();
        if ("asBinder".equals(name)) return this;
        if ("toString".equals(name)) return "IUsageStatsManagerProxy(virtual)";
        if ("hashCode".equals(name)) return System.identityHashCode(proxy);
        if ("equals".equals(name)) return proxy == (args != null && args.length > 0 ? args[0] : null);

        Object result;
        if (name.startsWith("getAppStandbyBucket")
                && (method.getReturnType() == int.class
                        || method.getReturnType() == Integer.class)) {
            result = STANDBY_BUCKET_ACTIVE;
        } else {
            result = neutralValue(method.getReturnType());
        }
        if (LOGGED.add(name)) {
            Slog.i(TAG, name + " -> " + describe(result) + " (virtual, no usage history)");
        }
        return result;
    }

    private static String describe(Object result) {
        if (result == null) return "null";
        if (result instanceof List) return "[]";
        if (result.getClass().isArray()) return "[]";
        return String.valueOf(result);
    }

    /** Neutral "no usage history" answer for any return type. */
    static Object neutralValue(Class<?> rt) {
        if (rt == void.class || rt == Void.class) return null;
        if (rt == boolean.class || rt == Boolean.class) return false;
        if (rt == int.class || rt == Integer.class) return 0;
        if (rt == long.class || rt == Long.class) return 0L;
        if (rt == short.class || rt == Short.class) return (short) 0;
        if (rt == byte.class || rt == Byte.class) return (byte) 0;
        if (rt == float.class || rt == Float.class) return 0f;
        if (rt == double.class || rt == Double.class) return 0d;
        if (rt == char.class || rt == Character.class) return '\0';
        if (List.class.isAssignableFrom(rt)) return Collections.emptyList();
        if (Set.class.isAssignableFrom(rt)) return Collections.emptySet();
        if (Map.class.isAssignableFrom(rt)) return Collections.emptyMap();
        if (rt.isArray()) return Array.newInstance(rt.getComponentType(), 0);
        return null;
    }
}
