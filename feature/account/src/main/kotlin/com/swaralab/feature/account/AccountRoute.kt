package com.swaralab.feature.account

import com.swaralab.domain.layout.AppStorage
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.swaralab.domain.config.AppConfig
import com.swaralab.domain.layout.SessionLayout
import com.swaralab.domain.model.Account
import com.swaralab.domain.model.SessionKind
import com.swaralab.domain.port.BoothEvent
import com.swaralab.domain.port.BoothProfile
import com.swaralab.domain.port.SessionSummary
import com.swaralab.domain.port.TakeCatalog
import com.swaralab.domain.usecase.AccountReject
import com.swaralab.domain.usecase.AccountResult
import com.swaralab.domain.usecase.CurrentAccount
import com.swaralab.domain.usecase.DeleteSession
import com.swaralab.domain.usecase.ListSessions
import com.swaralab.domain.usecase.RegisterAccount
import com.swaralab.domain.usecase.SignIn
import com.swaralab.domain.usecase.SignOut
import com.swaralab.domain.port.InvitePack
import com.swaralab.ui.AppLanguage
import com.swaralab.ui.EmptyState
import com.swaralab.ui.LocalAppCopy
import com.swaralab.ui.LocalTakeShare
import com.swaralab.ui.StatusMark
import com.swaralab.ui.PageHero
import com.swaralab.ui.SwaraColors
import com.swaralab.ui.SwaraThemeId
import com.swaralab.ui.ThemeSwatchGrid
import com.swaralab.ui.BoothCanvas
import com.swaralab.ui.GlassSurface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

enum class AccountMode {
    REGISTER,
    SIGN_IN,
}

enum class YouPageTab {
    TAKES,
    DUETS,
    STUDIO,
}

data class BoothStats(
    val songs: Int = 0,
    val takes: Int = 0,
    val inTunePercent: Int = 0,
    val kept: Int = 0,
    val sessions: List<SessionSummary> = emptyList(),
    val invites: List<String> = emptyList(),
    val events: List<BoothEvent> = emptyList(),
    val unread: Int = 0,
    val singerName: String = "",
    val singerBio: String = "",
)

data class AccountForm(
    val mode: AccountMode = AccountMode.REGISTER,
    val name: String = "",
    val email: String = "",
    val password: String = "",
    val error: String? = null,
    val busy: Boolean = false,
    val signedIn: Account? = null,
)

