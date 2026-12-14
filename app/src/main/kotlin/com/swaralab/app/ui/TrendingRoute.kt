package com.swaralab.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.swaralab.domain.audio.TrendingLoops
import com.swaralab.domain.audio.TrendingSong
import com.swaralab.domain.command.SessionEdit
import com.swaralab.domain.layout.SessionLayout
import com.swaralab.domain.model.SessionKind
import com.swaralab.domain.port.RenderEngine
import com.swaralab.domain.usecase.ImportBackingTrack
import com.swaralab.domain.usecase.RenameSession
import com.swaralab.domain.usecase.StartSession
import com.swaralab.domain.usecase.UpdateLyrics
import com.swaralab.ui.BoothCanvas
import com.swaralab.ui.LocalAppCopy
import com.swaralab.ui.PageHero
import com.swaralab.ui.SwaraColors
import java.io.File
import java.time.LocalDate
import java.util.Random
import kotlinx.coroutines.launch

/**
 * Trending tab: sing-ready songs across Indian languages. Bundled loops are
 * SwaraLab originals synthesized on-device; entries fetched from the repo
 * manifest (`docs/trending.json`) are public-domain or Creative Commons
 * recordings only. Every row carries its license badge, and Sing pre-clears
 * rights because nothing from the commercial catalog ever enters this list.
 */
