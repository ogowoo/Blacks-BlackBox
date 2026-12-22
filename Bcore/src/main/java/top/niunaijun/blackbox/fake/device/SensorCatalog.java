package top.niunaijun.blackbox.fake.device;

import android.hardware.Sensor;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import top.niunaijun.blackbox.utils.Slog;

/**
 * Virtual sensor lists per device preset.
 *
 * The list an app sees (names/vendors/types/count) is the preset device's,
 * not the host's. Each virtual sensor reuses the handle of a real sensor of
 * the same type, so registering a listener still enables the real sensor
 * and data callbacks keep flowing with real values, delivered against the
 * virtual Sensor object. Tradeoff: values are the host's motion/light/etc,
 * only the catalog identity is virtual; a type the host lacks is omitted
 * rather than faked with a dead handle.
 */
public final class SensorCatalog {
    private static final String TAG = "SensorCatalog";

    // Sensor flag bits (android.hardware.Sensor hidden constants).
    private static final int FLAG_WAKE_UP = 0x1;
    private static final int FLAG_CONTINUOUS = 0x0;
    private static final int FLAG_ON_CHANGE = 0x2;
    private static final int FLAG_ONE_SHOT = 0x4;
    private static final int FLAG_SPECIAL = 0x6;

    private static final class Spec {
        final int type;
        final boolean wakeUp;
        final int reportingFlag;
        final String name;
        final String vendor;
        final float maxRange;
        final float resolution;
        final float powerMa;

        Spec(int type, boolean wakeUp, int reportingFlag, String name, String vendor,
             float maxRange, float resolution, float powerMa) {
            this.type = type;
            this.wakeUp = wakeUp;
            this.reportingFlag = reportingFlag;
            this.name = name;
            this.vendor = vendor;
            this.maxRange = maxRange;
            this.resolution = resolution;
            this.powerMa = powerMa;
        }
    }

    private SensorCatalog() {
    }

