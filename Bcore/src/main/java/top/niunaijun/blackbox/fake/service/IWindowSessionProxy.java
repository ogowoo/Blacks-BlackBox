package top.niunaijun.blackbox.fake.service;

import android.os.IInterface;
import android.content.Context;
import android.os.Process;
import android.util.Log;
import android.view.WindowManager;

import java.lang.reflect.Method;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;



public class IWindowSessionProxy extends BinderInvocationStub {
    public static final String TAG = "WindowSessionStub";

    private IInterface mSession;

    public IWindowSessionProxy(IInterface session) {
        super(session.asBinder());
        mSession = session;
    }

    @Override
    protected Object getWho() {
        return mSession;
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {

    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @Override
    public Object getProxyInvocation() {
        return super.getProxyInvocation();
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        if (method != null && "addToDisplayAsUser".equals(method.getName())) {
            rewriteRequestedUserId(method, args);
        }
        return super.invoke(proxy, method, args);
    }

    // IWindowSession.addToDisplayAsUser, AOSP frameworks/base (checked
    // against main, the Android 17 era signature, 2026-12-22):
    //   int addToDisplayAsUser(IWindow window, LayoutParams attrs,
    //       int viewVisibility, int layerStackId, int userId,
    //       int requestedVisibleTypes, out InputChannel, out InsetsState,
    //       out InsetsSourceControl.Array, out Rect, out float[])
    // Older variants (9-10 params, InsetsVisibilities/InsetsState instead
    // of int requestedVisibleTypes, no attachedFrame/sizeCompatScale) keep
    // the same leading five parameters, so userId is index 4 in every known
    // signature. Rewrite only when the reflected signature matches that
    // shape exactly; on any mismatch, leave the call untouched and log,
    // rather than guessing (the old "last Integer" fallback could rewrite
    // displayId/flags).
    private static boolean isKnownAddToDisplayAsUserSignature(Method method, Object[] args) {
        if (method == null || args == null) {
            return false;
        }
        Class<?>[] types = method.getParameterTypes();
        if (types.length != args.length || types.length < 9 || types.length > 11) {
            return false;
        }
        return "android.view.IWindow".equals(types[0].getName())
                && types[1] == WindowManager.LayoutParams.class
                && types[2] == int.class
                && types[3] == int.class
                && types[4] == int.class
                && args[1] instanceof WindowManager.LayoutParams
                && args[2] instanceof Integer
                && args[3] instanceof Integer
                && args[4] instanceof Integer;
    }

    private static void rewriteRequestedUserId(Method method, Object[] args) {
        if (!isKnownAddToDisplayAsUserSignature(method, args)) {
            Log.w(TAG, "addToDisplayAsUser: unrecognized signature, not rewriting userId"
                    + " (params=" + (method == null ? -1 : method.getParameterTypes().length)
                    + ", args=" + (args == null ? -1 : args.length) + ")");
            return;
        }

        int hostUserId = resolveHostUserId();
        // hostUserId may legitimately be 0 on the primary/owner profile.
        if (hostUserId < 0) {
            return;
        }

        if ((Integer) args[4] != hostUserId) {
            args[4] = hostUserId;
        }
    }

    private static int resolveHostUserId() {
        // Prefer deriving from a real ApplicationInfo UID (not virtualized Process.myUid()).
        try {
            Context ctx = BlackBoxCore.getContext();
            if (ctx != null && ctx.getApplicationInfo() != null && ctx.getApplicationInfo().uid > 0) {
                return ctx.getApplicationInfo().uid / 100000;
            }
        } catch (Throwable ignored) {
        }

        int hostUserId = BlackBoxCore.getHostUserId();
        if (hostUserId > 0) {
            return hostUserId;
        }

        int hostUid = BlackBoxCore.getHostUid();
        if (hostUid > 0) {
            return hostUid / 100000;
        }

        // Last resort: may be virtualized in guest processes, but better than 0.
        return Process.myUid() / 100000;
    }

    @ProxyMethod("addToDisplay")
    public static class AddToDisplay extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            for (Object arg : args) {
                if (arg == null) {
                    continue;
                }
                if (arg instanceof WindowManager.LayoutParams) {
                    WindowManager.LayoutParams lp = (WindowManager.LayoutParams) arg;
                    lp.packageName = BlackBoxCore.getHostPkg();
                    if (BlackBoxCore.get().isDisableFlagSecure()) {
                        lp.flags &= ~WindowManager.LayoutParams.FLAG_SECURE;
                    }
                }
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("addToDisplayAsUser")
    public static class AddToDisplayAsUser extends AddToDisplay {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            rewriteRequestedUserId(method, args);
            return super.hook(who, method, args);
        }
    }

    @ProxyMethod("relayout")
    public static class Relayout extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            for (Object arg : args) {
                if (arg == null) {
                    continue;
                }
                if (arg instanceof WindowManager.LayoutParams) {
                    WindowManager.LayoutParams lp = (WindowManager.LayoutParams) arg;
                    if (BlackBoxCore.get().isDisableFlagSecure()) {
                        lp.flags &= ~WindowManager.LayoutParams.FLAG_SECURE;
                    }
                }
            }
            return method.invoke(who, args);
        }
    }
}
