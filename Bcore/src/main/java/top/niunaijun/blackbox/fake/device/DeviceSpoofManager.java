package top.niunaijun.blackbox.fake.device;

import android.content.Context;
import android.text.TextUtils;
import android.util.AtomicFile;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.core.NativeCore;
import top.niunaijun.blackbox.utils.Md5Utils;
import top.niunaijun.blackbox.utils.Slog;

public final class DeviceSpoofManager {
    private static final String TAG = "DeviceSpoofManager";
    private static final String PREFS_NAME = "DeviceSpoofProfiles";

    private static final String KEY_MANUFACTURER = "manufacturer_";
    private static final String KEY_MODEL = "model_";
    private static final String KEY_BRAND = "brand_";
    private static final String KEY_DEVICE = "device_";
    private static final String KEY_PRODUCT = "product_";
    private static final String KEY_FINGERPRINT = "fingerprint_";
    private static final String KEY_BOARD = "board_";
    private static final String KEY_HARDWARE = "hardware_";
    private static final String KEY_VERSION_RELEASE = "version_release_";
    private static final String KEY_VERSION_INCREMENTAL = "version_incremental_";
    private static final String KEY_SERIAL = "serial_";
    private static final String KEY_ANDROID_ID = "android_id_";
    private static final String KEY_PRESET_ID = "preset_id_";
    private static final String KEY_SCREEN_W = "screen_w_";
    private static final String KEY_SCREEN_H = "screen_h_";
    private static final String KEY_DENSITY_DPI = "density_dpi_";
    private static final String KEY_PHYSICAL_PPI = "physical_ppi_";
    private static final String KEY_RAM_KB = "ram_kb_";
    private static final String KEY_MEMORY_CLASS = "memory_class_";
    private static final String KEY_LARGE_MEMORY_CLASS = "large_memory_class_";
    private static final String KEY_SENSOR_SET = "sensor_set_";
    private static final String GENERATED_ANDROID_IDS_DIR = "device-spoof-android-ids";
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private DeviceSpoofManager() {
    }

    // HostParamsStore, not SharedPreferences: prefs paths drift inside
    // virtual app processes (dataDir swapped), so UI saves never arrived.
    private static Map<String, String> prefs() {
        return HostParamsStore.readAll(PREFS_NAME);
    }

    public static DeviceSpoofProfile getProfile(int userId) {
        DeviceSpoofProfile defaults = getDefaultProfile(userId);
        Map<String, String> prefs = prefs();
        return new DeviceSpoofProfile(
                valueOrDefault(prefs.get(KEY_MANUFACTURER + userId), defaults.manufacturer),
                valueOrDefault(prefs.get(KEY_BRAND + userId), defaults.brand),
                valueOrDefault(prefs.get(KEY_MODEL + userId), defaults.model),
                valueOrDefault(prefs.get(KEY_DEVICE + userId), defaults.device),
                valueOrDefault(prefs.get(KEY_PRODUCT + userId), defaults.product),
                valueOrDefault(prefs.get(KEY_BOARD + userId), defaults.board),
                valueOrDefault(prefs.get(KEY_HARDWARE + userId), defaults.hardware),
                valueOrDefault(prefs.get(KEY_FINGERPRINT + userId), defaults.fingerprint),
                valueOrDefault(prefs.get(KEY_VERSION_RELEASE + userId), defaults.versionRelease),
                valueOrDefault(prefs.get(KEY_VERSION_INCREMENTAL + userId), defaults.versionIncremental),
                valueOrDefault(prefs.get(KEY_SERIAL + userId), defaults.serial),
                valueOrDefault(prefs.get(KEY_ANDROID_ID + userId), defaults.androidId),
                valueOrDefault(prefs.get(KEY_PRESET_ID + userId), defaults.presetId),
                intOrDefault(prefs.get(KEY_SCREEN_W + userId), defaults.screenWidthPx),
                intOrDefault(prefs.get(KEY_SCREEN_H + userId), defaults.screenHeightPx),
                intOrDefault(prefs.get(KEY_DENSITY_DPI + userId), defaults.densityDpi),
                floatOrDefault(prefs.get(KEY_PHYSICAL_PPI + userId), defaults.physicalPpi),
                longOrDefault(prefs.get(KEY_RAM_KB + userId), defaults.ramTotalKb),
                intOrDefault(prefs.get(KEY_MEMORY_CLASS + userId), defaults.memoryClassMb),
                intOrDefault(prefs.get(KEY_LARGE_MEMORY_CLASS + userId), defaults.largeMemoryClassMb),
                valueOrDefault(prefs.get(KEY_SENSOR_SET + userId), defaults.sensorSetId)
        );
    }

