package top.niunaijun.blackbox.fake.service;

import android.os.IInterface;

import java.lang.reflect.Method;

import black.android.hardware.display.BRDisplayManagerGlobal;
import top.niunaijun.blackbox.fake.device.DeviceSpoofManager;
import top.niunaijun.blackbox.fake.device.DeviceSpoofProfile;
import top.niunaijun.blackbox.fake.device.VirtualEnvironment;
import top.niunaijun.blackbox.fake.device.VirtualParamsManager;
import top.niunaijun.blackbox.fake.hook.ClassInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.fake.service.base.PkgMethodProxy;
import top.niunaijun.blackbox.utils.MethodParameterUtils;


public class IDisplayManagerProxy extends ClassInvocationStub {

    public IDisplayManagerProxy() {
    }

    @Override
    protected Object getWho() {
        return BRDisplayManagerGlobal.get(BRDisplayManagerGlobal.get().getInstance()).mDm();
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        Object dmg = BRDisplayManagerGlobal.get().getInstance();
        BRDisplayManagerGlobal.get(dmg)._set_mDm(getProxyInvocation());
    }

    @Override
    public boolean isBadEnv() {
        Object dmg = BRDisplayManagerGlobal.get().getInstance();
        IInterface mDm = BRDisplayManagerGlobal.get(dmg).mDm();
        return mDm != getProxyInvocation();
    }


    /**
     * Report the preset device's display size/density. Only the reported
     * DisplayInfo changes; the real window keeps its real pixel size.
     */
    @ProxyMethod("getDisplayInfo")
    public static class GetDisplayInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object info = method.invoke(who, args);
            if (info == null) {
                return info;
            }
            try {
                if (!VirtualParamsManager.isHwScreenEnabled(VirtualParamsManager.currentUserId())) {
                    return info;
                }
                DeviceSpoofProfile profile = DeviceSpoofManager.getProfileForCurrentUser();
                Object logicalW = VirtualEnvironment.getField(info, "logicalWidth");
                Object logicalH = VirtualEnvironment.getField(info, "logicalHeight");
                boolean landscape = logicalW instanceof Integer && logicalH instanceof Integer
                        && (Integer) logicalW > (Integer) logicalH;
                int w = landscape ? profile.screenHeightPx : profile.screenWidthPx;
                int h = landscape ? profile.screenWidthPx : profile.screenHeightPx;
                for (String f : new String[]{"logicalWidth", "appWidth", "realWidth"}) {
                    VirtualEnvironment.setField(info, f, w);
                }
                for (String f : new String[]{"logicalHeight", "appHeight", "realHeight"}) {
                    VirtualEnvironment.setField(info, f, h);
                }
                VirtualEnvironment.setField(info, "smallestNominalAppWidth", Math.min(w, h));
                VirtualEnvironment.setField(info, "smallestNominalAppHeight", Math.min(w, h));
                VirtualEnvironment.setField(info, "largestNominalAppWidth", Math.max(w, h));
                VirtualEnvironment.setField(info, "largestNominalAppHeight", Math.max(w, h));
                VirtualEnvironment.setField(info, "logicalDensityDpi", profile.densityDpi);
                VirtualEnvironment.setField(info, "physicalXDpi", profile.physicalPpi);
                VirtualEnvironment.setField(info, "physicalYDpi", profile.physicalPpi);
            } catch (Throwable ignored) {
            }
            return info;
        }
    }

    @ProxyMethod("createVirtualDisplay")
    public static class CreateVirtualDisplay extends MethodHook {

        @Override
        protected String getMethodName() {
            return "createVirtualDisplay";
        }

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceFirstAppPkg(args);
            return method.invoke(who, args);
        }
    }
}
