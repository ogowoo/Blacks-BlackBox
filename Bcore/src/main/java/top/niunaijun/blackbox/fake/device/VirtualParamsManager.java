package top.niunaijun.blackbox.fake.device;

import android.content.Intent;
import android.os.BatteryManager;
import android.text.TextUtils;

import java.util.HashMap;
import java.util.Map;

import top.niunaijun.blackbox.app.BActivityThread;

/**
 * Virtual-phone parameters beyond the Build identity: carrier/SIM, fixed
 * location, Wi-Fi IP and battery reporting. Values are stored per virtual
 * user in HostParamsStore (explicit file under the host data dir, re-read
 * on every call) because SharedPreferences paths drift inside virtual app
 * processes. Changes take effect for newly launched virtual apps
 * (telephony/location proxies read on each call, so most apply at once).
 *
 * Implemented from scratch against the standard ITelephony/ILocationManager
 * AIDL surface; no third-party code.
 */
public final class VirtualParamsManager {
    private static final String PREFS_NAME = "VirtualParams";

    private VirtualParamsManager() {
    }

    private static Map<String, String> all() {
        try {
            Map<String, String> result = HostParamsStore.readAll(PREFS_NAME);
            return result != null ? result : new HashMap<>();
        } catch (Throwable e) {
            // Parameter reads happen inside service hooks on the guest
            // startup path; they must never throw into the guest app.
            return new HashMap<>();
        }
    }

    private static boolean bool(Map<String, String> m, String key, boolean def) {
        if (m == null) return def;
        String v = m.get(key);
        return v == null ? def : Boolean.parseBoolean(v);
    }

    private static int integer(Map<String, String> m, String key, int def) {
        String v = m.get(key);
        if (v == null) return def;
        try {
            return Integer.parseInt(v.trim());
        } catch (Throwable e) {
            return def;
        }
    }

    private static long longValue(Map<String, String> m, String key, long def) {
        String v = m.get(key);
        if (v == null) return def;
        try {
            return Long.parseLong(v.trim());
        } catch (Throwable e) {
            return def;
        }
    }

    private static String str(Map<String, String> m, String key, String def) {
        String v = m.get(key);
        return v == null ? def : v;
    }

    public static int currentUserId() {
        try {
            return BActivityThread.getUserId();
        } catch (Throwable e) {
            return 0;
        }
    }

    // ---- Carrier / SIM ----

    public static final class Carrier {
        public final boolean enabled;
        public final String operatorName;
        public final String mccMnc;
        public final String countryIso;
        public final int simState;
        public final int networkType;

        Carrier(boolean enabled, String operatorName, String mccMnc, String countryIso,
                int simState, int networkType) {
            this.enabled = enabled;
            this.operatorName = operatorName;
            this.mccMnc = mccMnc;
            this.countryIso = countryIso;
            this.simState = simState;
            this.networkType = networkType;
        }

        public int mcc() {
            try {
                return Integer.parseInt(mccMnc.substring(0, 3));
            } catch (Throwable e) {
                return 0;
            }
        }

        public int mnc() {
            try {
                return Integer.parseInt(mccMnc.substring(3));
            } catch (Throwable e) {
                return 0;
            }
        }

        /** MNC as reported in SubscriptionInfo: zero-padded to the MCC-MNC width. */
        public String mncString() {
            return mccMnc != null && mccMnc.length() > 3 ? mccMnc.substring(3) : "";
        }

        public String mccString() {
            return mccMnc != null && mccMnc.length() >= 3 ? mccMnc.substring(0, 3) : "";
        }

        /** ICCID shape: 89 + MCC-MNC + serial. Same value everywhere it is read. */
        public String iccid() {
            return "89" + mccMnc + "00000000001";
        }

        /** IMSI shape: MCC-MNC + subscriber part, 15 digits max. */
        public String imsi() {
            String base = mccMnc + "000000001";
            return base.length() > 15 ? base.substring(0, 15) : base;
        }

        /**
         * Plausible fictional line number for the preset country, using
         * reserved/fictional ranges where they exist (555-01xx US,
         * 07700 900xxx UK). Empty for unknown carriers.
         */
        public String phoneNumber() {
            if (countryIso == null) return "";
            switch (countryIso) {
                case "us":
                    return "+12025550134";
                case "gb":
                    return "+447700900123";
                case "jp":
                    return "+819000000001";
                case "hk":
                    return "+85290000001";
                default:
                    return "";
            }
        }
    }

