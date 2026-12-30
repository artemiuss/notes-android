package io.github.artemiuss.notes.ui

import android.content.Intent
import android.content.IntentSender
import io.github.artemiuss.notes.AppServices
import io.github.artemiuss.notes.ConnectionState
import io.github.artemiuss.notes.DriveConnection
import io.github.artemiuss.notes.DriveFolder
import io.github.artemiuss.notes.NotesFeed
import io.github.artemiuss.notes.SyncControl
import io.github.artemiuss.notes.SyncStatus
import io.github.artemiuss.notes.sync.Event
import io.github.artemiuss.notes.sync.FolderChange
import io.github.artemiuss.notes.sync.Note
import io.github.artemiuss.notes.sync.Notes
import io.github.artemiuss.notes.sync.Saved
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** The real [Notes] in memory. Drive and sync only record what the screens ask for. */
class FakeServices(
    override val appScope: CoroutineScope,
    now: Long = 0,
    val storage: InMemoryStorage = InMemoryStorage(now),
) : AppServices {
    override val notes = Notes(storage, storage, storage)
    override val connection = FakeConnection()
    override val sync = FakeSync()

    @Volatile
    var unreadable = false

    override val feed = object : NotesFeed {
        override val notes: Flow<List<Note>> = storage.rows.map { rows ->
            if (unreadable) throw IOException("The database cannot be read")
            rows.notes.values.filter { !it.deleted }
        }
        override val saved: Flow<List<Saved>> = storage.rows.map { rows -> rows.saved.values.sortedByDescending { it.savedAt } }
        override val events: Flow<List<Event>> = storage.rows.map { rows -> rows.events.sortedByDescending { it.at } }
    }

    class FakeSync : SyncControl {
        override val status = MutableStateFlow(SyncStatus())
        var started = 0
        var changes = 0
        var onStart: () -> Unit = {}

        override fun syncNow() {
            started++
            onStart()
        }

        override fun noteChanged() {
            changes++
        }
    }

    class FakeConnection : DriveConnection {
        override val state = MutableStateFlow(ConnectionState(null, null))

        data class Change(val plan: FolderChange, val folder: DriveFolder?, val keepOthers: Boolean, val skipCheck: Boolean)

        val changes = mutableListOf<Change>()
        var plan = FolderChange(emptyList(), emptyList())
        var folders: Map<String?, List<DriveFolder>> = emptyMap()

        /** Thrown by the next calls while it is set. A change with skipCheck is not affected. */
        var failure: Exception? = null
        var agrees = true

        override suspend fun signIn(): IntentSender? {
            failure?.let { throw it }
            if (agrees) state.value = state.value.copy(account = "anna@example.com")
            return null
        }

        override suspend fun finishSignIn(result: Intent?): Boolean = agrees

        override suspend fun folders(parentId: String?): List<DriveFolder> {
            failure?.let { throw it }
            return folders[parentId].orEmpty()
        }

        override suspend fun planFolderChange(): FolderChange = plan

        override suspend fun changeFolder(plan: FolderChange, folder: DriveFolder, keepOthers: Boolean, skipCheck: Boolean) {
            if (!skipCheck) failure?.let { throw it }
            changes += Change(plan, folder, keepOthers, skipCheck)
            state.value = state.value.copy(folder = folder)
        }

        override suspend fun signOut(plan: FolderChange, keepOthers: Boolean, skipCheck: Boolean) {
            if (!skipCheck) failure?.let { throw it }
            changes += Change(plan, null, keepOthers, skipCheck)
            state.value = ConnectionState(null, null)
        }
    }
}
