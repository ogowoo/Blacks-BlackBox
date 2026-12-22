package top.niunaijun.blackbox.fake.service;

import android.os.IBinder;
import android.os.Bundle;
import android.text.TextUtils;

import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;

import black.android.os.BRServiceManager;
import black.com.android.internal.telephony.BRISubStub;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.device.TelephonySynth;
import top.niunaijun.blackbox.fake.device.VirtualParamsManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.utils.Slog;

/** Binder-level hook for the "isub" service (com.android.internal.telephony.ISub). */
public class ISubServiceProxy extends BinderInvocationStub {
    public static final String TAG = "ISubSvcProxy";
    private static final String SERVICE_NAME = "isub";

    public ISubServiceProxy() {
        super(BRServiceManager.get().getService(SERVICE_NAME));
    }

    @Override
    protected Object getWho() {
        IBinder binder = BRServiceManager.get().getService(SERVICE_NAME);
        if (binder == null) {
            return null;
        }
        return BRISubStub.get().asInterface(binder);
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(SERVICE_NAME);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        try {
            rewriteCallingPackage(args);
            return super.invoke(proxy, method, args);
        } catch (Throwable e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            if (cause instanceof SecurityException || cause instanceof IllegalArgumentException) {
                String msg = cause.getMessage();
                if (msg != null && (msg.contains("does not belong to")
                        || msg.contains("callingPackage")
                        || msg.contains("Calling uid")
                        || msg.contains("Uid "))) {
                    Slog.w(TAG, "UID/package enforcement in isub call " + method.getName() + ", returning safe default: " + msg);
                    return safeReturnValue(method);
                }
            }
            throw e;
        }
    }

    private static void rewriteCallingPackage(Object[] args) {
        if (args == null || args.length == 0) {
            return;
        }

        String vPkg;
        try {
            vPkg = BActivityThread.getAppPackageName();
        } catch (Throwable ignored) {
            return;
        }

        String hostPkg = BlackBoxCore.getHostPkg();
        if (TextUtils.isEmpty(vPkg) || TextUtils.isEmpty(hostPkg) || TextUtils.equals(vPkg, hostPkg)) {
            return;
        }

        for (int i = 0; i < args.length; i++) {
            if (args[i] instanceof String && TextUtils.equals((String) args[i], vPkg)) {
                args[i] = hostPkg;
            }
        }
    }

    private static Object safeReturnValue(Method method) {
        Class<?> rt = method.getReturnType();
        if (rt == null || rt == Void.TYPE) {
            return null;
        }
        if (rt == Boolean.TYPE) {
            return false;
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
        if (rt == String.class) {
            return "";
        }
        if (List.class.isAssignableFrom(rt)) {
            return Collections.emptyList();
        }
        if (rt == Bundle.class) {
            return new Bundle();
        }
        if (rt.isArray()) {
            return Array.newInstance(rt.getComponentType(), 0);
        }
        return null;
    }

    // ---- Virtual subscription (carrier preset) ----
    // While a carrier preset is active, SubscriptionManager must see the
    // one virtual subscription that matches it, never the host SIMs.
    // Carrier OFF passes everything through to the real service.

    private static VirtualParamsManager.Carrier carrier() {
        return VirtualParamsManager.getCarrierForCurrentUser();
    }

    public static class SubscriptionList extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            VirtualParamsManager.Carrier c = carrier();
            if (c.enabled) {
                Object list = TelephonySynth.subscriptionList(c);
                if (list != null) return list;
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getActiveSubscriptionInfoList")
    public static class GetActiveSubscriptionInfoList extends SubscriptionList {
    }

    @ProxyMethod("getAllSubscriptionInfoList")
    public static class GetAllSubscriptionInfoList extends SubscriptionList {
    }

    @ProxyMethod("getSubscriptionInfoList")
    public static class GetSubscriptionInfoList extends SubscriptionList {
    }

    @ProxyMethod("getOpportunisticSubscriptions")
    public static class GetOpportunisticSubscriptions extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return carrier().enabled ? Collections.emptyList() : method.invoke(who, args);
        }
    }

