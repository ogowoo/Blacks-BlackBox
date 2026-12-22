package com.onebitmonochrome.blacksbbox.backup

import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.entity.location.BLocation
import top.niunaijun.blackbox.fake.device.DeviceSpoofManager
import top.niunaijun.blackbox.fake.device.HostParamsStore
import top.niunaijun.blackbox.fake.device.VirtualParamsManager
import top.niunaijun.blackbox.fake.frameworks.BLocationManager
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

data class ProfileSnapshotResult(
    val sourceUserId: Int,
    val targetUserId: Int,
    val appCount: Int,
    val remark: String
)

/**
 * Whole-profile snapshot ("virtual phone clone"): one .vpcsnap file
 * (a zip) holding everything that defines a profile:
 *
 *   snapshot.json        format/version, source profile, remark,
 *                        virtual parameters (device profile store +
 *                        virtual params store, keys for the source
 *                        profile only), unified virtual location and
 *                        per-app location patterns/overrides, app list
 *   apps/<package>.00z   one existing app-level archive per container
 *                        app, WITH data (see AppPackageExporter)
 *
 * Import restores into a chosen target profile (which may be a fresh
 * container install): apps are restored through the transactional
 * AppPackageRestorer, parameters are remapped to the target profile id,
 * location config is re-applied. Rollback: before touching anything,
 * existing apps that would be overwritten are exported to temporary
 * .00z backups and the target's parameters/location are recorded; on
 * any failure, newly installed apps are uninstalled, overwritten apps
 * are restored from their backups, and parameters/location are put
 * back. The snapshot is unencrypted, like .00z: it contains app data
 * and the profile Android ID, so treat the file as sensitive.
 */
