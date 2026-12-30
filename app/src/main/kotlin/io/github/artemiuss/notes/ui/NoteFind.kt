package io.github.artemiuss.notes.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.LayoutModifier
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.artemiuss.notes.R

/**
 * A search in the text of the open note, if wanted with a text to put in the place of the matches. What is entered and the
 * place are saved with the state of the activity.
 */
@Stable
internal class NoteFind(
    val query: TextFieldState,
    val replacement: TextFieldState,
    open: Boolean = false,
    replacing: Boolean = false,
    private var anchor: Int = 0,
    hadFocus: Boolean = false,
) {
    var open by mutableStateOf(open)
        private set

    /** Whether the second row is open. */
    var replacing by mutableStateOf(replacing)
        private set

    /** Whether the text had the focus before the search. */
    var hadFocus = hadFocus
        private set

    /** Where the matches start, in ascending order. All of them have the same [length]. */
    var matches: List<Int> by mutableStateOf(emptyList())
        private set
    var length = 0
        private set

    /** The index in [matches], or -1. */
    var current by mutableIntStateOf(-1)
        private set

    /** The keyboard comes only when the search begins, not when the activity is recreated. */
    var wantsFocus by mutableStateOf(false)

    private var text = ""
    private var searched = ""

    /** How the text writes what was entered. */
    private var spelling = ""

    /** Where the search goes on after the change that is being made, or -1. */
    private var next = -1

    /** What was pasted can have the line breaks of Windows, but the editor works with LF. */
    val newText: String get() = replacement.text.toString().replace("\r\n", "\n")

    /** The match nearest after [from] is the current one. If the search is open already, it goes on. */
    fun start(text: String, from: Int, hadFocus: Boolean, replacing: Boolean) {
        this.replacing = replacing || open && this.replacing
        if (open) {
            wantsFocus = true
            return
        }
        this.text = text
        anchor = from
        this.hadFocus = hadFocus
        wantsFocus = true
        open = true
    }

    fun stop() {
        open = false
        replacing = false
        query.clearText()
        replacement.clearText()
        text = ""
        search()
    }

    /** The matches have to fit the text at any time, so this does not wait. */
    fun textChanged(new: String) {
        if (!open || new == text) return
        val from = next
        next = -1
        if (from >= 0) anchor = from
        else if (text.isNotEmpty()) anchor = TextChange.between(text, new).move(anchor)
        text = new
        search(maxOf(from, 0))
    }

    /** Called before the current match becomes [length] other characters. They are not the next match. */
    fun replacing(length: Int) {
        next = matches[current] + length
    }

    /** Returns false if the query is still the same. */
    fun queryChanged(): Boolean = (query.text.toString() != searched).also { if (it) search() }

    /** No match goes over the position [from], so that replacing one after the other is the same as replacing all. */
    private fun search(from: Int = 0) {
        val entered = query.text.toString()
        // Not another one between two matches, or replacing one after the other would find more than replacing all.
        if (entered != searched || matches.isEmpty()) {
            spelling = if (text.contains(entered, ignoreCase = true)) entered else otherSpelling(entered, text) ?: entered
        }
        searched = entered
        length = spelling.length
        val other = spelling != entered
        matches = if (from == 0) findAll(text, spelling, letters = other)
            else findAll(text.substring(0, from), spelling, letters = other) + findAll(text, spelling, from, other)
        val next = matches.binarySearch(anchor).let { if (it >= 0) it else -it - 1 }
        current = if (next < matches.size) next else matches.indices.firstOrNull() ?: -1
    }

    /** After the last match comes the first one. */
    fun step(by: Int) {
        if (matches.isEmpty()) return
        current = (current + by).mod(matches.size)
        anchor = matches[current]
    }

    fun firstEndingAfter(position: Int): Int =
        matches.binarySearch(position - length + 1).let { if (it >= 0) it else -it - 1 }

    companion object {
        @Composable
        fun remember(): NoteFind {
            val query = rememberTextFieldState()
            val replacement = rememberTextFieldState()
            return rememberSaveable(
                saver = listSaver(
                    save = { listOf<Any>(it.open, it.replacing, it.anchor, it.hadFocus) },
                    restore = { NoteFind(query, replacement, it[0] as Boolean, it[1] as Boolean, it[2] as Int, it[3] as Boolean) },
                ),
            ) { NoteFind(query, replacement) }
        }
    }
}