class AccountViewModel(
    private val registerAccount: RegisterAccount,
    private val signIn: SignIn,
    private val signOutAccount: SignOut,
    private val currentAccount: CurrentAccount,
    private val listSessions: ListSessions,
    private val deleteSession: DeleteSession,
    private val invitePack: InvitePack,
    private val projectsDir: File,
    private val takeCatalog: TakeCatalog? = null,
    private val boothProfile: BoothProfile? = null,
) : ViewModel() {
    private val storage = StorageUseCase(projectsDir)
    private val formState = MutableStateFlow(AccountForm())
    val form: StateFlow<AccountForm> = formState.asStateFlow()
    private val statsState = MutableStateFlow(BoothStats())
    val stats: StateFlow<BoothStats> = statsState.asStateFlow()
    private val statusState = MutableStateFlow<String?>(null)
    val status: StateFlow<String?> = statusState.asStateFlow()
    private val noticeState = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = noticeState.asStateFlow()
    private val usedMbState = MutableStateFlow(0L)
    val usedMb: StateFlow<Long> = usedMbState.asStateFlow()

    init {
        viewModelScope.launch {
            formState.update { it.copy(signedIn = currentAccount()) }
            refreshBooth()
        }
    }

    fun refreshBooth() {
        viewModelScope.launch {
            val listed = listSessions()
            val packs = withContext(Dispatchers.IO) { listInvitePacks(projectsDir) }
            val events = mutableListOf<BoothEvent>()
            var kept = 0
            listed.forEach { session ->
                val takes = takeCatalog?.listTakes(session.id).orEmpty()
                kept += takes.count { it.favorite }
                takes.forEach { take ->
                    events += BoothEvent(
                        id = "take-${take.id}",
                        kind = "take",
                        body = session.title,
                        sessionId = session.id,
                        createdAt = take.createdAt,
                    )
                    if (take.favorite) {
                        events += BoothEvent(
                            id = "kept-${take.id}",
                            kind = "favorite",
                            body = session.title,
                            sessionId = session.id,
                            createdAt = take.createdAt,
                        )
                    }
                    take.notes.forEach { note ->
                        events += BoothEvent(
                            id = note.id,
                            kind = "note",
                            body = note.text,
                            sessionId = session.id,
                            createdAt = note.createdAt,
                        )
                    }
                }
            }
            events.sortByDescending { it.createdAt }
            val seen = boothProfile?.activitySeenAt() ?: 0L
            statsState.value = BoothStats(
                songs = listed.size,
                takes = listed.sumOf { it.takeCount },
                inTunePercent = listed.maxOfOrNull { it.lastPracticeScore } ?: 0,
                kept = kept,
                sessions = listed,
                invites = packs,
                events = events.take(50),
                unread = events.count { it.createdAt > seen },
                singerName = boothProfile?.displayName().orEmpty(),
                singerBio = boothProfile?.bio().orEmpty(),
            )
            usedMbState.value = withContext(Dispatchers.IO) { storage.getTotalUsedMb() }
        }
    }

    fun saveProfile(name: String, bio: String) {
        boothProfile?.setProfile(name, bio)
        refreshBooth()
    }

    fun markActivitySeen() {
        boothProfile?.markActivitySeen()
        refreshBooth()
    }

    fun deleteRecording(id: String) {
        viewModelScope.launch {
            deleteSession(id)
            refreshBooth()
        }
    }

    fun importInvite(copyToFile: (File) -> Boolean, onOpened: (String) -> Unit) {
        viewModelScope.launch {
            val imported = withContext(Dispatchers.IO) {
                val temp = Files.createTempFile("swaralab-invite", ".zip").toFile()
                try {
                    if (copyToFile(temp)) invitePack.importZip(temp) else null
                } finally {
                    temp.delete()
                }
            }
            if (imported != null) {
                statusState.value = "Invite · ${imported.title}"
                refreshBooth()
                onOpened(imported.id)
            } else {
                statusState.value = "That file is not a SwaraLab invite."
            }
        }
    }

    fun onName(value: String) = formState.update { it.copy(name = value, error = null) }

    fun onEmail(value: String) = formState.update { it.copy(email = value, error = null) }

    fun onPassword(value: String) = formState.update { it.copy(password = value, error = null) }

    fun switchMode() {
        formState.update {
            it.copy(
                mode = if (it.mode == AccountMode.REGISTER) AccountMode.SIGN_IN else AccountMode.REGISTER,
                password = "",
                error = null,
            )
        }
    }

    fun submit() {
        val current = formState.value
        if (current.busy || current.signedIn != null) return
        formState.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                val result = if (current.mode == AccountMode.REGISTER) {
                    registerAccount(current.name, current.email, current.password)
                } else {
                    signIn(current.email, current.password)
                }
                when (result) {
                    is AccountResult.Ready -> formState.update {
                        it.copy(busy = false, signedIn = result.account, password = "", error = null)
                    }
                    is AccountResult.Rejected -> formState.update {
                        it.copy(busy = false, error = result.reason.message())
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                formState.update {
                    it.copy(busy = false, error = "The account file on this phone could not be read.")
                }
            }
        }
    }

    fun clearMixCache(androidCache: File) {
        viewModelScope.launch(Dispatchers.IO) {
            var removed = 0
            androidCache.walkTopDown().forEach { file ->
                if (file.isFile && file.delete()) removed++
            }
            if (projectsDir.isDirectory) {
                projectsDir.listFiles().orEmpty().forEach { session ->
                    File(session, SessionLayout.EXPORTS).listFiles().orEmpty().forEach { file ->
                        val invite = AppStorage.isInviteFile(file.name)
                        if (file.isFile && !invite && file.delete()) removed++
                    }
                }
            }
            noticeState.value = "cleared:$removed"
        }
    }

    fun signOut() {
        if (formState.value.busy) return
        viewModelScope.launch {
            signOutAccount()
            formState.update {
                AccountForm(mode = AccountMode.SIGN_IN)
            }
        }
    }

    companion object {
        fun factory(
            registerAccount: RegisterAccount,
            signIn: SignIn,
            signOut: SignOut,
            currentAccount: CurrentAccount,
            listSessions: ListSessions,
            deleteSession: DeleteSession,
            invitePack: InvitePack,
            projectsDir: File,
            takeCatalog: TakeCatalog? = null,
            boothProfile: BoothProfile? = null,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                AccountViewModel(
                    registerAccount,
                    signIn,
                    signOutAccount = signOut,
                    currentAccount,
                    listSessions,
                    deleteSession,
                    invitePack,
                    projectsDir,
                    takeCatalog,
                    boothProfile,
                )
            }
        }
    }
}

