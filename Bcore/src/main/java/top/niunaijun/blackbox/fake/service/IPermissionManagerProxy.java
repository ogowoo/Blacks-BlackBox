package top.niunaijun.blackbox.fake.service;

import android.Manifest;
import android.content.pm.PackageManager;

import java.lang.reflect.Method;

import black.android.app.BRActivityThread;
import black.android.app.BRContextImpl;
import black.android.os.BRServiceManager;
import black.android.permission.BRIPermissionManagerStub;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.fake.frameworks.BLocationManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.fake.service.base.ValueMethodProxy;
import top.niunaijun.blackbox.utils.GuestPermissionUtils;
import top.niunaijun.blackbox.utils.Reflector;
import top.niunaijun.blackbox.utils.compat.BuildCompat;


public class IPermissionManagerProxy extends BinderInvocationStub {
    public static final String TAG = "IPermissionManagerProxy";

    private static final String P = "permissionmgr";

    public IPermissionManagerProxy() {
        super(BRServiceManager.get().getService(P));
    }

    @Override
    protected Object getWho() {
        return BRIPermissionManagerStub.get().asInterface(BRServiceManager.get().getService(P));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService("permissionmgr");
        BRActivityThread.getWithException()._set_sPermissionManager(proxyInvocation);
        disablePermissionCaches();
    }

