package top.niunaijun.blackbox.utils;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;

import java.util.concurrent.ConcurrentHashMap;

import top.niunaijun.blackbox.BlackBoxCore;

/**
 * Install-time (normal protection level) permissions declared by a guest
 * package are granted at install on a real device. Inside the container
 * the guest package does not exist in the real permission manager, so
 * PackageManager.checkPermission(perm, guestPkg) /
 * IPermissionManager.checkPermission(guestPkg, perm) fell through to the
 * real service and answered DENIED for every permission -- including
 * INTERNET. Java sockets never noticed (the host uid carries the inet
 * group, so Gaode/HRMS networking worked), but WebView/Chromium checks
 * the embedding app's INTERNET permission through PackageManager and
 * fails every load with net::ERR_CACHE_MISS when it is missing
 * (mvp31 logcat: Via pid 19688, "FA: App is missing INTERNET permission",
 * qq.com ERR_CACHE_MISS while ConnectivityManager reported a validated
 * Wi-Fi network).
 *
 * Rule: a guest package that declares a normal-protection permission is
 * granted it, exactly as at real install time. Dangerous permissions
 * are untouched -- those keep their existing paths (host grant,
 * virtual-location grant, request flow).
 *
 * mvp38: virtual system components (cloned GMS trio / FLAG_SYSTEM
 * installs, ApplicationInfo.FLAG_SYSTEM in the container PM) also hold
 * the signature-protection permissions they declare, as they do on a
 * real device where they are platform-signed privileged apps. Without
 * this, BackupManager.isBackupServiceActive() -- a client-side static
 * that enforces android.permission.BACKUP before its binder call --
 * threw SecurityException in GoogleServicesActivity.onCreate
 * (POST_ADD_ACCOUNT), killing the add-account flow after the account
 * was already written, so Play got RESULT_CANCELED and stayed on the
 * login button. This only answers virtual permission checks; real
 * services still see the host uid, and the privileged binder services
 * behind such checks (backup, usagestats) are virtualized neutrally
 * (IBackupManagerProxy / IUsageStatsManagerProxy), so no host state
 * is read or changed. Normal guest apps declaring a signature
 * permission gain nothing: FLAG_SYSTEM is required.
 */
public final class GuestPermissionUtils {
    private GuestPermissionUtils() {
    }

    private static final ConcurrentHashMap<String, Boolean> CACHE =
            new ConcurrentHashMap<>();

    /** True if {@code pkg} is a container guest declaring {@code perm}
     *  and the permission is install-time (normal) protection. */
    public static boolean isInstallTimeGranted(String pkg, String perm) {
        if (pkg == null || perm == null) {
            return false;
        }
        String key = pkg + '\n' + perm;
        Boolean cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        boolean granted = compute(pkg, perm);
        CACHE.put(key, granted);
        return granted;
    }

    /** Install-time normal grant, or signature grant for a virtual
     *  system component declaring the permission (mvp38). */
    public static boolean isVirtualGranted(String pkg, String perm) {
        if (isInstallTimeGranted(pkg, perm)) {
            return true;
        }
        if (pkg == null || perm == null) {
            return false;
        }
        String key = pkg + '\n' + perm;
        Boolean cached = SYSTEM_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        boolean granted = computeSystem(pkg, perm);
        SYSTEM_CACHE.put(key, granted);
        return granted;
    }

    private static final ConcurrentHashMap<String, Boolean> SYSTEM_CACHE =
            new ConcurrentHashMap<>();

    private static boolean computeSystem(String pkg, String perm) {
        try {
            if (!isSignatureProtection(perm) || !isVirtualSystemPackage(pkg)) {
                return false;
            }
            PackageInfo info = BlackBoxCore.getBPackageManager()
                    .getPackageInfo(pkg, PackageManager.GET_PERMISSIONS,
                            BlackBoxCore.getUserId());
            if (info == null || info.requestedPermissions == null) {
                return false;
            }
            for (String requested : info.requestedPermissions) {
                if (perm.equals(requested)) {
                    Slog.i("PermDiag", "virtual-system signature grant "
                            + perm + " -> " + pkg);
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean isVirtualSystemPackage(String pkg) {
        try {
            ApplicationInfo ai = BlackBoxCore.getBPackageManager()
                    .getApplicationInfo(pkg, 0, BlackBoxCore.getUserId());
            return ai != null
                    && (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private static final ConcurrentHashMap<String, Boolean> SIGNATURE_CACHE =
            new ConcurrentHashMap<>();

    public static boolean isSignatureProtection(String perm) {
        if (perm == null) {
            return false;
        }
        Boolean cached = SIGNATURE_CACHE.get(perm);
        if (cached != null) {
            return cached;
        }
        boolean signature = false;
        try {
            PermissionInfo info = BlackBoxCore.getContext().getPackageManager()
                    .getPermissionInfo(perm, 0);
            if (info != null) {
                int base = info.protectionLevel & PermissionInfo.PROTECTION_MASK_BASE;
                signature = base == PermissionInfo.PROTECTION_SIGNATURE;
            }
        } catch (Throwable ignored) {
        }
        SIGNATURE_CACHE.put(perm, signature);
        return signature;
    }

    private static boolean compute(String pkg, String perm) {
        try {
            if (!isNormalProtection(perm)) {
                return false;
            }
            PackageInfo info = BlackBoxCore.getBPackageManager()
                    .getPackageInfo(pkg, PackageManager.GET_PERMISSIONS,
                            BlackBoxCore.getUserId());
            if (info == null || info.requestedPermissions == null) {
                return false;
            }
            for (String requested : info.requestedPermissions) {
                if (perm.equals(requested)) {
                    Slog.i("PermDiag", "install-time grant " + perm + " -> " + pkg);
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    private static final ConcurrentHashMap<String, Boolean> NORMAL_CACHE =
            new ConcurrentHashMap<>();

    /** Normal-protection check against the real permission definitions.
     *  Unknown/custom permissions (not defined on the host) are not
     *  install-time granted here. */
    public static boolean isNormalProtection(String perm) {
        if (perm == null) {
            return false;
        }
        Boolean cached = NORMAL_CACHE.get(perm);
        if (cached != null) {
            return cached;
        }
        boolean normal = false;
        try {
            PermissionInfo info = BlackBoxCore.getContext().getPackageManager()
                    .getPermissionInfo(perm, 0);
            if (info != null) {
                int base = info.protectionLevel & PermissionInfo.PROTECTION_MASK_BASE;
                normal = base == PermissionInfo.PROTECTION_NORMAL;
            }
        } catch (Throwable ignored) {
        }
        NORMAL_CACHE.put(perm, normal);
        return normal;
    }
}
