package io.github.artemiuss.notes.google

import android.content.Intent
import android.content.IntentSender
import io.github.artemiuss.notes.ConnectionState
import io.github.artemiuss.notes.DriveConnection
import io.github.artemiuss.notes.DriveFolder
import io.github.artemiuss.notes.background.SyncController
import io.github.artemiuss.notes.sync.Database
import io.github.artemiuss.notes.sync.DriveException
import io.github.artemiuss.notes.sync.FolderChange
import io.github.artemiuss.notes.sync.RemoteFile
import io.github.artemiuss.notes.sync.SyncEngine
import java.io.IOException
import java.text.Collator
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

/**
 * The cause of the [DriveException] from a sign-in with another account while a folder of the first one is linked.
 * To change the account, the user has to sign out first, because that decides what happens to the notes.
 */
class OtherAccountException : Exception("Another account was chosen")

/**
 * @param emailOf the address of the account that a new token belongs to
 * @param subfolders the subfolders of a folder, or of the root of My Drive for null
 */
class GoogleDriveConnection(
    private val authorization: GoogleAuthorization,
    private val account: SavedAccount,
    private val emailOf: (token: String) -> String,
    private val subfolders: (parentId: String?) -> List<RemoteFile>,
    private val engine: SyncEngine,
    private val database: Database,
    private val folderNames: FolderNames,
    private val sync: SyncController,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : DriveConnection {
    private val mutableState = MutableStateFlow(ConnectionState(account = null, folder = null))
    override val state: StateFlow<ConnectionState> = mutableState.asStateFlow()

    private val oneAtATime = Mutex()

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
        subfolders(parentId).map { DriveFolder(it.id, it.name) }.sortedWith { a, b -> order.compare(a.name, b.name) }
    }

    override suspend fun planFolderChange(): FolderChange = exclusive {
        sync.withoutSync { engine.planFolderChange() }
    }

    override suspend fun changeFolder(
        plan: FolderChange,
        folder: DriveFolder,
        keepOthers: Boolean,
        skipCheck: Boolean,
    ) = exclusive {
        folderNames.setName(folder.id, folder.name)
        // Selecting the same folder again must not move its notes to the app trash.
        if (folder.id == folderId()) sync.syncNow() else changeFolder(plan, folder.id, keepOthers, skipCheck)
    }

    /**
     * Access is not revoked. That would need a connection, and Google revokes it for the whole project, so the app on
     * the user's other phones would lose access too. It is also not needed: without a saved account, no token is
     * requested in the background, and the next sign-in always asks for an account.
     */
    override suspend fun signOut(plan: FolderChange, keepOthers: Boolean, skipCheck: Boolean) = exclusive {
        changeFolder(plan, null, keepOthers, skipCheck)
        account.write(null)
    }

    private suspend fun changeFolder(plan: FolderChange, folderId: String?, keepOthers: Boolean, skipCheck: Boolean) =
        sync.withoutSync {
            engine.changeFolder(plan, folderId, keepOthers, skipCheck)
            sync.folderChanged(selected = folderId != null)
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
