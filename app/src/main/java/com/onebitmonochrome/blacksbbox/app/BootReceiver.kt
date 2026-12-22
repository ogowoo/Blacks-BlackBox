package com.onebitmonochrome.blacksbbox.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import top.niunaijun.blackbox.core.system.DaemonService

/**
 * After reboot (or an app update), restore the optional foreground
 * daemon if the user enabled it, so container services and
 * notifications come back without opening the host app first.
 * If the daemon is off, nothing is started: that is the user's choice,
 * and profiles/parameters/shortcuts still work on next manual launch
 * because all engine state is persisted on disk.
 *
 * Starting a foreground service from BOOT_COMPLETED is restricted on
 * newer Android versions for some service types; failures are logged
 * and the daemon then starts on next host launch instead.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }
        try {
            val daemonEnabled = AppManager.mBlackBoxLoader.daemonEnable()
            Log.i(TAG, "Boot/update received ($action), daemon enabled=$daemonEnabled")
            if (!daemonEnabled) return
            ContextCompat.startForegroundService(
                context,
                Intent(context, DaemonService::class.java)
            )
        } catch (failure: Throwable) {
            Log.w(TAG, "Could not restart daemon after $action", failure)
        }
    }

    companion object {
        private const val TAG = "BootReceiver"
    }
}
