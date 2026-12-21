package com.swaralab.feature.publish

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import com.swaralab.domain.config.ShareTargets
import com.swaralab.ui.MediaPermissions

/**
 * Open-source Android share: system ACTION_SEND, no Instagram / YouTube / WhatsApp SDK.
 * If those apps are installed they sit first on the sheet.
 */
object PreferredShare {
    data class Target(
        val packageName: String,
        val label: String,
        val wantsVideo: Boolean,
    )

    val catalog = listOf(
        Target(ShareTargets.WHATSAPP, "WhatsApp", wantsVideo = false),
        Target(ShareTargets.WHATSAPP_BUSINESS, "WhatsApp", wantsVideo = false),
        Target(ShareTargets.INSTAGRAM, "Instagram", wantsVideo = true),
        Target(ShareTargets.YOUTUBE, "YouTube", wantsVideo = true),
    )

    fun installed(context: Context, mime: String): List<Target> {
        val video = mime.startsWith("video/")
        return catalog.filter { target ->
            if (target.wantsVideo && !video) return@filter false
            isInstalled(context, target.packageName)
        }.distinctBy { it.label }
    }

    fun open(
        context: Context,
        uri: Uri,
        mime: String,
        title: String,
        packageName: String? = null,
        text: String? = null,
    ) {
        val needsNewTask = MediaPermissions.findActivity(context) == null
        val send = sendIntent(uri, mime, title, text)
        if (!packageName.isNullOrBlank()) {
            runCatching {
                context.grantUriPermission(packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val targeted = Intent(send).setPackage(packageName).apply {
                if (needsNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (runCatching { context.startActivity(targeted) }.isSuccess) return
        }
        val preferred = installed(context, mime).map { target ->
            runCatching {
                context.grantUriPermission(target.packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            Intent(send).setPackage(target.packageName)
        }
        val chooser = Intent.createChooser(send, "Share $title").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (needsNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (preferred.isNotEmpty()) {
                putExtra(Intent.EXTRA_INITIAL_INTENTS, preferred.toTypedArray())
            }
        }
        runCatching { context.startActivity(chooser) }
    }

    internal fun sendIntent(uri: Uri, mime: String, title: String, text: String? = null): Intent {
        val resolvedMime = mime.ifBlank { "*/*" }
        return Intent(Intent.ACTION_SEND).apply {
            type = resolvedMime
            clipData = ClipData.newRawUri(title.ifBlank { "SwaraLab" }, uri)
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TITLE, title)
            if (!text.isNullOrBlank()) putExtra(Intent.EXTRA_TEXT, text)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun isInstalled(context: Context, packageName: String): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                context.packageManager.getPackageInfo(
                    packageName,
                    PackageManager.PackageInfoFlags.of(0),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(packageName, 0)
            }
            true
        }.getOrDefault(false)
    }
}
