package com.swaralab.domain

import com.swaralab.domain.model.ModelDeliverySource
import com.swaralab.domain.model.ModelDescriptor
import com.swaralab.domain.model.ModelManifest
import com.swaralab.domain.model.ModelState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelPackTest {
    private val validHash = "a".repeat(64)

    @Test
    fun parsesValidManifestAndDropsInvalidEntries() {
        val raw = """
            {
              "schemaVersion": 1,
              "models": [
                {
                  "id": "vocal-separator-fp16",
                  "displayName": "AI Vocal Remover (Studio FP16)",
                  "version": "1.0.0",
                  "fileName": "vocal-separator-fp16.onnx",
                  "sizeBytes": 67108864,
                  "sha256": "$validHash",
                  "license": "MIT",
                  "playAssetPackName": "ai_vocal_pack",
                  "downloadUrl": "https://github.com/sriharshaduppalli/SwaraLab/releases/download/models-v1/vocal-separator-fp16.onnx"
                },
                {
                  "id": "bad-http",
                  "displayName": "Insecure",
                  "version": "1.0.0",
                  "fileName": "bad.onnx",
                  "sizeBytes": 1000,
                  "sha256": "$validHash",
                  "license": "MIT",
                  "downloadUrl": "http://example.com/bad.onnx"
                },
                {
                  "id": "bad-hash",
                  "displayName": "Bad Hash",
                  "version": "1.0.0",
                  "fileName": "bad.onnx",
                  "sizeBytes": 1000,
                  "sha256": "1234",
                  "license": "MIT",
                  "playAssetPackName": "ai_vocal_pack"
                }
              ]
            }
        """.trimIndent()

        val manifest = ModelManifest.parse(raw)
        assertEquals(1, manifest.models.size)
        val model = manifest.byId("vocal-separator-fp16")
        assertNotNull(model)
        assertEquals("64 MB", model!!.formattedSizeMb())
        assertNull(manifest.byId("bad-http"))
        assertNull(manifest.byId("bad-hash"))
    }

    @Test
    fun descriptorRequiresAtLeastOneDeliverySource() {
        val noSource = ModelDescriptor(
            id = "m1",
            displayName = "Model",
            version = "1",
            fileName = "m.onnx",
            sizeBytes = 5_242_880L,
            sha256 = validHash,
            license = "Apache-2.0",
        )
        assertFalse(noSource.isValid())
        assertEquals("5.0 MB", noSource.formattedSizeMb())

        assertTrue(noSource.copy(playAssetPackName = "ai_vocal_pack").isValid())
        assertTrue(noSource.copy(downloadUrl = "https://example.com/m.onnx").isValid())
    }

    @Test
    fun downloadingProgressIsClamped() {
        val state = ModelState.Downloading(
            bytesDownloaded = 150L,
            totalBytes = 100L,
            source = ModelDeliverySource.PLAY_ASSET_DELIVERY,
        )
        assertEquals(1f, state.progress)
        val zero = ModelState.Downloading(0L, 0L, ModelDeliverySource.GITHUB_RELEASE)
        assertEquals(0f, zero.progress)
    }
}
