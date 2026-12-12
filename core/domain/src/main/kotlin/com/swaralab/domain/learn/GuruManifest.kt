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

    /** Tolerant parse; only [GuruProfile.enabled] entries with identity are returned. */
    fun parse(raw: String): List<GuruProfile> = parseManifest(raw).gurus
        .filter { it.enabled && it.id.isNotBlank() && it.name.isNotBlank() }

    fun parseManifest(raw: String): GuruManifest = runCatching {
        json.decodeFromString<GuruManifest>(raw)
    }.getOrDefault(GuruManifest())
}
