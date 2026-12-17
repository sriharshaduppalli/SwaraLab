package com.swaralab.app.ui

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test

/**
 * JVM regression tests for request and render ownership, discovered by the app test task.
 * Device playback/focus/lifecycle still need instrumentation/manual QA.
 */
class TrendingPreviewRegressionTest {
    @Test
    fun cancellationInvalidatesPreparingCallbacks() {
        val requests = TrendingPreviewOwnership()
        val request = requests.begin("song")
        check(requests.preparing)
        requests.stop() // Loading toggle, Sing, background, disposal and focus loss.
        check(!requests.owns(request))
        check(!requests.prepared(request))
        check(requests.songId == null && !requests.preparing)
    }

    @Test
    fun switchingBackToSameSongCannotReviveOldRequest() {
        val requests = TrendingPreviewOwnership()
        val firstA = requests.begin("A")
        val b = requests.begin("B")
        val secondA = requests.begin("A")
        check(!requests.owns(firstA) && !requests.owns(b))
        check(!requests.prepared(firstA))
        check(requests.preparing && requests.songId == "A")
        check(requests.prepared(secondA))
        check(!requests.preparing && requests.owns(secondA))
    }

    @Test
    fun stopIsIdempotentAndPreparedIsOneShot() {
        val requests = TrendingPreviewOwnership()
        val request = requests.begin("song")
        check(requests.prepared(request))
        check(!requests.prepared(request))
        requests.stop()
        requests.stop()
        check(!requests.owns(request) && !requests.prepared(request))
        val next = requests.begin("song")
        check(next != request && requests.owns(next))
    }

    @Test
    fun filesAreUniqueAndPublishedOnlyWhenReady() = inTempDirectory { directory ->
        val first = TrendingPreviewFiles(directory)
        val second = TrendingPreviewFiles(directory)
        check(first.partial != second.partial && first.ready != second.ready)
        first.partial.writeText("first")
        second.partial.writeText("second")
        check(!first.ready.exists())
        first.publish()
        check(!first.partial.exists() && first.ready.readText() == "first")
        second.publish()
        first.delete()
        first.delete()
        check(second.ready.readText() == "second")
        second.delete()
        check(directory.listFiles()!!.isEmpty())
    }

    @Test
    fun renderFailuresAndRejectedHandoffsCleanUp() = inTempDirectory { directory ->
        runBlocking {
            for (failure in listOf("render", "validate", "reject", "accept")) {
                var accepted = false
                val outcome = runCatching {
                    renderTrendingPreview(
                        directory,
                        render = {
                            it.writeText("audio")
                            failure != "render"
                        },
                        validate = { failure != "validate" },
                    ) {
                        accepted = true
                        check(!it.partial.exists() && it.ready.readText() == "audio")
                        if (failure == "accept") error("Player setup failed")
                        false
                    }
                }
                check(accepted == (failure == "reject" || failure == "accept"))
                check(outcome.isSuccess == (failure == "reject"))
                check(directory.listFiles()!!.isEmpty()) { "Leaked files for $failure" }
            }
        }
    }

    @Test
    fun cancelledRenderCannotDeleteNewPreview() = inTempDirectory { directory ->
        runBlocking {
            val started = CompletableDeferred<Unit>()
            val finishOldRender = CountDownLatch(1)
            var oldAccepted = false
            var newer: TrendingPreviewFiles? = null
            val old = launch(start = CoroutineStart.UNDISPATCHED) {
                renderTrendingPreview(
                    directory,
                    render = {
                        it.writeText("old partial")
                        started.complete(Unit)
                        check(finishOldRender.await(5, TimeUnit.SECONDS))
                        // Simulate the non-cooperative synthesizer finishing after cancellation.
                        it.writeText("old complete")
                        true
                    },
                    validate = { true },
                ) {
                    oldAccepted = true
                    true
                }
            }
            try {
                withTimeout(5_000) { started.await() }
                old.cancel()
                renderTrendingPreview(
                    directory,
                    render = { it.writeText("new"); true },
                    validate = { true },
                ) {
                    newer = it
                    true
                }
            } finally {
                finishOldRender.countDown()
                old.join()
            }
            check(!oldAccepted)
            val ready = checkNotNull(newer)
            check(ready.ready.readText() == "new")
            check(directory.listFiles()!!.toList() == listOf(ready.ready))
            ready.delete()
            check(directory.listFiles()!!.isEmpty())
        }
    }

    private fun inTempDirectory(block: (File) -> Unit) {
        val directory = Files.createTempDirectory("trending-preview-checks").toFile()
        try {
            block(directory)
        } finally {
            directory.deleteRecursively()
        }
    }
}
