package top.niunaijun.blackbox.fake.device;

/**
 * One consistent virtual-device identity: Build fields plus the hardware
 * reporting specs (screen, RAM, sensor set) that belong to the same device,
 * so every surface an app can read tells the same story.
 */
public class DeviceSpoofProfile {
    public final String manufacturer;
    public final String brand;
    public final String model;
    public final String device;
    public final String product;
    public final String board;
    public final String hardware;
    public final String fingerprint;
    /** Build.VERSION.RELEASE value reported to virtual apps. */
    public final String versionRelease;
    /** Build.VERSION.INCREMENTAL value; must match the fingerprint tail. */
    public final String versionIncremental;
    public final String serial;
    public final String androidId;

    /** Preset id this profile came from ("pixel8" / "pixel9" / "s24" / "custom"). */
    public final String presetId;
    /** Reported display size in portrait orientation. */
    public final int screenWidthPx;
    public final int screenHeightPx;
    /** Reported logical density (DisplayMetrics.densityDpi / Configuration). */
    public final int densityDpi;
    /** Reported physical ppi (DisplayMetrics.xdpi/ydpi). */
    public final float physicalPpi;
    /** Reported total RAM in KiB, as /proc/meminfo MemTotal would show. */
    public final long ramTotalKb;
    /** ActivityManager.getMemoryClass() value in MB. */
    public final int memoryClassMb;
    /** ActivityManager.getLargeMemoryClass() value in MB. */
    public final int largeMemoryClassMb;
    /** Sensor catalog id: "pixel8" / "pixel9" / "s24". */
    public final String sensorSetId;

    // Pixel 8 hardware specs, used as the fallback for custom profiles.
    public static final int DEFAULT_SCREEN_W = 1080;
    public static final int DEFAULT_SCREEN_H = 2400;
    public static final int DEFAULT_DENSITY_DPI = 420;
    public static final float DEFAULT_PPI = 428f;
    public static final long DEFAULT_RAM_KB = 7650432L;
    public static final int DEFAULT_MEMORY_CLASS_MB = 256;
    public static final int DEFAULT_LARGE_MEMORY_CLASS_MB = 512;

    public DeviceSpoofProfile(
            String manufacturer,
            String brand,
            String model,
            String device,
            String product,
            String fingerprint,
            String serial,
            String androidId
    ) {
        this(manufacturer, brand, model, device, product, device, device,
                fingerprint, "", "", serial, androidId);
    }

    public DeviceSpoofProfile(
            String manufacturer,
            String brand,
            String model,
            String device,
            String product,
            String board,
            String hardware,
            String fingerprint,
            String versionRelease,
            String versionIncremental,
            String serial,
            String androidId
    ) {
        this(manufacturer, brand, model, device, product, board, hardware,
                fingerprint, versionRelease, versionIncremental, serial, androidId,
                "custom", DEFAULT_SCREEN_W, DEFAULT_SCREEN_H, DEFAULT_DENSITY_DPI,
                DEFAULT_PPI, DEFAULT_RAM_KB, DEFAULT_MEMORY_CLASS_MB,
                DEFAULT_LARGE_MEMORY_CLASS_MB, "pixel8");
    }

    public DeviceSpoofProfile(
            String manufacturer,
            String brand,
            String model,
            String device,
            String product,
            String board,
            String hardware,
            String fingerprint,
            String versionRelease,
            String versionIncremental,
            String serial,
            String androidId,
            String presetId,
            int screenWidthPx,
            int screenHeightPx,
            int densityDpi,
            float physicalPpi,
            long ramTotalKb,
            int memoryClassMb,
            int largeMemoryClassMb,
            String sensorSetId
    ) {
        this.manufacturer = manufacturer;
        this.brand = brand;
        this.model = model;
        this.device = device;
        this.product = product;
        this.board = board;
        this.hardware = hardware;
        this.fingerprint = fingerprint;
        this.versionRelease = versionRelease;
        this.versionIncremental = versionIncremental;
        this.serial = serial;
        this.androidId = androidId;
        this.presetId = presetId;
        this.screenWidthPx = screenWidthPx;
        this.screenHeightPx = screenHeightPx;
        this.densityDpi = densityDpi;
        this.physicalPpi = physicalPpi;
        this.ramTotalKb = ramTotalKb;
        this.memoryClassMb = memoryClassMb;
        this.largeMemoryClassMb = largeMemoryClassMb;
        this.sensorSetId = sensorSetId;
    }

    public long ramTotalBytes() {
        return ramTotalKb * 1024L;
    }

    /** Width in dp at the reported density, for Configuration.screenWidthDp. */
    public int screenWidthDp() {
        return Math.round(screenWidthPx * 160f / densityDpi);
    }

    public int screenHeightDp() {
        return Math.round(screenHeightPx * 160f / densityDpi);
    }
}
