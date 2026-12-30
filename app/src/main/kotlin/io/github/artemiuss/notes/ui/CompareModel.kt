package io.github.artemiuss.notes.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.sync.Note
import io.github.artemiuss.notes.sync.Saved
import io.github.artemiuss.notes.sync.TextHash
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One of the two texts: that of a [note], or a [saved] one. */
internal class Version(
    val note: Note?,
    val saved: Saved?,
    val text: String,
    /** Null if the text on the screen of the editor could not be saved yet. */
    val hash: TextHash?,
    val notUtf8: Boolean,
) {
    val name: String get() = note?.name ?: saved?.name.orEmpty()
}

/** Why there is nothing to see between two texts that are the same. */
internal enum class Same { TEXTS, LINE_BREAKS, LINE_BREAKS_OR_MARK, UNREADABLE }

/** A comparison and what the user has unfolded in it. A new text brings a new one. */
internal class Comparison(val diff: TextDiff) {
    private var unfolded = emptySet<Int>()

    /** See [TextDiff.rows]. */
    var rows by mutableStateOf(diff.folded)
        private set

    /** Called on the main thread. The rows can be very many, so they are made elsewhere. */
    suspend fun unfold(line: Int) {
        val all = unfolded + line
        unfolded = all
        val new = withContext(Dispatchers.Default) { diff.rows(all) }
        if (unfolded === all) rows = new   // otherwise, there was another tap
    }
}

internal sealed interface CompareState {
    data object Loading : CompareState

    /** At least one text is not there any more. [name] is its last known name, [left] is the note that still exists. */
    class Gone(val name: String?, val saved: Boolean, val left: Note?) : CompareState

    /** Text [name] cannot be read. */
    class Damaged(val name: String, val saved: Boolean, val notes: List<Note>) : CompareState

    class Compared(val first: Version, val second: Version, val comparison: Comparison, val same: Same?) : CompareState {
        /** What is not on the disk could still get lost, and then the other version may be the only one. */
        val saved: Boolean get() = first.hash != null && second.hash != null
    }
}

/** Reads both texts again whenever something happens to them, and compares them in the background. */
internal class CompareViewModel(private val model: AppModel, private val route: CompareRoute) : ViewModel() {
    private val services = model.services

    /** What decides about the texts. The rest of the list changes without a new comparison. */
    private data class Watched(val first: Note?, val second: Note?, val saved: Saved?, val sync: Long?, val stranded: List<EditorSession>)

    private var last: Triple<String, String, Comparison>? = null
    private val names = HashMap<String, String>()

