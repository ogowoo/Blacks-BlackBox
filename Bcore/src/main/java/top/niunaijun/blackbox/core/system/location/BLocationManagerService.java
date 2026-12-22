package top.niunaijun.blackbox.core.system.location;

import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.AtomicFile;
import android.util.SparseArray;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

import black.android.location.BRILocationListenerStub;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.env.BEnvironment;
import top.niunaijun.blackbox.core.system.ISystemService;
import top.niunaijun.blackbox.entity.location.BCell;
import top.niunaijun.blackbox.entity.location.BLocation;
import top.niunaijun.blackbox.entity.location.BLocationConfig;
import top.niunaijun.blackbox.fake.device.VirtualParamsManager;
import top.niunaijun.blackbox.fake.frameworks.BLocationManager;
import top.niunaijun.blackbox.utils.compat.LocationListenerCompat;
import top.niunaijun.blackbox.utils.CloseUtils;
import top.niunaijun.blackbox.utils.BzFileUtils;
import top.niunaijun.blackbox.utils.Slog;


public class BLocationManagerService extends IBLocationManagerService.Stub implements ISystemService {
    public static final String TAG = "BLocationManagerService";

    private static final BLocationManagerService sService = new BLocationManagerService();
    private final SparseArray<HashMap<String, BLocationConfig>> mLocationConfigs = new SparseArray<>();
    // Legacy global cell holder (setGlobalCell etc.). The unified virtual
    // location itself is per profile since mvp12: mUnifiedConfigs[userId].
    // Before mvp12 one global switch/coordinate was shared by every
    // profile, so setting location in profile A silently changed profile
    // B (dual-profile crosstalk). Old config files migrate to profile 0.
    private final BLocationConfig mGlobalConfig = new BLocationConfig();
    private final SparseArray<BLocationConfig> mUnifiedConfigs = new SparseArray<>();
    private static final int CONF_MAGIC_V2 = 0x564C4F32; // "VLO2"

    private BLocationConfig unifiedConfigLocked(int userId) {
        synchronized (mUnifiedConfigs) {
            BLocationConfig config = mUnifiedConfigs.get(userId);
            if (config == null) {
                config = new BLocationConfig();
                config.pattern = BLocationManager.CLOSE_MODE;
                mUnifiedConfigs.put(userId, config);
            }
            return config;
        }
    }
    private final Map<IBinder, LocationRecord> mLocationListeners = new ConcurrentHashMap<>();
    private final Executor mThreadPool = Executors.newCachedThreadPool();

    public static BLocationManagerService get() {
        return sService;
    }

    private BLocationConfig getOrCreateConfig(int userId, String pkg) {
        synchronized (mLocationConfigs) {
            HashMap<String, BLocationConfig> pkgs = mLocationConfigs.get(userId);
            if (pkgs == null) {
                pkgs = new HashMap<>();
                mLocationConfigs.put(userId, pkgs);
            }
            BLocationConfig config = pkgs.get(pkg);
            if (config == null) {
                config = new BLocationConfig();
                config.pattern = BLocationManager.CLOSE_MODE;
                pkgs.put(pkg, config);
            }
            return config;
        }
    }

    public int getPattern(int userId, String pkg) {
        synchronized (mLocationConfigs) {
            BLocationConfig config = getOrCreateConfig(userId, pkg);
            return config.pattern;
        }
    }

    /** Unified virtual location, per profile: pattern is the on/off flag
     *  (GLOBAL_MODE=on), location is that profile's coordinate. Single
     *  source of truth for both settings UIs, isolated per virtual user. */
    private boolean unifiedEnabledLocked(int userId) {
        BLocationConfig config = unifiedConfigLocked(userId);
        synchronized (config) {
            return config.pattern == BLocationManager.GLOBAL_MODE
                    && config.location != null
                    && !config.location.isEmpty();
        }
    }

    @Override
    public boolean isUnifiedLocationEnabled() {
        return unifiedEnabledLocked(0);
    }

    @Override
    public boolean isUnifiedLocationEnabledForUser(int userId) {
        return unifiedEnabledLocked(userId);
    }

    @Override
    public BLocation getUnifiedLocation(int userId) {
        BLocationConfig config = unifiedConfigLocked(userId);
        synchronized (config) {
            return config.location;
        }
    }

