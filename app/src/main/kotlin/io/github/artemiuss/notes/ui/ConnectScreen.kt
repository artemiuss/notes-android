package io.github.artemiuss.notes.ui

import android.content.Intent
import android.content.IntentSender
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import io.github.artemiuss.notes.AppServices
import io.github.artemiuss.notes.DriveFolder
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.google.GoogleException
import io.github.artemiuss.notes.google.OtherAccountException
import io.github.artemiuss.notes.sync.DriveException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Sign-in and, unless [onlySignIn], the choice of a folder. */
internal class ConnectViewModel(
    private val services: AppServices,
    private val saved: SavedStateHandle,
    private val onlySignIn: Boolean,
) : ViewModel() {
    enum class Problem { REFUSED, UNREACHABLE, OTHER_ACCOUNT, NOT_AVAILABLE }

    data class State(
        val signIn: Boolean,
        val busy: Boolean = false,
        val problem: Problem? = null,
        /** From the root of My Drive, which is not in the list, to the folder that is shown. */
        val path: List<DriveFolder> = emptyList(),
        /** Null while they are being loaded. */
        val folders: List<DriveFolder>? = null,
        val done: Boolean = false,
    )

    private val connection = services.connection
    private val mutableState = MutableStateFlow(
        State(signIn = onlySignIn || connection.state.value.account == null, path = restorePath()),
    )
    val state: StateFlow<State> = mutableState.asStateFlow()

    private val channel = Channel<IntentSender>(Channel.BUFFERED)

    /** Google screens to show. The result goes to [finishSignIn]. */
    val screens = channel.receiveAsFlow()
    private var loading: Job? = null

    init {
        if (!state.value.signIn) load()
    }

    fun signIn() = attempt {
        val screen = connection.signIn()
        if (screen == null) signedIn() else channel.send(screen)
    }

    fun finishSignIn(result: Intent?) = attempt {
        if (connection.finishSignIn(result)) signedIn() else mutableState.update { it.copy(problem = Problem.REFUSED) }
    }

    private fun signedIn() {
        if (onlySignIn) {
            services.sync.syncNow()
            mutableState.update { it.copy(done = true) }
        } else {
            mutableState.update { it.copy(signIn = false) }
            load()
        }
    }

    private fun attempt(block: suspend () -> Unit) {
        mutableState.update { it.copy(busy = true, problem = null) }
        viewModelScope.launch {
            try {
                block()
            } catch (e: DriveException) {
                val cause = e.cause
                val problem = when {
                    cause is OtherAccountException -> Problem.OTHER_ACCOUNT
                    cause is GoogleException && !cause.temporary -> Problem.NOT_AVAILABLE
                    else -> Problem.UNREACHABLE
                }
                mutableState.update { it.copy(problem = problem) }
            }
            mutableState.update { it.copy(busy = false) }
        }
    }

    fun enter(folder: DriveFolder) = show(state.value.path + folder)

    fun up() = show(state.value.path.dropLast(1))

    private fun show(path: List<DriveFolder>) {
        saved[IDS] = ArrayList(path.map { it.id })
        saved[NAMES] = ArrayList(path.map { it.name })
        mutableState.update { it.copy(path = path) }
        load()
    }

    fun load() {
        loading?.cancel()
        mutableState.update { it.copy(folders = null, problem = null) }
        loading = viewModelScope.launch {
            try {
                val folders = connection.folders(state.value.path.lastOrNull()?.id)
                mutableState.update { it.copy(folders = folders) }
            } catch (e: DriveException) {
                mutableState.update { it.copy(signIn = e.signInNeeded, problem = Problem.UNREACHABLE.takeIf { !e.signInNeeded }) }
            }
        }
    }

    private fun restorePath(): List<DriveFolder> {
        val ids = saved.get<ArrayList<String>>(IDS).orEmpty()
        return ids.zip(saved.get<ArrayList<String>>(NAMES).orEmpty(), ::DriveFolder)
    }

    private companion object {
        const val IDS = "ids"
        const val NAMES = "names"
    }
}

