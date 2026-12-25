package top.niunaijun.blackbox.core.system.am;

import android.annotation.SuppressLint;
import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.Binder;
import android.os.IBinder;
import android.os.RemoteException;
import android.util.Log;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.IEmpty;
import top.niunaijun.blackbox.core.system.BProcessManagerService;
import top.niunaijun.blackbox.core.system.ProcessRecord;
import top.niunaijun.blackbox.core.system.pm.BPackageManagerService;
import top.niunaijun.blackbox.entity.UnbindRecord;
import top.niunaijun.blackbox.entity.am.RunningServiceInfo;
import top.niunaijun.blackbox.proxy.ProxyManifest;
import top.niunaijun.blackbox.proxy.record.ProxyServiceRecord;
import top.niunaijun.blackbox.utils.IntentSanitizer;


@SuppressLint("NewApi")
public class ActiveServices {
    public static final String TAG = "ActiveServices";

    // mvp35: keyed by resolved component, not Intent.FilterComparison.
    // Real AMS has one ServiceRecord per component; keying by filter
    // (incl. action) created a new record -- and in the guest a new
    // Service instance with startId reset to 2 -- for every action.
    private final Map<ComponentName, RunningServiceRecord> mRunningServiceRecords = new HashMap<>();
    private final Map<IBinder, RunningServiceRecord> mRunningTokens = new HashMap<>();
    private final Map<IBinder, Map<Intent.FilterComparison, ConnectedServiceRecord>> mConnectedServices = new HashMap<>();

    public synchronized void clear() {
        mRunningServiceRecords.clear();
        mRunningTokens.clear();
        mConnectedServices.clear();
    }