@Composable
internal fun FindBar(tools: NoteTools) {
    val find = tools.find
    val (query, replacement) = remember { FocusRequester() to FocusRequester() }
    LaunchedEffect(find, find.wantsFocus) {
        if (!find.wantsFocus) return@LaunchedEffect
        // Without a query, the replacement cannot be of any use yet.
        (if (find.replacing && find.query.text.isNotEmpty()) replacement else query).requestFocus()
        find.wantsFocus = false
    }
    LaunchedEffect(find) {
        snapshotFlow { find.query.text }.collect { if (find.queryChanged()) tools.showMatch() }
    }
    // A phone on its side has no room for a second row.
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = if (wide) 2 else 1) {
            QueryRow(tools, Modifier.weight(1f), query)
            if (find.replacing) ReplacementRow(tools, Modifier.weight(1f), replacement)
        }
    }
}

/** The buttons move below the field if there is no room: on a small screen with a large font or with very many matches. */
@Composable
private fun QueryRow(tools: NoteTools, modifier: Modifier, focus: FocusRequester) = FieldAndButtons(modifier) {
    val find = tools.find
    FindField(find.query, R.string.find_in_note, find.replacing, Modifier.weight(1f).then(FitsInto(80.dp)).focusRequester(focus), ImeAction.Search) {
        tools.findNext(1)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (find.query.text.isNotEmpty()) Text(
            stringResource(R.string.find_position, find.current + 1, find.matches.size),
            Modifier.padding(end = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            style = MaterialTheme.typography.bodyMedium,
        )
        val found = find.matches.isNotEmpty()
        ToolButton(R.drawable.ic_up, stringResource(R.string.find_previous), found) { tools.findNext(-1) }
        ToolButton(R.drawable.ic_down, stringResource(R.string.find_next), found) { tools.findNext(1) }
        ToolButton(R.drawable.ic_close, stringResource(R.string.close_search), true, tools::stopFinding)
    }
}

@Composable
private fun ReplacementRow(tools: NoteTools, modifier: Modifier, focus: FocusRequester) = FieldAndButtons(modifier) {
    val find = tools.find
    // The key of the keyboard only closes it. It would be too easy to change a text that is behind the keyboard.
    FindField(find.replacement, R.string.replace_with, true, Modifier.weight(1f).then(FitsInto(150.dp)).focusRequester(focus), ImeAction.Done)
    Row {
        val found = find.matches.isNotEmpty()
        TextButton(tools::replaceMatch, enabled = found) { Text(stringResource(R.string.replace), maxLines = 1) }
        val all = stringResource(R.string.replace_all)
        TextButton(tools::replaceAll, Modifier.semantics { contentDescription = all }, enabled = found) {
            Text(stringResource(R.string.replace_all_short), Modifier.clearAndSetSemantics {}, maxLines = 1)
        }
    }
}

@Composable
private fun FieldAndButtons(modifier: Modifier, content: @Composable FlowRowScope.() -> Unit) =
    FlowRow(modifier, horizontalArrangement = Arrangement.End, itemVerticalAlignment = Alignment.CenterVertically, content = content)

/** By itself, a text field asks for 280 dp, so that a FlowRow would put the buttons below it on every phone. */
private data class FitsInto(val width: Dp) : LayoutModifier {
    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult =
        measurable.measure(constraints).run { layout(width, height) { place(0, 0) } }

    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int): Int = width.roundToPx()
}

/** With [labelled], the name of the field is also there when something is entered. */
@Composable
private fun FindField(
    state: TextFieldState,
    name: Int,
    labelled: Boolean,
    modifier: Modifier,
    action: ImeAction,
    onAction: (() -> Unit)? = null,
) {
    val title = @Composable { Text(stringResource(name), maxLines = 1, overflow = TextOverflow.Ellipsis) }
    TextField(
        state,
        modifier,
        textStyle = MaterialTheme.typography.bodyLarge,
        label = if (labelled) { { title() } } else null,
        placeholder = if (labelled) null else title,
        lineLimits = TextFieldLineLimits.SingleLine,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = action),
        onKeyboardAction = onAction?.let { { _ -> it() } },
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

@Composable
internal fun ToolButton(icon: Int, description: String, enabled: Boolean, onClick: () -> Unit) =
    IconButton(onClick, enabled = enabled) { Icon(painterResource(icon), description) }