@Composable
internal fun ConnectScreen(
    connect: ConnectViewModel,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onDone: () -> Unit,
    onFolder: (DriveFolder) -> Unit,
) {
    val state by connect.state.collectAsStateWithLifecycle()
    val launcher = rememberLauncherForActivityResult(StartIntentSenderForResult()) { connect.finishSignIn(it.data) }
    LaunchedEffect(connect) {
        connect.screens.collect { launcher.launch(IntentSenderRequest.Builder(it).build()) }
    }
    LaunchedEffect(state.done) { if (state.done) onDone() }

    if (state.signIn) BackScreen(stringResource(R.string.connect), onBack, snackbar) { padding ->
        SignIn(state, Modifier.padding(padding), connect::signIn)
    } else {
        val goUp = state.path.isNotEmpty()
        BackHandler(goUp) { connect.up() }
        BackScreen(
            state.path.lastOrNull()?.name ?: stringResource(R.string.my_drive),
            { if (goUp) connect.up() else onBack() },
            snackbar,
        ) { padding -> Folders(state, Modifier.padding(padding), connect::enter, connect::load, onFolder) }
    }
}

@Composable
private fun SignIn(state: ConnectViewModel.State, modifier: Modifier, onSignIn: () -> Unit) = Column(
    modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
    Arrangement.spacedBy(16.dp),
) {
    Text(stringResource(R.string.sign_in_explanation), style = MaterialTheme.typography.bodyLarge)
    Text(
        stringResource(R.string.sign_in_privacy),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
    ProblemText(state.problem)
    Button(onSignIn, Modifier.align(Alignment.End), enabled = !state.busy) { ButtonText(R.string.sign_in_google) }
}

@Composable
private fun ProblemText(problem: ConnectViewModel.Problem?) {
    val text = when (problem) {
        null -> return
        ConnectViewModel.Problem.REFUSED -> R.string.sign_in_refused
        ConnectViewModel.Problem.UNREACHABLE -> R.string.drive_unreachable
        ConnectViewModel.Problem.OTHER_ACCOUNT -> R.string.sign_in_other_account
        ConnectViewModel.Problem.NOT_AVAILABLE -> R.string.sign_in_not_available
    }
    Text(stringResource(text), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun Folders(
    state: ConnectViewModel.State,
    modifier: Modifier,
    onEnter: (DriveFolder) -> Unit,
    onRetry: () -> Unit,
    onSelect: (DriveFolder) -> Unit,
) = Column(modifier.fillMaxSize()) {
    Text(
        stringResource(R.string.folder_explanation),
        Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
    val folders = state.folders
    Box(Modifier.weight(1f)) {
        when {
            state.problem != null -> CenteredHint(stringResource(R.string.drive_unreachable)) {
                OutlinedButton(onRetry) { Text(stringResource(R.string.try_again)) }
            }
            folders == null -> Waiting()
            folders.isEmpty() -> CenteredHint(stringResource(R.string.no_subfolders))
            else -> LazyColumn(Modifier.fillMaxSize()) {
                items(folders, { it.id }) { folder ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onEnter(folder) }
                            .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                        Arrangement.spacedBy(16.dp),
                        Alignment.CenterVertically,
                    ) {
                        PlainIcon(R.drawable.ic_folder, tint = MaterialTheme.colorScheme.primary)
                        Text(folder.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge.ofUser())
                        PlainIcon(R.drawable.ic_open, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    // The root of My Drive cannot be selected: its ID is not known here, and a sync of everything in it is not wanted.
    val current = state.path.lastOrNull()
    if (current != null) Button(
        { onSelect(current) },
        Modifier.fillMaxWidth().padding(16.dp),
        enabled = folders != null,
    ) { ButtonText(R.string.use_this_folder) }
}
