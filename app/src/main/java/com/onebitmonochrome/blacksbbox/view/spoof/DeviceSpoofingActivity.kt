package com.onebitmonochrome.blacksbbox.view.spoof

import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.onebitmonochrome.blacksbbox.R
import com.onebitmonochrome.blacksbbox.databinding.ActivityDeviceSpoofingBinding
import com.onebitmonochrome.blacksbbox.util.inflate
import com.onebitmonochrome.blacksbbox.util.toast
import com.onebitmonochrome.blacksbbox.view.base.BaseActivity
import top.niunaijun.blackbox.fake.device.DeviceSpoofManager
import top.niunaijun.blackbox.fake.device.DeviceSpoofProfile
import top.niunaijun.blackbox.entity.location.BLocation
import top.niunaijun.blackbox.fake.device.VirtualParamsManager
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.fake.frameworks.BLocationManager

class DeviceSpoofingActivity : BaseActivity() {

    private val viewBinding: ActivityDeviceSpoofingBinding by inflate()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(viewBinding.root)
        initToolbar(viewBinding.toolbarLayout.toolbar, R.string.device_spoofing, true)
        // Every parameter on this page is stored per profile (virtual
        // user); make the target profile explicit and switchable here,
        // not only via the main-screen pager.
        viewBinding.profileHeaderText.text =
            getString(R.string.spoof_profile_header, currentUserID())
        viewBinding.switchProfileButton.setOnClickListener {
            val users = try {
                BlackBoxCore.get().users.map { it.id }.sorted()
            } catch (_: Throwable) {
                listOf(currentUserID())
            }
            if (users.size < 2) {
                toast(R.string.spoof_only_one_profile)
                return@setOnClickListener
            }
            val next = users.firstOrNull { it > currentUserID() } ?: users.first()
            start(this, next)
            finish()
        }
        bindCurrentProfile()
        bindVirtualParams()
        initActions()
        refreshStatus()
    }

    private fun bindCurrentProfile() {
        fillFields(DeviceSpoofManager.getProfile(currentUserID()))
    }

    private fun bindVirtualParams() {
        val userId = currentUserID()
        // Unified virtual location: read the engine config shared with
        // the base fake-location page; fall back to the legacy store
        // only for the initial field values.
        val unified = BLocationManager.get().getUnifiedLocation(userId)
        if (unified != null && !unified.isEmpty) {
            viewBinding.locationLatEdit.setText(unified.latitude.toString())
            viewBinding.locationLngEdit.setText(unified.longitude.toString())
        } else {
            viewBinding.locationLatEdit.setText(VirtualParamsManager.getLatitude(userId).toString())
            viewBinding.locationLngEdit.setText(VirtualParamsManager.getLongitude(userId).toString())
        }
        viewBinding.wifiIpEdit.setText(VirtualParamsManager.getWifiIp(userId))
        viewBinding.batteryLevelEdit.setText(VirtualParamsManager.getBatteryLevel(userId).toString())
        val region = VirtualParamsManager.getRegion(userId)
        viewBinding.regionTzEdit.setText(region.timezoneId)
        viewBinding.regionLocaleEdit.setText(region.localeTag)
    }

    private fun initActions() {
        viewBinding.acceptChangeButton.setOnClickListener {
            val manufacturer = viewBinding.deviceManufacturerEdit.text?.toString().orEmpty().trim()
            val model = viewBinding.deviceModelEdit.text?.toString().orEmpty().trim()
            val androidId = viewBinding.androidIdEdit.text?.toString().orEmpty().trim()

            if (manufacturer.isBlank() || model.isBlank()) {
                toast(R.string.device_spoofing_fill_required)
                return@setOnClickListener
            }
            if (!DeviceSpoofManager.isValidAndroidId(androidId)) {
                toast(R.string.device_spoofing_invalid_android_id)
                return@setOnClickListener
            }

            DeviceSpoofManager.saveUserProfile(currentUserID(), manufacturer, model, androidId)
            fillFields(DeviceSpoofManager.getProfile(currentUserID()))
            toast(R.string.device_spoofing_saved)
        }

        viewBinding.resetDefaultsButton.setOnClickListener {
            DeviceSpoofManager.resetToDefaults(currentUserID())
            bindCurrentProfile()
            toast(R.string.device_spoofing_reset)
        }

        viewBinding.samsungPresetButton.setOnClickListener {
            DeviceSpoofManager.savePreset(currentUserID(), "s24")
            bindCurrentProfile()
            toast(getString(R.string.spoof_preset_saved, "Galaxy S24"))
            refreshStatus()
        }

        viewBinding.pixel8PresetButton.setOnClickListener {
            DeviceSpoofManager.savePreset(currentUserID(), "pixel8")
            bindCurrentProfile()
            toast(getString(R.string.spoof_preset_saved, "Pixel 8"))
            refreshStatus()
        }

        viewBinding.pixel9PresetButton.setOnClickListener {
            DeviceSpoofManager.savePreset(currentUserID(), "pixel9")
            bindCurrentProfile()
            toast(getString(R.string.spoof_preset_saved, "Pixel 9"))
            refreshStatus()
        }

        fun carrier(id: String, label: String) {
            // Carrier preset + linked region (timezone/locale) in one save.
            val ok = VirtualParamsManager.saveCarrierPreset(currentUserID(), id)
            val region = VirtualParamsManager.getRegion(currentUserID())
            viewBinding.regionTzEdit.setText(region.timezoneId)
            viewBinding.regionLocaleEdit.setText(region.localeTag)
            toast(if (ok) getString(R.string.spoof_carrier_saved, label) else getString(R.string.spoof_save_failed))
            refreshStatus()
        }
        viewBinding.carrierTmobileButton.setOnClickListener { carrier("tmobile_us", "T-Mobile US") }
        viewBinding.carrierEeButton.setOnClickListener { carrier("ee_gb", "EE UK") }
        viewBinding.carrierDocomoButton.setOnClickListener { carrier("docomo_jp", "docomo JP") }
        viewBinding.carrierCslButton.setOnClickListener { carrier("csl_hk", "csl HK") }
        viewBinding.carrierOffButton.setOnClickListener { carrier("off", getString(R.string.spoof_carrier_off_label)) }

        fun city(lat: Double, lng: Double) {
            viewBinding.locationLatEdit.setText(lat.toString())
            viewBinding.locationLngEdit.setText(lng.toString())
        }
        viewBinding.locationTokyoButton.setOnClickListener { city(35.6762, 139.6503) }
        viewBinding.locationLondonButton.setOnClickListener { city(51.5074, -0.1278) }
        viewBinding.locationNewyorkButton.setOnClickListener { city(40.7128, -74.0060) }
        viewBinding.locationHongkongButton.setOnClickListener { city(22.3193, 114.1694) }

        viewBinding.locationSaveButton.setOnClickListener {
            val lat = viewBinding.locationLatEdit.text?.toString()?.toDoubleOrNull()
            val lng = viewBinding.locationLngEdit.text?.toString()?.toDoubleOrNull()
            if (lat == null || lng == null || lat !in -90.0..90.0 || lng !in -180.0..180.0) {
                toast(R.string.spoof_invalid_latlng)
                return@setOnClickListener
            }
            // Write the unified engine config (same data the base
            // fake-location page reads); mirror to the legacy store.
            BLocationManager.get().setUnifiedLocationKeepOverrides(currentUserID(), true, BLocation(lat, lng))
            VirtualParamsManager.saveLocation(currentUserID(), true, lat, lng)
            val ok = BLocationManager.get().isUnifiedLocationEnabledForUser(currentUserID())
            toast(if (ok) getString(R.string.spoof_location_enabled, lat.toString(), lng.toString()) else getString(R.string.spoof_save_failed))
            refreshStatus()
        }

        viewBinding.locationOffButton.setOnClickListener {
            val userId = currentUserID()
            val current = BLocationManager.get().getUnifiedLocation(userId)
            // Global off only stops followers; per-app OWN coordinates
            // stay saved and effective (same semantics as the Virtual
            // Location page).
            BLocationManager.get().setUnifiedLocationKeepOverrides(userId, false, current)
            VirtualParamsManager.saveLocation(
                userId, false,
                VirtualParamsManager.getLatitude(userId),
                VirtualParamsManager.getLongitude(userId)
            )
            val ok = !BLocationManager.get().isUnifiedLocationEnabledForUser(userId)
            toast(if (ok) getString(R.string.spoof_location_off) else getString(R.string.spoof_save_failed))
            refreshStatus()
        }

        viewBinding.regionSaveButton.setOnClickListener {
            val tz = viewBinding.regionTzEdit.text?.toString().orEmpty().trim()
            val locale = viewBinding.regionLocaleEdit.text?.toString().orEmpty().trim()
            val ok = VirtualParamsManager.saveRegion(currentUserID(), tz, locale)
            toast(if (ok) getString(R.string.spoof_region_saved, tz, locale)
                  else getString(R.string.spoof_save_failed))
            refreshStatus()
        }

        viewBinding.regionOffButton.setOnClickListener {
            val ok = VirtualParamsManager.saveRegion(currentUserID(), "", "")
            viewBinding.regionTzEdit.setText("")
            viewBinding.regionLocaleEdit.setText("")
            toast(if (ok) getString(R.string.spoof_region_off) else getString(R.string.spoof_save_failed))
            refreshStatus()
        }

        viewBinding.hwScreenToggleButton.setOnClickListener {
            val userId = currentUserID()
            val next = !VirtualParamsManager.isHwScreenEnabled(userId)
            val ok = VirtualParamsManager.saveHwScreen(userId, next)
            toast(if (ok) getString(R.string.spoof_screen_reporting, getString(if (next) R.string.spoof_toggle_on else R.string.spoof_toggle_off)) else getString(R.string.spoof_save_failed))
            refreshStatus()
        }

        viewBinding.hwMemoryToggleButton.setOnClickListener {
            val userId = currentUserID()
            val next = !VirtualParamsManager.isHwMemoryEnabled(userId)
            val ok = VirtualParamsManager.saveHwMemory(userId, next)
            toast(if (ok) getString(R.string.spoof_memory_reporting, getString(if (next) R.string.spoof_toggle_on else R.string.spoof_toggle_off)) else getString(R.string.spoof_save_failed))
            refreshStatus()
        }

        viewBinding.hwSensorToggleButton.setOnClickListener {
            val userId = currentUserID()
            val next = !VirtualParamsManager.isHwSensorEnabled(userId)
            val ok = VirtualParamsManager.saveHwSensor(userId, next)
            toast(if (ok) getString(R.string.spoof_sensor_reporting, getString(if (next) R.string.spoof_toggle_on else R.string.spoof_toggle_off)) else getString(R.string.spoof_save_failed))
            refreshStatus()
        }

        viewBinding.standardPathsToggleButton.setOnClickListener {
            val userId = currentUserID()
            val next = !VirtualParamsManager.isStandardPathsEnabled(userId)
            val ok = VirtualParamsManager.saveStandardPaths(userId, next)
            toast(if (ok) getString(R.string.spoof_standard_paths, getString(if (next) R.string.spoof_toggle_on else R.string.spoof_toggle_off))
                  else getString(R.string.spoof_save_failed))
            refreshStatus()
        }

        viewBinding.wifiBatterySaveButton.setOnClickListener {
            val userId = currentUserID()
            val wifiOk = VirtualParamsManager.saveWifiIp(
                userId,
                viewBinding.wifiIpEdit.text?.toString().orEmpty()
            )
            val level = viewBinding.batteryLevelEdit.text?.toString()?.toIntOrNull() ?: -1
            val batteryOk = VirtualParamsManager.saveBattery(
                userId,
                level.coerceIn(-1, 100),
                VirtualParamsManager.getBatteryTempTenths(userId)
            )
            toast(if (wifiOk && batteryOk) getString(R.string.spoof_wifi_battery_saved) else getString(R.string.spoof_save_failed))
            refreshStatus()
        }
    }

    /** Read back what is actually stored, so a save that did not land is visible. */
    private fun refreshStatus() {
        val userId = currentUserID()
        // Read back the unified engine config, not the legacy store.
        val locOn = BLocationManager.get().isUnifiedLocationEnabledForUser(userId)
        val unified = BLocationManager.get().getUnifiedLocation(userId)
        viewBinding.locationStatusText.text = if (locOn && unified != null) {
            getString(R.string.spoof_location_status_on, unified.latitude.toString(), unified.longitude.toString(), userId)
        } else {
            getString(R.string.spoof_location_status_off, userId)
        }
        val carrier = VirtualParamsManager.getCarrier(userId)
        val carrierText = if (carrier.enabled) {
            "${carrier.operatorName} ${carrier.mccMnc}/${carrier.countryIso}"
        } else {
            getString(R.string.spoof_toggle_off) + " (" + getString(R.string.spoof_real) + ")"
        }
        val region = VirtualParamsManager.getRegion(userId)
        val regionText = if (region.isSet) "${region.timezoneId} / ${region.localeTag}" else getString(R.string.spoof_toggle_off) + " (" + getString(R.string.spoof_real) + ")"
        val profile = DeviceSpoofManager.getProfile(userId)
        fun onOff(v: Boolean) = getString(if (v) R.string.spoof_toggle_on else R.string.spoof_toggle_off)
        viewBinding.paramsStatusText.text =
            getString(R.string.spoof_status_stored, carrierText, VirtualParamsManager.getWifiIp(userId),
                VirtualParamsManager.getBatteryLevel(userId).toString()) + "\n" +
                getString(R.string.spoof_status_region, regionText) + "\n" +
                getString(R.string.spoof_status_device, profile.model, profile.presetId,
                    profile.screenWidthPx.toString(), profile.screenHeightPx.toString(),
                    profile.densityDpi.toString(), (profile.ramTotalKb / 1024).toString(),
                    profile.sensorSetId) + "\n" +
                getString(R.string.spoof_status_hw,
                    onOff(VirtualParamsManager.isHwScreenEnabled(userId)),
                    onOff(VirtualParamsManager.isHwMemoryEnabled(userId)),
                    onOff(VirtualParamsManager.isHwSensorEnabled(userId)),
                    onOff(VirtualParamsManager.isStandardPathsEnabled(userId)))
    }

    private fun fillFields(profile: DeviceSpoofProfile) {
        viewBinding.deviceManufacturerEdit.setText(profile.manufacturer)
        viewBinding.deviceModelEdit.setText(profile.model)
        viewBinding.androidIdEdit.setText(profile.androidId)
    }

    companion object {
        fun start(context: Context, userId: Int) {
            val intent = Intent(context, DeviceSpoofingActivity::class.java)
            intent.putExtra("userID", userId)
            context.startActivity(intent)
        }
    }
}
