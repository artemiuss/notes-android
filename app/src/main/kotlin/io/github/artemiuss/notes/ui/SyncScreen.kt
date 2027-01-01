package io.github.artemiuss.notes.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.SyncStatus
import io.github.artemiuss.notes.sync.Event
import io.github.artemiuss.notes.sync.Mark
import io.github.artemiuss.notes.sync.Note
import io.github.artemiuss.notes.sync.SyncResult
import io.github.artemiuss.notes.ui.AppModel.Companion.removalsAsked

@Composable
internal fun SyncScreen(
    model: AppModel,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    onConnect: (onlySignIn: Boolean) -> Unit,
) = BackScreen(stringResource(R.string.sync), onBack, snackbar) { padding ->
    val notes by model.notes.collectAsStateWithLifecycle()
    val events by model.events.collectAsStateWithLifecycle()
    val status by model.services.sync.status.collectAsStateWithLifecycle()
    val connection by model.services.connection.state.collectAsStateWithLifecycle()

    val removals = notes.orEmpty().removalsAsked()
    val missing = notes.orEmpty().filter { it.mark == Mark.NOT_IN_DRIVE }
    val toLookAt = notes.orEmpty().filter { it.needsAttention && it !in removals && it !in missing }
    PullToSync(model, onConnect, Modifier.padding(top = padding.calculateTopPadding())) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, top = 4.dp, bottom = padding.calculateBottomPadding() + 16.dp,
            ),
        ) {
            item { LastRun(status, connection.folder != null, connection.account != null, model.services.sync::syncNow, onConnect) }
            if (removals.isNotEmpty() || missing.isNotEmpty() || toLookAt.isNotEmpty()) {
                item { SectionTitle(R.string.needs_attention) }
            }
            val space = Modifier.padding(bottom = 8.dp)
            if (removals.isNotEmpty()) item("removals") { RemovalCard(removals, space) { model.answerRemovals(removals, it) } }
            items(missing, { it.id }) { MissingCard(it, space, { model.deleteFromPhone(it) }, { model.uploadAgain(it) }) }
            items(toLookAt, { it.id }) { LinkCard(it, space) { onOpen(it.id) } }

            item { SectionTitle(R.string.activity) }
            val log = events
            if (log?.isEmpty() == true) item {
                Text(
                    stringResource(R.string.no_activity),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            items(log.orEmpty()) { EventRow(it) }
        }
    }
}

