package top.niunaijun.blackbox.fake.service;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.util.Log;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import black.android.app.BRActivityThread;
import black.android.app.BRContextImpl;
import black.android.app.ContextImpl;
import black.android.content.pm.BRPackageManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.core.env.AppSystemEnv;
import top.niunaijun.blackbox.core.env.SamsungHealthCompat;
import top.niunaijun.blackbox.fake.FakeCore;
import top.niunaijun.blackbox.fake.device.VirtualEnvironment;
import top.niunaijun.blackbox.fake.device.VirtualParamsManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.fake.frameworks.BLocationManager;
import top.niunaijun.blackbox.fake.service.base.PkgMethodProxy;
import top.niunaijun.blackbox.fake.service.base.ValueMethodProxy;
import top.niunaijun.blackbox.media.BlackBoxMediaContract;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.GuestPermissionUtils;
import top.niunaijun.blackbox.utils.Reflector;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.compat.BuildCompat;
import top.niunaijun.blackbox.utils.compat.ParceledListSliceCompat;


public class IPackageManagerProxy extends BinderInvocationStub {
    public static final String TAG = "PackageManagerStub";

    private static final String PKG_SAMSUNG_HEALTH = "com.sec.android.app.shealth";
    private static final String PKG_SAMSUNG_ACCOUNT = "com.osp.app.signin";

