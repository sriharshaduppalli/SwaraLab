package com.swaralab.domain.model

import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Delivery source for optional on-demand ML models (e.g. FP16 AI vocal remover).
 * Both options keep the base Play Store install small and bandwidth cost at $0.
 */
enum class ModelDeliverySource {
    /** Primary path for Play Store installs via Google Play Asset Delivery (`on-demand`). */
    PLAY_ASSET_DELIVERY,

    /** Fallback path for sideloaded / debug builds or independent model tag updates. */
    GITHUB_RELEASE,
}

@Serializable
data class ModelDescriptor(
    val id: String,
    val displayName: String,
    val version: String,
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String,
    val license: String,
    val playAssetPackName: String? = null,
    val downloadUrl: String? = null,
) {
    /** True when the descriptor has a valid 64-character hex SHA-256 and at least one delivery source. */
    fun isValid(): Boolean {
        val hashOk = sha256.length == 64 && sha256.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        val urlOk = downloadUrl.isNullOrBlank() || downloadUrl.startsWith("https://")
        val hasSource = !playAssetPackName.isNullOrBlank() || !downloadUrl.isNullOrBlank()
        return id.isNotBlank() &&
            fileName.isNotBlank() &&
            sizeBytes > 0L &&
            hashOk &&
            urlOk &&
            hasSource
    }

    /** Formats [sizeBytes] for Wi-Fi / storage prompts (e.g. "64 MB"). */
    fun formattedSizeMb(): String {
        val mb = sizeBytes / (1024.0 * 1024.0)
        return if (mb >= 10.0) "${mb.toInt()} MB" else String.format(java.util.Locale.US, "%.1f MB", mb)
    }
}

@Serializable
data class ModelManifest(
    val schemaVersion: Int = 1,
    val models: List<ModelDescriptor> = emptyList(),
) {
    fun byId(id: String): ModelDescriptor? = models.firstOrNull { it.id == id }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** Parses a remote `docs/models.json` manifest and drops invalid entries. */
        fun parse(raw: String): ModelManifest {
            val decoded = json.decodeFromString<ModelManifest>(raw)
            return decoded.copy(models = decoded.models.filter { it.isValid() })
        }
    }
}

sealed interface ModelState {
    data object NotInstalled : ModelState
    data class Downloading(
        val bytesDownloaded: Long,
        val totalBytes: Long,
        val source: ModelDeliverySource,
    ) : ModelState {
        val progress: Float
            get() = if (totalBytes > 0L) (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
    }
    data object Verifying : ModelState
    data class Ready(
        val filePath: String,
        val source: ModelDeliverySource,
    ) : ModelState
    data class Failed(val message: String) : ModelState
}

/**
 * Abstracts optional on-demand model installation so callers never care whether
 * the model came from Google Play Asset Delivery or a GitHub Release fallback.
 */
interface ModelStore {
    val state: StateFlow<ModelState>
    suspend fun ensureAvailable(descriptor: ModelDescriptor): ModelState
    suspend fun remove(modelId: String)
}