    public ComponentName startService(Intent intent, String resolvedType, boolean requireForeground, int userId) {
        ResolveInfo resolveInfo = resolveService(intent, resolvedType, userId);
        if (resolveInfo == null)
            return null;

        ServiceInfo serviceInfo = resolveInfo.serviceInfo;
        ProcessRecord processRecord = BProcessManagerService.get().startProcessLocked(serviceInfo.packageName, serviceInfo.processName, userId, -1, Binder.getCallingPid());
        if (processRecord == null) {
            throw new RuntimeException("Unable to create " + serviceInfo.name);
        }
        final Intent stubServiceIntent;
        final int startId;
        synchronized (this) {
            RunningServiceRecord runningServiceRecord = getOrCreateRunningServiceRecord(serviceInfo, intent);
            runningServiceRecord.mServiceInfo = serviceInfo;
            runningServiceRecord.mIntent = intent;
            // mvp35: startId increments per start of the same component
            // (1,2,3...), as real AMS assigns; previously every action
            // got a fresh record and startId was always 2.
            startId = runningServiceRecord.incrementAndGetStartId();
            stubServiceIntent = createStubServiceIntent(intent, serviceInfo, processRecord, runningServiceRecord, startId);
        }
        Log.i("CheckinDiag", "engine startService " + serviceInfo.packageName + "/" + serviceInfo.name
                + " act=" + intent.getAction() + " startId=" + startId
                + " extras=" + IntentSanitizer.describeExtrasState(intent));
        final String diagComponent = serviceInfo.packageName + "/" + serviceInfo.name;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    ComponentName started = BlackBoxCore.getContext().startService(stubServiceIntent);
                    Log.i("CheckinDiag", "engine startService stub for " + diagComponent
                            + " -> " + started);
                } catch (Throwable e) {
                    // mvp34: a swallowed stub-start failure (background
                    // restrictions etc.) looks exactly like the guest
                    // service never running; log it under CheckinDiag
                    // instead of a bare printStackTrace.
                    Log.w("CheckinDiag", "engine startService stub FAILED for "
                            + diagComponent, e);
                }
            }
        }).start();
        return new ComponentName(serviceInfo.packageName, serviceInfo.name);
    }

    public int stopService(Intent intent, String resolvedType, int userId) {

        synchronized (this) {
            ResolveInfo resolveInfo = resolveService(intent, resolvedType, userId);
            ComponentName component = resolveInfo != null
                    ? new ComponentName(resolveInfo.serviceInfo.packageName, resolveInfo.serviceInfo.name)
                    : (intent != null ? intent.getComponent() : null);
            RunningServiceRecord runningServiceRecord = component != null
                    ? mRunningServiceRecords.get(component) : null;
            if (runningServiceRecord == null) {
                Log.i("CheckinDiag", "engine stopService: no record for " + component
                        + " act=" + (intent != null ? intent.getAction() : null));
                return 0;
            }
            if (runningServiceRecord.mBindCount.get() > 0) {
                Log.d(TAG, "There are also connections");
                Log.i("CheckinDiag", "engine stopService deferred (bound) " + component
                        + " bindCount=" + runningServiceRecord.mBindCount.get());
                return 0;
            }
            runningServiceRecord.mStartId.set(0);
            if (resolveInfo == null)
                return 0;
            ServiceInfo serviceInfo = resolveInfo.serviceInfo;
            ProcessRecord processRecord = BProcessManagerService.get().startProcessLocked(serviceInfo.packageName, serviceInfo.processName, userId, -1, Binder.getCallingPid());
            if (processRecord == null) {
                return 0;
            }
            // Guest dispatcher keys by component; make sure the stop
            // intent carries it even if the original start was implicit.
            final Intent stopIntent = new Intent(intent);
            stopIntent.setComponent(component);
            try {
                final ProcessRecord targetProcess = processRecord;
                new Thread(() -> {
                    try {
                        targetProcess.bActivityThread.stopService(stopIntent);
                    } catch (RemoteException error) {
                        Log.w(TAG, "Failed to stop guest service " + serviceInfo.name, error);
                    }
                }, "BlackBox-StopService").start();
            } catch (RuntimeException error) {
                Log.w(TAG, "Failed to schedule guest service stop " + serviceInfo.name, error);
                return 0;
            }
            return 1;
        }
    }

    public Intent bindService(Intent intent, final IBinder binder, String resolvedType, int userId) {
        ResolveInfo resolveInfo = resolveService(intent, resolvedType, userId);
        if (resolveInfo == null)
            return intent;
        ServiceInfo serviceInfo = resolveInfo.serviceInfo;
        ProcessRecord processRecord = BProcessManagerService.get().startProcessLocked(
                serviceInfo.packageName,
                serviceInfo.processName,
                userId,
                -1, Binder.getCallingPid());

        if (processRecord == null) {
            throw new RuntimeException("Unable to create " + serviceInfo.name);
        }

        synchronized (this) {
            RunningServiceRecord runningServiceRecord = getOrCreateRunningServiceRecord(serviceInfo, intent);
            runningServiceRecord.mServiceInfo = serviceInfo;
            runningServiceRecord.mIntent = intent;

            if (binder != null) {
                Map<Intent.FilterComparison, ConnectedServiceRecord> connections = mConnectedServices.get(binder);
                if (connections == null) {
                    try {
                        binder.linkToDeath(new IBinder.DeathRecipient() {
                            @Override
                            public void binderDied() {
                                binder.unlinkToDeath(this, 0);
                                synchronized (ActiveServices.this) {
                                    Map<Intent.FilterComparison, ConnectedServiceRecord> disconnected =
                                            mConnectedServices.remove(binder);
                                    if (disconnected != null) {
                                        for (ConnectedServiceRecord connection : disconnected.values()) {
                                            RunningServiceRecord runningService = connection.mComponent != null
                                                    ? mRunningServiceRecords.get(connection.mComponent)
                                                    : findRunningServiceRecord(connection.mIntent);
                                            if (runningService != null) {
                                                for (int i = 0; i < connection.mReferenceCount; i++) {
                                                    runningService.decrementBindCountAndGet();
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }, 0);
                    } catch (RemoteException e) {
                        Log.w(TAG, "Service connection binder is already dead", e);
                        return createStubServiceIntent(intent, serviceInfo, processRecord, runningServiceRecord, runningServiceRecord.mStartId.get());
                    }
                    connections = new HashMap<>();
                    mConnectedServices.put(binder, connections);
                }

                Intent.FilterComparison connectionKey = new Intent.FilterComparison(intent);
                ConnectedServiceRecord connectedService = connections.get(connectionKey);
                if (connectedService == null) {
                    connectedService = new ConnectedServiceRecord();
                    connectedService.mIntent = intent;
                    connectedService.mComponent = new ComponentName(serviceInfo.packageName, serviceInfo.name);
                    connections.put(connectionKey, connectedService);
                }
                connectedService.mReferenceCount++;
                runningServiceRecord.incrementBindCountAndGet();
            }
            return createStubServiceIntent(intent, serviceInfo, processRecord, runningServiceRecord, runningServiceRecord.mStartId.get());
        }
    }

    public void unbindService(IBinder binder, int userId) {
        synchronized (this) {
            Map<Intent.FilterComparison, ConnectedServiceRecord> connections = mConnectedServices.remove(binder);
            if (connections == null) {
                return;
            }
            for (ConnectedServiceRecord connection : connections.values()) {
                RunningServiceRecord runningServiceRecord = connection.mComponent != null
                        ? mRunningServiceRecords.get(connection.mComponent)
                        : findRunningServiceRecord(connection.mIntent);
                if (runningServiceRecord == null) {
                    continue;
                }
                for (int i = 0; i < connection.mReferenceCount; i++) {
                    runningServiceRecord.decrementBindCountAndGet();
                }
            }
        }
    }

    public void stopServiceToken(ComponentName className, IBinder token, int userId) {
        stopServiceToken(className, token, -1, userId);
    }

    // mvp35: honor stopSelf(startId) semantics. The hook previously
    // dropped the startId argument entirely, so an IntentService-style
    // service calling stopSelf(oldStartId) after handling each intent
    // destroyed itself even when a newer start was already queued --
    // with a single instance per component that would kill queued
    // operations (e.g. checkin) before they run. Real AMS only stops
    // when startId is -1 (stopSelf()) or matches the latest startId.
    public void stopServiceToken(ComponentName className, IBinder token, int startId, int userId) {
        RunningServiceRecord runningServiceByToken;
        synchronized (this) {
            runningServiceByToken = findRunningServiceByToken(token);
            if (runningServiceByToken == null && className != null) {
                runningServiceByToken = mRunningServiceRecords.get(className);
            }
        }
        if (runningServiceByToken == null) {
            Log.i("CheckinDiag", "engine stopServiceToken: no record for " + className
                    + " startId=" + startId);
            return;
        }
        int latest = runningServiceByToken.mStartId.get();
        if (startId != -1 && startId != latest) {
            Log.i("CheckinDiag", "engine stopServiceToken ignored stale startId=" + startId
                    + " latest=" + latest + " for " + className);
            return;
        }
        Log.i("CheckinDiag", "engine stopServiceToken honored " + className
                + " startId=" + startId + " latest=" + latest);
        stopService(runningServiceByToken.mIntent, null, userId);
    }

    public void onStartCommand(Intent proxyIntent, int userId) {
    }

    public void onServiceDestroy(Intent proxyIntent, int userId) {
        if (proxyIntent == null)
            return;
        synchronized (this) {
            ProxyServiceRecord proxyServiceRecord = ProxyServiceRecord.create(proxyIntent);
            ComponentName component = null;
            if (proxyServiceRecord.mServiceInfo != null) {
                component = new ComponentName(proxyServiceRecord.mServiceInfo.packageName,
                        proxyServiceRecord.mServiceInfo.name);
            } else if (proxyServiceRecord.mServiceIntent != null) {
                component = proxyServiceRecord.mServiceIntent.getComponent();
            } else {
                component = proxyIntent.getComponent();
            }
            RunningServiceRecord remove = component != null
                    ? mRunningServiceRecords.remove(component) : null;
            if (remove != null) {
                mRunningTokens.remove(remove);
                Log.i("CheckinDiag", "engine onServiceDestroy removed record " + component);
            }
        }
    }

    public synchronized UnbindRecord onServiceUnbind(Intent proxyIntent, int userId) throws RemoteException {
        if (proxyIntent == null)
            return null;
        ProxyServiceRecord proxyServiceRecord = ProxyServiceRecord.create(proxyIntent);
        ComponentName component = proxyServiceRecord.mServiceIntent.getComponent();

        RunningServiceRecord runningServiceRecord = proxyServiceRecord.mServiceInfo != null
                ? mRunningServiceRecords.get(new ComponentName(
                        proxyServiceRecord.mServiceInfo.packageName, proxyServiceRecord.mServiceInfo.name))
                : findRunningServiceRecord(proxyServiceRecord.mServiceIntent);
        if (runningServiceRecord == null)
            return null;
        UnbindRecord record = new UnbindRecord();
        record.setComponentName(component);
        record.setBindCount(runningServiceRecord.mBindCount.get());
        record.setStartId(runningServiceRecord.mStartId.get());
        return record;
    }

    private Intent createStubServiceIntent(Intent targetIntent, ServiceInfo serviceInfo, ProcessRecord processRecord, RunningServiceRecord runningServiceRecord, int startId) {
        Intent stub = new Intent();
        ComponentName stubComp = new ComponentName(BlackBoxCore.getHostPkg(), ProxyManifest.getProxyService(processRecord.bpid));
        stub.setComponent(stubComp);
        stub.setAction(UUID.randomUUID().toString());
        // mvp35: same extras treatment as the activity path -- Class
        // extras become markers the guest restores; parcelled extras
        // (the normal binder-arrival case, incl. ResultReceiver/
        // Messenger callbacks) are left byte-identical for the guest.
        IntentSanitizer.sanitizeClassExtrasForIpc(targetIntent);
        ProxyServiceRecord.saveStub(stub, targetIntent, serviceInfo, runningServiceRecord, processRecord.userId, startId);
        return stub;
    }

    private synchronized RunningServiceRecord getOrCreateRunningServiceRecord(ServiceInfo serviceInfo, Intent intent) {
        ComponentName component = new ComponentName(serviceInfo.packageName, serviceInfo.name);
        RunningServiceRecord runningServiceRecord = mRunningServiceRecords.get(component);
        if (runningServiceRecord == null) {
            runningServiceRecord = new RunningServiceRecord();
            runningServiceRecord.mIntent = intent;
            runningServiceRecord.mServiceInfo = serviceInfo;
            mRunningServiceRecords.put(component, runningServiceRecord);
            mRunningTokens.put(runningServiceRecord, runningServiceRecord);
        }
        return runningServiceRecord;
    }

    private synchronized RunningServiceRecord findRunningServiceRecord(Intent intent) {
        if (intent == null || intent.getComponent() == null) {
            return null;
        }
        return mRunningServiceRecords.get(intent.getComponent());
    }

    private synchronized RunningServiceRecord findRunningServiceByToken(IBinder token) {
        return mRunningTokens.get(token);
    }

    public synchronized RunningServiceInfo getRunningServiceInfo(String callerPackage, int userId) {
        RunningServiceInfo info = new RunningServiceInfo();
        ActivityManager manager = (ActivityManager)
                BlackBoxCore.getContext().getSystemService(Context.ACTIVITY_SERVICE);
        if (manager == null) {
            return info;
        }
        List<ActivityManager.RunningServiceInfo> runningServices = manager.getRunningServices(Integer.MAX_VALUE);
        if (runningServices == null) {
            return info;
        }
        Map<Integer, ActivityManager.RunningServiceInfo> serviceInfoMap = new HashMap<>();
        for (ActivityManager.RunningServiceInfo runningService : runningServices) {
            serviceInfoMap.put(runningService.pid, runningService);
        }

        for (RunningServiceRecord value : mRunningServiceRecords.values()) {
            ServiceInfo serviceInfo = value.mServiceInfo;
            ProcessRecord processRecord = BProcessManagerService.get().findProcessRecord(callerPackage, serviceInfo.processName, userId);
            if (processRecord == null)
                continue;
            ActivityManager.RunningServiceInfo runningServiceInfo = serviceInfoMap.get(processRecord.pid);
            if (runningServiceInfo != null) {
                runningServiceInfo.process = processRecord.processName;
                runningServiceInfo.service = new ComponentName(serviceInfo.packageName, serviceInfo.name);
                info.mRunningServiceInfoList.add(runningServiceInfo);
            }
        }
        return info;
    }

    public IBinder peekService(Intent intent, String resolvedType, int userId) {
        ResolveInfo resolveInfo = resolveService(intent, resolvedType, userId);
        if (resolveInfo == null)
            return null;
        ProcessRecord processRecord =
                BProcessManagerService.get().findProcessRecord(resolveInfo.serviceInfo.packageName, resolveInfo.serviceInfo.processName, userId);
        if (processRecord == null)
            return null;
        try {
            return processRecord.bActivityThread.peekService(intent);
        } catch (RemoteException e) {
            e.printStackTrace();
        }
        return null;
    }

    private ResolveInfo resolveService(Intent intent, String resolvedType, int userId) {
        ResolveInfo ri = BPackageManagerService.get().resolveService(intent, 0, resolvedType, userId);
        if (ri == null && intent != null && intent.getComponent() != null) {
            // mvp34: explicit-component starts/binds to a manifest-
            // disabled component (chimera IntentOperation services are
            // the canonical case) must still be delivered inside the
            // container. The guest naming the component explicitly is
            // the intent to use it; dropping it here is what left the
            // checkin caller waiting out its 10s timeout with no
            // operation ever running.
            ri = BPackageManagerService.get().resolveService(intent,
                    PackageManager.MATCH_DISABLED_COMPONENTS
                            | PackageManager.MATCH_DISABLED_UNTIL_USED_COMPONENTS,
                    resolvedType, userId);
            if (ri != null) {
                Log.i("CheckinDiag", "engine resolveService disabled-fallback "
                        + intent.getComponent().flattenToString()
                        + " enabled=" + ri.serviceInfo.enabled);
            }
        }
        return ri;
    }

    public static class RunningServiceRecord extends IEmpty.Stub {
        
        // 0 = not started; first start gets startId 1 (mvp35).
        private final AtomicInteger mStartId = new AtomicInteger(0);
        private final AtomicInteger mBindCount = new AtomicInteger(0);
        
        private ServiceInfo mServiceInfo;
        private Intent mIntent;

        public int incrementAndGetStartId() {
            return mStartId.incrementAndGet();
        }

        public int decrementBindCountAndGet() {
            while (true) {
                int current = mBindCount.get();
                if (current <= 0 || mBindCount.compareAndSet(current, current - 1)) {
                    return Math.max(0, current - 1);
                }
            }
        }

        public int incrementBindCountAndGet() {
            return mBindCount.incrementAndGet();
        }
    }

    public static class ConnectedServiceRecord {
        private Intent mIntent;
        private ComponentName mComponent;
        private int mReferenceCount;
    }
}
