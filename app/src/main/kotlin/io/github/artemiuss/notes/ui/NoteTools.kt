package io.github.artemiuss.notes.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import io.github.artemiuss.notes.R

/** Connects the buttons of the editor with the text field, which is not a part of Compose. */
@Stable
internal class NoteTools(val find: NoteFind, private val show: (Message) -> Unit) {
    /** Null while there is no text that can be changed. */
    var field: NoteEditText? by mutableStateOf(null)

    fun startFinding(replacing: Boolean) {
        field?.let { find.start(it.text, it.place(), it.field.isFocused, replacing) }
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

    /** Replaces the current match and goes on to the next one. */
    fun replaceMatch() {
        val field = field ?: return
        // The user has not seen yet what a new query has found.
        if (find.queryChanged()) return showMatch()
        val start = find.matches.getOrNull(find.current) ?: return
        val new = find.newText
        val end = start + find.length
        if (field.text.substring(start, end) == new) return findNext(1)
        val edit = Edit(start, end, new)
        if (!field.fits(edit)) return show(Message(R.string.message_too_large))
        find.replacing(new.length)
        field.replace(edit)
        showMatch()
    }

    fun replaceAll() {
        val field = field ?: return
        find.queryChanged()
        val new = find.newText
        // A long replacement for many matches would not even fit into the memory.
        val length = field.text.length + find.matches.size.toLong() * (new.length - find.length)
        if (new.length > find.length && length > TextFormat.MAX_BYTES) return show(Message(R.string.message_too_large))
        change(field, R.string.message_replaced, replaceAll(field.text, find.matches, find.length, new))
    }

    fun use(tool: BoxTool) {
        val field = field ?: return
        val (start, end) = field.selection()
        val text = when (tool) {
            BoxTool.MOVE_DONE -> R.string.message_boxes_moved
            BoxTool.UNCHECK -> R.string.message_boxes_unchecked
            BoxTool.DELETE_DONE -> R.string.message_boxes_deleted
        }
        val change = try {
            tool.rewrite(field.text, start, end)
        } catch (_: OutOfMemoryError) {
            return show(Message(R.string.message_failed))   // see markdownRows
        }
        if (change == null && tool == BoxTool.DELETE_DONE && keepsDone(field.text, start, end)) {
            return show(Message(R.string.message_boxes_kept))
        }
        change(field, text, change)
    }

    /** The message offers to undo the change as long as that is still possible. */
    private fun change(field: NoteEditText, text: Int, change: Rewrite?) {
        if (change == null) return show(Message(R.string.message_nothing_to_change))
        if (!field.fits(change.edit)) return show(Message(R.string.message_too_large))
        val takeBack = field.rewrite(change)
        show(Message(text, formatNumber(change.count, field.resources.configuration.locales[0]), R.string.undo, { this.field === field && takeBack.possible }, takeBack::invoke))
    }

    companion object {
        @Composable
        fun remember(show: (Message) -> Unit): NoteTools {
            val find = NoteFind.remember()
            return remember(find) { NoteTools(find, show) }
        }
    }
}

@Composable
internal fun UndoButtons(session: EditorSession, tools: NoteTools) {
    val history = session.history
    ToolButton(R.drawable.ic_undo, stringResource(R.string.undo), history.canUndo) { tools.field?.undo() }
    ToolButton(R.drawable.ic_redo, stringResource(R.string.redo), history.canRedo) { tools.field?.redo() }
}
