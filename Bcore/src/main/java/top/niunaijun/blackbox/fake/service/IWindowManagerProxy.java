package top.niunaijun.blackbox.fake.service;

import android.graphics.Point;
import android.graphics.Rect;
import android.os.IInterface;

import java.lang.reflect.Method;

import black.android.os.BRServiceManager;
import black.android.view.BRIWindowManagerStub;
import black.android.view.BRWindowManagerGlobal;
import top.niunaijun.blackbox.fake.device.DeviceSpoofManager;
import top.niunaijun.blackbox.fake.device.DeviceSpoofProfile;
import top.niunaijun.blackbox.fake.device.VirtualEnvironment;
import top.niunaijun.blackbox.fake.device.VirtualParamsManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;


public class IWindowManagerProxy extends BinderInvocationStub {
    public static final String TAG = "WindowManagerStub";

    public IWindowManagerProxy() {
        super(BRServiceManager.get().getService("window"));
    }

    @Override
    protected Object getWho() {
        return BRIWindowManagerStub.get().asInterface(BRServiceManager.get().getService("window"));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService("window");
        BRWindowManagerGlobal.get()._set_sWindowManagerService(null);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    private static boolean hwReportOn() {
        try {
            return VirtualParamsManager.isHwScreenEnabled(VirtualParamsManager.currentUserId());
        } catch (Throwable e) {
            return false;
        }
    }

    private static DeviceSpoofProfile profile() {
        return DeviceSpoofManager.getProfileForCurrentUser();
    }

    /** getInitialDisplaySize / getBaseDisplaySize: Point out-param. */
    public static class DisplaySize extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object result = method.invoke(who, args);
            try {
            if (hwReportOn() && args != null) {
                for (Object arg : args) {
                    if (arg instanceof Point) {
                        Point point = (Point) arg;
                        DeviceSpoofProfile profile = profile();
                        boolean landscape = point.x > point.y;
                        point.x = landscape ? profile.screenHeightPx : profile.screenWidthPx;
                        point.y = landscape ? profile.screenWidthPx : profile.screenHeightPx;
                    }
                }
            }
            } catch (Throwable ignored) {
                // Fail open: display reporting must never break guest startup.
            }
            return result;
        }
    }

    @ProxyMethod("getInitialDisplaySize")
    public static class GetInitialDisplaySize extends DisplaySize {
    }

    @ProxyMethod("getBaseDisplaySize")
    public static class GetBaseDisplaySize extends DisplaySize {
    }

    /** getInitialDisplayDensity / getBaseDisplayDensity: int dpi return. */
    public static class DisplayDensity extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object result = method.invoke(who, args);
            try {
                return hwReportOn() ? profile().densityDpi : result;
            } catch (Throwable e) {
                return result;
            }
        }
    }

    @ProxyMethod("getInitialDisplayDensity")
    public static class GetInitialDisplayDensity extends DisplayDensity {
    }

    @ProxyMethod("getBaseDisplayDensity")
    public static class GetBaseDisplayDensity extends DisplayDensity {
    }

    /**
     * getCurrentWindowMetrics / getMaximumWindowMetrics (where the AIDL
     * exposes them): rewrite bounds + density of the returned WindowMetrics.
     * The real window itself is untouched.
     */
    public static class WindowMetricsHook extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object result = method.invoke(who, args);
            if (result == null || !hwReportOn()) {
                return result;
            }
            try {
                DeviceSpoofProfile profile = profile();
                Object bounds = VirtualEnvironment.getField(result, "mBounds");
                if (bounds instanceof Rect) {
                    Rect rect = (Rect) bounds;
                    boolean landscape = rect.width() > rect.height();
                    int w = landscape ? profile.screenHeightPx : profile.screenWidthPx;
                    int h = landscape ? profile.screenWidthPx : profile.screenHeightPx;
                    VirtualEnvironment.setField(result, "mBounds", new Rect(0, 0, w, h));
                }
                VirtualEnvironment.setField(result, "mDensity", profile.densityDpi / 160f);
            } catch (Throwable ignored) {
            }
            return result;
        }
    }

    @ProxyMethod("getCurrentWindowMetrics")
    public static class GetCurrentWindowMetrics extends WindowMetricsHook {
    }

    @ProxyMethod("getMaximumWindowMetrics")
    public static class GetMaximumWindowMetrics extends WindowMetricsHook {
    }

    @ProxyMethod("openSession")
    public static class OpenSession extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            IInterface session = (IInterface) method.invoke(who, args);
            IWindowSessionProxy IWindowSessionProxy = new IWindowSessionProxy(session);
            IWindowSessionProxy.injectHook();
            return IWindowSessionProxy.getProxyInvocation();
        }
    }
}
