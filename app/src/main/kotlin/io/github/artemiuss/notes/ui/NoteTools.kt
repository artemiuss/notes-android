package io.github.artemiuss.notes.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import io.github.artemiuss.notes.R

/** Connects the buttons of the editor with the text field, which is not a part of Compose. */
@Stable
internal class NoteTools(val find: NoteFind) {
    /** Null while there is no text that can be changed. */
    var field: NoteEditText? = null

    fun startFinding() {
        field?.let { find.start(it.text, it.place(), it.field.isFocused) }
    }

    fun findNext(by: Int) {
        find.step(by)
        showMatch()
    }

    fun showMatch() {
        field?.showMatch()
    }

    /** If the user was typing before, it goes on at the match. */
    fun stopFinding() {
        val match = find.matches.getOrNull(find.current)?.plus(find.length)
        find.stop()
        field?.stopFinding(if (find.hadFocus) match else null, find.hadFocus)
    }

    companion object {
        @Composable
        fun remember(): NoteTools {
            val find = NoteFind.remember()
            return remember(find) { NoteTools(find) }
        }
    }
}

@Composable
internal fun UndoButtons(session: EditorSession, tools: NoteTools) {
    val history = session.history
    ToolButton(R.drawable.ic_undo, stringResource(R.string.undo), history.canUndo) { tools.field?.undo() }
    ToolButton(R.drawable.ic_redo, stringResource(R.string.redo), history.canRedo) { tools.field?.redo() }
}
