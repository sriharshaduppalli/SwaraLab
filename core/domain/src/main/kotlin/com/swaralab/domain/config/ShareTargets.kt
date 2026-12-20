package com.swaralab.domain.config

/**
 * Apps SwaraLab puts first on the share sheet. Every package here must also be
 * listed under `<queries>` in the app manifest (checked by ShareTargetsManifestTest).
 */
object ShareTargets {
    const val WHATSAPP = "com.whatsapp"
    const val WHATSAPP_BUSINESS = "com.whatsapp.w4b"
    const val INSTAGRAM = "com.instagram.android"
    const val YOUTUBE = "com.google.android.youtube"

    val all: List<String> = listOf(WHATSAPP, WHATSAPP_BUSINESS, INSTAGRAM, YOUTUBE)

    fun isWhatsApp(packageName: String?): Boolean = packageName == WHATSAPP || packageName == WHATSAPP_BUSINESS

    fun wantsVideo(packageName: String?): Boolean = packageName == INSTAGRAM || packageName == YOUTUBE
}
