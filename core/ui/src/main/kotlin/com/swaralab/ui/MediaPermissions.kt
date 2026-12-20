package com.swaralab.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

object MediaPermissions {
    fun audioReadPermission(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    fun hasRecordAudio(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun hasAudioRead(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, audioReadPermission()) ==
            PackageManager.PERMISSION_GRANTED

    fun findActivity(context: Context): Activity? {
        var current: Context? = context
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return null
    }

    /** True while Android is tearing down and recreating the Activity for rotation/config change. */
    fun isChangingConfigurations(context: Context): Boolean =
        findActivity(context)?.isChangingConfigurations == true

    /**
     * Call immediately inside a permission launcher callback when a request comes back denied:
     * if Android will no longer show a rationale, the permission is permanently denied ("Don't ask again").
     */
    fun shouldShowRationale(context: Context, permission: String): Boolean {
        val activity = findActivity(context) ?: return true
        return ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
    }

    fun openAppSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        ).apply {
            if (findActivity(context) == null) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        runCatching { context.startActivity(intent) }
    }
}

@Composable
fun PermissionRationale(
    title: String,
    message: String,
    grantLabel: String,
    denyLabel: String,
    onGrant: () -> Unit,
    onDeny: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ErrorState(
        title = title,
        message = message,
        retryLabel = grantLabel,
        onRetry = onGrant,
        secondaryLabel = denyLabel,
        onSecondary = onDeny,
        fillMax = true,
        modifier = modifier,
    )
}
