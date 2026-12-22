package com.onebitmonochrome.blacksbbox.view.fake

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.View
import android.widget.Button
import android.widget.EditText
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import cbfg.rvadapter.RVAdapter
import com.ferfalk.simplesearchview.SimpleSearchView
import top.niunaijun.blackbox.entity.location.BLocation
import top.niunaijun.blackbox.fake.device.VirtualParamsManager
import top.niunaijun.blackbox.fake.frameworks.BLocationManager
import com.onebitmonochrome.blacksbbox.R
import com.onebitmonochrome.blacksbbox.bean.FakeLocationBean
import com.onebitmonochrome.blacksbbox.databinding.ActivityFakeLocationBinding
import com.onebitmonochrome.blacksbbox.util.InjectionUtil
import com.onebitmonochrome.blacksbbox.util.inflate
import com.onebitmonochrome.blacksbbox.util.toast
import com.onebitmonochrome.blacksbbox.view.base.BaseActivity

/**
 * Virtual Location page (single entry from the main menu):
 *  - profile-wide unified coordinate (same setting as Device Parameters),
 *  - saved places (favorites) applied to the global coordinate,
 *  - joystick overlay switch (default off),
 *  - per-app mode: follow global / own coordinate / off.
 * Global writes here keep per-app overrides; the Device Parameters page
 * keeps its reset-all semantics.
 */
class FakeManagerActivity : BaseActivity() {
    val TAG: String = "FakeManagerActivity"

    private val viewBinding: ActivityFakeLocationBinding by inflate()

    private lateinit var mAdapter: RVAdapter<FakeLocationBean>
    private lateinit var viewModel: FakeLocationViewModel
    private var appList: List<FakeLocationBean> = ArrayList()
    private var lastQuery: String = ""

    private data class SavedPlace(val name: String, val lat: Double, val lng: Double)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(viewBinding.root)
        initToolbar(viewBinding.toolbarLayout.toolbar, R.string.fake_location_title, true)

        mAdapter = RVAdapter<FakeLocationBean>(this, FakeLocationAdapter()).bind(viewBinding.recyclerView)
            .setItemClickListener { _, data, _ ->
                val intent = Intent(this, FollowMyLocationOverlay::class.java)
                intent.putExtra("location", data.fakeLocation)
                intent.putExtra("pkg", data.packageName)
                intent.putExtra("appName", data.name)
                locationResult.launch(intent)
            }.setItemLongClickListener { _, item, position ->
                showModeDialog(item, position)
            }
        viewBinding.recyclerView.layoutManager = LinearLayoutManager(this)

