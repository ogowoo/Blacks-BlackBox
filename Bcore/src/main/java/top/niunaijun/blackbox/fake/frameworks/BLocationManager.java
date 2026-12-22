package top.niunaijun.blackbox.fake.frameworks;

import android.os.IBinder;
import android.os.RemoteException;

import java.util.ArrayList;
import java.util.List;

import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.core.system.ServiceManager;
import top.niunaijun.blackbox.core.system.location.IBLocationManagerService;
import top.niunaijun.blackbox.entity.location.BCell;
import top.niunaijun.blackbox.entity.location.BLocation;


public class BLocationManager extends BlackManager<IBLocationManagerService> {
    private static final BLocationManager sLocationManager = new BLocationManager();

    /** Follow the unified (global) virtual location; off when it is off. */
    public static final int CLOSE_MODE = 0;
    /** Follow the unified (global) virtual location (explicit). */
    public static final int GLOBAL_MODE = 1;
    /** Per-app override coordinate set on the base fake-location page. */
    public static final int OWN_MODE = 2;
    /** Explicit per-app opt-out: no fake location even if unified is on. */
    public static final int DISABLED_MODE = 3;

    public static BLocationManager get() {
        return sLocationManager;
    }

    @Override
    protected String getServiceName() {
        return ServiceManager.LOCATION_MANAGER;
    }

    /**
     * Single source of truth is the engine config in
     * BLocationManagerService (fake-location.conf): the unified/global
     * coordinate shared by the Device Spoofing page and the base
     * fake-location page, plus optional per-app OWN overrides.
     * All gating (isLocationEnabled, permission grant, continuous
     * dispatch, GNSS simulation) follows this.
     */
    public static boolean isFakeLocationEnable() {
        // Per-app gating, decided by the engine from this app's own
        // pattern: OWN is effective even when the unified/global
        // switch is off; followers need the global switch on;
        // DISABLED is always off.
        try {
            return get().isFakeLocationEnabledForApp(
                    BActivityThread.getUserId(), BActivityThread.getAppPackageName());
        } catch (Throwable ignored) {
            return false;
        }
    }

