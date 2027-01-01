package io.github.artemiuss.notes.google

import android.content.Intent
import android.content.IntentSender
import io.github.artemiuss.notes.ConnectionState
import io.github.artemiuss.notes.DriveConnection
import io.github.artemiuss.notes.DriveFolder
import io.github.artemiuss.notes.NewFolder
import io.github.artemiuss.notes.background.SyncController
import io.github.artemiuss.notes.drive.GoogleDrive
import io.github.artemiuss.notes.drive.MY_DRIVE
import io.github.artemiuss.notes.sync.Database
import io.github.artemiuss.notes.sync.DriveException
import io.github.artemiuss.notes.sync.FolderChange
import io.github.artemiuss.notes.sync.RemoteFile
import io.github.artemiuss.notes.sync.SyncEngine
import java.io.IOException
import java.text.Collator
import java.text.Normalizer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The names of Drive folders, only for display. The methods block. */
interface FolderNames {
    fun name(folderId: String): String?

    fun setName(folderId: String, name: String)
}

/** The folders in Drive to choose from. The methods block and are described in [GoogleDrive]. */
interface DriveFolders {
    fun folders(parentId: String): List<RemoteFile>

    fun get(id: String): RemoteFile?

    fun newId(): String

    fun create(parentId: String, id: String, name: String): RemoteFile?
}

class GoogleDriveFolders(private val drive: GoogleDrive) : DriveFolders {
    override fun folders(parentId: String) = drive.folders(parentId)

    override fun get(id: String) = drive.get(id)

    override fun newId() = drive.newFileId()

    override fun create(parentId: String, id: String, name: String) = drive.createFolder(parentId, id, name)
}

/**
 * The cause of the [DriveException] from a sign-in with another account while a folder of the first one is linked.
 * To change the account, the user has to sign out first, because that decides what happens to the notes.
 */
class OtherAccountException : Exception("Another account was chosen")

/**
 * @param emailOf the address of the account that a new token belongs to
 */
