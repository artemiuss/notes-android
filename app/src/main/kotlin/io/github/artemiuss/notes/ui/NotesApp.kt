package io.github.artemiuss.notes.ui

import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import io.github.artemiuss.notes.AppServices
import io.github.artemiuss.notes.DriveFolder
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.updates.UpdateDialog
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable
internal data object NoteListRoute

/** Without [noteId], a new note. [session] leads back to a text that could not be saved. */
@Serializable
internal data class EditorRoute(val noteId: String? = null, val session: String? = null)

@Serializable
internal data class VersionsRoute(val noteId: String)

@Serializable
internal data class SavedTextRoute(val savedId: String)

@Serializable
internal data object SyncRoute

@Serializable
internal data object TrashRoute

@Serializable
internal data object SettingsRoute

@Serializable
internal data object LicensesRoute

/** With [onlySignIn], the screen closes after the sign-in. */
@Serializable
internal data class ConnectRoute(val onlySignIn: Boolean = false)

/** Without a folder, the user wants to sign out. */
@Serializable
internal data class ChangeFolderRoute(val folderId: String? = null, val folderName: String? = null)

/** All screens. [services] and [settings] must be the same objects for the whole life of the process. */
@Composable
fun NotesApp(services: AppServices, settings: SettingsStore, lock: AppLock, screenLock: ScreenLock) {
    val model = viewModel { AppModel(services, settings) }
    WatchLock(lock) { model.settings.value?.appLock == true }
    LaunchedEffect(lock) { lock.notStored.collect { model.show(Message(R.string.message_setting_failed)) } }
    val current by model.settings.collectAsStateWithLifecycle()
    // The settings are there within a few milliseconds. Before that, the window shows its own background.
    val loaded = current ?: return
    val dark = when (loaded.theme) {
        Theme.SYSTEM -> isSystemInDarkTheme()
        Theme.LIGHT -> false
        Theme.DARK -> true
    }
    NotesTheme(dark) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
            CompositionLocalProvider(LocalCompact provides (loaded.density == ListDensity.COMPACT)) {
                val activity = LocalActivity.current
                SideEffect { activity?.hideInRecents(loaded.appLock) }
                val unreadable by model.unreadable.collectAsStateWithLifecycle()
                val notes by model.notes.collectAsStateWithLifecycle()
                // Both outlive the lock screen, and with them the open screens and their state.
                val navigation = rememberNavController()
                val states = rememberSaveableStateHolder()
                if (loaded.appLock && !lock.unlocked) LockScreen(model, lock, screenLock)
                // If it happens later, the screens stay, because the editor may still have an unsaved text.
                else if (unreadable && notes == null) CenteredHint(stringResource(R.string.database_unreadable))
                else states.SaveableStateProvider("screens") {
                    Screens(model, loaded, navigation) { model.turnLock(it, lock, screenLock) }
                    UpdateDialog(model)
                }
            }
        }
    }
}

/**
 * When a dialog over a note closes, Android brings the keyboard back for the text. If the answer has closed the note as
 * well, the keyboard would stay over the next screen, with nothing to type into and over the button for a new note.
 */
@Composable
private fun HideLeftKeyboard(navigation: NavHostController) {
    val view = LocalView.current
    val window = LocalWindowInfo.current
    LaunchedEffect(navigation, view, window) {
        // The first one was there before, for example before the phone was turned.
        navigation.currentBackStackEntryFlow.drop(1).collectLatest { entry ->
            if (entry.destination.hasRoute<EditorRoute>()) return@collectLatest
            entry.lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
            snapshotFlow { window.isWindowFocused }.first { it }
            view.context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(view.windowToken, 0)
        }
    }
}