    // Presets are internally consistent sets: brand/manufacturer/model/device/
    // product/board/hardware/fingerprint/RELEASE/INCREMENTAL all belong to the
    // same virtual device. SDK_INT is not spoofed (see DeviceBuildSpoofer), so
    // fingerprints use Android 17 to stay consistent with the host SDK; the
    // incremental is a plausible fictional OTA build, not a real release.
    public static DeviceSpoofProfile getDefaultProfile(int userId) {
        return getPreset(userId, "pixel8");
    }

    public static DeviceSpoofProfile getPreset(int userId, String presetId) {
        String androidId = getOrCreateGeneratedAndroidId(userId);
        if ("pixel9".equals(presetId)) {
            // 6.3" 1080x2424, 422ppi, 12GB RAM.
            return new DeviceSpoofProfile(
                    "Google", "google", "Pixel 9", "tokay", "tokay", "tokay", "tokay",
                    "google/tokay/tokay:17/CP2A.260605.016/14000002:user/release-keys",
                    "17", "14000002",
                    stableSerial("Google_Pixel 9_" + userId), androidId,
                    "pixel9", 1080, 2424, 420, 422f, 11468800L, 256, 512, "pixel9");
        }
        if ("s24".equals(presetId)) {
            // 6.2" 1080x2340, 416ppi, 8GB RAM.
            return new DeviceSpoofProfile(
                    "Samsung", "samsung", "SM-S921B", "e1s", "e1sxxx", "e1s", "s5e9945",
                    "samsung/e1sxxx/e1s:17/CP2A.260605.016/S921BXXU9CYA1:user/release-keys",
                    "17", "S921BXXU9CYA1",
                    stableSerial("Samsung_SM-S921B_" + userId), androidId,
                    "s24", 1080, 2340, 450, 416f, 7710208L, 256, 512, "s24");
        }
        // pixel8 (default): 6.2" 1080x2400, 428ppi, 8GB RAM.
        return new DeviceSpoofProfile(
                "Google", "google", "Pixel 8", "shiba", "shiba", "shiba", "shiba",
                "google/shiba/shiba:17/CP2A.260605.016/14000001:user/release-keys",
                "17", "14000001",
                stableSerial("Google_Pixel 8_" + userId), androidId,
                "pixel8", 1080, 2400, 420, 428f, 7650432L, 256, 512, "pixel8");
    }

    public static DeviceSpoofProfile getSamsungPreset(int userId) {
        return getPreset(userId, "s24");
    }

    public static void savePreset(int userId, String presetId) {
        saveProfile(userId, getPreset(userId, presetId));
    }

