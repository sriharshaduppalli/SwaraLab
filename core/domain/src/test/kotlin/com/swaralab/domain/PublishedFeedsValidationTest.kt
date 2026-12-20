package com.swaralab.domain

import com.swaralab.domain.audio.MixTestSignals
import com.swaralab.domain.audio.TrendingManifest
import com.swaralab.domain.audio.TrendingManifestParser
import com.swaralab.domain.config.AppConfig
import com.swaralab.domain.learn.GuruManifest
import com.swaralab.domain.learn.GuruManifestParser
import com.swaralab.domain.learn.contactLinks
import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Validates the live manifests served from `docs/` to installed apps via GitHub raw URLs.
 * Because the runtime parsers intentionally degrade to empty lists on malformed input,
 * CI must strictly reject schema typos, duplicate IDs, non-HTTPS URLs, or rights violations.
 */
class PublishedFeedsValidationTest {
    private val strictJson = Json {
        ignoreUnknownKeys = false
        isLenient = false
    }

    private val idPattern = Regex("^[a-z0-9][a-z0-9-]*$")

    @Test
    fun trendingManifestMatchesSchemaAndOpenLicensePolicy() {
        val file = File(MixTestSignals.repoRoot(), "docs/trending.json")
        assertTrue("docs/trending.json must exist", file.isFile)
        val raw = file.readText()

        val manifest = strictJson.decodeFromString<TrendingManifest>(raw)
        val parsed = TrendingManifestParser.parse(raw)
        assertTrue("docs/trending.json must not be empty", manifest.songs.isNotEmpty())
        assertEquals(
            "Every entry in docs/trending.json must survive TrendingManifestParser.parse",
            manifest.songs.size,
            parsed.size,
        )

        val seenIds = mutableSetOf<String>()
        for (song in manifest.songs) {
            assertTrue("Invalid song id '${song.id}'", idPattern.matches(song.id))
            assertTrue("Duplicate song id '${song.id}'", seenIds.add(song.id))
            assertTrue("Blank title for '${song.id}'", song.title.isNotBlank())
            assertTrue("Blank artist for '${song.id}'", song.artist.isNotBlank())
            assertTrue("Blank language for '${song.id}'", song.language.isNotBlank())
            assertTrue("Blank license for '${song.id}'", song.license.isNotBlank())

            listOfNotNull(song.audioUrl, song.sourcePage, song.lyricsLrcUrl).forEach { url ->
                assertTrue("Non-HTTPS URL '$url' in '${song.id}'", url.startsWith("https://"))
            }

            if (song.audioUrl != null) {
                assertTrue(
                    "Remote song '${song.id}' must link a verifiable sourcePage",
                    !song.sourcePage.isNullOrBlank() && song.sourcePage.startsWith("https://"),
                )
                val license = song.license
                val isCcOrDedicatedPd = license.contains("CC0") ||
                    license.contains("CC-BY") ||
                    license.contains("Creative Commons", ignoreCase = true) ||
                    license.contains("Public Domain Mark", ignoreCase = true)
                val isPublicDomain = license.contains("Public Domain", ignoreCase = true)
                assertTrue(
                    "Remote song '${song.id}' must carry an open license (PD or CC), got '$license'",
                    isCcOrDedicatedPd || isPublicDomain,
                )
                if (!isCcOrDedicatedPd && song.year != null) {
                    assertTrue(
                        "Age-based Public Domain song '${song.id}' must be published <= 1966, got ${song.year}",
                        song.year <= 1966,
                    )
                }
            }
        }
    }

    @Test
    fun guruManifestMatchesSchemaAndVerificationChecklist() {
        val file = File(MixTestSignals.repoRoot(), "docs/gurus.json")
        assertTrue("docs/gurus.json must exist", file.isFile)
        val raw = file.readText()

        val manifest = strictJson.decodeFromString<GuruManifest>(raw)
        assertNotNull("GuruManifestParser rejected docs/gurus.json", GuruManifestParser.parseManifestOrNull(raw))
        assertEquals(1, manifest.version)

        manifest.notifyEmail?.let { email ->
            assertTrue("Invalid notifyEmail '$email'", email.contains("@") && !email.contains(" "))
        }

        val seenIds = mutableSetOf<String>()
        for (guru in manifest.gurus) {
            assertTrue("Invalid guru id '${guru.id}'", idPattern.matches(guru.id))
            assertTrue("Duplicate guru id '${guru.id}'", seenIds.add(guru.id))
            assertTrue("Blank guru name for '${guru.id}'", guru.name.isNotBlank())

            if (guru.enabled) {
                assertTrue("Enabled guru '${guru.id}' must have at least one valid contact channel", guru.contactLinks().isNotEmpty())
                assertTrue("Enabled guru '${guru.id}' must state feeText", guru.feeText.isNotBlank())
                assertTrue("Enabled guru '${guru.id}' must state specialty", guru.specialty.isNotBlank())
                assertFalse(
                    "Enabled guru '${guru.id}' still contains template placeholder link",
                    guru.bookingUrl.orEmpty().contains("replace-with-real-link", ignoreCase = true),
                )
                assertFalse(
                    "Enabled guru '${guru.id}' still has template bio",
                    guru.bio.contains("Template entry", ignoreCase = true),
                )
            }
        }
    }

    @Test
    fun feedReadmesStayInStepWithAppConfigUrls() {
        val root = MixTestSignals.repoRoot()
        val trendingReadme = File(root, "docs/trending-README.md").readText()
        val gurusReadme = File(root, "docs/gurus-README.md").readText()
        assertTrue(trendingReadme.contains(AppConfig.TRENDING_MANIFEST_URL))
        assertTrue(gurusReadme.contains(AppConfig.GURUS_MANIFEST_URL))
    }
}
