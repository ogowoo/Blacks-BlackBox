package top.niunaijun.blackbox.entity;

import android.app.Service;
import android.content.ComponentName;
import android.content.Intent;
import android.os.IBinder;
import android.os.RemoteException;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;


public class ServiceRecord {
    private Service mService;
    // mvp35: identity of the single instance this record holds, plus the
    // last delivered intent for implicit peek/stop matching.
    private ComponentName mComponent;
    private volatile Intent mLastIntent;
    private Map<Intent.FilterComparison, BoundInfo> mBounds = new HashMap<>();
    private boolean rebind;
    private int mStartId;

    public class BoundInfo {
        private IBinder mIBinder;
        private AtomicInteger mBindCount = new AtomicInteger(0);

        public synchronized int incrementAndGetBindCount() {
            return mBindCount.incrementAndGet();
        }

        public int decrementAndGetBindCount() {
            return mBindCount.decrementAndGet();
        }

        public IBinder getIBinder() {
            return mIBinder;
        }

        public void setIBinder(IBinder IBinder) {
            mIBinder = IBinder;
        }
    }

    public int getStartId() {
        return mStartId;
    }

    public void setStartId(int startId) {
        mStartId = startId;
    }

    public Service getService() {
        return mService;
    }

    public void setService(Service service) {
        mService = service;
    }

    public ComponentName getComponent() {
        return mComponent;
    }

    public void setComponent(ComponentName component) {
        mComponent = component;
    }

    public Intent getLastIntent() {
        return mLastIntent;
    }

    public void setLastIntent(Intent intent) {
        mLastIntent = intent;
    }

    public synchronized boolean hasActiveBinds() {
        for (BoundInfo info : mBounds.values()) {
            if (info.mBindCount.get() > 0) {
                return true;
            }
        }
        return false;
    }

    public synchronized IBinder getBinder(Intent intent) {
        BoundInfo boundInfo = getOrCreateBoundInfo(intent);
        return boundInfo.getIBinder();
    }

    public synchronized boolean hasBinder(Intent intent) {
        BoundInfo boundInfo = getOrCreateBoundInfo(intent);
        return boundInfo.getIBinder() != null;
    }

    public synchronized void addBinder(Intent intent, final IBinder iBinder) {
        final Intent.FilterComparison filterComparison = new Intent.FilterComparison(intent);
        BoundInfo boundInfo = getOrCreateBoundInfo(intent);
        if (boundInfo == null) {
            boundInfo = new BoundInfo();
            mBounds.put(filterComparison, boundInfo);
        }
        boundInfo.setIBinder(iBinder);
        if (iBinder == null) {
            return;
        }
        try {
            iBinder.linkToDeath(new IBinder.DeathRecipient() {
                @Override
                public void binderDied() {
                    iBinder.unlinkToDeath(this, 0);
                    synchronized (ServiceRecord.this) {
                        mBounds.remove(filterComparison);
                    }
                }
            }, 0);
        } catch (RemoteException e) {
            e.printStackTrace();
        }
    }

    public synchronized int incrementAndGetBindCount(Intent intent) {
        BoundInfo boundInfo = getOrCreateBoundInfo(intent);
        return boundInfo.incrementAndGetBindCount();
    }

    public synchronized boolean decreaseConnectionCount(Intent intent) {
        Intent.FilterComparison filterComparison = new Intent.FilterComparison(intent);
        BoundInfo boundInfo = mBounds.get(filterComparison);
        if (boundInfo == null)
            return true;
        int i = boundInfo.decrementAndGetBindCount();
        if (i <= 0) {

            return true;
        }
        return false;
    }

    public synchronized BoundInfo getOrCreateBoundInfo(Intent intent) {
        Intent.FilterComparison filterComparison = new Intent.FilterComparison(intent);
        BoundInfo boundInfo = mBounds.get(filterComparison);
        if (boundInfo == null) {
            boundInfo = new BoundInfo();
            mBounds.put(filterComparison, boundInfo);
        }
        return boundInfo;
    }

    public boolean isRebind() {
        return rebind;
    }

    public void setRebind(boolean rebind) {
        this.rebind = rebind;
    }
}
