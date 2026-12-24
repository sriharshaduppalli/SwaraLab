package com.swaralab.app.ml

import com.swaralab.domain.config.NetworkConfig
import com.swaralab.domain.model.ModelDeliverySource
import com.swaralab.domain.model.ModelDescriptor
import com.swaralab.domain.model.ModelState
import com.swaralab.domain.model.ModelStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Zero-bill on-demand [ModelStore] backed by `filesDir/models/`.
 *
 * Play Asset Delivery (`on-demand` asset pack) plugs into [playAssetResolver]
 * when configured for Play Store builds; sideloaded / debug builds fall back
 * cleanly to HTTPS download from GitHub Releases with strict SHA-256 verification.
 */
class LocalModelStore(
    private val modelsRoot: File,
    private val playAssetResolver: ((ModelDescriptor) -> File?)? = null,
    private val streamFetcher: (ModelDescriptor, onChunk: (ByteArray, Int, Long) -> Unit) -> Unit = ::defaultHttpsFetch,
) : ModelStore {

    private val stateFlow = MutableStateFlow<ModelState>(ModelState.NotInstalled)
    override val state: StateFlow<ModelState> = stateFlow.asStateFlow()

    override suspend fun ensureAvailable(descriptor: ModelDescriptor): ModelState = withContext(Dispatchers.IO) {
        if (!descriptor.isValid()) {
            return@withContext fail("Invalid model descriptor.")
        }

        // 1. Check already-installed local copy.
        val destFile = modelFileFor(descriptor)
        if (destFile.isFile) {
            stateFlow.value = ModelState.Verifying
            if (verifySha256(destFile, descriptor.sha256)) {
                val ready = ModelState.Ready(destFile.absolutePath, ModelDeliverySource.GITHUB_RELEASE)
                stateFlow.value = ready
                return@withContext ready
            }
            destFile.delete()
        }

        // 2. Prefer Google Play Asset Delivery when available (zero bandwidth cost).
        playAssetResolver?.invoke(descriptor)?.let { packFile ->
            if (packFile.isFile) {
                stateFlow.value = ModelState.Verifying
                if (verifySha256(packFile, descriptor.sha256)) {
                    val ready = ModelState.Ready(packFile.absolutePath, ModelDeliverySource.PLAY_ASSET_DELIVERY)
                    stateFlow.value = ready
                    return@withContext ready
                }
            }
        }

        // 3. Fallback: HTTPS download (e.g. GitHub Releases) to a temporary .part file.
        val url = descriptor.downloadUrl?.takeIf { it.startsWith("https://") }
            ?: return@withContext fail("Model download is not available yet.")

        destFile.parentFile?.mkdirs()
        val partFile = File(destFile.parentFile, "${descriptor.fileName}.part")
        if (partFile.exists()) partFile.delete()

        return@withContext try {
            var downloaded = 0L
            FileOutputStream(partFile).use { out ->
                streamFetcher(descriptor) { buffer, length, totalBytes ->
                    out.write(buffer, 0, length)
                    downloaded += length.toLong()
                    stateFlow.value = ModelState.Downloading(
                        bytesDownloaded = downloaded,
                        totalBytes = totalBytes.takeIf { it > 0L } ?: descriptor.sizeBytes,
                        source = ModelDeliverySource.GITHUB_RELEASE,
                    )
                }
            }
            stateFlow.value = ModelState.Verifying
            if (!verifySha256(partFile, descriptor.sha256)) {
                partFile.delete()
                return@withContext fail("Downloaded model failed SHA-256 verification.")
            }
            if (!partFile.renameTo(destFile)) {
                partFile.copyTo(destFile, overwrite = true)
                partFile.delete()
            }
            val ready = ModelState.Ready(destFile.absolutePath, ModelDeliverySource.GITHUB_RELEASE)
            stateFlow.value = ready
            ready
        } catch (err: Exception) {
            partFile.delete()
            fail(err.message ?: "Model download failed for $url.")
        }
    }

    override suspend fun remove(modelId: String) = withContext(Dispatchers.IO) {
        val dir = File(modelsRoot, safeSegment(modelId))
        if (dir.exists()) {
            dir.deleteRecursively()
        }
        stateFlow.value = ModelState.NotInstalled
    }

    /** Total bytes occupied by installed optional models (shown in Storage). */
    fun installedBytes(): Long {
        if (!modelsRoot.isDirectory) return 0L
        return modelsRoot.walkTopDown()
            .filter { it.isFile && !it.name.endsWith(".part") }
            .sumOf { it.length() }
    }

    private fun modelFileFor(descriptor: ModelDescriptor): File =
        File(File(modelsRoot, safeSegment(descriptor.id)), descriptor.fileName)

    private fun fail(message: String): ModelState.Failed {
        val failed = ModelState.Failed(message)
        stateFlow.value = failed
        return failed
    }

    companion object {
        private fun safeSegment(raw: String): String =
            raw.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "model" }

        internal fun sha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(NetworkConfig.DOWNLOAD_BUFFER_BYTES)
            FileInputStream(file).use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        internal fun verifySha256(file: File, expectedHex: String): Boolean =
            runCatching { sha256Hex(file).equals(expectedHex, ignoreCase = true) }.getOrDefault(false)

        private fun defaultHttpsFetch(
            descriptor: ModelDescriptor,
            onChunk: (ByteArray, Int, Long) -> Unit,
        ) {
            val url = URL(descriptor.downloadUrl!!)
            val connection = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = NetworkConfig.SONG_DOWNLOAD.connectMs
                readTimeout = NetworkConfig.SONG_DOWNLOAD.readMs
            }
            try {
                val code = connection.responseCode
                if (code !in 200..299) {
                    error("Server returned HTTP $code.")
                }
                val total = connection.contentLengthLong
                val buffer = ByteArray(NetworkConfig.DOWNLOAD_BUFFER_BYTES)
                connection.inputStream.use { input ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        onChunk(buffer, read, total)
                    }
                }
            } finally {
                connection.disconnect()
            }
        }
    }
}