class GoogleDriveConnection(
    private val authorization: GoogleAuthorization,
    private val account: SavedAccount,
    private val emailOf: (token: String) -> String,
    private val folders: DriveFolders,
    private val attempts: SavedFolderAttempts,
    private val engine: SyncEngine,
    private val database: Database,
    private val folderNames: FolderNames,
    private val sync: SyncController,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : DriveConnection {
    private val mutableState = MutableStateFlow(ConnectionState(account = null, folder = null))
    override val state: StateFlow<ConnectionState> = mutableState.asStateFlow()

    private val oneAtATime = Mutex()

    /** Not [oneAtATime]: a new folder has nothing to do with the state, and Drive may take minutes to answer. */
    private val oneFolderAtATime = Mutex()

    /** Reads the saved state. Until then, [state] looks like the one before the first sign-in. */
    suspend fun load() = exclusive { }

    override suspend fun signIn(): IntentSender? = exclusive {
        repeat(2) {
            val known = account.read()
            var access = authorization.request(known)
            // The user may want to add the account to the phone again. [accept] checks which one was chosen.
            if (access == Access.Unavailable && known != null) access = authorization.request(null)
            when (access) {
                is Access.Needed -> return@exclusive access.screen
                is Access.Granted -> if (accept(access.token)) return@exclusive null
                Access.Unavailable -> throw DriveException("No Google account can be used", signInNeeded = true)
            }
        }
        throw DriveException("Google gave no access to Drive", signInNeeded = true)
    }

    override suspend fun finishSignIn(result: Intent?): Boolean = exclusive {
        val token = result?.let(authorization::result)
        token != null && accept(token)
    }

    /**
     * Google does not say which account a token belongs to, so Drive is asked. Returns false if the token gives no
     * access to Drive.
     */
    private suspend fun accept(token: String): Boolean {
        val email = try {
            emailOf(token)
        } catch (e: DriveException) {
            if (!e.signInNeeded) throw e
            authorization.clearToken(token)
            return false
        }
        // If the saved account was lost, any account is accepted. If it cannot open the linked folder, sync changes
        // nothing and stops with FOLDER_UNAVAILABLE.
        val known = account.read()
        if (!email.equals(known, ignoreCase = true)) {
            if (known != null && folderId() != null) {
                throw DriveException("Another account was chosen", cause = OtherAccountException())
            }
            // Drive's address could differ from the name of the account on the phone. Then every later request for a
            // token would fail, although the sign-in seemed to work.
            if (authorization.request(email) !is Access.Granted) {
                throw DriveException("Google does not accept the address of the account")
            }
            account.write(email)
        }
        sync.syncNow()
        return true
    }

    override suspend fun folders(parentId: String?): List<DriveFolder> = withContext(io) {
        val order = Collator.getInstance()
        folders.folders(parentId ?: MY_DRIVE).map { it.toFolder() }.sortedWith { a, b -> order.compare(a.name, b.name) }
    }

    private fun RemoteFile.toFolder() = DriveFolder(id, name)

    /** Cannot be cancelled either, so that a second tap after leaving the screen waits for the answer to the first. */
    override suspend fun createFolder(parentId: String?, name: String): NewFolder = oneFolderAtATime.withLock {
        withContext(NonCancellable + io) {
            try {
                findOrCreate(parentId ?: MY_DRIVE, name)
            } catch (e: IOException) {
                throw DriveException("Failed: ${e.javaClass.simpleName}", cause = e)
            }
        }
    }

    private suspend fun findOrCreate(parentId: String, name: String): NewFolder {
        val account = account.read() ?: throw DriveException("Sign-in is needed", signInNeeded = true)
        val present = folders.folders(parentId)
        var last = attempts.read(account, parentId)
        val arrived = present.find { it.id == last?.id }
        if (last != null && arrived != null) {
            attempts.remove(last)
            if (!last.done) return answer(arrived, name)
            last = null
        }
        // Drive would allow a second folder with the same name.
        present.find { isSameName(it.name, name) }?.let { return NewFolder.Exists(it.toFolder()) }

        // A list may be a little behind. If the last folder is known to exist, another name means another folder.
        var id = last?.takeIf { !it.done || it.name == name }?.id
        // The answers have the ID of My Drive as the parent, not "root". A real ID is also what realDriveCheck tests.
        val realParentId = if (parentId == MY_DRIVE) myDriveId() else parentId
        repeat(2) {
            val current = FolderAttempt(account, parentId, id ?: folders.newId(), name)
            attempts.write(current)
            val created = folders.create(realParentId, current.id, name)
            val folder = created ?: folders.get(current.id)?.takeIf { !it.trashed && realParentId in it.parents }
            if (folder != null) {
                val answer = if (created != null) NewFolder.Created(folder.toFolder()) else answer(folder, name)
                if (answer is NewFolder.Created) attempts.write(current.copy(done = true)) else attempts.remove(current)
                return answer
            }
            id = null   // the user has deleted or moved the folder in the meantime
        }
        throw DriveException("Drive did not create the folder")
    }

    /** For a folder made by an earlier attempt. The user may have asked for another name since then. */
    private fun answer(folder: RemoteFile, name: String): NewFolder =
        if (folder.name == name) NewFolder.Created(folder.toFolder()) else NewFolder.Exists(folder.toFolder())

    private fun myDriveId() = folders.get(MY_DRIVE)?.id ?: throw DriveException("My Drive was not found")

    /** Upper and lower case are the same name, as on Windows. Some systems store й as two characters. */
    private fun isSameName(a: String, b: String): Boolean {
        fun normal(name: String) = Normalizer.normalize(name.trim(), Normalizer.Form.NFC)
        return normal(a).equals(normal(b), ignoreCase = true)
    }

    override suspend fun planFolderChange(): FolderChange = exclusive {
        sync.withoutSync { engine.planFolderChange() }
    }

    override suspend fun changeFolder(
        plan: FolderChange,
        folder: DriveFolder,
        keepOthers: Boolean,
        skipCheck: Boolean,
    ): FolderChange? = exclusive {
        folderNames.setName(folder.id, folder.name)
        // Selecting the same folder again must not move its notes to the app trash.
        if (folder.id != folderId()) return@exclusive changeFolder(plan, folder.id, keepOthers, skipCheck)
        sync.syncNow()
        null
    }

    /**
     * Access is not revoked. That would need a connection, and Google revokes it for the whole project, so the app on
     * the user's other phones would lose access too. It is also not needed: without a saved account, no token is
     * requested in the background, and the next sign-in always asks for an account.
     */
    override suspend fun signOut(plan: FolderChange, keepOthers: Boolean, skipCheck: Boolean): FolderChange? = exclusive {
        val next = changeFolder(plan, null, keepOthers, skipCheck)
        if (next == null) {
            account.write(null)
            attempts.clear()
        }
        next
    }

    private suspend fun changeFolder(plan: FolderChange, folderId: String?, keepOthers: Boolean, skipCheck: Boolean) =
        sync.withoutSync {
            val next = engine.changeFolder(plan, folderId, keepOthers, skipCheck)
            if (next == null) sync.folderChanged(selected = folderId != null)
            next
        }

    private fun folderId(): String? = database.transaction { folderId }

    /**
     * Cannot be cancelled once it has started: leaving the screen must not separate a change of the folder from what
     * belongs to it.
     */
    private suspend fun <T> exclusive(block: suspend () -> T): T = oneAtATime.withLock {
        withContext(NonCancellable + io) {
            try {
                try {
                    block()
                } finally {
                    val folder = folderId()?.let { DriveFolder(it, folderNames.name(it) ?: it) }
                    mutableState.value = ConnectionState(account.read(), folder)
                }
            } catch (e: GoogleException) {
                throw DriveException(e.message!!, cause = e)
            } catch (e: IOException) {
                throw DriveException("Failed: ${e.javaClass.simpleName}", cause = e)
            }
        }
    }
}
