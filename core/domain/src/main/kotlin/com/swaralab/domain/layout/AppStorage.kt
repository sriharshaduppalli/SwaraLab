package com.swaralab.domain.layout

/**
 * App-private storage under `Context.filesDir`. Session contents are laid out by
 * [SessionLayout]; this covers everything around them. `res/xml/file_paths.xml`
 * shares [ROOT] through the FileProvider and must use the same folder name.
 */
object AppStorage {
    const val ROOT = "swaralab"

    const val PROJECTS = "$ROOT/projects"
    const val ACCOUNTS = "$ROOT/accounts.json"
    const val SETTINGS = "$ROOT/settings.properties"
    const val ANALYTICS_LOG = "$ROOT/analytics.log"
    const val GYM_PROGRESS = "$ROOT/gym-progress.json"
    const val TRENDING_CACHE = "$ROOT/trending-cache.json"
    const val GURUS_CACHE = "$ROOT/gurus-cache.json"

    /** Sub-folder under the public Music / Movies / Downloads collections for saved exports. */
    const val PUBLIC_FOLDER = "SwaraLab"

    /** Used when an imported file has no usable display name. */
    const val DEFAULT_BACKING_NAME = "backing.mp3"

    const val INVITE_EXTENSION = "swaralab"

    fun inviteFileName(title: String): String =
        "${title.replace(Regex("[^a-zA-Z0-9]+"), "-")}-invite.$INVITE_EXTENSION"

    /** Duet invites are kept when exports are cleaned. */
    fun isInviteFile(name: String): Boolean =
        name.contains("invite", ignoreCase = true) ||
            name.endsWith(".$INVITE_EXTENSION", ignoreCase = true) ||
            name.endsWith(".$INVITE_EXTENSION.zip", ignoreCase = true)
}
