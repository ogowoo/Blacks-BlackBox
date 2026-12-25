package top.niunaijun.blackbox.fake.service;

import android.content.Context;
import android.content.pm.PackageManager;

import java.lang.reflect.Array;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Collections;

import black.android.net.BRIConnectivityManagerStub;
import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.ScanClass;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethods;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.AttributionSourceUtils;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Connectivity passthrough (mvp30 rewrite).
 *
 * History: this proxy used to fabricate/tamper results -- fake Network(1)
 * when getActiveNetwork returned null or threw, addCapability(INTERNET/
 * VALIDATED) injected into real NetworkCapabilities, fake LinkProperties
 * with 8.8.8.8 DNS, getDnsServers hardcoded to 8.8.8.8,
 * getPrivateDnsServerName/isPrivateDnsActive hardcoded null/false,
 * NetworkInfo forced CONNECTED, and most hooks never sanitized the
 * calling package / AttributionSource, so on Android 17 (signatures
 * carrying callingPackage/AttributionSource) the real ConnectivityService
 * checkPackage() rejected the guest package under the host uid and the
 * hook catch blocks masked the rejection with the fabricated objects.
 * Chromium/GMS then bound DNS/sockets to a nonexistent netId or judged
 * the network unusable: Via ERR_CACHE_MISS, GMS auth ErrorActivity.
 *
 * Rules now:
 *  - invoke() sanitizes every call (guest package strings -> host package,
 *    AttributionSource -> consistent (hostUid, hostPkg)) before dispatch,
 *    covering hooked and unhooked AIDL methods alike (getDefaultProxy,
 *    getGlobalProxy, *ForNetwork, ...).
 *  - Hooks return the real result untouched (null/empty stays null/empty:
 *    that is the honest "no network" answer apps already handle).
 *  - Only when the real call throws do hooks fall back, and the fallback
 *    is the neutral value (null / empty / false / 0), never a fabricated
 *    Network/caps/LinkProperties -- a fake netId poisons DNS and socket
 *    binding worse than reporting offline.
 *  - Every call is logged under NetDiag (method, pre-sanitize args,
 *    result summary or exception) so one logcat settles where it breaks.
 */
@ScanClass(VpnCommonProxy.class)
public class IConnectivityManagerProxy extends BinderInvocationStub {
    public static final String TAG = "IConnectivityManagerProxy";

    public IConnectivityManagerProxy() {
        super(BRServiceManager.get().getService(Context.CONNECTIVITY_SERVICE));
    }

    @Override
    protected Object getWho() {
        return BRIConnectivityManagerStub.get().asInterface(BRServiceManager.get().getService(Context.CONNECTIVITY_SERVICE));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.CONNECTIVITY_SERVICE);
        // One-line environment check for the next logcat: if the host itself
        // lacks INTERNET/ACCESS_NETWORK_STATE (or MIUI traffic control
        // blocks the host uid), no guest-side fix can create connectivity.
        try {
            Context ctx = BlackBoxCore.getContext();
            int internet = ctx.checkSelfPermission(android.Manifest.permission.INTERNET);
            int netState = ctx.checkSelfPermission(android.Manifest.permission.ACCESS_NETWORK_STATE);
            Slog.i("NetDiag", "inject guestPkg=" + top.niunaijun.blackbox.app.BActivityThread.getAppPackageName()
                    + " hostPkg=" + BlackBoxCore.getHostPkg()
                    + " hostUid=" + BlackBoxCore.getHostUid()
                    + " INTERNET=" + (internet == PackageManager.PERMISSION_GRANTED ? "granted" : "DENIED")
                    + " ACCESS_NETWORK_STATE=" + (netState == PackageManager.PERMISSION_GRANTED ? "granted" : "DENIED"));
        } catch (Throwable t) {
            Slog.w("NetDiag", "inject permission check failed: " + t);
        }
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    // mvp31: NetDiag dedupe. mvp30 logged args+result for every call;
    // Gaode alone polled getActiveNetworkInfo 229x in 16s and logcat
    // dropped lines (args lines for the polled methods never landed),
    // which is exactly the evidence we need intact. Log a call when
    // its (method,result) summary changes, always log registration
    // calls and exceptions, and count suppressed repeats.
    private static final java.util.concurrent.ConcurrentHashMap<String, String> LAST_DIAG =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.ConcurrentHashMap<String, Integer> SUPPRESSED =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static boolean isRegistration(String name) {
        return name.startsWith("register") || name.startsWith("unregister")
                || name.startsWith("request") || name.startsWith("listen")
                || name.startsWith("release") || name.startsWith("pendingIntent")
                || name.startsWith("report") || name.contains("DefaultNetworkActiveListener");
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        // Sanitize before dispatch so hooked methods (which bypass
        // ClassInvocationStub's passthrough AttributionSource fix) and
        // unhooked methods both present a consistent host identity.
        String argsDiag = describeArgs(args);
        sanitizeCallingPackage(method.getName(), args);
        try {
            Object result = super.invoke(proxy, method, args);
            String summary = summarize(result);
            if (isRegistration(method.getName())) {
                Slog.i("NetDiag", method.getName() + " args: " + argsDiag + " -> " + summary);
            } else {
                String prev = LAST_DIAG.put(method.getName(), summary);
                if (!summary.equals(prev)) {
                    Integer sup = SUPPRESSED.remove(method.getName());
                    Slog.i("NetDiag", method.getName() + " args: " + argsDiag + " -> " + summary
                            + (sup != null && sup > 0 ? " (suppressed x" + sup + ")" : ""));
                } else {
                    SUPPRESSED.merge(method.getName(), 1, Integer::sum);
                }
            }
            return result;
        } catch (Throwable t) {
            Slog.w("NetDiag", method.getName() + " args: " + argsDiag + " THREW " + t);
            throw t;
        }
    }