    public static void saveProfile(int userId, DeviceSpoofProfile profile) {
        Map<String, String> u = new HashMap<>();
        u.put(KEY_MANUFACTURER + userId, profile.manufacturer);
        u.put(KEY_BRAND + userId, profile.brand);
        u.put(KEY_MODEL + userId, profile.model);
        u.put(KEY_DEVICE + userId, profile.device);
        u.put(KEY_PRODUCT + userId, profile.product);
        u.put(KEY_BOARD + userId, profile.board);
        u.put(KEY_HARDWARE + userId, profile.hardware);
        u.put(KEY_FINGERPRINT + userId, profile.fingerprint);
        u.put(KEY_VERSION_RELEASE + userId, profile.versionRelease);
        u.put(KEY_VERSION_INCREMENTAL + userId, profile.versionIncremental);
        u.put(KEY_SERIAL + userId, profile.serial);
        u.put(KEY_ANDROID_ID + userId, profile.androidId);
        u.put(KEY_PRESET_ID + userId, profile.presetId);
        u.put(KEY_SCREEN_W + userId, String.valueOf(profile.screenWidthPx));
        u.put(KEY_SCREEN_H + userId, String.valueOf(profile.screenHeightPx));
        u.put(KEY_DENSITY_DPI + userId, String.valueOf(profile.densityDpi));
        u.put(KEY_PHYSICAL_PPI + userId, String.valueOf(profile.physicalPpi));
        u.put(KEY_RAM_KB + userId, String.valueOf(profile.ramTotalKb));
        u.put(KEY_MEMORY_CLASS + userId, String.valueOf(profile.memoryClassMb));
        u.put(KEY_LARGE_MEMORY_CLASS + userId, String.valueOf(profile.largeMemoryClassMb));
        u.put(KEY_SENSOR_SET + userId, profile.sensorSetId);
        HostParamsStore.update(PREFS_NAME, u);
    }

    public static void saveUserProfile(int userId, String manufacturer, String model, String androidId) {
        saveProfile(userId, buildCustomProfile(userId, manufacturer, model, androidId));
    }

    public static void resetToDefaults(int userId) {
        Map<String, String> u = new HashMap<>();
        u.put(KEY_MANUFACTURER + userId, null);
        u.put(KEY_BRAND + userId, null);
        u.put(KEY_MODEL + userId, null);
        u.put(KEY_DEVICE + userId, null);
        u.put(KEY_PRODUCT + userId, null);
        u.put(KEY_BOARD + userId, null);
        u.put(KEY_HARDWARE + userId, null);
        u.put(KEY_FINGERPRINT + userId, null);
        u.put(KEY_VERSION_RELEASE + userId, null);
        u.put(KEY_VERSION_INCREMENTAL + userId, null);
        u.put(KEY_SERIAL + userId, null);
        u.put(KEY_ANDROID_ID + userId, null);
        u.put(KEY_PRESET_ID + userId, null);
        u.put(KEY_SCREEN_W + userId, null);
        u.put(KEY_SCREEN_H + userId, null);
        u.put(KEY_DENSITY_DPI + userId, null);
        u.put(KEY_PHYSICAL_PPI + userId, null);
        u.put(KEY_RAM_KB + userId, null);
        u.put(KEY_MEMORY_CLASS + userId, null);
        u.put(KEY_LARGE_MEMORY_CLASS + userId, null);
        u.put(KEY_SENSOR_SET + userId, null);
        HostParamsStore.update(PREFS_NAME, u);
    }

    public static DeviceSpoofProfile getProfileForCurrentUser() {
        int userId;
        try {
            userId = BActivityThread.getUserId();
        } catch (Throwable e) {
            userId = 0;
        }
        return getProfile(userId);
    }

    public static void applyToCurrentProcess(int userId) {
        applyToCurrentProcess(userId, null);
    }

