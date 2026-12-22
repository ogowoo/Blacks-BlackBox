package top.niunaijun.blackbox.fake.device;

import android.app.Activity;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.LocaleList;
import android.text.TextUtils;
import android.util.DisplayMetrics;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.TimeZone;

import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.core.IOCore;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Applies the virtual phone's environment to a virtual app process:
 * timezone/locale defaults, display Configuration/DisplayMetrics,
 * standard-looking ApplicationInfo paths and a virtual /proc/meminfo.
 *
 * Everything here runs only inside the guest process (beforeCreateApplication
 * and activity creation), so the host app's own timezone/locale/display are
 * never touched. Each step is isolated: a failure in one surface must not
 * take down the others or the guest app.
 */
public final class VirtualEnvironment {
    private static final String TAG = "VirtualEnvironment";

    private VirtualEnvironment() {
    }

    public static void apply(int userId, DeviceSpoofProfile profile, Context guestContext) {
        try {
            applyRegionDefaults(userId);
        } catch (Throwable e) {
            Slog.w(TAG, "region apply failed: " + e.getMessage());
        }
        if (VirtualParamsManager.isHwScreenEnabled(userId)) {
            // Guest resources only. Patching ActivityThread's shared
            // Configuration and the system Resources (mvp5) also rewrites
            // values the framework itself uses for window/activity setup;
            // a density that disagrees with the real window can trigger
            // relayout/config churn in map SDKs. DisplayInfo/WindowManager
            // reporting hooks still cover the size/DPI read paths.
            if (guestContext != null) {
                try {
                    patchResources(guestContext.getResources(), userId, profile);
                } catch (Throwable e) {
                    Slog.w(TAG, "guest resources patch failed: " + e.getMessage());
                }
            }
        }
        if (VirtualParamsManager.isHwMemoryEnabled(userId)) {
            try {
                installMeminfoRedirect(userId, profile);
            } catch (Throwable e) {
                Slog.w(TAG, "meminfo redirect failed: " + e.getMessage());
            }
        }
        if (guestContext != null && VirtualParamsManager.isStandardPathsEnabled(userId)) {
            try {
                applyStandardPaths(userId, guestContext);
            } catch (Throwable e) {
                Slog.w(TAG, "standard paths failed: " + e.getMessage());
            }
        }
    }

    /** Re-assert region + display reporting for a freshly created activity. */
    public static void patchActivity(Activity activity) {
        if (activity == null) return;
        try {
            int userId = VirtualParamsManager.currentUserId();
            applyRegionDefaults(userId);
            if (VirtualParamsManager.isHwScreenEnabled(userId)) {
                patchResources(activity.getResources(), userId,
                        DeviceSpoofManager.getProfile(userId));
            }
        } catch (Throwable e) {
            Slog.w(TAG, "activity patch failed: " + e.getMessage());
        }
    }

    // ---- Timezone / locale ----

    public static void applyRegionDefaults(int userId) {
        VirtualParamsManager.Region region = VirtualParamsManager.getRegion(userId);
        if (!region.isSet()) {
            return;
        }
        if (!region.timezoneId.isEmpty()) {
            TimeZone tz = TimeZone.getTimeZone(region.timezoneId);
            if (tz != null && region.timezoneId.equals(tz.getID())) {
                TimeZone.setDefault(tz);
                applyIcuTimeZone(region.timezoneId);
            } else {
                Slog.w(TAG, "unknown timezone id: " + region.timezoneId);
            }
        }
        if (!region.localeTag.isEmpty()) {
            Locale locale = parseLocale(region.localeTag);
            if (locale != null) {
                Locale.setDefault(locale);
                try {
                    Locale.setDefault(Locale.Category.DISPLAY, locale);
                    Locale.setDefault(Locale.Category.FORMAT, locale);
                } catch (Throwable ignored) {
                }
                try {
                    LocaleList.setDefault(new LocaleList(locale));
                } catch (Throwable ignored) {
                }
                applyIcuLocale(locale);
            }
        }
    }

    /** "ja_JP" / "zh-HK" / "en_US_POSIX" -> Locale, or null if unusable. */
    public static Locale parseLocale(String tag) {
        if (TextUtils.isEmpty(tag)) return null;
        String[] parts = tag.trim().replace('-', '_').split("_");
        if (parts.length == 0 || parts[0].length() < 2) return null;
        String lang = parts[0].toLowerCase(Locale.US);
        String country = parts.length > 1 ? parts[1].toUpperCase(Locale.US) : "";
        String variant = parts.length > 2 ? parts[2] : "";
        Locale locale = new Locale(lang, country, variant);
        return TextUtils.isEmpty(locale.getLanguage()) ? null : locale;
    }

