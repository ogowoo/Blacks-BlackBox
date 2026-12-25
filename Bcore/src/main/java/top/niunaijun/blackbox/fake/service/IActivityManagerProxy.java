package top.niunaijun.blackbox.fake.service;

import android.Manifest;
import android.app.ActivityManager;
import android.app.IServiceConnection;
import android.content.ComponentName;
import android.content.Context;
import android.content.IIntentReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.os.IBinder;
import android.os.IInterface;
import android.text.TextUtils;
import android.util.Log;

import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Objects;

import black.android.app.BRActivityManagerNative;
import black.android.app.BRActivityManagerOreo;
import black.android.app.BRIActivityManagerContentProviderHolder;
import black.android.app.BRLoadedApkReceiverDispatcher;
import black.android.app.BRLoadedApkReceiverDispatcherInnerReceiver;
import black.android.app.BRLoadedApkServiceDispatcher;
import black.android.app.BRLoadedApkServiceDispatcherInnerConnection;
import black.android.content.BRContentProviderHolderOreo;
import black.android.content.BRContentProviderNative;
import black.android.content.pm.BRUserInfo;
import black.android.util.BRSingleton;
import top.niunaijun.blackbox.fake.device.DeviceSpoofManager;
import top.niunaijun.blackbox.fake.device.DeviceSpoofProfile;
import top.niunaijun.blackbox.fake.device.VirtualParamsManager;
import top.niunaijun.blackbox.fake.frameworks.BLocationManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.core.env.AppSystemEnv;
import top.niunaijun.blackbox.core.env.SamsungHealthCompat;
import top.niunaijun.blackbox.entity.AppConfig;
import top.niunaijun.blackbox.entity.am.RunningAppProcessInfo;
import top.niunaijun.blackbox.entity.am.RunningServiceInfo;
import top.niunaijun.blackbox.fake.delegate.ContentProviderDelegate;
import top.niunaijun.blackbox.fake.delegate.InnerReceiverDelegate;
import top.niunaijun.blackbox.fake.delegate.ServiceConnectionDelegate;
import top.niunaijun.blackbox.fake.frameworks.BActivityManager;
import top.niunaijun.blackbox.fake.frameworks.BPackageManager;
import top.niunaijun.blackbox.fake.hook.ClassInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.fake.hook.ProxyMethods;
import top.niunaijun.blackbox.fake.hook.ScanClass;
import top.niunaijun.blackbox.fake.service.base.PkgMethodProxy;
import top.niunaijun.blackbox.fake.service.context.providers.ContentProviderStub;
import top.niunaijun.blackbox.fake.service.context.providers.VirtualMediaProviderStub;
import top.niunaijun.blackbox.media.BlackBoxMediaContract;
import top.niunaijun.blackbox.proxy.ProxyBroadcastReceiver;
import top.niunaijun.blackbox.proxy.ProxyManifest;
import top.niunaijun.blackbox.utils.IntentSanitizer;
import top.niunaijun.blackbox.proxy.record.ProxyBroadcastRecord;
import top.niunaijun.blackbox.proxy.record.ProxyPendingRecord;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.GuestPermissionUtils;
import top.niunaijun.blackbox.utils.Reflector;
import top.niunaijun.blackbox.utils.compat.ActivityManagerCompat;
import top.niunaijun.blackbox.utils.compat.BuildCompat;
import top.niunaijun.blackbox.utils.compat.ParceledListSliceCompat;
import top.niunaijun.blackbox.utils.compat.TaskDescriptionCompat;
import top.niunaijun.blackbox.utils.Slog;

import static android.content.Context.RECEIVER_EXPORTED;
import static android.content.Context.RECEIVER_NOT_EXPORTED;
import static android.content.pm.PackageManager.GET_META_DATA;
import static android.content.pm.PackageManager.PERMISSION_GRANTED;


@ScanClass(ActivityManagerCommonProxy.class)
public class IActivityManagerProxy extends ClassInvocationStub {
    public static final String TAG = "ActivityManagerStub";

    private static final String PKG_SAMSUNG_HEALTH = "com.sec.android.app.shealth";
    private static final String PKG_SAMSUNG_ACCOUNT = "com.osp.app.signin";
    private static final String AUTH_SAMSUNG_ACCOUNT_MANAGER_PROVIDER = "com.samsung.android.samsungaccount.accountmanagerprovider";

    @Override
    protected Object getWho() {
        Object iActivityManager = null;
        if (BuildCompat.isOreo()) {
            iActivityManager = BRActivityManagerOreo.get().IActivityManagerSingleton();
        } else if (BuildCompat.isL()) {
            iActivityManager = BRActivityManagerNative.get().gDefault();
        }
        return BRSingleton.get(iActivityManager).get();
    }

    @Override
    protected void inject(Object base, Object proxy) {
        Object iActivityManager = null;
        if (BuildCompat.isOreo()) {
            iActivityManager = BRActivityManagerOreo.get().IActivityManagerSingleton();
        } else if (BuildCompat.isL()) {
            iActivityManager = BRActivityManagerNative.get().gDefault();
        }
        BRSingleton.get(iActivityManager)._set_mInstance(proxy);
    }

    @Override
    public boolean isBadEnv() {
        return getProxyInvocation() != getWho();
    }

    @Override
    protected void onBindMethod() {
        super.onBindMethod();
        addMethodHook(new PkgMethodProxy("getAppStartMode"));
        addMethodHook(new PkgMethodProxy("setAppLockedVerifying"));
        addMethodHook(new PkgMethodProxy("reportJunkFromApp"));
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        try {
            return super.invoke(proxy, method, args);
        } catch (SecurityException e) {
            
            String methodName = method.getName();
            Slog.w(TAG, "ActivityManager invoke: SecurityException in " + methodName + ", returning safe default", e);

            // mvp33: never return null for a primitive return type -- the
            // framework unboxes it and the guest dies with NPE
            // (ActivityManager.getUidImportance -> getUidProcessState
            // returned null here and killed GMS location, mvp32 log
            // 15:40:37.805).
            Class<?> rt = method.getReturnType();
            if (rt == boolean.class) return false;
            if (rt == int.class || rt == short.class || rt == byte.class) return 0;
            if (rt == long.class) return 0L;
            if (rt == float.class) return 0f;
            if (rt == double.class) return 0d;
            if (rt == char.class) return (char) 0;

            
            if (methodName.startsWith("set") || methodName.startsWith("update")) {
                return null; 
            } else if (methodName.startsWith("get") || methodName.startsWith("query")) {
                return null; 
            } else if (methodName.startsWith("start") || methodName.startsWith("bind")) {
                return false; 
            } else if (methodName.startsWith("stop") || methodName.startsWith("unbind")) {
                return true; 
            } else {
                return null; 
            }
        } catch (Exception e) {
            Slog.e(TAG, "ActivityManager invoke: Unexpected error in " + method.getName(), e);
            return super.invoke(proxy, method, args);
        }
    }

