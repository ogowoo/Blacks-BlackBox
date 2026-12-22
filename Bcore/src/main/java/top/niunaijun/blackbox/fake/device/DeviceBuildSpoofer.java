package top.niunaijun.blackbox.fake.device;

import android.os.Build;
import android.text.TextUtils;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import top.niunaijun.blackbox.utils.Slog;

public final class DeviceBuildSpoofer {
    private static final String TAG = "DeviceBuildSpoofer";

    private DeviceBuildSpoofer() {
    }

    public static void apply(DeviceSpoofProfile profile) {
        if (profile == null) {
            return;
        }
        setStaticStringField("MANUFACTURER", profile.manufacturer);
        setStaticStringField("BRAND", profile.brand);
        setStaticStringField("MODEL", profile.model);
        setStaticStringField("DEVICE", profile.device);
        setStaticStringField("PRODUCT", profile.product);
        setStaticStringField("BOARD", profile.board);
        setStaticStringField("HARDWARE", profile.hardware);
        setStaticStringField("FINGERPRINT", profile.fingerprint);
        setStaticStringField("SERIAL", profile.serial);
        // NOTE: Build.VERSION.SDK_INT is deliberately NOT spoofed. Apps branch
        // on SDK_INT to pick APIs; lying about it breaks real code paths inside
        // the container. Presets therefore carry fingerprints whose Android
        // version matches the host (17) so RELEASE / fingerprint / SDK_INT
        // stay mutually consistent, at the cost of the incremental being a
        // plausible-but-fictional future OTA build.
        setVersionStringField("RELEASE", profile.versionRelease);
        setVersionStringField("INCREMENTAL", profile.versionIncremental);
    }

    private static void setVersionStringField(String fieldName, String value) {
        if (TextUtils.isEmpty(value)) {
            return;
        }
        try {
            Field field = Build.VERSION.class.getDeclaredField(fieldName);
            writeStaticField(field, value);
        } catch (Throwable e) {
            Slog.w(TAG, "Unable to spoof Build.VERSION." + fieldName + ": " + e.getMessage());
        }
    }

    private static void setStaticStringField(String fieldName, String value) {
        if (TextUtils.isEmpty(value)) {
            return;
        }
        try {
            Field field = Build.class.getDeclaredField(fieldName);
            writeStaticField(field, value);
        } catch (Throwable e) {
            Slog.w(TAG, "Unable to spoof Build." + fieldName + ": " + e.getMessage());
        }
    }

    private static void writeStaticField(Field field, String value) throws Exception {
        field.setAccessible(true);
        try {
            field.set(null, value);
            return;
        } catch (Throwable ignored) {
        }

        Object unsafe = getUnsafe();
        if (unsafe == null) {
            throw new IllegalStateException("Unsafe unavailable for " + field.getName());
        }
        Method staticFieldBase = unsafe.getClass().getMethod("staticFieldBase", Field.class);
        Method staticFieldOffset = unsafe.getClass().getMethod("staticFieldOffset", Field.class);
        Method putObject = unsafe.getClass().getMethod("putObject", Object.class, long.class, Object.class);
        Object base = staticFieldBase.invoke(unsafe, field);
        long offset = ((Number) staticFieldOffset.invoke(unsafe, field)).longValue();
        putObject.invoke(unsafe, base, offset, value);
    }

    private static Object getUnsafe() {
        try {
            Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
            Field field = unsafeClass.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            return field.get(null);
        } catch (Throwable e) {
            Slog.w(TAG, "Unable to access Unsafe: " + e.getMessage());
            return null;
        }
    }
}