    private static void applyIcuTimeZone(String timezoneId) {
        try {
            Class<?> icuTz = Class.forName("android.icu.util.TimeZone");
            Object tz = icuTz.getMethod("getTimeZone", String.class).invoke(null, timezoneId);
            icuTz.getMethod("setDefault", icuTz).invoke(null, tz);
        } catch (Throwable ignored) {
        }
    }

    private static void applyIcuLocale(Locale locale) {
        try {
            Class<?> ulocale = Class.forName("android.icu.util.ULocale");
            Object u = ulocale.getMethod("forLocale", Locale.class).invoke(null, locale);
            ulocale.getMethod("setDefault", ulocale).invoke(null, u);
        } catch (Throwable ignored) {
        }
    }

    // ---- Configuration / DisplayMetrics ----

    /**
     * Rewrite a Configuration to the virtual device + region. Only reported
     * values change; the real window keeps its real pixel size, so layout
     * still happens in the true window (apps sizing strictly by reported
     * px/dp may lay out slightly differently — the documented tradeoff).
     */
    public static void patchConfiguration(Configuration config, int userId,
                                          DeviceSpoofProfile profile) {
        if (config == null || profile == null) return;
        VirtualParamsManager.Region region = VirtualParamsManager.getRegion(userId);
        if (!region.localeTag.isEmpty()) {
            Locale locale = parseLocale(region.localeTag);
            if (locale != null) {
                config.setLocales(new LocaleList(locale));
                //noinspection deprecation
                config.locale = locale;
            }
        }
        VirtualParamsManager.Carrier carrier = VirtualParamsManager.getCarrier(userId);
        if (carrier.enabled) {
            config.mcc = carrier.mcc();
            config.mnc = carrier.mnc();
        }
        boolean landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE;
        config.densityDpi = profile.densityDpi;
        config.screenWidthDp = landscape ? profile.screenHeightDp() : profile.screenWidthDp();
        config.screenHeightDp = landscape ? profile.screenWidthDp() : profile.screenHeightDp();
        config.smallestScreenWidthDp = Math.min(profile.screenWidthDp(), profile.screenHeightDp());
    }

    public static void patchDisplayMetrics(DisplayMetrics dm, DeviceSpoofProfile profile,
                                           boolean landscape, float fontScale) {
        if (dm == null || profile == null) return;
        dm.widthPixels = landscape ? profile.screenHeightPx : profile.screenWidthPx;
        dm.heightPixels = landscape ? profile.screenWidthPx : profile.screenHeightPx;
        dm.densityDpi = profile.densityDpi;
        dm.density = profile.densityDpi / 160f;
        dm.scaledDensity = dm.density * (fontScale > 0 ? fontScale : 1f);
        dm.xdpi = profile.physicalPpi;
        dm.ydpi = profile.physicalPpi;
    }

    public static void patchResources(Resources res, int userId, DeviceSpoofProfile profile) {
        if (res == null || profile == null) return;
        Configuration config = new Configuration(res.getConfiguration());
        DisplayMetrics current = res.getDisplayMetrics();
        boolean landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
                || (current != null && current.widthPixels > current.heightPixels);
        patchConfiguration(config, userId, profile);
        DisplayMetrics dm = new DisplayMetrics();
        if (current != null) {
            dm.setTo(current);
        }
        patchDisplayMetrics(dm, profile, landscape, config.fontScale);
        // Deprecated but still the supported way to retarget a Resources
        // object's config+metrics in-process.
        //noinspection deprecation
        res.updateConfiguration(config, dm);
    }

    // ---- Standard app paths ----

    public static String standardDataDir(String packageName) {
        return "/data/user/0/" + packageName;
    }

    private static boolean containsBlackbox(String path) {
        return path != null && path.contains("/blackbox/");
    }

