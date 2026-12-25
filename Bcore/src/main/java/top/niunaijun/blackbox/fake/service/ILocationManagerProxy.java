package top.niunaijun.blackbox.fake.service;

import android.app.PendingIntent;
import android.content.Context;
import android.location.LocationManager;
import android.os.IBinder;
import android.os.IInterface;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;

import black.android.location.BRILocationManagerStub;
import black.android.location.provider.BRProviderProperties;
import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.entity.location.BLocation;
import top.niunaijun.blackbox.fake.location.FakeLocationPendingIntentDispatcher;
import top.niunaijun.blackbox.fake.frameworks.BLocationManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.compat.ParceledListSliceCompat;


public class ILocationManagerProxy extends BinderInvocationStub {
    public static final String TAG = "ILocationManagerProxy";

    public ILocationManagerProxy() {
        super(BRServiceManager.get().getService(Context.LOCATION_SERVICE));
    }

    @Override
    protected Object getWho() {
        return BRILocationManagerStub.get().asInterface(BRServiceManager.get().getService(Context.LOCATION_SERVICE));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.LOCATION_SERVICE);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {

        MethodParameterUtils.replaceFirstAppPkg(args);
        
        
        String packageName = BActivityThread.getAppPackageName();
        if (packageName != null && packageName.equals("com.google.android.gms")) {
            
            if (method.getName().equals("getLastLocation") || 
                method.getName().equals("getLastKnownLocation") ||
                method.getName().equals("requestLocationUpdates")) {
                Log.w(TAG, "Blocking location request from Google Play Services to prevent crash");
                return null;
            }
        }

        // No effective virtual coordinate (per-app DISABLED, or
        // follow-global while the global switch is off) means real
        // location: fall through to the host location service with the
        // host package/uid, exactly like a normal app. The hooks below
        // only synthesize when fake location is effective for this app.
        
        return super.invoke(proxy, method, args);
    }

    private static String providerArg(Object[] args) {
        if (args != null) {
            for (Object arg : args) {
                if (arg instanceof String) {
                    String v = (String) arg;
                    if (LocationManager.GPS_PROVIDER.equals(v)
                            || LocationManager.NETWORK_PROVIDER.equals(v)
                            || LocationManager.PASSIVE_PROVIDER.equals(v)
                            || "fused".equals(v)) {
                        return v;
                    }
                }
            }
        }
        return LocationManager.GPS_PROVIDER;
    }

    private static Object defaultReturn(Method method) {
        if (method == null) {
            return null;
        }
        Class<?> rt = method.getReturnType();
        if (rt == null || rt == Void.TYPE) {
            return null;
        }
        if (rt == Boolean.TYPE) {
            return true;
        }
        if (rt == Integer.TYPE) {
            return 0;
        }
        if (rt == Long.TYPE) {
            return 0L;
        }
        if (rt == Float.TYPE) {
            return 0f;
        }
        if (rt == Double.TYPE) {
            return 0d;
        }
        if (rt == Short.TYPE) {
            return (short) 0;
        }
        if (rt == Byte.TYPE) {
            return (byte) 0;
        }
        if (rt == Character.TYPE) {
            return (char) 0;
        }
        return null;
    }

