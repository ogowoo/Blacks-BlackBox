package top.niunaijun.blackbox.core;


import android.os.Process;
import android.util.Log;

import androidx.annotation.Keep;

import java.io.File;
import java.util.List;

import dalvik.system.DexFile;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.utils.compat.DexFileCompat;

import top.niunaijun.blackbox.core.system.JarManager;
import top.niunaijun.blackbox.utils.Slog;


public class NativeCore {
    public static final String TAG = "NativeCore";

    private static final java.util.Set<String> sLoggedCallingUid =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());

    // mvp34: pid -> virtual uid cache for per-transaction caller
    // resolution. Entries expire so a recycled pid cannot keep a dead
    // guest's identity; negative results expire faster (the caller may
    // be a guest process the engine has not registered yet).
    private static final java.util.concurrent.ConcurrentHashMap<Integer, long[]> sPidBUidCache =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final ThreadLocal<Boolean> sResolvingCallingUid = new ThreadLocal<>();

    private static int resolveBUidByPid(int pid) {
        long now = android.os.SystemClock.elapsedRealtime();
        long[] cached = sPidBUidCache.get(pid);
        if (cached != null && now < cached[1]) {
            return (int) cached[0];
        }
        int buid = -1;
        if (!Boolean.TRUE.equals(sResolvingCallingUid.get())) {
            sResolvingCallingUid.set(Boolean.TRUE);
            try {
                buid = BlackBoxCore.getBActivityManager().getBUidByPid(pid);
            } catch (Throwable ignored) {
                buid = -1;
            } finally {
                sResolvingCallingUid.remove();
            }
        }
        long ttl = buid > 0 ? 30_000L : 2_000L;
        if (sPidBUidCache.size() > 256) {
            sPidBUidCache.clear();
        }
        sPidBUidCache.put(pid, new long[]{buid, now + ttl});
        return buid;
    }

    static {

        System.loadLibrary("blackbox");
    }

    public static native void init(int apiLevel);

    public static native void enableIO();

    public static native void addIORule(String targetPath, String relocatePath);

    public static native void hideXposed();

    public static native boolean disableHiddenApi();
    
    public static native boolean disableResourceLoading();

    public static native void enableChromiumLinkerReservationCompatibility(String nativeLibraryDirectory);

    public static native void setDeviceSpoof(
            String manufacturer,
            String brand,
            String model,
            String device,
            String product,
            String fingerprint,
            String serial
    );


    @Keep
    public static int getCallingUid(int origCallingUid) {
        int result = getCallingUidInternal(origCallingUid);
        // mvp25 diagnostic: in GMS processes, log what Binder identity
        // the authenticator-side code actually sees. The hook returns
        // the static process-start callingBUid, not the per-transaction
        // caller, and getCallingPid is not hooked at all (engine pid
        // for account-service-originated calls) -- if the 0p check
        // reads either, the next logcat shows it here.
        try {
            String pkg = BlackBoxCore.getAppPackageName();
            if ("com.google.android.gms".equals(pkg)
                    || "com.android.vending".equals(pkg)
                    || "com.google.android.gsf".equals(pkg)) {
                // mvp52: never walk the stack here. This runs inside
                // the native Binder.getCallingUid hook frame (JNI
                // replacement in libblackbox calling back into Java);
                // Thread.getStackTrace() -> VMStack_getThreadStackTrace
                // -> art::StackVisitor::WalkStack SIGSEGV'd on the
                // non-debuggable mvp51 build (nterp frames) at guest
                // startup: beforeCreateApplication ->
                // getSharedPreferences -> UserManager cache query ->
                // Binder.getCallingUid, killing Play on open three
                // times in the 2026-12-25 11:01 log. The caller name
                // was diagnostic only; drop it.
                String caller = "?";
                int callingPid = android.os.Binder.getCallingPid();
                String key = caller + "|" + origCallingUid + "|" + result + "|" + callingPid;
                // mvp27: cleared-identity calls (callingPid==0, e.g. the
                // authenticator transport inside GMS) are the 0p-check
                // path; log every one, not just the first per key, so
                // each addAccount attempt is visible in the next logcat.
                boolean clearedIdentity = callingPid == 0
                        && origCallingUid == BlackBoxCore.getHostUid();
                if (clearedIdentity || sLoggedCallingUid.add(key)) {
                    Log.i("LoginDiag", "getCallingUid orig=" + origCallingUid
                            + " result=" + result
                            + " callingPid=" + callingPid
                            + " myPid=" + android.os.Process.myPid()
                            + " ownBUid=" + BActivityThread.getBUid()
                            + " callingBUid=" + BlackBoxCore.getCallingBUid()
                            + " clearedIdentity=" + clearedIdentity
                            + " inPkg=" + pkg + " caller=" + caller);
                }
            }
        } catch (Throwable ignored) {
        }
        return result;
    }

    private static int getCallingUidInternal(int origCallingUid) {
        try {
            
            if (origCallingUid > 0 && origCallingUid < Process.FIRST_APPLICATION_UID)
                return origCallingUid;
            
            if (origCallingUid > Process.LAST_APPLICATION_UID)
                return origCallingUid;

            if (origCallingUid == BlackBoxCore.getHostUid()) {

                // mvp27: cleared-identity / self calls must present the
                // guest's OWN virtual uid, not the process starter's.
                // AbstractAccountAuthenticator's transport clears the
                // Binder identity before invoking the authenticator
                // impl, so on a real device Binder.getCallingUid()
                // inside GMS addAccount is GMS's own uid (the call is
                // relayed by AccountManagerService; the real caller is
                // in the stamped options). Our hook mapped the host uid
                // to the static callingBUid -- whoever started this
                // guest process. When Play started GMS, GMS saw
                // callingUid=10010 (vending) and its 0p check threw
                // "Only 0p apps are allowed to call this API" every
                // time; when the engine/GMS itself started GMS,
                // callingBUid happened to be 10009 (GMS) and the same
                // check passed. That starter lottery was the whole
                // nondeterminism (mvp25 log: 10010->fail x4,
                // 10009->onResult KEY_INTENT x3; mvp26 logs: 10010->
                // fail x4 and x5). Cleared identity is recognizable:
                // orig uid is the host uid (== real myUid) with
                // callingPid 0; a genuine self-transaction has
                // callingPid == myPid. Both are "self" by Binder
                // semantics, for every guest package.
                int callingPid = android.os.Binder.getCallingPid();
                if (callingPid == 0 || callingPid == Process.myPid()) {
                    int ownBUid = BActivityThread.getBUid();
                    if (ownBUid >= Process.FIRST_APPLICATION_UID
                            && ownBUid <= Process.LAST_APPLICATION_UID) {
                        return ownBUid;
                    }
                }

                String appPackageName = BlackBoxCore.getAppPackageName();

                if (appPackageName != null && appPackageName.equals("com.google.android.webview")){
                    return Process.myUid();
                }

                // mvp34: resolve the ACTUAL per-transaction caller from
                // its pid. Every guest shares the host uid, so the raw
                // Binder uid cannot distinguish guests; the old code
                // returned the static callingBUid (whoever started this
                // process). A provider in GMS therefore saw calling
                // uid=10012 (mark.via, the process starter) for calls
                // from vending (source uid 10010) and
                // AttributionSource.enforceCallingUid threw
                // "Calling uid: 10012 doesn't match source uid: 10010"
                // on every cross-guest provider call (mvp33 log
                // 18:04:25/29/39/45), so those reads returned the
                // ContentProviderStub safe default (empty cursor) --
                // e.g. Finsky "Unexpected android-id = 0" /
                // "Cannot sync with 0 Android ID". The engine knows
                // pid -> guest process; ask it (cached). Callers that
                // are not guest processes (engine, system) resolve to
                // -1 and keep the old fallback below.
                if (appPackageName != null && callingPid > 0) {
                    int callerBUid = resolveBUidByPid(callingPid);
                    if (callerBUid >= Process.FIRST_APPLICATION_UID
                            && callerBUid <= Process.LAST_APPLICATION_UID) {
                        return callerBUid;
                    }
                }
                
                
                try {
                    int callingBUid = BlackBoxCore.getCallingBUid();
                    if (callingBUid > 0 && callingBUid < Process.LAST_APPLICATION_UID) {
                        return callingBUid;
                    }
                } catch (Exception e) {
                    Log.w(TAG, "Error getting calling BUid: " + e.getMessage());
                }
                
                
                // mvp52: the old fallback walked the stack looking
                // for Settings/FeatureFlag callers to return
                // SYSTEM_UID. Same WalkStack-across-native-hook-frame
                // SIGSEGV as the diagnostic above; removed. This
                // branch is only reached when callingBUid is invalid,
                // and returning the host uid below is the safe
                // default.

                
                return BlackBoxCore.getHostUid();
            }
            return origCallingUid;
        } catch (Throwable e) {
            // mvp52: catch Throwable, not just Exception -- an Error
            // escaping across the native hook frame leaves a pending
            // exception for the framework caller of
            // Binder.getCallingUid.
            try {
                Log.e(TAG, "Error in getCallingUid: " + e.getMessage());
            } catch (Throwable ignored) {
            }
            return Process.myUid();
        }
    }

    @Keep
    public static String redirectPath(String path) {
        return IOCore.get().redirectPath(path);
    }

    @Keep
    public static File redirectPath(File path) {
        return IOCore.get().redirectPath(path);
    }

    @Keep
    public static long[] loadEmptyDex() {
        try {
            File emptyJar = JarManager.getInstance().getEmptyJar();
            if (emptyJar == null) {
                Log.w(TAG, "Empty JAR not available, attempting sync initialization");
                JarManager.getInstance().initializeSync();
                emptyJar = JarManager.getInstance().getEmptyJar();
            }
            
            if (emptyJar == null || !emptyJar.exists()) {
                Log.e(TAG, "Empty JAR file not found or invalid");
                return new long[]{};
            }
            
            DexFile dexFile = new DexFile(emptyJar);
            List<Long> cookies = DexFileCompat.getCookies(dexFile);
            long[] longs = new long[cookies.size()];
            for (int i = 0; i < cookies.size(); i++) {
                longs[i] = cookies.get(i);
            }
            Log.d(TAG, "Successfully loaded empty DEX with " + cookies.size() + " cookies");
            return longs;
        } catch (Exception e) {
            Log.e(TAG, "Failed to load empty DEX", e);
        }
        return new long[]{};
    }
    
    
    private static long[] createFallbackEmptyDex() {
        try {
            Slog.d(TAG, "Creating fallback empty DEX");
            
            
            
            byte[] emptyDexBytes = createMinimalDexBytes();
            
            
            File tempDexFile = File.createTempFile("fallback_empty", ".dex");
            tempDexFile.deleteOnExit();
            
            java.io.FileOutputStream fos = new java.io.FileOutputStream(tempDexFile);
            fos.write(emptyDexBytes);
            fos.close();
            
            
            DexFile dexFile = new DexFile(tempDexFile);
            List<Long> cookies = DexFileCompat.getCookies(dexFile);
            
            if (cookies != null && !cookies.isEmpty()) {
                long[] longs = new long[cookies.size()];
                for (int i = 0; i < cookies.size(); i++) {
                    longs[i] = cookies.get(i);
                }
                
                Slog.d(TAG, "Successfully created fallback empty DEX with " + cookies.size() + " cookies");
                return longs;
            }
            
        } catch (Exception e) {
            Slog.e(TAG, "Error creating fallback empty DEX: " + e.getMessage());
        }
        
        
        Slog.w(TAG, "Returning empty DEX array as last resort");
        return new long[]{};
    }
    
    
    private static byte[] createMinimalDexBytes() {
        
        
        
        
        
        byte[] dexHeader = {
            'd', 'e', 'x', '\n',  
            0x30, 0x33, 0x35, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x70, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00   
        };
        
        return dexHeader;
    }
}