    // mvp34 CheckinDiag: service/provider routing decisions for the
    // Google components (and any unresolved guest component) are logged
    // so a checkin stall shows exactly where the intent/provider went:
    // virtual delivery, host passthrough, or swallowed.
    static boolean isDiagIntent(Intent intent) {
        if (intent == null) return false;
        StringBuilder sb = new StringBuilder();
        if (intent.getComponent() != null) sb.append(intent.getComponent().flattenToString());
        if (intent.getPackage() != null) sb.append(' ').append(intent.getPackage());
        if (intent.getAction() != null) sb.append(' ').append(intent.getAction());
        String v = sb.toString();
        return v.contains("com.google.android.gms")
                || v.contains("com.google.android.gsf")
                || v.contains("com.android.vending")
                || v.contains("chimera")
                || v.contains("checkin")
                || v.contains("Checkin");
    }

    static String describeIntent(Intent intent) {
        if (intent == null) return "null";
        return "cmp=" + (intent.getComponent() != null
                        ? intent.getComponent().flattenToString() : "-")
                + " pkg=" + intent.getPackage()
                + " act=" + intent.getAction();
    }

    static boolean isGuestInstalled(String pkg) {
        if (pkg == null) return false;
        try {
            return BlackBoxCore.get().isInstalled(pkg, BActivityThread.getUserId());
        } catch (Throwable ignored) {
            return false;
        }
    }

    // Explicit-component service intents to a disabled component: chimera
    // services are commonly manifest-disabled and enabled dynamically;
    // if the enabled-setting did not land in the container PM,
    // resolveService(flags=0) returns null and the old code passed the
    // intent to the real AMS, silently starting the HOST copy of the
    // service (e.g. host GMS IntentOperation) while the container
    // caller waits forever -- the checkin 10s timeout shape. Retry with
    // MATCH_DISABLED_* for explicit components and deliver virtually.
    static ResolveInfo resolveServiceWithDisabledFallback(Intent intent, String resolvedType, int userId) {
        ResolveInfo ri = BlackBoxCore.getBPackageManager()
                .resolveService(intent, 0, resolvedType, userId);
        if (ri == null && intent != null && intent.getComponent() != null) {
            ri = BlackBoxCore.getBPackageManager().resolveService(intent,
                    PackageManager.MATCH_DISABLED_COMPONENTS
                            | PackageManager.MATCH_DISABLED_UNTIL_USED_COMPONENTS,
                    resolvedType, userId);
            if (ri != null) {
                Log.i("CheckinDiag", "resolveService disabled-fallback hit "
                        + describeIntent(intent) + " -> "
                        + ri.serviceInfo.packageName + "/" + ri.serviceInfo.name
                        + " enabled=" + ri.serviceInfo.enabled);
            }
        }
        return ri;
    }

    @ProxyMethod("getContentProvider")
    public static class GetContentProvider extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int authIndex = getAuthIndex();
            Object auth = args[authIndex];
            Object content = null;