    /** Preset: name, operator, MCC-MNC, ISO. Network type NR(20) unless noted. */
    public static Carrier carrierPreset(String id) {
        if (id == null) return null;
        switch (id) {
            case "tmobile_us":
                return new Carrier(true, "T-Mobile", "310260", "us", 5, 20);
            case "ee_gb":
                return new Carrier(true, "EE", "23430", "gb", 5, 20);
            case "docomo_jp":
                return new Carrier(true, "docomo", "44010", "jp", 5, 20);
            case "csl_hk":
                return new Carrier(true, "csl", "45400", "hk", 5, 20);
            case "off":
                return new Carrier(false, "", "", "", 5, 20);
            default:
                return null;
        }
    }

    public static Carrier getCarrier(int userId) {
        Map<String, String> p = all();
        return new Carrier(
                bool(p, "carrier_enabled_" + userId, false),
                str(p, "carrier_name_" + userId, ""),
                str(p, "carrier_mccmnc_" + userId, ""),
                str(p, "carrier_iso_" + userId, ""),
                integer(p, "carrier_simstate_" + userId, 5),
                integer(p, "carrier_nettype_" + userId, 20));
    }

    public static Carrier getCarrierForCurrentUser() {
        return getCarrier(currentUserId());
    }

    public static boolean saveCarrier(int userId, Carrier c) {
        Map<String, String> u = new HashMap<>();
        u.put("carrier_enabled_" + userId, String.valueOf(c.enabled));
        u.put("carrier_name_" + userId, c.operatorName);
        u.put("carrier_mccmnc_" + userId, c.mccMnc);
        u.put("carrier_iso_" + userId, c.countryIso);
        u.put("carrier_simstate_" + userId, String.valueOf(c.simState));
        u.put("carrier_nettype_" + userId, String.valueOf(c.networkType));
        return HostParamsStore.update(PREFS_NAME, u);
    }

    // ---- Region: timezone / locale ----

    public static final class Region {
        public final String timezoneId;
        /** Locale tag like "ja_JP" (underscore form, as Locale.toString()). */
        public final String localeTag;

        Region(String timezoneId, String localeTag) {
            this.timezoneId = timezoneId == null ? "" : timezoneId;
            this.localeTag = localeTag == null ? "" : localeTag;
        }

        public boolean isSet() {
            return !timezoneId.isEmpty() || !localeTag.isEmpty();
        }
    }

    /** Region that belongs to a carrier preset; null for "off"/unknown. */
    public static Region regionForCarrierPreset(String presetId) {
        if (presetId == null) return null;
        switch (presetId) {
            case "tmobile_us":
                return new Region("America/New_York", "en_US");
            case "ee_gb":
                return new Region("Europe/London", "en_GB");
            case "docomo_jp":
                return new Region("Asia/Tokyo", "ja_JP");
            case "csl_hk":
                return new Region("Asia/Hong_Kong", "zh_HK");
            default:
                return null;
        }
    }

    public static Region getRegion(int userId) {
        Map<String, String> p = all();
        return new Region(
                str(p, "region_tz_" + userId, ""),
                str(p, "region_locale_" + userId, ""));
    }

    public static Region getRegionForCurrentUser() {
        return getRegion(currentUserId());
    }

    /** Empty values clear the region (back to the host timezone/locale). */
    public static boolean saveRegion(int userId, String timezoneId, String localeTag) {
        Map<String, String> u = new HashMap<>();
        u.put("region_tz_" + userId, timezoneId == null ? "" : timezoneId.trim());
        u.put("region_locale_" + userId, localeTag == null ? "" : localeTag.trim());
        return HostParamsStore.update(PREFS_NAME, u);
    }