    @Override
    public void setUnifiedLocation(int userId, boolean enabled, BLocation location) {
        BLocationConfig unified = unifiedConfigLocked(userId);
        synchronized (unified) {
            if (location != null && !location.isEmpty()) {
                unified.location = location;
            }
            unified.pattern = enabled
                    ? BLocationManager.GLOBAL_MODE : BLocationManager.CLOSE_MODE;
        }
        // The unified switch takes over for this user: clear per-app
        // overrides/opt-outs so every app follows the same coordinate
        // (or the same off state). Per-app OWN can be re-set afterwards
        // on the base fake-location page.
        synchronized (mLocationConfigs) {
            HashMap<String, BLocationConfig> pkgs = mLocationConfigs.get(userId);
            if (pkgs != null) {
                for (BLocationConfig config : pkgs.values()) {
                    config.pattern = enabled
                            ? BLocationManager.GLOBAL_MODE
                            : BLocationManager.CLOSE_MODE;
                }
            }
        }
        save();
        Slog.i(TAG, "setUnifiedLocation userId=" + userId + " enabled=" + enabled
                + " loc=" + (location != null ? location.toString() : "null"));
    }

    @Override
    public void setUnifiedLocationKeepOverrides(int userId, boolean enabled, BLocation location) {
        BLocationConfig unified = unifiedConfigLocked(userId);
        synchronized (unified) {
            if (location != null && !location.isEmpty()) {
                unified.location = location;
            }
            unified.pattern = enabled
                    ? BLocationManager.GLOBAL_MODE : BLocationManager.CLOSE_MODE;
        }
        // Per-app OWN overrides / DISABLED opt-outs are intentionally
        // preserved; only apps following the global coordinate see the
        // change.
        save();
        Slog.i(TAG, "setUnifiedLocationKeepOverrides userId=" + userId
                + " enabled=" + enabled
                + " loc=" + (location != null ? location.toString() : "null"));
    }

    @Override
    public boolean setOwnLocation(int userId, String pkg, BLocation location) {
        if (pkg == null || pkg.trim().isEmpty()
                || location == null || location.isEmpty()) {
            Slog.w(TAG, "setOwnLocation rejected userId=" + userId + " pkg=" + pkg
                    + " loc=" + location);
            return false;
        }
        synchronized (mLocationConfigs) {
            BLocationConfig config = getOrCreateConfig(userId, pkg);
            config.location = location;
            config.pattern = BLocationManager.OWN_MODE;
        }
        save();
        int pattern;
        BLocation stored;
        synchronized (mLocationConfigs) {
            BLocationConfig config = getOrCreateConfig(userId, pkg);
            pattern = config.pattern;
            stored = config.location;
        }
        boolean ok = pattern == BLocationManager.OWN_MODE
                && stored != null && stored.equals(location);
        Slog.i(TAG, "setOwnLocation userId=" + userId + " pkg=" + pkg
                + " loc=" + location + " readBackOk=" + ok
                + " unifiedEnabled=" + unifiedEnabledLocked(userId));
        return ok;
    }

    @Override
    public boolean isFakeLocationEnabledForApp(int userId, String pkg) {
        if (pkg == null) {
            return false;
        }
        int pattern;
        BLocation location;
        synchronized (mLocationConfigs) {
            BLocationConfig config = getOrCreateConfig(userId, pkg);
            pattern = config.pattern;
            location = config.location;
        }
        switch (pattern) {
            case BLocationManager.OWN_MODE:
                // Independent coordinate: effective even when the
                // unified/global switch is off.
                return location != null && !location.isEmpty();
            case BLocationManager.DISABLED_MODE:
                return false;
            case BLocationManager.GLOBAL_MODE:
            case BLocationManager.CLOSE_MODE:
            default:
                return unifiedEnabledLocked(userId);
        }
    }

    @Override
    public void setPattern(int userId, String pkg, int pattern) {
        synchronized (mLocationConfigs) {
            getOrCreateConfig(userId, pkg).pattern = pattern;
        }
        save();
    }

    @Override
    public void setCell(int userId, String pkg, BCell cell) {
        synchronized (mLocationConfigs) {
            getOrCreateConfig(userId, pkg).cell = cell;
        }
        save();
    }

    @Override
    public void setAllCell(int userId, String pkg, List<BCell> cells) {
        synchronized (mLocationConfigs) {
            getOrCreateConfig(userId, pkg).allCell = cells;
        }
        save();
    }

    @Override
    public void setNeighboringCell(int userId, String pkg, List<BCell> cells) {
        synchronized (mLocationConfigs) {
            getOrCreateConfig(userId, pkg).neighboringCellInfo = cells;
        }
        save();
    }

