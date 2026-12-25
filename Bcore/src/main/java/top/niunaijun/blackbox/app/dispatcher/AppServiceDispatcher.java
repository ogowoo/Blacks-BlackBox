package top.niunaijun.blackbox.app.dispatcher;

import android.app.Service;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.os.Handler;
import android.os.IBinder;
import android.util.Log;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.entity.ServiceRecord;
import top.niunaijun.blackbox.entity.UnbindRecord;
import top.niunaijun.blackbox.proxy.record.ProxyServiceRecord;
import top.niunaijun.blackbox.utils.IntentSanitizer;

import static android.app.Service.START_NOT_STICKY;



public class AppServiceDispatcher {
    public static final String TAG = "AppServiceDispatcher";

    private static final AppServiceDispatcher sServiceDispatcher = new AppServiceDispatcher();

    // mvp35: one Service instance per component, like real AMS. The old
    // key was Intent.FilterComparison (action+data+categories+component),
    // so the same service started with different actions got a fresh
    // instance (and a fresh onCreate) per action. For chimera
    // IntentOperationService that means several container impls sharing
    // module/executor state: an earlier instance finishing and calling
    // stopSelf/onDestroy can shut down the shared executor, and a later
    // operation (e.g. CHECKIN_START_ACTION) is enqueued on a dead
    // executor and never runs -- onStartCommand delivered, no operation
    // log, caller waits out its timeout. Binder caching per intent
    // filter stays in ServiceRecord.mBounds, as in real AMS.
    private final Map<ComponentName, ServiceRecord> mService = new HashMap<>();

    public static AppServiceDispatcher get() {
        return sServiceDispatcher;
    }

    private final Handler mHandler = BlackBoxCore.get().getHandler();

    static boolean isDiag(ServiceInfo info) {
        return info != null && (info.packageName.contains("google")
                || info.name.contains("chimera")
                || info.name.contains("Checkin"));
    }

    private static ComponentName componentOf(ServiceInfo info, Intent intent) {
        if (info != null) {
            return new ComponentName(info.packageName, info.name);
        }
        return intent != null ? intent.getComponent() : null;
    }

    public IBinder onBind(Intent proxyIntent) {
        ProxyServiceRecord serviceRecord = ProxyServiceRecord.create(proxyIntent);
        Intent intent = serviceRecord.mServiceIntent;
        ServiceInfo serviceInfo = serviceRecord.mServiceInfo;

        if (intent == null || serviceInfo == null)
            return null;



        Service service = getOrCreateService(serviceRecord);
        if (service == null)
            return null;
        intent.setExtrasClassLoader(service.getClassLoader());
        restoreClassExtrasIfLive(intent, service);

        ServiceRecord record = findRecord(serviceInfo, intent);
        if (record == null)
            return null;
        record.setLastIntent(intent);
        record.incrementAndGetBindCount(intent);
        if (record.hasBinder(intent)) {
            if (record.isRebind()) {
                service.onRebind(intent);
                record.setRebind(false);
            }
            return record.getBinder(intent);
        }

        try {
            IBinder iBinder = service.onBind(intent);
            record.addBinder(intent, iBinder);
            return iBinder;
        } catch (Throwable e) {
            e.printStackTrace();
        }
        return null;
    }