object ProfileSnapshot {
    private const val TAG = "ProfileSnapshot"
    private const val FORMAT = "virtual-phone-container-profile-snapshot"
    private const val FORMAT_VERSION = 1
    private const val DEVICE_STORE = "DeviceSpoofProfiles"
    private const val PARAMS_STORE = "VirtualParams"
    private val packageNamePattern = Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)*")

    suspend fun export(
        context: Context,
        destination: Uri,
        userId: Int,
        remark: String
    ): ProfileSnapshotResult {
        require(userId >= 0) { "Invalid profile" }
        val cancellation = currentCoroutineContext()
        val workDir = File(context.cacheDir, "vpc-snapshot-export-${UUID.randomUUID()}")
        if (!workDir.mkdirs()) throw IOException("Cannot create temporary snapshot directory")
        var completed = false
        try {
            val packages = BlackBoxCore.get().getInstalledApplications(0, userId)
                .mapNotNull { it.packageName }
                .filter { packageNamePattern.matches(it) }
                .distinct()
                .sorted()

            val appEntries = JSONArray()
            val appFiles = mutableListOf<Pair<String, File>>()
            for (pkg in packages) {
                cancellation.ensureActive()
                val archive = File(workDir, "$pkg.00z")
                // Stop + export with data, exactly like the per-app flow.
                AppPackageExporter.export(context, Uri.fromFile(archive), pkg, userId, true)
                appFiles.add(pkg to archive)
                appEntries.put(
                    JSONObject()
                        .put("packageName", pkg)
                        .put("archive", "apps/$pkg.00z")
                )
            }

            val locationManager = BLocationManager.get()
            val unified = locationManager.getUnifiedLocation(userId)
            val perAppLocation = JSONArray()
            for (pkg in packages) {
                val pattern = locationManager.getPattern(userId, pkg)
                val own = if (pattern == BLocationManager.OWN_MODE) {
                    locationManager.getLocation(userId, pkg)
                } else {
                    null
                }
                perAppLocation.put(
                    JSONObject()
                        .put("packageName", pkg)
                        .put("pattern", pattern)
                        .put("latitude", own?.latitude ?: JSONObject.NULL)
                        .put("longitude", own?.longitude ?: JSONObject.NULL)
                )
            }

            val manifest = JSONObject()
                .put("format", FORMAT)
                .put("formatVersion", FORMAT_VERSION)
                .put("createdAtMillis", System.currentTimeMillis())
                .put("sourceUserId", userId)
                .put("remark", remark)
                .put("androidId", DeviceSpoofManager.getProfile(userId).androidId)
                .put("deviceParams", paramsJson(DEVICE_STORE, userId))
                .put("virtualParams", paramsJson(PARAMS_STORE, userId))
                .put(
                    "unifiedLocation", JSONObject()
                        .put("enabled", locationManager.isUnifiedLocationEnabledForUser(userId))
                        .put("latitude", unified?.latitude ?: JSONObject.NULL)
                        .put("longitude", unified?.longitude ?: JSONObject.NULL)
                )
                .put("perAppLocation", perAppLocation)
                .put("apps", appEntries)

            val snapshotFile = File(workDir, "profile.vpcsnap")
            ZipOutputStream(snapshotFile.outputStream().buffered()).use { zip ->
                zip.putNextEntry(ZipEntry("snapshot.json"))
                zip.write(manifest.toString(2).toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                for ((pkg, archive) in appFiles) {
                    cancellation.ensureActive()
                    zip.putNextEntry(ZipEntry("apps/$pkg.00z"))
                    archive.inputStream().buffered().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }

            val output = context.contentResolver.openOutputStream(destination, "w")
                ?: throw IOException("Cannot open the selected destination")
            output.buffered().use { target ->
                snapshotFile.inputStream().buffered().use { input ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        cancellation.ensureActive()
                        val count = input.read(buffer)
                        if (count == -1) break
                        target.write(buffer, 0, count)
                    }
                }
                target.flush()
            }
            completed = true
            Log.i(TAG, "Exported profile snapshot user=$userId apps=${packages.size}")
            return ProfileSnapshotResult(userId, userId, packages.size, remark)
        } finally {
            workDir.deleteRecursively()
            if (!completed) {
                try {
                    context.contentResolver.delete(destination, null, null)
                } catch (failure: Throwable) {
                    Log.w(TAG, "Could not delete failed snapshot destination", failure)
                }
            }
        }
    }

    suspend fun import(
        context: Context,
        source: Uri,
        targetUserId: Int
    ): ProfileSnapshotResult {
        require(targetUserId >= 0) { "Invalid profile" }
        val cancellation = currentCoroutineContext()
        val workDir = File(context.cacheDir, "vpc-snapshot-import-${UUID.randomUUID()}")
        if (!workDir.mkdirs()) throw IOException("Cannot create temporary snapshot directory")
        try {
            val snapshotFile = File(workDir, "profile.vpcsnap")
            val input = context.contentResolver.openInputStream(source)
                ?: throw IOException("Cannot open the selected snapshot")
            input.use { stream ->
                snapshotFile.outputStream().buffered().use { stream.copyTo(it) }
            }

            val manifest: JSONObject
            val appArchives = mutableMapOf<String, File>()
            ZipFile(snapshotFile).use { zip ->
                val manifestEntry = zip.getEntry("snapshot.json")
                    ?: throw IOException("Not a profile snapshot (snapshot.json missing)")
                manifest = JSONObject(
                    zip.getInputStream(manifestEntry).readBytes().toString(Charsets.UTF_8)
                )
                if (manifest.optString("format") != FORMAT) {
                    throw IOException("Not a profile snapshot (bad format)")
                }
                if (manifest.optInt("formatVersion", -1) != FORMAT_VERSION) {
                    throw IOException(
                        "Unsupported snapshot version ${manifest.optInt("formatVersion", -1)}"
                    )
                }
                val apps = manifest.optJSONArray("apps") ?: JSONArray()
                for (i in 0 until apps.length()) {
                    cancellation.ensureActive()
                    val entry = apps.getJSONObject(i)
                    val pkg = entry.getString("packageName")
                    if (!packageNamePattern.matches(pkg)) {
                        throw IOException("Snapshot contains an invalid package name: $pkg")
                    }
                    val archivePath = entry.getString("archive")
                    if (archivePath != "apps/$pkg.00z") {
                        throw IOException("Snapshot archive path mismatch for $pkg")
                    }
                    val zipEntry = zip.getEntry(archivePath)
                        ?: throw IOException("Snapshot is missing the archive for $pkg")
                    val archiveFile = File(workDir, "$pkg.00z")
                    zip.getInputStream(zipEntry).use { stream ->
                        archiveFile.outputStream().buffered().use { stream.copyTo(it) }
                    }
                    appArchives[pkg] = archiveFile
                }
            }
            val sourceUserId = manifest.optInt("sourceUserId", -1)
            val remark = manifest.optString("remark", "")

            // ---- Record pre-import state for rollback ----
            val core = BlackBoxCore.get()
            val previouslyInstalled = appArchives.keys.filter {
                try {
                    core.isInstalled(it, targetUserId)
                } catch (_: Throwable) {
                    false
                }
            }.toSet()
            val deviceBackup = paramsForUser(DEVICE_STORE, targetUserId)
            val virtualBackup = paramsForUser(PARAMS_STORE, targetUserId)
            val locationManager = BLocationManager.get()
            val unifiedBackupEnabled = locationManager.isUnifiedLocationEnabledForUser(targetUserId)
            val unifiedBackup = locationManager.getUnifiedLocation(targetUserId)
            val patternBackup = appArchives.keys.associateWith { pkg ->
                val pattern = locationManager.getPattern(targetUserId, pkg)
                val own = if (pattern == BLocationManager.OWN_MODE) {
                    locationManager.getLocation(targetUserId, pkg)
                } else {
                    null
                }
                pattern to own
            }

            // Export rollback backups of apps that will be overwritten.
            val rollbackArchives = mutableMapOf<String, File>()
            for (pkg in previouslyInstalled) {
                cancellation.ensureActive()
                val backup = File(workDir, "rollback-$pkg.00z")
                AppPackageExporter.export(context, Uri.fromFile(backup), pkg, targetUserId, true)
                rollbackArchives[pkg] = backup
            }

            val newlyInstalled = mutableListOf<String>()
            try {
                for ((pkg, archive) in appArchives) {
                    cancellation.ensureActive()
                    AppPackageRestorer.restore(context, Uri.fromFile(archive), targetUserId)
                    if (pkg !in previouslyInstalled) newlyInstalled.add(pkg)
                }

                // Parameters, remapped to the target profile id. Existing
                // target keys not present in the snapshot are removed so
                // the profile really becomes the snapshot's profile.
                applyParams(DEVICE_STORE, manifest.optJSONObject("deviceParams"), sourceUserId, targetUserId, deviceBackup.keys)
                applyParams(PARAMS_STORE, manifest.optJSONObject("virtualParams"), sourceUserId, targetUserId, virtualBackup.keys)
                val androidId = manifest.optString("androidId", "")
                if (androidId.isNotBlank()) {
                    HostParamsStore.update(
                        DEVICE_STORE,
                        mapOf("android_id_$targetUserId" to androidId)
                    )
                }

                // Location: unified switch/coordinate, then per-app
                // patterns (setUnifiedLocation resets patterns first).
                val unified = manifest.optJSONObject("unifiedLocation")
                val unifiedEnabled = unified?.optBoolean("enabled", false) ?: false
                val unifiedLocation = if (unified != null && !unified.isNull("latitude")) {
                    BLocation(unified.getDouble("latitude"), unified.getDouble("longitude"))
                } else {
                    null
                }
                locationManager.setUnifiedLocation(targetUserId, unifiedEnabled, unifiedLocation)
                VirtualParamsManager.saveLocation(
                    targetUserId,
                    unifiedEnabled,
                    unifiedLocation?.latitude ?: VirtualParamsManager.getLatitude(targetUserId),
                    unifiedLocation?.longitude ?: VirtualParamsManager.getLongitude(targetUserId)
                )
                val perApp = manifest.optJSONArray("perAppLocation") ?: JSONArray()
                for (i in 0 until perApp.length()) {
                    val entry = perApp.getJSONObject(i)
                    val pkg = entry.getString("packageName")
                    if (pkg !in appArchives) continue
                    when (entry.optInt("pattern", BLocationManager.CLOSE_MODE)) {
                        BLocationManager.OWN_MODE -> {
                            if (!entry.isNull("latitude")) {
                                locationManager.setOwnLocation(
                                    targetUserId, pkg,
                                    BLocation(entry.getDouble("latitude"), entry.getDouble("longitude"))
                                )
                            }
                        }
                        BLocationManager.DISABLED_MODE ->
                            locationManager.setPattern(targetUserId, pkg, BLocationManager.DISABLED_MODE)
                        // GLOBAL/CLOSE follow the unified switch as reset
                        // by setUnifiedLocation; nothing more to do.
                    }
                }
            } catch (failure: Throwable) {
                Log.w(TAG, "Snapshot import failed, rolling back", failure)
                rollback(
                    context, targetUserId, newlyInstalled, rollbackArchives,
                    deviceBackup, virtualBackup,
                    unifiedBackupEnabled, unifiedBackup, patternBackup
                )
                throw IOException(
                    "Snapshot import failed and was rolled back: ${failure.message}",
                    failure
                )
            }

            Log.i(
                TAG,
                "Imported profile snapshot sourceUser=$sourceUserId targetUser=$targetUserId " +
                    "apps=${appArchives.size}"
            )
            return ProfileSnapshotResult(sourceUserId, targetUserId, appArchives.size, remark)
        } finally {
            workDir.deleteRecursively()
        }
    }

    private suspend fun rollback(
        context: Context,
        targetUserId: Int,
        newlyInstalled: List<String>,
        rollbackArchives: Map<String, File>,
        deviceBackup: Map<String, String>,
        virtualBackup: Map<String, String>,
        unifiedBackupEnabled: Boolean,
        unifiedBackup: BLocation?,
        patternBackup: Map<String, Pair<Int, BLocation?>>
    ) {
        val core = BlackBoxCore.get()
        for (pkg in newlyInstalled) {
            try {
                core.uninstallPackageAsUser(pkg, targetUserId)
            } catch (failure: Throwable) {
                Log.w(TAG, "Rollback uninstall failed for $pkg", failure)
            }
        }
        for ((pkg, backup) in rollbackArchives) {
            try {
                AppPackageRestorer.restore(context, Uri.fromFile(backup), targetUserId)
            } catch (failure: Throwable) {
                Log.w(TAG, "Rollback restore failed for $pkg", failure)
            }
        }
        restoreParams(DEVICE_STORE, targetUserId, deviceBackup)
        restoreParams(PARAMS_STORE, targetUserId, virtualBackup)
        try {
            val locationManager = BLocationManager.get()
            locationManager.setUnifiedLocation(targetUserId, unifiedBackupEnabled, unifiedBackup)
            for ((pkg, backup) in patternBackup) {
                val (pattern, own) = backup
                if (pattern == BLocationManager.OWN_MODE && own != null) {
                    locationManager.setLocation(targetUserId, pkg, own)
                }
                locationManager.setPattern(targetUserId, pkg, pattern)
            }
        } catch (failure: Throwable) {
            Log.w(TAG, "Rollback location restore failed", failure)
        }
    }

    private fun paramsForUser(store: String, userId: Int): Map<String, String> {
        return HostParamsStore.readAll(store)
            .filterKeys { it.endsWith("_$userId") }
    }

    private fun paramsJson(store: String, userId: Int): JSONObject {
        val json = JSONObject()
        for ((key, value) in paramsForUser(store, userId)) {
            json.put(key, value)
        }
        return json
    }

    private fun applyParams(
        store: String,
        snapshotParams: JSONObject?,
        sourceUserId: Int,
        targetUserId: Int,
        existingTargetKeys: Set<String>
    ) {
        val updates = mutableMapOf<String, String?>()
        // Remove target keys the snapshot does not carry.
        for (key in existingTargetKeys) updates[key] = null
        if (snapshotParams != null) {
            val keys = snapshotParams.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (!key.endsWith("_$sourceUserId")) continue
                val remapped = key.removeSuffix("_$sourceUserId") + "_$targetUserId"
                updates[remapped] = snapshotParams.optString(key, "")
            }
        }
        if (updates.isNotEmpty()) {
            @Suppress("UNCHECKED_CAST")
            HostParamsStore.update(store, updates as Map<String, String>)
        }
    }

    private fun restoreParams(store: String, targetUserId: Int, backup: Map<String, String>) {
        try {
            val updates = mutableMapOf<String, String?>()
            for (key in paramsForUser(store, targetUserId).keys) updates[key] = null
            updates.putAll(backup)
            if (updates.isNotEmpty()) {
                @Suppress("UNCHECKED_CAST")
                HostParamsStore.update(store, updates as Map<String, String>)
            }
        } catch (failure: Throwable) {
            Log.w(TAG, "Rollback params restore failed for $store", failure)
        }
    }
}
