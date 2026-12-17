package com.swaralab.engine.audio

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.CoroutineContext

/**
 * Serializes short playback commits, never decoding/preparation. A request is a
 * generation: callbacks and cancellation from an older request cannot stop its
 * replacement. Only the setup child job is cancelled, never the caller's scope.
 */
internal class PlaybackRequests(private val releasePlayback: () -> Unit) {
    class Request internal constructor()

    private data class Key(val sessionId: String, val path: String, val hasBacking: Boolean)

    private val lock = Any()
    private var current: Request? = null
    private var key: Key? = null
    private var setupJob: Job? = null

    fun <T> locked(block: () -> T): T = synchronized(lock) { block() }

    fun begin(
        context: CoroutineContext,
        sessionId: String,
        path: String,
        toggle: Boolean,
        soloOnly: Boolean = false,
        hasBacking: Boolean = false,
    ): Request? = locked {
        context.ensureActive()
        val toggleOff = toggle && key?.sessionId == sessionId && key?.path == path &&
            (!soloOnly || key?.hasBacking == false)
        stop()
        if (toggleOff) null else Request().also {
            current = it
            key = Key(sessionId, path, hasBacking)
        }
    }

    fun attach(request: Request, job: Job) = locked {
        job.ensureActive()
        if (current !== request) throw CancellationException("Playback replaced or stopped")
        setupJob = job
    }

    fun finish(request: Request) = locked {
        if (current === request) setupJob = null
    }

    fun isCurrent(request: Request): Boolean = locked { current === request }

    fun setHasBacking(request: Request, hasBacking: Boolean) = locked {
        if (current === request) key = key?.copy(hasBacking = hasBacking)
    }

    fun canResume(): Boolean = locked { current != null && setupJob?.isActive != false }

    fun commit(request: Request, context: CoroutineContext, block: () -> Unit): Boolean = locked {
        context.ensureActive()
        if (current !== request) return@locked false
        block()
        true
    }

    fun ifCurrent(request: Request, block: () -> Unit) = locked {
        if (current === request) block()
    }

    fun stop(request: Request? = null) = locked {
        if (request != null && current !== request) return@locked
        current = null
        key = null
        val pending = setupJob
        setupJob = null
        pending?.cancel()
        releasePlayback()
    }
}
