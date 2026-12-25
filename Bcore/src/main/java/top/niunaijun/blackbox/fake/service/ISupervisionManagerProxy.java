package top.niunaijun.blackbox.fake.service;

import android.os.IBinder;

import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Supervision (parental-controls / supervised-user) service, fully
 * virtualized (mvp37).
 *
 * A virtual profile has no supervised user and no supervision role, so
 * every query answers neutral (not supervised) and every mutation is
 * swallowed -- guests must never read or change the host's real
 * supervision state. Passthrough is not an option: SupervisionService
 * enforceAnyPermission() rejects the host-uid/guest identity with
 * SecurityException "Calling identity is not authorized", and callers
 * do not expect it. GMS AccountIntroActivity.onCreate queries
 * isSupervisionEnabled() uncaught (mvp36 log 21:23:46, ten attempts,
 * ten gms.ui deaths) -- the login page died before PreAddAccount /
 * checkin ever ran, so checkin/android-id never got a chance.
 * Same class of bug as isMainUser (mvp26) / getSeedAccountOptions
 * (mvp28) / isUserOfType (mvp33): privileged identity services must
 * answer for the virtual profile, never passthrough.
 *
 * Service name is Context.SUPERVISION_SERVICE ("supervision"), a
 * hidden API, so the stub class is resolved reflectively like
 * IClipboardProxy. On devices without the service getWho() returns
 * null and injectHook() skips, leaving framework behavior untouched.
 */
public class ISupervisionManagerProxy extends BinderInvocationStub {
    public static final String TAG = "SupDiag";
    private static final String SERVICE_NAME = "supervision";

    private static final Set<String> LOGGED = ConcurrentHashMap.newKeySet();

    public ISupervisionManagerProxy() {
        super(BRServiceManager.get().getService(SERVICE_NAME));
    }

    @Override
    protected Object getWho() {
        try {
            IBinder service = BRServiceManager.get().getService(SERVICE_NAME);
            if (service == null) {
                Slog.w(TAG, "supervision service not found, hook skipped");
                return null;
            }
            Class<?> stub = Class.forName("android.app.supervision.ISupervisionManager$Stub");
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
        Slog.i(TAG, "inject supervision -> virtual (no supervised user)");
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        String name = method.getName();
        // Object / IInterface plumbing must stay consistent.
        if ("asBinder".equals(name)) return this;
        if ("toString".equals(name)) return "ISupervisionManagerProxy(virtual)";
        if ("hashCode".equals(name)) return System.identityHashCode(proxy);
        if ("equals".equals(name)) return proxy == (args != null && args.length > 0 ? args[0] : null);

        Object result = neutralValue(method.getReturnType());
        if (LOGGED.add(name)) {
            Slog.i(TAG, name + " -> " + describe(result) + " (virtual, no supervision)");
        }
        return result;
    }

    private static String describe(Object result) {
        if (result == null) return "null";
        if (result instanceof List) return "[]";
        if (result.getClass().isArray()) return "[]";
        return String.valueOf(result);
    }

    /** Neutral "no supervision" answer for any return type. */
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
