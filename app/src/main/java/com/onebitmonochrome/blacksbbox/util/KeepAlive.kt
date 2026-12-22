package com.onebitmonochrome.blacksbbox.util

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import top.niunaijun.blackbox.BlackBoxCore
import com.onebitmonochrome.blacksbbox.R

/**
 * Host keep-alive guidance for HyperOS/Android background limits.
 *
 * The container cannot exempt itself: battery-whitelist and autostart
 * are user-granted system settings, so these helpers only detect the
 * current state and deep-link to the right system page (Xiaomi/HyperOS
 * security center first, generic Android settings as fallback). The
 * optional foreground daemon (Settings > daemon) plus the boot
 * receiver cover process restart; container app data and parameters
 * are persisted on disk by the engine, so a killed guest process
 * recovers its state on next launch rather than losing it.
 */
object KeepAlive {
    private const val TAG = "KeepAlive"

    fun isBatteryWhitelisted(context: Context): Boolean {
        return try {
            val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            power.isIgnoringBatteryOptimizations(context.packageName)
        } catch (_: Throwable) {
            false
        }
    }

    /** Ask for battery-optimization exemption; falls back to the list page. */
    fun requestBatteryWhitelist(context: Context) {
        val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            .setData(Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (tryStart(context, direct)) return
        val list = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (tryStart(context, list)) return
        openAppDetails(context)
    }

    /**
     * Autostart management page. HyperOS/MIUI keeps it in the security
     * center; other OEMs differ, so try the known components and fall
     * back to this app's system settings page with guidance.
     */
    fun openAutostartSettings(context: Context): Boolean {
        val candidates = listOf(
            ComponentName(
                "com.miui.securitycenter",
                "com.miui.permcenter.autostart.AutoStartManagementActivity"
            ),
            ComponentName(
                "com.miui.securitycenter",
                "com.miui.permcenter.permissions.PermissionsEditorActivity"
            ),
            ComponentName(
                "com.huawei.systemmanager",
                "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"
            ),
            ComponentName(
                "com.coloros.safecenter",
                "com.coloros.safecenter.startupapp.StartupAppListActivity"
            ),
            ComponentName(
                "com.vivo.permissionmanager",
                "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"
            )
        )
        for (component in candidates) {
            val intent = Intent().setComponent(component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (tryStart(context, intent)) return true
        }
        openAppDetails(context)
        return false
    }

    fun openAppDetails(context: Context) {
        tryStart(
            context,
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(Uri.fromParts("package", context.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private fun tryStart(context: Context, intent: Intent): Boolean {
        return try {
            if (intent.resolveActivity(context.packageManager) == null &&
                intent.component == null
            ) {
                return false
            }
            context.startActivity(intent)
            true
        } catch (failure: Throwable) {
            Log.w(TAG, "Could not open ${intent.component ?: intent.action}", failure)
            false
        }
    }

    data class ShortcutCheck(val total: Int, val staleDisabled: Int, val detail: String)

    /**
     * Check pinned launcher shortcuts created for container apps: a
     * shortcut is stale when its package is no longer installed in the
     * profile it points at. Stale shortcuts are disabled (greyed out by
     * the launcher with an explanation) instead of failing silently;
     * re-pin from the app list after reinstalling. Shortcuts the user
     * already removed from the launcher cannot be enumerated or
     * restored by the app.
     */
    fun checkShortcuts(context: Context): ShortcutCheck {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return ShortcutCheck(0, 0, context.getString(R.string.shortcut_check_android8))
        }
        return try {
            val manager = context.getSystemService(ShortcutManager::class.java)
                ?: return ShortcutCheck(0, 0, context.getString(R.string.shortcut_service_unavailable))
            val pinned = manager.pinnedShortcuts
            val stale = mutableListOf<String>()
            val lines = mutableListOf<String>()
            for (shortcut in pinned) {
                val intent = shortcut.intent
                val pkg = intent?.getStringExtra("pkg")
                val userId = intent?.getIntExtra("userId", -1) ?: -1
                if (pkg.isNullOrBlank() || userId < 0) continue
                val installed = try {
                    BlackBoxCore.get().isInstalled(pkg, userId)
                } catch (_: Throwable) {
                    false
                }
                if (installed) {
                    lines.add(context.getString(R.string.shortcut_ok, shortcut.shortLabel, pkg, userId))
                } else {
                    stale.add(shortcut.id)
                    lines.add(context.getString(R.string.shortcut_stale, shortcut.shortLabel, pkg, userId))
                }
            }
            if (stale.isNotEmpty()) {
                manager.disableShortcuts(
                    stale,
                    context.getString(R.string.shortcut_disabled_reason)
                )
            }
            ShortcutCheck(
                pinned.size,
                stale.size,
                if (lines.isEmpty()) {
                    context.getString(R.string.shortcut_none)
                } else {
                    lines.joinToString("\n")
                }
            )
        } catch (failure: Throwable) {
            Log.w(TAG, "Shortcut check failed", failure)
            ShortcutCheck(0, 0, context.getString(R.string.shortcut_check_failed, failure.message ?: ""))
        }
    }
}
