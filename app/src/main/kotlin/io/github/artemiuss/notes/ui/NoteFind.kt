package io.github.artemiuss.notes.ui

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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.artemiuss.notes.R

/** A search in the text of the open note. Only the query and the place are saved with the state of the activity. */
@Stable
internal class NoteFind(
    val query: TextFieldState,
    open: Boolean = false,
    private var anchor: Int = 0,
    hadFocus: Boolean = false,
) {
    var open by mutableStateOf(open)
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
    var wantsFocus = false

    private var text = ""
    private var searched = ""

    /** The match nearest after [from] is the current one. */
    fun start(text: String, from: Int, hadFocus: Boolean) {
        this.text = text
        anchor = from
        this.hadFocus = hadFocus
        wantsFocus = true
        open = true
    }

    fun stop() {
        open = false
        query.clearText()
        text = ""
        search()
    }

    /** The matches have to fit the text at any time, so this does not wait. */
    fun textChanged(new: String) {
        if (!open || new == text) return
        if (text.isNotEmpty()) anchor = TextChange.between(text, new).move(anchor)
        text = new
        search()
    }

    /** Returns false if the query is still the same. */
    fun queryChanged(): Boolean = (query.text.toString() != searched).also { if (it) search() }

    private fun search() {
        searched = query.text.toString()
        length = searched.length
        matches = findAll(text, searched)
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
            return rememberSaveable(
                saver = listSaver(
                    save = { listOf<Any>(it.open, it.anchor, it.hadFocus) },
                    restore = { NoteFind(query, it[0] as Boolean, it[1] as Int, it[2] as Boolean) },
                ),
            ) { NoteFind(query) }
        }
    }
}

@Composable
internal fun FindBar(tools: NoteTools) {
    val find = tools.find
    val focus = remember { FocusRequester() }
    LaunchedEffect(find) {
        if (find.wantsFocus) focus.requestFocus()
        find.wantsFocus = false
        snapshotFlow { find.query.text }.collect { if (find.queryChanged()) tools.showMatch() }
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextField(
                find.query,
                Modifier.weight(1f).focusRequester(focus),
                textStyle = MaterialTheme.typography.bodyLarge,
                placeholder = { Text(stringResource(R.string.find_in_note), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                onKeyboardAction = { tools.findNext(1) },
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
            )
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
}

@Composable
internal fun ToolButton(icon: Int, description: String, enabled: Boolean, onClick: () -> Unit) =
    IconButton(onClick, enabled = enabled) { Icon(painterResource(icon), description) }
