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
 * Backup service, fully virtualized (mvp38).
 *
 * A virtual profile has no backup transport and no backup state, so
 * every query answers neutral (backup inactive/disabled, no transport)
 * and every mutation is swallowed -- guests must never read or change
 * the host's real backup state. Passthrough is not an option: the real
 * BackupManagerService enforces android.permission.BACKUP against the
 * host uid and throws SecurityException, and callers do not expect it.
 * GMS GoogleServicesActivity (POST_ADD_ACCOUNT) calls
 * BackupManager.isBackupServiceActive() uncaught in onCreate; the
 * client-side permission pre-check is answered by the virtual-system
 * signature grant (GuestPermissionUtils, mvp38), and this proxy keeps
 * the binder call itself from reaching the real service. In the
 * mvp37 log the account was already written
 * (addAccountExplicitlyWithVisibility 22:08:47.813) and then
 * GoogleServicesActivity died on BACKUP, so Play received
 * RESULT_CANCELED and stayed on the login button despite the account
 * existing in the container account store.
 *
 * Service name is Context.BACKUP_SERVICE ("backup"); the stub class is
 * resolved reflectively like ISupervisionManagerProxy. On devices
 * without the service getWho() returns null and injectHook() skips.
 */
public class IBackupManagerProxy extends BinderInvocationStub {
    public static final String TAG = "BackupDiag";
    private static final String SERVICE_NAME = "backup";

    private static final Set<String> LOGGED = ConcurrentHashMap.newKeySet();

    public IBackupManagerProxy() {
        super(BRServiceManager.get().getService(SERVICE_NAME));
    }

    @Override
    protected Object getWho() {
        try {
            IBinder service = BRServiceManager.get().getService(SERVICE_NAME);
            if (service == null) {
                Slog.w(TAG, "backup service not found, hook skipped");
                return null;
            }
            Class<?> stub = Class.forName("android.app.backup.IBackupManager$Stub");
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
        Slog.i(TAG, "inject backup -> virtual (no backup transport)");
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        String name = method.getName();
        if ("asBinder".equals(name)) return this;
        if ("toString".equals(name)) return "IBackupManagerProxy(virtual)";
        if ("hashCode".equals(name)) return System.identityHashCode(proxy);
        if ("equals".equals(name)) return proxy == (args != null && args.length > 0 ? args[0] : null);

        Object result = neutralValue(method.getReturnType());
        if (LOGGED.add(name)) {
            Slog.i(TAG, name + " -> " + describe(result) + " (virtual, no backup)");
        }
        return result;
    }

    private static String describe(Object result) {
        if (result == null) return "null";
        if (result instanceof List) return "[]";
        if (result.getClass().isArray()) return "[]";
        return String.valueOf(result);
    }

    /** Neutral "no backup" answer for any return type. */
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
