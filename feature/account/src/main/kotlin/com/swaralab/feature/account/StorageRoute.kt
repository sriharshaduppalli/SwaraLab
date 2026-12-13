package com.swaralab.feature.account

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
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

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            val listed = listSessions()
            val used = withContext(Dispatchers.IO) { storage.getTotalUsedMb() }
            uiState.value = StorageUi(usedMb = used, recordings = listed)
        }
    }

    fun deleteRecording(id: String) {
        viewModelScope.launch {
            deleteSession(id)
            refresh()
        }
    }

    fun clearCache(androidCache: File) {
        viewModelScope.launch(Dispatchers.IO) {
            androidCache.walkTopDown().forEach { file ->
                if (file.isFile) file.delete()
            }
            if (projectsDir.isDirectory) {
                projectsDir.listFiles().orEmpty().forEach { session ->
                    File(session, SessionLayout.EXPORTS).listFiles().orEmpty().forEach { file ->
                        val invite = file.name.contains("invite", ignoreCase = true) ||
                            file.extension.equals("swaralab", ignoreCase = true) ||
                            file.name.endsWith(".swaralab.zip", ignoreCase = true)
                        if (file.isFile && !invite) file.delete()
                    }
                }
            }
            refresh()
        }
    }

    private val noticeState = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = noticeState.asStateFlow()

    /** Zip every session into the SAF-chosen destination. `open` may return null if the user cancelled. */
    fun backupTo(open: () -> OutputStream?, onDone: (Boolean) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val stream = open()
            if (stream == null) {
                withContext(Dispatchers.Main) { onDone(false) }
                return@launch
            }
            val result = runCatching {
                stream.use { SessionBackup.createZip(projectsDir, it) }
            }
            withContext(Dispatchers.Main) {
                result.fold(
                    onSuccess = { r ->
                        noticeState.value = "Backed up ${r.sessions} songs · ${r.files} files · ${r.bytes / (1024L * 1024L)} MB"
                        refresh()
                        onDone(true)
                    },
                    onFailure = {
                        noticeState.value = "Backup failed: ${it.message ?: "could not write the file"}"
                        onDone(false)
                    },
                )
            }
        }
    }

    /** Restore sessions from a SAF-chosen backup zip into the projects directory (merge, never delete). */
    fun restoreFrom(open: () -> InputStream?, onDone: (Boolean) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val stream = open()
            if (stream == null) {
                withContext(Dispatchers.Main) { onDone(false) }
                return@launch
            }
            val result = runCatching {
                stream.use { SessionBackup.restoreZip(it, projectsDir) }
            }
            withContext(Dispatchers.Main) {
                result.fold(
                    onSuccess = { r ->
                        noticeState.value = if (r.files == 0) {
                            "Nothing restorable found in that file."
                        } else {
                            "Restored ${r.sessions} songs · ${r.files} files"
                        }
                        refresh()
                        onDone(true)
                    },
                    onFailure = {
                        noticeState.value = "Restore failed: ${it.message ?: "could not read that file"}"
                        onDone(false)
                    },
                )
            }
        }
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
    val context = LocalContext.current
    val backupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        viewModel.backupTo(
            open = {
                runCatching { context.contentResolver.openOutputStream(uri) }.getOrNull()
            },
            onDone = { },
        )
    }
    val restoreLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        viewModel.restoreFrom(
            open = {
                runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
            },
            onDone = { },
        )
    }
    StorageScreen(
        totalUsedMb = state.usedMb,
        recordings = state.recordings,
        notice = notice,
        onDismissNotice = viewModel::clearNotice,
        onBackup = {
            val stamp = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
            backupLauncher.launch("swaralab-backup-$stamp.zip")
        },
        onRestore = { restoreLauncher.launch(arrayOf("application/zip", "application/octet-stream")) },
        onDelete = viewModel::deleteRecording,
        onClearCache = { viewModel.clearCache(context.cacheDir) },
        onBack = onBack,
        modifier = modifier,
    )
}
