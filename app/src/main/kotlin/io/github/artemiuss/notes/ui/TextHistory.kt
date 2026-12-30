package io.github.artemiuss.notes.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * What can be undone and redone in the text of one open note.
 *
 * Android has a history of its own, but apps cannot ask it whether there is something to undo, it keeps only the last
 * 20 steps, and it joins a change that follows typing, such as the next marker of a list, with what was typed.
 */
class TextHistory(private val capacity: Int = CAPACITY) {
    /** At [start], [removed] became [inserted]. */
    private class Step(val start: Int, val removed: String, val inserted: String) {
        val size get() = removed.length + inserted.length + 32
    }

    private val done = ArrayDeque<Step>()
    private val undone = ArrayDeque<Step>()
    private var size = 0

    /** Whether the next change may become a part of the last step. */
    private var open = false

    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set

    /** The step that [undo] would take back. Only good for asking whether it is still the same one. */
    var last: Any? by mutableStateOf(null)
        private set

    /** A change of the text. With [alone], it is a step of its own, whatever comes before and after it. */
    fun record(start: Int, removed: String, inserted: String, alone: Boolean = false) {
        // Keyboards replace the whole word at every letter.
        val shorter = minOf(removed.length, inserted.length)
        var same = 0
        while (same < shorter && removed[same] == inserted[same]) same++
        var sameEnd = 0
        while (sameEnd < shorter - same && removed[removed.length - 1 - sameEnd] == inserted[inserted.length - 1 - sameEnd]) sameEnd++
        val step = Step(
            start + same,
            removed.substring(same, removed.length - sameEnd),
            inserted.substring(same, inserted.length - sameEnd),
        )
        if (step.removed.isEmpty() && step.inserted.isEmpty()) return
        undone.clear()
        val joinable = !alone && '\n' !in step.inserted
        val joined = if (open && joinable) done.lastOrNull()?.let { join(it, step) } else null
        if (joined != null) size -= done.removeLast().size
        done.addLast(joined ?: step)
        size += (joined ?: step).size
        // The last step stays, whatever its size: it may be the deletion of the whole text.
        while (size > capacity && done.size > 1) size -= done.removeFirst().size
        open = joinable
        update()
    }

    /** One step for a word and the spaces after it, and one for everything that is deleted in a row. A line break stands alone. */
    private fun join(last: Step, next: Step): Step? = when {
        next.removed.isEmpty() -> {
            val inserted = last.inserted + next.inserted
            if (last.inserted.isNotEmpty() && next.start == last.start + last.inserted.length && WORD.matches(inserted)) {
                Step(last.start, last.removed, inserted)
            } else null
        }
        next.inserted.isNotEmpty() || last.inserted.isNotEmpty() -> null
        next.start + next.removed.length == last.start -> Step(next.start, next.removed + last.removed, "")
        next.start == last.start -> Step(last.start, last.removed + next.removed, "")
        else -> null
    }

    /** The caller has taken the last step back, and it must not be offered again. */
    fun forget() {
        size -= done.removeLastOrNull()?.size ?: return
        open = false
        update()
    }

    /** The change that takes back the last step. The caller has to make it. */
    fun undo(text: CharSequence): Edit? = move(text, done, undone) { Edit(it.start, it.start + it.inserted.length, it.removed) }

    fun redo(text: CharSequence): Edit? = move(text, undone, done) { Edit(it.start, it.start + it.removed.length, it.inserted) }

    private inline fun move(text: CharSequence, from: ArrayDeque<Step>, to: ArrayDeque<Step>, edit: (Step) -> Edit): Edit? {
        val step = from.removeLastOrNull() ?: return null
        val result = edit(step)
        val expected = if (from === done) step.inserted else step.removed
        // Never the case. But if it were, the change would damage the text.
        if (!text.startsWith(expected, result.start)) {
            clear()
            return null
        }
        to.addLast(step)
        size += if (to === done) step.size else -step.size
        open = false
        update()
        return result
    }

    fun clear() {
        done.clear()
        undone.clear()
        size = 0
        open = false
        update()
    }

    private fun update() {
        canUndo = done.isNotEmpty()
        canRedo = undone.isNotEmpty()
        last = done.lastOrNull()
    }

    private companion object {
        /** The longest note has 2 million characters. A change of all of them must outlive the typing after it. */
        const val CAPACITY = 5_000_000

        val WORD = Regex("""\s*\S*\s*""")
    }
}
