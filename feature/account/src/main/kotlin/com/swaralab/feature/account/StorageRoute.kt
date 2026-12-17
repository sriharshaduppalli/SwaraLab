package com.swaralab.feature.account

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.swaralab.domain.backup.SessionBackup
import com.swaralab.domain.layout.SessionLayout
import com.swaralab.domain.port.SessionSummary
import com.swaralab.domain.usecase.DeleteSession
import com.swaralab.domain.usecase.ListSessions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

data class StorageUi(
    val usedMb: Long = 0L,
    val recordings: List<SessionSummary> = emptyList(),
)

class StorageViewModel(
    private val listSessions: ListSessions,
    private val deleteSession: DeleteSession,
    private val projectsDir: File,
) : ViewModel() {
    private val storage = StorageUseCase(projectsDir)
    private val uiState = MutableStateFlow(StorageUi())
    val ui: StateFlow<StorageUi> = uiState.asStateFlow()
    private val busyState = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = busyState.asStateFlow()
    private val noticeState = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = noticeState.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        runOperation("Loading storage") { null }
    }

    fun deleteRecording(id: String) {
        runOperation("Delete") {
            if (!SessionLayout.isSafeRelative(id) || '/' in id || '\\' in id) {
                throw IOException("The song has an invalid storage ID.")
            }
            deleteSession(id)
            if (File(projectsDir, id).exists()) throw IOException("The song could not be completely deleted.")
            "Song deleted."
        }
    }

    fun clearCache(androidCache: File) {
        runOperation("Clear cache") {
            androidCache.walkTopDown().onFail { _, error -> throw error }.forEach { file ->
                if (file.isFile && !file.delete()) throw IOException("Could not remove cached file ${file.name}.")
            }
            if (projectsDir.isDirectory) {
                val sessions = projectsDir.listFiles() ?: throw IOException("Could not list songs.")
                sessions.filter { it.isDirectory }.forEach { session ->
                    val exports = File(session, SessionLayout.EXPORTS)
                    val files = if (!exports.exists()) emptyArray() else
                        exports.listFiles() ?: throw IOException("Could not list exports for ${session.name}.")
                    files.forEach { file ->
                        val invite = file.name.contains("invite", ignoreCase = true) ||
                            file.extension.equals("swaralab", ignoreCase = true) ||
                            file.name.endsWith(".swaralab.zip", ignoreCase = true)
                        if (file.isFile && !invite && !file.delete()) {
                            throw IOException("Could not remove export ${file.name}.")
                        }
                    }
                }
            }
            "Cache cleared. Takes and invites were kept."
        }
    }

    /** A null stream after choosing a URI is an open failure, not picker cancellation. */
    fun backupTo(open: () -> OutputStream?, onDone: (Boolean) -> Unit) {
        runOperation("Backup", onDone) {
            val stream = open() ?: throw IOException("Could not open the selected destination for writing.")
            val result = stream.use { SessionBackup.createZip(projectsDir, it) }
            "Backed up ${result.sessions} songs · ${result.files} files · ${result.bytes / (1024L * 1024L)} MB"
        }
    }

    /** Restore whole new sessions; existing IDs are skipped without changing any of their files. */
    fun restoreFrom(open: () -> InputStream?, onDone: (Boolean) -> Unit) {
        runOperation("Restore", onDone) {
            val stream = open() ?: throw IOException("Could not open the selected backup for reading.")
            val result = stream.use { SessionBackup.restoreZip(it, projectsDir) }
            when {
                result.skipped > 0 ->
                    "Restored ${result.sessions} songs · ${result.files} files. " +
                        "Skipped ${result.skipped} existing songs; their files were unchanged."
                result.sessions == 0 -> "This valid backup contains no songs."
                else -> "Restored ${result.sessions} songs · ${result.files} files"
            }
        }
    }

    private fun runOperation(
        label: String,
        onDone: (Boolean) -> Unit = {},
        operation: suspend () -> String?,
    ) {
        // Acquire before launching so even two clicks in the same frame cannot race.
        if (!busyState.compareAndSet(false, true)) {
            noticeState.value = "Another storage operation is in progress. Please wait."
            onDone(false)
            return
        }
        noticeState.value = null
        viewModelScope.launch {
            var succeeded = false
            try {
                val message = withContext(Dispatchers.IO) { operation() }
                noticeState.value = message
                succeeded = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                noticeState.value = "$label failed: ${error.message ?: "storage could not be accessed"}"
            } finally {
                try {
                    // Refresh even after a partial IO failure so the visible list is not stale.
                    uiState.value = withContext(Dispatchers.IO) {
                        StorageUi(usedMb = storage.getTotalUsedMb(), recordings = listSessions())
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    noticeState.value = listOfNotNull(
                        noticeState.value,
                        "Could not refresh storage: ${error.message ?: "please reopen this screen"}",
                    ).joinToString(" ")
                    succeeded = false
                } finally {
                    busyState.value = false
                }
            }
            onDone(succeeded)
        }
    }

    fun pickerFailed(error: Exception) {
        noticeState.value = "Could not open the file picker: ${error.message ?: "please try again"}"
    }

    fun clearNotice() {
        noticeState.value = null
    }

    companion object {
        fun factory(
            listSessions: ListSessions,
            deleteSession: DeleteSession,
            projectsDir: File,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { StorageViewModel(listSessions, deleteSession, projectsDir) }
        }
    }
}

@Composable
fun StorageRoute(
    listSessions: ListSessions,
    deleteSession: DeleteSession,
    projectsDir: File,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel: StorageViewModel = viewModel(
        factory = StorageViewModel.factory(listSessions, deleteSession, projectsDir),
    )
    val state by viewModel.ui.collectAsState()
    val notice by viewModel.notice.collectAsState()
    val busy by viewModel.busy.collectAsState()
    var picking by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val backupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        picking = false
        if (uri == null) return@rememberLauncherForActivityResult
        viewModel.backupTo(
            open = { context.contentResolver.openOutputStream(uri, "wt") },
            onDone = { },
        )
    }
    val restoreLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        picking = false
        if (uri == null) return@rememberLauncherForActivityResult
        viewModel.restoreFrom(
            open = { context.contentResolver.openInputStream(uri) },
            onDone = { },
        )
    }
    StorageScreen(
        totalUsedMb = state.usedMb,
        recordings = state.recordings,
        notice = notice,
        busy = busy || picking,
        onDismissNotice = viewModel::clearNotice,
        onBackup = {
            if (!busy && !picking) {
                picking = true
                try {
                    val stamp = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
                    backupLauncher.launch("swaralab-backup-$stamp.zip")
                } catch (error: Exception) {
                    picking = false
                    viewModel.pickerFailed(error)
                }
            }
        },
        onRestore = {
            if (!busy && !picking) {
                picking = true
                try {
                    restoreLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
                } catch (error: Exception) {
                    picking = false
                    viewModel.pickerFailed(error)
                }
            }
        },
        onDelete = { if (!picking) viewModel.deleteRecording(it) },
        onClearCache = { if (!picking) viewModel.clearCache(context.cacheDir) },
        onBack = onBack,
        modifier = modifier,
    )
}
