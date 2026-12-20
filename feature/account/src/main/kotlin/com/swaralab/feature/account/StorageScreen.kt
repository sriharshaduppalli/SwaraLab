package com.swaralab.feature.account

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.swaralab.domain.port.SessionSummary
import com.swaralab.ui.BoothCanvas
import com.swaralab.ui.GlassTrackCard
import com.swaralab.ui.LocalAppCopy
import com.swaralab.ui.SwaraColors
import java.io.File
import java.io.IOException

@Composable
fun StorageScreen(
    totalUsedMb: Long,
    recordings: List<SessionSummary>,
    modifier: Modifier = Modifier,
    notice: String? = null,
    onDismissNotice: () -> Unit = {},
    onBackup: () -> Unit = {},
    onRestore: () -> Unit = {},
    onDelete: (String) -> Unit,
    onClearCache: () -> Unit,
    onBack: () -> Unit,
    busy: Boolean = false,
) {
    val copy = LocalAppCopy.current
    BackHandler(onBack = onBack)
    BoothCanvas(intensity = 0.45f, modifier = modifier) {
        LazyColumn(
            Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Column {
                    TextButton(onClick = onBack, modifier = Modifier.align(Alignment.Start)) {
                        Text(copy.back)
                    }
                    Text(copy.storage, style = MaterialTheme.typography.headlineSmall, color = SwaraColors.Ink)
                    Text(
                        text = "${copy.usedStorage}: $totalUsedMb MB",
                        style = MaterialTheme.typography.titleMedium,
                        color = SwaraColors.Teal,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                    Button(onClick = onClearCache, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text(copy.clearCache)
                    }
                    Text(
                        "Takes stay. Mix exports and Android cache go.",
                        style = MaterialTheme.typography.bodySmall,
                        color = SwaraColors.Muted,
                        modifier = Modifier.padding(top = 8.dp, bottom = 16.dp),
                    )
                    Text(
                        "Keep your songs safe",
                        style = MaterialTheme.typography.titleMedium,
                        color = SwaraColors.Ink,
                    )
                    Text(
                        "One zip with every song, take and mix on this phone. Restore adds only new songs. " +
                            "Songs already on this phone are skipped entirely, keeping their takes and settings unchanged.",
                        style = MaterialTheme.typography.bodySmall,
                        color = SwaraColors.Muted,
                        modifier = Modifier.padding(top = 4.dp, bottom = 10.dp),
                    )
                    Button(onClick = onBackup, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text("Back up all my songs")
                    }
                    OutlinedButton(
                        onClick = onRestore,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    ) {
                        Text("Restore from a backup")
                    }
                    if (busy) {
                        Text(
                            "Storage operation in progress. Please wait…",
                            color = SwaraColors.Teal,
                            modifier = Modifier.padding(top = 10.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    if (notice != null) {
                        Row(
                            Modifier.fillMaxWidth().padding(top = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                notice,
                                style = MaterialTheme.typography.bodySmall,
                                color = SwaraColors.Teal,
                                modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                            )
                            TextButton(onClick = onDismissNotice) { Text("Dismiss") }
                        }
                    }
                }
            }
            items(recordings, key = { it.id }) { rec ->
                GlassTrackCard(
                    title = rec.title.ifBlank { "Untitled" },
                    detail = "${rec.takeCount} ${copy.takes}",
                    onClick = { },
                    actionLabel = if (busy) null else copy.delete,
                    onAction = if (busy) null else ({ onDelete(rec.id) }),
                    trailing = if (busy) "Please wait" else null,
                )
            }
        }
    }
}

class StorageUseCase(
    private val projectsDir: File,
) {
    fun getTotalUsedMb(): Long {
        if (!projectsDir.exists()) return 0L
        if (!projectsDir.isDirectory) throw IOException("The projects location is not a directory.")
        val bytes = projectsDir.walkTopDown().onFail { _, error -> throw error }
            .filter { it.isFile }.sumOf { it.length() }
        return bytes / (1024L * 1024L)
    }
}
