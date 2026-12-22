// IFakeLocationManager.aidl
package top.niunaijun.blackbox.core.system.location;

import top.niunaijun.blackbox.entity.location.BLocation;
import top.niunaijun.blackbox.entity.location.BCell;

import java.util.List;


interface IBLocationManagerService {
    int getPattern(int userId, String pkg);

    void setPattern(int userId, String pkg, int mode);

    void setCell(int userId, String pkg,in  BCell cell);

    void setAllCell(int userId, String pkg,in  List<BCell> cell);

    void setNeighboringCell(int userId, String pkg,in  List<BCell> cells);
    List<BCell> getNeighboringCell(int userId, String pkg);

    void setGlobalCell(in BCell cell);

    void setGlobalAllCell(in List<BCell> cell);

    void setGlobalNeighboringCell(in List<BCell> cell);

    List<BCell> getGlobalNeighboringCell();

    BCell getCell(int userId, String pkg);

    List<BCell> getAllCell(int userId, String pkg);

    void setLocation(int userId, String pkg,in  BLocation location);

    BLocation getLocation(int userId, String pkg);

    void setGlobalLocation(in BLocation location);

    BLocation getGlobalLocation();

    void requestLocationUpdates(in IBinder listener, String packageName, int userId);

    void removeUpdates(in IBinder listener);

    // Unified virtual location (single source of truth, shared by the
    // Device Spoofing page and the base fake-location page).
    void setUnifiedLocation(int userId, boolean enabled, in BLocation location);

    boolean isUnifiedLocationEnabled();

    // Per-profile unified virtual location (mvp12): each virtual user
    // (profile) has its own switch + coordinate. The no-arg variant above
    // is kept for compatibility and reports profile 0.
    boolean isUnifiedLocationEnabledForUser(int userId);

    BLocation getUnifiedLocation(int userId);

    // Like setUnifiedLocation but keeps per-app OWN overrides and
    // DISABLED opt-outs (used by the Virtual Location page, where the
    // global coordinate and per-app modes are managed side by side).
    void setUnifiedLocationKeepOverrides(int userId, boolean enabled, in BLocation location);

    // Atomically set a per-app OWN coordinate (location + pattern in one
    // write) and read it back. Works regardless of the unified/global
    // switch: the global switch only controls apps following it.
    // Returns true only if the stored pattern/coordinate match.
    boolean setOwnLocation(int userId, String pkg, in BLocation location);

    // Per-app gating: true when this app has an effective virtual
    // coordinate (OWN set, or following an enabled unified coordinate).
    boolean isFakeLocationEnabledForApp(int userId, String pkg);
}