            if (auth instanceof String) {
                if (ProxyManifest.isProxy((String) auth)) {
                    return method.invoke(who, args);
                }

                if (BuildCompat.isQ()) {
                    args[1] = BlackBoxCore.getHostPkg();
                }

                if ("media".equals(auth)) {
                    args[authIndex] = ProxyManifest.getMediaProviderAuthority();
                    content = method.invoke(who, args);
                    if (content != null) {
                        ProviderInfo providerInfo = BlackBoxCore.getPackageManager()
                                .resolveContentProvider(ProxyManifest.getMediaProviderAuthority(), GET_META_DATA);
                        if (providerInfo != null) {
                            providerInfo = new ProviderInfo(providerInfo);
                            providerInfo.authority = BlackBoxMediaContract.PUBLIC_AUTHORITY;
                            Reflector.with(content).field("info").set(providerInfo);
                        }

                        IInterface provider = BuildCompat.isOreo()
                                ? BRContentProviderHolderOreo.get(content).provider()
                                : BRIActivityManagerContentProviderHolder.get(content).provider();
                        if (provider != null) {
                            IInterface wrapped = new VirtualMediaProviderStub().wrapper(provider, BlackBoxCore.getHostPkg());
                            if (BuildCompat.isOreo()) {
                                BRContentProviderHolderOreo.get(content)._set_provider(wrapped);
                            } else {
                                BRIActivityManagerContentProviderHolder.get(content)._set_provider(wrapped);
                            }
                        }
                    }
                    return content;
                }

                ProviderInfo openHostProviderInfo = BlackBoxCore.getPackageManager()
                        .resolveContentProvider((String) auth, GET_META_DATA);
                if (openHostProviderInfo != null
                        && AppSystemEnv.isOpenPackage(openHostProviderInfo.packageName)) {
                    // Default Samsung Health behavior should not use the phone's Samsung Account
                    // app/provider. Allow it only when the per-app fallback toggle is enabled.
                    try {
                        String callerPackage = BActivityThread.getAppPackageName();
                        if (PKG_SAMSUNG_HEALTH.equals(callerPackage)
                                && AUTH_SAMSUNG_ACCOUNT_MANAGER_PROVIDER.equals(auth)
                                && PKG_SAMSUNG_ACCOUNT.equals(openHostProviderInfo.packageName)
                                && !SamsungHealthCompat.isHostSamsungAccountFallbackEnabled(BActivityThread.getUserId(), callerPackage)) {
                            Slog.w(TAG, "Blocked open host provider for Samsung Health (fallback disabled): "
                                    + auth + " -> " + openHostProviderInfo.packageName);
                            return null;
                        }
                    } catch (Throwable ignored) {
                    }

                    content = method.invoke(who, args);
                    if (content != null) {
                        ContentProviderDelegate.update(content, (String) auth);
                    }
                    Slog.d(TAG, "Passing through open host provider: " + auth
                            + " -> " + openHostProviderInfo.packageName);
                    return content;
                }

                // GMS authorities pass through to the HOST provider only
                // when the component is not cloned into this profile.
                // Once cloned, routing to the host provider both bypasses
                // the container copy and trips host permission checks
                // (AppDoctorProvider requires INTERNAL_BROADCAST, denied
                // for the container uid; mvp23). Cloned components serve
                // their own providers via the virtual path below.
                boolean gmsAuth = ((String) auth).contains("com.google.android.gms")
                        || ((String) auth).contains("com.android.vending")
                        || ((String) auth).contains("com.google.android.gsf");
                boolean gmsCloned = gmsAuth && (BlackBoxCore.get().isInstalled(
                                "com.google.android.gms", BActivityThread.getUserId())
                        || BlackBoxCore.get().isInstalled(
                                "com.android.vending", BActivityThread.getUserId())
                        || BlackBoxCore.get().isInstalled(
                                "com.google.android.gsf", BActivityThread.getUserId()));
                if (auth.equals("settings")
                        || auth.equals("media")
                        || auth.equals("telephony")
                        || (gmsAuth && !gmsCloned)
                        || auth.equals("com.huawei.android.launcher.settings")
                        || auth.equals("com.hihonor.android.launcher.settings")) {
                    content = method.invoke(who, args);
                    ContentProviderDelegate.update(content, (String) auth);
                    return content;
                } else {
                    

                    ProviderInfo providerInfo = BlackBoxCore.getBPackageManager()
                            .resolveContentProvider(
                                    (String) auth, GET_META_DATA, BActivityThread.getUserId());
                    if (providerInfo == null) {
                        // mvp34: a Google authority whose component is
                        // not cloned into this profile (e.g.
                        // com.google.android.gsf.gservices when GSF was
                        // not cloned) used to return null here, so every
                        // gservices read failed and android_id stayed 0
                        // (Finsky "Unexpected android-id = 0"). The host
                        // provider is the only copy that exists; pass
                        // through to it instead of pretending the
                        // provider does not exist. Cloned components
                        // still serve their own providers virtually.
                        if (gmsAuth) {
                            Log.i("CheckinDiag", "getContentProvider auth=" + auth
                                    + " no virtual provider, host passthrough"
                                    + " caller=" + BActivityThread.getAppPackageName());
                            content = method.invoke(who, args);
                            if (content != null) {
                                ContentProviderDelegate.update(content, (String) auth);
                            }
                            return content;
                        }
                        Log.i("CheckinDiag", "getContentProvider auth=" + auth
                                + " unresolved, returning null caller="
                                + BActivityThread.getAppPackageName());
                        return null;
                    }

                    
                    IBinder providerBinder = null;
                    if (BActivityThread.getAppPid() != -1) {
                        AppConfig appConfig = BlackBoxCore.getBActivityManager()
                                .initProcess(
                                        providerInfo.packageName,
                                        providerInfo.processName,
                                        BActivityThread.getUserId());
                        // mvp34: same-process providers used to skip the
                        // acquire and then return null below (provider
                        // in the caller's own process == does not
                        // exist). Acquire unconditionally; the engine
                        // returns the existing process record and the
                        // provider binder is installed via its
                        // bActivityThread like the cross-process case.
                        boolean sameProcess = appConfig.bpid == BActivityThread.getAppPid();
                        providerBinder = BlackBoxCore.getBActivityManager()
                                .acquireContentProviderClient(providerInfo);
                        if (isDiagIntent(new Intent().setPackage(providerInfo.packageName))
                                || ((String) auth).contains("gsf")
                                || ((String) auth).contains("gms")) {
                            Log.i("CheckinDiag", "getContentProvider auth=" + auth
                                    + " virtual provider=" + providerInfo.packageName
                                    + "/" + providerInfo.name
                                    + " process=" + providerInfo.processName
                                    + " sameProcess=" + sameProcess
                                    + " binder=" + (providerBinder != null)
                                    + " caller=" + BActivityThread.getAppPackageName());
                        }
                        args[authIndex] = ProxyManifest.getProxyAuthorities(appConfig.bpid);
                        args[getUserIndex()] = BlackBoxCore.getHostUserId();
                    }
                    if (providerBinder == null)
                        return null;

                    content = method.invoke(who, args);
                    Reflector.with(content).field("info").set(providerInfo);
                    Reflector.with(content)
                            .field("provider")
                            .set(
                                    new ContentProviderStub()
                                            .setAuthority((String) auth)
                                            .wrapper(
                                                    BRContentProviderNative.get().asInterface(providerBinder),
                                                    providerInfo.packageName, false));
                }

                return content;
            }
            return method.invoke(who, args);
        }

        protected int getAuthIndex() {
            
            if (BuildCompat.isQ()) {
                return 2;
            } else {
                return 1;
            }
        }

        protected int getUserIndex() {
            return getAuthIndex() + 1;
        }
    }

    // mvp33: ActivityManager.getUidImportance(uid) unboxes this int.
    // Passthrough for a guest/virtual uid throws SecurityException in
    // the real AMS (or returns a state for the wrong identity) and the
    // invoke() catch used to hand back null -> NPE killed the GMS
    // location service thread (mvp32 log 15:40:37.805). Answer for
    // self/virtual uids from virtual semantics; real uids pass through
    // with the calling package sanitized; never return null.
    @ProxyMethod("getUidProcessState")
    public static class GetUidProcessState extends MethodHook {
        // ActivityManager.PROCESS_STATE_TOP / PROCESS_STATE_NONEXISTENT
        private static final int PROCESS_STATE_TOP = 2;
        private static final int PROCESS_STATE_NONEXISTENT = 19;

        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            int uid = args != null && args.length > 0 && args[0] instanceof Integer
                    ? (Integer) args[0] : -1;
            if (uid == BActivityThread.getBUid()
                    || uid == BActivityThread.getCallingBUid()
                    || uid == BlackBoxCore.getHostUid()
                    || uid == android.os.Process.myUid()) {
                return PROCESS_STATE_TOP;
            }
            try {
                MethodParameterUtils.replaceAllAppPkg(args);
                Object result = method.invoke(who, args);
                return result != null ? result : PROCESS_STATE_NONEXISTENT;
            } catch (Throwable t) {
                Slog.w(TAG, "getUidProcessState uid=" + uid + " real call failed: " + t);
                return PROCESS_STATE_NONEXISTENT;
            }
        }
    }

    @ProxyMethod("isBackgroundRestricted")
    public static class IsBackgroundRestricted extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                if (args != null) {
                    for (int i = 0; i < args.length; i++) {
                        if (args[i] instanceof String) {
                            String pkg = (String) args[i];
                            String hostPkg = BlackBoxCore.getHostPkg();
                            String vPkg = BActivityThread.getAppPackageName();
                            if (!TextUtils.isEmpty(pkg)
                                    && !TextUtils.isEmpty(hostPkg)
                                    && Objects.equals(pkg, vPkg)
                                    && !Objects.equals(pkg, hostPkg)) {
                                args[i] = hostPkg;
                            }
                            break;
                        }
                    }
                }
                return method.invoke(who, args);
            } catch (Throwable e) {
                Throwable cause = e.getCause() != null ? e.getCause() : e;
                if (cause instanceof IllegalArgumentException) {
                    String msg = cause.getMessage();
                    if (msg != null && msg.contains("cannot query restriction state")) {
                        Slog.w(TAG, "UID/package mismatch in isBackgroundRestricted, returning false: " + msg);
                        return false;
                    }
                }
                throw e;
            }
        }
    }

    @ProxyMethod("startService")
    public static class StartService extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Intent intent = (Intent) args[1];
            String resolvedType = (String) args[2];
            ResolveInfo resolveInfo = resolveServiceWithDisabledFallback(
                    intent, resolvedType, BActivityThread.getUserId());
            if (resolveInfo == null) {
                String compPkg = intent != null && intent.getComponent() != null
                        ? intent.getComponent().getPackageName() : null;
                if (isGuestInstalled(compPkg)) {
                    // mvp34: never hand a guest-owned package's service
                    // to the real AMS -- that starts the HOST copy
                    // (host GMS checkin operation) and the container
                    // caller waits for a result that can never arrive.
                    Log.w("CheckinDiag", "startService unresolved guest component, "
                            + "NOT passing to host AMS: " + describeIntent(intent)
                            + " caller=" + BActivityThread.getAppPackageName());
                    return null;
                }
                if (isDiagIntent(intent)) {
                    Log.i("CheckinDiag", "startService unresolved, host passthrough: "
                            + describeIntent(intent)
                            + " caller=" + BActivityThread.getAppPackageName());
                }
                return method.invoke(who, args);
            }
            if (isDiagIntent(intent)) {
                Log.i("CheckinDiag", "startService virtual: " + describeIntent(intent)
                        + " -> " + resolveInfo.serviceInfo.packageName
                        + "/" + resolveInfo.serviceInfo.name
                        + " process=" + resolveInfo.serviceInfo.processName
                        + " caller=" + BActivityThread.getAppPackageName()
                        + " extrasKeys=" + IntentSanitizer.describeExtrasKeys(intent));
            }

            int requireForegroundIndex = getRequireForeground();
            boolean requireForeground = false;
            if (requireForegroundIndex != -1) {
                requireForeground = (boolean) args[requireForegroundIndex];
            }
            return BlackBoxCore.getBActivityManager().startService(intent, resolvedType, requireForeground, BActivityThread.getUserId());
        }

        public int getRequireForeground() {
            if (BuildCompat.isOreo()) {
                return 3;
            }
            return -1;
        }
    }

    @ProxyMethod("stopService")
    public static class StopService extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                Intent intent = (Intent) args[1];
                String resolvedType = (String) args[2];
                
                                        
                        if (intent != null && intent.getComponent() != null) {
                            String servicePackage = intent.getComponent().getPackageName();
                            String currentPackage = BActivityThread.getAppPackageName();

                            
                            if (!servicePackage.equals(currentPackage)) {
                                Slog.w(TAG, "StopService: Attempting to stop service from different package: " +
                                        servicePackage + " (current: " + currentPackage + "), returning false");
                                return false;
                            }
                        }
                
                return BlackBoxCore.getBActivityManager().stopService(intent, resolvedType, BActivityThread.getUserId());
            } catch (SecurityException e) {
                Slog.w(TAG, "StopService: SecurityException caught, returning false", e);
                return false;
            } catch (Exception e) {
                Slog.e(TAG, "StopService: Error stopping service", e);
                return false;
            }
        }
    }

    @ProxyMethod("stopServiceToken")
    public static class StopServiceToken extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                ComponentName componentName = (ComponentName) args[0];
                IBinder token = (IBinder) args[1];
                // mvp35: stopSelf(startId) carries the startId in args[2];
                // dropping it made every stop unconditional (see
                // ActiveServices.stopServiceToken). -1 = stopSelf().
                int startId = args.length > 2 && args[2] instanceof Integer
                        ? (Integer) args[2] : -1;
                Log.i("CheckinDiag", "stopServiceToken " + componentName
                        + " startId=" + startId
                        + " caller=" + BActivityThread.getAppPackageName());
                
                                        
                        if (componentName != null) {
                            String servicePackage = componentName.getPackageName();
                            String currentPackage = BActivityThread.getAppPackageName();

                            
                            if (!servicePackage.equals(currentPackage)) {
                                Slog.w(TAG, "StopServiceToken: Attempting to stop service from different package: " +
                                        servicePackage + " (current: " + currentPackage + "), returning true");
                                return true;
                            }
                        }
                
                BlackBoxCore.getBActivityManager().stopServiceToken(componentName, token, startId, BActivityThread.getUserId());
                return true;
            } catch (SecurityException e) {
                Slog.w(TAG, "StopServiceToken: SecurityException caught, returning true", e);
                return true;
            } catch (Exception e) {
                Slog.e(TAG, "StopServiceToken: Error stopping service token", e);
                return true;
            }
        }
    }

    @ProxyMethod("setActivityLocusContext")
    public static class SetActivityLocusContext extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                                        
                        if (args != null && args.length >= 2) {
                            String targetPackage = (String) args[1];
                            String currentPackage = BActivityThread.getAppPackageName();

                            
                            if (targetPackage != null && !targetPackage.equals(currentPackage)) {
                                Slog.w(TAG, "SetActivityLocusContext: Attempting to set locus context for different package: " +
                                        targetPackage + " (current: " + currentPackage + "), returning success");
                                return null; 
                            }
                        }
                
                
                return method.invoke(who, args);
            } catch (SecurityException e) {
                Slog.w(TAG, "SetActivityLocusContext: SecurityException caught, returning success", e);
                return null; 
            } catch (Exception e) {
                Slog.e(TAG, "SetActivityLocusContext: Error setting locus context", e);
                return null; 
            }
        }
    }

    public static Object BindServiceCommon(Object who, Method method, Object[] args,int callingPackageIndex) throws Throwable {
        try {
            Intent intent = (Intent) args[2];
            String resolvedType = (String) args[3];
            IServiceConnection connection = (IServiceConnection) args[4];

            
            if (intent == null) {
                Slog.w(TAG, "BindServiceCommon: Intent is null, proceeding with original call");
                return method.invoke(who, args);
            }

            

            int userId = intent.getIntExtra("_B_|_UserId", -1);
            userId = userId == -1 ? BActivityThread.getUserId() : userId;
            ResolveInfo resolveInfo = resolveServiceWithDisabledFallback(intent, resolvedType, userId);
            if (isDiagIntent(intent)) {
                Log.i("CheckinDiag", "bindService " + describeIntent(intent)
                        + " resolved=" + (resolveInfo != null
                                ? resolveInfo.serviceInfo.packageName + "/" + resolveInfo.serviceInfo.name
                                : "null")
                        + " caller=" + BActivityThread.getAppPackageName());
            }
            if (resolveInfo != null || AppSystemEnv.isOpenPackage(intent.getComponent())) {
                Intent proxyIntent = BlackBoxCore.getBActivityManager().bindService(intent,
                        connection == null ? null : connection.asBinder(),
                        resolvedType,
                        userId);
                if (connection != null) {
                    if (intent.getComponent() == null && resolveInfo != null) {
                        intent.setComponent(new ComponentName(resolveInfo.serviceInfo.packageName, resolveInfo.serviceInfo.name));
                    }
                    IServiceConnection proxy = ServiceConnectionDelegate.createProxy(connection, intent);
                    args[4] = proxy;

                    WeakReference<?> weakReference = BRLoadedApkServiceDispatcherInnerConnection.get(connection).mDispatcher();
                    if (weakReference != null) {
                        BRLoadedApkServiceDispatcher.get(weakReference.get())._set_mConnection(proxy);
                    }
                }

                
                if (proxyIntent != null && proxyIntent.getComponent() != null &&
                    proxyIntent.getComponent().getPackageName().equals(BlackBoxCore.getHostPkg())) {
                    // Our virtual services are represented by ordinary host
                    // proxy services. Android rejects isolated-service instance
                    // names for those stubs, but real provider services (such as
                    // Android WebView's renderer) need the name so the system
                    // can create a separate isolated process for each client.
                    if (args.length > 6
                            && ("bindIsolatedService".equals(method.getName())
                            || "bindServiceInstance".equals(method.getName()))
                            && args[6] instanceof String) {
                        args[6] = null;
                    }
                    int userIdIndex = callingPackageIndex + 1;
                    if (userIdIndex < args.length && args[userIdIndex] instanceof Integer) {
                        int hostUserId = BlackBoxCore.getHostUserId();
                        int requestedUserId = (Integer) args[userIdIndex];
                        if (hostUserId != 0 && (requestedUserId == 0 || requestedUserId == -1)) {
                            Slog.d(TAG, "Remapping proxy service bind user " + requestedUserId
                                    + " to host profile user " + hostUserId);
                            args[userIdIndex] = hostUserId;
                        }
                    } else {
                        Slog.w(TAG, "Could not identify host user argument for " + method.getName());
                    }
                    int flagsIndex = getFlagsIndex(args);
                    if (flagsIndex >= 0) {
                        int flags = MethodParameterUtils.toInt(args[flagsIndex]);
                        flags &= ~Context.BIND_EXTERNAL_SERVICE;
                        args[flagsIndex] = flags;
                    }
                }
                args[callingPackageIndex] = BlackBoxCore.getHostPkg();

                if (proxyIntent != null) {
                    args[2] = proxyIntent;
                    return method.invoke(who, args);
                }
            }
            String compPkg = intent.getComponent() != null
                    ? intent.getComponent().getPackageName() : null;
            if (resolveInfo == null && isGuestInstalled(compPkg)) {
                // mvp34: same rule as startService -- a guest-owned
                // package's unresolved service must not bind to the
                // host copy. bindService returns int; 0 = not bound.
                Log.w("CheckinDiag", "bindService unresolved guest component, "
                        + "NOT passing to host AMS: " + describeIntent(intent)
                        + " caller=" + BActivityThread.getAppPackageName());
                return 0;
            }
            return method.invoke(who, args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            Throwable failure = cause != null ? cause : e;
            Slog.e(TAG, "BindServiceCommon: Host ActivityManager bind failed", failure);
            throw failure;
        } catch (Exception e) {
            Slog.e(TAG, "BindServiceCommon: Unexpected error", e);
            return method.invoke(who, args);
        }
    }

    private static int getFlagsIndex(Object[] args) {
        
        for (int i = 5; i < args.length; i++) {
            Object arg = args[i];
            if (arg instanceof Integer || arg instanceof Long) {
                return i;
            }
        }
        return -1;
    }
    @ProxyMethod("bindService")
    public static class BindService extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return BindServiceCommon(who,method,args,6);
        }

        @Override
        protected boolean isEnable() {
            return BlackBoxCore.get().isBlackProcess() || BlackBoxCore.get().isServerProcess();
        }
    }

    
    @ProxyMethod("bindServiceInstance")
    public static class bindServiceInstance extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return BindServiceCommon(who,method,args,7);
        }

        @Override
        protected boolean isEnable() {
            return BlackBoxCore.get().isBlackProcess() || BlackBoxCore.get().isServerProcess();
        }
    }

    
    @ProxyMethod("bindIsolatedService")
    public static class BindIsolatedService extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return BindServiceCommon(who,method,args,7);
        }

        @Override
        protected boolean isEnable() {
            return BlackBoxCore.get().isBlackProcess() || BlackBoxCore.get().isServerProcess();
        }
    }

    @ProxyMethod("unbindService")
    public static class UnbindService extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            IServiceConnection iServiceConnection = (IServiceConnection) args[0];
            if (iServiceConnection == null) {
                return method.invoke(who, args);
            }
            BlackBoxCore.getBActivityManager().unbindService(iServiceConnection.asBinder(), BActivityThread.getUserId());
            ServiceConnectionDelegate delegate = ServiceConnectionDelegate.getDelegate(iServiceConnection.asBinder());
            if (delegate != null) {
                args[0] = delegate;
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getRunningAppProcesses")
    public static class GetRunningAppProcesses extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            RunningAppProcessInfo runningAppProcesses = BActivityManager.get().getRunningAppProcesses(BActivityThread.getAppPackageName(), BActivityThread.getUserId());
            if (runningAppProcesses == null) {
                return new ArrayList<>();
            }
            return runningAppProcesses.mAppProcessInfoList;
        }
    }

    @ProxyMethod("getServices")
    public static class GetServices extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            RunningServiceInfo runningServices = BActivityManager.get().getRunningServices(BActivityThread.getAppPackageName(), BActivityThread.getUserId());
            if (runningServices == null) {
                return new ArrayList<>();
            }
            return runningServices.mRunningServiceInfoList;
        }
    }

    @ProxyMethod("getIntentSender")
    public static class GetIntentSender extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int type = (int) args[0];
            Intent[] intents = (Intent[]) args[getIntentsIndex(args)];
            MethodParameterUtils.replaceFirstAppPkg(args);

            int hostUserId = BlackBoxCore.getHostUserId();
            if (hostUserId != 0 && args.length > 0 && args[args.length - 1] instanceof Integer) {
                int userId = (int) args[args.length - 1];
                if (userId == 0 || userId == -1) {
                    args[args.length - 1] = hostUserId;
                }
            }

            for (int i = 0; i < intents.length; i++) {
                Intent intent = intents[i];
                switch (type) {
                    case ActivityManagerCompat.INTENT_SENDER_BROADCAST:
                        // mvp50: a broadcast PendingIntent with an
                        // explicit guest component (e.g. Finsky's
                        // PackageInstaller commit status receiver) is
                        // undeliverable on the host: that package does
                        // not exist there, so the status never arrived
                        // and Play stayed on "installing" after the
                        // app was already in the container. Shadow it
                        // to ProxyBroadcastReceiver, which replays the
                        // original intent (plus fill-in extras) to the
                        // guest manifest receiver via the engine.
                        // Action-only intents keep the real-AMS path so
                        // dynamically registered receivers still work.
                        // mvp51: Finsky's commit status PI is implicit
                        // (no component; mvp50 log shows every PI it
                        // created shadowed except the status one, and
                        // the status was silently dropped by host AMS).
                        // Shadow also package-scoped guest intents and
                        // intents resolving to a guest manifest receiver.
                        boolean shadowBroadcast = false;
                        String shadowWhy = "";
                        if (intent.getComponent() != null
                                && BlackBoxCore.get().isInstalled(
                                        intent.getComponent().getPackageName(),
                                        BActivityThread.getUserId())) {
                            shadowBroadcast = true;
                            shadowWhy = "cmp=" + intent.getComponent().flattenToShortString();
                        } else if (intent.getPackage() != null
                                && BlackBoxCore.get().isInstalled(
                                        intent.getPackage(),
                                        BActivityThread.getUserId())) {
                            shadowBroadcast = true;
                            shadowWhy = "pkg=" + intent.getPackage()
                                    + " action=" + intent.getAction();
                        } else if (intent.getAction() != null) {
                            try {
                                java.util.List<ResolveInfo> hits = BPackageManager.get()
                                        .queryBroadcastReceivers(intent,
                                                PackageManager.GET_META_DATA, null,
                                                BActivityThread.getUserId());
                                if (hits != null && !hits.isEmpty()) {
                                    shadowBroadcast = true;
                                    shadowWhy = "action=" + intent.getAction()
                                            + " hits=" + hits.size();
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                        if (shadowBroadcast) {
                            Intent bShadow = new Intent();
                            bShadow.setComponent(new ComponentName(
                                    BlackBoxCore.getHostPkg(),
                                    ProxyBroadcastReceiver.class.getName()));
                            // mvp53: PendingIntent identity is
                            // Intent.filterEquals (action/data/type/
                            // categories/component/package), extras do
                            // not count. An empty shadow intent made
                            // every shadowed broadcast PI in the guest
                            // the SAME PendingIntent (per request
                            // code): the first one created (Finsky's
                            // NotificationReceiver at startup) won, and
                            // the installer status PI silently aliased
                            // to it, so EXTRA_STATUS was replayed to
                            // the notification receiver and Play stayed
                            // on "installing". Encode the target's
                            // filterEquals fields into the shadow's
                            // action+data so distinct targets get
                            // distinct PIs and identical targets keep
                            // sharing one, like the guest expects.
                            StringBuilder idKey = new StringBuilder();
                            idKey.append(intent.getAction()).append('|')
                                    .append(intent.getDataString()).append('|')
                                    .append(intent.getType()).append('|')
                                    .append(intent.getPackage()).append('|')
                                    .append(intent.getComponent() == null ? ""
                                            : intent.getComponent().flattenToString())
                                    .append('|')
                                    .append(intent.getCategories());
                            bShadow.setAction(
                                    "top.niunaijun.blackbox.SHADOW_BROADCAST");
                            bShadow.setData(Uri.parse(
                                    "blackbox-shadow://broadcast/"
                                            + Integer.toHexString(
                                                    idKey.toString().hashCode())
                                            + "/" + Uri.encode(idKey.toString())));
                            ProxyBroadcastRecord.saveStub(bShadow, intent,
                                    BActivityThread.getUserId());
                            intents[i] = bShadow;
                            Log.i("InstallDiag", "getIntentSender broadcast shadow "
                                    + shadowWhy);
                        } else {
                            Log.i("InstallDiag", "getIntentSender broadcast unshadowed action="
                                    + intent.getAction() + " pkg=" + intent.getPackage()
                                    + " cmp=" + intent.getComponent());
                        }
                        break;
                    case ActivityManagerCompat.INTENT_SENDER_ACTIVITY:
                        Intent shadow = new Intent();
                        shadow.setComponent(new ComponentName(BlackBoxCore.getHostPkg(), ProxyManifest.getProxyPendingActivity(BActivityThread.getAppPid())));
                        ProxyPendingRecord.saveStub(shadow, intent, BActivityThread.getUserId());
                        intents[i] = shadow;
                        break;
                }
            }
            IInterface invoke = (IInterface) method.invoke(who, args);
            if (invoke != null) {
                String[] packagesForUid = BPackageManager.get().getPackagesForUid(BActivityThread.getCallingBUid());
                if (packagesForUid.length < 1) {
                    packagesForUid = new String[]{BlackBoxCore.getHostPkg()};
                }
                BlackBoxCore.getBActivityManager().getIntentSender(invoke.asBinder(), packagesForUid[0], BActivityThread.getCallingBUid());
            }
            return invoke;
        }

        private int getIntentsIndex(Object[] args) {
            for (int i = 0; i < args.length; i++) {
                if (args[i] instanceof Intent[]) {
                    return i;
                }
            }
            if (BuildCompat.isR()) {
                return 6;
            } else {
                return 5;
            }
        }
    }

    @ProxyMethod("getPackageForIntentSender")
    public static class getPackageForIntentSender extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            IInterface invoke = (IInterface) args[0];
            return BlackBoxCore.getBActivityManager().getPackageForIntentSender(invoke.asBinder());
        }
    }

    @ProxyMethod("getUidForIntentSender")
    public static class getUidForIntentSender extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            IInterface invoke = (IInterface) args[0];
            return BlackBoxCore.getBActivityManager().getUidForIntentSender(invoke.asBinder());
        }
    }

    @ProxyMethod("getIntentSenderWithSourceToken")
    public static class GetIntentSenderWithSourceToken extends GetIntentSender {
    }

    @ProxyMethod("getIntentSenderWithFeature")
    public static class GetIntentSenderWithFeature extends GetIntentSender {
    }

    @ProxyMethod("broadcastIntentWithFeature")
    public static class BroadcastIntentWithFeature extends BroadcastIntent {
    }

    @ProxyMethod("broadcastIntent")
    public static class BroadcastIntent extends MethodHook {
        // mvp39: a guest broadcasting "as user" USER_ALL (-1) /
        // USER_CURRENT (-2) / any virtual user id must land on the
        // host user, the only real user the container has. The old
        // code only rewrote virtual user 0 when the host user was
        // non-zero, so sendBroadcastAsUser(USER_ALL) passed -1
        // through to the real AMS, which denied it for lack of
        // INTERACT_ACROSS_USERS and the uncaught SecurityException
        // killed the guest process. After a data clear GMS does this
        // from its network-monitor / trusted-time paths on every
        // start, so the GMS main process died over and over and
        // checkin (queued in that process) never completed:
        // PreAddAccount timed out / failed with checkinResult=false
        // three times in the 2026-12-23 22:46 log. In the virtual
        // profile "all users" is the one virtual user, whose dynamic
        // receivers are registered with the real AMS under the host
        // user, so rewriting to the host user delivers the broadcast
        // exactly where guest receivers are listening.
        private static final java.util.Set<String> BROADCAST_DIAG_LOGGED =
                java.util.concurrent.ConcurrentHashMap.newKeySet();

        static int rewriteUserId(Object[] args, int userIdIndex, String what) {
            if (args == null || userIdIndex < 0 || userIdIndex >= args.length
                    || !(args[userIdIndex] instanceof Integer)) {
                return -1;
            }
            int hostUserId = BlackBoxCore.getHostUserId();
            int userId = (int) args[userIdIndex];
            if (userId != hostUserId) {
                args[userIdIndex] = hostUserId;
                String key = what + ':' + userId + "->" + hostUserId;
                if (BROADCAST_DIAG_LOGGED.add(key)) {
                    Slog.i("BroadcastDiag", what + " userId " + userId
                            + " -> host user " + hostUserId
                            + " (virtual profile has one user)");
                }
            }
            return userId;
        }

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (args != null && args.length > 0) {
                rewriteUserId(args, args.length - 1, "broadcastIntent");
            }

            int intentIndex = getIntentIndex(args);
            Intent intent = (Intent) args[intentIndex];
            String resolvedType = (String) args[intentIndex + 1];
            Intent proxyIntent = BlackBoxCore.getBActivityManager().sendBroadcast(intent, resolvedType, BActivityThread.getUserId());
            if (proxyIntent != null) {
                proxyIntent.setExtrasClassLoader(BActivityThread.getApplication().getClassLoader());
                ProxyBroadcastRecord.saveStub(proxyIntent, intent, BActivityThread.getUserId());
                args[intentIndex] = proxyIntent;
            }
            
            for (int i = 0; i < args.length; i++) {
                Object o = args[i];
                if (o instanceof String[]) {
                    args[i] = null;
                }
            }
            try {
                return method.invoke(who, args);
            } catch (InvocationTargetException e) {
                // A host-AMS refusal (protected broadcast, cross-user,
                // permission) must degrade to "not delivered", never
                // kill the guest: callers of sendBroadcastAsUser do
                // not expect SecurityException (mvp39, GMS lowpool
                // deaths). BROADCAST_SUCCESS == 0.
                if (e.getCause() instanceof SecurityException) {
                    String action = intent != null ? intent.getAction() : null;
                    if (BROADCAST_DIAG_LOGGED.add("denied:" + action)) {
                        Slog.w("BroadcastDiag", "broadcast denied by host AMS, "
                                + "degraded to not-delivered action=" + action
                                + " cause=" + e.getCause().getMessage());
                    }
                    return 0;
                }
                throw e;
            }
        }

        int getIntentIndex(Object[] args) {
            for (int i = 0; i < args.length; i++) {
                Object arg = args[i];
                if (arg instanceof Intent) {
                    return i;
                }
            }
            return 1;
        }
    }

    @ProxyMethod("unregisterReceiver")
    public static class unregisterReceiver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            for (Object a : args) {
                if (a instanceof IIntentReceiver) {
                    InnerReceiverDelegate.untrackDynamic((IIntentReceiver) a);
                }
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("finishReceiver")
    public static class finishReceiver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("publishService")
    public static class PublishService extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("peekService")
    public static class PeekService extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceLastAppPkg(args);
            Intent intent = (Intent) args[0];
            String resolvedType = (String) args[1];
            IBinder peek = BlackBoxCore.getBActivityManager().peekService(intent, resolvedType, BActivityThread.getUserId());
            return peek;
        }
    }

    
    @ProxyMethod("sendIntentSender")
    public static class SendIntentSender extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // mvp43: this used to swallow every send (return 0), so
            // status IntentSenders (e.g. PackageInstaller commit
            // results) never reached the guest receiver. Forward to
            // the real AMS: the PendingIntent was created through
            // the getIntentSender hook (host package), so delivery
            // lands on the guest's dynamically registered receiver.
            // requiredPermission (index 6) may name a guest
            // permission the real AMS would deny on; clear it.
            if (args != null && args.length > 6 && args[6] instanceof String) {
                args[6] = null;
            }
            try {
                return method.invoke(who, args);
            } catch (Throwable t) {
                Throwable cause = t.getCause() != null ? t.getCause() : t;
                Slog.w(TAG, "sendIntentSender degraded: " + cause);
                return 0;
            }
        }
    }

    
    @ProxyMethod("registerReceiverWithFeature")
    public static class RegisterReceiverWithFeature extends MethodHook{
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceFirstAppPkg(args);

            // mvp39: same one-virtual-user rewrite as broadcastIntent;
            // registerReceiverAsUser(USER_ALL) would be denied by the
            // real AMS the same way.
            BroadcastIntent.rewriteUserId(args, getUserIdIndex(), "registerReceiverWithFeature");

            int receiverIndex = getReceiverIndex();
            if (args[receiverIndex] != null) {
                IIntentReceiver intentReceiver = (IIntentReceiver) args[receiverIndex];
                IIntentReceiver proxy = InnerReceiverDelegate.createProxy(intentReceiver);

                WeakReference<?> weakReference = BRLoadedApkReceiverDispatcherInnerReceiver.get(intentReceiver).mDispatcher();
                if (weakReference != null) {
                    BRLoadedApkReceiverDispatcher.get(weakReference.get())._set_mIIntentReceiver(proxy);
                }

                args[receiverIndex] = proxy;
                for (Object a : args) {
                    if (a instanceof IntentFilter) {
                        InnerReceiverDelegate.trackDynamic(intentReceiver,
                                (IntentFilter) a);
                    }
                }
            }
            
            if (args[getPermissionIndex()] != null) {
                args[getPermissionIndex()] = null;
            }

            if (BuildCompat.isU()) {
                int flagsIndex = args.length - 1;
                int flags = (int)args[flagsIndex];
                if((flags & RECEIVER_NOT_EXPORTED) == 0 && (flags & RECEIVER_EXPORTED) == 0){
                    flags |= RECEIVER_NOT_EXPORTED;
                }
                args[flagsIndex] = flags;
            }

            Object result = method.invoke(who, args);
            if (result instanceof Intent) {
                VirtualParamsManager.applyBatterySpoof((Intent) result);
            }
            return result;
        }

        public int getReceiverIndex() {
            if (BuildCompat.isS()) {
                return 4;
            }
            return 3;
        }

        public int getPermissionIndex() {
            if (BuildCompat.isS()) {
                return 6;
            }
            return 5;
        }

        public int getUserIdIndex() {
            return getPermissionIndex() + 1;
        }
    }

    
    @ProxyMethod("registerReceiver")
    public static class RegisterReceiver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceFirstAppPkg(args);
            int receiverIndex = 2;
            if (args[receiverIndex] != null) {
                IIntentReceiver intentReceiver = (IIntentReceiver) args[receiverIndex];
                IIntentReceiver proxy = InnerReceiverDelegate.createProxy(intentReceiver);

                WeakReference<?> weakReference = BRLoadedApkReceiverDispatcherInnerReceiver.get(intentReceiver).mDispatcher();
                if (weakReference != null) {
                    BRLoadedApkReceiverDispatcher.get(weakReference.get())._set_mIIntentReceiver(proxy);
                }

                args[receiverIndex] = proxy;
                for (Object a : args) {
                    if (a instanceof IntentFilter) {
                        InnerReceiverDelegate.trackDynamic(intentReceiver,
                                (IntentFilter) a);
                    }
                }
            }
            int permissionIndex = 4;
            
            if (args[permissionIndex] != null) {
                args[permissionIndex] = null;
            }

            BroadcastIntent.rewriteUserId(args, permissionIndex + 1, "registerReceiver");
            Object result = method.invoke(who, args);
            if (result instanceof Intent) {
                VirtualParamsManager.applyBatterySpoof((Intent) result);
            }
            return result;
        }
    }

    @ProxyMethod("grantUriPermission")
    public static class GrantUriPermission extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceLastUid(args);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("setServiceForeground")
    public static class setServiceForeground extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            
            
            for (int i = args.length - 1; i >= 0; i--) {
                if (args[i] instanceof Integer) {
                    args[i] = 0; 
                    break;
                }
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("updateServiceGroup")
    public static class UpdateServiceGroup extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            // Virtual service bindings are tracked by BlackBox, not the host AMS.
            // Forwarding host-side group updates can fail with
            // "Could not find connection for BinderProxy" on Android 16.
            return null;
        }
    }

    @ProxyMethod("getHistoricalProcessExitReasons")
    public static class getHistoricalProcessExitReasons extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return ParceledListSliceCompat.create(new ArrayList<>());
        }
    }

    @ProxyMethod("getCurrentUser")
    public static class getCurrentUser extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object blackBox = BRUserInfo.get()._new(BActivityThread.getUserId(), "BlackBox", BRUserInfo.get().FLAG_PRIMARY());
            return blackBox;
        }
    }

    // Context.checkSelfPermission/checkPermission(pid,uid) does not call
    // IActivityManager.checkPermission on modern Android: it goes through
    // PermissionManager.checkPermission() -> checkPermissionUncached() ->
    // am.checkPermissionForDevice(permission, pid, uid, deviceId).
    // Hooking only "checkPermission" left checkSelfPermission seeing the
    // real (denied) state while requestPermissions callbacks said granted.
    @ProxyMethods({"checkPermission", "checkPermissionForDevice", "checkPermissionWithToken"})
    public static class checkPermission extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceLastUid(args);
            String permission = (String) args[0];
            try {
                if ((Manifest.permission.ACCESS_FINE_LOCATION.equals(permission)
                        || Manifest.permission.ACCESS_COARSE_LOCATION.equals(permission)
                        || "android.permission.ACCESS_BACKGROUND_LOCATION".equals(permission))
                        && BLocationManager.isFakeLocationEnable()) {
                    return PackageManager.PERMISSION_GRANTED;
                }
            } catch (Throwable ignored) {
            }
            // Install-time (normal) permissions declared by this guest
            // are granted as at real install (INTERNET included;
            // WebView ERR_CACHE_MISS otherwise, mvp32). The uid arg was
            // already rewritten to the host uid above, so this only adds
            // normal permissions the host itself does not declare.
            try {
                if (GuestPermissionUtils.isVirtualGranted(
                        BActivityThread.getAppPackageName(), permission)) {
                    return PackageManager.PERMISSION_GRANTED;
                }
            } catch (Throwable ignored) {
            }
            if (permission.equals(Manifest.permission.ACCOUNT_MANAGER)
                    || permission.equals(Manifest.permission.SEND_SMS)) {
                return PackageManager.PERMISSION_GRANTED;
            }
            
            
            if (isAudioPermission(permission)) {
                Slog.d(TAG, "ActivityManager checkPermission: Granting audio permission: " + permission);
                return PackageManager.PERMISSION_GRANTED;
            }

            
            if (isStorageOrMediaPermission(permission)) {
                Slog.d(TAG, "ActivityManager checkPermission: Granting storage/media permission: " + permission);
                return PackageManager.PERMISSION_GRANTED;
            }
            
            return method.invoke(who, args);
        }
    }

    
    private static boolean isAudioPermission(String permission) {
        if (permission == null) return false;
        return permission.equals(Manifest.permission.RECORD_AUDIO)
                || permission.equals(Manifest.permission.CAPTURE_AUDIO_OUTPUT)
                || permission.equals(Manifest.permission.MODIFY_AUDIO_SETTINGS)
                || permission.equals("android.permission.FOREGROUND_SERVICE_MICROPHONE")
                || permission.equals("android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION")
                || permission.equals("android.permission.FOREGROUND_SERVICE_CAMERA")
                || permission.equals("android.permission.FOREGROUND_SERVICE_LOCATION")
                || permission.equals("android.permission.FOREGROUND_SERVICE_HEALTH")
                || permission.equals("android.permission.FOREGROUND_SERVICE_DATA_SYNC")
                || permission.equals("android.permission.FOREGROUND_SERVICE_SPECIAL_USE")
                || permission.equals("android.permission.FOREGROUND_SERVICE_SYSTEM_EXEMPTED")
                || permission.equals("android.permission.FOREGROUND_SERVICE_PHONE_CALL")
                || permission.equals("android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE");
    }

    @ProxyMethod("checkUriPermission")
    public static class checkUriPermission extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return PERMISSION_GRANTED;
        }
    }

    
    private static boolean isStorageOrMediaPermission(String permission) {
        if (permission == null) return false;
        if (permission.equals(Manifest.permission.READ_EXTERNAL_STORAGE)
                || permission.equals(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            return true;
        }
        if (permission.equals(Manifest.permission.READ_MEDIA_AUDIO)
                || permission.equals(Manifest.permission.READ_MEDIA_VIDEO)
                || permission.equals(Manifest.permission.READ_MEDIA_IMAGES)
                || permission.equals("android.permission.READ_MEDIA_VISUAL")
                || permission.equals("android.permission.READ_MEDIA_AURAL")
                || permission.equals(Manifest.permission.ACCESS_MEDIA_LOCATION)) {
            return true;
        }
        if (permission.equals("android.permission.READ_MEDIA_AUDIO_USER_SELECTED")
                || permission.equals("android.permission.READ_MEDIA_VIDEO_USER_SELECTED")
                || permission.equals("android.permission.READ_MEDIA_IMAGES_USER_SELECTED")
                || permission.equals("android.permission.READ_MEDIA_VISUAL_USER_SELECTED")
                || permission.equals("android.permission.READ_MEDIA_AURAL_USER_SELECTED")) {
                return true;
        }
        return false;
    }

    
    @ProxyMethod("setTaskDescription")
    public static class SetTaskDescription extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            ActivityManager.TaskDescription td = (ActivityManager.TaskDescription) args[1];
            args[1] = TaskDescriptionCompat.fix(td);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("setRequestedOrientation")
    public static class setRequestedOrientation extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(who, args);
            } catch (Throwable e) {
                e.printStackTrace();
            }
            return 0;
        }
    }

    @ProxyMethod("registerUidObserver")
    public static class registerUidObserver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return 0;
        }
    }

    @ProxyMethod("unregisterUidObserver")
    public static class unregisterUidObserver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return 0;
        }
    }

    /**
     * Report the preset device's RAM total. availMem/threshold are scaled
     * by the same ratio so the numbers stay mutually consistent (avail
     * never exceeds the virtual total).
     */
    @ProxyMethod("getMemoryInfo")
    public static class GetMemoryInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object result = method.invoke(who, args);
            try {
            if (!VirtualParamsManager.isHwMemoryEnabled(VirtualParamsManager.currentUserId())
                    || args == null) {
                return result;
            }
            for (Object arg : args) {
                if (arg instanceof ActivityManager.MemoryInfo) {
                    ActivityManager.MemoryInfo info = (ActivityManager.MemoryInfo) arg;
                    DeviceSpoofProfile profile = DeviceSpoofManager.getProfileForCurrentUser();
                    long virtualTotal = profile.ramTotalBytes();
                    if (info.totalMem > 0 && virtualTotal > 0) {
                        double ratio = (double) virtualTotal / (double) info.totalMem;
                        info.availMem = Math.min(virtualTotal, Math.round(info.availMem * ratio));
                        info.threshold = Math.round(info.threshold * ratio);
                        info.lowMemory = info.availMem < info.threshold;
                    }
                    info.totalMem = virtualTotal;
                    long gb = 1024L * 1024L * 1024L;
                    info.advertisedMem = ((virtualTotal + gb - 1) / gb) * gb;
                }
            }
            } catch (Throwable ignored) {
                // Fail open: memory reporting must never break guest startup.
            }
            return result;
        }
    }

    @ProxyMethod("getMemoryClass")
    public static class GetMemoryClass extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object result = method.invoke(who, args);
            try {
                return VirtualParamsManager.isHwMemoryEnabled(VirtualParamsManager.currentUserId())
                        ? DeviceSpoofManager.getProfileForCurrentUser().memoryClassMb : result;
            } catch (Throwable e) {
                return result;
            }
        }
    }

    @ProxyMethod("getLargeMemoryClass")
    public static class GetLargeMemoryClass extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object result = method.invoke(who, args);
            try {
                return VirtualParamsManager.isHwMemoryEnabled(VirtualParamsManager.currentUserId())
                        ? DeviceSpoofManager.getProfileForCurrentUser().largeMemoryClassMb : result;
            } catch (Throwable e) {
                return result;
            }
        }
    }

    @ProxyMethod("updateConfiguration")
    public static class updateConfiguration extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return 0;
        }
    }
}
