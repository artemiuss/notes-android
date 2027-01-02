package io.github.artemiuss.notes.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.sync.Deletion
import io.github.artemiuss.notes.sync.Mark
import io.github.artemiuss.notes.sync.Saved
import kotlinx.coroutines.launch

/**
 * Keeps the session while the activity is recreated. The saved state has only the place of the text, because its size
 * is limited: after the process was stopped, the text comes from the note.
 */
internal class EditorViewModel(
    private val editors: Editors,
    private val saved: SavedStateHandle,
    route: EditorRoute,
    newName: String,
) : ViewModel() {
    /**
     * The process was stopped after something was typed in a new note, but before its ID was in the saved state. The
     * text is in the list, and an empty editor would look as if it were lost.
     */
    val closed: Boolean =
        saved.get<Boolean>(STARTED) == true && saved.get<String>(NOTE) == null && !editors.exists(saved[SESSION])

    val session: EditorSession =
        editors.open(saved[NOTE] ?: route.noteId, saved[SESSION] ?: route.session, newName)

    val isNew: Boolean get() = session.isBlank

    init {
        val place = saved.get<IntArray>(PLACE)
        if (place != null && saved.get<String>(SESSION) != session.key) {
            session.selectionStart = place[0]
            session.selectionEnd = place[1]
            session.top = place[2]
            session.focused = place[3] == 1
            session.keyboard = place[4] == 1
        }
        saved[SESSION] = session.key
        viewModelScope.launch {
            session.state.collect {
                saved[NOTE] = session.noteId
                if (it.unsaved) saved[STARTED] = true
            }
        }
    }

    /** Called before the state of the activity is saved. */
    fun rememberPlace() {
        fun Boolean.toInt() = if (this) 1 else 0
        saved[PLACE] = session.run { intArrayOf(selectionStart, selectionEnd, top, focused.toInt(), keyboard.toInt()) }
    }

    /** Also for closing the app: the save does not depend on this screen. */
    fun save() {
        session.saveSoon()
    }

    override fun onCleared() = editors.close(session)

    private companion object {
        const val NOTE = "note"
        const val SESSION = "session"
        const val STARTED = "started"
        const val PLACE = "place"
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun EditorScreen(
    model: AppModel,
    editor: EditorViewModel,
    settings: Settings,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onVersions: (String) -> Unit,
    onCompare: (route: Any) -> Unit,
    onSync: () -> Unit,
    onOpen: (String) -> Unit,
) {
    val session = editor.session
    val state by session.state.collectAsStateWithLifecycle()
    val connection by model.services.connection.state.collectAsStateWithLifecycle()
    var renaming by rememberSaveable { mutableStateOf(false) }
    var fullScreen by rememberSaveable { mutableStateOf(false) }
    var wantsToRead by rememberSaveable { mutableStateOf(false) }
    val readingPlace = rememberLazyListState()
    val tools = NoteTools.remember(model::show)

    val view = LocalView.current
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        session.keyboard = ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        editor.rememberPlace()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { editor.save() }
    LaunchedEffect(editor) { if (editor.closed) onBack() }

    val editable = state.content == EditorContent.Editable
    val noteId = state.note?.id
    val compare = compareAction(model, noteId, onCompare)
    // In a .txt file, the characters of Markdown may mean something else.
    val readable = editable && state.name.endsWith(".md", ignoreCase = true)
    val reading = readable && wantsToRead
    val scope = rememberCoroutineScope()
    val scroll = when {
        reading || state.content is EditorContent.ReadOnly -> remember(readingPlace) { ReadingScroll(readingPlace, scope) }
        editable -> tools.field
        else -> null
    }
    val finding = editable && !reading && tools.find.open
    var asking by rememberSaveable { mutableStateOf(false) }
    val mustAsk = settings.confirmChanges && editable && state.changed
    // Sync can change the note while the question is on the screen, and the answer would be about another text.
    LaunchedEffect(mustAsk) { if (!mustAsk) asking = false }
    val leave = { if (mustAsk) asking = true else onBack() }
    SideEffect { session.asks = settings.confirmChanges }
    val context = LocalContext.current
    fun saveNow() {
        model.viewModelScope.launch { if (!session.accept()) model.show(Message(R.string.save_failed)) }
    }
    BackHandler(mustAsk) { asking = true }
    BackHandler(fullScreen) { fullScreen = false }
    BackHandler(finding, tools::stopFinding)
    if (fullScreen) HideSystemBars()
    Scaffold(
        topBar = {
            if (!fullScreen) TopAppBar(
                title = {
                    Column(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .clickable(
                                enabled = !state.removed && state.content != EditorContent.Loading,
                                onClickLabel = stringResource(R.string.rename),
                            ) { renaming = true },
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            state.name,
                            Modifier.semantics { heading() },
                            overflow = TextOverflow.MiddleEllipsis,
                            maxLines = 1,
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp, fontWeight = FontWeight.Medium).ofUser(),
                        )
                        Status(state, connection.folder != null)
                    }
                },
                navigationIcon = { IconAction(R.drawable.ic_back, stringResource(R.string.back), leave) },
                // Two or three lines have to fit, also with a large font.
                expandedHeight =
                    with(LocalDensity.current) { 24.sp.toDp() + 16.sp.toDp() * 2 + 12.dp }.coerceAtLeast(64.dp),
                actions = {
                    var open by remember { mutableStateOf(false) }
                    var boxes by remember { mutableStateOf(false) }
                    val close = { action: () -> Unit -> open = false; action() }
                    fun read() {
                        if (finding) tools.stopFinding()
                        tools.field?.hideKeyboard()
                        wantsToRead = true
                    }
                    // Five buttons would leave no room for the name.
                    val narrow = LocalConfiguration.current.run { screenWidthDp < 380 || fontScale > 1.3f && screenWidthDp < 600 }
                    // A little closer together than usual, because the name needs the room.
                    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 40.dp) {
                        if (readable) {
                            if (reading) IconAction(R.drawable.ic_edit, stringResource(R.string.edit_note)) { wantsToRead = false }
                            else if (!narrow) IconAction(R.drawable.ic_read, stringResource(R.string.read_note), ::read)
                        }
                        if (editable && !reading) {
                            UndoButtons(session, tools)
                            ToolButton(R.drawable.ic_save, stringResource(R.string.save), state.changed || state.unsaved, ::saveNow)
                        }
                    }
                    Box {
                        IconAction(R.drawable.ic_more, stringResource(R.string.more_options)) {
                            boxes = false
                            open = true
                        }
                        DropdownMenu(open, { open = false }) {
                            if (boxes) {
                                BoxMenu(tools) { close { tools.use(it) } }
                                return@DropdownMenu
                            }
                            if (narrow && readable && !reading) DropdownMenuItem(
                                { Text(stringResource(R.string.read_note)) },
                                { close(::read) },
                            )
                            if (scroll != null && scroll.canScroll) {
                                DropdownMenuItem(
                                    { Text(stringResource(R.string.scroll_to_end)) },
                                    { close { scroll.seek(1f) } },
                                )
                                DropdownMenuItem(
                                    { Text(stringResource(R.string.scroll_to_start)) },
                                    { close { scroll.seek(0f) } },
                                )
                            }
                            DropdownMenuItem(
                                { Text(stringResource(R.string.find_in_note)) },
                                { close { tools.startFinding(replacing = false) } },
                                enabled = editable && !reading,
                            )
                            DropdownMenuItem(
                                { Text(stringResource(R.string.replace_in_note)) },
                                { close { tools.startFinding(replacing = true) } },
                                enabled = editable && !reading,
                            )
                            if (editable && !reading && remember { tickedBoxes(session.text) != null }) DropdownMenuItem(
                                { Text(stringResource(R.string.boxes)) },
                                { boxes = true },
                            )
                            DropdownMenuItem(
                                { Text(stringResource(R.string.rename)) },
                                { close { renaming = true } },
                                enabled = !state.removed,
                            )
                            DropdownMenuItem(
                                { Text(stringResource(R.string.share)) },
                                { close { model.share(context, state.name, session.shownText()) } },
                                enabled = session.shownText() != null,
                            )
                            DropdownMenuItem(
                                { Text(stringResource(R.string.previous_versions)) },
                                { close { noteId?.let(onVersions) } },
                                enabled = noteId != null,
                            )
                            DropdownMenuItem(
                                { Text(stringResource(R.string.compare_with_other)) },
                                { close { compare?.invoke() } },
                                enabled = compare != null,
                            )
                            DropdownMenuItem(
                                { Text(stringResource(R.string.wrap_lines)) },
                                { close { model.changeSettings { it.copy(wrapLines = !it.wrapLines) } } },
                                Modifier.semantics {
                                    role = Role.Checkbox
                                    toggleableState = ToggleableState(settings.wrapLines)
                                },
                                trailingIcon = { Checkbox(settings.wrapLines, onCheckedChange = null) },
                            )
                            DropdownMenuItem(
                                { Text(stringResource(R.string.full_screen)) },
                                { close { fullScreen = true } },
                                enabled = session.shownText() != null,
                            )
                            DropdownMenuItem(
                                { Text(stringResource(R.string.delete)) },
                                {
                                    close {
                                        // The screen closes only when the text is safe in the trash.
                                        model.viewModelScope.launch {
                                            val deletion = session.delete()
                                            model.deleted(deletion)
                                            if (deletion != null && deletion != Deletion.Changed) onBack()
                                        }
                                    }
                                },
                                enabled = !state.removed,
                            )
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar, Modifier.imePadding()) },
        containerColor = MaterialTheme.colorScheme.surface,
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
            if (finding) FindBar(tools)
            Banners(model, session, state, onVersions, compare, onSync, onOpen)
            Box(Modifier.weight(1f), Alignment.TopStart) {
                when (val content = state.content) {
                    EditorContent.Loading -> {}
                    EditorContent.Editable ->
                        if (reading) MarkdownText(session.text, settings, { model.show(Message(it)) }, state = readingPlace)
                        else NoteTextField(session, settings, readable, focus = remember { editor.isNew }, tools, WindowInsets.isImeVisible, onSave = ::saveNow, onLink = { address ->
                            openAddress(context, address)?.let { model.show(Message(it)) }
                        })

                    is EditorContent.ReadOnly -> ReadOnlyText(content.text, settings, state = readingPlace)
                    EditorContent.Damaged -> CenteredHint(stringResource(R.string.damaged_explanation))
                    EditorContent.Missing -> CenteredHint(stringResource(R.string.note_missing))
                }
                if (scroll != null) NoteScrollbar(scroll, fullScreen)
                if (fullScreen) LeaveFullScreen { fullScreen = false }
            }
            if (settings.symbolRow && editable && !reading && !finding && WindowInsets.isImeVisible) SymbolRow(tools)
        }
    }

    if (asking && mustAsk) SaveDialog(
        isNew = session.isUnconfirmed,
        onSave = {
            asking = false
            saveNow()
            onBack()
        },
        onDiscard = {
            asking = false
            // The screen closes only when the text from before is back.
            model.viewModelScope.launch {
                val discarded = session.discard()
                model.discarded(discarded)
                if (discarded != null && discarded.deleted != Deletion.Changed) onBack()
            }
        },
        onDismiss = { asking = false },
    )
    if (renaming && (editable || noteId != null)) {
        RenameDialog(
            state.name,
            onRename = {
                model.viewModelScope.launch {
                    if (!session.rename(it)) model.show(Message(R.string.message_failed))
                }
            },
            onDismiss = { renaming = false },
        )
    }
}

/** Takes the place of the menu that it is opened from. */
@Composable
private fun BoxMenu(tools: NoteTools, onUse: (BoxTool) -> Unit) {
    val field = tools.field ?: return
    val selected = field.selection().run { first != second }
    Text(
        stringResource(if (selected) R.string.boxes_selected else R.string.boxes_everywhere),
        Modifier.padding(horizontal = 12.dp, vertical = 8.dp).semantics { heading() },
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelLarge,
    )
    val ticked = remember { tickedBoxes(field.text) == true }
    @Composable
    fun item(text: Int, tool: BoxTool) = DropdownMenuItem({ Text(stringResource(text)) }, { onUse(tool) }, enabled = ticked)
    item(R.string.boxes_move_done, BoxTool.MOVE_DONE)
    item(R.string.boxes_uncheck, BoxTool.UNCHECK)
    item(R.string.boxes_delete_done, BoxTool.DELETE_DONE)
}

@Composable
private fun SaveDialog(isNew: Boolean, onSave: () -> Unit, onDiscard: () -> Unit, onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.save_question)) },
    text = { Text(stringResource(if (isNew) R.string.save_question_new else R.string.save_question_text)) },
    confirmButton = { Button(onSave) { Text(stringResource(R.string.save)) } },
    dismissButton = {
        TextButton(onDiscard) { Text(stringResource(R.string.do_not_save)) }
        TextButton(onDismiss) { Text(stringResource(R.string.cancel)) }
    },
)

