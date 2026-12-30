package io.github.artemiuss.notes.background

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import java.io.File
import kotlinx.coroutines.CoroutineScope

/** DataStore allows one instance per file, so [scope] must be cancelled before the file is opened again. */
fun dataStore(file: File, scope: CoroutineScope): DataStore<Preferences> =
    PreferenceDataStoreFactory.create(scope = scope) { file }

class FakeScheduler : SyncScheduler {
    var periodic = false
    var afterEdit = 0

    override fun startPeriodic() {
        periodic = true
    }

    override fun syncAfterEdit() {
        afterEdit++
    }

    override fun stop() {
        periodic = false
        afterEdit = 0
    }
}
