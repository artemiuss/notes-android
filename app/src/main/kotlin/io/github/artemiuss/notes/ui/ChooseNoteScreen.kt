package io.github.artemiuss.notes.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.artemiuss.notes.AppServices
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.sync.Note
import kotlinx.coroutines.launch

/** The screen of a widget. It shows names and texts, so the app lock protects it like the rest of the app. */
@Composable
internal fun ChooseNote(
    services: AppServices,
    settings: SettingsStore,
    lock: AppLock,
    screenLock: ScreenLock,
    onClose: () -> Unit,
    onChoose: (Note, onFailure: () -> Unit) -> Unit,
) {
    val model = viewModel { AppModel(services, settings) }
    WatchLock(lock) { model.settings.value?.appLock == true }
    val current by model.settings.collectAsStateWithLifecycle()
    val loaded = current ?: return
    val dark = if (loaded.theme == Theme.SYSTEM) isSystemInDarkTheme() else loaded.theme == Theme.DARK
    NotesTheme(dark) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            val activity = LocalActivity.current
            SideEffect { activity?.hideInRecents(loaded.appLock) }
            if (loaded.appLock && !lock.unlocked) LockScreen(model, lock, screenLock)
            else ChooseNoteScreen(model, loaded, onClose, onChoose)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChooseNoteScreen(model: AppModel, settings: Settings, onClose: () -> Unit, onChoose: (Note, onFailure: () -> Unit) -> Unit) {
    val notes by model.notes.collectAsStateWithLifecycle()
    val unreadable by model.unreadable.collectAsStateWithLifecycle()
    var searching by rememberSaveable { mutableStateOf(false) }
    val query = rememberTextFieldState()
    val stopSearching = {
        searching = false
        query.clearText()
    }
    BackHandler(searching, stopSearching)
    val locale = LocalConfiguration.current.locales[0]
    val listed = remember(notes, settings, locale) {
        notes?.let { all -> sort(all, settings, locale).sortedByDescending { it.id in settings.pinned } }
    }
    val text = if (searching) query.text.toString().trim() else ""
    val shown by produceState<List<TextCache.Found>?>(null, listed, text) {
        value = if (text.isEmpty()) listed?.map { TextCache.Found(it, null) } else listed?.let { model.texts.search(it, text) }
    }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val failed = LocalResources.current.getString(R.string.message_failed)
    var chosen by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            if (searching) SearchBar(query, stopSearching)
            else TopAppBar(
                title = { Text(stringResource(R.string.widget_choose_title), Modifier.semantics { heading() }) },
                navigationIcon = { IconAction(R.drawable.ic_back, stringResource(R.string.back), onClose) },
                actions = { IconAction(R.drawable.ic_search, stringResource(R.string.search)) { searching = true } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.surface,
    ) { padding ->
        val found = shown
        when {
            unreadable && notes == null -> CenteredHint(stringResource(R.string.database_unreadable), Modifier.padding(padding))
            found == null -> {}
            found.isEmpty() -> CenteredHint(
                if (text.isEmpty()) stringResource(R.string.widget_no_notes) else stringResource(R.string.nothing_found, text),
                Modifier.padding(padding),
            )
            else -> LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = padding) {
                items(found, { it.note.id }) { item ->
                    Choice(model, item, settings) {
                        if (chosen) return@Choice   // only the first of two quick taps
                        chosen = true
                        onChoose(item.note) {
                            chosen = false
                            scope.launch { snackbar.showSnackbar(failed) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Choice(model: AppModel, item: TextCache.Found, settings: Settings, onClick: () -> Unit) {
    val preview by produceState(model.texts.known(item.note.text), item.note.text) { value = model.texts.preview(item.note.text) }
    val beginning = item.excerpt?.text ?: (preview as? TextCache.Preview.Text)?.text?.takeIf { settings.previews }
    val font = settings.listTypeface.family
    Column(
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        Arrangement.Center,
    ) {
        Text(item.note.name, fontFamily = font, style = MaterialTheme.typography.titleMedium.ofUser())
        if (!beginning.isNullOrEmpty()) Text(
            beginning,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontFamily = font,
            overflow = TextOverflow.Ellipsis,
            maxLines = 1,
            style = MaterialTheme.typography.bodyMedium.ofUser(),
        )
    }
}
