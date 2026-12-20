package com.swaralab.domain.learn

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Wire format of `docs/gurus.json` in the SwaraLab repository: independent,
 * verified singing teachers offering 1-on-1 classes. SwaraLab is only a
 * connector — classes are booked and paid directly with the teacher through
 * their own channel. SwaraLab never processes class payments.
 */
@Serializable
data class GuruProfile(
    val id: String,
    val name: String,
    val title: String = "Vocal coach",
    val specialty: String = "",
    val languagesTaught: List<String> = emptyList(),
    val languagesSpoken: List<String> = emptyList(),
    val experienceYears: Int = 0,
    val sessionMinutes: Int = 45,
    val feeText: String = "",
    val bio: String = "",
    val bookingUrl: String? = null,
    val whatsappNumber: String? = null,
    val contactEmail: String? = null,
    val enabled: Boolean = false,
)

@Serializable
data class GuruManifest(
    val version: Int = 1,
    val gurus: List<GuruProfile> = emptyList(),
    /** Optional waitlist address shown on the empty "Book a class" screen. */
    val notifyEmail: String? = null,
)

object GuruManifestParser {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /** Enabled is listing availability, not evidence of independently verified credentials. */
    fun parse(raw: String): List<GuruProfile> = parseManifest(raw).gurus
        .filter { it.enabled && it.id.isNotBlank() && it.name.isNotBlank() }

    /** Distinguish an intentional empty list from a broken response when refreshing the cache. */
    fun parseManifestOrNull(raw: String): GuruManifest? = runCatching {
        json.decodeFromString<GuruManifest>(raw)
    }.getOrNull()?.takeIf { it.version == 1 }

    fun parseManifest(raw: String): GuruManifest = parseManifestOrNull(raw) ?: GuruManifest()
}

enum class GuruContactChannel { BOOKING, WHATSAPP, EMAIL }

private val PlainEmail = Regex("[^\\s@?&#]+@[^\\s@?&#]+\\.[^\\s@?&#]+")

/** A bare address safe to put in a mailto: link (no extra recipients, subject or body). */
fun plainEmailOrNull(raw: String?): String? = raw?.trim()?.takeIf { it.matches(PlainEmail) }

/** Choosing a contact button must never silently open a different channel. */
fun GuruProfile.contactLinks(): Map<GuruContactChannel, String> = buildMap {
    bookingUrl?.trim()?.takeIf { url ->
        runCatching {
            val uri = java.net.URI(url)
            uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()
        }.getOrDefault(false)
    }?.let { put(GuruContactChannel.BOOKING, it) }
    whatsappNumber?.filter { it in '0'..'9' }?.takeIf { it.length in 7..15 }?.let {
        put(GuruContactChannel.WHATSAPP, "https://wa.me/$it")
    }
    plainEmailOrNull(contactEmail)?.let {
        put(GuruContactChannel.EMAIL, "mailto:$it")
    }
}