    private static String describeArgs(Object[] args) {
        if (args == null) return "[]";
        StringBuilder diag = new StringBuilder();
        for (Object a : args) {
            diag.append(a == null ? "null" : a.getClass().getSimpleName());
            if (a instanceof String) diag.append('(').append(a).append(')');
            diag.append(' ');
        }
        return diag.toString();
    }

    // Real ConnectivityService checkPackage()s the calling package name
    // (String arg and/or AttributionSource) against the Binder uid, which
    // is the host uid. Guest package names therefore get rejected with
    // "Package <guest> does not belong to <hostUid>" -- GMS
    // registerNetworkCallback -> listenForNetwork crashed this way and
    // the auth flow showed its network ErrorActivity. Present the host
    // package consistently, like other external-service passthroughs.
    // replaceAllAppPkg only rewrites strings that are installed guest
    // packages, so non-package String args are untouched.
    static void sanitizeCallingPackage(String methodName, Object[] args) {
        if (args == null) return;
        MethodParameterUtils.replaceAllAppPkg(args);
        AttributionSourceUtils.fixAttributionSourceInArgs(args);
    }

    static String summarize(Object result) {
        if (result == null) return "null";
        try {
            if (result.getClass().isArray()) {
                int len = Array.getLength(result);
                StringBuilder sb = new StringBuilder("array[").append(len).append(']');
                for (int i = 0; i < Math.min(len, 4); i++) {
                    sb.append(' ').append(String.valueOf(Array.get(result, i)));
                }
                return truncate(sb.toString());
            }
            return truncate(result.getClass().getSimpleName() + "(" + result + ")");
        } catch (Throwable t) {
            return result.getClass().getSimpleName() + "(summarize failed)";
        }
    }

    private static String truncate(String s) {
        return s.length() > 320 ? s.substring(0, 320) + "..." : s;
    }

    /** Real call, untouched result; neutral fallback only on exception. */
    static Object passthrough(Object who, Method method, Object[] args) {
        try {
            return method.invoke(who, args);
        } catch (InvocationTargetException e) {
            Slog.w("NetDiag", method.getName() + " real call threw " + e.getCause()
                    + ", neutral fallback");
            return neutralFallback(method);
        } catch (Throwable t) {
            Slog.w("NetDiag", method.getName() + " invoke failed " + t
                    + ", neutral fallback");
            return neutralFallback(method);
        }
    }

    static Object neutralFallback(Method method) {
        Class<?> rt = method.getReturnType();
        if (rt == boolean.class) return false;
        if (rt == int.class || rt == short.class || rt == byte.class) return 0;
        if (rt == long.class) return 0L;
        if (rt.isArray()) return Array.newInstance(rt.getComponentType(), 0);
        if (java.util.List.class.isAssignableFrom(rt)) return Collections.emptyList();
        return null;
    }

    // ---- Query methods: real result or neutral fallback, never fabricated.

    @ProxyMethods({"getNetworkInfo", "getNetworkInfoForNetwork",
            "getActiveNetworkInfo", "getActiveNetworkInfoForUid",
            "getActiveNetwork", "getActiveNetworkForUid", "getNetworkForType",
            "getNetworkCapabilities", "getNetworkCapabilitiesForNetwork",
            "getLinkProperties", "getLinkPropertiesForNetwork",
            "getPrivateDnsServerName", "getDnsServers",
            "getDefaultProxy", "getGlobalProxy", "getProxyForNetwork",
            "getCaptivePortalServerUrl"})
    public static class QueryPassthrough extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return passthrough(who, method, args);
        }
    }

    @ProxyMethods({"getAllNetworkInfo", "getAllNetworks", "getDefaultNetworks"})
    public static class ArrayQueryPassthrough extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return passthrough(who, method, args);
        }
    }

    @ProxyMethods({"isPrivateDnsActive", "isNetworkValidated",
            "isActiveNetworkMetered", "isNetworkSupported"})
    public static class BooleanQueryPassthrough extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return passthrough(who, method, args);
        }
    }

    // ---- Registration / request methods: exceptions propagate (invoke
    // logs them under NetDiag). Swallowing them into a null/0 return
    // breaks framework callers that dereference the result
    // (ConnectivityManager.sendRequestForNetwork expects the
    // NetworkRequest listenForNetwork returns); with sanitize in invoke
    // the checkPackage rejection that used to crash GMS should not recur,
    // and if it does the stack + NetDiag line identify it directly.

    @ProxyMethods({"requestNetwork", "listenForNetwork",
            "registerNetworkCallback", "registerDefaultNetworkCallback",
            "unregisterNetworkCallback", "releaseNetworkRequest",
            "pendingIntentForRequest", "reportNetworkConnectivity",
            "addDefaultNetworkActiveListener",
            "removeDefaultNetworkActiveListener"})
    public static class RegistrationPassthrough extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(who, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }
    }
}