    public int onStartCommand(Intent proxyIntent, int flags, int startId) {
        ProxyServiceRecord stubRecord = ProxyServiceRecord.create(proxyIntent);
        if (stubRecord.mServiceIntent == null || stubRecord.mServiceInfo == null) {
            Log.w("CheckinDiag", "deliver onStartCommand dropped: no service intent/info in stub");
            return START_NOT_STICKY;
        }


        boolean existed = findRecord(stubRecord.mServiceInfo, stubRecord.mServiceIntent) != null;
        Service service = getOrCreateService(stubRecord);
        if (service == null) {
            Log.w("CheckinDiag", "deliver onStartCommand dropped: createService null for "
                    + stubRecord.mServiceInfo.packageName + "/" + stubRecord.mServiceInfo.name);
            return START_NOT_STICKY;
        }
        stubRecord.mServiceIntent.setExtrasClassLoader(service.getClassLoader());
        restoreClassExtrasIfLive(stubRecord.mServiceIntent, service);
        ServiceRecord record = findRecord(stubRecord.mServiceInfo, stubRecord.mServiceIntent);
        if (record != null) {
            record.setStartId(stubRecord.mStartId);
            record.setLastIntent(stubRecord.mServiceIntent);
        }
        boolean diag = isDiag(stubRecord.mServiceInfo);
        if (diag) {
            // mvp35: instance identity + created/reused + extras state
            // (present/parcelled only -- never force-unparcel here, the
            // guest/chimera classloader owns that) so the next logcat
            // distinguishes: operation never enqueued (no stopSelf
            // afterwards), extras lost in transit (caller-side keys vs
            // extras=none here), or a second instance being created.
            Log.i("CheckinDiag", "deliver onStartCommand "
                    + stubRecord.mServiceInfo.packageName + "/" + stubRecord.mServiceInfo.name
                    + " act=" + stubRecord.mServiceIntent.getAction()
                    + " startId=" + stubRecord.mStartId
                    + " instance=" + System.identityHashCode(service)
                    + " " + (existed ? "reused" : "created")
                    + " extras=" + IntentSanitizer.describeExtrasState(stubRecord.mServiceIntent));
        }
        try {
            int i = service.onStartCommand(stubRecord.mServiceIntent, flags, stubRecord.mStartId);
            if (diag) {
                Log.i("CheckinDiag", "onStartCommand returned " + i + " for "
                        + stubRecord.mServiceInfo.packageName + "/" + stubRecord.mServiceInfo.name
                        + " act=" + stubRecord.mServiceIntent.getAction()
                        + " startId=" + stubRecord.mStartId);
            }
            BlackBoxCore.getBActivityManager().onStartCommand(proxyIntent, stubRecord.mUserId);
            return i;
        } catch (Throwable e) {
            Log.w("CheckinDiag", "onStartCommand threw for "
                    + stubRecord.mServiceInfo.packageName + "/" + stubRecord.mServiceInfo.name, e);
        }
        return START_NOT_STICKY;
    }

    // Class extras sanitized for IPC (IntentSanitizer) are restored only
    // when extras are already live objects. Parcelled extras are left
    // untouched for the guest to unmarshal with its own (possibly
    // chimera/dynamite) classloader, exactly as real AMS forwards them;
    // force-unparcelling here with the base classloader can destroy
    // extras the guest could have read.
    private void restoreClassExtrasIfLive(Intent intent, Service service) {
        try {
            if (!IntentSanitizer.isExtrasParcelled(intent)) {
                IntentSanitizer.restoreSanitizedClassExtras(intent, service.getClassLoader());
            }
        } catch (Throwable e) {
            Log.w("CheckinDiag", "restoreClassExtras failed, extras left as-is", e);
        }
    }

