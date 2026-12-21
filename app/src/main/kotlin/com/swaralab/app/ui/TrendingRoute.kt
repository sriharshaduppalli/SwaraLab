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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import com.swaralab.ui.EmptyState
import com.swaralab.ui.LocalAppCopy
import com.swaralab.ui.StatusMark
import com.swaralab.ui.PageHero
import com.swaralab.ui.SwaraColors
import java.io.File
import java.time.LocalDate
import java.util.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    modifier: Modifier = Modifier,
    favoriteIds: () -> Set<String> = { emptySet() },
    onToggleFavorite: (String) -> Unit = {},
    isActive: Boolean = true,
) {
    val context = LocalContext.current
    val copy = LocalAppCopy.current
    var preparingId by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableFloatStateOf(-1f) }
    var note by remember { mutableStateOf<String?>(null) }
    var languageFilter by remember { mutableStateOf("All") }
    var feedVersion by remember { mutableIntStateOf(0) }
    var refreshing by remember { mutableStateOf(false) }
    var previewId by remember { mutableStateOf<String?>(null) }
    var preparingPreviewId by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var favOnly by remember { mutableStateOf(false) }
    var favorites by remember { mutableStateOf(favoriteIds()) }
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val preview = remember(context, scope, lifecycleOwner) {
        TrendingPreviewPlayer(
            context,
            scope,
            onState = { id, preparing ->
                preparingPreviewId = id.takeIf { preparing }
                previewId = id.takeUnless { preparing }
            },
            onError = { note = it },
        )
    }

    LaunchedEffect(isActive) {
        if (!isActive) preview.stop()
    }

    DisposableEffect(preview, lifecycleOwner) {
        preview.attach()
        preview.setForeground(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> preview.setForeground(true)
                Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> preview.setForeground(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            preview.close()
        }
    }

    fun togglePreview(song: TrendingSong) {
        if (preparingId != null) return
        note = null
        preview.toggle(song)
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
            // Real open-license recordings first, then classic guides, then practice loops.
            .sortedWith(
                compareBy<TrendingSong> { if (it.isRemote) 0 else 1 }
                    .thenBy { if (it.classicId != null) 0 else 1 }
                    .thenBy { it.title },
            )
    }
    // Three picks rotate weekly so the tab feels alive without a backend.
    val hot = remember(feedVersion) {
        val weekSeed = LocalDate.now().dayOfYear / 7
        Random(weekSeed.toLong()).let { rng -> merged.shuffled(rng).take(3).toSet() }
    }

    fun sing(song: TrendingSong, instrumental: Boolean = false) {
        if (preparingId != null) return
        preview.stop()
        preparingId = song.id
        progress = if (song.isRemote) 0.02f else -1f
        note = null
        scope.launch {
            try {
                val sessionId = startSession(SessionKind.SONG, reuseRecentEmpty = false)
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
                    withContext(Dispatchers.Default) {
                        ensureActive()
                        try {
                            if (!TrendingLoops.render(song, outFile) || outFile.length() <= 44L) {
                                error("render failed")
                            }
                            ensureActive()
                        } catch (failure: Throwable) {
                            outFile.delete()
                            throw failure
                        }
                    }
                    durationMs = TrendingLoops.durationMs(song)
                }
                ensureActive()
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
                ensureActive()
                onOpen(sessionId)
            } catch (cancelled: CancellationException) {
                throw cancelled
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
                body = "Want a real song? Tap Hear original on vintage open-license tracks. Preview bed / Preview guide only play a SwaraLab synth bed (tanpura + scale) — not film or classical studio vocals.",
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
                    label = {
                        Text(
                            if (favOnly) "Favorites only" else "Favorites",
                            maxLines = 1,
                            softWrap = false,
                        )
                    },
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
                EmptyState(
                    title = when {
                        favOnly && favorites.isEmpty() -> "No favorites yet"
                        favOnly -> "Nothing in favorites matches"
                        query.isNotBlank() -> "No songs match"
                        else -> "No songs here"
                    },
                    message = when {
                        favOnly && favorites.isEmpty() ->
                            "Tap the heart on any song to keep it here. Favorites stay on this phone."
                        favOnly ->
                            "Clear search or language filters, or turn off Favorites only."
                        query.isNotBlank() || languageFilter != "All" ->
                            "Clear the search or pick another language filter."
                        else ->
                            "Practice loops will appear here. Pull to refresh when online for open-license recordings."
                    },
                    mark = StatusMark.SONG,
                    fillMax = false,
                    actionLabel = when {
                        favOnly -> "Show all songs"
                        query.isNotBlank() || languageFilter != "All" -> "Clear filters"
                        else -> null
                    },
                    onAction = when {
                        favOnly -> {{
                            favOnly = false
                            query = ""
                            languageFilter = "All"
                        }}
                        query.isNotBlank() || languageFilter != "All" -> {{
                            query = ""
                            languageFilter = "All"
                        }}
                        else -> null
                    },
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
                                add("${TrendingLoops.durationMs(song) / 1000}s")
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
                        text = when {
                            song.isRemote -> song.license
                            song.classicId != null -> "Public-domain composition · synthesized guide arrangement"
                            else -> "SwaraLab synthesized practice loop · free to sing & share"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (song.isRemote) SwaraColors.Rose else SwaraColors.Teal,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!song.isRemote) {
                        Text(
                            text = if (song.classicId != null) {
                                "Synth guide bed only — same sound in any player; not the original recording"
                            } else {
                                "Synth practice bed only — same sound in any player; not a studio song"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = SwaraColors.Muted,
                        )
                    }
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
                                    previewing -> "■ Stop"
                                    preparing -> "■ Cancel"
                                    // The line above already says it is a synth bed, not the original.
                                    song.isRemote -> "▶ Hear original"
                                    song.classicId != null -> "▶ Preview guide"
                                    else -> "▶ Preview bed"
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