    public static class SingleSubscription extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            VirtualParamsManager.Carrier c = carrier();
            if (c.enabled) {
                // Slot 0 / the virtual sub id resolve; anything else is absent.
                int key = args != null && args.length > 0 && args[0] instanceof Integer
                        ? (Integer) args[0] : -1;
                boolean match = method.getName().contains("SimSlotIndex")
                        ? key == 0 : key == TelephonySynth.VIRTUAL_SUB_ID;
                return match ? TelephonySynth.subscriptionInfo(c) : null;
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getActiveSubscriptionInfo")
    public static class GetActiveSubscriptionInfo extends SingleSubscription {
    }

    @ProxyMethod("getActiveSubscriptionInfoForSimSlotIndex")
    public static class GetActiveSubscriptionInfoForSimSlotIndex extends SingleSubscription {
    }

    public static class DefaultSubId extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return carrier().enabled
                    ? TelephonySynth.VIRTUAL_SUB_ID : method.invoke(who, args);
        }
    }

    @ProxyMethod("getDefaultSubId")
    public static class GetDefaultSubId extends DefaultSubId {
    }

    @ProxyMethod("getDefaultVoiceSubId")
    public static class GetDefaultVoiceSubId extends DefaultSubId {
    }

    @ProxyMethod("getDefaultDataSubId")
    public static class GetDefaultDataSubId extends DefaultSubId {
    }

    @ProxyMethod("getDefaultSmsSubId")
    public static class GetDefaultSmsSubId extends DefaultSubId {
    }

    @ProxyMethod("getActiveDataSubscriptionId")
    public static class GetActiveDataSubscriptionId extends DefaultSubId {
    }

    @ProxyMethod("getActiveSubscriptionInfoCount")
    public static class GetActiveSubscriptionInfoCount extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return carrier().enabled ? 1 : method.invoke(who, args);
        }
    }

    @ProxyMethod("getActiveSubscriptionInfoCountMax")
    public static class GetActiveSubscriptionInfoCountMax extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // Dual-SIM capable device, one active virtual subscription.
            return carrier().enabled ? 2 : method.invoke(who, args);
        }
    }

    @ProxyMethod("getActiveSubIdList")
    public static class GetActiveSubIdList extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return carrier().enabled
                    ? new int[]{TelephonySynth.VIRTUAL_SUB_ID} : method.invoke(who, args);
        }
    }

    @ProxyMethod("getSubscriptionIds")
    public static class GetSubscriptionIds extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (!carrier().enabled) return method.invoke(who, args);
            int slot = args != null && args.length > 0 && args[0] instanceof Integer
                    ? (Integer) args[0] : -1;
            return slot == 0 ? new int[]{TelephonySynth.VIRTUAL_SUB_ID} : new int[0];
        }
    }

    @ProxyMethod("isActiveSubId")
    public static class IsActiveSubId extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (!carrier().enabled) return method.invoke(who, args);
            int subId = args != null && args.length > 0 && args[0] instanceof Integer
                    ? (Integer) args[0] : -1;
            return subId == TelephonySynth.VIRTUAL_SUB_ID;
        }
    }

    public static class SlotOrPhoneId extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (!carrier().enabled) return method.invoke(who, args);
            int subId = args != null && args.length > 0 && args[0] instanceof Integer
                    ? (Integer) args[0] : -1;
            return subId == TelephonySynth.VIRTUAL_SUB_ID ? 0 : -1;
        }
    }

    @ProxyMethod("getSlotIndex")
    public static class GetSlotIndex extends SlotOrPhoneId {
    }

    @ProxyMethod("getPhoneId")
    public static class GetPhoneId extends SlotOrPhoneId {
    }

    @ProxyMethod("getPhoneNumber")
    public static class GetPhoneNumber extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            VirtualParamsManager.Carrier c = carrier();
            return c.enabled ? c.phoneNumber() : method.invoke(who, args);
        }
    }

    /** Swallow listener registration / default-sub changes while virtual. */
    public static class SwallowWhenVirtual extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (!carrier().enabled) return method.invoke(who, args);
            Class<?> rt = method.getReturnType();
            if (rt == Boolean.TYPE) return Boolean.TRUE;
            if (rt == Integer.TYPE) return 0;
            return null;
        }
    }

    @ProxyMethod("addOnSubscriptionsChangedListener")
    public static class AddOnSubscriptionsChangedListener extends SwallowWhenVirtual {
    }

    @ProxyMethod("removeOnSubscriptionsChangedListener")
    public static class RemoveOnSubscriptionsChangedListener extends SwallowWhenVirtual {
    }

    @ProxyMethod("setDefaultDataSubId")
    public static class SetDefaultDataSubId extends SwallowWhenVirtual {
    }

    @ProxyMethod("setDefaultVoiceSubId")
    public static class SetDefaultVoiceSubId extends SwallowWhenVirtual {
    }

    @ProxyMethod("setDefaultSmsSubId")
    public static class SetDefaultSmsSubId extends SwallowWhenVirtual {
    }
}
