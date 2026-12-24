package com.swaralab.app.ml

import com.swaralab.domain.model.ModelDeliverySource
import com.swaralab.domain.model.ModelDescriptor
import com.swaralab.domain.model.ModelState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

class LocalModelStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun sha256Of(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun descriptorFor(bytes: ByteArray, sha256: String = sha256Of(bytes)) = ModelDescriptor(
        id = "vocal-separator-fp16",
        displayName = "AI Vocal Remover",
        version = "1.0.0",
        fileName = "vocal-separator-fp16.onnx",
        sizeBytes = bytes.size.toLong(),
        sha256 = sha256,
        license = "MIT",
        playAssetPackName = "ai_vocal_pack",
        downloadUrl = "https://github.com/sriharshaduppalli/SwaraLab/releases/download/models-v1/vocal-separator-fp16.onnx",
    )

    @Test
    fun downloadsVerifiesCachesAndRemovesModel() = runBlocking {
        val payload = "mock-fp16-model-bytes".toByteArray()
        val descriptor = descriptorFor(payload)
        val root = tempFolder.newFolder("models")
        var fetchCalls = 0
        val store = LocalModelStore(
            modelsRoot = root,
            streamFetcher = { _, onChunk ->
                fetchCalls++
                onChunk(payload, payload.size, payload.size.toLong())
            },
        )

        val result = store.ensureAvailable(descriptor)
        assertTrue(result is ModelState.Ready)
        val ready = result as ModelState.Ready
        assertEquals(ModelDeliverySource.GITHUB_RELEASE, ready.source)
        assertTrue(File(ready.filePath).isFile)
        assertEquals(payload.size.toLong(), store.installedBytes())

        // Second call returns cached copy without re-downloading.
        val cached = store.ensureAvailable(descriptor)
        assertTrue(cached is ModelState.Ready)
        assertEquals(1, fetchCalls)

        store.remove(descriptor.id)
        assertEquals(ModelState.NotInstalled, store.state.value)
        assertEquals(0L, store.installedBytes())
        assertFalse(File(ready.filePath).exists())
    }

    @Test
    fun corruptedDownloadIsDeletedAndReportsFailure() = runBlocking {
        val expected = "expected-model".toByteArray()
        val corrupt = "corrupted-model".toByteArray()
        val descriptor = descriptorFor(expected)
        val root = tempFolder.newFolder("models-bad")
        val store = LocalModelStore(
            modelsRoot = root,
            streamFetcher = { _, onChunk ->
                onChunk(corrupt, corrupt.size, corrupt.size.toLong())
            },
        )

        val result = store.ensureAvailable(descriptor)
        assertTrue(result is ModelState.Failed)
        assertEquals(0L, store.installedBytes())
    }

    @Test
    fun playAssetDeliveryIsPreferredOverHttpsFallback() = runBlocking {
        val payload = "play-pack-model".toByteArray()
        val descriptor = descriptorFor(payload)
        val packFile = tempFolder.newFile("pack.onnx").apply { writeBytes(payload) }
        val root = tempFolder.newFolder("models-pad")
        var fetchCalls = 0
        val store = LocalModelStore(
            modelsRoot = root,
            playAssetResolver = { packFile },
            streamFetcher = { _, _ -> fetchCalls++ },
        )

        val result = store.ensureAvailable(descriptor)
        assertTrue(result is ModelState.Ready)
        assertEquals(ModelDeliverySource.PLAY_ASSET_DELIVERY, (result as ModelState.Ready).source)
        assertEquals(0, fetchCalls)
    }
}