    /**
     * Rewrite the data-dir fields of an ApplicationInfo copy to standard
     * form. Only virtual apps (container paths) are touched; system/host
     * packages keep their real paths. Returns true when anything changed.
     *
     * sourceDir / splitSourceDirs / nativeLibraryDir are deliberately
     * NOT rewritten anywhere (mvp8): the engine itself queries
     * PackageManager.getApplicationInfo() in createPackageContext()
     * during bind, and the returned info is used to construct the
     * guest LoadedApk (mResDir / mLibDir / classloader paths). A fake
     * /data/app sourceDir there poisons resource and class loading
     * before any IO redirect for the fake path is installed, which is
     * the launch flash-back Walt saw with this switch on in mvp5-mvp7.
     * The container sourceDir therefore remains visible in PM copies
     * and in the live object; only data dirs are reported standard.
     */
    public static boolean rewriteApplicationInfo(ApplicationInfo info, int userId) {
        if (info == null || TextUtils.isEmpty(info.packageName)) return false;
        boolean virtual = containsBlackbox(info.dataDir) || containsBlackbox(info.sourceDir);
        if (!virtual) return false;
        rewriteDataDirs(info);
        return true;
    }

    private static void rewriteDataDirs(ApplicationInfo info) {
        String pkg = info.packageName;
        if (containsBlackbox(info.dataDir)) {
            info.dataDir = standardDataDir(pkg);
        }
        if (!TextUtils.isEmpty(info.deviceProtectedDataDir)
                && containsBlackbox(info.deviceProtectedDataDir)) {
            info.deviceProtectedDataDir = "/data/user_de/0/" + pkg;
        }
        Object credentialDir = getField(info, "credentialProtectedDataDir");
        if (credentialDir instanceof String
                && containsBlackbox((String) credentialDir)) {
            setField(info, "credentialProtectedDataDir", "/data/user_ce/0/" + pkg);
        }
    }

    /**
     * Bind-time side of standard paths: install IO redirects so the
     * reported standard data dirs resolve to the container dirs, but do
     * NOT mutate the live ApplicationInfo here. The live object is
     * shared with the engine (bindData.appInfo / LoadedApk) and
     * makeApplication + provider install still read it; reporting is
     * applied after Application.onCreate (see
     * applyStandardDataDirReporting). /data/user/0/<pkg> and
     * /data/data/<pkg> redirects are already installed by
     * IOCore.enableRedirect for every guest; addRedirect de-dupes.
     */
    private static void applyStandardPaths(int userId, Context guestContext) {
        ApplicationInfo info = guestContext.getApplicationInfo();
        if (info == null || TextUtils.isEmpty(info.packageName)) return;
        String pkg = info.packageName;
        IOCore io = IOCore.get();
        addRedirectIfExists(io, standardDataDir(pkg), info.dataDir);
        addRedirectIfExists(io, "/data/data/" + pkg, info.dataDir);
        if (!TextUtils.isEmpty(info.deviceProtectedDataDir)) {
            addRedirectIfExists(io, "/data/user_de/0/" + pkg, info.deviceProtectedDataDir);
        }
        Object credentialDir = getField(info, "credentialProtectedDataDir");
        if (credentialDir instanceof String && !((String) credentialDir).isEmpty()) {
            addRedirectIfExists(io, "/data/user_ce/0/" + pkg, (String) credentialDir);
        }
        Slog.d(TAG, "standard path redirects installed for " + pkg
                + " (live ApplicationInfo untouched at bind time)");
    }

    /**
     * After Application.onCreate: report standard data dirs on the live
     * ApplicationInfo, so getApplicationInfo().dataDir reads
     * /data/user/0/<pkg>. LoadedApk's cached mDataDirFile is untouched,
     * so Context.getDataDir()/getFilesDir()/SharedPreferences keep
     * resolving to the container dir, and the standard path itself
     * resolves through the IO redirects installed at bind time.
     */
    public static void applyStandardDataDirReporting(Context context) {
        try {
            if (context == null) return;
            ApplicationInfo info = context.getApplicationInfo();
            if (info == null || TextUtils.isEmpty(info.packageName)) return;
            if (!containsBlackbox(info.dataDir) && !containsBlackbox(info.sourceDir)) return;
            rewriteDataDirs(info);
            Slog.d(TAG, "standard dataDir reporting applied for " + info.packageName
                    + ": dataDir=" + info.dataDir);
        } catch (Throwable e) {
            Slog.w(TAG, "standard dataDir reporting failed: " + e.getMessage());
        }
    }

    private static void addRedirectIfExists(IOCore io, String fake, String real) {
        if (TextUtils.isEmpty(fake) || TextUtils.isEmpty(real)) return;
        if (fake.equals(real)) return;
        if (new File(real).exists()) {
            io.addRedirect(fake, real);
        }
    }

    // ---- /proc/meminfo ----