    private static List<Spec> specsFor(String sensorSetId) {
        boolean samsung = "s24".equals(sensorSetId);
        boolean pixel9 = "pixel9".equals(sensorSetId);
        String imu = samsung ? "LSM6DSV" : (pixel9 ? "lsm6dsv" : "lsm6dso");
        String imuVendor = samsung ? "STMicroelectronics" : "STMicro";
        String mag = samsung ? "AK09918C" : "ak0991x";
        String magVendor = samsung ? "Asahi Kasei Microdevices" : "akm";
        String lightName = samsung ? "Samsung Light Sensor" : "TMD3719 Ambient Light Sensor";
        String proxName = samsung ? "Samsung Proximity Sensor" : "TMD3719 Proximity Sensor";
        String lightVendor = samsung ? "Samsung Electronics" : "ams";
        String baro = samsung || pixel9 ? "BMP580 Barometer" : "BMP380 Barometer";
        String baroVendor = samsung ? "Bosch Sensortek" : "Bosch";
        String compositeVendor = samsung ? "Samsung Electronics" : "Google";
        String prefix = samsung ? "Samsung " : "";

        List<Spec> out = new ArrayList<>();
        // Physical sensors.
        out.add(new Spec(Sensor.TYPE_ACCELEROMETER, false, FLAG_CONTINUOUS,
                imu + " Accelerometer", imuVendor, 78.4532f, 0.0012f, 0.17f));
        out.add(new Spec(Sensor.TYPE_ACCELEROMETER, true, FLAG_CONTINUOUS,
                imu + " Accelerometer Wakeup", imuVendor, 78.4532f, 0.0012f, 0.17f));
        out.add(new Spec(Sensor.TYPE_ACCELEROMETER_UNCALIBRATED, false, FLAG_CONTINUOUS,
                imu + " Accelerometer Uncalibrated", imuVendor, 78.4532f, 0.0012f, 0.17f));
        out.add(new Spec(Sensor.TYPE_GYROSCOPE, false, FLAG_CONTINUOUS,
                imu + " Gyroscope", imuVendor, 34.9066f, 0.00107f, 0.9f));
        out.add(new Spec(Sensor.TYPE_GYROSCOPE_UNCALIBRATED, false, FLAG_CONTINUOUS,
                imu + " Gyroscope Uncalibrated", imuVendor, 34.9066f, 0.00107f, 0.9f));
        out.add(new Spec(Sensor.TYPE_MAGNETIC_FIELD, false, FLAG_CONTINUOUS,
                mag + " Magnetometer", magVendor, 4912f, 0.15f, 0.35f));
        out.add(new Spec(Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED, false, FLAG_CONTINUOUS,
                mag + " Magnetometer Uncalibrated", magVendor, 4912f, 0.15f, 0.35f));
        out.add(new Spec(Sensor.TYPE_LIGHT, false, FLAG_ON_CHANGE,
                lightName, lightVendor, 10000f, 1f, 0.12f));
        out.add(new Spec(Sensor.TYPE_LIGHT, true, FLAG_ON_CHANGE,
                lightName + " Wakeup", lightVendor, 10000f, 1f, 0.12f));
        out.add(new Spec(Sensor.TYPE_PROXIMITY, false, FLAG_ON_CHANGE,
                proxName, lightVendor, 5f, 1f, 0.15f));
        out.add(new Spec(Sensor.TYPE_PROXIMITY, true, FLAG_ON_CHANGE,
                proxName + " Wakeup", lightVendor, 5f, 1f, 0.15f));
        out.add(new Spec(Sensor.TYPE_PRESSURE, false, FLAG_CONTINUOUS,
                baro, baroVendor, 1100f, 0.01f, 0.03f));
        // Composite / fused sensors.
        out.add(new Spec(Sensor.TYPE_GRAVITY, false, FLAG_CONTINUOUS,
                prefix + "Gravity Sensor", compositeVendor, 78.4532f, 0.0012f, 0.5f));
        out.add(new Spec(Sensor.TYPE_LINEAR_ACCELERATION, false, FLAG_CONTINUOUS,
                prefix + "Linear Acceleration Sensor", compositeVendor, 78.4532f, 0.0012f, 0.5f));
        out.add(new Spec(Sensor.TYPE_ROTATION_VECTOR, false, FLAG_CONTINUOUS,
                prefix + "Rotation Vector Sensor", compositeVendor, 1f, 0.00001f, 0.5f));
        out.add(new Spec(Sensor.TYPE_GAME_ROTATION_VECTOR, false, FLAG_CONTINUOUS,
                prefix + "Game Rotation Vector Sensor", compositeVendor, 1f, 0.00001f, 0.5f));
        out.add(new Spec(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR, false, FLAG_CONTINUOUS,
                prefix + "Geomagnetic Rotation Vector Sensor", compositeVendor, 1f, 0.00001f, 0.5f));
        out.add(new Spec(Sensor.TYPE_ORIENTATION, false, FLAG_CONTINUOUS,
                prefix + "Orientation Sensor", compositeVendor, 360f, 0.01f, 0.5f));
        // Motion / activity sensors (wake-up by nature).
        out.add(new Spec(Sensor.TYPE_SIGNIFICANT_MOTION, true, FLAG_ONE_SHOT,
                prefix + "Significant Motion Sensor", compositeVendor, 1f, 1f, 0.1f));
        out.add(new Spec(Sensor.TYPE_STEP_DETECTOR, true, FLAG_SPECIAL,
                prefix + "Step Detector", compositeVendor, 1f, 1f, 0.1f));
        out.add(new Spec(Sensor.TYPE_STEP_COUNTER, true, FLAG_ON_CHANGE,
                prefix + "Step Counter", compositeVendor, 16777216f, 1f, 0.1f));
        out.add(new Spec(22 /* TYPE_TILT_DETECTOR */, true, FLAG_SPECIAL,
                prefix + "Tilt Detector", compositeVendor, 1f, 1f, 0.1f));
        out.add(new Spec(23 /* TYPE_WAKE_GESTURE */, true, FLAG_ONE_SHOT,
                prefix + "Wake Gesture Sensor", compositeVendor, 1f, 1f, 0.1f));
        out.add(new Spec(24 /* TYPE_GLANCE_GESTURE */, true, FLAG_ONE_SHOT,
                prefix + "Glance Gesture Sensor", compositeVendor, 1f, 1f, 0.1f));
        out.add(new Spec(25 /* TYPE_PICK_UP_GESTURE */, true, FLAG_ONE_SHOT,
                prefix + "Pick Up Gesture Sensor", compositeVendor, 1f, 1f, 0.1f));
        out.add(new Spec(27 /* TYPE_DEVICE_ORIENTATION */, true, FLAG_ON_CHANGE,
                prefix + "Device Orientation Sensor", compositeVendor, 3f, 1f, 0.1f));
        out.add(new Spec(Sensor.TYPE_STATIONARY_DETECT, true, FLAG_ONE_SHOT,
                prefix + "Stationary Detect Sensor", compositeVendor, 1f, 1f, 0.1f));
        out.add(new Spec(Sensor.TYPE_MOTION_DETECT, true, FLAG_ONE_SHOT,
                prefix + "Motion Detect Sensor", compositeVendor, 1f, 1f, 0.1f));
        out.add(new Spec(Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT, true, FLAG_ON_CHANGE,
                prefix + "Low Latency Offbody Detect Sensor", compositeVendor, 1f, 1f, 0.1f));
        out.add(new Spec(28 /* TYPE_POSE_6DOF */, false, FLAG_CONTINUOUS,
                prefix + "Pose 6DOF Sensor", compositeVendor, 1f, 0.00001f, 0.5f));
        return out;
    }

