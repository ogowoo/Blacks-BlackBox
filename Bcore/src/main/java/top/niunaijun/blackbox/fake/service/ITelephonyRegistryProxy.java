package top.niunaijun.blackbox.fake.service;

import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.telephony.CellInfo;
import android.telephony.PhoneStateListener;
import android.telephony.ServiceState;
import android.telephony.SignalStrength;
import android.telephony.TelephonyDisplayInfo;
import android.telephony.TelephonyManager;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import black.android.os.BRServiceManager;
import black.com.android.internal.telephony.BRITelephonyRegistryStub;
import top.niunaijun.blackbox.fake.device.TelephonySynth;
import top.niunaijun.blackbox.fake.device.VirtualParamsManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.Slog;

/**
 * TelephonyRegistry hook. With no carrier preset, registrations pass
 * through as before. With a preset active, the real listener is never
 * registered (its callbacks would leak the host carrier/signal/cells);
 * instead the listener is answered directly in-process with synthesized
 * values matching the preset, initially and then periodically.
 */
public class ITelephonyRegistryProxy extends BinderInvocationStub {
    public static final String TAG = "ITelephonyRegistryProxy";

    public ITelephonyRegistryProxy() {
        super(BRServiceManager.get().getService("telephony.registry"));
    }

    @Override
    protected Object getWho() {
        return BRITelephonyRegistryStub.get().asInterface(BRServiceManager.get().getService("telephony.registry"));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService("telephony.registry");
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    // ---- virtual listener synthesis ----

    private static final Map<Object, Integer> sVirtualListeners = new ConcurrentHashMap<>();
    private static Handler sHandler;

    private static synchronized Handler handler() {
        if (sHandler == null) {
            HandlerThread thread = new HandlerThread("vpc-telephony-registry");
            thread.start();
            sHandler = new Handler(thread.getLooper());
        }
        return sHandler;
    }

    /**
     * Returns true when the registration was handled virtually (carrier
     * preset active), false to fall through to the real registry.
     */
    private static boolean handleListen(Object[] args) {
        VirtualParamsManager.Carrier carrier = VirtualParamsManager.getCarrierForCurrentUser();
        if (!carrier.enabled || args == null) {
            return false;
        }
        Object listener = null;
        int listenerIndex = -1;
        for (int i = 0; i < args.length; i++) {
            if (args[i] != null && isPhoneStateListener(args[i])) {
                listener = args[i];
                listenerIndex = i;
                break;
            }
        }
        // The event mask/list follows the listener in every listen*
        // signature; ints before it are subId. (Taking any int would
        // misread subId=1 as LISTEN_SERVICE_STATE on unregister.)
        int events = 0;
        for (int i = listenerIndex + 1; i < args.length; i++) {
            if (args[i] instanceof Integer) {
                events = (Integer) args[i];
                break;
            } else if (args[i] instanceof int[]) {
                for (int e : (int[]) args[i]) {
                    events |= e;
                }
                break;
            }
        }
        if (listener == null) {
            // Cannot identify the listener: swallow rather than leak.
            Slog.w(TAG, "carrier preset active but listener not identified; swallowing listen");
            return true;
        }
        if (events == PhoneStateListener.LISTEN_NONE) {
            sVirtualListeners.remove(listener);
            return true;
        }
        sVirtualListeners.put(listener, events);
        final Object target = listener;
        final int mask = events;
        handler().post(() -> dispatchVirtualCallbacks(target, mask));
        schedulePeriodic();
        return true;
    }

    private static boolean isPhoneStateListener(Object arg) {
        Class<?> clazz = arg.getClass();
        while (clazz != null) {
            for (Class<?> iface : clazz.getInterfaces()) {
                if (iface.getName().endsWith("IPhoneStateListener")) {
                    return true;
                }
            }
            clazz = clazz.getSuperclass();
        }
        try {
            arg.getClass().getMethod("onSignalStrengthsChanged", SignalStrength.class);
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    private static boolean sPeriodicScheduled;

    private static synchronized void schedulePeriodic() {
        if (sPeriodicScheduled) return;
        sPeriodicScheduled = true;
        handler().postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!sVirtualListeners.isEmpty()
                        && VirtualParamsManager.getCarrierForCurrentUser().enabled) {
                    for (Map.Entry<Object, Integer> e : sVirtualListeners.entrySet()) {
                        dispatchVirtualCallbacks(e.getKey(), e.getValue());
                    }
                    handler().postDelayed(this, 25000);
                } else {
                    synchronized (ITelephonyRegistryProxy.class) {
                        sPeriodicScheduled = false;
                    }
                }
            }
        }, 25000);
    }

    private static void dispatchVirtualCallbacks(Object listener, int events) {
        VirtualParamsManager.Carrier carrier = VirtualParamsManager.getCarrierForCurrentUser();
        if (!carrier.enabled) return;
        try {
            if ((events & PhoneStateListener.LISTEN_SERVICE_STATE) != 0) {
                invoke(listener, "onServiceStateChanged",
                        new Class<?>[]{ServiceState.class},
                        TelephonySynth.serviceState(carrier));
            }
            if ((events & PhoneStateListener.LISTEN_SIGNAL_STRENGTHS) != 0) {
                SignalStrength ss = TelephonySynth.signalStrength();
                if (ss != null) {
                    invoke(listener, "onSignalStrengthsChanged",
                            new Class<?>[]{SignalStrength.class}, ss);
                }
            }
            if ((events & PhoneStateListener.LISTEN_CELL_INFO) != 0) {
                List<CellInfo> cells = TelephonySynth.cellInfoList(carrier);
                if (cells != null) {
                    invoke(listener, "onCellInfoChanged",
                            new Class<?>[]{List.class}, cells);
                }
            }
            if ((events & PhoneStateListener.LISTEN_CELL_LOCATION) != 0) {
                Bundle bundle = new Bundle();
                bundle.putInt("lac", 0x2a4b);
                bundle.putInt("cid", 0x1c3d);
                invoke(listener, "onCellLocationChanged",
                        new Class<?>[]{Bundle.class}, bundle);
            }
            if ((events & PhoneStateListener.LISTEN_DATA_CONNECTION_STATE) != 0) {
                invoke(listener, "onDataConnectionStateChanged",
                        new Class<?>[]{int.class, int.class},
                        TelephonyManager.DATA_CONNECTED, carrier.networkType);
            }
            if ((events & PhoneStateListener.LISTEN_CALL_STATE) != 0) {
                invoke(listener, "onCallStateChanged",
                        new Class<?>[]{int.class, String.class},
                        TelephonyManager.CALL_STATE_IDLE, "");
            }
            if ((events & PhoneStateListener.LISTEN_DATA_ACTIVITY) != 0) {
                invoke(listener, "onDataActivity",
                        new Class<?>[]{int.class}, TelephonyManager.DATA_ACTIVITY_NONE);
            }
            if ((events & PhoneStateListener.LISTEN_DISPLAY_INFO_CHANGED) != 0) {
                TelephonyDisplayInfo info = TelephonySynth.displayInfo(carrier);
                if (info != null) {
                    invoke(listener, "onDisplayInfoChanged",
                            new Class<?>[]{TelephonyDisplayInfo.class}, info);
                }
            }
            if ((events & PhoneStateListener.LISTEN_ACTIVE_DATA_SUBSCRIPTION_ID_CHANGE) != 0) {
                invoke(listener, "onActiveDataSubscriptionIdChanged",
                        new Class<?>[]{int.class}, TelephonySynth.VIRTUAL_SUB_ID);
            }
        } catch (Throwable e) {
            Slog.w(TAG, "virtual callback dispatch failed: " + e.getMessage());
        }
    }

    private static void invoke(Object listener, String name, Class<?>[] types, Object... args) {
        try {
            Method m = listener.getClass().getMethod(name, types);
            m.invoke(listener, args);
        } catch (Throwable ignored) {
        }
    }

    // ---- registry entry points ----

    @ProxyMethod("listenForSubscriber")
    public static class ListenForSubscriber extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (handleListen(args)) {
                return null;
            }
            MethodParameterUtils.replaceFirstAppPkg(args);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("listen")
    public static class Listen extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (handleListen(args)) {
                return null;
            }
            MethodParameterUtils.replaceFirstAppPkg(args);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("listenWithEventList")
    public static class ListenWithEventList extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (handleListen(args)) {
                return null;
            }
            MethodParameterUtils.replaceAllAppPkg(args);
            try {
                return method.invoke(who, args);
            } catch (Throwable t) {
                Throwable cause = t.getCause() != null ? t.getCause() : t;
                if (cause instanceof SecurityException || cause instanceof IllegalArgumentException) {
                    String msg = cause.getMessage();
                    if (msg == null
                            || msg.contains("listen")
                            || msg.contains("does not belong to")
                            || msg.contains("callingPackage")
                            || msg.contains("Calling uid")
                            || msg.contains("Uid ")) {
                        return null;
                    }
                }
                throw cause;
            }
        }
    }

    @ProxyMethod("listenWithEventListForSubscriber")
    public static class ListenWithEventListForSubscriber extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (handleListen(args)) {
                return null;
            }
            MethodParameterUtils.replaceAllAppPkg(args);
            try {
                return method.invoke(who, args);
            } catch (Throwable t) {
                Throwable cause = t.getCause() != null ? t.getCause() : t;
                if (cause instanceof SecurityException || cause instanceof IllegalArgumentException) {
                    String msg = cause.getMessage();
                    if (msg == null
                            || msg.contains("listen")
                            || msg.contains("does not belong to")
                            || msg.contains("callingPackage")
                            || msg.contains("Calling uid")
                            || msg.contains("Uid ")) {
                        return null;
                    }
                }
                throw cause;
            }
        }
    }
}