    private static boolean shouldHideHostSamsungAccountForSamsungHealth(String queriedPackageName) {
        if (!PKG_SAMSUNG_ACCOUNT.equals(queriedPackageName)) {
            return false;
        }
        try {
            String callerPackage = BActivityThread.getAppPackageName();
            if (!PKG_SAMSUNG_HEALTH.equals(callerPackage)) {
                return false;
            }
            int userId = BActivityThread.getUserId();
            return !SamsungHealthCompat.isHostSamsungAccountFallbackEnabled(userId, callerPackage);
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean shouldHideHostSamsungAccountForSamsungHealth(Intent intent) {
        if (intent == null) {
            return false;
        }
        try {
            String targetPackage = intent.getPackage();
            if (targetPackage == null) {
                ComponentName cn = intent.getComponent();
                if (cn != null) {
                    targetPackage = cn.getPackageName();
                }
            }
            return shouldHideHostSamsungAccountForSamsungHealth(targetPackage);
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean shouldHideHostSamsungAccountForSamsungHealthCaller() {
        try {
            String callerPackage = BActivityThread.getAppPackageName();
            if (!PKG_SAMSUNG_HEALTH.equals(callerPackage)) {
                return false;
            }
            int userId = BActivityThread.getUserId();
            return !SamsungHealthCompat.isHostSamsungAccountFallbackEnabled(userId, callerPackage);
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static List<ResolveInfo> filterOutSamsungAccountActivities(List<ResolveInfo> resolves) {
        if (resolves == null || resolves.isEmpty()) {
            return resolves;
        }
        ArrayList<ResolveInfo> filtered = new ArrayList<>(resolves.size());
        for (ResolveInfo ri : resolves) {
            if (ri == null) {
                continue;
            }
            ActivityInfo ai = ri.activityInfo;
            if (ai != null && PKG_SAMSUNG_ACCOUNT.equals(ai.packageName)) {
                continue;
            }
            filtered.add(ri);
        }
        return filtered;
    }

    public IPackageManagerProxy() {
        super(BRActivityThread.get().sPackageManager().asBinder());
    }

    /**
     * Report standard /data/user/0 data dirs for virtual apps instead
     * of the container layout. Only data dirs are rewritten:
     * sourceDir/nativeLibraryDir must stay real because the engine
     * itself reads getApplicationInfo() in createPackageContext()
     * during bind and builds the guest LoadedApk from it (mvp8 root
     * cause of the launch flash-back with this switch on).
     */
    private static void rewritePaths(ApplicationInfo info) {
        try {
            int userId = VirtualParamsManager.currentUserId();
            if (VirtualParamsManager.isStandardPathsEnabled(userId)) {
                VirtualEnvironment.rewriteApplicationInfo(info, userId);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void rewritePaths(PackageInfo info) {
        if (info != null) {
            rewritePaths(info.applicationInfo);
        }
    }

    @Override
    protected Object getWho() {
        return BRActivityThread.get().sPackageManager();
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        BRActivityThread.get()._set_sPackageManager(proxyInvocation);
        replaceSystemService("package");
        Object systemContext = BRActivityThread.get(BlackBoxCore.mainThread()).getSystemContext();
        BRContextImpl.get(systemContext).getPackageManager();
        PackageManager packageManager = BRContextImpl.get(systemContext).mPackageManager();
        if (packageManager != null) {
            BRPackageManager.get().disableApplicationInfoCache();
            try {
                Reflector.on("android.app.ApplicationPackageManager")
                        .field("mPM")
                        .set(packageManager, proxyInvocation);
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @Override
    protected void onBindMethod() {
        super.onBindMethod();
        addMethodHook(new ValueMethodProxy("addOnPermissionsChangeListener", 0));
        addMethodHook(new ValueMethodProxy("removeOnPermissionsChangeListener", 0));
        addMethodHook(new SimpleAudioPermissionHook());
        addMethodHook(new CheckSelfPermission());
        addMethodHook(new ShouldShowRequestPermissionRationale());
        addMethodHook(new RequestPermissions());
        addMethodHook(new DisableIconLoading());
        addMethodHook(new SetSplashScreenTheme());
        addMethodHook(new XiaomiSecurityBypass());
    }

    @ProxyMethod("resolveIntent")
    public static class ResolveIntent extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Intent intent = (Intent) args[0];

            // Privacy-first Samsung Health behavior: when host Samsung Account fallback is OFF,
            // ensure SaSDK cannot resolve intents into the host Samsung Account app.
            if (shouldHideHostSamsungAccountForSamsungHealth(intent)) {
                return null;
            }

            String resolvedType = (String) args[1];
            int flags = MethodParameterUtils.toInt(args[2]);
            ResolveInfo resolveInfo = BlackBoxCore.getBPackageManager().resolveIntent(intent, resolvedType, flags, BlackBoxCore.getUserId());
            if (resolveInfo != null) {
                return resolveInfo;
            }
            MethodParameterUtils.replaceUserIdIfNeeded(args, args.length - 1);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("resolveService")
    public static class ResolveService extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Intent intent = (Intent) args[0];
            String resolvedType = (String) args[1];
            int flags = MethodParameterUtils.toInt(args[2]);
            ResolveInfo resolveInfo = BlackBoxCore.getBPackageManager().resolveService(intent, flags, resolvedType, BlackBoxCore.getUserId());
            if (resolveInfo != null) {
                return resolveInfo;
            }
            MethodParameterUtils.replaceUserIdIfNeeded(args, args.length - 1);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getInstallSourceInfo")
    public static class GetInstallSourceInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String packageName = args != null && args.length > 0 ? (String) args[0] : null;
            if (packageName == null) {
                return method.invoke(who, args);
            }

            int userId = BlackBoxCore.getUserId();
            if (BlackBoxCore.get().isInstalled(packageName, userId)) {
                Object info = createFakeInstallSourceInfo();
                if (info != null) {
                    return info;
                }
                // Last resort: behave like "not installed" rather than crashing the caller with NPE.
                throw new PackageManager.NameNotFoundException(packageName);
            }

            if (AppSystemEnv.isOpenPackage(packageName)) {
                MethodParameterUtils.replaceUserIdIfNeeded(args, args.length - 1);
                return method.invoke(who, args);
            }

            throw new PackageManager.NameNotFoundException(packageName);
        }

        private Object createFakeInstallSourceInfo() {
            // Privacy-first: never leak host installer / store identity. Return an object with null fields.
            try {
                Class<?> cls = Class.forName("android.content.pm.InstallSourceInfo");
                Constructor<?>[] ctors = cls.getDeclaredConstructors();
                if (ctors == null || ctors.length == 0) {
                    return null;
                }
                for (Constructor<?> ctor : ctors) {
                    try {
                        ctor.setAccessible(true);
                        Class<?>[] types = ctor.getParameterTypes();
                        Object[] params = new Object[types.length];
                        for (int i = 0; i < types.length; i++) {
                            Class<?> t = types[i];
                            if (t == String.class) {
                                params[i] = null;
                            } else if (t == int.class || t == Integer.class) {
                                params[i] = 0;
                            } else if (t == boolean.class || t == Boolean.class) {
                                params[i] = false;
                            } else {
                                // SigningInfo / other parcelables: null
                                params[i] = null;
                            }
                        }
                        return ctor.newInstance(params);
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
            return null;
        }
    }

    @ProxyMethod("setComponentEnabledSetting")
    public static class SetComponentEnabledSetting extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            ComponentName componentName = (ComponentName) args[0];
            if (componentName == null) {
                throw new IllegalArgumentException("Component name is required");
            }
            String packageName = componentName != null ? componentName.getPackageName() : null;
            if (packageName != null && BlackBoxCore.get().isInstalled(packageName, BlackBoxCore.getUserId())) {
                BlackBoxCore.getBPackageManager().setComponentEnabledSetting(
                        componentName, (Integer) args[1], (Integer) args[2], BlackBoxCore.getUserId());
                return null;
            }
            if (packageName != null && AppSystemEnv.isOpenPackage(packageName)) {
                MethodParameterUtils.replaceUserIdIfNeeded(args, 3);
                return method.invoke(who, args);
            }
            throw new PackageManager.NameNotFoundException(packageName);
        }
    }

    @ProxyMethod("setApplicationEnabledSetting")
    public static class SetApplicationEnabledSetting extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String packageName = (String) args[0];
            if (packageName != null && BlackBoxCore.get().isInstalled(packageName, BlackBoxCore.getUserId())) {
                BlackBoxCore.getBPackageManager().setApplicationEnabledSetting(
                        packageName, (Integer) args[1], (Integer) args[2], BlackBoxCore.getUserId());
                return null;
            }
            if (packageName != null && AppSystemEnv.isOpenPackage(packageName)) {
                MethodParameterUtils.replaceUserIdIfNeeded(args, 3);
                return method.invoke(who, args);
            }
            throw new PackageManager.NameNotFoundException(packageName);
        }
    }

    @ProxyMethod("getApplicationEnabledSetting")
    public static class GetApplicationEnabledSetting extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String packageName = (String) args[0];
            if (packageName != null && BlackBoxCore.get().isInstalled(packageName, BlackBoxCore.getUserId())) {
                return BlackBoxCore.getBPackageManager()
                        .getApplicationEnabledSetting(packageName, BlackBoxCore.getUserId());
            }
            if (packageName != null && AppSystemEnv.isOpenPackage(packageName)) {
                MethodParameterUtils.replaceUserIdIfNeeded(args, args.length - 1);
                return method.invoke(who, args);
            }
            throw new PackageManager.NameNotFoundException(packageName);
        }
    }

    @ProxyMethod("getComponentEnabledSetting")
    public static class GetComponentEnabledSetting extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            ComponentName componentName = (ComponentName) args[0];
            String packageName = componentName != null ? componentName.getPackageName() : null;
            if (packageName != null && BlackBoxCore.get().isInstalled(packageName, BlackBoxCore.getUserId())) {
                return BlackBoxCore.getBPackageManager()
                        .getComponentEnabledSetting(componentName, BlackBoxCore.getUserId());
            }
            if (packageName != null && AppSystemEnv.isOpenPackage(packageName)) {
                MethodParameterUtils.replaceUserIdIfNeeded(args, args.length - 1);
                return method.invoke(who, args);
            }
            throw new PackageManager.NameNotFoundException(
                    componentName != null ? componentName.flattenToString() : null);
        }
    }

    @ProxyMethod("getPackageInfo")
    public static class GetPackageInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String packageName = (String) args[0];
            int flags = MethodParameterUtils.toInt(args[1]);

            // Samsung Health SaSDK should not detect the host Samsung Account package unless the
            // explicit per-app fallback toggle is enabled.
            if (shouldHideHostSamsungAccountForSamsungHealth(packageName)) {
                return null;
            }
            
            
            if ("com.android.vending".equals(packageName)
                    && !BlackBoxCore.get().isInstalled(packageName, BlackBoxCore.getUserId())) {
                // Play Store not cloned into this profile: report a
                // placeholder so GMS availability checks pass, but
                // always carry the host package's real signatures.
                // Finsky self-update reads signatures[] unconditionally
                // and crashes on a null array (mvp21 root cause).
                PackageInfo fake = createFakeGooglePlayServicesPackageInfo();
                PackageInfo real = tryGetRealHostPackageInfo(who, method, args, flags);
                if (real != null) {
                    attachSigningInfo(fake, real);
                    if (real.versionName != null) {
                        fake.versionName = real.versionName;
                    }
                    fake.versionCode = real.versionCode;
                    try {
                        fake.setLongVersionCode(real.getLongVersionCode());
                    } catch (Throwable ignored) {
                    }
                }
                return fake;
            }
            
            PackageInfo packageInfo = BlackBoxCore.getBPackageManager().getPackageInfo(packageName, flags, BlackBoxCore.getUserId());
            if (packageInfo != null) {
                
                if (packageInfo.requestedPermissions != null && packageInfo.requestedPermissionsFlags != null) {
                    for (int i = 0; i < packageInfo.requestedPermissions.length; i++) {
                        String perm = packageInfo.requestedPermissions[i];
                        if (perm != null && (GuestPermissionUtils.isNormalProtection(perm)
                                || perm.equals(android.Manifest.permission.RECORD_AUDIO)
                                || perm.equals("android.permission.FOREGROUND_SERVICE_MICROPHONE")
                                || perm.equals(android.Manifest.permission.MODIFY_AUDIO_SETTINGS)
                                || perm.equals(android.Manifest.permission.CAPTURE_AUDIO_OUTPUT))) {
                            packageInfo.requestedPermissionsFlags[i] |= PackageInfo.REQUESTED_PERMISSION_GRANTED;
                        }
                    }
                }
                ensureSigningInfo(packageInfo, packageName, flags, who, method, args);
                markSystemIfGms(packageInfo.applicationInfo);
                rewritePaths(packageInfo);
                return packageInfo;
            }
            if (AppSystemEnv.isOpenPackage(packageName)) {
                MethodParameterUtils.replaceUserIdIfNeeded(args, args.length - 1);
                return method.invoke(who, args);
            }
            return null;
        }

        private static final int FLAG_GET_SIGNATURES = 0x00000040;
        private static final int FLAG_GET_SIGNING_CERTIFICATES = 0x08000000;

        private boolean isGmsComponent(String packageName) {
            return "com.android.vending".equals(packageName)
                    || "com.google.android.gms".equals(packageName)
                    || "com.google.android.gsf".equals(packageName);
        }

        /**
         * Guarantee non-empty signatures/signingInfo on every
         * PackageInfo handed to a guest. The container PM only fills
         * them when the caller passes GET_SIGNATURES /
         * GET_SIGNING_CERTIFICATES, and the old vending placeholder
         * never filled them at all; Finsky (and other GMS code)
         * reads signatures[] without a null check and crashes.
         * Source order: container package (cloned GMS keeps the host
         * original signature, ordinary apps their APK signature),
         * then the real host package, then the APK archive itself.
         * GMS components always get signatures attached; other apps
         * when they asked for them or already carry an empty array.
         */
        private void ensureSigningInfo(PackageInfo info, String packageName, int flags,
                                       Object who, Method method, Object[] args) {
            if (info == null) {
                return;
            }
            boolean want = isGmsComponent(packageName)
                    || (flags & (FLAG_GET_SIGNATURES | FLAG_GET_SIGNING_CERTIFICATES)) != 0
                    || info.signatures != null;
            if (!want) {
                return;
            }
            boolean haveSignatures = info.signatures != null && info.signatures.length > 0;
            boolean haveSigningInfo = false;
            try {
                haveSigningInfo = info.signingInfo != null
                        && info.signingInfo.getApkContentsSigners() != null
                        && info.signingInfo.getApkContentsSigners().length > 0;
            } catch (Throwable ignored) {
            }
            if (haveSignatures && haveSigningInfo) {
                return;
            }
            int sigFlags = flags | FLAG_GET_SIGNATURES | FLAG_GET_SIGNING_CERTIFICATES;
            try {
                PackageInfo fromContainer = BlackBoxCore.getBPackageManager()
                        .getPackageInfo(packageName, sigFlags, BlackBoxCore.getUserId());
                attachSigningInfo(info, fromContainer);
            } catch (Throwable ignored) {
            }
            if (info.signatures == null || info.signatures.length == 0 || info.signingInfo == null) {
                attachSigningInfo(info, tryGetRealHostPackageInfo(who, method, args, sigFlags));
            }
            if ((info.signatures == null || info.signatures.length == 0 || info.signingInfo == null)
                    && info.applicationInfo != null && info.applicationInfo.sourceDir != null) {
                try {
                    PackageInfo archive = BlackBoxCore.getPackageManager()
                            .getPackageArchiveInfo(info.applicationInfo.sourceDir, sigFlags);
                    attachSigningInfo(info, archive);
                } catch (Throwable ignored) {
                }
            }
            // mvp25: getPackageArchiveInfo above asks the real system
            // PM to parse a file inside the host app's private data
            // dir, which system_server cannot read -- it silently
            // returns null, so cloned vending kept signatures=[] and
            // GMS's 0p check failed. Parse the APK in-process instead
            // (guest runs as host uid and can read the container file).
            if ((info.signatures == null || info.signatures.length == 0)
                    && info.applicationInfo != null && info.applicationInfo.sourceDir != null) {
                try {
                    android.content.pm.Signature[] fromArchive =
                            top.niunaijun.blackbox.core.system.pm.PackageManagerCompat
                                    .parseArchiveSignatures(info.applicationInfo.sourceDir);
                    if (fromArchive != null && fromArchive.length > 0) {
                        info.signatures = fromArchive;
                    }
                } catch (Throwable ignored) {
                }
            }
            // Last resort for the GMS trio: they share the Google
            // signer, and the host usually has at least gms installed
            // even when vending is absent on the host. Same fallback
            // hasSigningCertificate already uses.
            if ((info.signatures == null || info.signatures.length == 0)
                    && isGmsComponent(packageName)) {
                for (String hostPkg : new String[]{"com.google.android.gms",
                        "com.android.vending", "com.google.android.gsf"}) {
                    try {
                        PackageInfo host = BlackBoxCore.getContext().getPackageManager()
                                .getPackageInfo(hostPkg,
                                        PackageManager.GET_SIGNING_CERTIFICATES);
                        attachSigningInfo(info, host);
                    } catch (Throwable ignored) {
                    }
                    if (info.signatures != null && info.signatures.length > 0) {
                        break;
                    }
                }
            }
            // Derive signingInfo from signatures if still missing, so
            // both representations agree.
            if (info.signingInfo == null && info.signatures != null
                    && info.signatures.length > 0) {
                try {
                    android.content.pm.PackageParser.SigningDetails details =
                            android.content.pm.PackageParser.SigningDetails.UNKNOWN;
                    black.android.content.pm.BRPackageParserSigningDetails.get(details)
                            ._set_signatures(info.signatures);
                    info.signingInfo = black.android.content.pm.BRSigningInfo.get()._new(details);
                } catch (Throwable ignored) {
                }
            }
            if (info.signatures == null) {
                // Never hand back a null array: callers iterate it
                // unchecked. Empty is still wrong, but survivable;
                // the sources above should have filled real values.
                info.signatures = new android.content.pm.Signature[0];
            }
            if (info.signatures.length == 0) {
                Slog.w(TAG, "GetPackageInfo: no signatures available for " + packageName);
            }
            if (isGmsComponent(packageName)) {
                android.util.Log.i("LoginDiag", "getPackageInfo pkg=" + packageName
                        + " flags=0x" + Integer.toHexString(flags)
                        + " sigLen=" + info.signatures.length
                        + " signingInfo=" + (info.signingInfo != null)
                        + " appUid=" + (info.applicationInfo != null
                                ? info.applicationInfo.uid : -1)
                        + " appFlags=0x" + (info.applicationInfo != null
                                ? Integer.toHexString(info.applicationInfo.flags) : "?")
                        + " inProcess=" + BActivityThread.getAppProcessName());
            }
        }

        private PackageInfo tryGetRealHostPackageInfo(Object who, Method method, Object[] args, int flags) {
            try {
                Object[] argsCopy = args != null ? args.clone() : null;
                if (argsCopy == null || argsCopy.length < 2) {
                    return null;
                }
                int wantFlags = flags | FLAG_GET_SIGNATURES | FLAG_GET_SIGNING_CERTIFICATES;
                // IPackageManager flags are long on modern Android;
                // preserve the boxed type or reflection invoke fails.
                argsCopy[1] = argsCopy[1] instanceof Long
                        ? (Object) Long.valueOf(wantFlags) : (Object) Integer.valueOf(wantFlags);
                MethodParameterUtils.replaceUserIdIfNeeded(argsCopy, argsCopy.length - 1);
                Object out = method.invoke(who, argsCopy);
                return (out instanceof PackageInfo) ? (PackageInfo) out : null;
            } catch (Throwable ignored) {
            }
            return null;
        }

        private void attachSigningInfo(PackageInfo target, PackageInfo source) {
            if (target == null || source == null) {
                return;
            }
            if (source == null) {
                return;
            }
            try {
                if (target.signingInfo == null && source.signingInfo != null) {
                    target.signingInfo = source.signingInfo;
                }
            } catch (Throwable ignored) {
            }
            try {
                if ((target.signatures == null || target.signatures.length == 0)
                        && source.signatures != null && source.signatures.length > 0) {
                    target.signatures = source.signatures;
                }
            } catch (Throwable ignored) {
            }
            // signingInfo present but legacy signatures[] missing
            // (or vice versa): derive one from the other.
            try {
                if ((target.signatures == null || target.signatures.length == 0)
                        && target.signingInfo != null
                        && target.signingInfo.getApkContentsSigners() != null
                        && target.signingInfo.getApkContentsSigners().length > 0) {
                    target.signatures = target.signingInfo.getApkContentsSigners();
                }
            } catch (Throwable ignored) {
            }
        }
        
        private PackageInfo createFakeGooglePlayServicesPackageInfo() {
            PackageInfo packageInfo = new PackageInfo();
            packageInfo.packageName = "com.android.vending";
            packageInfo.versionName = "33.8.16-21";
            packageInfo.versionCode = 83381621;
            
            ApplicationInfo appInfo = new ApplicationInfo();
            appInfo.packageName = "com.android.vending";
            appInfo.name = "Google Play Store";
            appInfo.flags = ApplicationInfo.FLAG_SYSTEM;
            appInfo.uid = 10001; 
            packageInfo.applicationInfo = appInfo;
            
            Slog.d(TAG, "GetPackageInfo: Providing fake Google Play Services info");
            return packageInfo;
        }
    }

    @ProxyMethod("getPackageUid")
    public static class GetPackageUid extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String packageName = args != null && args.length > 0 ? (String) args[0] : null;
            if (packageName == null) {
                return method.invoke(who, args);
            }

            int userId = BActivityThread.getUserId();
            if (BlackBoxCore.get().isInstalled(packageName, userId)) {
                ApplicationInfo applicationInfo = BlackBoxCore.getBPackageManager()
                        .getApplicationInfo(packageName, 0, userId);
                if (applicationInfo != null) {
                    return applicationInfo.uid;
                }
                throw new PackageManager.NameNotFoundException(packageName);
            }

            if (BlackBoxCore.getHostPkg().equals(packageName) || AppSystemEnv.isOpenPackage(packageName)) {
                MethodParameterUtils.replaceUserIdIfNeeded(args, args.length - 1);
                return method.invoke(who, args);
            }
            throw new PackageManager.NameNotFoundException(packageName);
        }
    }

    @ProxyMethod("getProviderInfo")
    public static class GetProviderInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            ComponentName componentName = (ComponentName) args[0];
            int flags = MethodParameterUtils.toInt(args[1]);
            ProviderInfo providerInfo = BlackBoxCore.getBPackageManager().getProviderInfo(componentName, flags, BlackBoxCore.getUserId());
            if (providerInfo != null)
                return providerInfo;
            if (AppSystemEnv.isOpenPackage(componentName)) {
                MethodParameterUtils.replaceUserIdIfNeeded(args, args.length - 1);
                return method.invoke(who, args);
            }
            return null;
        }
    }

    @ProxyMethod("getReceiverInfo")
    public static class GetReceiverInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            ComponentName componentName = (ComponentName) args[0];
            int flags = MethodParameterUtils.toInt(args[1]);
            ActivityInfo receiverInfo = BlackBoxCore.getBPackageManager().getReceiverInfo(componentName, flags, BlackBoxCore.getUserId());
            if (receiverInfo != null)
                return receiverInfo;
            if (AppSystemEnv.isOpenPackage(componentName)) {
                MethodParameterUtils.replaceUserIdIfNeeded(args, args.length - 1);
                return method.invoke(who, args);
            }
            return null;
        }
    }

    @ProxyMethod("getActivityInfo")
    public static class GetActivityInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            ComponentName componentName = (ComponentName) args[0];
            int flags = MethodParameterUtils.toInt(args[1]);
            ActivityInfo activityInfo = BlackBoxCore.getBPackageManager().getActivityInfo(componentName, flags, BlackBoxCore.getUserId());
            if (activityInfo != null)
                return activityInfo;
            if (AppSystemEnv.isOpenPackage(componentName)) {
                MethodParameterUtils.replaceUserIdIfNeeded(args, args.length - 1);
                return method.invoke(who, args);
            }
            return null;
        }
    }

    @ProxyMethod("getServiceInfo")
    public static class GetServiceInfo extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            ComponentName componentName = (ComponentName) args[0];
            int flags = MethodParameterUtils.toInt(args[1]);
            ServiceInfo serviceInfo = BlackBoxCore.getBPackageManager().getServiceInfo(componentName, flags, BlackBoxCore.getUserId());
            if (serviceInfo != null)
                return serviceInfo;
            if (AppSystemEnv.isOpenPackage(componentName)) {
                MethodParameterUtils.replaceUserIdIfNeeded(args, args.length - 1);
                return method.invoke(who, args);
            }
            return null;
        }
    }


    // Cloned GMS components are system apps on the host; inside the
    // container they install as ordinary packages and lose
    // FLAG_SYSTEM. GMS's authenticator checks the caller is a 0p
    // (first-party/system) app and rejects addAccount otherwise
    // ("Only 0p apps are allowed to call this API", mvp22).
    static boolean isGmsComponentPkg(String packageName) {
        return "com.android.vending".equals(packageName)
                || "com.google.android.gms".equals(packageName)
                || "com.google.android.gsf".equals(packageName);
    }

    static void markSystemIfGms(ApplicationInfo info) {
        if (info != null && isGmsComponentPkg(info.packageName)) {
            info.flags |= ApplicationInfo.FLAG_SYSTEM
                    | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP;
        }
    }

    // mvp25 identity helpers: virtual uids/packages only exist in the
    // container PM. Any identity query that passthroughs to the real
    // PM with a virtual uid (10010) or a cloned package the host does
    // not have answers for a different app (or nothing), which is how
    // GMS's 0p verification kept failing without ever touching the
    // checkSignatures/hasSigningCertificate hooks.
    static String packageForVirtualUid(int uid) {
        try {
            if (uid == BlackBoxCore.getHostUid()) {
                return BActivityThread.getAppPackageName();
            }
            String[] pkgs = BlackBoxCore.getBPackageManager().getPackagesForUid(uid);
            if (pkgs != null && pkgs.length > 0) {
                return pkgs[0];
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    static android.content.pm.Signature[] containerSignatures(String pkg) {
        if (pkg == null) {
            return null;
        }
        try {
            PackageInfo info = BlackBoxCore.getBPackageManager().getPackageInfo(pkg,
                    PackageManager.GET_SIGNATURES | PackageManager.GET_SIGNING_CERTIFICATES,
                    BlackBoxCore.getUserId());
            if (info != null) {
                if (info.signatures != null && info.signatures.length > 0) {
                    return info.signatures;
                }
                if (info.signingInfo != null
                        && info.signingInfo.getApkContentsSigners() != null
                        && info.signingInfo.getApkContentsSigners().length > 0) {
                    return info.signingInfo.getApkContentsSigners();
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    static boolean signaturesMatch(android.content.pm.Signature[] a,
                                   android.content.pm.Signature[] b) {
        if (a == null || b == null || a.length == 0 || b.length == 0) {
            return false;
        }
        for (android.content.pm.Signature sa : a) {
            for (android.content.pm.Signature sb : b) {
                if (sa != null && sb != null
                        && java.util.Arrays.equals(sa.toByteArray(), sb.toByteArray())) {
                    return true;
                }
            }
        }
        return false;
    }

    @ProxyMethod("checkSignatures")
    public static class CheckSignatures extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String a = args != null && args.length > 0 ? String.valueOf(args[0]) : null;
            String b = args != null && args.length > 1 ? String.valueOf(args[1]) : null;
            // Cloned GMS components keep the host original Google
            // signature, so they do match each other; the container
            // PM cannot always prove it from stored settings.
            if (isGmsComponentPkg(a) && isGmsComponentPkg(b)) {
                android.util.Log.i("LoginDiag", "checkSignatures " + a + " vs " + b + " -> MATCH");
                return PackageManager.SIGNATURE_MATCH;
            }
            // Container packages: compare container signatures. The
            // real PM may not have the cloned package at all.
            android.content.pm.Signature[] sigA = containerSignatures(a);
            android.content.pm.Signature[] sigB = containerSignatures(b);
            if (sigA != null || sigB != null) {
                int result = signaturesMatch(sigA, sigB)
                        ? PackageManager.SIGNATURE_MATCH
                        : PackageManager.SIGNATURE_NO_MATCH;
                android.util.Log.i("LoginDiag", "checkSignatures " + a + " vs " + b
                        + " -> container " + result);
                return result;
            }
            android.util.Log.i("LoginDiag", "checkSignatures " + a + " vs " + b + " -> passthrough");
            try {
                return method.invoke(who, args);
            } catch (Throwable t) {
                return PackageManager.SIGNATURE_NO_MATCH;
            }
        }
    }

    @ProxyMethod("checkUidSignatures")
    public static class CheckUidSignatures extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int uid1 = args != null && args.length > 0 ? MethodParameterUtils.toInt(args[0]) : -1;
            int uid2 = args != null && args.length > 1 ? MethodParameterUtils.toInt(args[1]) : -1;
            String a = packageForVirtualUid(uid1);
            String b = packageForVirtualUid(uid2);
            int result;
            if (a != null && b != null) {
                if ((isGmsComponentPkg(a) && isGmsComponentPkg(b)) || a.equals(b)
                        || signaturesMatch(containerSignatures(a), containerSignatures(b))) {
                    result = PackageManager.SIGNATURE_MATCH;
                } else {
                    result = PackageManager.SIGNATURE_NO_MATCH;
                }
            } else if (uid1 < android.os.Process.FIRST_APPLICATION_UID
                    && uid2 < android.os.Process.FIRST_APPLICATION_UID) {
                try {
                    Object r = method.invoke(who, args);
                    result = r instanceof Integer ? (Integer) r
                            : PackageManager.SIGNATURE_NO_MATCH;
                } catch (Throwable t) {
                    result = PackageManager.SIGNATURE_NO_MATCH;
                }
            } else {
                // Virtual uid unknown to the container: do not let the
                // real PM answer for whatever host app owns that uid.
                result = PackageManager.SIGNATURE_NO_MATCH;
            }
            android.util.Log.i("LoginDiag", "checkUidSignatures uid1=" + uid1 + " (" + a
                    + ") uid2=" + uid2 + " (" + b + ") -> " + result
                    + " inProcess=" + BActivityThread.getAppProcessName());
            return result;
        }
    }

    @ProxyMethod("getNameForUid")
    public static class GetNameForUid extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int uid = args != null && args.length > 0 ? MethodParameterUtils.toInt(args[0]) : -1;
            String name = packageForVirtualUid(uid);
            if (name == null && uid >= 0
                    && uid < android.os.Process.FIRST_APPLICATION_UID) {
                try {
                    Object r = method.invoke(who, args);
                    name = r != null ? String.valueOf(r) : null;
                } catch (Throwable ignored) {
                }
            }
            // Unknown virtual uid: return null instead of the real
            // PM's answer for a host app that happens to own the uid.
            android.util.Log.i("LoginDiag", "getNameForUid uid=" + uid + " -> " + name
                    + " inProcess=" + BActivityThread.getAppProcessName());
            return name;
        }
    }

    @ProxyMethod("getPackageGids")
    public static class GetPackageGids extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String pkg = args != null && args.length > 0 ? String.valueOf(args[0]) : null;
            try {
                if (pkg != null && BlackBoxCore.get().isInstalled(pkg, BlackBoxCore.getUserId())) {
                    return new int[0];
                }
            } catch (Throwable ignored) {
            }
            try {
                return method.invoke(who, args);
            } catch (Throwable t) {
                return new int[0];
            }
        }
    }

    @ProxyMethod("hasSigningCertificate")
    public static class HasSigningCertificate extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // Two overloads share this name: (String pkg, ...) and
            // (int uid, ...). The uid form carries a VIRTUAL uid;
            // passthrough to the real PM answers for a host app.
            String pkg = null;
            int uidArg = -1;
            if (args != null && args.length > 0 && args[0] instanceof Number) {
                uidArg = MethodParameterUtils.toInt(args[0]);
                pkg = packageForVirtualUid(uidArg);
            } else if (args != null && args.length > 0) {
                pkg = String.valueOf(args[0]);
            }
            byte[] cert = args != null && args.length > 1 && args[1] instanceof byte[]
                    ? (byte[]) args[1] : null;
            int type = args != null && args.length > 2 ? MethodParameterUtils.toInt(args[2]) : -1;
            boolean result = false;
            if (cert != null && pkg != null) {
                android.content.pm.Signature[] sigs = containerSignatures(pkg);
                if (sigs != null) {
                    for (android.content.pm.Signature sig : sigs) {
                        if (sig != null && java.util.Arrays.equals(sig.toByteArray(), cert)) {
                            result = true;
                            break;
                        }
                    }
                }
            }
            if (!result && uidArg < 0) {
                try {
                    Object r = method.invoke(who, args);
                    result = Boolean.TRUE.equals(r);
                } catch (Throwable ignored) {
                }
            }
            if (!result && isGmsComponentPkg(pkg) && cert != null) {
                // Cloned GMS components keep the host Google signature;
                // the real PM cannot answer for the guest package, so
                // compare against the host GMS components' certificates.
                for (String hostPkg : new String[]{"com.google.android.gms",
                        "com.android.vending", "com.google.android.gsf"}) {
                    try {
                        PackageInfo host = BlackBoxCore.getContext().getPackageManager()
                                .getPackageInfo(hostPkg,
                                        PackageManager.GET_SIGNING_CERTIFICATES);
                        if (host != null && host.signingInfo != null) {
                            android.content.pm.Signature[] sigs =
                                    host.signingInfo.getApkContentsSigners();
                            if (sigs != null) {
                                for (android.content.pm.Signature sig : sigs) {
                                    if (java.util.Arrays.equals(sig.toByteArray(), cert)) {
                                        result = true;
                                        break;
                                    }
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    if (result) break;
                }
            }
            android.util.Log.i("LoginDiag", "hasSigningCertificate pkg=" + pkg
                    + " uidArg=" + uidArg
                    + " type=" + type + " certLen=" + (cert != null ? cert.length : -1)
                    + " -> " + result
                    + " inProcess=" + BActivityThread.getAppProcessName());
            return result;
        }
    }

    @ProxyMethod("getInstalledApplications")
    public static class GetInstalledApplications extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int flags = MethodParameterUtils.toInt(args[0]);
            List<ApplicationInfo> installedApplications = BlackBoxCore.getBPackageManager().getInstalledApplications(flags, BlackBoxCore.getUserId());
            if (installedApplications != null) {
                for (ApplicationInfo info : installedApplications) {
                    markSystemIfGms(info);
                    rewritePaths(info);
                }
            }
            return ParceledListSliceCompat.create(method, installedApplications);
        }
    }

    @ProxyMethod("getInstalledPackages")
    public static class GetInstalledPackages extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int flags = MethodParameterUtils.toInt(args[0]);
            List<PackageInfo> installedPackages = BlackBoxCore.getBPackageManager().getInstalledPackages(flags, BlackBoxCore.getUserId());
            if (installedPackages != null) {
                GetPackageInfo filler = new GetPackageInfo();
                for (PackageInfo info : installedPackages) {
                    if (info != null) {
                        filler.ensureSigningInfo(info, info.packageName, flags, who, null, null);
                    }
                    if (info != null) markSystemIfGms(info.applicationInfo);
                    rewritePaths(info);
                }
            }
            return ParceledListSliceCompat.create(method, installedPackages);
        }
    }

    @ProxyMethod("getApplicationInfo")
    public static class GetApplicationInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String packageName = (String) args[0];

            int flags = MethodParameterUtils.toInt(args[1]);

            if (shouldHideHostSamsungAccountForSamsungHealth(packageName)) {
                return null;
            }



            ApplicationInfo applicationInfo = BlackBoxCore.getBPackageManager().getApplicationInfo(packageName, flags, BlackBoxCore.getUserId());
            if (applicationInfo != null) {
                markSystemIfGms(applicationInfo);
                rewritePaths(applicationInfo);
                return applicationInfo;
            }
            if (AppSystemEnv.isOpenPackage(packageName)) {
                MethodParameterUtils.replaceUserIdIfNeeded(args, args.length - 1);
                return method.invoke(who, args);
            }
            return null;
        }
    }

    @ProxyMethod("queryContentProviders")
    public static class QueryContentProviders extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int flags = MethodParameterUtils.toInt(args[2]);
            List<ProviderInfo> providers = BlackBoxCore.getBPackageManager().
                    queryContentProviders(BlackBoxCore.getAppProcessName(), BlackBoxCore.getBUid(), flags, BlackBoxCore.getUserId());
            return ParceledListSliceCompat.create(method, providers);
        }
    }

    @ProxyMethod("queryIntentActivities")
    public static class QueryIntentActivities extends MethodHook {
        @Override
        @SuppressWarnings("unchecked")
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Intent intent = MethodParameterUtils.getFirstParam(args, Intent.class);
            String type = MethodParameterUtils.getFirstParam(args, String.class);
            Integer flags = MethodParameterUtils.getFirstParam(args, Integer.class);

            List<ResolveInfo> resolves = BlackBoxCore.getBPackageManager()
                    .queryIntentActivities(intent, flags, type, BActivityThread.getUserId());

            if (resolves != null && !resolves.isEmpty()) {
                if (shouldHideHostSamsungAccountForSamsungHealthCaller()) {
                    resolves = filterOutSamsungAccountActivities(resolves);
                }
                if (BuildCompat.isN()) {
                    return ParceledListSliceCompat.create(method, resolves);
                }
                return resolves;
            }

            MethodParameterUtils.replaceUserIdIfNeeded(args, args.length - 1);
            Object hostOut = method.invoke(who, args);

            if (!shouldHideHostSamsungAccountForSamsungHealthCaller()) {
                return hostOut;
            }

            List<ResolveInfo> hostList = null;
            if (hostOut instanceof List) {
                hostList = (List<ResolveInfo>) hostOut;
            } else if (ParceledListSliceCompat.isParceledListSlice(hostOut)) {
                try {
                    hostList = Reflector.with(hostOut).method("getList").call();
                } catch (Throwable ignored) {
                }
            }

            hostList = filterOutSamsungAccountActivities(hostList);
            if (hostList == null) {
                return hostOut;
            }
            if (BuildCompat.isN()) {
                return ParceledListSliceCompat.create(method, hostList);
            }
            return hostList;
        }
    }

    @ProxyMethod("queryIntentReceivers")
    public static class QueryBroadcastReceivers extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Intent intent = MethodParameterUtils.getFirstParam(args, Intent.class);
            String type = MethodParameterUtils.getFirstParam(args, String.class);
            Integer flags = MethodParameterUtils.getFirstParam(args, Integer.class);
            List<ResolveInfo> resolves = BlackBoxCore.getBPackageManager().queryBroadcastReceivers(intent, flags, type, BActivityThread.getUserId());
            Slog.d(TAG, "queryIntentReceivers count=" + (resolves == null ? 0 : resolves.size()));

            
            if (BuildCompat.isN()) {
                return ParceledListSliceCompat.create(method, resolves);
            }

            
            return resolves;
        }
    }

    @ProxyMethod("resolveContentProvider")
    public static class ResolveContentProvider extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String authority = (String) args[0];
            int flags = MethodParameterUtils.toInt(args[1]);
            if (BlackBoxMediaContract.PUBLIC_AUTHORITY.equals(authority)) {
                ProviderInfo providerInfo = BlackBoxCore.getPackageManager()
                        .resolveContentProvider(BlackBoxCore.getHostPkg() + ".blackbox.MediaProvider", flags);
                if (providerInfo != null) {
                    providerInfo = new ProviderInfo(providerInfo);
                    providerInfo.authority = BlackBoxMediaContract.PUBLIC_AUTHORITY;
                    return providerInfo;
                }
            }
            ProviderInfo providerInfo = BlackBoxCore.getBPackageManager().resolveContentProvider(authority, flags, BActivityThread.getUserId());
            if (providerInfo == null) {
                providerInfo = BlackBoxCore.getPackageManager().resolveContentProvider(authority, flags);
                if (providerInfo != null && AppSystemEnv.isOpenPackage(providerInfo.packageName)) {
                    return providerInfo;
                }
                return method.invoke(who, args);
            }
            return providerInfo;
        }
    }

    @ProxyMethod("canRequestPackageInstalls")
    public static class CanRequestPackageInstalls extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // mvp43: installs land in the container via the virtual
            // installer, so the host app's REQUEST_INSTALL_PACKAGES
            // state must not gate guest installers.
            return true;
        }
    }

    // mvp43: never hand guests the real PackageInstallerService --
    // it checkPackage()s the guest installer package against the
    // host uid and rejects every session call, so Play could not
    // install anything. Sessions run against the virtual installer
    // and commit into the container PM instead.
    @ProxyMethod("getPackageInstaller")
    public static class GetPackageInstaller extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object installer = VirtualPackageInstaller.asInterfaceProxy();
            if (installer != null) {
                return installer;
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getPackagesForUid")
    public static class GetPackagesForUid extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int origUid = (Integer) args[0];
            int uid = origUid;
            if (uid == BlackBoxCore.getHostUid()) {
                args[0] = BActivityThread.getBUid();
                uid = (int) args[0];
            }
            String[] packagesForUid = BlackBoxCore.getBPackageManager().getPackagesForUid(uid);
            Slog.d(TAG, args[0] + " , " + BActivityThread.getAppProcessName() + " GetPackagesForUid: " + Arrays.toString(packagesForUid));
            android.util.Log.i("LoginDiag", "getPackagesForUid origUid=" + origUid
                    + " uid=" + uid + " -> " + Arrays.toString(packagesForUid)
                    + " inProcess=" + BActivityThread.getAppProcessName());
            return packagesForUid;
        }
    }

    @ProxyMethod("getInstallerPackageName")
    public static class GetInstallerPackageName extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            
            return "com.android.vending";
        }
    }

    @ProxyMethod("getSharedLibraries")
    public static class GetSharedLibraries extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            
            return ParceledListSliceCompat.create(method, new ArrayList<>());
        }
    }

    @ProxyMethod("checkPermission")
    public static class SimpleAudioPermissionHook extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String permission = (String) args[0];
            String packageName = (String) args[1];
            
            
            if (grantVirtualLocation(permission)) {
                return PackageManager.PERMISSION_GRANTED;
            }
            // Install-time (normal) guest permissions: granted as at real
            // install; the real PM denies the unknown guest package,
            // INTERNET included (WebView ERR_CACHE_MISS, mvp32).
            if (GuestPermissionUtils.isVirtualGranted(packageName, permission)) {
                return PackageManager.PERMISSION_GRANTED;
            }
            if (isLocationPermission(permission)) {
                // Real-location mode: the guest package does not exist
                // in the real PM; the host package carries the grant.
                args[1] = BlackBoxCore.getHostPkg();
            }
            if (isAudioPermission(permission)) {
                Slog.d(TAG, "SimpleAudioPermissionHook: Granting audio permission: " + permission + " to " + packageName);
                return PackageManager.PERMISSION_GRANTED;
            }

            
            if (isStorageOrMediaPermission(permission)) {
                Slog.d(TAG, "SimpleAudioPermissionHook: Granting storage/media permission: " + permission + " to " + packageName);
                return PackageManager.PERMISSION_GRANTED;
            }
            
            
            if (isNotificationOrXiaomiPermission(permission)) {
                Slog.d(TAG, "SimpleAudioPermissionHook: Granting notification/Xiaomi permission: " + permission + " to " + packageName);
                return PackageManager.PERMISSION_GRANTED;
            }
            
            
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("checkSelfPermission")
    public static class CheckSelfPermission extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String permission = (String) args[0];
            String packageName = (String) args[1];
            
            
            if (grantVirtualLocation(permission)) {
                return PackageManager.PERMISSION_GRANTED;
            }
            // Install-time (normal) guest permissions: granted as at real
            // install; the real PM denies the unknown guest package,
            // INTERNET included (WebView ERR_CACHE_MISS, mvp32).
            if (GuestPermissionUtils.isVirtualGranted(packageName, permission)) {
                return PackageManager.PERMISSION_GRANTED;
            }
            if (isLocationPermission(permission)) {
                // Real-location mode: the guest package does not exist
                // in the real PM; the host package carries the grant.
                args[1] = BlackBoxCore.getHostPkg();
            }
            if (isAudioPermission(permission)) {
                Slog.d(TAG, "CheckSelfPermission: Granting audio permission: " + permission + " to " + packageName);
                return PackageManager.PERMISSION_GRANTED;
            }

            
            if (isStorageOrMediaPermission(permission)) {
                Slog.d(TAG, "CheckSelfPermission: Granting storage/media permission: " + permission + " to " + packageName);
                return PackageManager.PERMISSION_GRANTED;
            }
            
            
            if (isNotificationOrXiaomiPermission(permission)) {
                Slog.d(TAG, "CheckSelfPermission: Granting notification/Xiaomi permission: " + permission + " to " + packageName);
                return PackageManager.PERMISSION_GRANTED;
            }
            
            
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("shouldShowRequestPermissionRationale")
    public static class ShouldShowRequestPermissionRationale extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String permission = (String) args[0];
            String packageName = (String) args[1];
            
            
            if (grantVirtualLocation(permission)) {
                return false;
            }
            if (isLocationPermission(permission)) {
                args[1] = BlackBoxCore.getHostPkg();
            }
            if (isAudioPermission(permission)) {
                Slog.d(TAG, "ShouldShowRequestPermissionRationale: Not showing rationale for audio permission: " + permission);
                return false;
            }

            
            if (isStorageOrMediaPermission(permission)) {
                Slog.d(TAG, "ShouldShowRequestPermissionRationale: Not showing rationale for storage/media permission: " + permission);
                return false;
            }
            
            
            if (isNotificationOrXiaomiPermission(permission)) {
                Slog.d(TAG, "ShouldShowRequestPermissionRationale: Not showing rationale for notification/Xiaomi permission: " + permission);
                return false;
            }
            
            
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("requestPermissions")
    public static class RequestPermissions extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String[] permissions = (String[]) args[0];
            String packageName = (String) args[1];
            
            
            
            if (permissions != null) {
                Slog.d(TAG, "RequestPermissions: Allowing permission request flow for: " + java.util.Arrays.toString(permissions));
                // Virtual location on + location-only request: the
                // permission is already virtually granted (checkPermission
                // layers agree) and the Activity-level request is answered
                // in BaseInstrumentationDelegate. Do not forward the
                // virtual package name to the real package manager.
                boolean allLocation = permissions.length > 0;
                for (String permission : permissions) {
                    if (!isLocationPermission(permission)) {
                        allLocation = false;
                        break;
                    }
                }
                if (allLocation && grantVirtualLocation(permissions[0])) {
                    return null;
                }
                if (allLocation) {
                    // Real-location mode: let the system dialog grant
                    // the host package, which carries real location.
                    args[1] = BlackBoxCore.getHostPkg();
                }
            }

            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getDrawable")
    public static class DisableIconLoading extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            
            Slog.d(TAG, "Blocking icon loading to prevent resource errors");
            return null; 
        }
    }

    

    private static boolean isLocationPermission(String permission) {
        return android.Manifest.permission.ACCESS_FINE_LOCATION.equals(permission)
                || android.Manifest.permission.ACCESS_COARSE_LOCATION.equals(permission)
                || "android.permission.ACCESS_BACKGROUND_LOCATION".equals(permission);
    }

    private static boolean grantVirtualLocation(String permission) {
        // When virtual location is on, the container is the location
        // provider: report the permission granted so SDKs start their
        // listener instead of waiting on a system dialog that cannot
        // grant a virtual package. AppOps already returns MODE_ALLOWED.
        try {
            return isLocationPermission(permission) && BLocationManager.isFakeLocationEnable();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isStorageOrMediaPermission(String permission) {
        if (permission == null) return false;
        
        if (permission.equals(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                || permission.equals(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            return true;
        }
        
        if (permission.equals(android.Manifest.permission.READ_MEDIA_AUDIO)
                || permission.equals(android.Manifest.permission.READ_MEDIA_VIDEO)
                || permission.equals(android.Manifest.permission.READ_MEDIA_IMAGES)
                || permission.equals("android.permission.READ_MEDIA_VISUAL")
                || permission.equals("android.permission.READ_MEDIA_AURAL")
                || permission.equals(android.Manifest.permission.ACCESS_MEDIA_LOCATION)) {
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

    
    private static boolean isAudioPermission(String permission) {
        if (permission == null) return false;
        return permission.equals(android.Manifest.permission.RECORD_AUDIO)
                || permission.equals(android.Manifest.permission.CAPTURE_AUDIO_OUTPUT)
                || permission.equals(android.Manifest.permission.MODIFY_AUDIO_SETTINGS)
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
    
    
    private static boolean isNotificationOrXiaomiPermission(String permission) {
        if (permission == null) return false;
        
        
        if (permission.equals("android.permission.POST_NOTIFICATIONS")) {
            return true;
        }
        
        
        if (permission.equals("miui.permission.USE_INTERNAL_GENERAL_API") ||
            permission.equals("miui.permission.OPTIMIZE_POWER") ||
            permission.equals("miui.permission.RUN_IN_BACKGROUND") ||
            permission.equals("miui.permission.POST_NOTIFICATIONS") ||
            permission.equals("miui.permission.AUTO_START") ||
            permission.equals("miui.permission.BACKGROUND_POPUP_WINDOW") ||
            permission.equals("miui.permission.SHOW_WHEN_LOCKED") ||
            permission.equals("miui.permission.TURN_SCREEN_ON")) {
            return true;
        }
        
        return false;
    }

    @ProxyMethod("setSplashScreenTheme")
    public static class SetSplashScreenTheme extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            
            
            
            String packageName = args.length > 0 ? (String) args[0] : "unknown";
            Slog.d(TAG, "SetSplashScreenTheme: Bypassing UID check for package: " + packageName);
            
            
            boolean isXiaomi = BuildCompat.isMIUI() || 
                              Build.MANUFACTURER.toLowerCase().contains("xiaomi") ||
                              Build.BRAND.toLowerCase().contains("xiaomi") ||
                              Build.DISPLAY.toLowerCase().contains("hyperos");
                              
            if (isXiaomi) {
                Slog.d(TAG, "SetSplashScreenTheme: Detected Xiaomi/HyperOS, using enhanced bypass");
                
                return null;
            }
            
            
            try {
                return method.invoke(who, args);
            } catch (SecurityException e) {
                Slog.w(TAG, "SetSplashScreenTheme: SecurityException caught, bypassing: " + e.getMessage());
                return null;
            } catch (Exception e) {
                
                if (e.getCause() instanceof SecurityException) {
                    Slog.w(TAG, "SetSplashScreenTheme: SecurityException (wrapped) caught, bypassing: " + e.getCause().getMessage());
                    return null;
                }
                throw e; 
            }
        }
    }

    
    public static class XiaomiSecurityBypass extends MethodHook {
        private static final String[] XIAOMI_SECURITY_METHODS = {
            "setApplicationEnabledSetting",
            "setComponentEnabledSetting", 
            "setInstallLocation",
            "setInstallerPackageName",
            "setPackageStoppedState",
            "setSystemAppState",
            "setApplicationCategoryHint",
            "setApplicationHiddenSettingAsUser",
            "setBlockUninstallForUser",
            "setDefaultBrowserPackageNameAsUser",
            "setDistractingPackageRestrictionsAsUser",
            "setPackagesSuspendedAsUser",
            "setUpdateAvailable",
            "setRequiredForSystemUser",
            "setSystemAppHiddenUntilInstalled",
            "setHarmfulAppWarningEnabled",
            "setKeepUninstalledPackages",
            "verifyIntentFilter",
            "verifyPendingInstall",
            "extendVerificationTimeout",
            "setDefaultHomeActivity",
            "resetApplicationPreferences",
            "clearApplicationProfileData",
            "clearApplicationUserData",
            "deleteApplicationCacheFiles",
            "deleteApplicationCacheFilesAsUser",
            "freeStorageAndNotify",
            "freeStorage",
            "movePackage",
            "movePackageToSd",
            "movePrimaryStorage"
        };

        @Override
        public boolean isEnable() {
            
            return BuildCompat.isMIUI() || 
                   Build.MANUFACTURER.toLowerCase().contains("xiaomi") ||
                   Build.BRAND.toLowerCase().contains("xiaomi") ||
                   Build.DISPLAY.toLowerCase().contains("hyperos");
        }

        @Override
        public String getMethodName() {
            return null; 
        }

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String methodName = method.getName();
            
            
            for (String securityMethod : XIAOMI_SECURITY_METHODS) {
                if (securityMethod.equals(methodName)) {
                    Slog.d(TAG, "XiaomiSecurityBypass: Intercepting " + methodName + " on Xiaomi/HyperOS");
                    
                    
                    if (method.getReturnType() == void.class) {
                        return null;
                    }
                    
                    else if (method.getReturnType() == boolean.class) {
                        return true;
                    }
                    
                    else if (method.getReturnType() == int.class) {
                        return 0;
                    }
                    
                    else {
                        return null;
                    }
                }
            }
            
            
            try {
                return method.invoke(who, args);
            } catch (SecurityException e) {
                Slog.w(TAG, "XiaomiSecurityBypass: SecurityException in " + methodName + ", bypassing: " + e.getMessage());
                
                if (method.getReturnType() == boolean.class) {
                    return false;
                } else if (method.getReturnType() == int.class) {
                    return -1;
                } else {
                    return null;
                }
            } catch (Exception e) {
                if (e.getCause() instanceof SecurityException) {
                    Slog.w(TAG, "XiaomiSecurityBypass: SecurityException (wrapped) in " + methodName + ", bypassing: " + e.getCause().getMessage());
                    if (method.getReturnType() == boolean.class) {
                        return false;
                    } else if (method.getReturnType() == int.class) {
                        return -1;
                    } else {
                        return null;
                    }
                }
                throw e;
            }
        }
    }
}