@Composable
fun TrendingRoute(
    startSession: StartSession,
    importBackingTrack: ImportBackingTrack,
    renameSession: RenameSession,
    updateLyrics: UpdateLyrics,
    render: RenderEngine,
    projectsDir: File,
    onOpen: (String) -> Unit,
    favoriteIds: () -> Set<String> = { emptySet() },
    onToggleFavorite: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val copy = LocalAppCopy.current
    var preparingId by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableFloatStateOf(-1f) }
    var note by remember { mutableStateOf<String?>(null) }
    var languageFilter by remember { mutableStateOf("All") }
    var feedVersion by remember { mutableStateOf(0) }
    var refreshing by remember { mutableStateOf(false) }
    var previewId by remember { mutableStateOf<String?>(null) }
    var preparingPreviewId by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var favOnly by remember { mutableStateOf(false) }
    var favorites by remember { mutableStateOf(favoriteIds()) }
    val preview = remember { android.media.MediaPlayer() }
    val scope = rememberCoroutineScope()

    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { runCatching { preview.release() } }
    }

    fun stopPreview() {
        runCatching { preview.setOnPreparedListener(null) }
        runCatching { preview.setOnErrorListener(null) }
        runCatching { preview.stop() }
        runCatching { preview.reset() }
        previewId = null
    }

    fun togglePreview(song: TrendingSong) {
        if (preparingId != null || preparingPreviewId != null) return
        if (previewId == song.id) {
            stopPreview()
            return
        }
        stopPreview()
        if (song.isRemote) {
            // Real recordings stream straight from their open-license source.
            val url = song.audioUrl ?: return
            previewId = song.id
            val started = runCatching {
                preview.reset()
                preview.setDataSource(url)
                preview.isLooping = true
                preview.setOnPreparedListener { player -> runCatching { player.start() } }
                preview.setOnErrorListener { _, what, extra ->
                    scope.launch {
                        note = "Could not stream this preview. Check your internet."
                        stopPreview()
                    }
                    true
                }
                preview.prepareAsync()
                true
            }.getOrDefault(false)
            if (!started) {
                stopPreview()
                note = "Could not stream this preview. Check your internet."
            }
            return
        }
        // Synth loops and classics render off the main thread so the tap
        // responds instantly; the cached WAV must match the current format.
        preparingPreviewId = song.id
        val cache = File(context.cacheDir, "trending-preview-v3-${song.id}.wav")
        scope.launch {
            val rendered = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                if (TrendingLoops.isPreviewCacheValid(cache)) true
                else {
                    runCatching { cache.delete() }
                    TrendingLoops.renderPreview(song, cache)
                }
            }
            if (preparingPreviewId != song.id) return@launch // user moved on
            preparingPreviewId = null
            if (!rendered) {
                note = "Preview could not be created on this device."
                return@launch
            }
            val started = runCatching {
                preview.reset()
                preview.setDataSource(cache.absolutePath)
                preview.isLooping = true
                preview.prepare()
                preview.start()
                true
            }.getOrDefault(false)
            if (started) {
                previewId = song.id
            } else {
                note = "Preview could not play on this device."
            }
        }
    }

    // Fetch the open-license manifest from the repo so new songs appear
    // without an app update; offline, the bundled catalog keeps the tab alive.
    LaunchedEffect(Unit) {
        refreshing = true
        TrendingFeed.refresh(context)
        feedVersion++
        refreshing = false
    }

    val merged = remember(feedVersion) {
        val synthIds = TrendingLoops.catalog.map { it.id }.toSet()
        TrendingLoops.catalog +
            TrendingFeed.cached(context).filter { it.audioUrl != null && it.id !in synthIds }
    }
    val languages = remember(feedVersion) {
        listOf("All") + merged.map { it.language }.distinct().sorted()
    }
    val filtered = remember(feedVersion, languageFilter, query, favOnly, favorites) {
        val q = query.trim()
        merged
            .filter { if (languageFilter == "All") true else it.language == languageFilter }
            .filter { if (favOnly) it.id in favorites else true }
            .filter {
                if (q.isEmpty()) true else it.title.contains(q, ignoreCase = true) ||
                    it.language.contains(q, ignoreCase = true)
            }
    }
    // Three picks rotate weekly so the tab feels alive without a backend.
    val hot = remember(feedVersion) {
        val weekSeed = LocalDate.now().dayOfYear / 7
        Random(weekSeed.toLong()).let { rng -> merged.shuffled(rng).take(3).toSet() }
    }

    fun sing(song: TrendingSong, instrumental: Boolean = false) {
        if (preparingId != null || preparingPreviewId != null) return
        preparingId = song.id
        stopPreview()
        progress = if (song.isRemote) 0.02f else -1f
        note = null
        scope.launch {
            try {
                val sessionId = startSession(SessionKind.SONG)
                val sessionFolder = File(projectsDir, sessionId)
                val relativePath: String
                val durationMs: Long
                if (song.isRemote) {
                    // Stream the open-license recording, then prepare the
                    // 48 kHz WAV the studio backing bed expects.
                    val raw = File(sessionFolder, SessionLayout.backingFile("trending-${song.id}-src"))
                    val downloaded = TrendingFeed.download(song.audioUrl!!, raw) { fraction ->
                        progress = fraction
                    }
                    if (!downloaded) error("download failed")
                    progress = 1f
                    val wavRelative = SessionLayout.backingFile("trending-${song.id}.wav")
                    val wav = File(sessionFolder, wavRelative)
                    durationMs = if (instrumental) {
                        // Vocal-cancel the original recording into a sing-along bed.
                        val result = render.writeInstrumental(raw, wav)
                        val ms = (result as? com.swaralab.domain.port.InstrumentalResult.Written)?.durationMs ?: 0L
                        if (ms <= 0L) error("instrumental failed")
                        ms
                    } else {
                        val ms = render.transcodeToWav48k(raw, wav)
                        if (ms <= 0L) error("transcode failed")
                        ms
                    }
                    raw.delete()
                    if (durationMs <= 0L) error("prepare failed")
                    relativePath = wavRelative
                } else {
                    relativePath = SessionLayout.backingFile("trending-${song.id}.wav")
                    val outFile = File(sessionFolder, relativePath)
                    if (!TrendingLoops.render(song, outFile) || outFile.length() <= 44L) {
                        error("render failed")
                    }
                    durationMs = TrendingLoops.durationMs(song)
                }
                val edit = importBackingTrack(
                    sessionId,
                    relativePath,
                    durationMs,
                    label = song.title,
                    rightsConfirmed = true,
                )
                if (edit !is SessionEdit.Applied) error("import rejected")
                // Public-domain classics ship their timed lyrics inline.
                val inlineLrc = TrendingLoops.lrcFor(song) ?: song.lyricsLrc
                if (inlineLrc != null) {
                    runCatching { updateLyrics(sessionId, inlineLrc) }
                }
                val lrcUrl = song.lyricsLrcUrl
                if (lrcUrl != null) {
                    runCatching {
                        val lrc = TrendingFeed.downloadText(lrcUrl)
                        if (lrc.isNotBlank()) updateLyrics(sessionId, lrc)
                    }
                }
                renameSession(sessionId, song.title)
                onOpen(sessionId)
            } catch (_: Throwable) {
                note = "Could not ready that song. Check your internet and tap Sing again."
            } finally {
                preparingId = null
                progress = -1f
            }
        }
    }

    BoothCanvas(intensity = 0.55f, modifier = modifier) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PageHero(
                title = copy.tabTrending,
                body = "Sing-ready songs across Indian languages. Every entry here is a SwaraLab original or public domain — no copyright worries, sing and share freely.",
                accent = SwaraColors.Rose,
            )
            if (refreshing) {
                Text(
                    text = "Checking for new open-license songs…",
                    style = MaterialTheme.typography.bodySmall,
                    color = SwaraColors.Muted,
                )
            }
            note?.let { message ->
                Text(text = message, style = MaterialTheme.typography.bodyMedium, color = SwaraColors.Clay)
            }
            androidx.compose.material3.OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                placeholder = { Text("Search songs or languages") },
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = favOnly,
                    onClick = { favOnly = !favOnly },
                    label = { Text(if (favOnly) "♥ Favorites" else "♡ Favorites", maxLines = 1, softWrap = false) },
                )
                languages.forEach { language ->
                    FilterChip(
                        selected = languageFilter == language,
                        onClick = { languageFilter = language },
                        label = {
                            Text(
                                language,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                softWrap = false,
                            )
                        },
                    )
                }
            }
            val hotList = filtered.filter { it in hot }
            if (hotList.isNotEmpty()) {
                Text(
                    text = "Hot this week",
                    style = MaterialTheme.typography.titleLarge,
                    color = SwaraColors.Ink,
                )
                hotList.forEach { song ->
                    SongCard(
                        song = song,
                        busy = preparingId == song.id,
                        progress = progress,
                        enabled = preparingId == null,
                        singLabel = copy.sing,
                        previewing = previewId == song.id,
                        preparing = preparingPreviewId == song.id,
                        favorite = song.id in favorites,
                        onFavorite = {
                            favorites = if (song.id in favorites) favorites - song.id else favorites + song.id
                            onToggleFavorite(song.id)
                        },
                        onPreview = { togglePreview(song) },
                        onInstrumental = { sing(song, instrumental = true) },
                        onSing = { sing(song) },
                    )
                }
                Text(
                    text = "All trending songs",
                    style = MaterialTheme.typography.titleLarge,
                    color = SwaraColors.Ink,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            val rest = filtered.filter { it !in hot }
            if (rest.isEmpty() && hotList.isEmpty()) {
                Text(
                    text = if (favOnly && favorites.isEmpty()) {
                        "No favorites yet. Tap the heart on any song to keep it here."
                    } else {
                        "No songs match. Clear the search or pick another filter."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = SwaraColors.Muted,
                )
            }
            rest.forEach { song ->
                SongCard(
                    song = song,
                    busy = preparingId == song.id,
                    progress = progress,
                    enabled = preparingId == null,
                    singLabel = copy.sing,
                    previewing = previewId == song.id,
                    preparing = preparingPreviewId == song.id,
                    favorite = song.id in favorites,
                    onFavorite = {
                        favorites = if (song.id in favorites) favorites - song.id else favorites + song.id
                        onToggleFavorite(song.id)
                    },
                    onPreview = { togglePreview(song) },
                    onInstrumental = { sing(song, instrumental = true) },
                    onSing = { sing(song) },
                )
            }
            Text(
                text = "Public-domain recordings arrive through the open manifest — new songs appear here automatically.",
                style = MaterialTheme.typography.bodySmall,
                color = SwaraColors.Muted,
            )
        }
    }
}