    @Override
    public List<BCell> getNeighboringCell(int userId, String pkg) {
        int pattern;
        List<BCell> neighboringCellInfo;
        synchronized (mLocationConfigs) {
            BLocationConfig config = getOrCreateConfig(userId, pkg);
            pattern = config.pattern;
            neighboringCellInfo = config.neighboringCellInfo;
        }
        switch (pattern) {
            case BLocationManager.OWN_MODE:
                return neighboringCellInfo;
            case BLocationManager.DISABLED_MODE:
                return null;
            case BLocationManager.GLOBAL_MODE:
            case BLocationManager.CLOSE_MODE:
            default:
                return unifiedEnabledLocked(userId) ? getGlobalNeighboringCell() : null;
        }
    }

    @Override
    public void setGlobalCell(BCell cell) {
        synchronized (mGlobalConfig) {
            mGlobalConfig.cell = cell;
            save();
        }
    }

    @Override
    public void setGlobalAllCell(List<BCell> cells) {
        synchronized (mGlobalConfig) {
            mGlobalConfig.allCell = cells;
            save();
        }
    }

    @Override
    public void setGlobalNeighboringCell(List<BCell> cells) {
        synchronized (mGlobalConfig) {
            mGlobalConfig.neighboringCellInfo = cells;
            save();
        }
    }

    @Override
    public List<BCell> getGlobalNeighboringCell() {
        synchronized (mGlobalConfig) {
            return mGlobalConfig.neighboringCellInfo;
        }
    }

    @Override
    public BCell getCell(int userId, String pkg) {
        int pattern;
        BCell cell;
        synchronized (mLocationConfigs) {
            BLocationConfig config = getOrCreateConfig(userId, pkg);
            pattern = config.pattern;
            cell = config.cell;
        }
        switch (pattern) {
            case BLocationManager.OWN_MODE:
                return cell;
            case BLocationManager.DISABLED_MODE:
                return null;
            case BLocationManager.GLOBAL_MODE:
            case BLocationManager.CLOSE_MODE:
            default:
                if (!unifiedEnabledLocked(userId)) {
                    return null;
                }
                synchronized (mGlobalConfig) {
                    return mGlobalConfig.cell;
                }
        }
    }

    @Override
    public List<BCell> getAllCell(int userId, String pkg) {
        int pattern;
        List<BCell> cells;
        synchronized (mLocationConfigs) {
            BLocationConfig config = getOrCreateConfig(userId, pkg);
            pattern = config.pattern;
            cells = config.allCell;
        }
        switch (pattern) {
            case BLocationManager.OWN_MODE:
                return cells;
            case BLocationManager.DISABLED_MODE:
                return null;
            case BLocationManager.GLOBAL_MODE:
            case BLocationManager.CLOSE_MODE:
            default:
                if (!unifiedEnabledLocked(userId)) {
                    return null;
                }
                synchronized (mGlobalConfig) {
                    return mGlobalConfig.allCell;
                }
        }
    }

    @Override
    public void setLocation(int userId, String pkg, BLocation location) {
        synchronized (mLocationConfigs) {
            getOrCreateConfig(userId, pkg).location = location;
        }
        save();
        Slog.i(TAG, "setLocation userId=" + userId + " pkg=" + pkg + " loc=" + (location != null ? location.toString() : "null"));
    }

    @Override
    public BLocation getLocation(int userId, String pkg) {
        int pattern;
        BLocation location;
        synchronized (mLocationConfigs) {
            BLocationConfig config = getOrCreateConfig(userId, pkg);
            pattern = config.pattern;
            location = config.location;
        }
        switch (pattern) {
            case BLocationManager.OWN_MODE:
                return location;
            case BLocationManager.DISABLED_MODE:
                return null;
            case BLocationManager.GLOBAL_MODE:
            case BLocationManager.CLOSE_MODE:
            default:
                // Default apps follow this profile's unified coordinate.
                if (!unifiedEnabledLocked(userId)) {
                    return null;
                }
                return getUnifiedLocation(userId);
        }
    }

    @Override
    public void setGlobalLocation(BLocation location) {
        // Compatibility shim: the old global coordinate is profile 0's.
        BLocationConfig unified = unifiedConfigLocked(0);
        synchronized (unified) {
            unified.location = location;
        }
        save();
        Slog.i(TAG, "setGlobalLocation loc=" + (location != null ? location.toString() : "null"));
    }

