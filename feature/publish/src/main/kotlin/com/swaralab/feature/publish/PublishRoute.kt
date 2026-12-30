package com.swaralab.feature.publish

import com.swaralab.domain.layout.AppStorage
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.swaralab.domain.model.PublishTarget
import com.swaralab.domain.model.TrackRole
import com.swaralab.domain.model.VocalChain
import com.swaralab.domain.model.VocalPreset
import com.swaralab.domain.model.withTarget
import com.swaralab.domain.port.AudioEngine
import com.swaralab.domain.layout.SessionLayout
import com.swaralab.domain.port.ExportKind
import com.swaralab.domain.port.StemSelection
import com.swaralab.domain.port.ExportResult
import com.swaralab.domain.port.RenderEngine
import com.swaralab.domain.port.InvitePack
import com.swaralab.domain.usecase.LoadSession
import com.swaralab.domain.usecase.UpdatePublishSettings
import com.swaralab.domain.usecase.UpdateTrackMix
import com.swaralab.domain.usecase.UpdateVocalChain
import com.swaralab.domain.usecase.UpdateVocalSyncOffset
import com.swaralab.ui.BoothCanvas
import com.swaralab.ui.ChoiceCard
import com.swaralab.ui.LocalAppCopy
import com.swaralab.ui.LocalTakeShare
import com.swaralab.ui.MediaPermissions
import com.swaralab.ui.PageHero
import com.swaralab.ui.SwaraColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

data class TrackMixRowUi(
    val id: String,
    val label: String,
    val clipCount: Int,
    val gainDb: Float,
    val mute: Boolean,
    val solo: Boolean = false,
    val pan: Float = 0f,
    val isBacking: Boolean = false,
)

data class PublishUi(
    val title: String,
    val target: PublishTarget,
    val tracks: List<TrackMixRowUi>,
    val chain: VocalChain,
    val syncOffsetMs: Float,
    val exportedRelativePath: String?,
    val exportedFileName: String?,
    val exportedMime: String,
    val status: String?,
    val busy: Boolean = false,
    val hasCameraVideo: Boolean = false,
    val previewDry: Boolean = false,
    val keyName: String = "C",
    val vocalPath: String? = null,
    val vocalStartMs: Long = 0L,
    val vocalDurationMs: Long = 0L,
    val backingPath: String? = null,
    val stems: StemSelection = StemSelection(),
    val exportProgress: Float = 0f,
    val clipDurationSec: Int = 0,
    val clipStartSec: Int = 0,
    val totalDurationSec: Int = 180,
    val previewLoading: Boolean = false,
)