        initSearchView()
        initGlobalSection()
        initFavorites()
        initJoystick()
        initViewModel()
    }

    override fun onResume() {
        super.onResume()
        refreshGlobalStatus()
        refreshFavorites()
    }

    // ---- Global unified coordinate ----

    private fun initGlobalSection() {
        viewBinding.globalPickButton.setOnClickListener {
            val current = BLocationManager.get().getUnifiedLocation(currentUserID())
            val intent = Intent(this, FollowMyLocationOverlay::class.java)
            intent.putExtra("location", current)
            intent.putExtra("global", true)
            globalLocationResult.launch(intent)
        }
        viewBinding.globalApplyButton.setOnClickListener {
            val lat = viewBinding.globalLatInput.text.toString().trim().toDoubleOrNull()
            val lng = viewBinding.globalLngInput.text.toString().trim().toDoubleOrNull()
            if (lat == null || lng == null || lat !in -90.0..90.0 || lng !in -180.0..180.0) {
                toast(R.string.manual_coordinate_invalid)
                return@setOnClickListener
            }
            applyGlobal(lat, lng)
        }
        viewBinding.globalDisableButton.setOnClickListener {
            val userId = currentUserID()
            val current = BLocationManager.get().getUnifiedLocation(userId)
            BLocationManager.get().setUnifiedLocationKeepOverrides(userId, false, current)
            VirtualParamsManager.saveLocation(
                userId, false,
                VirtualParamsManager.getLatitude(userId),
                VirtualParamsManager.getLongitude(userId)
            )
            toast(R.string.fake_global_disabled)
            refreshGlobalStatus()
            loadAppList()
        }
        refreshGlobalStatus()
    }

    private fun applyGlobal(lat: Double, lng: Double) {
        val userId = currentUserID()
        BLocationManager.get().setUnifiedLocationKeepOverrides(userId, true, BLocation(lat, lng))
        VirtualParamsManager.saveLocation(userId, true, lat, lng)
        toast(getString(R.string.fake_global_applied, lat.toString(), lng.toString()))
        refreshGlobalStatus()
        loadAppList()
    }

    private fun refreshGlobalStatus() {
        val userId = currentUserID()
        val on = BLocationManager.get().isUnifiedLocationEnabledForUser(userId)
        val unified = BLocationManager.get().getUnifiedLocation(userId)
        viewBinding.globalStatusText.text = if (on && unified != null && !unified.isEmpty) {
            getString(R.string.fake_global_on, unified.latitude.toString(), unified.longitude.toString())
        } else {
            getString(R.string.fake_global_off)
        }
        if (unified != null && !unified.isEmpty) {
            if (viewBinding.globalLatInput.text.isNullOrBlank()) {
                viewBinding.globalLatInput.setText(unified.latitude.toString())
            }
            if (viewBinding.globalLngInput.text.isNullOrBlank()) {
                viewBinding.globalLngInput.setText(unified.longitude.toString())
            }
        }
    }

    // ---- Saved places ----

    private fun loadPlaces(): MutableList<SavedPlace> {
        val raw = VirtualParamsManager.getSavedPlacesRaw()
        if (raw.isBlank()) return mutableListOf()
        return raw.lines().mapNotNull { line ->
            val parts = line.split("|")
            if (parts.size != 3) return@mapNotNull null
            val lat = parts[1].toDoubleOrNull() ?: return@mapNotNull null
            val lng = parts[2].toDoubleOrNull() ?: return@mapNotNull null
            SavedPlace(parts[0], lat, lng)
        }.toMutableList()
    }

    private fun storePlaces(places: List<SavedPlace>) {
        val raw = places.joinToString("\n") { "${it.name}|${it.lat}|${it.lng}" }
        VirtualParamsManager.saveSavedPlacesRaw(raw)
    }

    private fun initFavorites() {
        viewBinding.favoriteSaveButton.setOnClickListener {
            val lat = viewBinding.globalLatInput.text.toString().trim().toDoubleOrNull()
            val lng = viewBinding.globalLngInput.text.toString().trim().toDoubleOrNull()
            if (lat == null || lng == null || lat !in -90.0..90.0 || lng !in -180.0..180.0) {
                toast(R.string.manual_coordinate_invalid)
                return@setOnClickListener
            }
            val input = EditText(this).apply {
                hint = getString(R.string.fake_favorite_name_hint)
                setSingleLine(true)
            }
            AlertDialog.Builder(this)
                .setTitle(R.string.fake_favorite_save)
                .setView(input)
                .setPositiveButton(R.string.done) { _, _ ->
                    val name = input.text.toString().trim()
                        .replace("|", " ").replace("\n", " ")
                        .ifBlank { "$lat, $lng" }
                    val places = loadPlaces()
                    places.removeAll { it.name == name }
                    places.add(SavedPlace(name, lat, lng))
                    storePlaces(places)
                    toast(getString(R.string.fake_favorite_saved, name))
                    refreshFavorites()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
        refreshFavorites()
    }

    private fun refreshFavorites() {
        val places = loadPlaces()
        viewBinding.favoritesEmptyText.visibility = if (places.isEmpty()) View.VISIBLE else View.GONE
        val container = viewBinding.favoritesContainer
        container.removeAllViews()
        for (place in places) {
            val button = Button(this).apply {
                text = place.name
                isAllCaps = false
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = 8 }
                setOnClickListener {
                    viewBinding.globalLatInput.setText(place.lat.toString())
                    viewBinding.globalLngInput.setText(place.lng.toString())
                    applyGlobal(place.lat, place.lng)
                    toast(getString(R.string.fake_favorite_applied, place.name, place.lat.toString(), place.lng.toString()))
                }
                setOnLongClickListener {
                    AlertDialog.Builder(this@FakeManagerActivity)
                        .setTitle(R.string.fake_favorite_delete_title)
                        .setMessage(getString(R.string.fake_favorite_delete_msg, place.name, place.lat.toString(), place.lng.toString()))
                        .setPositiveButton(R.string.done) { _, _ ->
                            val updated = loadPlaces()
                            updated.removeAll { it.name == place.name && it.lat == place.lat && it.lng == place.lng }
                            storePlaces(updated)
                            toast(R.string.fake_favorite_deleted)
                            refreshFavorites()
                        }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                    true
                }
            }
            container.addView(button)
        }
    }

    // ---- Joystick overlay ----

    private fun initJoystick() {
        val userId = currentUserID()
        viewBinding.joystickSwitch.isChecked = VirtualParamsManager.isJoystickEnabled(userId)
        viewBinding.joystickSwitch.setOnCheckedChangeListener { _, isChecked ->
            VirtualParamsManager.saveJoystick(userId, isChecked)
            toast(if (isChecked) R.string.fake_joystick_on else R.string.fake_joystick_off)
        }
    }

    // ---- Per-app list ----

    private fun showModeDialog(item: FakeLocationBean, position: Int) {
        val modes = arrayOf(
            getString(R.string.fake_mode_global),
            getString(R.string.fake_mode_own),
            getString(R.string.fake_mode_off)
        )
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.fake_mode_dialog_title, item.name))
            .setItems(modes) { _, which ->
                val userId = currentUserID()
                when (which) {
                    0 -> {
                        BLocationManager.get().setPattern(userId, item.packageName, BLocationManager.GLOBAL_MODE)
                        toast(getString(R.string.fake_mode_set_global, item.name))
                        loadAppList()
                    }
                    1 -> {
                        val intent = Intent(this, FollowMyLocationOverlay::class.java)
                        intent.putExtra("location", item.fakeLocation)
                        intent.putExtra("pkg", item.packageName)
                        intent.putExtra("appName", item.name)
                        locationResult.launch(intent)
                    }
                    2 -> {
                        BLocationManager.disableFakeLocation(userId, item.packageName)
                        toast(getString(R.string.fake_mode_set_off, item.name))
                        loadAppList()
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun initSearchView() {
        viewBinding.searchView.setOnQueryTextListener(object :
            SimpleSearchView.OnQueryTextListener {
            override fun onQueryTextChange(newText: String): Boolean {
                lastQuery = newText
                filterApp(newText)
                return true
            }

            override fun onQueryTextCleared(): Boolean {
                lastQuery = ""
                filterApp("")
                return true
            }

            override fun onQueryTextSubmit(query: String): Boolean {
                return true
            }
        })
    }

    private fun initViewModel() {
        viewModel = ViewModelProvider(this, InjectionUtil.getFakeLocationFactory()).get(
            FakeLocationViewModel::class.java
        )
        loadAppList()
        viewModel.appsLiveData.observe(this) {
            if (it != null) {
                this.appList = it
                filterApp(lastQuery)
                viewBinding.stateView.showContent()
                viewBinding.emptyAppsText.visibility = if (it.isEmpty()) View.VISIBLE else View.GONE
            }
        }
    }

    private fun loadAppList() {
        if (::viewModel.isInitialized) {
            viewModel.getInstallAppList(currentUserID())
        }
    }

    private val locationResult =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode == RESULT_OK) {
                it.data?.let { data ->
                    val latitude = data.getDoubleExtra("latitude", 0.0)
                    val longitude = data.getDoubleExtra("longitude", 0.0)
                    val pkg = data.getStringExtra("pkg")
                    if (pkg.isNullOrBlank()) {
                        toast(R.string.fake_missing_pkg)
                        loadAppList()
                        return@registerForActivityResult
                    }
                    if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0
                        || (latitude == 0.0 && longitude == 0.0)) {
                        toast(R.string.manual_coordinate_invalid)
                        loadAppList()
                        return@registerForActivityResult
                    }
                    // Atomic OWN save with engine read-back; independent
                    // of the global switch (global off must not block it).
                    val ok = BLocationManager.get().setOwnLocation(
                        currentUserID(), pkg, BLocation(latitude, longitude)
                    )
                    toast(
                        if (ok) getString(R.string.set_location, latitude.toString(), longitude.toString())
                        else getString(R.string.fake_own_save_failed)
                    )
                    loadAppList()
                }
            }
        }

    private val globalLocationResult =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode == RESULT_OK) {
                it.data?.let { data ->
                    val latitude = data.getDoubleExtra("latitude", 0.0)
                    val longitude = data.getDoubleExtra("longitude", 0.0)
                    viewBinding.globalLatInput.setText(latitude.toString())
                    viewBinding.globalLngInput.setText(longitude.toString())
                    applyGlobal(latitude, longitude)
                }
            }
        }

    private fun filterApp(newText: String) {
        val newList = this.appList.filter {
            it.name.contains(newText, true) or it.packageName.contains(newText, true)
        }
        mAdapter.setItems(newList)
        if (appList.isNotEmpty()) {
            viewBinding.emptyAppsText.visibility = if (newList.isEmpty()) View.VISIBLE else View.GONE
            if (newList.isEmpty()) {
                viewBinding.emptyAppsText.setText(R.string.empty_search_hint)
            }
        }
    }

    override fun onBackPressed() {
        if (viewBinding.searchView.isSearchOpen) {
            viewBinding.searchView.closeSearch()
        } else {
            super.onBackPressed()
        }
    }

    override fun onCreateOptionsMenu(menu: Menu?): Boolean {
        menuInflater.inflate(R.menu.menu_search, menu)
        val item = menu!!.findItem(R.id.list_search)
        viewBinding.searchView.setMenuItem(item)
        return true
    }

    companion object {
        fun start(context: Context) {
            val intent = Intent(context, FakeManagerActivity::class.java)
            context.startActivity(intent)
        }
    }
}