    @Override
    public BLocation getGlobalLocation() {
        return getUnifiedLocation(0);
    }

    @Override
    public void requestLocationUpdates(IBinder listener, String packageName, int userId) throws RemoteException {
        if (listener == null || !listener.pingBinder()) {
            return;
        }
        if (mLocationListeners.containsKey(listener)) {
            // Re-registration of the same listener (common when an SDK
            // restarts its location session): make sure a dispatch loop
            // is actually running for it instead of silently keeping a
            // record whose loop already exited.
            addTask(listener);
            return;
        }
        listener.linkToDeath(new DeathRecipient() {
            @Override
            public void binderDied() {
                listener.unlinkToDeath(this, 0);
                mLocationListeners.remove(listener);
            }
        }, 0);
        LocationRecord record = new LocationRecord(packageName, userId);
        mLocationListeners.put(listener, record);
        addTask(listener);
    }

    @Override
    public void removeUpdates(IBinder listener) throws RemoteException {
        if (listener == null || !listener.pingBinder()) {
            return;
        }
        mLocationListeners.remove(listener);
    }

    private final java.util.Set<IBinder> mRunningTasks =
            java.util.Collections.newSetFromMap(new ConcurrentHashMap<>());

    private void addTask(IBinder locationListener) {
        if (!mRunningTasks.add(locationListener)) {
            return; // dispatch loop already running for this listener
        }
        mThreadPool.execute(() -> {
            try {
                dispatchLoop(locationListener);
            } finally {
                mRunningTasks.remove(locationListener);
            }
        });
    }

