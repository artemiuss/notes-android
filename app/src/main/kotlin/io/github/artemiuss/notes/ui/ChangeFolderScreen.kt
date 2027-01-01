package io.github.artemiuss.notes.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import io.github.artemiuss.notes.AppServices
import io.github.artemiuss.notes.DriveFolder
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.sync.DriveException
import io.github.artemiuss.notes.sync.FolderChange
import io.github.artemiuss.notes.sync.Note
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Selects [folder], or signs out if it is null. */
internal class ChangeFolderViewModel(
    private val services: AppServices,
    private val editors: Editors,
    val folder: DriveFolder?,
) : ViewModel() {
    enum class Problem { UNSAVED_TEXT, UNREACHABLE, SIGN_IN_NEEDED, NOTES_CHANGED, FAILED }

    data class State(
        /** Null until the notes have been checked. */
        val plan: FolderChange? = null,
        val keepOthers: Boolean = true,
        val busy: Boolean = true,
        val problem: Problem? = null,
        val done: Boolean = false,
        /** Null when a folder is selected for the first time. After a restart of the app it is known only with the [plan]. */
        val oldFolder: DriveFolder? = null,
    ) {
        /** Nothing leaves the phone then. The plan knows it for certain. */
        val isFirst: Boolean get() = if (plan == null) oldFolder == null else plan.oldFolderId == null
    }

    private val mutableState = MutableStateFlow(State(oldFolder = services.connection.state.value.folder))
    val state: StateFlow<State> = mutableState.asStateFlow()

    /** The user has gone to sign in to the old account. After that, more notes may turn out to be in Drive. */
    var signingIn = false

    init {
        check()
    }

    fun check() = attempt {
        // The answer must be about the texts the user sees.
        if (!editors.saveAll()) return@attempt mutableState.update { it.copy(problem = Problem.UNSAVED_TEXT) }
        val plan = services.connection.planFolderChange()
        mutableState.update { it.copy(plan = plan, oldFolder = services.connection.state.value.folder) }
    }

    fun keepOthers(keep: Boolean) = mutableState.update { it.copy(keepOthers = keep) }

    /** [skipCheck] only after the user has read what it means. */
    fun confirm(skipCheck: Boolean = false) = attempt {
        val (plan, keep) = state.value
        checkNotNull(plan)
        // In the scope of the app, so that leaving the screen does not stop it halfway.
        val next = services.appScope.async {
            runCatching {
                if (folder == null) services.connection.signOut(plan, keep, skipCheck)
                else services.connection.changeFolder(plan, folder, keep, skipCheck)
            }
        }.await().getOrThrow()
        mutableState.update {
            if (next == null) it.copy(done = true) else it.copy(plan = next, problem = Problem.NOTES_CHANGED)
        }
    }

    private fun attempt(block: suspend () -> Unit) {
        mutableState.update { it.copy(busy = true, problem = null) }
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: DriveException) {
                val problem = if (e.signInNeeded) Problem.SIGN_IN_NEEDED else Problem.UNREACHABLE
                mutableState.update { it.copy(problem = problem) }
            } catch (_: Exception) {
                mutableState.update { it.copy(problem = Problem.FAILED) }
            }
            mutableState.update { it.copy(busy = false) }
        }
    }
}

