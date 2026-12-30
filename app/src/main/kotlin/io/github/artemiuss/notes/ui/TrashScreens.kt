package io.github.artemiuss.notes.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.sync.DamagedTextException
import io.github.artemiuss.notes.sync.Note
import io.github.artemiuss.notes.sync.Saved
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val VERSIONS = setOf(Saved.Kind.PREVIOUS_VERSION, Saved.Kind.OVERWRITTEN, Saved.Kind.DISCARDED)

/** Versions of a note that still exists are on the screen of that note. */
internal fun trash(saved: List<Saved>, notes: List<Note>): List<Saved> {
    val existing = notes.mapTo(HashSet()) { it.id }
    return saved.filter { it.kind !in VERSIONS || it.noteId !in existing }
}

internal fun versions(saved: List<Saved>, noteId: String): List<Saved> =
    saved.filter { it.kind in VERSIONS && it.noteId == noteId }

@Composable
internal fun TrashScreen(
    model: AppModel,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onView: (String) -> Unit,
    onOpen: (String) -> Unit,
) = BackScreen(stringResource(R.string.trash), onBack, snackbar) { padding ->
    val saved by model.saved.collectAsStateWithLifecycle()
    val notes by model.notes.collectAsStateWithLifecycle()
    val entries = trash(saved ?: return@BackScreen, notes ?: return@BackScreen)
    SavedList(
        model, entries, padding, onView, onOpen,
        hint = stringResource(R.string.trash_hint),
        empty = stringResource(R.string.trash_empty),
        title = { it.name },
        details = { listOf(stringResource(it.kind.reason())) },
    )
}

@Composable
internal fun VersionsScreen(
    model: AppModel,
    noteId: String,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onView: (String) -> Unit,
    onOpen: (String) -> Unit,
) = BackScreen(stringResource(R.string.previous_versions), onBack, snackbar) { padding ->
    val saved by model.saved.collectAsStateWithLifecycle()
    SavedList(
        model, versions(saved ?: return@BackScreen, noteId), padding, onView, onOpen,
        hint = stringResource(R.string.versions_hint),
        empty = stringResource(R.string.versions_empty),
        title = { formatWhen(it.savedAt) },
        details = { listOf(it.name, stringResource(it.kind.reason())) },
    )
}

@StringRes
private fun Saved.Kind.reason(): Int = when (this) {
    Saved.Kind.DELETED_ON_PHONE -> R.string.reason_deleted_on_phone
    Saved.Kind.REMOVED_IN_DRIVE -> R.string.reason_removed_in_drive
    Saved.Kind.FOLDER_CHANGED -> R.string.reason_folder_changed
    Saved.Kind.PREVIOUS_VERSION -> R.string.reason_previous_version
    Saved.Kind.OVERWRITTEN -> R.string.reason_overwritten
    Saved.Kind.DISCARDED -> R.string.reason_discarded
}

@Composable
private fun SavedList(
    model: AppModel,
    entries: List<Saved>,
    padding: PaddingValues,
    onView: (String) -> Unit,
    onOpen: (String) -> Unit,
    hint: String,
    empty: String,
    title: @Composable (Saved) -> String,
    details: @Composable (Saved) -> List<String>,
) {
    if (entries.isEmpty()) return CenteredHint(empty, Modifier.padding(padding))
    LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
        item {
            Text(
                hint,
                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        itemsIndexed(entries, { _, it -> it.id }) { index, entry ->
            val view = stringResource(R.string.view_text)
            val compact = LocalCompact.current
            val row = Modifier.animateItem().fillMaxWidth().clickable(onClickLabel = view) { onView(entry.id) }
                .heightIn(min = if (compact) 56.dp else 88.dp)
                .padding(horizontal = 16.dp, vertical = if (compact) 4.dp else 12.dp)
            // With a large font, the button would leave no room for the text beside it.
            if (LocalDensity.current.fontScale < 1.3f) Row(row, Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                Description(entry, title(entry), details(entry), Modifier.weight(1f))
                RestoreButton { model.restore(entry.id) { onOpen(it.id) } }
            } else Column(row) {
                Description(entry, title(entry), details(entry))
                RestoreButton(Modifier.padding(top = 4.dp)) { model.restore(entry.id) { onOpen(it.id) } }
            }
            if (index < entries.lastIndex) HorizontalDivider()
        }
    }
}

@Composable
private fun Description(entry: Saved, title: String, details: List<String>, modifier: Modifier = Modifier) = Column(modifier) {
    Text(title, style = MaterialTheme.typography.titleMedium.ofUser())
    val left = daysLeft(entry)
    val shown =
        if (LocalCompact.current) details.dropLast(1) + stringResource(R.string.reason_and_time, details.last(), left)
        else details + left
    for (line in shown) Text(
        line,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium.ofUser(),
    )
}

@Composable
private fun RestoreButton(modifier: Modifier = Modifier, onClick: () -> Unit) = FilledTonalButton(onClick, modifier) {
    PlainIcon(R.drawable.ic_restore, Modifier.padding(end = 8.dp).size(18.dp))
    Text(stringResource(R.string.restore))
}

@Composable
private fun daysLeft(entry: Saved): String = pluralStringResource(R.plurals.days_left, entry.daysLeft, entry.daysLeft)

@Composable
internal fun SavedTextScreen(
    model: AppModel,
    savedId: String,
    settings: Settings,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onCompare: (CompareRoute) -> Unit,
    onOpen: (String) -> Unit,
) {
    val saved by model.saved.collectAsStateWithLifecycle()
    val notes by model.notes.collectAsStateWithLifecycle()
    val entry = saved?.find { it.id == savedId }
    BackScreen(
        entry?.name.orEmpty(), onBack, snackbar,
        actions = {
            if (entry != null) TextButton({
                onBack()
                model.restore(entry.id) { onOpen(it.id) }
            }) { Text(stringResource(R.string.restore)) }
        },
    ) { padding ->
        if (entry == null) {
            if (saved != null) CenteredHint(stringResource(R.string.saved_missing), Modifier.padding(padding))
            return@BackScreen
        }
        val text by produceState<Result<String>?>(null, entry.text) {
            value = withContext(Dispatchers.IO) {
                try {
                    Result.success(TextFormat.read(model.services.notes.bytes(entry.text)))
                } catch (e: DamagedTextException) {
                    Result.failure(e)
                } catch (e: IOException) {
                    Result.failure(e)
                }
            }
        }
        Column(Modifier.padding(padding)) {
            Text(
                stringResource(R.string.reason_and_time, stringResource(entry.kind.reason()), daysLeft(entry)),
                Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
            // Not beside "Restore", where it would leave no room for the name.
            if (notes.orEmpty().any { it.id == entry.noteId }) {
                TextButton({ onCompare(CompareRoute(entry.id, entry.noteId, saved = true)) }, Modifier.padding(horizontal = 4.dp)) {
                    Text(stringResource(R.string.compare_with_current))
                }
            }
            text?.fold(
                onSuccess = { ReadOnlyText(it, settings) },
                onFailure = { CenteredHint(stringResource(R.string.saved_damaged)) },
            )
        }
    }
}
