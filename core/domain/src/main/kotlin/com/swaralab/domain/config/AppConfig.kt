package com.swaralab.domain.config

/**
 * Project identity and remote locations. Change the repo or branch here and
 * every feed URL follows. Keep in step with the URLs in the docs README files.
 */
object AppConfig {
    const val REPO_OWNER = "sriharshaduppalli"
    const val REPO_NAME = "SwaraLab"
    const val FEED_BRANCH = "main"

    /** Raw-file base for manifests published from the repo's `docs/` folder. */
    const val FEED_BASE_URL = "https://raw.githubusercontent.com/$REPO_OWNER/$REPO_NAME/$FEED_BRANCH/docs"

    const val TRENDING_MANIFEST_URL = "$FEED_BASE_URL/trending.json"
    const val GURUS_MANIFEST_URL = "$FEED_BASE_URL/gurus.json"
    const val MODELS_MANIFEST_URL = "$FEED_BASE_URL/models.json"

    /** Zero-bill release asset base used as fallback for sideloaded / debug installs. */
    const val GITHUB_RELEASES_BASE_URL = "https://github.com/$REPO_OWNER/$REPO_NAME/releases/download"

    /** Contact shown in the privacy notice and used as the mentor-waitlist fallback. */
    const val SUPPORT_EMAIL = "bysel.trader@gmail.com"
}