class PublishViewModel(
    private val sessionId: String,
    private val projectsDir: File,
    private val loadSession: LoadSession,
    private val updatePublish: UpdatePublishSettings,
    private val updateTrackMix: UpdateTrackMix,
    private val updateVocalChain: UpdateVocalChain,
    private val updateVocalSyncOffset: UpdateVocalSyncOffset,
    private val render: RenderEngine,
    val audio: AudioEngine,
    private val invitePack: InvitePack,
) : ViewModel() {
    private val uiState = MutableStateFlow<PublishUi?>(null)
    val ui: StateFlow<PublishUi?> = uiState.asStateFlow()
    private var exportedRelativePath: String? = null
    private var exportedMime: String = "audio/wav"
    private var cachedMediaStorePath: String? = null
    private var cachedMediaStoreUri: android.net.Uri? = null
    private var status: String? = null
    private var sliderSaveJob: Job? = null
    private var previewJob: Job? = null
    private val settingsMutex = Mutex()
    private var previewGeneration = 0L

    init {
        refresh()
    }

    fun select(target: PublishTarget) {
        val current = uiState.value ?: return
        if (current.busy) return
        exportedRelativePath = null
        status = null
        uiState.value = current.copy(target = target, exportedRelativePath = null, exportedFileName = null, status = null)
        viewModelScope.launch {
            settingsMutex.withLock { updatePublish(sessionId, target) }
        }
    }

    fun setTrackGain(trackId: String, gainDb: Float) {
        val current = uiState.value ?: return
        if (current.busy) return
        val updatedTracks = current.tracks.map {
            if (it.id == trackId) it.copy(gainDb = gainDb) else it
        }
        exportedRelativePath = null
        uiState.value = current.copy(tracks = updatedTracks, exportedRelativePath = null)
        scheduleSliderSave()
    }

    fun setTrackPan(trackId: String, pan: Float) {
        val current = uiState.value ?: return
        if (current.busy) return
        val updatedTracks = current.tracks.map {
            if (it.id == trackId) it.copy(pan = pan.coerceIn(-1f, 1f)) else it
        }
        exportedRelativePath = null
        uiState.value = current.copy(tracks = updatedTracks, exportedRelativePath = null)
        scheduleSliderSave()
    }

    fun toggleTrackSolo(trackId: String) {
        val current = uiState.value ?: return
        if (current.busy) return
        val row = current.tracks.firstOrNull { it.id == trackId } ?: return
        val nextSolo = !row.solo
        val updatedTracks = current.tracks.map {
            if (it.id == trackId) it.copy(solo = nextSolo) else it
        }
        exportedRelativePath = null
        uiState.value = current.copy(tracks = updatedTracks, exportedRelativePath = null)
        scheduleSliderSave()
    }

    fun toggleTrackMute(trackId: String) {
        val current = uiState.value ?: return
        if (current.busy) return
        val row = current.tracks.firstOrNull { it.id == trackId } ?: return
        val nextMute = !row.mute
        val updatedTracks = current.tracks.map {
            if (it.id == trackId) it.copy(mute = nextMute) else it
        }
        exportedRelativePath = null
        uiState.value = current.copy(tracks = updatedTracks, exportedRelativePath = null)
        scheduleSliderSave()
    }

    fun setSyncOffset(offsetMs: Float) {
        val current = uiState.value ?: return
        if (current.busy) return
        exportedRelativePath = null
        uiState.value = current.copy(syncOffsetMs = offsetMs, exportedRelativePath = null)
        scheduleSliderSave()
    }

    fun setClipWindow(durationSec: Int, startSec: Int = uiState.value?.clipStartSec ?: 0) {
        val current = uiState.value ?: return
        if (current.busy) return
        val maxStart = (current.totalDurationSec - durationSec).coerceAtLeast(0)
        exportedRelativePath = null
        uiState.value = current.copy(
            clipDurationSec = durationSec.coerceAtLeast(0),
            clipStartSec = if (durationSec <= 0) 0 else startSec.coerceIn(0, maxStart),
            exportedRelativePath = null,
        )
    }

    fun updateChainSliders(
        reverb: Float = uiState.value?.chain?.reverb ?: 0f,
        delay: Float = uiState.value?.chain?.delay ?: 0f,
        compression: Float = uiState.value?.chain?.compression ?: 0f,
        denoise: Float = uiState.value?.chain?.denoise ?: 0f,
        backingDuckDb: Float = uiState.value?.chain?.backingDuckDb ?: 0f,
        deEss: Float = uiState.value?.chain?.deEss ?: 0f,
        tone: Float = uiState.value?.chain?.tone ?: 0f,
        pitchCorrect: Float = uiState.value?.chain?.pitchCorrect ?: 0f,
        fadeOut: Float = uiState.value?.chain?.fadeOut ?: 0.4f,
        thicken: Float = uiState.value?.chain?.thicken ?: 0f,
        effectAmount: Float = uiState.value?.chain?.effectAmount ?: 1f,
        breathReduction: Float = uiState.value?.chain?.breathReduction ?: 0f,
        noiseGate: Float = uiState.value?.chain?.noiseGate ?: 0f,
        pitchSpeed: Float = uiState.value?.chain?.pitchSpeed ?: 0.45f,
    ) {
        val current = uiState.value ?: return
        if (current.busy) return
        val updatedChain = current.chain.copy(
            preset = VocalPreset.CUSTOM,
            reverb = reverb,
            delay = delay,
            compression = compression,
            denoise = denoise,
            backingDuckDb = backingDuckDb,
            deEss = deEss,
            tone = tone,
            pitchCorrect = pitchCorrect,
            fadeOut = fadeOut,
            thicken = thicken,
            effectAmount = effectAmount,
            breathReduction = breathReduction,
            noiseGate = noiseGate,
            pitchSpeed = pitchSpeed,
        )
        exportedRelativePath = null
        uiState.value = current.copy(chain = updatedChain, exportedRelativePath = null)
        scheduleSliderSave()
    }

    fun setPreviewDry(dry: Boolean) {
        val current = uiState.value ?: return
        if (current.busy) return
        uiState.value = current.copy(previewDry = dry)
        playCurrentPreview()
    }

    private fun scheduleSliderSave() {
        sliderSaveJob?.cancel()
        sliderSaveJob = viewModelScope.launch {
            delay(320L)
            flushSlidersToDisk()
            if (uiState.value?.previewDry == false &&
                (uiState.value?.previewLoading == true || audio.state.value.playingRelativePath == "preview-mix")
            ) {
                playCurrentPreview(maxDurationMs = 25_000L)
            }
        }
    }

    private suspend fun flushSlidersToDisk() {
        // The ViewModel owns the save, not the preview/debounce job awaiting it.
        // Stop/background or a newer slider value may cancel that waiter, but
        // must not interrupt a partially persisted set of track/chain settings.
        viewModelScope.async {
            settingsMutex.withLock {
                // Snapshot after acquiring the lock: queued saves use the latest
                // edits and cannot overwrite a newer completed save with stale UI.
                val snap = uiState.value ?: return@withLock
                for (row in snap.tracks) {
                    updateTrackMix(sessionId, row.id, row.gainDb, row.mute, solo = row.solo, pan = row.pan)
                }
                updateVocalSyncOffset(sessionId, snap.syncOffsetMs.toDouble())
                if (snap.chain.preset == VocalPreset.CUSTOM) {
                    updateVocalChain(
                        id = sessionId,
                        reverb = snap.chain.reverb,
                        delay = snap.chain.delay,
                        compression = snap.chain.compression,
                        denoise = snap.chain.denoise,
                        backingDuckDb = snap.chain.backingDuckDb,
                        deEss = snap.chain.deEss,
                        tone = snap.chain.tone,
                        pitchCorrect = snap.chain.pitchCorrect,
                        fadeOut = snap.chain.fadeOut,
                        thicken = snap.chain.thicken,
                        effectAmount = snap.chain.effectAmount,
                        breathReduction = snap.chain.breathReduction,
                        noiseGate = snap.chain.noiseGate,
                        pitchSpeed = snap.chain.pitchSpeed,
                    )
                }
            }
        }.await()
    }

    fun hearShareLoudness() {
        val current = uiState.value ?: return
        if (current.busy) return
        uiState.value = current.copy(previewDry = false)
        playCurrentPreview()
    }

    /** The booth's Play/Stop button: stop must be instant, never wait on a re-render. */
    fun togglePreviewPlayback() {
        if (uiState.value?.previewLoading == true || audio.state.value.playingRelativePath != null) {
            stopPreview()
            return
        }
        playCurrentPreview()
    }

    private fun stopPreview() {
        previewGeneration++
        previewJob?.cancel()
        previewJob = null
        uiState.value = uiState.value?.copy(previewLoading = false)
        audio.stopPlayback()
    }

    fun playCurrentPreview(maxDurationMs: Long = 0L) {
        val snap = uiState.value ?: return
        if (snap.busy) return
        val generation = ++previewGeneration
        previewJob?.cancel()
        uiState.value = snap.copy(previewLoading = true)
        previewJob = viewModelScope.launch {
            try {
                sliderSaveJob?.cancel()
                flushSlidersToDisk()
                currentCoroutineContext().ensureActive()
                if (generation != previewGeneration) return@launch
                if (snap.previewDry) {
                    val vocal = snap.vocalPath ?: return@launch
                    audio.playWithBacking(
                        sessionId = sessionId,
                        vocalRelativePath = vocal,
                        vocalStartMs = snap.vocalStartMs,
                        vocalDurationMs = snap.vocalDurationMs.coerceAtLeast(1L),
                        backingRelativePath = snap.backingPath,
                        backingStartMs = 0L,
                        loopBacking = false,
                    )
                } else {
                    val document = loadSession(sessionId) ?: return@launch
                    currentCoroutineContext().ensureActive()
                    if (generation != previewGeneration) return@launch
                    val aimed = document.copy(
                        chain = snap.chain,
                        publish = document.publish.withTarget(snap.target),
                    )
                    val preview = render.preview(aimed, maxDurationMs)
                    // A Stop (or a newer preview request) invalidates this render.
                    currentCoroutineContext().ensureActive()
                    if (preview != null && previewGeneration == generation) {
                        audio.playPcm(sessionId, preview.left, preview.right, preview.sampleRate, loop = false, replace = true)
                        currentCoroutineContext().ensureActive()
                        if (generation != previewGeneration) return@launch
                        val lufs = aimed.publish.loudnessLufs.toInt()
                        val peak = aimed.publish.truePeakDbtp
                        uiState.value = uiState.value?.copy(
                            status = "This is ${snap.target.label()} at $lufs LUFS, ceiling $peak dBTP. Reels and Master are not the same loudness.",
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (generation == previewGeneration) {
                    uiState.value = uiState.value?.copy(status = "Could not play preview. Please try again.")
                }
            } finally {
                if (generation == previewGeneration) {
                    uiState.value = uiState.value?.copy(previewLoading = false)
                }
            }
        }
    }

    fun shareThisTake(context: Context, packageName: String? = null) {
        val current = uiState.value ?: return
        if (current.busy) return
        if (!current.exportedRelativePath.isNullOrBlank()) {
            shareExportToApps(context, packageName)
            return
        }
        runExport(
            PublishExportPolicy.shareKind(current.target, current.hasCameraVideo, packageName),
            context,
            packageName,
        )
    }

    fun prepare() {
        exportKind(ExportKind.MIX)
    }

    fun setStemFlag(
        mix: Boolean? = null,
        vocals: Boolean? = null,
        backing: Boolean? = null,
        leadDry: Boolean? = null,
        layers: Boolean? = null,
    ) {
        val current = uiState.value ?: return
        if (current.busy) return
        exportedRelativePath = null
        uiState.value = current.copy(
            exportedRelativePath = null,
            stems = current.stems.copy(
                mix = mix ?: current.stems.mix,
                vocals = vocals ?: current.stems.vocals,
                backing = backing ?: current.stems.backing,
                leadDry = leadDry ?: current.stems.leadDry,
                layers = layers ?: current.stems.layers,
            ),
        )
    }

    fun exportKind(kind: ExportKind, autoShareContext: Context? = null) {
        runExport(kind, autoShareContext)
    }

    private fun runExport(kind: ExportKind, autoShareContext: Context?, packageName: String? = null) {
        val current = uiState.value ?: return
        if (current.busy) return
        stopPreview()
        uiState.value = uiState.value?.copy(busy = true, status = "Preparing export...", exportProgress = 0.02f)
        viewModelScope.launch {
            var writtenOk = false
            try {
                sliderSaveJob?.cancel()
                flushSlidersToDisk()
                val label = when (kind) {
                    ExportKind.VOCALS -> "Exporting vocals-only stem..."
                    ExportKind.BACKING -> "Exporting backing stem..."
                    ExportKind.COMPACT -> "Encoding compact audio for WhatsApp and Reels..."
                    ExportKind.VIDEO -> "Mixing your camera take..."
                    ExportKind.LYRIC_VIDEO -> "Rendering 9:16 lyric video..."
                    ExportKind.MIX -> "Mixing backing music & vocal tracks..."
                    ExportKind.STEMS -> "Exporting mix, vocals, backing, and each layer..."
                }
                uiState.value = uiState.value?.copy(status = label)
                val document = loadSession(sessionId)
                if (document == null) {
                    status = "Open the song again, then export."
                    return@launch
                }
                when (val result = render.export(
                    document.copy(chain = current.chain, publish = document.publish.withTarget(current.target)),
                    PublishExportPolicy.request(current, kind),
                ) { progress ->
                    uiState.value = uiState.value?.copy(exportProgress = progress)
                }) {
                    is ExportResult.Written -> {
                        writtenOk = true
                        cachedMediaStorePath = null
                        cachedMediaStoreUri = null
                        exportedRelativePath = result.relativePath
                        exportedMime = PublishExportPolicy.mimeFor(result.relativePath)
                        status = when (kind) {
                            ExportKind.VOCALS -> "Vocals stem ready. Share or save it."
                            ExportKind.BACKING -> "Backing stem ready. Share or save it."
                            ExportKind.COMPACT -> "Compact M4A ready for WhatsApp, Reels, and Shorts."
                            ExportKind.VIDEO -> "Camera take MP4 ready. Opening Share..."
                            ExportKind.LYRIC_VIDEO -> "9:16 Lyric Video ready (${result.durationMs / 1000}s). Opening Share..."
                            ExportKind.MIX -> "Master mix ready. Tap Play, Share, or Save."
                            ExportKind.STEMS -> "Stems ready: mix, dry lead, all vocals, and each layer."
                        }
                    }
                    is ExportResult.Waiting -> status = result.message
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                status = "Could not export this take. Please try again."
            } finally {
                publishExportState()
            }
            if (writtenOk && autoShareContext != null) {
                shareExportToApps(autoShareContext, packageName)
            }
        }
    }

    private fun publishExportState() {
        uiState.value = uiState.value?.copy(
            exportedRelativePath = exportedRelativePath,
            exportedFileName = exportedRelativePath?.substringAfterLast('/'),
            exportedMime = exportedMime,
            status = status,
            busy = false,
        )
    }

    fun shareInvite(context: Context) {
        val current = uiState.value ?: return
        if (current.busy) return
        uiState.value = current.copy(busy = true, status = "Packing lyrics, backing, and guide vocals...")
        viewModelScope.launch {
            var packed = false
            try {
                val zipName = AppStorage.inviteFileName(current.title)
                val zipFile = File(File(projectsDir, sessionId), SessionLayout.inviteFile(zipName))
                val ok = withContext(Dispatchers.IO) { invitePack.exportZip(sessionId, zipFile) }
                if (!ok) {
                    status = "Could not pack the duet invite."
                    return@launch
                }
                cachedMediaStorePath = null
                cachedMediaStoreUri = null
                exportedRelativePath = SessionLayout.inviteFile(zipName)
                exportedMime = "application/zip"
                status = "Invite pack ready. Share the .swaralab file — your friend opens it from You → Duets."
                packed = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                status = "Could not pack the duet invite."
            } finally {
                publishExportState()
            }
            if (packed) shareExportToApps(context)
        }
    }

    fun togglePlayExport() {
        if (uiState.value?.busy == true) return
        val path = exportedRelativePath ?: return
        if (uiState.value?.previewLoading == true || audio.state.value.playingRelativePath == path) {
            stopPreview()
            return
        }
        stopPreview()
        val generation = ++previewGeneration
        uiState.value = uiState.value?.copy(previewLoading = true)
        previewJob = viewModelScope.launch {
            try {
                audio.playClip(sessionId, path)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (generation == previewGeneration) {
                    uiState.value = uiState.value?.copy(status = "Could not play this export.")
                }
            } finally {
                if (generation == previewGeneration) {
                    uiState.value = uiState.value?.copy(previewLoading = false)
                }
            }
        }
    }

    fun copyExportToUri(writeBytes: (File) -> Boolean) {
        if (uiState.value?.busy == true) return
        val path = exportedRelativePath ?: return
        val source = File(File(projectsDir, sessionId), path)
        if (!source.isFile) return
        uiState.value = uiState.value?.copy(busy = true)
        viewModelScope.launch {
            try {
                val ok = withContext(Dispatchers.IO) { writeBytes(source) }
                status = if (ok) {
                    "Saved ${source.name} to your phone."
                } else {
                    "Could not save the file."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                status = "Could not save the file."
            } finally {
                publishExportState()
            }
        }
    }

    fun shareExportToApps(context: Context, packageName: String? = null) {
        val current = uiState.value ?: return
        if (current.busy) return
        val path = exportedRelativePath ?: return
        val source = File(File(projectsDir, sessionId), path)
        if (!source.isFile) {
            status = "This export is missing. Export the take again."
            exportedRelativePath = null
            publishExportState()
            return
        }
        // Capture the artifact and MIME together. Sharing must never render a replacement.
        val mime = PublishExportPolicy.mimeFor(path)
        val sizeNotice = PublishExportPolicy.sizeNotice(source.length(), mime)
        uiState.value = current.copy(busy = true, status = "Opening share...")
        viewModelScope.launch {
            try {
                val fileName = source.name
                val isVideo = mime.startsWith("video/")
                val isZip = mime.contains("zip")
                // Android 10+ scoped MediaStore lets us save one public copy without
                // storage permission; Android 8-9 lack scoped MediaStore and share
                // directly through FileProvider so Share never fails or duplicates files.
                val mediaStoreUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    withContext(Dispatchers.IO) {
                        val resolver = context.contentResolver
                        val existing = cachedMediaStoreUri?.takeIf {
                            cachedMediaStorePath == path &&
                                runCatching { resolver.getType(it) }.getOrNull() != null
                        }
                        if (existing != null) {
                            existing
                        } else {
                            runCatching {
                                val relativeDir = when {
                                    isVideo -> Environment.DIRECTORY_MOVIES + "/" + AppStorage.PUBLIC_FOLDER
                                    isZip -> Environment.DIRECTORY_DOWNLOADS + "/" + AppStorage.PUBLIC_FOLDER
                                    else -> Environment.DIRECTORY_MUSIC + "/" + AppStorage.PUBLIC_FOLDER
                                }
                                val values = ContentValues().apply {
                                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                                    put(MediaStore.MediaColumns.TITLE, current.title)
                                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                                    put(MediaStore.MediaColumns.RELATIVE_PATH, relativeDir)
                                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                                }
                                val collection = when {
                                    isVideo -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                                    isZip -> MediaStore.Downloads.EXTERNAL_CONTENT_URI
                                    else -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                                }
                                val inserted = resolver.insert(collection, values) ?: return@runCatching null
                                try {
                                    val output = resolver.openOutputStream(inserted)
                                        ?: error("Could not open share destination")
                                    output.use { out ->
                                        source.inputStream().use { input -> input.copyTo(out) }
                                    }
                                    val ready = ContentValues().apply {
                                        put(MediaStore.MediaColumns.IS_PENDING, 0)
                                    }
                                    check(resolver.update(inserted, ready, null, null) > 0)
                                    cachedMediaStorePath = path
                                    cachedMediaStoreUri = inserted
                                    inserted
                                } catch (failure: Exception) {
                                    runCatching { resolver.delete(inserted, null, null) }
                                    throw failure
                                }
                            }.getOrNull()
                        }
                    }
                } else {
                    null
                }
                val uri = mediaStoreUri ?: LocalTakeShare.fileProviderUri(context, source)
                if (uri != null) {
                    PreferredShare.open(
                        context = context,
                        uri = uri,
                        mime = mime,
                        title = current.title,
                        packageName = packageName,
                    )
                    val savedToPublic = mediaStoreUri != null
                    val folderName = if (isVideo) "Movies/SwaraLab" else if (isZip) "Downloads/SwaraLab" else "Music/SwaraLab"
                    status = when {
                        savedToPublic && packageName != null -> "Saved to $folderName and opened that app."
                        savedToPublic -> "Saved to $folderName. WhatsApp, Instagram, and YouTube sit first if they are on this phone."
                        packageName != null -> "Opened that app to share this take."
                        else -> "Share sheet opened. Tap Save to keep a separate copy in a folder on this phone."
                    } + (sizeNotice?.let { " $it" } ?: "")
                } else {
                    status = "Use Save to phone to pick a folder on this device."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                status = "Could not open the sharing app. Your export is unchanged; try Share or Save."
            } finally {
                publishExportState()
            }
        }
    }

    fun stopAudioOnExit() {
        stopPreview()
    }

    override fun onCleared() {
        stopPreview()
        super.onCleared()
    }

    private fun refresh() {
        viewModelScope.launch {
            val document = loadSession(sessionId) ?: return@launch
            val publish = document.publish
            val safeTitle = document.title
                .lowercase()
                .replace(Regex("[^a-z0-9]+"), "-")
                .trim('-')
                .ifBlank { "song" }
            var voiceIndex = 0
            val trackRows = document.tracks
                .filter { it.role != TrackRole.BACKING || it.clips.isNotEmpty() }
                .map { track ->
                    val label = if (track.role == TrackRole.BACKING) {
                        "Backing music"
                    } else {
                        voiceIndex += 1
                        if (voiceIndex == 1) "Part 1 · Lead vocal" else track.name
                    }
                    TrackMixRowUi(
                        id = track.id,
                        label = label,
                        clipCount = track.clips.size,
                        gainDb = track.gainDb,
                        mute = track.mute,
                        solo = track.solo,
                        pan = track.pan,
                        isBacking = track.role == TrackRole.BACKING,
                    )
                }
            val maxDurMs = document.tracks
                .flatMap { it.clips }
                .maxOfOrNull { it.timelineStartMs + it.durationMs }
                ?.coerceAtLeast(15_000L)
                ?: 180_000L
            val totalSec = ((maxDurMs + 999L) / 1000L).toInt().coerceAtLeast(15)
            uiState.value = PublishUi(
                title = document.title,
                target = publish.target,
                tracks = trackRows,
                chain = document.chain,
                syncOffsetMs = document.latency.compensationMs.toFloat(),
                exportedRelativePath = exportedRelativePath,
                exportedFileName = exportedRelativePath?.substringAfterLast('/')
                    ?: "$safeTitle-${publish.target.name.lowercase()}.wav",
                exportedMime = exportedMime,
                status = status,
                busy = false,
                previewDry = uiState.value?.previewDry ?: false,
                keyName = document.musical.keyName ?: "C",
                stems = uiState.value?.stems ?: StemSelection(),
                clipDurationSec = uiState.value?.clipDurationSec ?: 0,
                clipStartSec = uiState.value?.clipStartSec ?: 0,
                totalDurationSec = totalSec,
                vocalPath = document.tracks
                    .filter { it.role != TrackRole.BACKING }
                    .flatMap { it.clips }
                    .let { clips -> clips.firstOrNull { it.preferred } ?: clips.lastOrNull() }
                    ?.sourceRelativePath,
                vocalStartMs = document.tracks
                    .filter { it.role != TrackRole.BACKING }
                    .flatMap { it.clips }
                    .let { clips -> clips.firstOrNull { it.preferred } ?: clips.lastOrNull() }
                    ?.sourceInMs ?: 0L,
                vocalDurationMs = document.tracks
                    .filter { it.role != TrackRole.BACKING }
                    .flatMap { it.clips }
                    .let { clips -> clips.firstOrNull { it.preferred } ?: clips.lastOrNull() }
                    ?.durationMs ?: 0L,
                backingPath = document.tracks.firstOrNull { it.role == TrackRole.BACKING }
                    ?.clips?.lastOrNull()?.sourceRelativePath,
                hasCameraVideo = document.tracks
                    .filter { it.role != TrackRole.BACKING }
                    .flatMap { it.clips }
                    .mapNotNull { it.videoRelativePath }
                    .any { File(projectsDir, "$sessionId/$it").isFile } ||
                    File(projectsDir, "$sessionId/${SessionLayout.VIDEO}").listFiles()
                        ?.any { it.isFile && it.extension.equals("mp4", ignoreCase = true) } == true,
            )
        }
    }

    companion object {
        fun factory(
            sessionId: String,
            projectsDir: File,
            loadSession: LoadSession,
            updatePublish: UpdatePublishSettings,
            updateTrackMix: UpdateTrackMix,
            updateVocalChain: UpdateVocalChain,
            updateVocalSyncOffset: UpdateVocalSyncOffset,
            render: RenderEngine,
            audio: AudioEngine,
            invitePack: InvitePack,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                PublishViewModel(
                    sessionId = sessionId,
                    projectsDir = projectsDir,
                    loadSession = loadSession,
                    updatePublish = updatePublish,
                    updateTrackMix = updateTrackMix,
                    updateVocalChain = updateVocalChain,
                    updateVocalSyncOffset = updateVocalSyncOffset,
                    render = render,
                    audio = audio,
                    invitePack = invitePack,
                )
            }
        }
    }
}

@Composable
fun PublishRoute(
    sessionId: String,
    projectsDir: File,
    loadSession: LoadSession,
    updatePublish: UpdatePublishSettings,
    updateTrackMix: UpdateTrackMix,
    updateVocalChain: UpdateVocalChain,
    updateVocalSyncOffset: UpdateVocalSyncOffset,
    render: RenderEngine,
    audio: AudioEngine,
    invitePack: InvitePack,
    onBack: () -> Unit,
    onExportReady: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val viewModel: PublishViewModel = viewModel(
        factory = PublishViewModel.factory(
            sessionId = sessionId,
            projectsDir = projectsDir,
            loadSession = loadSession,
            updatePublish = updatePublish,
            updateTrackMix = updateTrackMix,
            updateVocalChain = updateVocalChain,
            updateVocalSyncOffset = updateVocalSyncOffset,
            render = render,
            audio = audio,
            invitePack = invitePack,
        ),
    )
    val ui by viewModel.ui.collectAsState()
    val audioState by viewModel.audio.state.collectAsState()
    val state = ui ?: return
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(state.busy) {
        view.keepScreenOn = state.busy
        onDispose { view.keepScreenOn = false }
    }

    LaunchedEffect(state.exportedRelativePath) {
        if (state.exportedRelativePath != null) onExportReady()
    }

    DisposableEffect(viewModel, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && !MediaPermissions.isChangingConfigurations(context)) {
                viewModel.stopAudioOnExit()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (!MediaPermissions.isChangingConfigurations(context)) {
                viewModel.stopAudioOnExit()
            }
        }
    }

    val saveFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(state.exportedMime.ifBlank { "*/*" }),
    ) { uri ->
        if (uri != null) {
            viewModel.copyExportToUri { source ->
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        source.inputStream().use { input -> input.copyTo(out) }
                    } != null
                }.getOrDefault(false)
            }
        }
    }

    val copy = LocalAppCopy.current
    BoothCanvas(intensity = 0.5f, modifier = modifier) {
    Column(Modifier.fillMaxSize()) {
    Column(
        Modifier
            .weight(1f)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        TextButton(onClick = onBack) { Text("Back to stage") }
        PageHero(
            title = copy.mixSave,
            body = "1 Balance · 2 Hear · 3 Pick format · 4 Export. Use the bottom bar to hear dry or mix before you share.",
            accent = SwaraColors.Teal,
        )
        MixDeskSections(
            state = state,
            viewModel = viewModel,
            audioState = audioState,
            copy = copy,
            context = context,
            onSaveFile = { name -> saveFileLauncher.launch(name) },
        )
    }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
            color = SwaraColors.Card,
            tonalElevation = 4.dp,
            shadowElevation = 6.dp,
            border = BorderStroke(1.dp, SwaraColors.Teal),
        ) {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilterChip(
                        selected = state.previewDry,
                        onClick = { viewModel.setPreviewDry(true) },
                        label = { Text("Dry") },
                    )
                    FilterChip(
                        selected = !state.previewDry,
                        onClick = { viewModel.setPreviewDry(false) },
                        label = { Text("Mix") },
                    )
                    OutlinedButton(
                        onClick = viewModel::togglePreviewPlayback,
                        enabled = !state.busy,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            when {
                                state.previewLoading || audioState.playingRelativePath != null -> copy.stop
                                state.previewDry -> "Hear dry"
                                else -> "Hear mix"
                            },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { viewModel.shareThisTake(context) },
                    enabled = !state.busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Share this take")
                }
                val intendedMime = PublishExportPolicy.intendedMime(state)
                val installed = remember(context, intendedMime) {
                    PreferredShare.installed(context, intendedMime)
                }
                if (installed.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        installed.forEach { target ->
                            OutlinedButton(
                                onClick = { viewModel.shareThisTake(context, target.packageName) },
                                enabled = !state.busy,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(target.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = if (state.busy) {
                        state.status ?: "Preparing this take..."
                    } else if (installed.isEmpty()) {
                        "Ready for ${state.target.label()}. Share opens the apps on this phone."
                    } else {
                        "WhatsApp, Instagram, and YouTube first if they can take this file."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = SwaraColors.Muted,
                )
            }
        }
    }
    }
}

@Composable
internal fun EffectSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = label, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = valueText,
                style = MaterialTheme.typography.bodyMedium,
                color = SwaraColors.Muted,
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
        )
    }
}