    private static String stringType(int type) {
        switch (type) {
            case Sensor.TYPE_ACCELEROMETER: return Sensor.STRING_TYPE_ACCELEROMETER;
            case Sensor.TYPE_MAGNETIC_FIELD: return Sensor.STRING_TYPE_MAGNETIC_FIELD;
            case Sensor.TYPE_ORIENTATION: return Sensor.STRING_TYPE_ORIENTATION;
            case Sensor.TYPE_GYROSCOPE: return Sensor.STRING_TYPE_GYROSCOPE;
            case Sensor.TYPE_LIGHT: return Sensor.STRING_TYPE_LIGHT;
            case Sensor.TYPE_PRESSURE: return Sensor.STRING_TYPE_PRESSURE;
            case Sensor.TYPE_PROXIMITY: return Sensor.STRING_TYPE_PROXIMITY;
            case Sensor.TYPE_GRAVITY: return Sensor.STRING_TYPE_GRAVITY;
            case Sensor.TYPE_LINEAR_ACCELERATION: return Sensor.STRING_TYPE_LINEAR_ACCELERATION;
            case Sensor.TYPE_ROTATION_VECTOR: return Sensor.STRING_TYPE_ROTATION_VECTOR;
            case Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED:
                return Sensor.STRING_TYPE_MAGNETIC_FIELD_UNCALIBRATED;
            case Sensor.TYPE_GAME_ROTATION_VECTOR: return Sensor.STRING_TYPE_GAME_ROTATION_VECTOR;
            case Sensor.TYPE_GYROSCOPE_UNCALIBRATED:
                return Sensor.STRING_TYPE_GYROSCOPE_UNCALIBRATED;
            case Sensor.TYPE_SIGNIFICANT_MOTION: return Sensor.STRING_TYPE_SIGNIFICANT_MOTION;
            case Sensor.TYPE_STEP_DETECTOR: return Sensor.STRING_TYPE_STEP_DETECTOR;
            case Sensor.TYPE_STEP_COUNTER: return Sensor.STRING_TYPE_STEP_COUNTER;
            case Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR:
                return Sensor.STRING_TYPE_GEOMAGNETIC_ROTATION_VECTOR;
            case 22 /* TYPE_TILT_DETECTOR */: return "android.sensor.tilt_detector";
            case 23 /* TYPE_WAKE_GESTURE */: return "android.sensor.wake_gesture";
            case 24 /* TYPE_GLANCE_GESTURE */: return "android.sensor.glance_gesture";
            case 25 /* TYPE_PICK_UP_GESTURE */: return "android.sensor.pick_up_gesture";
            case 27: return "android.sensor.device_orientation";
            case Sensor.TYPE_STATIONARY_DETECT: return Sensor.STRING_TYPE_STATIONARY_DETECT;
            case Sensor.TYPE_MOTION_DETECT: return Sensor.STRING_TYPE_MOTION_DETECT;
            case Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT:
                return Sensor.STRING_TYPE_LOW_LATENCY_OFFBODY_DETECT;
            case 28: return Sensor.STRING_TYPE_POSE_6DOF;
            case Sensor.TYPE_ACCELEROMETER_UNCALIBRATED:
                return Sensor.STRING_TYPE_ACCELEROMETER_UNCALIBRATED;
            default: return null;
        }
    }

    private static List<Sensor> sCached;
    private static String sCacheKey;

