package io.github.artemiuss.notes.ui

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.artemiuss.notes.AppServices
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.sync.Event
import io.github.artemiuss.notes.sync.Deletion
import io.github.artemiuss.notes.sync.Mark
import io.github.artemiuss.notes.sync.Note
import io.github.artemiuss.notes.sync.Saved
import io.github.artemiuss.notes.updates.Release
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Shown at the bottom of the screen, whichever screen that is, but not longer than [holds]. That is watched like a state. */
class Message(
    @param:StringRes val text: Int,
    val argument: String? = null,
    @param:StringRes val action: Int? = null,
    val holds: () -> Boolean = { true },
    val onAction: () -> Unit = {},
)

/** What the screens share. The flows keep their last value, so that going back shows the list at once. */
class AppModel(
    val services: AppServices,
    private val store: SettingsStore,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    val editors = Editors.of(services)
    val texts = TextCache(services.notes, io)

    val settings: StateFlow<Settings?> = store.settings.keep()

    /** Null until loaded. */
    val notes: StateFlow<List<Note>?> = services.feed.notes.reported().keep()
    val saved: StateFlow<List<Saved>?> = services.feed.saved.reported().keep()
    val events: StateFlow<List<Event>?> = services.feed.events.reported().keep()

    /** A new version of the app that the daily check has found. */
    val update: StateFlow<Release?> = services.updates.notice.keep()

    private val mutableUnreadable = MutableStateFlow(false)

    /** The database cannot be read. It is not repaired or replaced, so this needs another start or another version. */
    val unreadable: StateFlow<Boolean> = mutableUnreadable.asStateFlow()

    private val channel = Channel<Message>(Channel.UNLIMITED)
    val messages: Flow<Message> = channel.receiveAsFlow()

    private fun <T> Flow<T>.reported(): Flow<T> = catch {
        if (it !is IOException) throw it
        mutableUnreadable.value = true
    }

    private fun <T> Flow<T>.keep(): StateFlow<T?> =
        stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun show(message: Message) {
        channel.trySend(message)
    }

    /** In the scope of the app: the user may close it right after the tap. On the main thread, so that the order stays. */
    fun changeSettings(change: (Settings) -> Settings) {
        services.appScope.launch(Dispatchers.Main.immediate) { if (!store.update(change)) show(Message(R.string.message_setting_failed)) }
    }

    /** Runs in the scope of the app, because an answer must not get lost when the screen closes. */
    private fun change(block: suspend () -> Unit) {
        services.appScope.launch {
            try {
                withContext(io) { block() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                show(Message(R.string.message_failed))
            }
        }
    }

    fun delete(note: Note) = change { deleted(editors.delete(note)) }

    /** The answer for a note that is not in Drive. */
    fun deleteFromPhone(note: Note) = change { deleted(editors.delete(note, fromPhone = true)) }

    /** [deletion] is what the editor or the list got. Null means that it failed. */
    fun deleted(deletion: Deletion?) {
        when (deletion) {
            null -> show(Message(R.string.message_failed))
            Deletion.Changed -> show(Message(R.string.widget_changed))
            Deletion.Gone -> {}
            is Deletion.Done ->
                show(Message(R.string.message_deleted, action = R.string.undo) { restore(deletion.savedId, quiet = true) })
        }
    }

    /** [discarded] is what the editor got. Null means that the text stays as it is. */
    fun discarded(discarded: EditorSession.Discarded?) {
        if (discarded == null) return show(Message(R.string.message_failed))
        discarded.deleted?.let { return deleted(it) }
        val (id, text) = checkNotNull(discarded.savedId) to checkNotNull(discarded.text)
        show(Message(R.string.message_discarded, action = R.string.undo) {
            change {
                services.notes.takeBack(id, text)
                services.sync.noteChanged()
            }
        })
    }

    fun rename(note: Note, name: String) = change {
        if (editors.rename(note, name) == null) show(Message(R.string.message_failed))
    }

    fun restore(savedId: String, quiet: Boolean = false, open: (Note) -> Unit = {}) = change {
        val oldId = services.notes.saved().find { it.id == savedId }?.noteId
        val note = services.notes.restore(savedId) ?: return@change
        // Not for a previous version of a note that is still there.
        if (oldId != null && services.notes.list().none { it.id == oldId }) {
            services.noteReturned(oldId, note.id)
            store.update { if (oldId in it.pinned) it.copy(pinned = it.pinned - oldId + note.id) else it }
        }
        services.sync.noteChanged()
        if (!quiet) show(Message(R.string.message_restored, note.name, R.string.open) { open(note) })
    }

    /** The note that was open when the app was closed, if the user wants to go on there and it still exists. */
    suspend fun lastNote(): String? {
        val id = settings.value?.takeIf { it.openLast }?.lastNote ?: return null
        return try {
            withContext(io) { services.notes.list() }.find { it.id == id }?.id
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null   // the list reports that by itself
        }
    }

    /** Null means that the user is back in the list. */
    fun rememberOpen(noteId: String?) {
        // Not compared with the current value: a change just before this one may still be on its way.
        if (settings.value?.openLast == true) changeSettings { it.copy(lastNote = noteId) }
    }

    fun setPinned(note: Note, pinned: Boolean) = change {
        val existing = services.notes.list().mapTo(HashSet()) { it.id }
        services.notes.saved().mapTo(existing) { it.noteId }   // a note can come back from the trash
        store.update {
            it.copy(pinned = (if (pinned) it.pinned + note.id else it.pinned - note.id).intersect(existing))
        }
    }

    /** For a file that is not UTF-8 and therefore cannot be edited. The file itself stays as it is. */
    fun copyAsUtf8(note: Note, open: (Note) -> Unit) = change {
        val extension = listOf(".md", ".txt").firstOrNull { note.name.endsWith(it, ignoreCase = true) }.orEmpty()
        val name = note.name.dropLast(extension.length) + " (UTF-8)" + note.name.takeLast(extension.length)
        val copy = services.notes.create(name, TextFormat.toUtf8(services.notes.bytes(note.text)))
        services.sync.noteChanged()
        withContext(Dispatchers.Main) { open(copy) }
    }

    fun updateSeen(release: Release) {
        services.appScope.launch { services.updates.seen(release) }
    }

    fun markSeen(noteId: String) = change { services.notes.markSeen(noteId) }

    fun uploadAgain(note: Note) = change {
        services.notes.uploadAgain(note.id)
        services.sync.noteChanged()
    }

    /** [notes] are exactly those that the user was shown. */
    fun answerRemovals(notes: List<Note>, remove: Boolean) = change {
        services.notes.answerRemovals(notes.mapTo(HashSet()) { it.id }, remove)
        services.sync.noteChanged()
    }

    companion object {
        fun List<Note>.removalsAsked() = filter { it.mark == Mark.REMOVAL_ASKED }
    }
}
