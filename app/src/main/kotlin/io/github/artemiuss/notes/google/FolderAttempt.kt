package io.github.artemiuss.notes.google

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first

/**
 * The last request for a new folder. It is saved before it is sent. If its answer is lost, the next attempt uses the same
 * ID, for which Drive makes one folder at most.
 */
data class FolderAttempt(
    /** Drive accepts an ID only from the account that asked for it. */
    val account: String,
    val parentId: String,
    val id: String,
    val name: String,
    /** Drive has confirmed the folder. */
    val done: Boolean = false,
)

class SavedFolderAttempt(private val store: DataStore<Preferences>) {
    suspend fun read(): FolderAttempt? {
        val saved = store.data.first()
        return FolderAttempt(
            account = saved[ACCOUNT] ?: return null,
            parentId = saved[PARENT] ?: return null,
            id = saved[ID] ?: return null,
            name = saved[NAME] ?: return null,
            done = saved[DONE] != null,
        )
    }

    suspend fun write(attempt: FolderAttempt) {
        store.edit {
            it[ACCOUNT] = attempt.account
            it[PARENT] = attempt.parentId
            it[ID] = attempt.id
            it[NAME] = attempt.name
            if (attempt.done) it[DONE] = "" else it.remove(DONE)
        }
    }

    suspend fun clear() {
        store.edit { saved -> listOf(ACCOUNT, PARENT, ID, NAME, DONE).forEach { saved.remove(it) } }
    }

    private companion object {
        val ACCOUNT = stringPreferencesKey("new_folder_account")
        val PARENT = stringPreferencesKey("new_folder_parent")
        val ID = stringPreferencesKey("new_folder_id")
        val NAME = stringPreferencesKey("new_folder_name")
        val DONE = stringPreferencesKey("new_folder_done")
    }
}