private fun AccountReject.message(): String = when (this) {
    AccountReject.EMAIL_INVALID -> "Enter a valid email address."
    AccountReject.PASSWORD_TOO_SHORT -> "Use at least 8 characters."
    AccountReject.NAME_MISSING -> "Enter the name you sing under."
    AccountReject.EMAIL_TAKEN -> "That email is already registered on this phone."
    AccountReject.UNKNOWN_EMAIL -> "No account on this phone uses that email."
    AccountReject.WRONG_PASSWORD -> "That password does not match."
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AccountRoute(
    registerAccount: RegisterAccount,
    signIn: SignIn,
    signOut: SignOut,
    currentAccount: CurrentAccount,
    listSessions: ListSessions,
    deleteSession: DeleteSession,
    invitePack: InvitePack,
    projectsDir: File,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
    onListen: (String) -> Unit = {},
    onStorage: () -> Unit = {},
    onReplayOnboarding: () -> Unit = {},
    takeCatalog: TakeCatalog? = null,
    boothProfile: BoothProfile? = null,
    gymProgressProvider: (() -> com.swaralab.domain.learn.GymProgress?)? = null,
    appLanguage: AppLanguage,
    onAppLanguage: (AppLanguage) -> Unit,
    themeId: SwaraThemeId,
    onTheme: (SwaraThemeId) -> Unit,
) {
    val viewModel: AccountViewModel = viewModel(
        factory = AccountViewModel.factory(
            registerAccount,
            signIn,
            signOut,
            currentAccount,
            listSessions,
            deleteSession,
            invitePack,
            projectsDir,
            takeCatalog,
            boothProfile,
        ),
    )
    val form by viewModel.form.collectAsState()
    val booth by viewModel.stats.collectAsState()
    val inviteStatus by viewModel.status.collectAsState()
    val notice by viewModel.notice.collectAsState()
    val usedMb by viewModel.usedMb.collectAsState()
    var aboutOpen by remember { mutableStateOf(false) }
    var privacyOpen by remember { mutableStateOf(false) }
    var licensesOpen by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<SessionSummary?>(null) }
    var accountExpanded by remember { mutableStateOf(false) }
    val signedIn = form.signedIn
    val copy = LocalAppCopy.current
    var page by remember { mutableStateOf(YouPageTab.TAKES) }
    var setFilter by remember { mutableStateOf<SessionKind?>(null) }
    var showActivity by remember { mutableStateOf(false) }
    var showEdit by remember { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refreshBooth()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val context = LocalContext.current
    val inviteLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            viewModel.importInvite(
                copyToFile = { dest ->
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            dest.outputStream().use { output -> input.copyTo(output) }
                        } != null
                    }.getOrDefault(false)
                },
                onOpened = onOpen,
            )
        }
    }

    BoothCanvas(intensity = 0.5f, modifier = modifier) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val singerName = booth.singerName.ifBlank { signedIn?.displayName ?: copy.singerOnPhone }
        if (showActivity) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { showActivity = false }) { Text(copy.back) }
                TextButton(onClick = viewModel::markActivitySeen) { Text(copy.markAllRead) }
            }
            Text(copy.boothActivity, style = MaterialTheme.typography.headlineLarge, color = SwaraColors.Ink)
            if (booth.events.isEmpty()) {
                EmptyState(
                    title = copy.noActivity,
                    message = copy.noActivityBody,
                    mark = StatusMark.MIC,
                    fillMax = false,
                )
            } else {
                booth.events.forEach { event ->
                    val unread = event.createdAt > (boothProfile?.activitySeenAt() ?: 0L)
                    GlassSurface(
                        onClick = {
                            onListen(event.sessionId)
                        },
                        modifier = Modifier.fillMaxWidth(),
                        selected = unread,
                    ) {
                        Row(
                            Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                when (event.kind) {
                                    "favorite" -> "♥"
                                    "note" -> "✎"
                                    else -> "♪"
                                },
                                color = SwaraColors.Teal,
                                modifier = Modifier.width(28.dp),
                            )
                            Column(Modifier.weight(1f)) {
                                Text(event.body, style = MaterialTheme.typography.bodyLarge, color = SwaraColors.Ink)
                                Text(
                                    formatBoothTime(event.createdAt),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = SwaraColors.Muted,
                                )
                            }
                            if (unread) {
                                Box(
                                    Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(SwaraColors.Teal),
                                )
                            }
                        }
                    }
                }
            }
        } else {
        SingerHeader(
            name = singerName,
            bio = booth.singerBio.ifBlank { copy.singerLine },
            songs = booth.songs,
            takes = booth.takes,
            kept = booth.kept,
            inTunePercent = booth.inTunePercent,
            unread = booth.unread,
            gymStreak = gymProgressProvider?.invoke()?.streakDays ?: 0,
            onEdit = { showEdit = true },
            onActivity = { showActivity = true },
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            YouPageTab.entries.forEach { tab ->
                FilterChip(
                    selected = page == tab,
                    onClick = { page = tab },
                    label = {
                        Text(
                            when (tab) {
                                YouPageTab.TAKES -> copy.takes
                                YouPageTab.DUETS -> copy.duets
                                YouPageTab.STUDIO -> copy.settings
                            },
                        )
                    },
                )
            }
        }
        when (page) {
            YouPageTab.TAKES -> {
                gymProgressProvider?.invoke()?.takeIf { it.hasAnyActivity }?.let { gym ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = SwaraColors.Card,
                        border = BorderStroke(1.dp, SwaraColors.Line),
                    ) {
                        Column(
                            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(text = "Voice Gym", style = MaterialTheme.typography.titleMedium, color = SwaraColors.Ink)
                            Text(
                                text = buildList {
                                    add("🔥 ${gym.streakDays}-day streak (best ${gym.bestStreakDays})")
                                    add("${gym.totalExercises} exercises")
                                    if (gym.quickMatchBest > 0) add("Best Quick Match: ${gym.quickMatchBest}")
                                    if (gym.sargamCompletions > 0) add("Sargam ladders: ${gym.sargamCompletions}")
                                    if (gym.tuneSaHolds > 0) add("Sa holds: ${gym.tuneSaHolds}")
                                }.joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = SwaraColors.Muted,
                            )
                        }
                    }
                }
                // Kind filters live here now — the separate KINDS page was a
                // redundant second session list.
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = setFilter == null,
                        onClick = { setFilter = null },
                        label = { Text("All") },
                    )
                    SessionKind.entries.forEach { kind ->
                        FilterChip(
                            selected = setFilter == kind,
                            onClick = { setFilter = kind },
                            label = {
                                Text(
                                    when (kind) {
                                        SessionKind.SONG -> copy.songs
                                        SessionKind.VIDEO -> copy.videoTitle
                                        SessionKind.PRACTICE -> copy.warmupTitle
                                    },
                                )
                            },
                        )
                    }
                }
                val setRows = booth.sessions.filter { setFilter == null || it.kind == setFilter }
                if (booth.sessions.isEmpty()) {
                    EmptyState(
                        title = copy.emptySongs,
                        message = copy.noTakeYet,
                        mark = StatusMark.MIC,
                        fillMax = false,
                    )
                } else if (setRows.isEmpty()) {
                    EmptyState(
                        title = copy.noSearchResults,
                        message = "Nothing in this kind yet.",
                        mark = StatusMark.SEARCH,
                        fillMax = false,
                    )
                } else {
                    setRows.take(12).forEach { row ->
                        SessionCard(
                            row = row,
                            onOpen = onOpen,
                            onListen = onListen,
                            onShare = {
                                LocalTakeShare.open(
                                    context,
                                    LocalTakeShare.latestTakeFile(File(projectsDir, row.id)),
                                    row.title,
                                )
                            },
                            onDelete = { pendingDelete = row },
                        )
                    }
                    if (setRows.size > 12) {
                        Text(
                            text = "Showing 12 of ${setRows.size}. Open Library to see all.",
                            style = MaterialTheme.typography.bodySmall,
                            color = SwaraColors.Muted,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                        )
                    }
                }
            }
            YouPageTab.DUETS -> {
                OutlinedButton(
                    onClick = {
                        inviteLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(copy.inviteFriend)
                }
                if (booth.invites.isEmpty()) {
                    Text(copy.inviteEmpty, color = SwaraColors.Muted)
                } else {
                    booth.invites.forEach { name ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            color = SwaraColors.Card,
                            border = BorderStroke(1.dp, SwaraColors.Line),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = formatDuetPackTitle(name),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = SwaraColors.Ink,
                                )
                                Text(
                                    text = "${copy.duetPack} · $name",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = SwaraColors.Muted,
                                )
                            }
                        }
                    }
                }
                inviteStatus?.let { Text(it, color = SwaraColors.Teal) }
            }
            YouPageTab.STUDIO -> {
                Text(
                    text = copy.accountSection,
                    style = MaterialTheme.typography.titleMedium,
                    color = SwaraColors.Ink,
                )
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = SwaraColors.Card,
                    border = BorderStroke(1.dp, SwaraColors.Line),
                ) {
                    Column(
                        Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (signedIn != null) {
                            Text(text = signedIn.displayName, style = MaterialTheme.typography.titleLarge, color = SwaraColors.Ink)
                            Text(
                                text = signedIn.email,
                                style = MaterialTheme.typography.bodyMedium,
                                color = SwaraColors.Muted,
                            )
                            Text(
                                text = copy.rightsNote,
                                style = MaterialTheme.typography.bodySmall,
                                color = SwaraColors.Muted,
                            )
                            Button(onClick = viewModel::signOut, modifier = Modifier.fillMaxWidth()) {
                                Text("Sign out")
                            }
                        } else {
                            Text(
                                text = if (accountExpanded) {
                                    if (form.mode == AccountMode.REGISTER) {
                                        "Optional. The studio works without an account."
                                    } else {
                                        "Sign in to the account already on this phone."
                                    }
                                } else {
                                    copy.rightsNote
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = SwaraColors.Muted,
                            )
                            if (!accountExpanded) {
                                OutlinedButton(
                                    onClick = { accountExpanded = true },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Create account or sign in")
                                }
                            } else {
                                if (form.mode == AccountMode.REGISTER) {
                                    OutlinedTextField(
                                        value = form.name,
                                        onValueChange = viewModel::onName,
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true,
                                        label = { Text("Name") },
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                                    )
                                }
                                OutlinedTextField(
                                    value = form.email,
                                    onValueChange = viewModel::onEmail,
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    label = { Text("Email") },
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Email,
                                        imeAction = ImeAction.Next,
                                    ),
                                )
                                OutlinedTextField(
                                    value = form.password,
                                    onValueChange = viewModel::onPassword,
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    label = { Text("Password") },
                                    visualTransformation = PasswordVisualTransformation(),
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Password,
                                        imeAction = ImeAction.Done,
                                    ),
                                )
                                form.error?.let { message ->
                                    Text(text = message, color = MaterialTheme.colorScheme.error)
                                }
                                Button(
                                    onClick = viewModel::submit,
                                    enabled = !form.busy,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(if (form.mode == AccountMode.REGISTER) "Create account" else "Sign in")
                                }
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    TextButton(onClick = viewModel::switchMode, enabled = !form.busy) {
                                        Text(
                                            if (form.mode == AccountMode.REGISTER) {
                                                "Already registered? Sign in"
                                            } else {
                                                "New here? Create an account"
                                            },
                                        )
                                    }
                                    TextButton(onClick = { accountExpanded = false }, enabled = !form.busy) {
                                        Text(copy.cancel)
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = copy.appLanguage,
                    style = MaterialTheme.typography.titleMedium,
                    color = SwaraColors.Ink,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AppLanguage.entries.forEach { language ->
                        FilterChip(
                            selected = language == appLanguage,
                            onClick = { onAppLanguage(language) },
                            label = { Text(language.label) },
                        )
                    }
                }
                Text(
                    text = copy.appTheme,
                    style = MaterialTheme.typography.titleMedium,
                    color = SwaraColors.Ink,
                )
                ThemeSwatchGrid(selected = themeId, onSelect = onTheme)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = copy.storageSection,
                    style = MaterialTheme.typography.titleMedium,
                    color = SwaraColors.Ink,
                )
                val storageSubtitle = if (usedMb > 0L) "$usedMb MB used · ${copy.storageBody}" else copy.storageBody
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = SwaraColors.Card,
                    border = BorderStroke(1.dp, SwaraColors.Line),
                ) {
                    Column {
                        GroupedSettingsRow(copy.storage, storageSubtitle) { onStorage() }
                        HorizontalDivider(color = SwaraColors.Line.copy(alpha = 0.6f))
                        GroupedSettingsRow(
                            label = copy.clearCache,
                            subtitle = if (notice?.startsWith("cleared:") == true) copy.cacheCleared else null,
                            subtitleColor = if (notice?.startsWith("cleared:") == true) SwaraColors.Teal else SwaraColors.Muted,
                        ) { viewModel.clearMixCache(context.cacheDir) }
                        HorizontalDivider(color = SwaraColors.Line.copy(alpha = 0.6f))
                        GroupedSettingsRow(copy.replayOnboarding, onClick = onReplayOnboarding)
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = copy.aboutSection,
                    style = MaterialTheme.typography.titleMedium,
                    color = SwaraColors.Ink,
                )
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = SwaraColors.Card,
                    border = BorderStroke(1.dp, SwaraColors.Line),
                ) {
                    Column {
                        GroupedSettingsRow(copy.about) { aboutOpen = true }
                        HorizontalDivider(color = SwaraColors.Line.copy(alpha = 0.6f))
                        GroupedSettingsRow(copy.privacy) { privacyOpen = true }
                        HorizontalDivider(color = SwaraColors.Line.copy(alpha = 0.6f))
                        GroupedSettingsRow(copy.licenses) { licensesOpen = true }
                    }
                }
            }
        }
    }
    }
    }
    if (showEdit) {
        var name by remember(booth.singerName, signedIn) {
            mutableStateOf(booth.singerName.ifBlank { signedIn?.displayName.orEmpty() })
        }
        var bio by remember(booth.singerBio) { mutableStateOf(booth.singerBio) }
        AlertDialog(
            onDismissRequest = { showEdit = false },
            title = { Text(copy.editSinger) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(copy.singer) },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = bio,
                        onValueChange = { bio = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(copy.singerBioHint) },
                        minLines = 3,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.saveProfile(name, bio)
                        showEdit = false
                    },
                ) { Text(copy.saveProfile) }
            },
            dismissButton = {
                TextButton(onClick = { showEdit = false }) { Text(copy.cancel) }
            },
        )
    }
    if (aboutOpen) {
        val version = remember {
            runCatching {
                context.packageManager.getPackageInfo(context.packageName, 0).versionName
            }.getOrNull() ?: "—"
        }
        AlertDialog(
            onDismissRequest = { aboutOpen = false },
            title = { Text(copy.about) },
            text = {
                Text("SwaraLab $version. Local singer studio. Apache-2.0. Takes stay on this phone.")
            },
            confirmButton = {
                TextButton(onClick = { aboutOpen = false }) { Text(copy.gotIt) }
            },
        )
    }
    if (privacyOpen) {
        AlertDialog(
            onDismissRequest = { privacyOpen = false },
            title = { Text(copy.privacy) },
            text = {
                Text(
                    "SwaraLab is a local-first studio. Microphone audio, optional 9:16 camera takes, " +
                        "sessions, and imported tracks stay in this app’s private storage. A foreground " +
                        "microphone notification keeps your take alive if the screen locks. Speech recognition " +
                        "is not started while recording. Exports only leave this phone when you choose Share or Save. " +
                        "Questions: ${AppConfig.SUPPORT_EMAIL}",
                )
            },
            confirmButton = {
                TextButton(onClick = { privacyOpen = false }) { Text(copy.gotIt) }
            },
        )
    }
    if (licensesOpen) {
        AlertDialog(
            onDismissRequest = { licensesOpen = false },
            title = { Text(copy.licenses) },
            text = {
                Text(
                    "Copyright 2026 SwaraLab contributors. Licensed under the Apache License, " +
                        "Version 2.0. You may obtain a copy at http://www.apache.org/licenses/LICENSE-2.0",
                )
            },
            confirmButton = {
                TextButton(onClick = { licensesOpen = false }) { Text(copy.gotIt) }
            },
        )
    }
    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("${copy.delete} ${target.title}?") },
            text = { Text(copy.deleteSongAsk) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteRecording(target.id)
                        pendingDelete = null
                    },
                ) { Text(copy.delete, color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text(copy.cancel) }
            },
        )
    }
}