    private void dispatchLoop(IBinder locationListener) {
        {
            // Continuous updates: immediate first fix, then ~1s periodic
            // pushes with fresh timestamps and small stationary drift.
            // Map SDKs (e.g. AMap) wait for listener callbacks, not just
            // getLastKnownLocation, before drawing the location dot.
            java.util.Random random = new java.util.Random();
            boolean providerNotified = false;
            while (locationListener.pingBinder()) {
                LocationRecord locationRecord = mLocationListeners.get(locationListener);
                if (locationRecord == null) {
                    break; // removeUpdates called
                }
                BLocation location = getLocation(locationRecord.userId, locationRecord.packageName);
                if (location == null || location.isEmpty()) {
                    try {
                        Thread.sleep(500);
                    } catch (InterruptedException ignored) {
                    }
                    continue;
                }
                final Object listener = BRILocationListenerStub.get().asInterface(locationListener);
                if (!providerNotified) {
                    providerNotified = true;
                    BlackBoxCore.get().getHandler().post(() -> {
                        LocationListenerCompat.dispatchProviderEnabled(listener, android.location.LocationManager.GPS_PROVIDER);
                        LocationListenerCompat.dispatchProviderEnabled(listener, android.location.LocationManager.NETWORK_PROVIDER);
                        LocationListenerCompat.dispatchProviderEnabled(listener, "fused");
                    });
                }
                final android.location.Location sys =
                        location.convert2SystemLocationJittered(android.location.LocationManager.GPS_PROVIDER, random);
                BlackBoxCore.get().getHandler().post(() ->
                        LocationListenerCompat.dispatchLocationChanged(listener, sys));
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException ignored) {
                }
            }
            mLocationListeners.remove(locationListener);
        }
    }

    /**
     * One-time adoption of the coordinate previously saved on the Device
     * Spoofing page (VirtualParams store) into the unified engine config,
     * so an existing enabled setting keeps working after unification.
     * Per-app OWN overrides from the base page are left untouched.
     */
    private void migrateLegacyVirtualParamsLocation() {
        try {
            if (unifiedEnabledLocked(0)) {
                return;
            }
            if (VirtualParamsManager.isLocationEnabled(0)) {
                BLocation legacy = new BLocation(
                        VirtualParamsManager.getLatitude(0),
                        VirtualParamsManager.getLongitude(0));
                if (!legacy.isEmpty()) {
                    BLocationConfig unified = unifiedConfigLocked(0);
                    synchronized (unified) {
                        unified.location = legacy;
                        unified.pattern = BLocationManager.GLOBAL_MODE;
                    }
                    save();
                    Slog.i(TAG, "migrated legacy VirtualParams location " + legacy);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public void save() {
        synchronized (mGlobalConfig) {
            synchronized (mLocationConfigs) {
                Parcel parcel = Parcel.obtain();
                AtomicFile atomicFile = new AtomicFile(BEnvironment.getFakeLocationConf());
                FileOutputStream fileOutputStream = null;
                try {
                    parcel.writeInt(CONF_MAGIC_V2);
                    synchronized (mUnifiedConfigs) {
                        parcel.writeInt(mUnifiedConfigs.size());
                        for (int i = 0; i < mUnifiedConfigs.size(); i++) {
                            parcel.writeInt(mUnifiedConfigs.keyAt(i));
                            mUnifiedConfigs.valueAt(i).writeToParcel(parcel, 0);
                        }
                    }
                    mGlobalConfig.writeToParcel(parcel, 0);
                    parcel.writeInt(mLocationConfigs.size());
                    for (int i = 0; i < mLocationConfigs.size(); i++) {
                        int tmpUserId = mLocationConfigs.keyAt(i);
                        HashMap<String, BLocationConfig> configArrayMap = mLocationConfigs.valueAt(i);
                        parcel.writeInt(tmpUserId);
                        parcel.writeMap(configArrayMap);
                    }
                    parcel.setDataPosition(0);
                    fileOutputStream = atomicFile.startWrite();
                    BzFileUtils.writeParcelToOutput(parcel, fileOutputStream);
                    atomicFile.finishWrite(fileOutputStream);
                } catch (Throwable e) {
                    e.printStackTrace();
                    if (fileOutputStream != null) {
                        try {
                            atomicFile.failWrite(fileOutputStream);
                        } catch (Throwable failError) {
                            e.addSuppressed(failError);
                        }
                    }
                } finally {
                    parcel.recycle();
                    CloseUtils.close(fileOutputStream);
                }
            }
        }
    }

    public void loadConfig() {
        Parcel parcel = Parcel.obtain();
        InputStream is = null;
        try {
            File fakeLocationConf = BEnvironment.getFakeLocationConf();
            if (!fakeLocationConf.exists()) {
                return;
            }
            is = new FileInputStream(BEnvironment.getFakeLocationConf());
            byte[] bytes = BzFileUtils.toByteArray(is);
            parcel.unmarshall(bytes, 0, bytes.length);
            parcel.setDataPosition(0);

            int first = parcel.readInt();
            if (first == CONF_MAGIC_V2) {
                synchronized (mUnifiedConfigs) {
                    mUnifiedConfigs.clear();
                    int unifiedSize = parcel.readInt();
                    for (int i = 0; i < unifiedSize; i++) {
                        int userId = parcel.readInt();
                        BLocationConfig config = new BLocationConfig();
                        config.refresh(parcel);
                        mUnifiedConfigs.put(userId, config);
                    }
                }
                synchronized (mGlobalConfig) {
                    mGlobalConfig.refresh(parcel);
                }
            } else {
                // Pre-mvp12 format: one global config first. Its switch +
                // coordinate become profile 0's unified location; other
                // profiles start OFF instead of inheriting it.
                parcel.setDataPosition(0);
                BLocationConfig legacy = new BLocationConfig();
                legacy.refresh(parcel);
                synchronized (mGlobalConfig) {
                    mGlobalConfig.cell = legacy.cell;
                    mGlobalConfig.allCell = legacy.allCell;
                    mGlobalConfig.neighboringCellInfo = legacy.neighboringCellInfo;
                }
                BLocationConfig unified0 = unifiedConfigLocked(0);
                synchronized (unified0) {
                    unified0.pattern = legacy.pattern;
                    unified0.location = legacy.location;
                }
                Slog.i(TAG, "migrated pre-mvp12 global location config to profile 0");
            }

            synchronized (mLocationConfigs) {
                mLocationConfigs.clear();
                int size = parcel.readInt();
                for (int i = 0; i < size; i++) {
                    int userId = parcel.readInt();
                    HashMap<String, BLocationConfig> configArrayMap = parcel.readHashMap(BLocationConfig.class.getClassLoader());
                    mLocationConfigs.put(userId, configArrayMap);
                    Slog.d(TAG, "load userId: " + userId + ", config: " + configArrayMap);
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
            Slog.d(TAG, "bad config");
            BzFileUtils.deleteDir(BEnvironment.getFakeLocationConf());
        } finally {
            parcel.recycle();
            CloseUtils.close(is);
        }
    }

    @Override
    public void systemReady() {
        loadConfig();
        migrateLegacyVirtualParamsLocation();
        for (IBinder iBinder : mLocationListeners.keySet()) {
            addTask(iBinder);
        }
    }
}