    private static String sRealMeminfo;
    private static boolean sMeminfoRedirectInstalled;

    /**
     * Point /proc/meminfo at a generated file whose MemTotal (and scaled
     * companions) match the device preset. Covers both Java reads (OsStub
     * path redirect) and native fopen (native IO hook). Other /proc files
     * (cpuinfo etc.) remain real — a documented boundary.
     */
    private static synchronized void installMeminfoRedirect(int userId, DeviceSpoofProfile profile) {
        if (sRealMeminfo == null) {
            sRealMeminfo = readFile("/proc/meminfo");
        }
        if (TextUtils.isEmpty(sRealMeminfo)) return;
        String virtual = scaleMeminfo(sRealMeminfo, profile.ramTotalKb);
        File dir = new File(HostParamsStore.hostFilesDir(), "host-params");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        File file = new File(dir, "meminfo-user" + userId + ".txt");
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(virtual.getBytes(StandardCharsets.US_ASCII));
        } catch (Throwable e) {
            Slog.w(TAG, "meminfo write failed: " + e.getMessage());
            return;
        }
        if (!sMeminfoRedirectInstalled) {
            IOCore.get().addRedirect("/proc/meminfo", file.getAbsolutePath());
            sMeminfoRedirectInstalled = true;
        }
    }

    static String scaleMeminfo(String real, long virtualTotalKb) {
        long realTotalKb = 0;
        String[] lines = real.split("\n");
        for (String line : lines) {
            if (line.startsWith("MemTotal:")) {
                realTotalKb = parseKb(line);
                break;
            }
        }
        if (realTotalKb <= 0) return real;
        double ratio = (double) virtualTotalKb / (double) realTotalKb;
        StringBuilder out = new StringBuilder(real.length());
        for (String line : lines) {
            int colon = line.indexOf(':');
            if (colon <= 0 || !line.trim().endsWith("kB")) {
                out.append(line).append('\n');
                continue;
            }
            String key = line.substring(0, colon).trim();
            long value = parseKb(line);
            long scaled;
            if (key.equals("MemTotal")) {
                scaled = virtualTotalKb;
            } else if (key.equals("VmallocTotal") || key.equals("Hugepagesize")
                    || key.startsWith("DirectMap")) {
                scaled = value;
            } else {
                scaled = Math.round(value * ratio);
                if (scaled > virtualTotalKb && !key.startsWith("Swap")
                        && !key.equals("CommitLimit") && !key.equals("Committed_AS")) {
                    scaled = virtualTotalKb;
                }
            }
            out.append(key).append(':');
            String num = String.valueOf(scaled);
            for (int i = num.length(); i < 12; i++) {
                out.append(' ');
            }
            out.append(num).append(" kB\n");
        }
        return out.toString();
    }

    private static long parseKb(String line) {
        try {
            String[] parts = line.substring(line.indexOf(':') + 1).trim().split("\\s+");
            return Long.parseLong(parts[0]);
        } catch (Throwable e) {
            return 0;
        }
    }

    private static String readFile(String path) {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new FileReader(path))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
        } catch (Throwable e) {
            return null;
        }
        return sb.toString();
    }

    // ---- reflection helpers ----

    public static Object getField(Object target, String name) {
        if (target == null) return null;
        Class<?> clazz = target.getClass();
        while (clazz != null) {
            try {
                Field f = clazz.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException e) {
                clazz = clazz.getSuperclass();
            } catch (Throwable e) {
                return null;
            }
        }
        return null;
    }

    public static boolean setField(Object target, String name, Object value) {
        if (target == null) return false;
        Class<?> clazz = target.getClass();
        while (clazz != null) {
            try {
                Field f = clazz.getDeclaredField(name);
                f.setAccessible(true);
                f.set(target, value);
                return true;
            } catch (NoSuchFieldException e) {
                clazz = clazz.getSuperclass();
            } catch (Throwable e) {
                return false;
            }
        }
        return false;
    }

    public static Method findMethod(Class<?> clazz, String name, Class<?>... params) {
        Class<?> c = clazz;
        while (c != null) {
            try {
                Method m = c.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException e) {
                c = c.getSuperclass();
            } catch (Throwable e) {
                return null;
            }
        }
        return null;
    }

    /** Current virtual user id, for proxies. */
    public static int currentUserId() {
        try {
            return BActivityThread.getUserId();
        } catch (Throwable e) {
            return 0;
        }
    }
}
