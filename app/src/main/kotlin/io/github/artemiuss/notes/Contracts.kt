package io.github.artemiuss.notes

import android.content.Intent
import android.content.IntentSender
import io.github.artemiuss.notes.sync.Event
import io.github.artemiuss.notes.sync.FolderChange
import io.github.artemiuss.notes.sync.Note
import io.github.artemiuss.notes.sync.Notes
import io.github.artemiuss.notes.sync.Saved
import io.github.artemiuss.notes.sync.SyncResult
import io.github.artemiuss.notes.updates.UpdateInstaller
import io.github.artemiuss.notes.updates.Updates
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** Everything the screens need. There is one instance per process. */
interface AppServices {
    /** All changes to notes go through here. The methods block, so call them on Dispatchers.IO. */
    val notes: Notes
    val feed: NotesFeed
    val connection: DriveConnection
    val sync: SyncControl
    val updates: Updates

    /** Null in a build that cannot update itself. */
    val installer: UpdateInstaller?

    /** Outlives the screens. Saving a note runs here, so that leaving the editor cannot cancel it. */
    val appScope: CoroutineScope

    /** A note came back from the trash under another ID. */
    fun noteReturned(oldId: String, newId: String) {}
}

/** The database as it changes. Every flow emits the current state first. */
interface NotesFeed {
    /** Without notes that are marked as deleted. */
    val notes: Flow<List<Note>>

    /** Newest first. Includes previous and overwritten versions of notes that still exist. */
    val saved: Flow<List<Saved>>

    /** Newest first. */
    val events: Flow<List<Event>>
}

data class DriveFolder(val id: String, val name: String)

data class ConnectionState(
    /** Null until the user has signed in for the first time. */
    val account: String?,
    /** The folder being synced. Null until one is selected. */
    val folder: DriveFolder?,
)

/** The answer to the wish for a new folder. */
sealed interface NewFolder {
    val folder: DriveFolder

    data class Created(override val folder: DriveFolder) : NewFolder

    /**
     * Nothing was created. There is a folder with this name already, or an earlier attempt without an answer made one
     * under another name.
     */
    data class Exists(override val folder: DriveFolder) : NewFolder
}

/** The Google account and the folder. Methods throw DriveException if Drive cannot be reached or refuses. */
interface DriveConnection {
    val state: StateFlow<ConnectionState>

    /** Asks for access. Returns null if there is access already, or else a Google screen that must be shown. */
    suspend fun signIn(): IntentSender?

    /** Takes the result of that screen. Returns false if the user did not agree. */
    suspend fun finishSignIn(result: Intent?): Boolean

    /** The subfolders of a folder, sorted by name. Null means the root of My Drive. */
    suspend fun folders(parentId: String?): List<DriveFolder>

    /**
     * Creates a folder in another one, or in My Drive itself for null. After an exception, the folder may exist or not.
     * The same call again then finds or creates it, but never makes a second one, also after a restart of the app.
     */
    suspend fun createFolder(parentId: String?, name: String): NewFolder

    /** Looks up what [changeFolder] would do with the notes that belong to the current folder. */
    suspend fun planFolderChange(): FolderChange

    /**
     * See SyncEngine.changeFolder. Starts a sync afterwards. Returns a new plan instead if the notes are not what the user has
     * decided about. Then nothing has changed.
     */
    suspend fun changeFolder(
        plan: FolderChange,
        folder: DriveFolder,
        keepOthers: Boolean,
        skipCheck: Boolean = false,
    ): FolderChange?

    /**
     * Forgets the account and closes the link to the folder, like a change to no folder. The next [signIn] can use
     * another account. The result is the same as of [changeFolder].
     */
    suspend fun signOut(plan: FolderChange, keepOthers: Boolean, skipCheck: Boolean = false): FolderChange?
}

data class SyncStatus(
    val running: Boolean = false,
    /** When the last run ended, whatever the result. */
    val lastRunAt: Long? = null,
    val lastSuccessAt: Long? = null,
    val lastResult: SyncResult? = null,
)

interface SyncControl {
    val status: StateFlow<SyncStatus>

    /** For pull-to-refresh, the button and opening the app. Does nothing without a folder. */
    fun syncNow()

    /** Starts a sync a few seconds after the last call. */
    fun noteChanged()
}