/** More would push the text off a small screen with a large font. */
private const val STATUS_LINES = 2

@Composable
private fun Status(state: EditorState, hasFolder: Boolean) {
    val note = state.note
    when {
        state.saveFailed -> PlainStatus(R.string.editor_not_saved)
        state.unsaved -> PlainStatus(R.string.editor_saving)
        note == null -> {}
        else -> {
            // Marks have a banner below, so here only the way to Drive is shown.
            val upload = if (state.content == EditorContent.Damaged) NoteState.DAMAGED else note.copy(mark = null).state(hasFolder)
            StateLabel(upload, text = stringResource(if (upload == NoteState.WAITING) R.string.editor_waiting else upload.text), lines = STATUS_LINES)
        }
    }
}

@Composable
private fun PlainStatus(text: Int) = Text(
    stringResource(text),
    overflow = TextOverflow.Ellipsis,
    maxLines = STATUS_LINES,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    style = MaterialTheme.typography.bodySmall,
)

/** What happened to the note and what the user can do about it. */
@Composable
private fun Banners(
    model: AppModel,
    session: EditorSession,
    state: EditorState,
    onVersions: (String) -> Unit,
    onCompare: (() -> Unit)?,
    onSync: () -> Unit,
    onOpen: (String) -> Unit,
) {
    val note = state.note
    @Composable
    fun compare() = onCompare?.let { BannerButton(R.string.compare, onClick = it) }
    if (state.saveFailed) {
        Banner(R.drawable.ic_warning, stringResource(R.string.save_failed), problem = true) {
            BannerButton(R.string.try_again, problem = true) { session.saveAgain() }
        }
    }
    when (state.notice) {
        EditorNotice.CONTINUES_IN_NEW_NOTE ->
            Banner(R.drawable.ic_info, stringResource(R.string.notice_new_note, state.name)) {
                BannerButton(R.string.got_it, onClick = session::dismissNotice)
            }
        EditorNotice.CONTINUES_IN_CONFLICT_COPY ->
            Banner(R.drawable.ic_conflict, stringResource(R.string.notice_conflict_copy)) {
                compare()
                BannerButton(R.string.got_it) {
                    session.dismissNotice()
                    note?.let { model.markSeen(it.id) }
                }
            }
        null -> {}
    }
    if (state.removed && !state.unsaved && state.content == EditorContent.Editable) {
        Banner(R.drawable.ic_trashed, stringResource(R.string.notice_removed))
    }
    val content = state.content
    if (content is EditorContent.ReadOnly) {
        val text = when (content.reason) {
            TextFormat.Reason.NOT_UTF8 -> R.string.read_only_not_utf8
            TextFormat.Reason.TOO_LARGE -> R.string.read_only_too_large
        }
        // A copy that is too large could not be edited either.
        val canCopy = note != null && content.reason == TextFormat.Reason.NOT_UTF8 &&
            remember(content) { content.text.encodeToByteArray().size <= TextFormat.MAX_BYTES }
        Banner(R.drawable.ic_info, stringResource(text), actions = if (!canCopy) null else {
            { BannerButton(R.string.copy_as_utf8) { model.copyAsUtf8(note) { onOpen(it.id) } } }
        })
    }
    if (note == null || state.notice == EditorNotice.CONTINUES_IN_CONFLICT_COPY) return
    @Composable
    fun gotIt() = BannerButton(R.string.got_it) { model.markSeen(note.id) }
    when (note.mark) {
        Mark.CONFLICT_PHONE -> Banner(R.drawable.ic_conflict, stringResource(R.string.mark_conflict_phone)) { compare(); gotIt() }
        Mark.CONFLICT_DRIVE -> Banner(R.drawable.ic_conflict, stringResource(R.string.mark_conflict_drive)) { compare(); gotIt() }
        Mark.RECOVERED -> {
            val saved by model.saved.collectAsStateWithLifecycle()
            // With several overwritten texts, the original note has the mark and the texts are among its versions.
            val several = saved.orEmpty().any { it.noteId == note.id && it.kind == Saved.Kind.OVERWRITTEN }
            Banner(
                R.drawable.ic_recovered,
                stringResource(if (several) R.string.mark_recovered_several else R.string.mark_recovered),
            ) {
                if (several) BannerButton(R.string.previous_versions) { onVersions(note.id) }
                gotIt()
            }
        }
        Mark.NOT_IN_DRIVE -> Banner(R.drawable.ic_missing, stringResource(R.string.not_in_drive_explanation), problem = true) {
            BannerButton(R.string.decide, problem = true, onSync)
        }
        Mark.REMOVAL_ASKED -> Banner(R.drawable.ic_removal, stringResource(R.string.mark_removal_asked), problem = true) {
            BannerButton(R.string.decide, problem = true, onSync)
        }
        Mark.REMOVAL_APPROVED, null -> {}
    }
}

internal tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
