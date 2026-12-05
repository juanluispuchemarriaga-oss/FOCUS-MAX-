package com.focusmax.app

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class MainActivity : AppCompatActivity() {

    private lateinit var controller: FocusController
    private lateinit var statusText: TextView
    private lateinit var toggleButton: MaterialButton
    private lateinit var appText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        controller = FocusController(this)
        statusText = findViewById(R.id.statusText)
        toggleButton = findViewById(R.id.toggleButton)
        appText = findViewById(R.id.appText)

        toggleButton.setOnClickListener { onToggleClicked() }
        appText.setOnClickListener { showAppPicker() }
    }

    override fun onResume() {
        super.onResume()
        if (controller.reconcile()) toast(R.string.msg_external_change)
        render()
    }

    private fun onToggleClicked() {
        if (controller.isActive) {
            if (!controller.deactivate()) toast(R.string.msg_restore_incomplete)
            render()
            return
        }
        if (!controller.hasPolicyAccess) {
            askPolicyAccess()
            return
        }
        if (!controller.canWriteSettings && !controller.screenPermissionAsked) {
            askWriteSettings()
            return
        }
        startFocus()
    }

    private fun startFocus() {
        if (!controller.activate()) {
            toast(R.string.msg_activation_failed)
            render()
            return
        }
        render()
        launchSelectedApp()
    }

    private fun render() {
        val active = controller.isActive
        val blue = ContextCompat.getColor(this, R.color.focus_blue)

        statusText.setText(if (active) R.string.status_on else R.string.status_off)
        toggleButton.setText(if (active) R.string.btn_off else R.string.btn_on)
        toggleButton.backgroundTintList =
            ColorStateList.valueOf(if (active) blue else Color.TRANSPARENT)
        toggleButton.setTextColor(if (active) Color.WHITE else blue)

        val label = controller.selectedLabel
        appText.text = if (label == null) getString(R.string.app_none)
        else getString(R.string.app_selected, label)

        // Solo tiene efecto mientras FOCUS MAX está en primer plano.
        if (active) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun askPolicyAccess() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.dnd_title)
            .setMessage(R.string.dnd_message)
            .setPositiveButton(R.string.open_settings) { _, _ ->
                openSettings(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS, false)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun askWriteSettings() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.screen_title)
            .setMessage(R.string.screen_message)
            .setCancelable(false)
            .setPositiveButton(R.string.grant) { _, _ ->
                controller.screenPermissionAsked = true
                openSettings(Settings.ACTION_MANAGE_WRITE_SETTINGS, true)
            }
            .setNegativeButton(R.string.not_now) { _, _ ->
                controller.screenPermissionAsked = true
                startFocus()
            }
            .show()
    }

    private fun openSettings(action: String, withPackage: Boolean) {
        val intent = Intent(action)
        if (withPackage) intent.data = Uri.parse("package:$packageName")
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (e2: ActivityNotFoundException) {
                toast(R.string.msg_settings_unavailable)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun showAppPicker() {
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(query, 0)
            .filter { it.activityInfo.packageName != packageName }
            .distinctBy { it.activityInfo.packageName }
            .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
            .sortedBy { it.second.lowercase() }

        if (apps.isEmpty()) {
            toast(R.string.pick_empty)
            return
        }

        val names = (listOf(getString(R.string.pick_none)) + apps.map { it.second })
            .toTypedArray()

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.pick_title)
            .setItems(names) { _, which ->
                if (which == 0) {
                    controller.clearApp()
                    render()
                } else {
                    val (pkg, label) = apps[which - 1]
                    controller.selectApp(pkg, label)
                    render()
                    if (controller.isActive) launchSelectedApp()
                }
            }
            .show()
    }

    private fun launchSelectedApp() {
        val pkg = controller.selectedPackage ?: return
        val intent = packageManager.getLaunchIntentForPackage(pkg)
        if (intent == null) {
            controller.clearApp()
            render()
            toast(R.string.msg_app_missing)
            return
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(intent)
        } catch (e: Exception) {
            toast(R.string.msg_app_failed)
        }
    }

    private fun toast(resId: Int) {
        Toast.makeText(this, resId, Toast.LENGTH_LONG).show()
    }
}