    /**
     * Save a carrier preset together with its linked region, so picking
     * docomo also moves the virtual phone to Asia/Tokyo + ja_JP. "off"
     * clears both. A manual region save afterwards overrides the link
     * until the next carrier preset is picked.
     */
    public static boolean saveCarrierPreset(int userId, String presetId) {
        Carrier c = carrierPreset(presetId);
        if (c == null) return false;
        boolean ok = saveCarrier(userId, c);
        Region r = regionForCarrierPreset(presetId);
        if (r != null) {
            ok = saveRegion(userId, r.timezoneId, r.localeTag) && ok;
        } else {
            ok = saveRegion(userId, "", "") && ok;
        }
        return ok;
    }

    // ---- Standard app paths (dataDir/sourceDir reporting) ----

    /**
     * When on, ApplicationInfo paths are reported in the standard
     * /data/user/0/<pkg> and /data/app/... form instead of exposing the
     * container layout. File access through the reported paths still lands
     * in the container via the existing IO redirect rules.
     *
     * Default OFF since mvp6: mvp5 shipped this (and hardware reporting)
     * default-on and virtual apps failed to start on the target device
     * (flash back to host, no crash dialog). The v2 key deliberately does
     * not inherit any value stored by mvp5, so upgrading restores a
     * known-good launch path; re-enable manually to test.
     */
    public static boolean isStandardPathsEnabled(int userId) {
        return bool(all(), "standard_paths_v2_" + userId, false);
    }

    public static boolean saveStandardPaths(int userId, boolean enabled) {
        Map<String, String> u = new HashMap<>();
        u.put("standard_paths_v2_" + userId, String.valueOf(enabled));
        return HostParamsStore.update(PREFS_NAME, u);
    }

    // ---- Hardware reporting (screen / RAM / sensors, split in mvp7) ----

    /**
     * Hardware reporting is three independent switches since mvp7.
     * mvp6 field test: with the combined switch on, a map app lost its
     * location fix; off, location worked. The sensor catalog is the
     * prime suspect (duplicate handles across virtual sensors can break
     * SystemSensorManager's handle map and abort SDK init), so the
     * sensor switch defaults OFF and does not inherit the mvp6 combined
     * value. Screen and memory inherit the mvp6 combined value when the
     * split keys were never written, so an existing ON stays ON for the
     * two low-risk surfaces.
     */
    public static boolean isHwScreenEnabled(int userId) {
        Map<String, String> m = all();
        return bool(m, "hw_screen_v3_" + userId,
                bool(m, "hw_report_v2_" + userId, false));
    }

    public static boolean saveHwScreen(int userId, boolean enabled) {
        Map<String, String> u = new HashMap<>();
        u.put("hw_screen_v3_" + userId, String.valueOf(enabled));
        return HostParamsStore.update(PREFS_NAME, u);
    }

    public static boolean isHwMemoryEnabled(int userId) {
        Map<String, String> m = all();
        return bool(m, "hw_memory_v3_" + userId,
                bool(m, "hw_report_v2_" + userId, false));
    }

    public static boolean saveHwMemory(int userId, boolean enabled) {
        Map<String, String> u = new HashMap<>();
        u.put("hw_memory_v3_" + userId, String.valueOf(enabled));
        return HostParamsStore.update(PREFS_NAME, u);
    }

    public static boolean isHwSensorEnabled(int userId) {
        return bool(all(), "hw_sensor_v3_" + userId, false);
    }

    public static boolean saveHwSensor(int userId, boolean enabled) {
        Map<String, String> u = new HashMap<>();
        u.put("hw_sensor_v3_" + userId, String.valueOf(enabled));
        return HostParamsStore.update(PREFS_NAME, u);
    }

    /** Any hardware surface on (status display only). */
    public static boolean isHwReportEnabled(int userId) {
        return isHwScreenEnabled(userId) || isHwMemoryEnabled(userId)
                || isHwSensorEnabled(userId);
    }

    // ---- Fixed location ----

    public static boolean isLocationEnabled(int userId) {
        return bool(all(), "loc_enabled_" + userId, false);
    }

    public static double getLatitude(int userId) {
        return Double.longBitsToDouble(longValue(all(), "loc_lat_" + userId,
                Double.doubleToLongBits(35.6762d)));
    }

    public static double getLongitude(int userId) {
        return Double.longBitsToDouble(longValue(all(), "loc_lng_" + userId,
                Double.doubleToLongBits(139.6503d)));
    }