    public void onDestroy() {
        List<ServiceRecord> records;
        synchronized (mService) {
            records = new ArrayList<>(mService.values());
            mService.clear();
        }
        if (!records.isEmpty()) {
            // Stub ProxyService death destroys every guest service in
            // this process; make that visible instead of silent.
            Log.w("CheckinDiag", "dispatcher onDestroy: destroying "
                    + records.size() + " guest service(s)");
            for (ServiceRecord record : records) {
                try {
                    Log.w("CheckinDiag", "dispatcher onDestroy guest service "
                            + record.getComponent()
                            + " instance=" + System.identityHashCode(record.getService()));
                    record.getService().onDestroy();
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
        }

    }

    public void onConfigurationChanged(Configuration newConfig) {
        for (ServiceRecord record : snapshot()) {
            try {
                record.getService().onConfigurationChanged(newConfig);
            } catch (Throwable e) {
                e.printStackTrace();
            }
        }

    }

    public void onLowMemory() {
        for (ServiceRecord record : snapshot()) {
            try {
                record.getService().onLowMemory();
            } catch (Throwable e) {
                e.printStackTrace();
            }
        }

    }

    public void onTrimMemory(int level) {
        for (ServiceRecord record : snapshot()) {
            try {
                record.getService().onTrimMemory(level);
            } catch (Throwable e) {
                e.printStackTrace();
            }
        }

    }

    private List<ServiceRecord> snapshot() {
        synchronized (mService) {
            return new ArrayList<>(mService.values());
        }
    }

    public boolean onUnbind(Intent proxyIntent) {
        ProxyServiceRecord stubRecord = ProxyServiceRecord.create(proxyIntent);
        if (stubRecord.mServiceIntent == null || stubRecord.mServiceInfo == null) {
            return false;
        }
        Intent intent = stubRecord.mServiceIntent;

        try {
            UnbindRecord unbindRecord = BlackBoxCore.getBActivityManager().onServiceUnbind(proxyIntent, BlackBoxCore.getUserId());
            if (unbindRecord == null)
                return false;

            Service service = getOrCreateService(stubRecord);
            if (service == null)
                return false;

            stubRecord.mServiceIntent.setExtrasClassLoader(service.getClassLoader());

            ServiceRecord record = findRecord(stubRecord.mServiceInfo, intent);
            if (record == null)
                return false;

            boolean destroy = unbindRecord.getStartId() == 0;
            boolean lastConnection = record.decreaseConnectionCount(intent);
            if (destroy || lastConnection) {
                boolean b = service.onUnbind(intent);
                if (destroy && !record.hasActiveBinds()) {
                    if (isDiag(stubRecord.mServiceInfo)) {
                        Log.i("CheckinDiag", "onUnbind destroy "
                                + stubRecord.mServiceInfo.packageName + "/" + stubRecord.mServiceInfo.name
                                + " instance=" + System.identityHashCode(service));
                    }
                    service.onDestroy();
                    BlackBoxCore.getBActivityManager().onServiceDestroy(proxyIntent, BlackBoxCore.getUserId());
                    removeRecord(record);
                }
                record.setRebind(true);

            }
        } catch (Throwable e) {
            e.printStackTrace();
        }
        return false;
    }

    public IBinder peekService(Intent intent) {
        ServiceRecord record = findRecord(null, intent);
        if (record == null) {
            return null;
        }
        return record.getBinder(intent);
    }

    public void stopService(Intent intent) {
        if (intent == null)
            return;
        ServiceRecord record = findRecord(null, intent);
        if (record == null) {
            Log.i("CheckinDiag", "dispatcher stopService: no record for "
                    + intent.getComponent() + " act=" + intent.getAction());
            return;
        }
        if (record.getService() != null) {
            boolean destroy = record.getStartId() > 0;
            Log.i("CheckinDiag", "dispatcher stopService " + record.getComponent()
                    + " instance=" + System.identityHashCode(record.getService())
                    + " startId=" + record.getStartId()
                    + " activeBinds=" + record.hasActiveBinds()
                    + " destroy=" + destroy);
            try {
                if (destroy) {
                    record.setStartId(0);
                    if (!record.hasActiveBinds()) {
                        mHandler.post(() -> record.getService().onDestroy());
                        BlackBoxCore.getBActivityManager().onServiceDestroy(intent, BlackBoxCore.getUserId());
                        removeRecord(record);
                    }
                }
            } catch (Throwable e) {
                e.printStackTrace();
            }
        }
    }

    private ServiceRecord findRecord(ServiceInfo info, Intent intent) {
        ComponentName component = componentOf(info, intent);
        synchronized (mService) {
            if (component != null) {
                return mService.get(component);
            }
            // Implicit intent (peek/stop with no component): fall back to
            // matching the last delivered intent by filter, as before.
            if (intent != null) {
                Intent.FilterComparison key = new Intent.FilterComparison(intent);
                for (ServiceRecord record : mService.values()) {
                    Intent last = record.getLastIntent();
                    if (last != null && key.equals(new Intent.FilterComparison(last))) {
                        return record;
                    }
                }
            }
            return null;
        }
    }

    private void removeRecord(ServiceRecord record) {
        synchronized (mService) {
            if (record.getComponent() != null
                    && mService.get(record.getComponent()) == record) {
                mService.remove(record.getComponent());
            }
        }
    }

    private Service getOrCreateService(ProxyServiceRecord proxyServiceRecord) {
        Intent intent = proxyServiceRecord.mServiceIntent;
        ServiceInfo serviceInfo = proxyServiceRecord.mServiceInfo;
        IBinder token = proxyServiceRecord.mToken;
        ComponentName component = componentOf(serviceInfo, intent);
        if (component == null)
            return null;

        synchronized (mService) {
            ServiceRecord record = mService.get(component);
            if (record != null && record.getService() != null) {
                return record.getService();
            }
            Service service = BlackBoxCore.currentActivityThread().createService(serviceInfo, token);
            if (service == null)
                return null;
            record = new ServiceRecord();
            record.setService(service);
            record.setComponent(component);
            record.setLastIntent(intent);
            mService.put(component, record);
            if (isDiag(serviceInfo)) {
                Log.i("CheckinDiag", "created service instance " + component.flattenToString()
                        + " instance=" + System.identityHashCode(service));
            }
            return service;
        }
    }
}