internal fun PublishTarget.label(): String = when (this) {
    PublishTarget.MASTER -> "Full studio master"
    PublishTarget.REELS -> "Reels"
    PublishTarget.SHORTS -> "Shorts"
    PublishTarget.WHATSAPP -> "WhatsApp"
    PublishTarget.SQUARE -> "Square"
    PublishTarget.LANDSCAPE -> "Wide"
}

internal fun shareCopy(target: PublishTarget): String = when (target) {
    PublishTarget.REELS -> "Vertical 9:16. Hot −11 LUFS, ceiling −0.3 dBTP. Hear as Reels — louder than Master."
    PublishTarget.SHORTS -> "Vertical 9:16. Hot −11 LUFS, ceiling −0.3 dBTP. Hear as Shorts before you share."
    PublishTarget.WHATSAPP -> "Compact AAC (−16 LUFS, −2.5 dBTP). Use a shorter clip if the receiving app's size limit is exceeded."
    PublishTarget.SQUARE -> "Square 1:1. About −13 LUFS, ceiling −0.8 dBTP."
    PublishTarget.LANDSCAPE -> "Wide 16:9. About −13 LUFS, ceiling −0.8 dBTP."
    PublishTarget.MASTER -> "Full vocal + backing WAV at −14 LUFS, ceiling −1 dBTP. Quieter and cleaner than Reels."
}
