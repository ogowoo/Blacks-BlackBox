package com.onebitmonochrome.blacksbbox.view.main

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import top.niunaijun.blackbox.BlackBoxCore
import com.onebitmonochrome.blacksbbox.R


class ShortcutActivity:AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val pkg = intent.getStringExtra("pkg")
        val userID = intent.getIntExtra("userId",0)

        lifecycleScope.launch {
            val installed = !pkg.isNullOrBlank() && try {
                BlackBoxCore.get().isInstalled(pkg, userID)
            } catch (_: Throwable) {
                false
            }
            if (!installed) {
                // Stale shortcut (app removed from that profile, or the
                // profile was wiped): say so and land on the container
                // home instead of silently doing nothing. Settings >
                // Check launcher shortcuts disables such shortcuts.
                Toast.makeText(
                    this@ShortcutActivity,
                    getString(R.string.shortcut_app_gone, userID),
                    Toast.LENGTH_LONG
                ).show()
                MainActivity.start(this@ShortcutActivity)
                finish()
                return@launch
            }
            BlackBoxCore.get().launchApk(pkg,userID)
            finish()
        }
    }
}
