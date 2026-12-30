package io.github.artemiuss.notes.ui

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.sync.Note
import io.github.artemiuss.notes.sync.SyncResult
import io.github.artemiuss.notes.ui.AppModel.Companion.removalsAsked
import io.github.artemiuss.notes.updates.Release
import java.text.Collator
import java.util.Locale
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NoteListScreen(
    model: AppModel,
    settings: Settings,
    snackbar: SnackbarHostState,
    onOpen: (String) -> Unit,
    onNew: () -> Unit,
    onUnsaved: (EditorSession) -> Unit,
    onVersions: (String) -> Unit,
    onSync: () -> Unit,
    onTrash: () -> Unit,
    onSettings: () -> Unit,
    onConnect: (onlySignIn: Boolean) -> Unit,
) {
    val notes by model.notes.collectAsStateWithLifecycle()
    val connection by model.services.connection.state.collectAsStateWithLifecycle()
    val sync by model.services.sync.status.collectAsStateWithLifecycle()
    val update by model.update.collectAsStateWithLifecycle()
    val stranded by model.editors.stranded.collectAsStateWithLifecycle()
    var searching by rememberSaveable { mutableStateOf(false) }
    val query = rememberTextFieldState()
    val stopSearching = {
        searching = false
        query.clearText()
    }
    BackHandler(searching, stopSearching)

    val locale = LocalConfiguration.current.locales[0]
    val sorted = remember(notes, settings.sortBy, settings.ascending, locale) { notes?.let { sort(it, settings, locale) } }
    val listed = remember(sorted, settings.pinned) { sorted?.sortedByDescending { it.id in settings.pinned } }
    val text = if (searching) query.text.toString().trim() else ""
    val found by produceState<Pair<String, List<TextCache.Found>>?>(null, sorted, text) {
        if (text.isEmpty() || sorted == null) {
            value = null
            return@produceState
        }
        if (value != null) delay(150)   // while the user types
        value = text to model.texts.search(sorted, text)
    }

    Scaffold(
        topBar = {
            if (searching) SearchBar(query, stopSearching)
            else ListBar(notes.orEmpty().count { it.needsAttention }, { searching = true }, onSync, onTrash, onSettings)
        },
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            if (!searching) FloatingActionButton(onNew) {
                Icon(painterResource(R.drawable.ic_add), stringResource(R.string.new_note))
            }
        },
        containerColor = MaterialTheme.colorScheme.surface,
    ) { padding ->
        val direction = LocalLayoutDirection.current
        Column(
            Modifier.fillMaxSize().padding(
                start = padding.calculateStartPadding(direction),
                top = padding.calculateTopPadding(),
                end = padding.calculateEndPadding(direction),
            ),
        ) {
            if (!searching) {
                ListBanner(
                    unsaved = stranded.firstOrNull(),
                    removals = notes.orEmpty().removalsAsked().size,
                    signInNeeded = (sync.lastResult as? SyncResult.Stopped)?.reason == SyncResult.Reason.SIGN_IN_NEEDED,
                    update = update?.takeIf { settings.dailyCheck },
                    signedIn = connection.account != null,
                    hasFolder = connection.folder != null,
                    onUnsaved, onSync, model, onConnect,
                )
                SortBar(settings, model::changeSettings) {
                    val last = sync.lastRunAt
                    Text(
                        when {
                            sync.running -> stringResource(R.string.syncing)
                            last != null -> stringResource(R.string.last_sync, formatWhen(last))
                            else -> ""
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            val results = found
            val shown: List<TextCache.Found>? = when {
                text.isEmpty() -> remember(listed) { listed?.map { TextCache.Found(it, null) } }
                else -> results?.second
            }
            PullToSync(model, onConnect, enabled = !searching) {
                when {
                    shown == null -> {}
                    shown.isEmpty() && text.isNotEmpty() ->
                        CenteredHint(stringResource(R.string.nothing_found, results?.first.orEmpty()))
                    // Scrollable, so that it can be pulled as well.
                    shown.isEmpty() -> LazyColumn(Modifier.fillMaxSize()) {
                        item { CenteredHint(stringResource(R.string.no_notes), Modifier.fillParentMaxSize()) }
                    }
                    else -> {
                        val listState = rememberLazyListState()
                        // The order changes: begin at the top, not wherever the first visible note has gone.
                        var order by rememberSaveable { mutableStateOf("") }
                        val newOrder = "${settings.sortBy} ${settings.ascending} $text"
                        LaunchedEffect(newOrder) {
                            if (order.isNotEmpty() && order != newOrder) listState.scrollToItem(0)
                            order = newOrder
                        }
                        // The list keeps the first visible note in its place. At the top, a note pinned just now would
                        // appear above it, out of sight.
                        DisposableEffect(settings.pinned) {
                            if (listState.firstVisibleItemIndex == 0) {
                                listState.requestScrollToItem(0, listState.firstVisibleItemScrollOffset)
                            }
                            onDispose {}
                        }
                        LazyColumn(
                            Modifier.fillMaxSize().imePadding(),
                            listState,
                            // The last note can be scrolled out from under the button.
                            PaddingValues(bottom = padding.calculateBottomPadding() + if (searching) 0.dp else 88.dp),
                        ) {
                            itemsIndexed(shown, { _, it -> it.note.id }) { index, item ->
                                NoteRow(
                                    model, item, settings, connection.folder != null, sync.lastRunAt,
                                    onOpen = { onOpen(item.note.id) },
                                    onVersions = { onVersions(item.note.id) },
                                    Modifier.animateItem(),
                                )
                                if (settings.separators && index < shown.lastIndex) HorizontalDivider(
                                    Modifier.padding(horizontal = 16.dp),
                                    Dp.Hairline,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun sort(notes: List<Note>, settings: Settings, locale: Locale): List<Note> {
    val collator = Collator.getInstance(locale)
    val byName = Comparator<Note> { a, b -> collator.compare(a.name, b.name) }.thenBy { it.id }
    val order = if (settings.sortBy == SortBy.NAME) byName else compareBy<Note> { it.editedAt }.then(byName.reversed())
    return notes.sortedWith(if (settings.ascending) order else order.reversed())
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ListBar(attention: Int, onSearch: () -> Unit, onSync: () -> Unit, onTrash: () -> Unit, onSettings: () -> Unit) =
    TopAppBar(
        title = { Text(stringResource(R.string.notes), Modifier.semantics { heading() }) },
        actions = {
            IconAction(R.drawable.ic_search, stringResource(R.string.search), onSearch)
            val description =
                if (attention == 0) stringResource(R.string.sync)
                else pluralStringResource(R.plurals.sync_attention, attention, attention)
            IconButton(onSync, Modifier.semantics { contentDescription = description }) {
                BadgedBox(badge = { if (attention > 0) Count(attention) }) { PlainIcon(R.drawable.ic_sync) }
            }
            Box {
                var open by remember { mutableStateOf(false) }
                IconAction(R.drawable.ic_more, stringResource(R.string.more_options)) { open = true }
                DropdownMenu(open, { open = false }) {
                    DropdownMenuItem({ Text(stringResource(R.string.trash)) }, { open = false; onTrash() })
                    DropdownMenuItem({ Text(stringResource(R.string.settings)) }, { open = false; onSettings() })
                }
            }
        },
    )

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SearchBar(query: TextFieldState, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    var focused by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        // Not again when the user comes back from a note.
        if (!focused) focus.requestFocus()
        focused = true
    }
    TopAppBar(
        title = {
            TextField(
                query,
                Modifier.fillMaxWidth().focusRequester(focus),
                textStyle = MaterialTheme.typography.bodyLarge,
                placeholder = { Text(stringResource(R.string.search_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                lineLimits = TextFieldLineLimits.SingleLine,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
            )
        },
        navigationIcon = { IconAction(R.drawable.ic_back, stringResource(R.string.close_search), onClose) },
        actions = {
            if (query.text.isNotEmpty()) IconAction(R.drawable.ic_close, stringResource(R.string.clear)) { query.clearText() }
        },
    )
}

/** The most important thing only, so that the list keeps its place on the screen. */
@Composable
private fun ListBanner(
    unsaved: EditorSession?,
    removals: Int,
    signInNeeded: Boolean,
    update: Release?,
    signedIn: Boolean,
    hasFolder: Boolean,
    onUnsaved: (EditorSession) -> Unit,
    onSync: () -> Unit,
    model: AppModel,
    onConnect: (onlySignIn: Boolean) -> Unit,
) = when {
    unsaved != null -> Banner(
        R.drawable.ic_warning, stringResource(R.string.banner_unsaved, unsaved.state.collectAsStateWithLifecycle().value.name),
        problem = true,
    ) { BannerButton(R.string.open, problem = true) { onUnsaved(unsaved) } }
    removals > 0 -> Banner(
        R.drawable.ic_removal, pluralStringResource(R.plurals.banner_removals, removals, removals), problem = true,
    ) { BannerButton(R.string.decide, problem = true, onSync) }
    signInNeeded -> Banner(R.drawable.ic_warning, stringResource(R.string.banner_sign_in)) {
        BannerButton(R.string.sign_in) { onConnect(true) }
    }
    // Goes away for good after a tap, while the next ones stay for as long as somebody uses the app without Drive.
    update != null -> UpdateBanner(model, update)
    !signedIn -> Banner(R.drawable.ic_phone, stringResource(R.string.banner_not_connected)) {
        BannerButton(R.string.connect) { onConnect(false) }
    }
    !hasFolder -> Banner(R.drawable.ic_folder, stringResource(R.string.banner_no_folder)) {
        BannerButton(R.string.choose_folder) { onConnect(false) }
    }
    else -> {}
}

@Composable
private fun SortBar(settings: Settings, change: ((Settings) -> Settings) -> Unit, status: @Composable () -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 4.dp, end = 16.dp),
    Arrangement.SpaceBetween,
    Alignment.CenterVertically,
) {
    data class Order(val by: SortBy, val ascending: Boolean, val label: Int)

    val orders = listOf(
        Order(SortBy.DATE, false, R.string.sort_newest),
        Order(SortBy.DATE, true, R.string.sort_oldest),
        Order(SortBy.NAME, true, R.string.sort_a_z),
        Order(SortBy.NAME, false, R.string.sort_z_a),
    )
    Box {
        var open by remember { mutableStateOf(false) }
        val current = orders.first { it.by == settings.sortBy && it.ascending == settings.ascending }
        val description = stringResource(R.string.sorted, stringResource(current.label))
        TextButton({ open = true }, Modifier.semantics { contentDescription = description }) {
            Text(stringResource(if (settings.sortBy == SortBy.DATE) R.string.date else R.string.name))
            PlainIcon(
                if (settings.ascending) R.drawable.ic_up else R.drawable.ic_down,
                Modifier.padding(start = 8.dp).size(18.dp),
            )
        }
        DropdownMenu(open, { open = false }) {
            for (order in orders) DropdownMenuItem(
                { Text(stringResource(order.label)) },
                {
                    open = false
                    change { it.copy(sortBy = order.by, ascending = order.ascending) }
                },
                trailingIcon = { if (order == current) Icon(painterResource(R.drawable.ic_done), stringResource(R.string.sort_selected)) },
            )
        }
    }
    status()
}

/** Does not grow with the font: the round button would cut it off. The button's description has the number too. */
@Composable
private fun Count(number: Int) = Badge {
    val text = formatNumber(number, LocalConfiguration.current.locales[0])
    with(LocalDensity.current) { Text(text, fontSize = 11.dp.toSp(), lineHeight = 16.dp.toSp()) }
}

@Composable
private fun NoteRow(
    model: AppModel,
    item: TextCache.Found,
    settings: Settings,
    hasFolder: Boolean,
    lastSync: Long?,
    onOpen: () -> Unit,
    onVersions: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val note = item.note
    val pinned = note.id in settings.pinned
    val font = settings.listTypeface.family
    // Read even without previews, because damage must be visible. A new sync may have repaired it.
    val preview by produceState(model.texts.known(note.text), note.text, lastSync) { value = model.texts.preview(note.text) }
    var menu by remember { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val match = SpanStyle(colors.primary, fontWeight = FontWeight.Medium)
    val context = LocalContext.current
    val compact = LocalCompact.current
    val state = note.state(hasFolder, preview == TextCache.Preview.Damaged)
    val bytes = (preview as? TextCache.Preview.Text)?.bytes?.takeIf { settings.sizes }
    val size = bytes?.let { Formatter.formatShortFileSize(context, it.toLong()) }
    val time = formatDateAndTime(context, LocalConfiguration.current.locales[0], note.editedAt)
    val facts = listOfNotNull(size, time).joinToString(" · ")
    val excerpt = item.excerpt
    val text = when {
        preview == TextCache.Preview.Damaged -> null
        excerpt != null -> buildAnnotatedString {
            append(excerpt.text)
            addStyle(match, excerpt.start, excerpt.end)
        }
        settings.previews -> buildAnnotatedString { append((preview as? TextCache.Preview.Text)?.text.orEmpty()) }
        else -> null
    }

    @Composable
    fun Fact(text: String, modifier: Modifier = Modifier) =
        Text(text, modifier, color = colors.onSurfaceVariant, maxLines = 1, style = MaterialTheme.typography.bodySmall)

    @Composable
    fun Beginning(text: AnnotatedString, modifier: Modifier = Modifier) = Text(
        text,
        modifier,
        color = colors.onSurfaceVariant,
        fontFamily = font,
        overflow = TextOverflow.Ellipsis,
        maxLines = 1,
        style = MaterialTheme.typography.bodyMedium.ofUser(),
    )
    Box(modifier) {
        Column(
            Modifier.fillMaxWidth()
                .combinedClickable(
                    onLongClickLabel = stringResource(R.string.more_options),
                    onLongClick = { menu = true },
                    onClick = onOpen,
                )
                .heightIn(min = 48.dp)
                .padding(start = 16.dp, end = 16.dp, top = if (compact) 5.dp else 11.dp, bottom = if (compact) 6.dp else 12.dp),
            Arrangement.Center,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 16.dp)) {
                Row(Modifier.weight(1f).alignByBaseline(), Arrangement.spacedBy(6.dp)) {
                    if (pinned) Icon(
                        painterResource(R.drawable.ic_pin),
                        stringResource(R.string.pinned),
                        Modifier.alignBy { it.measuredHeight * 4 / 5 }.size(16.dp),
                        colors.primary,
                    )
                    Text(
                        buildAnnotatedString {
                            append(note.name)
                            item.name?.let { addStyle(match.copy(fontWeight = FontWeight.Bold), it.first, it.last + 1) }
                        },
                        Modifier.alignByBaseline(),
                        fontFamily = font,
                        style = MaterialTheme.typography.titleMedium.ofUser(),
                    )
                }
                // With a text below, a compact entry has the size and the date on the right side of its two lines.
                if (compact && text != null && size != null) Fact(size, Modifier.alignByBaseline())
                if (state.isQuiet) Icon(
                    painterResource(state.icon),
                    stringResource(state.text),
                    // In the middle of the letters, whose size changes with the font.
                    Modifier.alignBy { it.measuredHeight * 4 / 5 }.size(if (compact) 16.dp else 18.dp),
                    colors.onSurfaceVariant,
                )
            }
            if (compact && text != null) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Beginning(text, Modifier.weight(1f).alignByBaseline())
                Fact(time, Modifier.alignByBaseline())
            } else {
                Fact(facts, Modifier.padding(vertical = if (compact) 0.dp else 2.dp))
                if (text != null) Beginning(text)
            }
            if (!state.isQuiet) StateLabel(state, Modifier.padding(top = if (compact) 2.dp else 4.dp))
        }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem(
                { Text(stringResource(if (pinned) R.string.unpin else R.string.pin)) },
                { menu = false; model.setPinned(note, !pinned) },
            )
            DropdownMenuItem({ Text(stringResource(R.string.share)) }, { menu = false; model.share(context, note) })
            DropdownMenuItem({ Text(stringResource(R.string.rename)) }, { menu = false; renaming = true })
            DropdownMenuItem({ Text(stringResource(R.string.previous_versions)) }, { menu = false; onVersions() })
            DropdownMenuItem({ Text(stringResource(R.string.delete)) }, { menu = false; model.delete(note) })
        }
    }
    if (renaming) RenameDialog(note.name, { model.rename(note, it) }, { renaming = false })
}
