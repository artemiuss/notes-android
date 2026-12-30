package io.github.artemiuss.notes.background

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.artemiuss.notes.SyncStatus
import io.github.artemiuss.notes.sync.SyncResult
import java.io.IOException
import kotlinx.coroutines.flow.first

/**
 * Remembers the last run and the last clean-up when the process ends. It is only for display and for spacing the
 * clean-ups, so a failure to read or write it is not an error.
 */
class SyncHistory(private val store: DataStore<Preferences>) {
    suspend fun status(): SyncStatus {
        val saved = read() ?: return SyncStatus()
        return SyncStatus(false, saved[LAST_RUN], saved[LAST_SUCCESS], result(saved))
    }

    suspend fun save(status: SyncStatus) = write {
        put(LAST_RUN, status.lastRunAt)
        put(LAST_SUCCESS, status.lastSuccessAt)
        val result = status.lastResult
        put(RESULT, if (result is SyncResult.Stopped) result.reason.name else result?.let { FINISHED })
        put(FAILED, (result as? SyncResult.Finished)?.failed)
        put(MESSAGE, (result as? SyncResult.Stopped)?.message)
    }

    suspend fun lastCleanUp(): Long? = read()?.get(LAST_CLEAN_UP)

    suspend fun saveCleanUp(at: Long) = write { put(LAST_CLEAN_UP, at) }

    private fun result(saved: Preferences): SyncResult? {
        val name = saved[RESULT] ?: return null
        if (name == FINISHED) return SyncResult.Finished(saved[FAILED] ?: 0)
        // Another version of the app may have had other reasons.
        val reason = SyncResult.Reason.entries.firstOrNull { it.name == name } ?: return null
        return SyncResult.Stopped(reason, saved[MESSAGE])
    }

    private suspend fun read(): Preferences? = try {
        store.data.first()
    } catch (_: IOException) {
        null
    }

    private suspend fun write(change: MutablePreferences.() -> Unit) {
        try {
            store.edit(change)
        } catch (_: IOException) {
            // See above.
        }
    }

    private fun <T> MutablePreferences.put(key: Preferences.Key<T>, value: T?) {
        if (value == null) remove(key) else set(key, value)
    }

    private companion object {
        const val FINISHED = "FINISHED"
        val LAST_RUN = longPreferencesKey("sync_last_run")
        val LAST_SUCCESS = longPreferencesKey("sync_last_success")
        val RESULT = stringPreferencesKey("sync_result")
        val FAILED = intPreferencesKey("sync_failed")
        val MESSAGE = stringPreferencesKey("sync_message")
        val LAST_CLEAN_UP = longPreferencesKey("sync_last_clean_up")
    }
}