    /**
     * Build the virtual list for a profile from the real sensor list.
     * Returns null when construction is impossible (caller falls back to
     * the real list rather than leaving the app with no sensors).
     */
    public static synchronized List<Sensor> buildVirtualSensors(List<Sensor> real,
                                                                DeviceSpoofProfile profile) {
        if (real == null || real.isEmpty() || profile == null) return null;
        String key = profile.sensorSetId + "|" + profile.model + "|" + real.size();
        if (sCached != null && key.equals(sCacheKey)) {
            return new ArrayList<>(sCached);
        }
        // Candidates per type, wake-up variant first when the spec asks
        // for it. Each real handle may back at most ONE virtual sensor:
        // SystemSensorManager keys its sensor map by handle, so two
        // virtual sensors sharing a handle (mvp5: wake-up spec falling
        // back to the non-wake sensor, uncalibrated sharing the plain
        // sensor's handle on hosts without a separate one) overwrite
        // each other there, events land on the wrong type, and SDKs
        // registering orientation/accel/mag during init can abort —
        // the mvp6 "hardware reporting on, map location gone" suspect.
        // A spec whose only backing handle is already used is omitted.
        Map<Integer, List<Sensor>> byType = new HashMap<>();
        for (Sensor s : real) {
            if (s == null) continue;
            List<Sensor> list = byType.get(s.getType());
            if (list == null) {
                list = new ArrayList<>();
                byType.put(s.getType(), list);
            }
            list.add(s);
        }
        java.util.Set<Object> usedHandles = new java.util.HashSet<>();
        List<Sensor> out = new ArrayList<>();
        int id = 1;
        for (Spec spec : specsFor(profile.sensorSetId)) {
            List<Sensor> candidates = byType.get(spec.type);
            if (candidates == null) {
                continue;
            }
            Sensor backing = null;
            // Prefer exact wake-up match, then any unused handle.
            for (int pass = 0; pass < 2 && backing == null; pass++) {
                for (Sensor candidate : candidates) {
                    if (pass == 0 && candidate.isWakeUpSensor() != spec.wakeUp) {
                        continue;
                    }
                    Object handle = VirtualEnvironment.getField(candidate, "mHandle");
                    if (handle == null || usedHandles.contains(handle)) {
                        continue;
                    }
                    backing = candidate;
                    break;
                }
            }
            if (backing == null) {
                continue;
            }
            Sensor virtual = construct(spec, backing, id);
            if (virtual != null) {
                usedHandles.add(VirtualEnvironment.getField(backing, "mHandle"));
                id++;
                out.add(virtual);
            }
        }
        if (out.isEmpty()) return null;
        Slog.d(TAG, "virtual sensors for " + profile.model + ": " + out.size()
                + " (host has " + real.size() + ")");
        sCached = out;
        sCacheKey = key;
        return new ArrayList<>(out);
    }

    private static Sensor construct(Spec spec, Sensor backing, int id) {
        try {
            Constructor<Sensor> ctor = Sensor.class.getDeclaredConstructor();
            ctor.setAccessible(true);
            Sensor s = ctor.newInstance();
            VirtualEnvironment.setField(s, "mName", spec.name);
            VirtualEnvironment.setField(s, "mVendor", spec.vendor);
            VirtualEnvironment.setField(s, "mVersion", 1);
            // Handle of the real same-type sensor: listener registration and
            // event delivery go through it, so callbacks keep working.
            Object handle = VirtualEnvironment.getField(backing, "mHandle");
            VirtualEnvironment.setField(s, "mHandle", handle);
            VirtualEnvironment.setField(s, "mType", spec.type);
            VirtualEnvironment.setField(s, "mMaxRange", spec.maxRange);
            VirtualEnvironment.setField(s, "mResolution", spec.resolution);
            VirtualEnvironment.setField(s, "mPower", spec.powerMa);
            // Rate limits from the real sensor so requested sampling periods
            // are clamped the same way the hardware would clamp them.
            VirtualEnvironment.setField(s, "mMinDelay", backing.getMinDelay());
            VirtualEnvironment.setField(s, "mMaxDelay", backing.getMaxDelay());
            // Wake-up bit from the backing sensor, not the spec: claiming
            // wake-up on a non-wake handle makes SensorManager treat the
            // registration inconsistently with the real sensor.
            int flags = spec.reportingFlag | (backing.isWakeUpSensor() ? FLAG_WAKE_UP : 0);
            VirtualEnvironment.setField(s, "mFlags", flags);
            // Identity fields some framework/SDK code dereferences;
            // leaving them null on a hand-built Sensor risks NPEs in
            // init paths. Copy from backing where present.
            for (String field : new String[]{"mUuid", "mDirectReportRateLevels",
                    "mHighestDirectReportRateLevel"}) {
                Object value = VirtualEnvironment.getField(backing, field);
                if (value != null) {
                    VirtualEnvironment.setField(s, field, value);
                }
            }
            VirtualEnvironment.setField(s, "mStringType", stringType(spec.type));
            VirtualEnvironment.setField(s, "mRequiredPermission", "");
            VirtualEnvironment.setField(s, "mId", id);
            Object fifoReserved = VirtualEnvironment.getField(backing, "mFifoReservedEventCount");
            if (fifoReserved != null) {
                VirtualEnvironment.setField(s, "mFifoReservedEventCount", fifoReserved);
            }
            Object fifoMax = VirtualEnvironment.getField(backing, "mFifoMaxEventCount");
            if (fifoMax != null) {
                VirtualEnvironment.setField(s, "mFifoMaxEventCount", fifoMax);
            }
            return s;
        } catch (Throwable e) {
            Slog.w(TAG, "sensor construct failed for " + spec.name + ": " + e.getMessage());
            return null;
        }
    }
}