    /**
     * Apply the whole virtual-device identity to this (virtual app) process:
     * Build fields, timezone/locale, display configuration, standard app
     * paths and the /proc/meminfo redirect. Called from
     * beforeCreateApplication, i.e. before the guest Application exists;
     * only ever runs inside a virtual app process, never the host.
     */
    public static void applyToCurrentProcess(int userId, Context guestContext) {
        try {
            DeviceSpoofProfile profile = getProfile(userId);
            DeviceBuildSpoofer.apply(profile);
            VirtualEnvironment.apply(userId, profile, guestContext);
            NativeCore.setDeviceSpoof(
                    profile.manufacturer,
                    profile.brand,
                    profile.model,
                    profile.device,
                    profile.product,
                    profile.fingerprint,
                    profile.serial
            );
            Slog.d(TAG, "Applied device spoof for user " + userId + ": " + profile.manufacturer + " " + profile.model);
        } catch (Throwable e) {
            Slog.w(TAG, "Failed to apply device spoof for user " + userId + ": " + e.getMessage());
        }
    }

    /**
     * After guest Application.onCreate: apply standard dataDir reporting
     * on the live ApplicationInfo when the switch is on. Deferred past
     * makeApplication/provider install/Application.onCreate so startup
     * code that reads the live object sees the real container paths.
     */
    public static void applyAfterApplicationOnCreate(int userId, android.content.Context context) {
        try {
            if (VirtualParamsManager.isStandardPathsEnabled(userId)) {
                VirtualEnvironment.applyStandardDataDirReporting(context);
            }
        } catch (Throwable e) {
            Slog.w(TAG, "after-onCreate standard paths failed: " + e.getMessage());
        }
    }

    public static String getAndroidIdForCurrentUser() {
        int userId;
        try {
            userId = BActivityThread.getUserId();
        } catch (Throwable e) {
            userId = 0;
        }
        return getProfile(userId).androidId;
    }

    public static boolean isValidAndroidId(String value) {
        return !TextUtils.isEmpty(value) && value.matches("(?i)[0-9a-f]{16}");
    }

    private static DeviceSpoofProfile buildCustomProfile(int userId, String manufacturer, String model, String androidId) {
        String safeManufacturer = normalizeManufacturer(manufacturer);
        String safeBrand = normalizeBrand(safeManufacturer);
        String safeModel = normalizeModel(model);
        String safeDevice = slugify(safeModel);
        String safeProduct = safeDevice;
        String safeFingerprint = safeBrand + "/" + safeProduct + "/" + safeDevice + ":17/CP2A.260605.016/14000099:user/release-keys";
        String safeSerial = stableSerial(safeManufacturer + "_" + safeModel + "_" + userId);
        String safeAndroidId = normalizeAndroidId(androidId, userId);
        return new DeviceSpoofProfile(
                safeManufacturer,
                safeBrand,
                safeModel,
                safeDevice,
                safeProduct,
                safeDevice,
                safeDevice,
                safeFingerprint,
                "17",
                "14000099",
                safeSerial,
                safeAndroidId
        );
    }

    private static String normalizeManufacturer(String manufacturer) {
        if (TextUtils.isEmpty(manufacturer)) {
            return "Google";
        }
        String trimmed = manufacturer.trim();
        if (trimmed.length() == 1) {
            return trimmed.toUpperCase(Locale.US);
        }
        return trimmed.substring(0, 1).toUpperCase(Locale.US) + trimmed.substring(1);
    }

    private static String normalizeBrand(String manufacturer) {
        return slugify(manufacturer);
    }

    private static String normalizeModel(String model) {
        if (TextUtils.isEmpty(model)) {
            return "Pixel 8";
        }
        return model.trim();
    }

    private static String normalizeAndroidId(String androidId, int userId) {
        if (!TextUtils.isEmpty(androidId)) {
            String normalized = androidId.trim().toLowerCase(Locale.US);
            if (isValidAndroidId(normalized)) {
                return normalized;
            }
        }
        return getOrCreateGeneratedAndroidId(userId);
    }

    private static synchronized String getOrCreateGeneratedAndroidId(int userId) {
        File directory = new File(HostParamsStore.hostFilesDir(), GENERATED_ANDROID_IDS_DIR);
        if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()) {
            Slog.w(TAG, "Could not create Android ID storage directory; using stable fallback");
            return stableFallbackAndroidId(userId);
        }