    public static boolean saveLocation(int userId, boolean enabled, double lat, double lng) {
        Map<String, String> u = new HashMap<>();
        u.put("loc_enabled_" + userId, String.valueOf(enabled));
        u.put("loc_lat_" + userId, String.valueOf(Double.doubleToLongBits(lat)));
        u.put("loc_lng_" + userId, String.valueOf(Double.doubleToLongBits(lng)));
        return HostParamsStore.update(PREFS_NAME, u);
    }

    // ---- Wi-Fi IP ----

    /** Empty string means do not spoof. */
    public static String getWifiIp(int userId) {
        String ip = str(all(), "wifi_ip_" + userId, "192.168.1.88");
        return ip == null ? "" : ip;
    }

    public static boolean saveWifiIp(int userId, String ip) {
        Map<String, String> u = new HashMap<>();
        u.put("wifi_ip_" + userId, ip == null ? "" : ip.trim());
        return HostParamsStore.update(PREFS_NAME, u);
    }

    // ---- Battery ----

    /** -1 means do not spoof. */
    public static int getBatteryLevel(int userId) {
        return integer(all(), "battery_level_" + userId, -1);
    }

    /** Tenths of a degree C, e.g. 285 = 28.5C. */
    public static int getBatteryTempTenths(int userId) {
        return integer(all(), "battery_temp_" + userId, 285);
    }

    public static boolean saveBattery(int userId, int level, int tempTenths) {
        Map<String, String> u = new HashMap<>();
        u.put("battery_level_" + userId, String.valueOf(level));
        u.put("battery_temp_" + userId, String.valueOf(tempTenths));
        return HostParamsStore.update(PREFS_NAME, u);
    }

    /**
     * Rewrite a sticky ACTION_BATTERY_CHANGED intent in place when battery
     * spoofing is configured for the current virtual user. Returns the same
     * intent for chaining.
     */
    public static Intent applyBatterySpoof(Intent intent) {
        if (intent == null || !Intent.ACTION_BATTERY_CHANGED.equals(intent.getAction())) {
            return intent;
        }
        try {
            int userId = currentUserId();
            int level = getBatteryLevel(userId);
            if (level < 0) {
                return intent;
            }
            level = Math.max(0, Math.min(100, level));
            intent.putExtra(BatteryManager.EXTRA_LEVEL, level);
            intent.putExtra(BatteryManager.EXTRA_SCALE, 100);
            intent.putExtra(BatteryManager.EXTRA_TEMPERATURE, getBatteryTempTenths(userId));
            intent.putExtra(BatteryManager.EXTRA_STATUS,
                    level >= 100 ? BatteryManager.BATTERY_STATUS_FULL
                            : BatteryManager.BATTERY_STATUS_DISCHARGING);
            intent.putExtra(BatteryManager.EXTRA_PLUGGED, 0);
            intent.putExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_GOOD);
            if (TextUtils.isEmpty(intent.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY))) {
                intent.putExtra(BatteryManager.EXTRA_TECHNOLOGY, "Li-ion");
            }
        } catch (Throwable ignored) {
        }
        return intent;
    }
    // ---- Location joystick overlay ----

    /**
     * The floating joystick that moves the virtual location inside guest
     * apps. Default OFF: it used to appear uninvited whenever fake
     * location was on, which confused users. Only shown when the user
     * explicitly enables it on the Virtual Location page.
     */
    public static boolean isJoystickEnabled(int userId) {
        return bool(all(), "loc_joystick_" + userId, false);
    }

    public static boolean saveJoystick(int userId, boolean enabled) {
        Map<String, String> u = new HashMap<>();
        u.put("loc_joystick_" + userId, String.valueOf(enabled));
        return HostParamsStore.update(PREFS_NAME, u);
    }

    // ---- Saved places (favorites), shared across profiles ----

    /** Encoded as lines of name|lat|lng; name is sanitized on save. */
    public static String getSavedPlacesRaw() {
        return str(all(), "loc_places_v1", "");
    }

    public static boolean saveSavedPlacesRaw(String raw) {
        Map<String, String> u = new HashMap<>();
        u.put("loc_places_v1", raw == null ? "" : raw);
        return HostParamsStore.update(PREFS_NAME, u);
    }

}
