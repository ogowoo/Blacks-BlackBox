package top.niunaijun.blackbox.fake.service;

import android.hardware.Sensor;
import android.os.IBinder;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;

import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.fake.device.DeviceSpoofManager;
import top.niunaijun.blackbox.fake.device.SensorCatalog;
import top.niunaijun.blackbox.fake.device.VirtualParamsManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Binder-level hook for the "sensorservice" service
 * (android.hardware.ISensorServer), which SystemSensorManager queries in
 * its constructor. getSensorList returns the device preset's catalog
 * (handles mapped to real same-type sensors, see SensorCatalog); every
 * other call — notably createSensorEventConnection, through which data
 * callbacks flow — passes through to the real service.
 */
public class ISensorServerProxy extends BinderInvocationStub {
    public static final String TAG = "ISensorServerProxy";
    private static final String SERVICE_NAME = "sensorservice";

    public ISensorServerProxy() {
        super(BRServiceManager.get().getService(SERVICE_NAME));
    }

    @Override
    protected Object getWho() {
        // Only replace sensorservice when hardware reporting is on. The
        // replacement sits on every guest app's SensorManager path, so
        // when the feature is off it must not be in the chain at all
        // (mvp6 launch-failure mitigation).
        if (!hwReportOn()) {
            return null;
        }
        IBinder binder = BRServiceManager.get().getService(SERVICE_NAME);
        if (binder == null) {
            return null;
        }
        try {
            Class<?> stub = Class.forName("android.hardware.ISensorServer$Stub");
            Method asInterface = stub.getMethod("asInterface", IBinder.class);
            return asInterface.invoke(null, binder);
        } catch (Throwable e) {
            Slog.w(TAG, "ISensorServer asInterface failed: " + e.getMessage());
            return null;
        }
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(SERVICE_NAME);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    private static boolean hwReportOn() {
        return VirtualParamsManager.isHwSensorEnabled(VirtualParamsManager.currentUserId());
    }

    @ProxyMethod("getSensorList")
    public static class GetSensorList extends MethodHook {
        @Override
        @SuppressWarnings("unchecked")
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object real = method.invoke(who, args);
            if (!hwReportOn() || !(real instanceof List)) {
                return real;
            }
            try {
                List<Sensor> virtual = SensorCatalog.buildVirtualSensors(
                        (List<Sensor>) real, DeviceSpoofManager.getProfileForCurrentUser());
                return virtual != null ? virtual : real;
            } catch (Throwable e) {
                Slog.w(TAG, "virtual sensor list failed, using real: " + e.getMessage());
                return real;
            }
        }
    }

    @ProxyMethod("getDynamicSensorList")
    public static class GetDynamicSensorList extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (hwReportOn()) {
                // No dynamic (e.g. USB/Bluetooth) sensors on the virtual phone.
                return Collections.emptyList();
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("registerDynamicSensorCallback")
    public static class RegisterDynamicSensorCallback extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (hwReportOn()) {
                // Swallow: real dynamic sensors must not leak their names
                // through onDynamicSensorConnected.
                return method.getReturnType() == Boolean.TYPE ? Boolean.TRUE : null;
            }
            return method.invoke(who, args);
        }
    }
}