@Composable
internal fun Screens(model: AppModel, settings: Settings, navigation: NavHostController, onAppLock: (Boolean) -> Unit) {
    val snackbar = remember { SnackbarHostState() }
    val resources = LocalResources.current
    LaunchedEffect(model, resources) {
        model.messages.collectLatest {
            val text = if (it.argument == null) resources.getString(it.text) else resources.getString(it.text, it.argument)
            if (!it.holds()) return@collectLatest
            val watching = launch {
                snapshotFlow(it.holds).first { holds -> !holds }
                snackbar.currentSnackbarData?.dismiss()
            }
            val result = try {
                snackbar.showSnackbar(
                    text,
                    it.action?.let(resources::getString),
                    duration = if (it.action == null) SnackbarDuration.Short else SnackbarDuration.Long,
                )
            } finally {
                watching.cancel()
            }
            if (result == SnackbarResult.ActionPerformed) it.onAction()
        }
    }
    LaunchedEffect(model, settings.lost) {
        if (settings.lost) model.show(
            Message(R.string.message_settings_lost, action = R.string.got_it) { model.changeSettings { it.copy(lost = false) } },
        )
    }
    // Only the first of two quick taps counts: after it, the screen is not resumed any more.
    fun ifResumed(action: () -> Unit) {
        if (navigation.currentBackStackEntry?.lifecycle?.currentState == Lifecycle.State.RESUMED) action()
    }
    fun open(route: Any) = ifResumed { navigation.navigate(route) }
    val back = { ifResumed { navigation.popBackStack() } }
    val openNote = { noteId: String -> open(EditorRoute(noteId)) }

    HideLeftKeyboard(navigation)

    // By the ID of their entry: while one screen moves away, two are there.
    val editors = remember { HashMap<String, EditorSession>() }
    OpenNotes(model, navigation) { editors[navigation.currentBackStackEntry?.id] }
    NavHost(navigation, startDestination = NoteListRoute) {
        composable<NoteListRoute> {
            NoteListScreen(
                model, settings, snackbar,
                onOpen = openNote,
                onNew = { open(EditorRoute()) },
                onUnsaved = { open(EditorRoute(it.noteId, it.key)) },
                onVersions = { open(VersionsRoute(it)) },
                onSync = { open(SyncRoute) },
                onTrash = { open(TrashRoute) },
                onSettings = { open(SettingsRoute) },
                onConnect = { open(ConnectRoute(onlySignIn = it)) },
            )
        }
        composable<EditorRoute> { entry ->
            val route = entry.toRoute<EditorRoute>()
            val newName = resources.getString(R.string.new_note_name)
            val editor = viewModel { EditorViewModel(model.editors, createSavedStateHandle(), route, newName) }
            DisposableEffect(entry, editor) {
                editors[entry.id] = editor.session
                onDispose { editors -= entry.id }
            }
            RememberOpenNote(model, editor.session) { navigation.currentBackStackEntry == entry }
            EditorScreen(
                model, editor, settings, snackbar,
                onBack = back,
                onVersions = { open(VersionsRoute(it)) },
                onCompare = ::open,
                onSync = { open(SyncRoute) },
                onOpen = openNote,
            )
        }
        composable<ChooseVersionRoute> { entry ->
            ChooseVersionScreen(model, entry.toRoute<ChooseVersionRoute>().noteId, snackbar, onBack = back, onCompare = ::open)
        }
        composable<CompareRoute> { entry ->
            val compare = viewModel { CompareViewModel(model, entry.toRoute<CompareRoute>()) }
            CompareScreen(
                compare, settings, snackbar,
                onBack = back,
                onOpen = openNote,
                onKept = {
                    // An editor below may show the note that is in the trash now.
                    if (navigation.currentBackStackEntry == entry) navigation.navigate(EditorRoute(it)) { popUpTo<NoteListRoute>() }
                },
            )
        }
        composable<VersionsRoute> { entry ->
            VersionsScreen(
                model, entry.toRoute<VersionsRoute>().noteId, snackbar,
                onBack = back,
                onView = { open(SavedTextRoute(it)) },
                onOpen = openNote,
            )
        }
        composable<SavedTextRoute> { entry ->
            SavedTextScreen(
                model, entry.toRoute<SavedTextRoute>().savedId, settings, snackbar,
                onBack = back,
                onCompare = ::open,
                onOpen = openNote,
            )
        }
        composable<TrashRoute> {
            TrashScreen(
                model, snackbar,
                onBack = back,
                onView = { open(SavedTextRoute(it)) },
                onOpen = openNote,
            )
        }
        composable<SyncRoute> {
            SyncScreen(
                model, snackbar,
                onBack = back,
                onOpen = openNote,
                onConnect = { open(ConnectRoute(onlySignIn = it)) },
            )
        }
        composable<SettingsRoute> {
            SettingsScreen(
                model, settings, snackbar,
                onBack = back,
                onConnect = { open(ConnectRoute(onlySignIn = it)) },
                onSignOut = { open(ChangeFolderRoute()) },
                onLicenses = { open(LicensesRoute) },
                onAppLock = onAppLock,
            )
        }
        composable<LicensesRoute> { LicensesScreen(settings, snackbar, onBack = back) }
        composable<ConnectRoute> { entry ->
            val route = entry.toRoute<ConnectRoute>()
            val connect = viewModel { ConnectViewModel(services = model.services, createSavedStateHandle(), route.onlySignIn) }
            ConnectScreen(
                connect, snackbar,
                onBack = back,
                onDone = { navigation.popBackStack<ConnectRoute>(inclusive = true) },
                onFolder = { open(ChangeFolderRoute(it.id, it.name)) },
            )
        }
        composable<ChangeFolderRoute> { entry ->
            val route = entry.toRoute<ChangeFolderRoute>()
            val folder = route.folderId?.let { DriveFolder(it, route.folderName.orEmpty()) }
            val change = viewModel { ChangeFolderViewModel(model.services, model.editors, folder) }
            ChangeFolderScreen(
                change, snackbar,
                onBack = back,
                onSignIn = { open(ConnectRoute(onlySignIn = true)) },
                onDone = {
                    model.show(it)
                    navigation.popBackStack<NoteListRoute>(inclusive = false)
                },
            )
        }
    }
}