@Composable
private fun LastRun(
    status: SyncStatus,
    hasFolder: Boolean,
    signedIn: Boolean,
    onSync: () -> Unit,
    onConnect: (onlySignIn: Boolean) -> Unit,
) = Card {
    val result = status.lastResult
    val problem = result is SyncResult.Stopped && result.reason !in HARMLESS
    val signInNeeded = result is SyncResult.Stopped && result.reason == SyncResult.Reason.SIGN_IN_NEEDED
    val folderGone = result is SyncResult.Stopped && result.reason == SyncResult.Reason.FOLDER_UNAVAILABLE
    // With a large font, the button goes to the next line.
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            when {
                status.running -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
                problem -> PlainIcon(R.drawable.ic_warning, tint = MaterialTheme.colorScheme.error)
                result is SyncResult.Finished -> PlainIcon(R.drawable.ic_done, tint = MaterialTheme.colorScheme.primary)
                else -> PlainIcon(R.drawable.ic_sync, tint = MaterialTheme.colorScheme.primary)
            }
            val last = status.lastRunAt
            Text(
                when {
                    status.running -> stringResource(R.string.syncing)
                    last != null -> stringResource(R.string.last_sync, formatWhen(last))
                    else -> stringResource(R.string.never_synced)
                },
                style = MaterialTheme.typography.titleMedium,
            )
        }
        if (hasFolder) FilledTonalButton(onSync, enabled = !status.running) {
            PlainIcon(R.drawable.ic_sync, Modifier.padding(end = 8.dp).size(18.dp))
            Text(stringResource(R.string.sync_now))
        }
    }
    val text = if (hasFolder) result?.let { describe(it) } else stringResource(R.string.result_no_folder)
    if (text != null) Text(
        text,
        Modifier.padding(top = 4.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
    val detail = (result as? SyncResult.Stopped)?.message
    if (hasFolder && detail != null && !signInNeeded) Text(
        detail,
        Modifier.padding(top = 4.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall.ofUser(),
    )
    val lastSuccess = status.lastSuccessAt
    if (problem && lastSuccess != null) Text(
        stringResource(R.string.last_success, formatWhen(lastSuccess)),
        Modifier.padding(top = 4.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
    )
    if (!signedIn || !hasFolder || signInNeeded || folderGone) Actions {
        when {
            signInNeeded && signedIn -> Button({ onConnect(true) }) { Text(stringResource(R.string.sign_in)) }
            !signedIn -> Button({ onConnect(false) }) { Text(stringResource(R.string.connect)) }
            else -> Button({ onConnect(false) }) { Text(stringResource(R.string.choose_folder)) }
        }
    }
}

private val HARMLESS = setOf(SyncResult.Reason.ALREADY_RUNNING, SyncResult.Reason.CANCELLED, SyncResult.Reason.NO_FOLDER)

@Composable
internal fun describe(result: SyncResult): String = when (result) {
    is SyncResult.Finished ->
        if (result.failed == 0) stringResource(R.string.result_finished)
        else pluralStringResource(R.plurals.result_some_failed, result.failed, result.failed)
    is SyncResult.Stopped -> stringResource(
        when (result.reason) {
            SyncResult.Reason.NO_FOLDER -> R.string.result_no_folder
            SyncResult.Reason.ALREADY_RUNNING -> R.string.result_already_running
            SyncResult.Reason.CANCELLED -> R.string.result_cancelled
            SyncResult.Reason.FOLDER_UNAVAILABLE -> R.string.result_folder_unavailable
            SyncResult.Reason.SIGN_IN_NEEDED -> R.string.result_sign_in_needed
            SyncResult.Reason.DRIVE_ERROR -> R.string.result_drive_error
            SyncResult.Reason.STORAGE_ERROR -> R.string.result_storage_error
        },
    )
}

/** [answer] applies to exactly the notes in this card, even if more are marked by then. */
@Composable
private fun RemovalCard(notes: List<Note>, modifier: Modifier, answer: (remove: Boolean) -> Unit) = Card(modifier) {
    StateLabel(NoteState.REMOVAL_ASKED, Modifier.padding(bottom = 8.dp))
    Text(pluralStringResource(R.plurals.removals_title, notes.size, notes.size), style = MaterialTheme.typography.titleMedium)
    Explanation(stringResource(R.string.removals_explanation))
    Actions {
        TextButton({ answer(true) }) { ButtonText(R.string.remove_from_phone) }
        Button({ answer(false) }) { ButtonText(R.string.keep_and_upload) }
    }
    // Below the buttons, because there can be hundreds.
    Text(
        notes.joinToString("\n") { "• ${it.name}" },
        Modifier.padding(vertical = 8.dp),
        style = MaterialTheme.typography.bodyMedium.ofUser(),
    )
}

@Composable
private fun MissingCard(note: Note, modifier: Modifier, onDelete: () -> Unit, onUpload: () -> Unit) = Card(modifier) {
    StateLabel(NoteState.NOT_IN_DRIVE, Modifier.padding(bottom = 8.dp))
    Text(note.name, style = MaterialTheme.typography.titleMedium.ofUser())
    Explanation(stringResource(R.string.not_in_drive_explanation))
    Actions {
        TextButton(onDelete) { ButtonText(R.string.delete_from_phone) }
        Button(onUpload) { ButtonText(R.string.upload_again) }
    }
}

@Composable
private fun LinkCard(note: Note, modifier: Modifier, onOpen: () -> Unit) =
    Card(modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onOpen)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                StateLabel(note.state(hasFolder = true), Modifier.padding(bottom = 8.dp))
                Text(note.name, style = MaterialTheme.typography.titleMedium.ofUser())
            }
            PlainIcon(R.drawable.ic_open, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

@Composable
internal fun ButtonText(@StringRes text: Int) = Text(stringResource(text), textAlign = TextAlign.Center)

@Composable
private fun Explanation(text: String) = Text(
    text,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    style = MaterialTheme.typography.bodyMedium,
)

@Composable
private fun EventRow(event: Event) = Row(
    Modifier.fillMaxWidth().padding(vertical = if (LocalCompact.current) 2.dp else 7.dp),
    Arrangement.spacedBy(16.dp),
) {
    val colors = MaterialTheme.colorScheme
    val (icon, text) = event.kind.look()
    PlainIcon(icon, Modifier.padding(2.dp).size(20.dp), colors.onSurfaceVariant)
    Column(Modifier.weight(1f)) {
        val body = MaterialTheme.typography.bodyMedium
        Text(stringResource(text), style = body.copy(fontWeight = FontWeight.Medium))
        event.noteName?.let { Text(it, color = colors.onSurfaceVariant, style = body.ofUser()) }
        event.detail?.let {
            val detail = if (event.kind == Event.Kind.NAME_REPLACED) stringResource(R.string.event_previous_name, it) else it
            Text(detail, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall.ofUser())
        }
    }
    Text(formatWhen(event.at), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
}

private data class Look(@param:DrawableRes val icon: Int, @param:StringRes val text: Int)

private fun Event.Kind.look(): Look = when (this) {
    Event.Kind.UPLOADED -> Look(R.drawable.ic_uploaded, R.string.event_uploaded)
    Event.Kind.DOWNLOADED -> Look(R.drawable.ic_downloaded, R.string.event_downloaded)
    Event.Kind.CREATED_IN_DRIVE -> Look(R.drawable.ic_uploaded, R.string.event_created)
    Event.Kind.TRASHED_IN_DRIVE -> Look(R.drawable.ic_trashed, R.string.event_trashed)
    Event.Kind.REMOVED_FROM_PHONE -> Look(R.drawable.ic_trashed, R.string.event_removed)
    Event.Kind.DELETION_CANCELLED -> Look(R.drawable.ic_restore, R.string.event_deletion_cancelled)
    Event.Kind.CONFLICT -> Look(R.drawable.ic_conflict, R.string.event_conflict)
    Event.Kind.RECOVERED -> Look(R.drawable.ic_recovered, R.string.event_recovered)
    Event.Kind.RENAMED -> Look(R.drawable.ic_renamed, R.string.event_renamed)
    Event.Kind.NAME_REPLACED -> Look(R.drawable.ic_renamed, R.string.event_name_replaced)
    Event.Kind.NOT_IN_DRIVE -> Look(R.drawable.ic_missing, R.string.event_not_in_drive)
    Event.Kind.HISTORY_UNAVAILABLE -> Look(R.drawable.ic_info, R.string.event_history_unavailable)
    Event.Kind.FAILED -> Look(R.drawable.ic_warning, R.string.event_failed)
}