@Composable
private fun ColumnScope.SongCard(
    song: TrendingSong,
    busy: Boolean,
    progress: Float,
    enabled: Boolean,
    singLabel: String,
    previewing: Boolean = false,
    preparing: Boolean = false,
    favorite: Boolean = false,
    onFavorite: () -> Unit = {},
    onPreview: (() -> Unit)? = null,
    onInstrumental: (() -> Unit)? = null,
    onSing: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = SwaraColors.Card.copy(alpha = 0.9f),
        border = BorderStroke(1.dp, if (song.isRemote) SwaraColors.Rose.copy(alpha = 0.45f) else SwaraColors.Line),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = song.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = SwaraColors.Ink,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = if (favorite) "♥" else "♡",
                            style = MaterialTheme.typography.titleLarge,
                            color = if (favorite) SwaraColors.Rose else SwaraColors.Muted,
                            modifier = Modifier
                                .padding(start = 8.dp)
                                .clickable(enabled = enabled) { onFavorite() }
                                .padding(4.dp),
                        )
                    }
                    Text(
                        text = if (song.isRemote) {
                            // Real recordings: year + provenance instead of synth specs.
                            listOfNotNull(
                                song.year?.let { "$it" },
                                "original recording",
                                song.language,
                            ).joinToString(" · ")
                        } else {
                            buildList {
                                add("${song.raga} · ${song.tempoBpm} BPM · ${song.keyName}")
                                add("${TrendingLoops.durationMs(song) / 1000}s loop")
                                add(song.language)
                            }.joinToString(" · ")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = SwaraColors.Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = song.license,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (song.isRemote) SwaraColors.Rose else SwaraColors.Teal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (TrendingLoops.lrcFor(song) != null) {
                        Text(
                            text = "Lyrics included · word-paint karaoke",
                            style = MaterialTheme.typography.labelSmall,
                            color = SwaraColors.Gold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (onPreview != null) {
                        androidx.compose.material3.TextButton(
                            onClick = onPreview,
                            enabled = enabled,
                            modifier = Modifier.padding(top = 2.dp),
                        ) {
                            Text(
                                when {
                                    previewing -> "■ Stop preview"
                                    preparing -> "… preparing"
                                    song.isRemote -> "▶ Hear the recording"
                                    else -> "▶ Preview the loop"
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (onInstrumental != null && song.isRemote) {
                        androidx.compose.material3.TextButton(
                            onClick = onInstrumental,
                            enabled = enabled,
                            modifier = Modifier.padding(top = 2.dp),
                        ) {
                            Text(
                                "Try the instrumental version",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (song.isRemote && song.lyricsLrcUrl == null) {
                        Text(
                            text = "Tip: these vintage recordings have no lyric sheet — add words with Tap-Sync after Sing.",
                            style = MaterialTheme.typography.labelSmall,
                            color = SwaraColors.Muted,
                        )
                    }
                }
                Button(
                    onClick = onSing,
                    enabled = enabled,
                    modifier = Modifier.width(104.dp).height(44.dp),
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = SwaraColors.Ink,
                        )
                    } else {
                        Text(singLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (busy && progress >= 0f) {
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                    color = SwaraColors.Rose,
                    trackColor = SwaraColors.Line,
                )
            }
        }
    }
}
