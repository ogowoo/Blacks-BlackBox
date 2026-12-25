package com.onebitmonochrome.blacksbbox.view.gms

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Switch
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.core.GmsCore
import java.io.File
import java.util.zip.ZipFile
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import cbfg.rvadapter.RVAdapter
import com.afollestad.materialdialogs.MaterialDialog
import com.onebitmonochrome.blacksbbox.R
import com.onebitmonochrome.blacksbbox.bean.GmsBean
import com.onebitmonochrome.blacksbbox.databinding.ActivityGmsBinding
import com.onebitmonochrome.blacksbbox.util.InjectionUtil
import com.onebitmonochrome.blacksbbox.util.inflate
import com.onebitmonochrome.blacksbbox.util.toast
import com.onebitmonochrome.blacksbbox.view.base.LoadingActivity


class GmsManagerActivity : LoadingActivity() {

    private lateinit var viewModel: GmsViewModel

    private lateinit var mAdapter: RVAdapter<GmsBean>

    private val viewBinding: ActivityGmsBinding by inflate()

    private var importTargetUserId: Int = 0

    private val importComponentsLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNullOrEmpty()) return@registerForActivityResult
            installUserSuppliedComponents(importTargetUserId, uris)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(viewBinding.root)
        initToolbar(viewBinding.toolbarLayout.toolbar, R.string.gms_manager, true)
        initViewModel()

        initRecyclerView()
        initGmsHeader()
    }

    private fun initViewModel() {
        viewModel = ViewModelProvider(this, InjectionUtil.getGmsFactory())[GmsViewModel::class.java]
        showLoading()

        viewModel.mInstalledLiveData.observe(this) {
            hideLoading()
            mAdapter.setItems(it)
        }

        viewModel.mUpdateInstalledLiveData.observe(this) { result ->
            if (result == null) {
                return@observe
            }

            val items = mAdapter.getItems()
            for (index in items.indices) {
                val bean = items[index]
                if (bean.userID == result.userID) {
                    if (result.success) {
                        bean.isInstalledGms = result.isInstalledGms
                        bean.hasGmsTraces = result.hasGmsTraces
                    }
                    mAdapter.replaceAt( index,bean)
                    break
                }
            }

            hideLoading()

            if (result.success) {
                toast(result.msg)
            } else {
                MaterialDialog(this).show {
                    title(R.string.gms_manager)
                    message(text = result.msg)
                    positiveButton(R.string.done)
                }
            }
        }

        viewModel.getInstalledUser()
    }

    private fun initRecyclerView() {
        mAdapter = RVAdapter<GmsBean>(this, GmsAdapter { bean ->
            wipeGms(bean.userID)
        }).bind(viewBinding.recyclerView)
            .setItemClickListener { view, item, _ ->
                val checkbox = view.findViewById<Switch>(R.id.checkbox)
                if (item.isInstalledGms) {
                    uninstallGms(item.userID, checkbox)
                } else {
                    installGms(item.userID, checkbox)
                }
            }
        viewBinding.recyclerView.layoutManager = LinearLayoutManager(this)

    }

    private fun installGms(userID: Int, checkbox: Switch){
        MaterialDialog(this).show {
            title(R.string.enable_gms)
            message(text = getString(R.string.enable_gms_hint) + "\n\n" + getString(R.string.enable_gms_warning))
            positiveButton(R.string.done){
                showLoading()
                viewModel.installGms(userID)
            }
            negativeButton(R.string.cancel){
                checkbox.isChecked = !checkbox.isChecked
            }
        }
    }

    private fun uninstallGms(userID: Int, checkbox: Switch){
        MaterialDialog(this).show {
            title(R.string.disable_gms)
            message(R.string.disable_gms_hint)
            positiveButton(R.string.done){
                showLoading()
                viewModel.uninstallGms(userID)
            }
            negativeButton(R.string.cancel){
                checkbox.isChecked = !checkbox.isChecked
            }
        }
    }

    private fun wipeGms(userID: Int) {
        MaterialDialog(this).show {
            title(R.string.wipe_gms)
            message(R.string.wipe_gms_hint)
            positiveButton(R.string.done) {
                showLoading()
                viewModel.wipeGms(userID)
            }
            negativeButton(R.string.cancel)
        }
    }


    /**
     * Three GMS tiers (DESIGN.md section 5):
     * 1. Clone from host - the per-profile switch below; only possible
     *    when the host phone itself has Google Play services. The cloned
     *    components keep their real Google signature.
     * 2. User-supplied components - import component APKs the user
     *    obtained themselves (e.g. extracted from their own device, or
     *    microG). The container bundles and downloads nothing. There is
     *    no signature spoofing: microG features that require signature
     *    spoofing will not work, and Play Integrity / Wallet / banking
     *    grade checks cannot pass in a container regardless of tier.
     * 3. No GMS - many apps still run with reduced push/maps/login.
     */
    private fun initGmsHeader() {
        val hostHasGms = try {
            BlackBoxCore.get().isSupportGms
        } catch (_: Throwable) {
            false
        }
        viewBinding.gmsStatusText.text = getString(if (hostHasGms) R.string.gms_status_host else R.string.gms_status_no_host)
        viewBinding.gmsImportButton.setOnClickListener {
            val users = try {
                BlackBoxCore.get().users.map { it.id }.sorted()
            } catch (_: Throwable) {
                listOf(0)
            }
            if (users.size == 1) {
                importTargetUserId = users.first()
                importComponentsLauncher.launch(arrayOf("*/*"))
            } else {
                androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle(R.string.gms_import_which_profile)
                    .setItems(users.map { getString(R.string.profile_user_label, it) }.toTypedArray()) { _, which ->
                        importTargetUserId = users[which]
                        importComponentsLauncher.launch(arrayOf("*/*"))
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }
        viewBinding.gmsComponentsButton.setOnClickListener {
            showComponentStatus()
        }
    }

    private fun showComponentStatus() {
        lifecycleScope.launch {
            val text = withContext(Dispatchers.IO) {
                val users = try {
                    BlackBoxCore.get().users.map { it.id }.sorted()
                } catch (_: Throwable) {
                    listOf(0)
                }
                buildString {
                    for (userId in users) {
                        append(getString(R.string.gms_component_profile, userId) + "\n")
                        for (c in GmsCore.componentStatus(userId)) {
                            append("  ${c.packageName}\n")
                            append("    " + getString(R.string.gms_component_host) + ": " +
                                if (c.onHost) getString(R.string.gms_yes) + " " + c.hostVersion else getString(R.string.gms_no))
                            append("  " + getString(R.string.gms_component_container) + ": " +
                                if (c.inContainer) getString(R.string.gms_yes) + " " + c.containerVersion else getString(R.string.gms_no) + "\n")
                        }
                    }
                }
            }
            MaterialDialog(this@GmsManagerActivity).show {
                title(res = R.string.gms_components_title)
                message(text = text)
                positiveButton(R.string.done)
            }
        }
    }

    private fun installUserSuppliedComponents(userId: Int, uris: List<Uri>) {
        showLoading()
        lifecycleScope.launch {
            val report = withContext(Dispatchers.IO) {
                val lines = mutableListOf<String>()
                // Framework first, then Play services, then Store: sort by
                // the known component order after parsing package names.
                data class Candidate(val file: File, val pkg: String)
                val candidates = mutableListOf<Candidate>()
                for ((index, uri) in uris.withIndex()) {
                    try {
                        val tmp = File(cacheDir, "gms-import-$index.apk")
                        contentResolver.openInputStream(uri)?.use { input ->
                            tmp.outputStream().use { input.copyTo(it) }
                        } ?: throw IllegalStateException(getString(R.string.gms_import_cannot_open))
                        val pkg = peekComponentPackage(tmp)
                            ?: throw IllegalStateException(getString(R.string.gms_import_not_apk))
                        if (!GmsCore.isKnownGmsPackage(pkg)) {
                            tmp.delete()
                            lines.add(getString(R.string.gms_import_rejected_unknown, pkg))
                        } else {
                            candidates.add(Candidate(tmp, pkg))
                        }
                    } catch (e: Throwable) {
                        lines.add(getString(R.string.gms_import_rejected_file, index + 1, e.message ?: ""))
                    }
                }
                val order = GmsCore.CORE_COMPONENTS.toList()
                candidates.sortBy { order.indexOf(it.pkg).let { i -> if (i < 0) order.size else i } }
                for (candidate in candidates) {
                    try {
                        val result = BlackBoxCore.get()
                            .installPackageAsUser(candidate.file, userId)
                        lines.add(
                            if (result.success) getString(R.string.gms_import_ok, candidate.pkg, userId)
                            else getString(R.string.gms_import_failed, candidate.pkg, result.msg ?: "")
                        )
                    } catch (e: Throwable) {
                        lines.add(getString(R.string.gms_import_failed, candidate.pkg, e.message ?: ""))
                    } finally {
                        candidate.file.delete()
                    }
                }
                lines.joinToString("\n").ifBlank { getString(R.string.gms_import_nothing) }
            }
            hideLoading()
            viewModel.getInstalledUser()
            MaterialDialog(this@GmsManagerActivity).show {
                title(res = R.string.gms_import_title)
                message(text = report + "\n\n" + getString(R.string.gms_import_restart_hint, userId))
                positiveButton(R.string.done)
            }
        }
    }

    /**
     * Package name of a user-supplied component file: a plain APK, or a
     * split bundle (.apks/.xapk/.apkm) whose base APK entry is parsed.
     * The bundle file itself is handed to the installer unchanged, which
     * extracts and installs base + splits.
     */
    private fun peekComponentPackage(file: File): String? {
        packageManager.getPackageArchiveInfo(file.absolutePath, 0)?.let {
            return it.packageName
        }
        return try {
            ZipFile(file).use { zip ->
                if (zip.getEntry("AndroidManifest.xml") != null) return null
                val apkEntries = zip.entries().toList()
                    .filter { !it.isDirectory && it.name.lowercase().endsWith(".apk") }
                val base = apkEntries.firstOrNull {
                    val n = it.name.substringAfterLast('/').lowercase()
                    n == "base.apk" || n == "master.apk"
                } ?: apkEntries.firstOrNull {
                    !it.name.substringAfterLast('/').lowercase().startsWith("split")
                } ?: return null
                val tmpBase = File(cacheDir, "gms-peek-base.apk")
                zip.getInputStream(base).use { input ->
                    tmpBase.outputStream().use { input.copyTo(it) }
                }
                val pkg = packageManager
                    .getPackageArchiveInfo(tmpBase.absolutePath, 0)?.packageName
                tmpBase.delete()
                pkg
            }
        } catch (_: Throwable) {
            null
        }
    }

    companion object{
        fun start(context: Context){
            val intent = Intent(context,GmsManagerActivity::class.java)
            context.startActivity(intent)
        }
    }
}