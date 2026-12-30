package io.github.artemiuss.notes.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Opens notes that the user did not tap in the list: texts from other apps, new notes and widgets on the home screen, and
 * the note that was open last. [current] is the note on the screen.
 */
@Composable
internal fun OpenNotes(model: AppModel, navigation: NavHostController, current: () -> EditorSession?) {
    // Stays false when Android restores the app, which brings back the open screens by itself.
    var fresh by rememberSaveable { mutableStateOf(true) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(model, navigation) {
        val received = model.editors.received
        fun atList() = navigation.currentDestination?.hasRoute<NoteListRoute>() == true
        if (fresh) {
            fresh = false
            val last = model.lastNote()
            if (last != null && received.value.isEmpty() && model.editors.requested.value == null && atList()) navigation.navigate(EditorRoute(last))
        }
        launch { navigation.currentBackStackEntryFlow.collect { if (atList()) model.rememberOpen(null) } }
        launch {
            model.editors.requested.collect { noteId ->
                if (noteId == null) return@collect
                lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
                if (model.editors.requested.value != noteId) return@collect   // the user has tapped another note since
                model.editors.request(null)
                if (current()?.noteId != noteId) navigation.navigate(EditorRoute(noteId))
            }
        }
        received.collect { waiting ->
            val session = waiting.firstOrNull() ?: return@collect
            lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
            if (session.isBlank && current()?.isBlank == true) {
                model.editors.discard(session)
                return@collect
            }
            session.save()   // if it fails, the editor says so and keeps trying
            navigation.navigate(EditorRoute(session.noteId, session.key))
            received.first { session !in it }
        }
    }
}

/** A new note has an ID only after the first save, and an edit can go on in another note. */
@Composable
internal fun RememberOpenNote(model: AppModel, session: EditorSession, isCurrent: () -> Boolean) {
    LaunchedEffect(model, session) {
        session.state.map { it.note?.id }.distinctUntilChanged().collect {
            // The screen lives a little longer than it is open: it still moves away after "Back".
            if (it != null && isCurrent()) model.rememberOpen(it)
        }
    }
}
