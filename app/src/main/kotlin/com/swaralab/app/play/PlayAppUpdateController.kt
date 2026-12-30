package com.swaralab.app.play

import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability

/**
 * Checks Google Play for optional flexible updates in the background and completes
 * them cleanly on resume. Safely no-ops on sideloaded, emulator, or debug installs.
 */
internal class PlayAppUpdateController(private val activity: ComponentActivity) {
    private val updateManager: AppUpdateManager = AppUpdateManagerFactory.create(activity)
    private var updateLauncher: ActivityResultLauncher<IntentSenderRequest>? = null
    private val installListener = InstallStateUpdatedListener { state ->
        if (state.installStatus() == InstallStatus.DOWNLOADED) {
            runCatching { updateManager.completeUpdate() }
        }
    }

    fun register() {
        updateLauncher = activity.registerForActivityResult(
            ActivityResultContracts.StartIntentSenderForResult(),
        ) { /* Flexible update result is handled by installListener and onResume. */ }
        runCatching { updateManager.registerListener(installListener) }
        checkForFlexibleUpdate()
    }

    fun onResume() {
        runCatching {
            updateManager.appUpdateInfo.addOnSuccessListener { info ->
                if (info.installStatus() == InstallStatus.DOWNLOADED) {
                    runCatching { updateManager.completeUpdate() }
                }
            }
        }
    }

    fun unregister() {
        runCatching { updateManager.unregisterListener(installListener) }
    }

    private fun checkForFlexibleUpdate() {
        val launcher = updateLauncher ?: return
        runCatching {
            updateManager.appUpdateInfo.addOnSuccessListener { info ->
                val available = info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE
                val flexibleAllowed = info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE)
                if (available && flexibleAllowed) {
                    val options = AppUpdateOptions.newBuilder(AppUpdateType.FLEXIBLE).build()
                    runCatching { updateManager.startUpdateFlowForResult(info, launcher, options) }
                }
            }
        }
    }
}
