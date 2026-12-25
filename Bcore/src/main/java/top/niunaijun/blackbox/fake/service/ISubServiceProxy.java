package top.niunaijun.blackbox.fake.service;

import android.os.IBinder;
import android.os.Bundle;
import android.text.TextUtils;

import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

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
            // Unwrap InvocationTargetException/UndeclaredThrowableException
            // chains: a privileged-permission SecurityException from the real
            // isub service (e.g. getActiveSubIdList requires
            // READ_PRIVILEGED_PHONE_STATE, which a guest process can never
            // hold) must never bubble up and kill the guest (mvp35 GMS
            // checkin FATAL). Any SecurityException from isub degrades to
            // the neutral value for that method; uid/package
            // IllegalArgumentException likewise.
            Throwable cause = e;
            while (cause.getCause() != null && cause.getCause() != cause
                    && !(cause instanceof SecurityException)) {
                cause = cause.getCause();
            }
            boolean uidArg = cause instanceof IllegalArgumentException
                    && cause.getMessage() != null
                    && (cause.getMessage().contains("does not belong to")
                        || cause.getMessage().contains("callingPackage")
                        || cause.getMessage().contains("Calling uid")
                        || cause.getMessage().contains("Uid "));
            if (cause instanceof SecurityException || uidArg) {
                Object safe = safeReturnValue(method);
                diag(method.getName(), carrier().enabled, "security-degraded->" + describe(safe)
                        + " (" + cause.getMessage() + ")");
                return safe;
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
            // SubId/slot/phoneId-shaped ints degrade to INVALID (-1),
            // counts and everything else to 0.
            String n = method.getName();
            return (n.contains("SubId") || n.contains("SubscriptionId")
                    || n.contains("Slot") || n.contains("PhoneId")) ? -1 : 0;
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

    // ---- SubDiag: deduped diagnostics (once per method+state per process) ----
    private static final Set<String> DIAG_SEEN = ConcurrentHashMap.newKeySet();

    static void diag(String method, boolean carrierEnabled, String result) {
        String key = method + "|" + carrierEnabled + "|" + result;
        if (DIAG_SEEN.add(key)) {
            Slog.i("SubDiag", method + " carrierEnabled=" + carrierEnabled
                    + " user=" + VirtualParamsManager.currentUserId()
                    + " -> " + result);
        }
    }

    static String describe(Object v) {
        if (v == null) return "null";
        if (v instanceof int[]) return Arrays.toString((int[]) v);
        if (v instanceof List) return "list(size=" + ((List<?>) v).size() + ")";
        return String.valueOf(v);
    }

    // ---- Virtual subscription (carrier preset) ----
    // While a carrier preset is active, SubscriptionManager must see the
    // one virtual subscription that matches it, never the host SIMs.
    // Carrier OFF must NOT pass through either (mvp36): the real isub
    // service enforces privileged permissions a guest can never hold
    // (getActiveSubIdList -> READ_PRIVILEGED_PHONE_STATE SecurityException
    // killed GMS checkin in mvp35, where the profile had no carrier
    // preset) and passthrough would leak the host subscriptions. OFF
    // therefore reports "no SIM": empty lists/arrays, INVALID_SUBSCRIPTION_ID
    // (-1) defaults, count 0, null info. Listener/default-sub mutations are
    // always swallowed so guests can never mutate real subscription state.

    private static VirtualParamsManager.Carrier carrier() {
        return VirtualParamsManager.getCarrierForCurrentUser();
    }

    public static class SubscriptionList extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            VirtualParamsManager.Carrier c = carrier();
            Object list = c.enabled ? TelephonySynth.subscriptionList(c) : null;
            if (list == null) list = Collections.emptyList();
            diag(method.getName(), c.enabled, describe(list));
            return list;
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
            boolean en = carrier().enabled;
            diag(method.getName(), en, "list(size=0)");
            return Collections.emptyList();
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
                Object info = match ? TelephonySynth.subscriptionInfo(c) : null;
                diag(method.getName(), true, info != null ? "virtualSub" : "null");
                return info;
            }
            diag(method.getName(), false, "null");
            return null;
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
            boolean en = carrier().enabled;
            int v = en ? TelephonySynth.VIRTUAL_SUB_ID : -1;
            diag(method.getName(), en, String.valueOf(v));
            return v;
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
            boolean en = carrier().enabled;
            diag(method.getName(), en, en ? "1" : "0");
            return en ? 1 : 0;
        }
    }

    @ProxyMethod("getActiveSubscriptionInfoCountMax")
    public static class GetActiveSubscriptionInfoCountMax extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // Dual-SIM capable device; OFF still reports slot capacity
            // (a capability, not a subscription) like a SIM-less phone.
            boolean en = carrier().enabled;
            diag(method.getName(), en, "2");
            return 2;
        }
    }

    @ProxyMethod("getActiveSubIdList")
    public static class GetActiveSubIdList extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            boolean en = carrier().enabled;
            int[] v = en ? new int[]{TelephonySynth.VIRTUAL_SUB_ID} : new int[0];
            diag(method.getName(), en, describe(v));
            return v;
        }
    }

    @ProxyMethod("getSubscriptionIds")
    public static class GetSubscriptionIds extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            boolean en = carrier().enabled;
            int slot = args != null && args.length > 0 && args[0] instanceof Integer
                    ? (Integer) args[0] : -1;
            int[] v = en && slot == 0
                    ? new int[]{TelephonySynth.VIRTUAL_SUB_ID} : new int[0];
            diag(method.getName(), en, describe(v));
            return v;
        }
    }

    @ProxyMethod("isActiveSubId")
    public static class IsActiveSubId extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            boolean en = carrier().enabled;
            int subId = args != null && args.length > 0 && args[0] instanceof Integer
                    ? (Integer) args[0] : -1;
            boolean v = en && subId == TelephonySynth.VIRTUAL_SUB_ID;
            diag(method.getName(), en, String.valueOf(v));
            return v;
        }
    }

    public static class SlotOrPhoneId extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            boolean en = carrier().enabled;
            int subId = args != null && args.length > 0 && args[0] instanceof Integer
                    ? (Integer) args[0] : -1;
            int v = en && subId == TelephonySynth.VIRTUAL_SUB_ID ? 0 : -1;
            diag(method.getName(), en, String.valueOf(v));
            return v;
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
            String v = c.enabled ? c.phoneNumber() : null;
            diag(method.getName(), c.enabled, v != null ? "virtualNumber" : "null");
            return v;
        }
    }

    /** Always swallow listener registration / default-sub changes: guests
     *  must never mutate real subscription state, carrier preset or not. */
    public static class SwallowWhenVirtual extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            diag(method.getName(), carrier().enabled, "swallowed");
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

    // ---- Aliases for other ISub entry points SubscriptionManager may use
    // on some Android versions; unknown names are simply never invoked. ----
    @ProxyMethod("getActiveSubscriptionInfoListForUser")
    public static class GetActiveSubscriptionInfoListForUser extends SubscriptionList {
    }

    @ProxyMethod("getAllSubscriptionInfoListForUser")
    public static class GetAllSubscriptionInfoListForUser extends SubscriptionList {
    }

    @ProxyMethod("getSubscriptionInfoListForUser")
    public static class GetSubscriptionInfoListForUser extends SubscriptionList {
    }

    @ProxyMethod("getOpportunisticSubscriptionsForUser")
    public static class GetOpportunisticSubscriptionsForUser extends GetOpportunisticSubscriptions {
    }

    @ProxyMethod("getDefaultSubscriptionId")
    public static class GetDefaultSubscriptionId extends DefaultSubId {
    }

    @ProxyMethod("getSubId")
    public static class GetSubId extends GetSubscriptionIds {
    }

    @ProxyMethod("getSubscriptionId")
    public static class GetSubscriptionId extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            boolean en = carrier().enabled;
            int slot = args != null && args.length > 0 && args[0] instanceof Integer
                    ? (Integer) args[0] : -1;
            int v = en && slot == 0 ? TelephonySynth.VIRTUAL_SUB_ID : -1;
            diag(method.getName(), en, String.valueOf(v));
            return v;
        }
    }

    @ProxyMethod("isValidSubscriptionId")
    public static class IsValidSubscriptionId extends IsActiveSubId {
    }

    @ProxyMethod("isUsableSubIdValue")
    public static class IsUsableSubIdValue extends IsActiveSubId {
    }

    @ProxyMethod("getSlotIndexForSubId")
    public static class GetSlotIndexForSubId extends SlotOrPhoneId {
    }

    @ProxyMethod("getPhoneNumberFromFirstAvailable")
    public static class GetPhoneNumberFromFirstAvailable extends GetPhoneNumber {
    }
}