    // PermissionManager.checkPermission()/checkPackageNamePermission() cache
    // results in-process (PropertyInvalidatedCache) and only invalidate on
    // real package-info changes. A virtual-location toggle is not such a
    // change, so a DENIED cached before enabling (or GRANTED cached before
    // disabling) would stick for the life of the guest process and disagree
    // with AppOps/request callbacks. Disable both caches in guest processes
    // so every check recomputes through our hooks. Fail-open: older/newer
    // framework shapes simply skip.
    private static void disablePermissionCaches() {
        try {
            Class<?> pm = Class.forName("android.permission.PermissionManager");
            try {
                pm.getMethod("disablePermissionCache").invoke(null);
            } catch (Throwable ignored) {
            }
            try {
                pm.getMethod("disablePackageNamePermissionCache").invoke(null);
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onBindMethod() {
        super.onBindMethod();
        addMethodHook(new ValueMethodProxy("addPermissionAsync", true));
        addMethodHook(new ValueMethodProxy("addPermission", true));
        addMethodHook(new ValueMethodProxy("performDexOpt", true));
        addMethodHook(new ValueMethodProxy("performDexOptIfNeeded", false));
        addMethodHook(new ValueMethodProxy("performDexOptSecondary", true));
        addMethodHook(new ValueMethodProxy("addOnPermissionsChangeListener", 0));
        addMethodHook(new ValueMethodProxy("removeOnPermissionsChangeListener", 0));
        addMethodHook(new ValueMethodProxy("checkDeviceIdentifierAccess", false));
        addMethodHook(new CheckPermission());
        addMethodHook(new CheckUidPermission());
        addMethodHook(new ShouldShowRequestPermissionRationale());
        addMethodHook(new IsPermissionRevokedByPolicy());
        addMethodHook(new IsPermissionRevokedByPolicy());
        if (BuildCompat.isOreo()) {
            addMethodHook(new ValueMethodProxy("notifyDexLoad", 0));
            addMethodHook(new ValueMethodProxy("notifyPackageUse", 0));
            addMethodHook(new ValueMethodProxy("setInstantAppCookie", false));
            addMethodHook(new ValueMethodProxy("isInstantApp", false));
        }
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }


    private static boolean isLocationPermission(String permission) {
        return Manifest.permission.ACCESS_FINE_LOCATION.equals(permission)
                || Manifest.permission.ACCESS_COARSE_LOCATION.equals(permission)
                || "android.permission.ACCESS_BACKGROUND_LOCATION".equals(permission);
    }

    private static boolean grantVirtualLocation(String permission) {
        // PackageManager.checkPermission(perm, pkg) routes through
        // PermissionManager.checkPackageNamePermission() ->
        // IPermissionManager.checkPermission(pkgName, permName,
        // persistentDeviceId, userId). Without this hook an app that
        // checks via PackageManager sees the real (denied) state even
        // when virtual location is on, then calls requestPermissions()
        // and waits on a system dialog that cannot grant a virtual
        // package. Keep this layer consistent with
        // IPackageManagerProxy/IActivityManagerProxy.
        // NOTE: Context.checkSelfPermission does NOT come through here;
        // it goes PermissionManager.checkPermission() ->
        // IActivityManager.checkPermissionForDevice(), hooked in
        // IActivityManagerProxy.
        try {
            return isLocationPermission(permission) && BLocationManager.isFakeLocationEnable();
        } catch (Throwable ignored) {
            return false;
        }
    }

    // Real-location mode (no effective virtual coordinate): location
    // permission state lives on the host package/uid, since the guest
    // package does not exist in the real permission manager. Rewrite
    // the identity args so checks agree with the host grant that the
    // real request dialog produces.
    private static void rewriteRealLocationIdentity(Object[] args) {
        try {
            if (!isLocationPermission(permissionArg(args))
                    || BLocationManager.isFakeLocationEnable()) {
                return;
            }
            if (args != null && args.length > 0) {
                if (args[0] instanceof String) {
                    args[0] = BlackBoxCore.getHostPkg();
                } else if (args[0] instanceof Integer) {
                    args[0] = BlackBoxCore.getHostUid();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // IPermissionManager argument order is package-first, unlike
    // IPackageManager/IActivityManager which are permission-first:
    //   checkPermission(pkgName, permName, persistentDeviceId, userId)
    //   checkUidPermission(uid, permName, persistentDeviceId)
    //   shouldShowRequestPermissionRationale(pkgName, permName, ...)
    //   isPermissionRevokedByPolicy(pkgName, permName, ...)
    // mvp8 read args[0] as the permission, so it compared the package
    // name (or, for checkUidPermission, cast an Integer to String) and
    // never matched a location permission. The permission is args[1].
    private static String permissionArg(Object[] args) {
        if (args != null && args.length > 1 && args[1] instanceof String) {
            return (String) args[1];
        }
        if (args != null && args.length > 0 && args[0] instanceof String) {
            return (String) args[0];
        }
        return null;
    }

    @ProxyMethod("checkPermission")
    public static class CheckPermission extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (grantVirtualLocation(permissionArg(args))) {
                return PackageManager.PERMISSION_GRANTED;
            }
            // Install-time (normal) permissions declared by the guest are
            // granted, as at real install. Without this the real service
            // answers DENIED for the unknown guest package -- including
            // INTERNET, which makes WebView fail loads with
            // ERR_CACHE_MISS (mvp32).
            if (args != null && args.length > 0 && args[0] instanceof String
                    && GuestPermissionUtils.isVirtualGranted(
                            (String) args[0], permissionArg(args))) {
                return PackageManager.PERMISSION_GRANTED;
            }
            rewriteRealLocationIdentity(args);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("checkUidPermission")
    public static class CheckUidPermission extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (grantVirtualLocation(permissionArg(args))) {
                return PackageManager.PERMISSION_GRANTED;
            }
            if (args != null && args.length > 0 && args[0] instanceof Integer) {
                try {
                    String[] pkgs = BlackBoxCore.getBPackageManager()
                            .getPackagesForUid((Integer) args[0]);
                    if (pkgs != null) {
                        for (String pkg : pkgs) {
                            if (GuestPermissionUtils.isVirtualGranted(
                                    pkg, permissionArg(args))) {
                                return PackageManager.PERMISSION_GRANTED;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            rewriteRealLocationIdentity(args);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("shouldShowRequestPermissionRationale")
    public static class ShouldShowRequestPermissionRationale extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (grantVirtualLocation(permissionArg(args))) {
                return false;
            }
            // Preserve the previous behaviour for other permissions:
            // query rationale for the host package (args[0]).
            top.niunaijun.blackbox.utils.MethodParameterUtils.replaceFirstAppPkg(args);
            rewriteRealLocationIdentity(args);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("isPermissionRevokedByPolicy")
    public static class IsPermissionRevokedByPolicy extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (grantVirtualLocation(permissionArg(args))) {
                return false;
            }
            rewriteRealLocationIdentity(args);
            return method.invoke(who, args);
        }
    }
}