@Composable
internal fun ChangeFolderScreen(
    change: ChangeFolderViewModel,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onSignIn: () -> Unit,
    onDone: (Message) -> Unit,
) {
    val state by change.state.collectAsStateWithLifecycle()
    val folder = change.folder
    LaunchedEffect(state.done) {
        if (state.done) onDone(
            if (folder == null) Message(R.string.message_signed_out) else Message(R.string.message_folder, folder.name),
        )
    }
    LifecycleResumeEffect(change) {
        if (change.signingIn) {
            change.signingIn = false
            change.check()
        }
        onPauseOrDispose {}
    }
    val title = when {
        folder == null -> R.string.sign_out
        state.isFirst -> R.string.connect_folder
        else -> R.string.change_folder
    }
    BackScreen(stringResource(title), onBack, snackbar) { padding ->
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            Arrangement.spacedBy(12.dp),
        ) {
            val old = state.oldFolder
            val body = MaterialTheme.typography.bodyLarge
            if (folder != null) Text(stringResource(R.string.new_folder, folder.name), style = body)
            if (old != null) Text(stringResource(R.string.old_folder, old.name), style = body)

            val plan = state.plan
            if (state.busy) {
                Text(stringResource(if (plan == null) R.string.checking_notes else R.string.changing_folder), style = body)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            if (plan != null) Plan(change, state, plan)
            Problem(state, change, onSignIn)
            if (plan != null && state.problem != ChangeFolderViewModel.Problem.SIGN_IN_NEEDED) {
                Button({ change.confirm() }, Modifier.align(Alignment.End), enabled = !state.busy) { ButtonText(title) }
            }
        }
    }
}

@Composable
private fun Plan(change: ChangeFolderViewModel, state: ChangeFolderViewModel.State, plan: FolderChange) {
    val keepOthers = state.keepOthers
    val style = MaterialTheme.typography.bodyMedium
    val confirmed = plan.confirmed.size
    val others = plan.others.size
    if (confirmed == 0 && others == 0) {
        Text(stringResource(R.string.no_notes_affected), style = style)
        return
    }
    if (state.isFirst && change.folder != null) {
        // The first folder: nothing leaves the phone, so there is nothing to ask.
        Text(pluralStringResource(R.plurals.first_folder, others + confirmed, others + confirmed), style = style)
        return
    }
    if (confirmed > 0) Card {
        Text(pluralStringResource(R.plurals.confirmed_title, confirmed, confirmed), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.confirmed_explanation), style = style)
    }
    if (others > 0) Card {
        Text(pluralStringResource(R.plurals.others_title, others, others), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.others_explanation), style = style)
        Text(names(plan.others), Modifier.padding(vertical = 8.dp), style = style.ofUser())
        Column(Modifier.selectableGroup()) {
            val keep = if (change.folder == null) R.string.others_keep_sign_out else R.string.others_keep
            RadioRow(stringResource(keep), keepOthers, inset = 0.dp) { change.keepOthers(true) }
            RadioRow(stringResource(R.string.others_trash), !keepOthers, inset = 0.dp) { change.keepOthers(false) }
        }
    }
}

private fun names(notes: List<Note>) = notes.joinToString("\n") { "• ${it.name}" }

@Composable
private fun Problem(
    state: ChangeFolderViewModel.State,
    change: ChangeFolderViewModel,
    onSignIn: () -> Unit,
) {
    val problem = state.problem
    val error = MaterialTheme.colorScheme.error
    val style = MaterialTheme.typography.bodyMedium
    when (problem) {
        null -> {}
        ChangeFolderViewModel.Problem.UNSAVED_TEXT -> Text(stringResource(R.string.change_unsaved), color = error, style = style)
        ChangeFolderViewModel.Problem.NOTES_CHANGED -> Text(stringResource(R.string.widget_changed), color = error, style = style)
        ChangeFolderViewModel.Problem.FAILED -> Text(stringResource(R.string.message_failed), color = error, style = style)
        ChangeFolderViewModel.Problem.UNREACHABLE ->
            Text(stringResource(R.string.change_unreachable), color = error, style = style)
        ChangeFolderViewModel.Problem.SIGN_IN_NEEDED -> Card {
            Text(stringResource(R.string.change_sign_in_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.change_sign_in), style = style)
            Text(stringResource(R.string.skip_check_explanation), Modifier.padding(top = 8.dp), style = style)
            Actions {
                if (state.plan != null) {
                    TextButton({ change.confirm(skipCheck = true) }) { ButtonText(R.string.skip_check) }
                }
                Button({
                    change.signingIn = true
                    onSignIn()
                }) { ButtonText(R.string.sign_in) }
            }
        }
    }
    if (problem != null && problem != ChangeFolderViewModel.Problem.SIGN_IN_NEEDED && state.plan == null) {
        Actions { Button(change::check) { ButtonText(R.string.try_again) } }
    }
}
