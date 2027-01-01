package io.github.artemiuss.notes.ui

import android.content.Intent
import android.content.IntentSender
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import io.github.artemiuss.notes.AppServices
import io.github.artemiuss.notes.ConnectionState
import io.github.artemiuss.notes.DriveConnection
import io.github.artemiuss.notes.DriveFolder
import io.github.artemiuss.notes.NewFolder
import io.github.artemiuss.notes.NotesFeed
import io.github.artemiuss.notes.SyncControl
import io.github.artemiuss.notes.SyncStatus
import io.github.artemiuss.notes.sync.Event
import io.github.artemiuss.notes.sync.FolderChange
import io.github.artemiuss.notes.sync.Note
import io.github.artemiuss.notes.sync.Notes
import io.github.artemiuss.notes.sync.Saved
import io.github.artemiuss.notes.updates.Check
import io.github.artemiuss.notes.updates.UpdateInstaller
import io.github.artemiuss.notes.updates.UpdateSource
import io.github.artemiuss.notes.updates.Updates
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class MemoryPreferences : DataStore<Preferences> {
    override val data = MutableStateFlow(emptyPreferences())
    private val writing = Mutex()

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
        writing.withLock { transform(data.value).also { data.value = it } }
}

/** The real [Notes] in memory. Drive and sync only record what the screens ask for. */
class FakeServices(
    override val appScope: CoroutineScope,
    now: Long = 0,
    val storage: InMemoryStorage = InMemoryStorage(now),
    source: UpdateSource = UpdateSource.GITHUB,
) : AppServices {
    override val notes = Notes(storage, storage, storage)
    override val connection = FakeConnection()
    override val sync = FakeSync()

    /** What GitHub answers, and how often it was asked. */
    @Volatile
    var latest: Check = Check.UpToDate

    @Volatile
    var checks = 0
    override val updates = Updates(
        installed = "0.3.3",
        source = source,
        ask = { checks++; latest },
        isDaily = { true },
        store = MemoryPreferences(),
        scope = appScope,
        now = { now },
    )

    override var installer: UpdateInstaller? = null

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

        var createFailure: Exception? = null

        /** Completed by a test that wants to see what happens before the answer. */
        var gate: CompletableDeferred<Unit>? = null
        val created = mutableListOf<Pair<String?, String>>()

        override suspend fun createFolder(parentId: String?, name: String): NewFolder {
            gate?.await()
            createFailure?.let { throw it }
            folders[parentId].orEmpty().find { it.name == name }?.let { return NewFolder.Exists(it) }
            created += parentId to name
            val folder = DriveFolder("new-${created.size}", name)
            folders = folders + (parentId to folders[parentId].orEmpty() + folder)
            return NewFolder.Created(folder)
        }

        /** What the next change finds instead of the notes of its plan. */
        var nextPlan: FolderChange? = null

        override suspend fun planFolderChange(): FolderChange = plan.copy(oldFolderId = state.value.folder?.id)

        override suspend fun changeFolder(plan: FolderChange, folder: DriveFolder, keepOthers: Boolean, skipCheck: Boolean): FolderChange? {
            if (!skipCheck) failure?.let { throw it }
            nextPlan?.let { return it.also { nextPlan = null } }
            changes += Change(plan, folder, keepOthers, skipCheck)
            state.value = state.value.copy(folder = folder)
            return null
        }

        override suspend fun signOut(plan: FolderChange, keepOthers: Boolean, skipCheck: Boolean): FolderChange? {
            if (!skipCheck) failure?.let { throw it }
            nextPlan?.let { return it.also { nextPlan = null } }
            changes += Change(plan, null, keepOthers, skipCheck)
            state.value = ConnectionState(null, null)
            return null
        }
    }
}