    /** Only while the screen is visible, so that nothing is compared again and again while the user types elsewhere. */
    val state: StateFlow<CompareState> = channelFlow {
        combine(
            model.notes.filterNotNull(),
            model.saved.filterNotNull(),
            services.sync.status.map { it.lastRunAt }.distinctUntilChanged(),   // it may have repaired a text
            model.editors.stranded,
        ) { notes, saved, sync, stranded ->
            fun note(id: String) = notes.find { it.id == id }
            Watched(
                if (route.saved) null else note(route.firstId),
                note(route.secondId),
                if (route.saved) saved.find { it.id == route.firstId } else null,
                sync, stranded,
            )
        }.distinctUntilChanged().collectLatest { look ->
            while (true) {
                val waiting = listOfNotNull(look.first, look.second).mapNotNull { model.editors.unsaved(it.id) }
                send(read(look))
                if (waiting.isEmpty()) break
                merge(*waiting.map { session -> session.state.filter { !it.unsaved } }.toTypedArray()).first()
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), CompareState.Loading)

    private suspend fun read(look: Watched): CompareState {
        val notes = listOfNotNull(look.first, look.second)
        notes.forEach { names[it.id] = it.name }
        look.saved?.let { names[it.id] = it.name }
        fun gone(id: String, saved: Boolean) =
            CompareState.Gone(names[id], saved, notes.find { it.id != id })
        if (look.saved == null && look.first == null) return gone(route.firstId, route.saved)
        if (look.second == null) return gone(route.secondId, saved = false)

        val first = when (val read = read(look.first, look.saved)) {
            is Read.Text -> read
            Read.Gone -> return gone(route.firstId, route.saved)
            Read.Damaged -> return CompareState.Damaged(names[route.firstId].orEmpty(), route.saved, notes)
        }
        val second = when (val read = read(look.second, null)) {
            is Read.Text -> read
            Read.Gone -> return gone(route.secondId, saved = false)
            Read.Damaged -> return CompareState.Damaged(names[route.secondId].orEmpty(), saved = false, notes)
        }
        val (a, b) = first.version.text to second.version.text
        val same = if (a == b) same(first, second) else null
        val comparison = last?.takeIf { it.first == a && it.second == b }?.third ?: withContext(Dispatchers.Default) {
            val context = currentCoroutineContext()
            Comparison(TextDiff.between(a, b, TextDiff.Limits { context.ensureActive() }))
        }
        last = Triple(a, b, comparison)
        return CompareState.Compared(first.version, second.version, comparison, same)
    }

    private sealed interface Read {
        class Text(val version: Version, val format: TextFormat?) : Read
        data object Damaged : Read
        data object Gone : Read
    }

    /** What an open editor has not saved yet is newer than what is stored. */
    private suspend fun read(note: Note?, saved: Saved?): Read {
        val session = note?.let { model.editors.unsaved(it.id) }
        if (session != null) return Read.Text(Version(note, null, session.text, hash = null, notUtf8 = false), null)
        return try {
            withContext(Dispatchers.IO) {
                // The note may be newer than the one from the feed.
                val opened = if (note == null) null else services.notes.open(note.id) ?: return@withContext Read.Gone
                val bytes = opened?.bytes ?: services.notes.bytes(checkNotNull(saved).text)
                val decoded = TextFormat.decode(bytes)
                val notUtf8 = decoded is TextFormat.ReadOnly && decoded.reason == TextFormat.Reason.NOT_UTF8
                val format = when (decoded) {
                    is TextFormat.Editable -> decoded.format
                    is TextFormat.ReadOnly -> TextFormat()
                }
                val text = when (decoded) {
                    is TextFormat.Editable -> decoded.text
                    is TextFormat.ReadOnly -> decoded.text
                }
                Read.Text(Version(opened?.note, saved, text, opened?.note?.text ?: saved?.text, notUtf8), format)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Read.Damaged
        }
    }

    private fun same(first: Read.Text, second: Read.Text): Same = when {
        first.version.hash == null || second.version.hash == null || first.version.hash == second.version.hash -> Same.TEXTS
        first.version.notUtf8 || second.version.notUtf8 -> Same.UNREADABLE
        first.format?.bom != second.format?.bom -> Same.LINE_BREAKS_OR_MARK
        else -> Same.LINE_BREAKS
    }

    fun unfold(comparison: Comparison, line: Int) {
        viewModelScope.launch { comparison.unfold(line) }
    }

    /**
     * Moves [removed] to the app trash. [onKept] is called when it is there. Nothing happens if one of the notes is not
     * what the user has just seen.
     */
    fun keep(kept: Version, removed: Version, onKept: (noteId: String) -> Unit) {
        val (keptNote, removedNote) = checkNotNull(kept.note) to checkNotNull(removed.note)
        // Not in the scope of this screen, because the message belongs to the whole app.
        model.viewModelScope.launch {
            val current = current() ?: return@launch model.show(Message(R.string.message_failed))
            val seen = listOf(kept, removed).all {
                it.hash != null && current[it.note?.id] == it.hash && model.editors.unsaved(it.note!!.id) == null
            }
            if (!seen) return@launch model.show(Message(R.string.compare_changed))
            val deleted = model.editors.delete(removedNote)
            model.deleted(deleted)
            // The banner of a conflict says that both versions are kept, which is not true any more.
            if (deleted != null) {
                model.markSeen(keptNote.id)
                model.editors.conflictSettled(keptNote.id)
            }
            if (deleted != null && current()?.containsKey(removedNote.id) == false) onKept(keptNote.id)
        }
    }

    /** The texts of all notes. Null if the database cannot be read. */
    private suspend fun current(): Map<String, TextHash>? = try {
        withContext(Dispatchers.IO) { services.notes.list() }.associate { it.id to it.text }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}