@Composable
private fun SingerHeader(
    name: String,
    bio: String,
    songs: Int,
    takes: Int,
    kept: Int,
    inTunePercent: Int = 0,
    unread: Int,
    gymStreak: Int = 0,
    onEdit: () -> Unit,
    onActivity: () -> Unit,
) {
    val copy = LocalAppCopy.current
    Column(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(96.dp)
                .clip(CircleShape)
                .background(SwaraColors.Rose.copy(alpha = 0.25f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                name.take(1).uppercase(),
                fontSize = 40.sp,
                fontWeight = FontWeight.Bold,
                color = SwaraColors.Rose,
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(name, style = MaterialTheme.typography.headlineSmall, color = SwaraColors.Ink, textAlign = TextAlign.Center)
        Text(
            bio,
            style = MaterialTheme.typography.bodyMedium,
            color = SwaraColors.Muted,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("$songs", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = SwaraColors.Ink)
                Text(copy.songs, style = MaterialTheme.typography.bodySmall, color = SwaraColors.Muted)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("$takes", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = SwaraColors.Ink)
                Text(copy.takes, style = MaterialTheme.typography.bodySmall, color = SwaraColors.Muted)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("$kept", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = SwaraColors.Ink)
                Text(copy.keptTakes, style = MaterialTheme.typography.bodySmall, color = SwaraColors.Muted)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    if (inTunePercent > 0) "$inTunePercent%" else "—",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = SwaraColors.Ink,
                )
                Text(copy.inTune, style = MaterialTheme.typography.bodySmall, color = SwaraColors.Muted)
            }
            if (gymStreak > 0) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        "🔥$gymStreak",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = SwaraColors.Gold,
                    )
                    Text("Streak", style = MaterialTheme.typography.bodySmall, color = SwaraColors.Muted)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = onEdit) { Text(copy.editSinger) }
            GlassSurface(onClick = onActivity) {
                Row(
                    Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(copy.boothActivity, color = SwaraColors.Ink)
                    if (unread > 0) {
                        Spacer(Modifier.width(8.dp))
                        Box(
                            Modifier
                                .clip(CircleShape)
                                .background(SwaraColors.Teal)
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text(
                                unread.coerceAtMost(99).toString(),
                                color = SwaraColors.Ink,
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatBoothTime(timestamp: Long): String {
    val diff = System.currentTimeMillis() - timestamp
    return when {
        diff < 60_000 -> "now"
        diff < 3_600_000 -> "${diff / 60_000}m"
        diff < 86_400_000 -> "${diff / 3_600_000}h"
        else -> "${diff / 86_400_000}d"
    }
}

@Composable
private fun GroupedSettingsRow(
    label: String,
    subtitle: String? = null,
    subtitleColor: androidx.compose.ui.graphics.Color = SwaraColors.Muted,
    onClick: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = SwaraColors.Ink,
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = subtitleColor,
            )
        }
    }
}

@Composable
private fun SessionCard(
    row: SessionSummary,
    onOpen: (String) -> Unit,
    onListen: (String) -> Unit = {},
    onShare: () -> Unit = {},
    onDelete: () -> Unit = {},
) {
    val day = Instant.ofEpochMilli(row.updatedAtEpochMs)
        .atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
    val takes = if (row.takeCount == 1) "1 take" else "${row.takeCount} takes"
    val kind = when (row.kind) {
        SessionKind.PRACTICE -> "Warm-up"
        SessionKind.SONG -> "Song"
        SessionKind.VIDEO -> "Video"
    }
    GlassSurface(
        onClick = { onOpen(row.id) },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(text = row.title, style = MaterialTheme.typography.titleMedium, color = SwaraColors.Ink)
            Text(
                text = "$kind · $takes · $day",
                style = MaterialTheme.typography.bodyMedium,
                color = SwaraColors.Muted,
            )
            var menuOpen by remember { mutableStateOf(false) }
            val copy = LocalAppCopy.current
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (row.takeCount > 0) {
                    TextButton(onClick = { onListen(row.id) }) {
                        Text(copy.listenTake)
                    }
                }
                Box {
                    TextButton(onClick = { menuOpen = true }) { Text("···") }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        if (row.takeCount > 0) {
                            DropdownMenuItem(
                                text = { Text(copy.shareTake) },
                                onClick = {
                                    menuOpen = false
                                    onShare()
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(copy.openStage) },
                            onClick = {
                                menuOpen = false
                                onOpen(row.id)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(copy.delete, color = MaterialTheme.colorScheme.error) },
                            onClick = {
                                menuOpen = false
                                onDelete()
                            },
                        )
                    }
                }
            }
        }
    }
}

private fun formatDuetPackTitle(fileName: String): String {
    val stripped = fileName
        .removeSuffix(".zip")
        .removeSuffix(".swaralab")
        .replace(Regex("[_-]+"), " ")
        .trim()
    return stripped.ifEmpty { fileName }
        .split(' ')
        .filter { it.isNotEmpty() }
        .joinToString(" ") { word ->
            word.replaceFirstChar { ch -> if (ch.isLowerCase()) ch.titlecase() else ch.toString() }
        }
}

private fun listInvitePacks(projectsDir: File): List<String> {
    if (!projectsDir.isDirectory) return emptyList()
    return projectsDir.listFiles()
        ?.flatMap { session ->
            File(session, SessionLayout.EXPORTS).listFiles().orEmpty().toList()
        }
        ?.filter { file ->
            file.isFile && AppStorage.isInviteFile(file.name)
        }
        ?.map { it.name }
        ?.sorted()
        .orEmpty()
}
