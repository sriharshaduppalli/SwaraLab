package com.swaralab.engine.audio

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.coroutines.EmptyCoroutineContext

class PlaybackRequestsTest {
    private val context = EmptyCoroutineContext

    @Test
    fun stopPreventsLatePrepareFromStartingOrPublishingState() {
        val requests = PlaybackRequests {}
        val request = requests.begin(context, "session", "take.wav", toggle = true)!!
        requests.stop()
        var started = false
        assertFalse(requests.commit(request, context) { started = true })
        requests.ifCurrent(request) { started = true }
        assertFalse(started)
        assertFalse(requests.canResume())
    }

    @Test
    fun staleCompletionErrorAndCancellationCannotStopReplacement() {
        var releases = 0
        val requests = PlaybackRequests { releases++ }
        val old = requests.begin(context, "session", "old.wav", toggle = true)!!
        val current = requests.begin(context, "session", "new.wav", toggle = true)!!
        val beforeStaleCallbacks = releases
        repeat(3) { requests.stop(old) }
        requests.finish(old)
        assertEquals(beforeStaleCallbacks, releases)
        assertTrue(requests.isCurrent(current))
        requests.ifCurrent(old) { fail("Old meter or focus callback reached replacement") }
        assertFalse(requests.commit(old, context) { fail("Old preparation started") })
        assertTrue(requests.commit(current, context) {})
    }

    @Test
    fun samePreviewTogglesButReplaceAlwaysStartsANewGeneration() {
        val requests = PlaybackRequests {}
        val first = requests.begin(context, "session", "preview-mix", toggle = true)!!
        assertNull(requests.begin(context, "session", "preview-mix", toggle = true))
        assertFalse(requests.isCurrent(first))
        val next = requests.begin(context, "session", "preview-mix", toggle = false)!!
        val replacement = requests.begin(context, "session", "preview-mix", toggle = false)!!
        assertFalse(requests.isCurrent(next))
        assertTrue(requests.isCurrent(replacement))
    }

    @Test
    fun sameRelativePathInAnotherSessionReplacesInsteadOfToggling() {
        val requests = PlaybackRequests {}
        requests.begin(context, "one", "take.wav", toggle = true)
        assertNotNull(requests.begin(context, "two", "take.wav", toggle = true))
    }

    @Test
    fun soloClipReplacesPairedPlaybackAndThenToggles() {
        val requests = PlaybackRequests {}
        requests.begin(context, "session", "take.wav", toggle = true, hasBacking = true)
        assertNotNull(requests.begin(context, "session", "take.wav", toggle = true, soloOnly = true))
        assertNull(requests.begin(context, "session", "take.wav", toggle = true, soloOnly = true))
    }

    @Test
    fun pairedPlaybackRetainsSameVocalToggleSemantics() {
        val requests = PlaybackRequests {}
        requests.begin(context, "session", "take.wav", toggle = true)
        assertNull(requests.begin(context, "session", "take.wav", toggle = true, hasBacking = true))
    }

    @Test
    fun unavailableBackingLeavesASoloClipThatCanToggleOff() {
        val requests = PlaybackRequests {}
        val request = requests.begin(context, "session", "take.wav", toggle = true, hasBacking = true)!!
        requests.setHasBacking(request, false)
        assertNull(requests.begin(context, "session", "take.wav", toggle = true, soloOnly = true))
    }

    @Test
    fun cancelledCallerCannotReplaceExistingPlayback() {
        val requests = PlaybackRequests {}
        val current = requests.begin(context, "session", "take.wav", toggle = true)!!
        val cancelled = Job().apply { cancel() }
        try {
            requests.begin(cancelled, "session", "new.wav", toggle = true)
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            assertTrue(requests.isCurrent(current))
        }
    }

    @Test
    fun cancelledPreparationCannotCommitOrResumeOnFocusGain() {
        val requests = PlaybackRequests {}
        val request = requests.begin(context, "session", "take.wav", toggle = true)!!
        val job = Job()
        requests.attach(request, job)
        job.cancel()
        try {
            requests.commit(request, job) { fail("Cancelled preparation started") }
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            assertFalse(requests.canResume())
        }
    }

    @Test
    fun stopCancelsSuspendedPreparationWithoutCancellingCaller() = runBlocking {
        val requests = PlaybackRequests {}
        val request = requests.begin(coroutineContext, "session", "take.wav", toggle = true)!!
        var releasedPreparingPlayer = false
        val setup = launch(start = CoroutineStart.UNDISPATCHED) {
            requests.attach(request, coroutineContext[Job]!!)
            try {
                awaitCancellation()
            } finally {
                releasedPreparingPlayer = true
                requests.finish(request)
            }
        }
        requests.stop()
        setup.join()
        assertTrue(setup.isCancelled)
        assertTrue(releasedPreparingPlayer)
        assertTrue(coroutineContext[Job]!!.isActive)
    }

    @Test
    fun lateOldFinishDoesNotDetachNewPreparation() {
        val requests = PlaybackRequests {}
        val old = requests.begin(context, "session", "old.wav", toggle = true)!!
        val oldJob = Job()
        requests.attach(old, oldJob)
        val current = requests.begin(context, "session", "new.wav", toggle = true)!!
        val currentJob = Job()
        requests.attach(current, currentJob)
        requests.finish(old)
        assertTrue(oldJob.isCancelled)
        requests.stop()
        assertTrue(currentJob.isCancelled)
    }

    @Test
    fun queuedRequestCannotAttachAfterStop() {
        val requests = PlaybackRequests {}
        val request = requests.begin(context, "session", "take.wav", toggle = true)!!
        requests.stop()
        val job = Job()
        try {
            requests.attach(request, job)
            fail("Expected stale request cancellation")
        } catch (_: CancellationException) {
            assertTrue(job.isActive)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun finishedSetupIsDetachedFromOngoingPlayback() {
        val requests = PlaybackRequests {}
        val request = requests.begin(context, "session", "take.wav", toggle = true)!!
        val job = Job()
        requests.attach(request, job)
        requests.finish(request)
        job.cancel()
        assertTrue(requests.canResume())
        assertTrue(requests.isCurrent(request))
        requests.stop()
        assertFalse(requests.canResume())
    }
}