    /**
     * Real-location passthrough that must never kill the guest process.
     * Privileged guests (e.g. cloned GMS) set LocationRequest
     * hideFromAppOps, which the real LocationManagerService rejects for
     * the host uid with SecurityException(UPDATE_APP_OPS_STATS); GMS
     * left it uncaught on a handler thread and the whole process died
     * mid add-account bind (logcat 2026-12-23 14:52:00.242), hanging
     * Play's login tap. Retry once with a cloned request whose
     * hideFromAppOps is cleared (identity already sanitized by invoke);
     * if the service still refuses, degrade to the neutral return
     * instead of propagating a fatal exception into the guest.
     */
    static Object invokeRealLocation(Object who, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(who, args);
        } catch (java.lang.reflect.InvocationTargetException e) {
            if (!(e.getCause() instanceof SecurityException)) throw e.getCause();
            Object[] retry = clearHideFromAppOps(args);
            if (retry != null) {
                try {
                    Object r = method.invoke(who, retry);
                    Log.i(TAG, method.getName() + " real call ok after clearing hideFromAppOps");
                    return r;
                } catch (java.lang.reflect.InvocationTargetException e2) {
                    if (!(e2.getCause() instanceof SecurityException)) throw e2.getCause();
                    Log.w(TAG, method.getName() + " real call still refused: " + e2.getCause());
                }
            } else {
                Log.w(TAG, method.getName() + " real call refused: " + e.getCause());
            }
            return defaultReturn(method);
        }
    }

    private static Object[] clearHideFromAppOps(Object[] args) {
        if (args == null) return null;
        Object[] copy = null;
        for (int i = 0; i < args.length; i++) {
            Object a = args[i];
            if (a == null || !"android.location.LocationRequest".equals(a.getClass().getName())) continue;
            try {
                Object clone;
                try {
                    clone = a.getClass().getConstructor(a.getClass()).newInstance(a);
                } catch (Throwable noCopyCtor) {
                    clone = a;
                }
                boolean cleared = false;
                try {
                    Method m = clone.getClass().getDeclaredMethod("setHideFromAppOps", boolean.class);
                    m.setAccessible(true);
                    m.invoke(clone, false);
                    cleared = true;
                } catch (Throwable ignored) {
                }
                if (!cleared) {
                    java.lang.reflect.Field f = clone.getClass().getDeclaredField("mHideFromAppOps");
                    f.setAccessible(true);
                    f.setBoolean(clone, false);
                }
                if (copy == null) copy = args.clone();
                copy[i] = clone;
            } catch (Throwable t) {
                Log.w(TAG, "clearHideFromAppOps failed: " + t);
                return null;
            }
        }
        return copy;
    }

    private static String safeGetInterfaceDescriptor(IBinder binder) {
        if (binder == null) {
            return null;
        }
        try {
            return binder.getInterfaceDescriptor();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean looksLikeLocationListener(IBinder binder) {
        String desc = safeGetInterfaceDescriptor(binder);
        return desc != null && (desc.contains("ILocationListener") || desc.contains("location.ILocationListener"));
    }

    private static IBinder findBestBinderCandidate(Object[] args) {
        if (args == null) {
            return null;
        }
        IBinder firstBinder = null;
        for (Object arg : args) {
            if (arg == null) {
                continue;
            }
            IBinder b = null;
            if (arg instanceof IInterface) {
                try {
                    b = ((IInterface) arg).asBinder();
                } catch (Throwable ignored) {
                }
            } else if (arg instanceof IBinder) {
                b = (IBinder) arg;
            }
            if (b == null) {
                continue;
            }
            if (firstBinder == null) {
                firstBinder = b;
            }
            if (looksLikeLocationListener(b)) {
                return b;
            }
        }
        return firstBinder;
    }

    /**
     * Binder that is really an ILocationListener, or null. Modern
     * requestLocationUpdates/registerLocationListener overloads carry
     * other binders too (IRemoteCallback, executor tokens); registering
     * the first binder found (previous behaviour) can subscribe a
     * non-listener, after which no callback ever arrives and the
     * PendingIntent form is never reached.
     */
    private static IBinder findLocationListenerBinder(Object[] args) {
        if (args == null) {
            return null;
        }
        for (Object arg : args) {
            IBinder b = null;
            if (arg instanceof IInterface) {
                try {
                    b = ((IInterface) arg).asBinder();
                } catch (Throwable ignored) {
                }
            } else if (arg instanceof IBinder) {
                b = (IBinder) arg;
            }
            if (b != null && looksLikeLocationListener(b)) {
                return b;
            }
        }
        return null;
    }

    private static PendingIntent findPendingIntent(Object[] args) {
        if (args == null) {
            return null;
        }
        for (Object arg : args) {
            if (arg instanceof PendingIntent) {
                return (PendingIntent) arg;
            }
        }
        return null;
    }

    // ---- Simulated GNSS status ----
    // Map SDKs register GnssStatus.Callback and may withhold the location
    // dot until satellite status / first-fix arrives. We synthesize a
    // plausible constellation and push it ~1/s while registered.
    private static final ConcurrentHashMap<IBinder, Thread> GNSS_THREADS = new ConcurrentHashMap<>();

    private static Object buildGnssStatus() {
        // GnssStatus hidden constructor signature varies by API level;
        // try the known shapes reflectively.
        int count = 14;
        int[] prnWithFlags = new int[count];
        float[] cn0 = new float[count];
        float[] elev = new float[count];
        float[] azim = new float[count];
        float[] carrier = new float[count];
        float[] baseband = new float[count];
        Random r = new Random(42);
        for (int i = 0; i < count; i++) {
            int constellation = (i % 4) + 1; // GPS/GLONASS/Galileo/BeiDou-ish
            int svid = 1 + r.nextInt(30);
            // flags: HAS_EPHEMERIS|HAS_ALMANAC|USED_IN_FIX|HAS_CARRIER_FREQUENCY
            int flags = 0x1 | 0x2 | (i < 10 ? 0x4 : 0) | 0x8;
            prnWithFlags[i] = (constellation << 24) | (flags << 16) | svid;
            cn0[i] = 28f + r.nextFloat() * 16f;
            elev[i] = 12f + r.nextFloat() * 65f;
            azim[i] = r.nextFloat() * 360f;
            carrier[i] = 1575420000f;
            baseband[i] = cn0[i] - 2f;
        }
        try {
            Class<?> cls = Class.forName("android.location.GnssStatus");
            for (java.lang.reflect.Constructor<?> c : cls.getDeclaredConstructors()) {
                Class<?>[] pt = c.getParameterTypes();
                try {
                    c.setAccessible(true);
                    if (pt.length == 7 && pt[0] == int.class) {
                        return c.newInstance(count, prnWithFlags, cn0, elev, azim, carrier, baseband);
                    }
                    if (pt.length == 6 && pt[0] == int.class) {
                        return c.newInstance(count, prnWithFlags, cn0, elev, azim, carrier);
                    }
                    if (pt.length == 5 && pt[0] == int.class) {
                        return c.newInstance(count, prnWithFlags, cn0, elev, azim);
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void invokeListener(Object listener, String name, Object... params) {
        if (listener == null) return;
        try {
            for (Method m : listener.getClass().getMethods()) {
                if (!name.equals(m.getName())) continue;
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length != params.length) continue;
                boolean ok = true;
                for (int i = 0; i < pt.length; i++) {
                    if (params[i] != null && !pt[i].isInstance(params[i])
                            && !(pt[i] == int.class && params[i] instanceof Integer)) {
                        ok = false; break;
                    }
                }
                if (!ok) continue;
                m.setAccessible(true);
                m.invoke(listener, params);
                return;
            }
        } catch (Throwable t) {
            Log.w(TAG, "gnss callback " + name + " failed: " + t.getMessage());
        }
    }

    private static Object findInterfaceArg(Object[] args, String descriptorPart) {
        if (args == null) return null;
        Object fallback = null;
        for (Object arg : args) {
            if (arg instanceof IInterface) {
                String desc = safeGetInterfaceDescriptor(((IInterface) arg).asBinder());
                if (desc != null && desc.contains(descriptorPart)) return arg;
                if (fallback == null) fallback = arg;
            }
        }
        return fallback;
    }

    @ProxyMethod("registerGnssStatusCallback")
    public static class RegisterGnssStatusCallback extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (!BLocationManager.isFakeLocationEnable()) {
                return method.invoke(who, args);
            }
            final Object listener = findInterfaceArg(args, "IGnssStatusListener");
            if (listener == null) return true;
            final IBinder binder = ((IInterface) listener).asBinder();
            if (GNSS_THREADS.containsKey(binder)) return true;
            Thread t = new Thread(() -> {
                invokeListener(listener, "onGnssStarted");
                invokeListener(listener, "onFirstFix", 800);
                while (!Thread.currentThread().isInterrupted() && binder.pingBinder()
                        && GNSS_THREADS.containsKey(binder)) {
                    Object status = buildGnssStatus();
                    if (status != null) {
                        invokeListener(listener, "onSvStatusChanged", status);
                    }
                    try { Thread.sleep(1000); } catch (InterruptedException e) { break; }
                }
                GNSS_THREADS.remove(binder);
            }, "bb-gnss-status");
            t.setDaemon(true);
            GNSS_THREADS.put(binder, t);
            t.start();
            return true;
        }
    }

    @ProxyMethod("unregisterGnssStatusCallback")
    public static class UnregisterGnssStatusCallback extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object listener = findInterfaceArg(args, "IGnssStatusListener");
            if (listener != null) {
                Thread t = GNSS_THREADS.remove(((IInterface) listener).asBinder());
                if (t != null) t.interrupt();
            }
            if (!BLocationManager.isFakeLocationEnable()) {
                return method.invoke(who, args);
            }
            return defaultReturn(method);
        }
    }

    @ProxyMethod("addGpsStatusListener")
    public static class AddGpsStatusListener extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (BLocationManager.isFakeLocationEnable()) {
                Object listener = findInterfaceArg(args, "IGpsStatusListener");
                if (listener != null) {
                    invokeListener(listener, "onGpsStarted");
                    invokeListener(listener, "onFirstFix", 800);
                }
                return true;
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("registerGnssMeasurementsCallback")
    public static class RegisterGnssMeasurementsCallback extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (!BLocationManager.isFakeLocationEnable()) {
                return method.invoke(who, args);
            }
            return true;
        }
    }

    @ProxyMethod("registerGnssNavigationMessageCallback")
    public static class RegisterGnssNavigationMessageCallback extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (!BLocationManager.isFakeLocationEnable()) {
                return method.invoke(who, args);
            }
            return true;
        }
    }

    @ProxyMethod("hasProvider")
    public static class HasProvider extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (!BLocationManager.isFakeLocationEnable()) {
                return method.invoke(who, args);
            }
            String provider = args != null && args.length > 0 && args[0] instanceof String
                    ? (String) args[0] : null;
            return LocationManager.GPS_PROVIDER.equals(provider)
                    || LocationManager.NETWORK_PROVIDER.equals(provider)
                    || "fused".equals(provider)
                    || LocationManager.PASSIVE_PROVIDER.equals(provider);
        }
    }

    @ProxyMethod("getLastLocation")
    public static class GetLastLocation extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (BLocationManager.isFakeLocationEnable()) {
                BLocation loc = BLocationManager.getEffectiveLocation(BActivityThread.getUserId(), BActivityThread.getAppPackageName());
                return loc != null ? loc.convert2SystemLocation(providerArg(args)) : null;
            }
            // Real-location mode: forward to the host service.
            return invokeRealLocation(who, method, args);
        }
    }

    @ProxyMethod("getLastKnownLocation")
    public static class GetLastKnownLocation extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (BLocationManager.isFakeLocationEnable()) {
                BLocation loc = BLocationManager.getEffectiveLocation(BActivityThread.getUserId(), BActivityThread.getAppPackageName());
                return loc != null ? loc.convert2SystemLocation(providerArg(args)) : null;
            }
            return invokeRealLocation(who, method, args);
        }
    }

    @ProxyMethod("requestLocationUpdates")
    public static class RequestLocationUpdates extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (BLocationManager.isFakeLocationEnable()) {
                // PendingIntent form first: its overloads may also carry
                // unrelated binders, and a PendingIntent registration
                // must not be shadowed by a non-listener binder.
                PendingIntent pendingIntent = findPendingIntent(args);
                if (pendingIntent != null) {
                    FakeLocationPendingIntentDispatcher.register(pendingIntent);
                    return defaultReturn(method);
                }

                IBinder binder = findLocationListenerBinder(args);
                if (binder == null) {
                    binder = findBestBinderCandidate(args);
                }
                if (binder != null) {
                    BLocationManager.get().requestLocationUpdates(binder);
                    return defaultReturn(method);
                }

                // Fake location enabled, but no supported callback type found.
                return defaultReturn(method);
            }
            // Real-location mode: register with the host service.
            return invokeRealLocation(who, method, args);
        }
    }

    @ProxyMethod("registerLocationListener")
    public static class RegisterLocationListener extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (BLocationManager.isFakeLocationEnable()) {
                // PendingIntent form first: its overloads may also carry
                // unrelated binders, and a PendingIntent registration
                // must not be shadowed by a non-listener binder.
                PendingIntent pendingIntent = findPendingIntent(args);
                if (pendingIntent != null) {
                    FakeLocationPendingIntentDispatcher.register(pendingIntent);
                    return defaultReturn(method);
                }

                IBinder binder = findLocationListenerBinder(args);
                if (binder == null) {
                    binder = findBestBinderCandidate(args);
                }
                if (binder != null) {
                    BLocationManager.get().requestLocationUpdates(binder);
                    return defaultReturn(method);
                }

                return defaultReturn(method);
            }
            return invokeRealLocation(who, method, args);
        }
    }

    @ProxyMethod("getCurrentLocation")
    public static class GetCurrentLocation extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (!BLocationManager.isFakeLocationEnable()) {
                return invokeRealLocation(who, method, args);
            }

            BLocation loc = BLocationManager.getEffectiveLocation(BActivityThread.getUserId(), BActivityThread.getAppPackageName());
            if (loc == null) {
                return defaultReturn(method);
            }
            android.location.Location sys = loc.convert2SystemLocation();

            // Best-effort: deliver to any callback-ish binder in args (modern API).
            Object callback = null;
            if (args != null) {
                for (Object arg : args) {
                    if (arg instanceof IInterface) {
                        String desc = safeGetInterfaceDescriptor(((IInterface) arg).asBinder());
                        if (desc != null && desc.contains("ILocationCallback")) {
                            callback = arg;
                            break;
                        }
                    }
                }
            }
            if (callback != null) {
                try {
                    for (Method m : callback.getClass().getMethods()) {
                        if (m == null) {
                            continue;
                        }
                        if (!"onLocation".equals(m.getName()) && !"onLocationResult".equals(m.getName()) && !"onLocationChanged".equals(m.getName())) {
                            continue;
                        }
                        Class<?>[] p = m.getParameterTypes();
                        if (p == null || p.length != 1) {
                            continue;
                        }
                        if (p[0] == android.location.Location.class) {
                            m.invoke(callback, sys);
                            return defaultReturn(method);
                        }
                        if (List.class.isAssignableFrom(p[0])) {
                            m.invoke(callback, Collections.singletonList(sys));
                            return defaultReturn(method);
                        }
                        try {
                            Class<?> sliceClass = black.android.content.pm.BRParceledListSlice.getRealClass();
                            if (sliceClass != null && p[0] == sliceClass) {
                                Object slice = ParceledListSliceCompat.create(Collections.singletonList(sys));
                                m.invoke(callback, slice);
                                return defaultReturn(method);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "getCurrentLocation callback deliver failed: " + t.getMessage());
                }
            }

            // Fallback: if this call used an ILocationListener, register it for periodic updates.
            IBinder binder = findLocationListenerBinder(args);
            if (binder != null) {
                BLocationManager.get().requestLocationUpdates(binder);
            }
            return defaultReturn(method);
        }
    }

    @ProxyMethod("removeUpdates")
    public static class RemoveUpdates extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            PendingIntent pendingIntent = findPendingIntent(args);
            if (pendingIntent != null) {
                FakeLocationPendingIntentDispatcher.unregister(pendingIntent);
            }
            IBinder binder = findBestBinderCandidate(args);
            if (binder != null) {
                BLocationManager.get().removeUpdates(binder);
            }

            if (BLocationManager.isFakeLocationEnable()) {
                return defaultReturn(method);
            }
            try {
                return method.invoke(who, args);
            } catch (Exception e) {
                if (e.getCause() instanceof SecurityException) {
                    Log.w(TAG, "Location permission denied for removeUpdates, returning default");
                    return defaultReturn(method);
                }
                throw e;
            }
        }
    }

    @ProxyMethod("getProviderProperties")
    public static class GetProviderProperties extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object providerProperties;
            try {
                providerProperties = method.invoke(who, args);
            } catch (Exception e) {
                if (e.getCause() instanceof SecurityException) {
                    Log.w(TAG, "Location permission denied for getProviderProperties, returning null");
                    return null;
                }
                throw e;
            }
            if (BLocationManager.isFakeLocationEnable()) {
                BRProviderProperties.get(providerProperties)._set_mHasNetworkRequirement(false);
                if (BLocationManager.get().getCell(BActivityThread.getUserId(), BActivityThread.getAppPackageName()) == null) {
                    BRProviderProperties.get(providerProperties)._set_mHasCellRequirement(false);
                }
            }
            Log.i(TAG, "getProviderProperties provider="
                    + (args != null && args.length > 0 ? args[0] : null)
                    + " result=" + (providerProperties == null ? "null"
                    : providerProperties.getClass().getName()));
            return providerProperties;
        }
    }

    @ProxyMethod("isLocationEnabledForUser")
    public static class IsLocationEnabledForUser extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (BLocationManager.isFakeLocationEnable()) {
                return true;
            }
            // Real-location mode: report the host switch as-is.
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("isLocationEnabled")
    public static class IsLocationEnabled extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (BLocationManager.isFakeLocationEnable()) {
                return true;
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("removeGpsStatusListener")
    public static class RemoveGpsStatusListener extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (!BLocationManager.isFakeLocationEnable()) {
                return method.invoke(who, args);
            }
            return defaultReturn(method);
        }
    }

    @ProxyMethod("getBestProvider")
    public static class GetBestProvider extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (BLocationManager.isFakeLocationEnable()) {
                return LocationManager.GPS_PROVIDER;
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getAllProviders")
    public static class GetAllProviders extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (BLocationManager.isFakeLocationEnable()) {
                return Arrays.asList(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, "fused", LocationManager.PASSIVE_PROVIDER);
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getProviders")
    public static class GetProviders extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (BLocationManager.isFakeLocationEnable()) {
                return Arrays.asList(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, "fused", LocationManager.PASSIVE_PROVIDER);
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("isProviderEnabled")
    public static class IsProviderEnabled extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (!BLocationManager.isFakeLocationEnable()) {
                return method.invoke(who, args);
            }
            String provider = args != null && args.length > 0 ? (String) args[0] : null;
            return Objects.equals(provider, LocationManager.GPS_PROVIDER)
                    || Objects.equals(provider, LocationManager.NETWORK_PROVIDER)
                    || Objects.equals(provider, "fused")
                    || Objects.equals(provider, LocationManager.PASSIVE_PROVIDER);
        }
    }

    @ProxyMethod("isProviderEnabledForUser")
    public static class isProviderEnabledForUser extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (!BLocationManager.isFakeLocationEnable()) {
                return method.invoke(who, args);
            }
            String provider = args != null && args.length > 0 ? (String) args[0] : null;
            return Objects.equals(provider, LocationManager.GPS_PROVIDER)
                    || Objects.equals(provider, LocationManager.NETWORK_PROVIDER)
                    || Objects.equals(provider, "fused")
                    || Objects.equals(provider, LocationManager.PASSIVE_PROVIDER);
        }
    }

    @ProxyMethod("setExtraLocationControllerPackageEnabled")
    public static class setExtraLocationControllerPackageEnabled extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return 0;
        }
    }
}
