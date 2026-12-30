package io.github.artemiuss.notes.google

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first

/**
 * A request for a new folder. It is saved before it is sent. If its answer is lost, the next attempt uses the same ID, for
 * which Drive makes one folder at most.
 */
data class FolderAttempt(
    /** Drive accepts an ID only from the account that asked for it. */
    val account: String,
    val parentId: String,
    val id: String,
    /** Has no control characters, see cleanFolderName. */
    val name: String,
    /** Drive has confirmed the folder. */
    val done: Boolean = false,
)

/** The last attempt in each folder, for the last few folders. */
class SavedFolderAttempts(private val store: DataStore<Preferences>) {
    suspend fun read(account: String, parentId: String): FolderAttempt? =
        parse(store.data.first()[ATTEMPTS]).find { it.account == account && it.parentId == parentId }

    suspend fun write(attempt: FolderAttempt) = change { all -> all.filterNot { it.isLike(attempt) } + attempt }

    suspend fun remove(attempt: FolderAttempt) = change { all -> all.filterNot { it.isLike(attempt) } }

    suspend fun clear() = change { emptyList() }

    private fun FolderAttempt.isLike(other: FolderAttempt) = account == other.account && parentId == other.parentId

    private suspend fun change(change: (List<FolderAttempt>) -> List<FolderAttempt>) {
        store.edit { saved ->
            val new = change(parse(saved[ATTEMPTS])).takeLast(LIMIT)
            if (new.isEmpty()) saved.remove(ATTEMPTS) else saved[ATTEMPTS] = new.joinToString("\n", transform = ::format)
        }
    }

    private fun format(attempt: FolderAttempt) =
        with(attempt) { listOf(account, parentId, id, if (done) "done" else "", name).joinToString("\t") }

    private fun parse(saved: String?): List<FolderAttempt> = saved.orEmpty().lines().mapNotNull { line ->
        val parts = line.split('\t', limit = 5)
        if (parts.size < 5) null else FolderAttempt(parts[0], parts[1], parts[2], parts[4], done = parts[3] == "done")
    }

    private companion object {
        const val LIMIT = 10
        val ATTEMPTS = stringPreferencesKey("new_folders")
    }
}
