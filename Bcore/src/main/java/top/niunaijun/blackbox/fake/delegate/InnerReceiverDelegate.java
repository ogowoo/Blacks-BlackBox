package top.niunaijun.blackbox.fake.delegate;

import android.content.IIntentReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.util.Log;
import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import black.android.content.BRIIntentReceiver;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.device.VirtualParamsManager;
import top.niunaijun.blackbox.proxy.record.ProxyBroadcastRecord;


public class InnerReceiverDelegate extends IIntentReceiver.Stub {
    public static final String TAG = "InnerReceiverDelegate";

    private static final Map<IBinder, InnerReceiverDelegate> sInnerReceiverDelegate = new HashMap<>();
    // mvp53: dynamic receivers are registered with the real AMS, so a
    // protected broadcast the container synthesizes itself
    // (PACKAGE_ADDED/REMOVED after a virtual install) can never reach
    // them through the host AMS, and scheduleBroadcastReceiver only
    // resolves manifest receivers. Finsky's package monitor is an
    // in-memory (dynamic) receiver, so Play never saw the install
    // finish. Track dynamic registrations in-process so the virtual
    // installer can deliver synthesized package broadcasts directly.
    private static final Map<IBinder, List<IntentFilter>> sDynamicFilters =
            new ConcurrentHashMap<>();
    private static final Map<IBinder, InnerReceiverDelegate> sDynamicDelegates =
            new ConcurrentHashMap<>();

    public static void trackDynamic(IIntentReceiver base, IntentFilter filter) {
        if (base == null || filter == null) return;
        IIntentReceiver proxy = createProxy(base);
        IBinder binder = base.asBinder();
        sDynamicFilters.computeIfAbsent(binder,
                k -> new CopyOnWriteArrayList<>()).add(filter);
        if (proxy instanceof InnerReceiverDelegate) {
            sDynamicDelegates.put(binder, (InnerReceiverDelegate) proxy);
        }
    }

    public static void untrackDynamic(IIntentReceiver base) {
        if (base == null) return;
        IBinder binder = base.asBinder();
        sDynamicFilters.remove(binder);
        sDynamicDelegates.remove(binder);
    }

    // Deliver a synthesized broadcast to matching dynamic receivers in
    // this process. Returns how many receivers it was handed to.
    public static int deliverToDynamic(Intent intent) {
        int delivered = 0;
        for (Map.Entry<IBinder, List<IntentFilter>> e : sDynamicFilters.entrySet()) {
            InnerReceiverDelegate delegate = sDynamicDelegates.get(e.getKey());
            if (delegate == null) continue;
            for (IntentFilter filter : e.getValue()) {
                if (filter.match(null, intent, false, "InnerReceiverDelegate") >= 0) {
                    try {
                        delegate.performReceive(new Intent(intent), 0, null,
                                null, false, false, 0);
                        delivered++;
                    } catch (Throwable t) {
                        Log.w(TAG, "dynamic deliver failed action="
                                + intent.getAction() + ": " + t);
                    }
                    break;
                }
            }
        }
        return delivered;
    }
    private final WeakReference<IIntentReceiver> mIntentReceiver;

    private InnerReceiverDelegate(IIntentReceiver iIntentReceiver) {
        this.mIntentReceiver = new WeakReference<>(iIntentReceiver);
    }

    public static InnerReceiverDelegate getDelegate(IBinder iBinder) {
        return sInnerReceiverDelegate.get(iBinder);
    }

    public static IIntentReceiver createProxy(IIntentReceiver base) {
        if (base instanceof InnerReceiverDelegate) {
            return base;
        }
        final IBinder iBinder = base.asBinder();
        InnerReceiverDelegate delegate = sInnerReceiverDelegate.get(iBinder);
        if (delegate == null) {
            try {
                iBinder.linkToDeath(new DeathRecipient() {
                    @Override
                    public void binderDied() {
                        sInnerReceiverDelegate.remove(iBinder);
                        iBinder.unlinkToDeath(this, 0);
                    }
                }, 0);
            } catch (RemoteException e) {
                e.printStackTrace();
            }
            delegate = new InnerReceiverDelegate(base);
            sInnerReceiverDelegate.put(iBinder, delegate);
        }
        return delegate;
    }

    @Override
    public void performReceive(Intent intent, int resultCode, String data, Bundle extras, boolean ordered, boolean sticky, int sendingUser) throws RemoteException {
        intent.setExtrasClassLoader(BlackBoxCore.getApplication().getClassLoader());
        ProxyBroadcastRecord proxyBroadcastRecord = ProxyBroadcastRecord.create(intent);
        Intent perIntent;
        if (proxyBroadcastRecord.mIntent != null) {
            proxyBroadcastRecord.mIntent.setExtrasClassLoader(BlackBoxCore.getApplication().getClassLoader());
            perIntent = proxyBroadcastRecord.mIntent;
        } else {
            perIntent = intent;
        }
        VirtualParamsManager.applyBatterySpoof(perIntent);
        IIntentReceiver iIntentReceiver = mIntentReceiver.get();
        if (iIntentReceiver != null) {
            BRIIntentReceiver.get(iIntentReceiver).performReceive(perIntent, resultCode, data, extras, ordered, sticky, sendingUser);
        }
    }
}
