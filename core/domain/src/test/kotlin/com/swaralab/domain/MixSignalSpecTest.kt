package com.swaralab.domain

import com.swaralab.domain.audio.MixTestSignals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

/** testdata/mix-signals.json drives tools/generate_mix_test_signals.py; keep MixTestSignals in step. */
class MixSignalSpecTest {
    @Test
    fun kotlinRecipesMatchTheSharedSpec() {
        val spec = Json.parseToJsonElement(MixTestSignals.recipeSpecFile().readText()).jsonObject

        assertEquals(MixTestSignals.SAMPLE_RATE, spec.getValue("sampleRate").jsonPrimitive.int)
        assertEquals(MixTestSignals.DURATION_SEC, spec.getValue("durationSec").jsonPrimitive.double, 0.0)
        assertEquals(MixTestSignals.FREQUENCY_HZ, spec.getValue("frequencyHz").jsonPrimitive.double, 0.0)
        assertEquals(MixTestSignals.VOLUME.toDouble(), spec.getValue("volume").jsonPrimitive.double, 1e-6)
        assertEquals(MixTestSignals.NOISE_LEVEL.toDouble(), spec.getValue("noiseLevel").jsonPrimitive.double, 1e-6)
        assertEquals(MixTestSignals.BATCH_DURATION_SEC, spec.getValue("batchDurationSec").jsonPrimitive.double, 0.0)
        assertEquals(MixTestSignals.BATCH_GAP_SEC, spec.getValue("batchGapSec").jsonPrimitive.double, 0.0)

        val recipes = spec.getValue("recipes").jsonArray.map { it.jsonObject }
        assertEquals(MixTestSignals.batchRecipes.map { it.id }, recipes.map { it.getValue("id").jsonPrimitive.content })
        MixTestSignals.batchRecipes.zip(recipes).forEach { (kotlin, json) ->
            fun d(key: String) = json.getValue(key).jsonPrimitive.double
            assertEquals(kotlin.id, kotlin.hz, d("hz"), 1e-9)
            assertEquals(kotlin.id, kotlin.volume.toDouble(), d("volume"), 1e-6)
            assertEquals(kotlin.id, kotlin.white.toDouble(), d("white"), 1e-6)
            assertEquals(kotlin.id, kotlin.hiss.toDouble(), d("hiss"), 1e-6)
            assertEquals(kotlin.id, kotlin.rumble.toDouble(), d("rumble"), 1e-6)
            assertEquals(kotlin.id, kotlin.hum.toDouble(), d("hum"), 1e-6)
            assertEquals(kotlin.id, kotlin.knock, json.getValue("knock").jsonPrimitive.boolean)
            val second = json.getValue("secondHz").takeUnless { it is JsonNull }?.jsonPrimitive?.double
            assertEquals(kotlin.id, kotlin.secondHz, second)
        }
    }
}
