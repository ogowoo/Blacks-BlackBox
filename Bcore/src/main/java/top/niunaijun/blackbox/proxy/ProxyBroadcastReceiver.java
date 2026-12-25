package top.niunaijun.blackbox.proxy;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.RemoteException;
import android.util.Log;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.entity.am.PendingResultData;
import top.niunaijun.blackbox.proxy.record.ProxyBroadcastRecord;


public class ProxyBroadcastReceiver extends BroadcastReceiver {
    public static final String TAG = "ProxyBroadcastReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        intent.setExtrasClassLoader(context.getClassLoader());
        ProxyBroadcastRecord record = ProxyBroadcastRecord.create(intent);
        if (record.mIntent == null) {
            return;
        }
        // mvp50: fill-in extras merged by AMS into the shadow intent
        // (e.g. PackageInstaller EXTRA_STATUS from commit) must reach
        // the guest receiver; they are not part of the saved target.
        Bundle fillIn = intent.getExtras();
        if (fillIn != null) {
            Bundle merged = new Bundle(fillIn);
            for (String key : fillIn.keySet()) {
                if (key.startsWith("_B_|_")) merged.remove(key);
            }
            record.mIntent.putExtras(merged);
        }
        Log.i("InstallDiag", "proxy broadcast replay action=" + record.mIntent.getAction()
                + " cmp=" + (record.mIntent.getComponent() == null ? "-"
                : record.mIntent.getComponent().flattenToShortString()));
        PendingResult pendingResult = goAsync();
        try {
            BlackBoxCore.getBActivityManager().scheduleBroadcastReceiver(record.mIntent, new PendingResultData(pendingResult), record.mUserId);
        } catch (RemoteException e) {
            pendingResult.finish();
        }
    }
}