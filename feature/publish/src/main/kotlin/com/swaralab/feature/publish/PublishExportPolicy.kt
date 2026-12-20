package com.swaralab.feature.publish

import com.swaralab.domain.layout.AppStorage
import com.swaralab.domain.config.ShareLimits
import com.swaralab.domain.config.ShareTargets
import com.swaralab.domain.model.PublishTarget
import com.swaralab.domain.port.ExportKind
import com.swaralab.domain.port.ExportRequest

/** Sharing an existing file never changes its container, contents, or selected time window. */
internal object PublishExportPolicy {
    const val SHARE_MAX_BYTES = ShareLimits.WHATSAPP_MAX_BYTES

    fun shareKind(target: PublishTarget, hasCameraVideo: Boolean, packageName: String?): ExportKind {
        val video = if (hasCameraVideo) ExportKind.VIDEO else ExportKind.LYRIC_VIDEO
        return when {
            ShareTargets.isWhatsApp(packageName) -> ExportKind.COMPACT
            ShareTargets.wantsVideo(packageName) -> video
            else -> when (target) {
                PublishTarget.MASTER -> ExportKind.MIX
                PublishTarget.WHATSAPP -> ExportKind.COMPACT
                else -> video
            }
        }
    }

    fun request(current: PublishUi, kind: ExportKind) = ExportRequest(
        target = current.target,
        kind = kind,
        stems = current.stems,
        clipStartMs = current.clipStartSec * 1000L,
        clipDurationMs = current.clipDurationSec * 1000L,
    )

    fun mimeFor(path: String): String = when (path.substringAfterLast('.').lowercase()) {
        "mp4" -> "video/mp4"
        "m4a" -> "audio/mp4"
        "aac" -> "audio/aac"
        "wav" -> "audio/wav"
        "zip", AppStorage.INVITE_EXTENSION -> "application/zip"
        else -> "application/octet-stream"
    }

    fun intendedMime(current: PublishUi): String {
        current.exportedRelativePath?.let { return mimeFor(it) }
        return when (shareKind(current.target, current.hasCameraVideo, null)) {
            ExportKind.VIDEO, ExportKind.LYRIC_VIDEO -> "video/mp4"
            ExportKind.COMPACT -> "audio/mp4"
            else -> "audio/wav"
        }
    }

    fun sizeNotice(bytes: Long, mime: String): String? =
        if (bytes > SHARE_MAX_BYTES && mime != "application/zip") {
            "This file is over 15 MB. Its format and clip window are unchanged. " +
                "If the receiving app rejects it, choose a shorter clip or explicitly export Compact audio."
        } else null
}
