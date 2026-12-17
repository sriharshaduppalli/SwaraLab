package com.swaralab.app.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.swaralab.domain.audio.TrendingLoops
import com.swaralab.domain.audio.TrendingSong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Route-scoped preview; all player, ownership, focus and UI changes run on main. */
internal class TrendingPreviewPlayer(
    context: Context,
    private val scope: CoroutineScope,
    private val onState: (songId: String?, preparing: Boolean) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val context = context.applicationContext
    private val audioManager = requireNotNull(this.context.getSystemService(AudioManager::class.java))
    private val ownership = TrendingPreviewOwnership()
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()
    private var player: MediaPlayer? = null
    private var playerFiles: TrendingPreviewFiles? = null
    private var preparingJob: Job? = null
    private var focus: AudioFocusRequest? = null
    private var foreground = false
    private var closed = false
    private var receiverRegistered = false
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) stop()
        }
    }

    fun attach() {
        if (closed || receiverRegistered) return
        ContextCompat.registerReceiver(
            context,
            noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        receiverRegistered = true
    }

    fun setForeground(value: Boolean) {
        foreground = value
        if (!value) stop()
    }

    fun toggle(song: TrendingSong) {
        if (closed || !foreground) return
        val sameSong = ownership.songId == song.id
        stop()
        if (sameSong) return // Loading and playing both toggle off.
        val request = ownership.begin(song.id)
        onState(song.id, true)
        preparingJob = scope.launch {
            try {
                if (song.isRemote) {
                    prepare(song, request, song.audioUrl!!, null)
                } else {
                    renderTrendingPreview(
                        context.cacheDir,
                        // Keep the existing excerpt policy, not the full studio render.
                        render = { TrendingLoops.renderPreview(song, it) },
                        validate = TrendingLoops::isPreviewCacheValid,
                    ) { files ->
                        if (isCurrent(request)) {
                            prepare(song, request, files.ready.absolutePath, files)
                            true
                        } else {
                            false
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                if (ownership.owns(request)) stop()
                throw cancelled
            } catch (_: Exception) {
                fail(request, song)
            }
        }
    }

    private fun isCurrent(request: Long): Boolean =
        !closed && foreground && ownership.owns(request)

    private fun prepare(
        song: TrendingSong,
        request: Long,
        source: String,
        files: TrendingPreviewFiles?,
    ) {
        if (!isCurrent(request)) return
        // Never reuse a reset player: queued callbacks from an old request remain harmless.
        val next = MediaPlayer()
        player = next
        playerFiles = files
        next.setAudioAttributes(attributes)
        // A fresh player uses normal 1x speed/pitch. Remote recordings play once.
        next.isLooping = !song.isRemote
        next.setOnPreparedListener { prepared ->
            if (isCurrent(request) && player === prepared && ownership.preparing) {
                try {
                    if (!requestFocus(request)) {
                        if (isCurrent(request)) {
                            stop()
                            onError("Preview could not get audio focus. Try again when other audio stops.")
                        }
                    } else if (isCurrent(request) && player === prepared) {
                        prepared.start()
                        ownership.prepared(request)
                        onState(song.id, false)
                    }
                } catch (_: Exception) {
                    fail(request, song)
                }
            }
        }
        next.setOnCompletionListener { completed ->
            if (isCurrent(request) && player === completed) stop()
        }
        next.setOnErrorListener { failed, _, _ ->
            if (player === failed) fail(request, song)
            true
        }
        next.setDataSource(source)
        next.prepareAsync() // Local WAV preparation must not block the UI either.
    }

    private fun requestFocus(request: Long): Boolean {
        val requested = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener({ change ->
                if (ownership.owns(request) && (
                        change == AudioManager.AUDIOFOCUS_LOSS ||
                            change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
                            change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK
                        )
                ) {
                    // No automatic restart after interruptions or returning to the route.
                    stop()
                }
            }, Handler(Looper.getMainLooper()))
            .build()
        focus = requested
        return audioManager.requestAudioFocus(requested) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun fail(request: Long, song: TrendingSong) {
        if (!isCurrent(request)) return
        stop()
        onError(
            if (song.isRemote) "Could not stream this preview. Check your internet."
            else "Preview could not be created or played on this device.",
        )
    }

    fun stop() {
        ownership.stop() // Invalidate before cancel/release can dispatch any callbacks.
        preparingJob?.cancel()
        preparingJob = null
        val old = player
        player = null
        old?.let {
            runCatching { it.setOnPreparedListener(null) }
            runCatching { it.setOnCompletionListener(null) }
            runCatching { it.setOnErrorListener(null) }
            runCatching { it.release() }
        }
        playerFiles?.delete()
        playerFiles = null
        focus?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
        focus = null
        onState(null, false)
    }

    fun close() {
        closed = true
        foreground = false
        stop()
        if (receiverRegistered) {
            context.unregisterReceiver(noisyReceiver)
            receiverRegistered = false
        }
    }
}
