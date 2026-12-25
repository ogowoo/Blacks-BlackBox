package top.niunaijun.blackbox.fake.service;

import android.content.Context;
import android.os.IBinder;

import java.lang.reflect.Method;

import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.utils.AttributionSourceUtils;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Clipboard passthrough with calling-package sanitize (mvp33).
 *
 * ClipboardService checkPackage()s the calling package argument against
 * the Binder uid (host uid). Without a proxy, guest calls carried the
 * guest package name and were rejected: Via's TextView.canPaste ->
 * ClipboardManager.hasPrimaryClip threw "Package mark.via does not
 * belong to 10619" 38 times in one session (mvp32 log 15:41:15+),
 * non-fatal but paste never worked. Same sanitize as
 * IConnectivityManagerProxy / IWifiManagerProxy: installed guest
 * package strings -> host package, AttributionSource -> (hostUid,
 * hostPkg). The clipboard itself is still the host clipboard (that was
 * already the passthrough behavior; this only fixes the identity).
 * SecurityException degrades to the neutral value instead of
 * propagating into framework callers that do not expect it.
 */
public class IClipboardProxy extends BinderInvocationStub {
    public static final String TAG = "IClipboardProxy";

    public IClipboardProxy() {
        super(BRServiceManager.get().getService(Context.CLIPBOARD_SERVICE));
    }

    @Override
    protected Object getWho() {
        try {
            IBinder service = BRServiceManager.get().getService(Context.CLIPBOARD_SERVICE);
            if (service == null) return null;
            Class<?> stub = Class.forName("android.content.IClipboard$Stub");
            Method asInterface = stub.getMethod("asInterface", IBinder.class);
            return asInterface.invoke(null, service);
        } catch (Throwable t) {
            Slog.w(TAG, "getWho failed: " + t);
            return null;
        }
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.CLIPBOARD_SERVICE);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        if (args != null) {
            MethodParameterUtils.replaceAllAppPkg(args);
            AttributionSourceUtils.fixAttributionSourceInArgs(args);
        }
        try {
            return super.invoke(proxy, method, args);
        } catch (SecurityException e) {
            Slog.w(TAG, method.getName() + " SecurityException, neutral fallback: " + e);
            Class<?> rt = method.getReturnType();
            if (rt == boolean.class) return false;
            if (rt == int.class || rt == short.class || rt == byte.class) return 0;
            if (rt == long.class) return 0L;
            return null;
        }
    }
}
