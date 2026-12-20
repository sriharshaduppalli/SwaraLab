package com.swaralab.app.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.swaralab.domain.audio.TrendingLoops
import com.swaralab.domain.audio.TrendingSong
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Route-scoped Trending preview via Media3/ExoPlayer.
 *
 * MediaPlayer on several OEMs mis-reads 48 kHz stereo PCM WAVs as half-speed
 * (pitch down an octave) — the Telugu "slow motion" report. ExoPlayer's WAV
 * extractor keeps rate/channels correct; [setPlaybackSpeed] pins 1x.
 */
internal class TrendingPreviewPlayer(
    context: Context,
    private val scope: CoroutineScope,
    private val onState: (songId: String?, preparing: Boolean) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val context = context.applicationContext
    private val ownership = TrendingPreviewOwnership()
    private var player: ExoPlayer? = null
    private var playerFiles: TrendingPreviewFiles? = null
    private var preparingJob: Job? = null
    private var foreground = false
    private var closed = false
    private var receiverRegistered = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY) stop()
        }
    }

    fun attach() {
        if (closed || receiverRegistered) return
        runCatching {
            context.cacheDir.listFiles()?.forEach { file ->
                if (file.isFile && file.name.startsWith("trending-preview") && file.extension == "wav") {
                    file.delete()
                }
            }
        }
        ContextCompat.registerReceiver(
            context,
            noisyReceiver,
            IntentFilter(android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY),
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
        if (sameSong) return
        val request = ownership.begin(song.id)
        onState(song.id, true)
        preparingJob = scope.launch {
            try {
                if (song.isRemote) {
                    playUri(song, request, song.audioUrl!!, files = null, loop = false)
                } else {
                    renderTrendingPreview(
                        context.cacheDir,
                        render = { TrendingLoops.renderPreview(song, it) },
                        validate = TrendingLoops::isPreviewCacheValid,
                    ) { files ->
                        if (isCurrent(request)) {
                            playUri(song, request, files.ready.absolutePath, files, loop = true)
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

    private fun playUri(
        song: TrendingSong,
        request: Long,
        uriOrPath: String,
        files: TrendingPreviewFiles?,
        loop: Boolean,
    ) {
        if (!isCurrent(request)) return
        val start = Runnable {
            if (!isCurrent(request)) return@Runnable
            releasePlayerOnly()
            playerFiles = files
            val exo = ExoPlayer.Builder(context).build()
            player = exo
            exo.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            exo.setPlaybackSpeed(1f)
            exo.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            exo.addListener(
                object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) {
                        if (!isCurrent(request) || player !== exo) return
                        when (state) {
                            Player.STATE_READY -> {
                                if (ownership.preparing) {
                                    ownership.prepared(request)
                                    onState(song.id, false)
                                }
                                // Pin again after prepare — some extractors reset params.
                                exo.setPlaybackSpeed(1f)
                                if (!exo.isPlaying) exo.play()
                                val startedAt = android.os.SystemClock.elapsedRealtime()
                                Log.i(
                                    "TrendingPreview",
                                    "ready song=${song.id} durationMs=${exo.duration} speed=${exo.playbackParameters.speed}",
                                )
                                mainHandler.postDelayed({
                                    if (player !== exo) return@postDelayed
                                    val wall = android.os.SystemClock.elapsedRealtime() - startedAt
                                    val pos = exo.currentPosition
                                    val ratio = if (wall > 0) pos.toDouble() / wall.toDouble() else -1.0
                                    Log.i(
                                        "TrendingPreview",
                                        "speedCheck song=${song.id} wallMs=$wall posMs=$pos ratio=$ratio (1.0=realtime)",
                                    )
                                }, 3_000L)
                            }
                            Player.STATE_ENDED -> if (!loop) stop()
                            else -> Unit
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        if (player === exo) fail(request, song)
                    }
                },
            )
            val mediaItem = when {
                files != null -> MediaItem.fromUri(files.ready.toUri())
                uriOrPath.startsWith("http://") || uriOrPath.startsWith("https://") ->
                    MediaItem.fromUri(uriOrPath)
                else -> MediaItem.fromUri(File(uriOrPath).toUri())
            }
            exo.setMediaItem(mediaItem)
            exo.prepare()
            exo.playWhenReady = true
        }
        if (Looper.myLooper() == Looper.getMainLooper()) start.run() else mainHandler.post(start)
    }

    private fun fail(request: Long, song: TrendingSong) {
        if (!isCurrent(request)) return
        stop()
        onError(
            if (song.isRemote) "Could not stream this preview. Check your internet."
            else "Preview could not be created or played on this device.",
        )
    }

    private fun releasePlayerOnly() {
        val old = player
        player = null
        old?.let { runCatching { it.release() } }
    }

    fun stop() {
        ownership.stop()
        preparingJob?.cancel()
        preparingJob = null
        releasePlayerOnly()
        playerFiles?.delete()
        playerFiles = null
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