    public boolean isFakeLocationEnabledForApp(int userId, String pkg) {
        try {
            IBLocationManagerService service = getService();
            return service != null && service.isFakeLocationEnabledForApp(userId, pkg);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Atomically save a per-app OWN coordinate; true if read-back matches. */
    public boolean setOwnLocation(int userId, String pkg, BLocation location) {
        try {
            IBLocationManagerService service = getService();
            return service != null && service.setOwnLocation(userId, pkg, location);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Effective virtual location from the unified engine config. */
    public static BLocation getEffectiveLocation(int userId, String pkg) {
        try {
            return get().getLocation(userId, pkg);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void disableFakeLocation(int userId,String pkg){
        get().setPattern(userId,pkg,DISABLED_MODE);
    }

    /** Write the unified virtual location; resets per-app patterns of the user. */
    public void setUnifiedLocation(int userId, boolean enabled, BLocation location) {
        try {
            getService().setUnifiedLocation(userId, enabled, location);
        } catch (RemoteException e) {
            e.printStackTrace();
        }
    }

    /** Write the unified virtual location, keeping per-app overrides. */
    public void setUnifiedLocationKeepOverrides(int userId, boolean enabled, BLocation location) {
        try {
            getService().setUnifiedLocationKeepOverrides(userId, enabled, location);
        } catch (RemoteException e) {
            e.printStackTrace();
        }
    }

    public boolean isUnifiedLocationEnabled() {
        return isUnifiedLocationEnabledForUser(0);
    }

    public boolean isUnifiedLocationEnabledForUser(int userId) {
        try {
            return getService().isUnifiedLocationEnabledForUser(userId);
        } catch (RemoteException e) {
            e.printStackTrace();
        }
        return false;
    }

    /** Unified coordinate configured for this profile, or null. */
    public BLocation getUnifiedLocation(int userId) {
        try {
            return getService().getUnifiedLocation(userId);
        } catch (RemoteException e) {
            e.printStackTrace();
        }
        return null;
    }

    public void setPattern(int userId, String pkg, int pattern) {
        try {
            getService().setPattern(userId, pkg, pattern);
        } catch (RemoteException e) {
            e.printStackTrace();
        }
    }

    public int getPattern(int userId, String pkg) {
        try {
            return getService().getPattern(userId, pkg);
        } catch (RemoteException e) {
            e.printStackTrace();
        }
        return CLOSE_MODE;
    }

    public void setCell(int userId, String pkg, BCell cell) {
        try {
            getService().setCell(userId, pkg, cell);
        } catch (RemoteException e) {
            e.printStackTrace();
        }
    }

    public void setAllCell(int userId, String pkg, List<BCell> cells) {
        try {
            getService().setAllCell(userId, pkg, cells);
        } catch (RemoteException e) {
            e.printStackTrace();
        }
    }

    public List<BCell> getNeighboringCell(int userId, String pkg) {
        try {
            return getService().getNeighboringCell(userId, pkg);
        } catch (RemoteException e) {
            e.printStackTrace();
        }
        return null;
    }

    public List<BCell> getGlobalNeighboringCell() {
        try {
            return getService().getGlobalNeighboringCell();
        } catch (RemoteException e) {
            e.printStackTrace();
        }
        return null;
    }

    public void setNeighboringCell(int userId, String pkg, List<BCell> cells) {
        try {
            getService().setNeighboringCell(userId, pkg, cells);
        } catch (RemoteException e) {
            e.printStackTrace();
        }
    }

    public void setGlobalCell(BCell cell) {
        try {
            getService().setGlobalCell(cell);
        } catch (RemoteException e) {
            e.printStackTrace();
        }
    }

    public void setGlobalAllCell(List<BCell> cells) {
        try {
            getService().setGlobalAllCell(cells);
        } catch (RemoteException e) {
            e.printStackTrace();
        }
    }

    public void setGlobalNeighboringCell(List<BCell> cells) {
        try {
            getService().setGlobalNeighboringCell(cells);
        } catch (RemoteException e) {
            e.printStackTrace();
        }
    }

    public BCell getCell(int userId, String pkg) {
        try {
            return getService().getCell(userId, pkg);
        } catch (RemoteException e) {
            e.printStackTrace();
        }
        return null;
    }

    public List<BCell> getAllCell(int userId, String pkg) {
        try {
            return getService().getAllCell(userId, pkg);
        } catch (RemoteException e) {
            e.printStackTrace();
        }
        return new ArrayList<>();
    }

    public void setLocation(int userId, String pkg, BLocation location) {
        try {
            getService().setLocation(userId, pkg, location);
        } catch (RemoteException e) {
            e.printStackTrace();
        }
    }

    public BLocation getLocation(int userId, String pkg) {
        try {
            return getService().getLocation(userId, pkg);
        } catch (RemoteException e) {
            e.printStackTrace();
        }
        return null;
    }

    public void setGlobalLocation(BLocation location) {
        try {
            getService().setGlobalLocation(location);
        } catch (RemoteException e) {
            e.printStackTrace();
        }
    }

    public BLocation getGlobalLocation() {
        try {
            return getService().getGlobalLocation();
        } catch (RemoteException e) {
            e.printStackTrace();
        }
        return null;
    }

    public void requestLocationUpdates(IBinder listener) {
        try {
            getService().requestLocationUpdates(listener, BActivityThread.getAppPackageName(), BActivityThread.getUserId());
        } catch (RemoteException e) {
            e.printStackTrace();
        }
    }

    public void removeUpdates(IBinder listener) {
        try {
            getService().removeUpdates(listener);
        } catch (RemoteException e) {
            e.printStackTrace();
        }
    }
}