        File idFile = new File(directory, "user-" + userId + ".id");
        File lockFile = new File(directory, "user-" + userId + ".lock");
        try (RandomAccessFile lockAccess = new RandomAccessFile(lockFile, "rw");
             FileChannel channel = lockAccess.getChannel();
             FileLock ignored = channel.lock()) {
            String storedId = readGeneratedAndroidId(idFile);
            if (isValidAndroidId(storedId)) {
                return storedId;
            }

            String generatedId = generateRandomAndroidId();
            AtomicFile atomicFile = new AtomicFile(idFile);
            FileOutputStream output = atomicFile.startWrite();
            try {
                output.write(generatedId.getBytes(StandardCharsets.US_ASCII));
                atomicFile.finishWrite(output);
            } catch (IOException e) {
                atomicFile.failWrite(output);
                throw e;
            }
            return generatedId;
        } catch (IOException e) {
            Slog.w(TAG, "Could not persist generated Android ID; using stable fallback", e);
            return stableFallbackAndroidId(userId);
        }
    }

    private static String readGeneratedAndroidId(File idFile) throws IOException {
        if (!idFile.isFile() || idFile.length() != 16) {
            return null;
        }
        byte[] bytes = new byte[16];
        try (RandomAccessFile input = new RandomAccessFile(idFile, "r")) {
            input.readFully(bytes);
            return new String(bytes, StandardCharsets.US_ASCII).toLowerCase(Locale.US);
        }
    }

    private static String generateRandomAndroidId() {
        byte[] bytes = new byte[8];
        SECURE_RANDOM.nextBytes(bytes);
        char[] hex = new char[bytes.length * 2];
        final char[] alphabet = "0123456789abcdef".toCharArray();
        for (int i = 0; i < bytes.length; i++) {
            int value = bytes[i] & 0xff;
            hex[i * 2] = alphabet[value >>> 4];
            hex[i * 2 + 1] = alphabet[value & 0x0f];
        }
        return new String(hex);
    }

    private static String stableFallbackAndroidId(int userId) {
        String hash = Md5Utils.md5("blackbox_android_id_fallback_" + BlackBoxCore.getHostPkg() + "_" + userId);
        return TextUtils.isEmpty(hash) ? "0f0f0f0f0f0f0f0f" : hash.substring(0, 16).toLowerCase(Locale.US);
    }

    private static String stableSerial(String seed) {
        String hash = Md5Utils.md5(seed);
        if (TextUtils.isEmpty(hash)) {
            return "BBB000000000";
        }
        String normalized = hash.toUpperCase(Locale.US);
        return normalized.length() >= 12 ? normalized.substring(0, 12) : String.format(Locale.US, "%1$-12s", normalized).replace(' ', '0');
    }

    private static int intOrDefault(String value, int fallback) {
        if (TextUtils.isEmpty(value)) return fallback;
        try {
            return Integer.parseInt(value.trim());
        } catch (Throwable e) {
            return fallback;
        }
    }

    private static long longOrDefault(String value, long fallback) {
        if (TextUtils.isEmpty(value)) return fallback;
        try {
            return Long.parseLong(value.trim());
        } catch (Throwable e) {
            return fallback;
        }
    }

    private static float floatOrDefault(String value, float fallback) {
        if (TextUtils.isEmpty(value)) return fallback;
        try {
            return Float.parseFloat(value.trim());
        } catch (Throwable e) {
            return fallback;
        }
    }

    private static String valueOrDefault(String value, String fallback) {
        return TextUtils.isEmpty(value) ? fallback : value;
    }

    private static String slugify(String input) {
        if (TextUtils.isEmpty(input)) {
            return "device";
        }
        String normalized = input.toLowerCase(Locale.US).replaceAll("[^a-z0-9]+", "");
        return TextUtils.isEmpty(normalized) ? "device" : normalized;
    }
}
